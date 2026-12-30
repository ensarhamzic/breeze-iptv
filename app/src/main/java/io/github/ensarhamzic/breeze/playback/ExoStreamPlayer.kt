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
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultAllocator
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.mkv.MatroskaExtractor.FLAG_DISABLE_SEEK_FOR_CUES
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory.FLAG_ENABLE_HDMV_DTS_AUDIO_STREAMS
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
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
private const val MAX_BYTES_WITH_PART = 128L * 1024 * 1024
private const val ALWAYS_LOAD_MS = 5_000L
private const val RESUMES = 3
private const val RESUME_DELAY_MS = 1_000L

/** The media buffer: at most 64 MB, about 12 s of 4K, and less where an app gets little memory. */
internal fun bufferBytes(maxHeap: Long): Int =
    (maxHeap / 4).coerceIn(MIN_BUFFER_BYTES.toLong(), MAX_BUFFER_BYTES.toLong()).toInt()

/**
 * All of the buffer, with the part of a playlist that is still loading. Such a part can't be stopped
 * halfway, so without this limit the buffer could grow by any size of a part.
 */
internal fun partLimit(maxHeap: Long): Long = (maxHeap / 2).coerceAtMost(MAX_BYTES_WITH_PART)

/** Whether another part as large as [part] may be asked for. When little is left to play, always. */
internal fun mayLoadPart(allocated: Long, part: Long, bufferedMs: Long, limit: Long): Boolean =
    allocated + part <= limit || bufferedMs < ALWAYS_LOAD_MS

@OptIn(UnstableApi::class)
private class BoundedLoadControl(private val memory: DefaultAllocator, maxHeap: Long) : DefaultLoadControl(
    memory,
    // Each of these is given twice, the second time for local files, which are not played here.
    BUFFER_MS, BUFFER_MS, BUFFER_MS, BUFFER_MS,
    START_MS, START_MS, START_AGAIN_MS, START_AGAIN_MS,
    bufferBytes(maxHeap),
    // Size goes before time.
    false, false,
    // Nothing is kept of what was played.
    0, false,
) {
    private val limit = partLimit(maxHeap)

    /** The largest part of the current stream, or 0 if it does not come in parts. */
    @Volatile var part = 0L

    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean =
        super.shouldContinueLoading(parameters) &&
            mayLoadPart(memory.totalBytesAllocated.toLong(), part, parameters.bufferedDurationUs / 1_000, limit)
}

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

    private class Opened(
        /** What it is, for [onlyFromStart]. */
        val name: String,
        val isLive: Boolean,
        val calls: StreamCalls,
        val container: Container,
        val events: (StreamEvent) -> Unit,
    ) {
        /** Read on the loading thread. */
        @Volatile var wasReady = false
    }

    /** All media memory of the player. */
    internal val memory = DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE)
    private val loadControl = BoundedLoadControl(memory, Runtime.getRuntime().maxMemory())

    private var opened: Opened? = null

    /**
     * The [nameOf] the last stream that can only be read from its start, because of its server or because
     * its end is missing. Holds the login.
     */
    private var onlyFromStart: String? = null

    /** Stays when the stream closes, so that a track can be chosen before it is back. */
    private var lastTracks = Tracks.EMPTY
    private val chosen = HashMap<TrackKind, Track>()
    private val period = Timeline.Period()

    /** Counts up with every jump and opening, and [overIn] is the one in which all data was played. */
    private var stretch = 0
    @Volatile private var overIn = -1

    /** Counted on the loading threads. */
    private val bytes = AtomicLong()
    private val counting = object : TransferListener {
        override fun onBytesTransferred(source: DataSource, spec: DataSpec, isNetwork: Boolean, count: Int) {
            bytes.addAndGet(count.toLong())
        }

        override fun onTransferInitializing(source: DataSource, spec: DataSpec, isNetwork: Boolean) = Unit
        override fun onTransferStart(source: DataSource, spec: DataSpec, isNetwork: Boolean) = Unit
        override fun onTransferEnd(source: DataSource, spec: DataSpec, isNetwork: Boolean) = Unit
    }
    private val renderers by lazy { List(exo.rendererCount, exo::getRenderer) }

    internal val exo: ExoPlayer by lazy {
        installQuietMediaLog()
        val renderers = DefaultRenderersFactory(context)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)
        ExoPlayer.Builder(context, renderers)
            .setLooper(Looper.getMainLooper())
            .setLoadControl(loadControl)
            // PlayerController asks for the sound and minds the headphones itself, see SoundFocus and Headphones.
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                false,
            )
            // Otherwise it reports to Android what is played.
            .setUsePlatformDiagnostics(false)
            // PlayerController watches for this, with its own limits.
            .setStuckBufferingDetectionTimeoutMs(Int.MAX_VALUE)
            .setStuckPlayingDetectionTimeoutMs(Int.MAX_VALUE)
            .setStuckPlayingNotEndingTimeoutMs(Int.MAX_VALUE)
            .setStuckSuppressedDetectionTimeoutMs(Int.MAX_VALUE)
            .build()
            .also {
                it.addListener(Listener())
                it.addAnalyticsListener(PartSizes())
            }
    }

    /** Its address, but every place in an archived program has another one of those. */
    private fun nameOf(item: Playable): String = item.past?.let { "${item.playlistId} ${item.key} ${it.start}" } ?: item.url

    override fun open(item: Playable, container: Container?, startMs: Long, playing: Boolean, events: (StreamEvent) -> Unit) {
        val address = Uri.parse(item.url)
        val type = Util.inferContentType(address)
        val packedAs = container ?: if (type == C.CONTENT_TYPE_HLS) Container.HLS else Container.PROGRESSIVE
        val inParts = !item.isLive && packedAs == Container.PROGRESSIVE
        val calls = StreamCalls(http, item.url, inParts, hidesLength = inParts && nameOf(item) == onlyFromStart)
        val stream = Opened(nameOf(item), item.isLive, calls, packedAs, events)
        opened = stream
        stretch++
        loadControl.part = 0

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

        val source = source(MediaItem.fromUri(address), stream, item)
        if (item.isLive) exo.setMediaSource(source) else exo.setMediaSource(source, startMs)
        exo.playWhenReady = playing
        exo.prepare()
    }

    private fun source(media: MediaItem, stream: Opened, item: Playable): MediaSource {
        val data = OkHttpDataSource.Factory(stream.calls).setUserAgent(userAgent).setTransferListener(counting)
        val policy = Resuming {
            // What is behind the end does not come by asking again.
            stream.wasReady && !stream.calls.askedPastEnd && !(item.isLive && stream.container == Container.PROGRESSIVE)
        }
        return when (stream.container) {
            Container.HLS -> HlsMediaSource.Factory(data).setLoadErrorHandlingPolicy(policy).createMediaSource(media)
            Container.PROGRESSIVE -> {
                // Broadcasts can go on for long without a full key frame, and ffmpeg marks DTS this way.
                val extractors = DefaultExtractorsFactory()
                    // Its table of places is often at the end of the file.
                    .setMatroskaExtractorFlags(if (stream.name == onlyFromStart) FLAG_DISABLE_SEEK_FOR_CUES else 0)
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
        lastTracks = Tracks.EMPTY
        chosen.clear()
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .clearOverrides()
            .setDisabledTrackTypes(emptySet())
            .build()
    }

    override fun setPlaying(playing: Boolean) {
        exo.playWhenReady = playing
    }

    override fun seekTo(positionMs: Long) {
        stretch++
        exo.seekTo(positionMs)
    }

    /**
     * Finds out whether a movie has anything left to play, for the next time someone asks. If its data stops
     * before the length it says it has, the player tells nobody and lets the time run on.
     */
    private fun lookForEnd() {
        if (opened?.isLive != false || exo.playbackState != Player.STATE_READY || overIn == stretch) return
        val asked = stretch
        val renderers = renderers
        // Runs on the thread of the player, after any jump that was ordered before.
        exo.createMessage { _, _ ->
            val used = renderers.filter { it.state != Renderer.STATE_DISABLED }
            if (used.isNotEmpty() && used.all { it.isEnded }) overIn = asked
        }.send()
    }

    override fun now(): Snapshot {
        lookForEnd()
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
            canSeek = exo.isCurrentMediaItemSeekable && opened?.calls?.ignoresRange != true,
            isOver = overIn == stretch,
            slides = exo.isCurrentMediaItemDynamic,
            bytes = bytes.get(),
        )
    }

    override fun choose(kind: TrackKind, id: String?) {
        val track = id?.let { tracks.value.firstOrNull { it.kind == kind && it.id == id } ?: return }
        if (track != null) chosen[kind] = track else chosen.remove(kind)
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(kind.type)
            .setTrackTypeDisabled(kind.type, track == null)
            .apply { if (track != null) addOverride(overrideFor(track)) }
            .build()
        // The player says so itself only while a stream is open.
        if (exo.currentTracks.isEmpty) {
            tracks.value = tracks.value.map { if (it.kind == kind) it.copy(selected = it.id == id) else it }
        }
    }

    private fun overrideFor(track: Track): TrackSelectionOverride {
        val (group, index) = track.id.split(':').map { it.toInt() }
        return TrackSelectionOverride(lastTracks.groups[group].mediaTrackGroup, index)
    }

    /** A reopened stream can describe the same track a little differently, and then the player forgets the choice. */
    private fun chooseAgain() {
        for ((kind, wanted) in chosen.toMap()) {
            val kept = exo.trackSelectionParameters.overrides.keys
            if (lastTracks.groups.any { it.type == kind.type && it.mediaTrackGroup in kept }) continue
            findAgain(wanted, tracks.value)?.let { choose(kind, it.id) }
        }
    }

    override fun show(view: SurfaceView) = exo.setVideoSurfaceView(view)

    override fun hide(view: SurfaceView) = exo.clearVideoSurfaceView(view)

    /**
     * Lets what is already buffered play on while a part of a playlist or the rest of a movie is asked
     * for again. The old request has ended by then. Everything else goes to [PlayerController] at once.
     */
    private class Resuming(private val allowed: () -> Boolean) : DefaultLoadErrorHandlingPolicy(RESUMES) {
        override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorInfo): Long {
            val isUseless = loadErrorInfo.exception.causes().any { it is RangeIgnoredException }
            val gaveUp = !allowed() || isUseless || super.getRetryDelayMsFor(loadErrorInfo) == C.TIME_UNSET
            return if (gaveUp) C.TIME_UNSET else RESUME_DELAY_MS
        }
    }

    /** Notes how large the parts of a playlist are. */
    private inner class PartSizes : AnalyticsListener {
        override fun onLoadCompleted(
            eventTime: AnalyticsListener.EventTime, loadEventInfo: LoadEventInfo, mediaLoadData: MediaLoadData,
        ) {
            if (opened?.container == Container.HLS && mediaLoadData.dataType == C.DATA_TYPE_MEDIA) {
                loadControl.part = maxOf(loadControl.part, loadEventInfo.bytesLoaded)
            }
        }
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
            val pastEnd = if (stream.calls.askedPastEnd) PastEnd(exo.isCurrentMediaItemSeekable) else null
            val problem = problemOf(error, stream.container, stream.calls.sawPlaylist, pastEnd)
            if (problem.onlyFromStart) onlyFromStart = stream.name
            send(StreamEvent.Failed(problem))
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (opened == null || videoSize == VideoSize.UNKNOWN) return
            picture.value = PictureSize(videoSize.width, videoSize.height, videoSize.pixelWidthHeightRatio)
        }

        override fun onCues(cueGroup: CueGroup) {
            if (opened != null) cues.value = cueGroup.cues
        }

        override fun onTracksChanged(tracks: Tracks) {
            if (opened == null || tracks.isEmpty) return
            lastTracks = tracks
            this@ExoStreamPlayer.tracks.value = tracks.groups.flatMapIndexed { group, it -> it.asTracks(group) }
            chooseAgain()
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

/** The track that [chosen] was in an earlier opening of the same stream. */
internal fun findAgain(chosen: Track, tracks: List<Track>): Track? {
    val same = tracks.filter { it.kind == chosen.kind && it.language == chosen.language }
    return same.firstOrNull { it.id == chosen.id } ?: same.firstOrNull()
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
