package io.github.ensarhamzic.breeze

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.SurfaceView
import android.view.ViewGroup.LayoutParams
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.playback.ExoStreamPlayer
import io.github.ensarhamzic.breeze.playback.FailReason
import io.github.ensarhamzic.breeze.playback.NetworkReturns
import io.github.ensarhamzic.breeze.playback.PlayState
import io.github.ensarhamzic.breeze.playback.PlayState.Failed
import io.github.ensarhamzic.breeze.playback.PlayState.Opening
import io.github.ensarhamzic.breeze.playback.PlayState.Playing
import io.github.ensarhamzic.breeze.playback.Playable
import io.github.ensarhamzic.breeze.playback.PlayerController
import io.github.ensarhamzic.breeze.playback.Snapshot
import io.github.ensarhamzic.breeze.playback.TrackKind
import java.io.IOException
import java.net.URL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

private const val TAG = "PlaybackCheck"

/**
 * Plays from a server that misbehaves. Start playback_server.py on the computer, then run this class
 * with the argument streams=10.0.2.2. Without the argument everything is skipped.
 */
@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class PlaybackDeviceCheck {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val host = InstrumentationRegistry.getArguments().getString("streams")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var activity: Activity
    private lateinit var player: ExoStreamPlayer
    private lateinit var controller: PlayerController
    @Volatile private var audioDecoder: String? = null
    @Volatile private var videoDecoder: String? = null

    @Before fun open() {
        assumeTrue(host != null)
        order("/clear")
        val context = instrumentation.targetContext
        activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        player = ExoStreamPlayer(context, OkHttpClient(), "Breeze/check")
        controller = PlayerController(player, scope, SystemClock::uptimeMillis)
        onMain {
            val view = SurfaceView(activity)
            activity.addContentView(view, LayoutParams(LayoutParams.MATCH_PARENT, 600))
            controller.show(view)
            player.exo.addAnalyticsListener(object : AnalyticsListener {
                override fun onAudioDecoderInitialized(
                    time: AnalyticsListener.EventTime, name: String, initializedMs: Long, durationMs: Long,
                ) {
                    audioDecoder = name
                }

                override fun onVideoDecoderInitialized(
                    time: AnalyticsListener.EventTime, name: String, initializedMs: Long, durationMs: Long,
                ) {
                    videoDecoder = name
                }
            })
        }
    }

    @After fun close() {
        if (host == null) return
        controller.stop()
        onMain {
            player.exo.release()
            activity.finish()
        }
        scope.cancel()
    }

    private fun <T> onMain(action: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(action) }
        return result!!.getOrThrow()
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .use { it.readBytes().decodeToString() }

    /** Right after a check that turns networks off and on, such a connection can still be cut. */
    private fun order(path: String): String {
        repeat(10) {
            try {
                return URL("http://$host:8091$path").readText()
            } catch (_: IOException) {
                SystemClock.sleep(1_000)
            }
        }
        throw AssertionError("No answer to $path")
    }

    private fun streams(vararg keys: String): List<JSONObject> = JSONArray(order("/log")).let { all ->
        (0 until all.length()).map(all::getJSONObject).filter { it.getString("key") in keys }
    }

    private fun live(key: String, folder: String = "live/demo/secret", ext: String = ".ts", login: String = "") =
        Playable(1, ItemType.LIVE, key, title = key, url = "http://$login$host:8090/$folder/$key$ext")

    private val state: PlayState get() = controller.state.value

    private fun snapshot(): Snapshot = onMain { player.now() }

    private fun report(text: String) {
        Log.i(TAG, text)
    }

    private fun waitFor(what: String, limitMs: Long = 20_000, condition: () -> Boolean): Long {
        val begin = SystemClock.elapsedRealtime()
        while (!condition()) {
            if (SystemClock.elapsedRealtime() - begin > limitMs) throw AssertionError("Timed out: $what, state $state")
            SystemClock.sleep(20)
        }
        return SystemClock.elapsedRealtime() - begin
    }

    /** Until pictures really come. */
    private fun waitForPicture(limitMs: Long = 20_000): Long = waitFor("a picture", limitMs) {
        state == Playing && snapshot().frames > 5
    }

    private fun watch(ms: Long) = SystemClock.sleep(ms)

    /**
     * Follows the picture until it has frozen once and come back, and says how long it stood still.
     * Every state on the way goes to the log.
     */
    private fun freeze(limitMs: Long, onReconnect: () -> Unit = {}): Long {
        val begin = SystemClock.elapsedRealtime()
        var lastFrames = snapshot().frames
        var movedAt = begin
        var shown: PlayState? = null
        var reconnected = false
        var buffering = false
        while (true) {
            val now = SystemClock.elapsedRealtime()
            val snapshot = snapshot()
            if (snapshot.buffering != buffering) {
                buffering = !buffering
                report("  +${now - begin} ms: buffering $buffering, still for ${now - movedAt} ms")
            }
            if (state != shown) {
                shown = state
                report("  +${now - begin} ms: $shown, still for ${now - movedAt} ms, played ${controller.progress.value.playedMs} ms")
            }
            val frames = snapshot.frames
            // Right after a reconnect the count can still be that of the old stream.
            if (frames != lastFrames && frames > 0 && (!reconnected || state == Playing)) {
                val still = now - movedAt
                lastFrames = frames
                movedAt = now
                if (reconnected) return still
            }
            if (state is Opening && !reconnected) {
                reconnected = true
                lastFrames = 0
                onReconnect()
            }
            if (now - begin > limitMs) throw AssertionError("Did not come back, state $state")
            SystemClock.sleep(20)
        }
    }

    /** What Android's own mixer measured in the last half second, in dB. Silence is about -110. */
    private fun loudness(): Double {
        val recent = shell("dumpsys media.audio_flinger").substringAfter("Signal power history (resolution: 50.0 ms):", "")
            .lineSequence().drop(1).takeWhile { it.isNotBlank() }.joinToString(" ") { it.substringAfter(": ") }
            .substringBeforeLast("sum(")
        val levels = Regex("""-\d+\.\d""").findAll(recent).map { it.value.toDouble() }.toList().takeLast(10)
        return if (levels.isEmpty()) Double.NEGATIVE_INFINITY else levels.average()
    }

    private fun screenshot(name: String) {
        val file = activity.getExternalFilesDir(null)!!.resolve("$name.png")
        file.outputStream().use { instrumentation.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    @Test fun a_normal_stream_plays() {
        controller.play(live("aac"))
        val opening = waitForPicture()
        watch(5_000)
        val before = snapshot()
        watch(5_000)
        val after = snapshot()
        report("normal: picture after $opening ms, ${after.frames - before.frames} frames in 5 s, $videoDecoder, $audioDecoder, " +
            "${controller.picture.value}, ${controller.tracks.value}, played ${controller.progress.value.playedMs} ms")
        screenshot("normal")
        assertTrue(after.frames - before.frames > 100)
        assertEquals("Breeze/check", streams("aac").last().getString("agent"))
    }

    @Test fun sound_formats_are_heard() {
        for (key in listOf("aac", "ac3", "eac3", "dts")) {
            // So that nothing of the one before is still in the measurement.
            controller.stop()
            watch(3_000)
            audioDecoder = null
            controller.play(live(key))
            waitForPicture()
            watch(6_000)
            val rendered = onMain { player.exo.audioDecoderCounters?.apply { ensureUpdated() }?.renderedOutputBufferCount }
            val level = loudness()
            report("sound $key: decoder $audioDecoder, $rendered buffers, mixer level %.1f dB".format(level))
            assertTrue(key, level > -80)
        }
        controller.stop()
        watch(3_000)
        controller.play(Playable(1, ItemType.MOVIE, "movie", title = "movie", url = "http://$host:8090/movie/demo/secret/movie.mkv"), 60_000)
        waitForPicture()
        watch(3_000)
        report("movie E-AC-3 from 60 s: decoder $audioDecoder, ${controller.progress.value}, level %.1f dB".format(loudness()))
        assertTrue(controller.progress.value.positionMs > 60_000)
    }

    @Test fun a_silent_server_is_noticed() {
        order("/set?key=silent&silent=8")
        controller.play(live("silent"))
        waitForPicture()
        val still = freeze(60_000) { screenshot("reconnecting") }
        report("silent server: from freeze to picture $still ms")
        assertTrue("$still", still < 12_000)
    }

    @Test fun a_picture_that_stops_is_noticed() {
        order("/set?key=novideo&novideo=8")
        controller.play(live("novideo"))
        waitForPicture()
        val still = freeze(60_000)
        report("no more video: from freeze to picture $still ms")
        assertTrue("$still", still < 12_000)
    }

    @Test fun a_frozen_picture_with_sound_is_noticed() {
        order("/set?key=blind&blind=8")
        controller.play(live("blind"))
        waitForPicture()
        val still = freeze(60_000)
        report("picture frozen, sound goes on: from freeze to picture $still ms")
        assertTrue("$still", still < 12_000)
    }

    @Test fun a_closed_connection_comes_back() {
        order("/set?key=close&close=8")
        controller.play(live("close"))
        waitForPicture()
        report("closed connection: from freeze to picture ${freeze(60_000)} ms")
    }

    @Test fun a_busy_server_is_asked_again() {
        order("/set?key=busy&refuse=2")
        controller.play(live("busy"))
        val waited = waitForPicture()
        report("403 twice: picture after $waited ms, answers ${streams("busy").map { it.getInt("status") }}")
        assertEquals(listOf(403, 403, 200), streams("busy").map { it.getInt("status") })
    }

    @Test fun a_server_that_was_down_comes_back() {
        // The open stream ends just after the server stops listening.
        order("/set?key=down&close=6")
        controller.play(live("down"))
        waitForPicture()
        order("/down?seconds=20")
        report("down for 20 s: from freeze to picture ${freeze(90_000)} ms")
    }

    @Test fun the_network_goes_and_returns() {
        val manager = activity.getSystemService(ConnectivityManager::class.java)
        val callback = NetworkReturns(manager.activeNetwork, controller::networkReturned)
        manager.registerDefaultNetworkCallback(callback)
        try {
            controller.play(live("network"))
            waitForPicture()
            watch(3_000)
            shell("svc wifi disable")
            shell("svc data disable")
            waitFor("no network", 20_000) { manager.activeNetwork == null }
            report("network off")
            waitFor("giving up", 90_000) { state is Failed }
            report("network off: $state")
            shell("svc wifi enable")
            shell("svc data enable")
            waitFor("a network", 60_000) { manager.activeNetwork != null }
            val waited = waitForPicture(30_000)
            report("network back: picture after $waited ms, also from Failed")
        } finally {
            shell("svc wifi enable")
            shell("svc data enable")
            manager.unregisterNetworkCallback(callback)
        }
    }

    @Test fun a_change_to_mobile_data_is_survived() {
        val manager = activity.getSystemService(ConnectivityManager::class.java)
        // Another check may have just turned it back on.
        waitFor("Wi-Fi", 30_000) {
            manager.getNetworkCapabilities(manager.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }
        val callback = NetworkReturns(manager.activeNetwork) {
            report("another network")
            controller.networkReturned()
        }
        manager.registerDefaultNetworkCallback(callback)
        try {
            controller.play(live("mobile"))
            waitForPicture()
            watch(3_000)
            shell("svc wifi disable")
            report("Wi-Fi to mobile data: from freeze to picture ${freeze(60_000)} ms")
        } finally {
            shell("svc wifi enable")
            manager.unregisterNetworkCallback(callback)
        }
    }

    @Test fun fast_changes_open_one_stream_at_a_time() {
        controller.play(live("zap0"))
        waitForPicture()
        // Ten quick ones, then ten slow enough for each to open.
        for (i in 1..10) {
            controller.play(live("zap$i"))
            watch(100)
        }
        waitForPicture()
        for (i in 11..20) {
            controller.play(live("zap$i"))
            watch(700)
        }
        waitForPicture()
        watch(1_000)
        controller.stop()
        watch(1_000)
        val opened = streams(*Array(21) { "zap$it" })
        val times = opened.map { it.getDouble("opened") to it.getDouble("closed") }
        var longest = 0.0
        for (i in times.indices) for (j in i + 1 until times.size) {
            longest = maxOf(longest, minOf(times[i].second, times[j].second) - maxOf(times[i].first, times[j].first))
        }
        val gaps = times.zipWithNext { a, b -> ((b.first - a.second) * 1000).toInt() }
        report("changes: opened ${opened.map { it.getString("key") }}, longest overlap ${longest * 1000} ms, gaps $gaps ms")
        assertEquals(listOf("zap0") + (10..20).map { "zap$it" }, opened.map { it.getString("key") })
        assertEquals(0.0, longest, 0.0)
    }

    @Test fun playlists_and_logins_before_the_host() {
        controller.play(live("hls", ext = ".m3u8"))
        report("HLS: picture after ${waitForPicture()} ms")
        watch(20_000)
        report("HLS after 20 s: $state, played ${controller.progress.value.playedMs} ms, requests ${streams("hls").size}")
        assertTrue(controller.progress.value.playedMs > 18_000)

        controller.play(live("bare", ext = ""))
        waitFor("the change", 2_000) { state is Opening }
        report("playlist without extension: picture after ${waitForPicture()} ms, ${controller.state.value}")

        controller.play(live("aac", ext = ".m3u8"))
        waitFor("the change", 2_000) { state is Opening }
        report("stream named .m3u8: picture after ${waitForPicture()} ms")

        controller.play(live("basic", folder = "login", login = "demo:secret@"))
        waitFor("the change", 2_000) { state is Opening }
        report("login before the host: picture after ${waitForPicture()} ms")
    }

    @Test fun a_chosen_language_stays_after_reconnecting() {
        fun selected() = controller.tracks.value.single { it.selected }.language
        order("/set?key=languages&close=8")
        controller.play(live("languages"))
        waitForPicture()
        assertEquals(listOf("en", "sr"), controller.tracks.value.map { it.language })
        assertEquals("en", selected())
        controller.choose(TrackKind.AUDIO, controller.tracks.value.last().id)
        waitFor("the other language", 3_000) { selected() == "sr" }
        freeze(60_000)
        report("language after reconnecting: ${selected()}")
        assertEquals("sr", selected())
    }

    @Test fun a_missing_video_decoder_is_told_at_once() {
        controller.play(live("mpeg2"))
        val waited = waitFor("an end", 10_000) { state is Failed }
        report("MPEG-2 video: $state after $waited ms, ${streams("mpeg2").size} request")
        assertEquals(Failed(FailReason.UNSUPPORTED), state)
    }
}
