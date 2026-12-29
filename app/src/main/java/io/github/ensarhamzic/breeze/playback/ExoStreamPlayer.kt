package io.github.ensarhamzic.breeze.playback

import android.content.Context
import android.net.Uri
import android.os.Looper
import android.view.SurfaceView
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory.FLAG_ENABLE_HDMV_DTS_AUDIO_STREAMS
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient

// Loading goes on until there is this much. With one limit instead of two it never pauses for long, so
// servers don't take the connection for a dead one.
private const val BUFFER_MS = 50_000

/** Enough to start without stopping again at once. */
private const val START_MS = 1_000

/** More after running dry, so that a weak connection stops less often. */
private const val START_AGAIN_MS = 2_500
private const val MIN_BUFFER_BYTES = 24 * 1024 * 1024
private const val MAX_BUFFER_BYTES = 64 * 1024 * 1024
private const val RESUMES = 3
private const val RESUME_DELAY_MS = 1_000L

/** The media buffer: at most 64 MB, about 12 s of 4K, and less where an app gets little memory. */
internal fun bufferBytes(maxHeap: Long): Int =
    (maxHeap / 4).coerceIn(MIN_BUFFER_BYTES.toLong(), MAX_BUFFER_BYTES.toLong()).toInt()

/** The one ExoPlayer of the app. Made when first needed, and used on the main thread only. */
@OptIn(UnstableApi::class)
class ExoStreamPlayer(
    private val context: Context,
    http: OkHttpClient,
    private val userAgent: String,
) : StreamPlayer {
    private val http = http.forStreams()

    override val picture = MutableStateFlow<PictureSize?>(null)
    override val tracks = MutableStateFlow(emptyList<Track>())
    override val cues = MutableStateFlow(emptyList<Cue>())

    private class Opened(val calls: StreamCalls, val container: Container, val events: (StreamEvent) -> Unit) {
        /** Read on the loading thread. */
        @Volatile var wasReady = false
    }

    private var opened: Opened? = null
    private val period = Timeline.Period()

    internal val exo: ExoPlayer by lazy {
        installQuietMediaLog()
        val renderers = DefaultRenderersFactory(context)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(BUFFER_MS, BUFFER_MS, START_MS, START_AGAIN_MS)
            .setTargetBufferBytes(bufferBytes(Runtime.getRuntime().maxMemory()))
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()
        val sound = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
        ExoPlayer.Builder(context, renderers)
            .setLooper(Looper.getMainLooper())
            .setLoadControl(loadControl)
            .setAudioAttributes(sound, true)
            .setHandleAudioBecomingNoisy(true)
            // Otherwise it reports to Android what is played.
            .setUsePlatformDiagnostics(false)
            // PlayerController watches for this, with its own limits.
            .setStuckBufferingDetectionTimeoutMs(Int.MAX_VALUE)
            .setStuckPlayingDetectionTimeoutMs(Int.MAX_VALUE)
            .build()
            .also { it.addListener(Listener()) }
    }

    override fun open(item: Playable, container: Container?, startMs: Long, playing: Boolean, events: (StreamEvent) -> Unit) {
        val address = Uri.parse(item.url)
        val type = Util.inferContentType(address)
        val packedAs = container ?: if (type == C.CONTENT_TYPE_HLS) Container.HLS else Container.PROGRESSIVE
        val stream = Opened(StreamCalls(http, item.url), packedAs, events)
        opened = stream

        val scheme = address.scheme?.lowercase()
        val known = (scheme == "http" || scheme == "https") &&
            (type == C.CONTENT_TYPE_HLS || type == C.CONTENT_TYPE_OTHER)
        if (!known) {
            // Such as rtmp or DASH. No scheme at all is not an address.
            val reason = if (scheme == null) FailReason.UNREACHABLE else FailReason.UNSUPPORTED
            events(StreamEvent.Failed(Problem(reason, forGood = true)))
            return
        }
        if (item.url.toHttpUrlOrNull() == null) {
            events(StreamEvent.Failed(Problem(FailReason.UNREACHABLE, forGood = true)))
            return
        }

        val source = source(MediaItem.fromUri(address), stream, item.isLive)
        if (item.isLive) exo.setMediaSource(source) else exo.setMediaSource(source, startMs)
        exo.playWhenReady = playing
        exo.prepare()
    }

    private fun source(media: MediaItem, stream: Opened, live: Boolean): MediaSource {
        val data = OkHttpDataSource.Factory(stream.calls).setUserAgent(userAgent)
        val policy = Resuming { stream.wasReady && !(live && stream.container == Container.PROGRESSIVE) }
        return when (stream.container) {
            Container.HLS -> HlsMediaSource.Factory(data).setLoadErrorHandlingPolicy(policy).createMediaSource(media)
            Container.PROGRESSIVE -> {
                // Broadcasts can go on for long without a full key frame, and ffmpeg marks DTS this way.
                val extractors = DefaultExtractorsFactory()
                    .setTsExtractorFlags(FLAG_ALLOW_NON_IDR_KEYFRAMES or FLAG_ENABLE_HDMV_DTS_AUDIO_STREAMS)
                ProgressiveMediaSource.Factory(data, extractors).setLoadErrorHandlingPolicy(policy).createMediaSource(media)
            }
        }
    }

    override fun close() {
        val stream = opened ?: return
        opened = null
        exo.stop()
        stream.calls.close()
        // The address goes with it.
        exo.clearMediaItems()
        cues.value = emptyList()
    }

    override fun forget() {
        picture.value = null
        tracks.value = emptyList()
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .clearOverrides()
            .setDisabledTrackTypes(emptySet())
            .build()
    }

    override fun setPlaying(playing: Boolean) {
        exo.playWhenReady = playing
    }

    override fun seekTo(positionMs: Long) = exo.seekTo(positionMs)

    override fun now(): Snapshot {
        val timeline = exo.currentTimeline
        val position = exo.currentPosition
        // From the start of the content and not of the window, which slides in a live playlist.
        val before = if (timeline.isEmpty) 0 else timeline.getPeriod(exo.currentPeriodIndex, period).positionInWindowMs
        val counters = exo.videoDecoderCounters?.apply { ensureUpdated() }
        return Snapshot(
            positionMs = position,
            durationMs = exo.duration.takeIf { it != C.TIME_UNSET },
            clockMs = position - before,
            buffering = exo.playbackState == Player.STATE_BUFFERING,
            frames = counters?.renderedOutputBufferCount ?: 0,
            drawsVideo = exo.surfaceSize != Size.ZERO && exo.currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO),
        )
    }

    override fun choose(kind: TrackKind, id: String?) {
        val type = kind.type
        val parameters = exo.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(type)
            .setTrackTypeDisabled(type, id == null)
        if (id != null) {
            val (group, track) = id.split(':').map { it.toInt() }
            val chosen = exo.currentTracks.groups.getOrNull(group)?.takeIf { it.type == type && track < it.length } ?: return
            parameters.addOverride(TrackSelectionOverride(chosen.mediaTrackGroup, track))
        }
        exo.trackSelectionParameters = parameters.build()
    }

    override fun show(view: SurfaceView) = exo.setVideoSurfaceView(view)

    override fun hide(view: SurfaceView) = exo.clearVideoSurfaceView(view)

    /**
     * Lets what is already buffered play on while a part of a playlist or the rest of a movie is asked
     * for again. The old request has ended by then. Everything else goes to [PlayerController] at once.
     */
    private class Resuming(private val allowed: () -> Boolean) : DefaultLoadErrorHandlingPolicy(RESUMES) {
        override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorInfo): Long =
            if (!allowed() || super.getRetryDelayMsFor(loadErrorInfo) == C.TIME_UNSET) C.TIME_UNSET else RESUME_DELAY_MS
    }

    private inner class Listener : Player.Listener {
        private fun send(event: StreamEvent) {
            opened?.events?.invoke(event)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_READY -> {
                    opened?.wasReady = true
                    send(StreamEvent.Ready)
                }
                Player.STATE_BUFFERING -> send(StreamEvent.Buffering)
                Player.STATE_ENDED -> send(StreamEvent.Ended)
                else -> Unit
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            val stream = opened ?: return
            send(StreamEvent.Failed(problemOf(error, stream.container, stream.calls.sawPlaylist)))
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            val bySystem = reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS ||
                reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY
            if (!playWhenReady && bySystem) send(StreamEvent.PausedBySystem)
        }

        override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) =
            send(StreamEvent.HeldBack(playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE))

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (opened == null || videoSize == VideoSize.UNKNOWN) return
            picture.value = PictureSize(videoSize.width, videoSize.height, videoSize.pixelWidthHeightRatio)
        }

        override fun onCues(cueGroup: CueGroup) {
            if (opened != null) cues.value = cueGroup.cues
        }

        override fun onTracksChanged(tracks: Tracks) {
            if (opened == null || tracks.isEmpty) return
            this@ExoStreamPlayer.tracks.value = tracks.groups.flatMapIndexed { group, it -> it.asTracks(group) }
            // It would play as sound over a black picture.
            if (tracks.containsType(C.TRACK_TYPE_VIDEO) && !tracks.isTypeSupported(C.TRACK_TYPE_VIDEO, true)) {
                send(StreamEvent.Failed(Problem(FailReason.UNSUPPORTED, forGood = true)))
            }
        }
    }
}

private val TrackKind.type
    get() = when (this) {
        TrackKind.AUDIO -> C.TRACK_TYPE_AUDIO
        TrackKind.TEXT -> C.TRACK_TYPE_TEXT
    }

/** Media3 turns "sr" into "hbs-srp" and does the same to a few others. This gives "sr" again. */
internal fun usualLanguage(code: String?): String? {
    val single = code?.split('-')?.getOrNull(1)?.takeIf { it.length == 3 } ?: return code
    return Locale.getISOLanguages().firstOrNull { Locale.forLanguageTag(it).isO3Language == single } ?: single
}

@OptIn(UnstableApi::class)
private fun Tracks.Group.asTracks(group: Int): List<Track> {
    val kind = TrackKind.entries.firstOrNull { it.type == type } ?: return emptyList()
    return (0 until length).map { i ->
        val format = getTrackFormat(i)
        Track(
            id = "$group:$i",
            kind = kind,
            language = usualLanguage(format.language),
            label = format.label,
            selected = isTrackSelected(i),
            playable = isTrackSupported(i, true),
        )
    }
}
