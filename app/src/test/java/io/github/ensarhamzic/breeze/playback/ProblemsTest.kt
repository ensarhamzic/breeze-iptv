package io.github.ensarhamzic.breeze.playback

import android.net.Uri
import androidx.media3.common.Format
import androidx.media3.common.ParserException
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.Log
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource.HttpDataSourceException
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
import androidx.media3.exoplayer.mediacodec.MediaCodecRenderer.DecoderInitializationException
import androidx.media3.exoplayer.source.BehindLiveWindowException
import androidx.media3.exoplayer.source.UnrecognizedInputFormatException
import io.github.ensarhamzic.breeze.playback.FailReason.LOST
import io.github.ensarhamzic.breeze.playback.FailReason.REFUSED
import io.github.ensarhamzic.breeze.playback.FailReason.UNREACHABLE
import io.github.ensarhamzic.breeze.playback.FailReason.UNSUPPORTED
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownServiceException
import java.util.concurrent.ExecutionException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLog

private const val ADDRESS = "http://demo:secret@example.test:8080/live/demo/secret/1.ts"

@RunWith(RobolectricTestRunner::class)
class ProblemsTest {
    private val spec = DataSpec(Uri.parse(ADDRESS))

    private fun problem(cause: Throwable, code: Int, container: Container = Container.PROGRESSIVE, playlist: Boolean = false) =
        problemOf(PlaybackException("Source error", cause, code), container, playlist)

    private fun http(code: Int) = InvalidResponseCodeException(code, null, null, emptyMap(), spec, byteArrayOf())

    /** The way the OkHttp source wraps what OkHttp throws. */
    private fun loading(cause: IOException) =
        HttpDataSourceException.createForIOException(IOException(ExecutionException(cause)), spec, HttpDataSourceException.TYPE_OPEN)

    @Test fun answers_with_an_error_are_refusals_that_are_retried() {
        for (code in listOf(401, 403, 429, 500, 503, 512)) {
            assertEquals(Problem(REFUSED), problem(http(code), PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS))
        }
        for (code in listOf(404, 410)) {
            assertEquals(Problem(REFUSED, isMissing = true), problem(http(code), PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS))
        }
    }

    @Test fun lost_connections_and_broken_content_are_retried() {
        assertEquals(Problem(UNREACHABLE), problem(loading(SocketTimeoutException()), PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
        assertEquals(Problem(UNREACHABLE), problem(loading(IOException("reset")), PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
        assertEquals(Problem(UNREACHABLE), problem(BehindLiveWindowException(), PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW))
        assertEquals(
            Problem(UNREACHABLE),
            problem(ParserException.createForMalformedContainer("x", null), PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED),
        )
        assertEquals(Problem(UNREACHABLE), problem(IllegalStateException(), PlaybackException.ERROR_CODE_DECODING_FAILED))
    }

    @Test fun blocked_plain_http_is_not_retried() {
        val blocked = loading(UnknownServiceException("CLEARTEXT communication to example.test not permitted by network security policy"))
        assertEquals(Problem(UNREACHABLE, forGood = true), problem(blocked, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
    }

    @Test fun a_missing_decoder_is_not_retried_but_a_busy_one_is() {
        val format = Format.Builder().setSampleMimeType("video/hevc").build()
        val missing = DecoderInitializationException(format, null, false, -49999)
        assertEquals(Problem(UNSUPPORTED, forGood = true), problem(missing, PlaybackException.ERROR_CODE_DECODER_INIT_FAILED))
        assertEquals(Problem(UNREACHABLE), problem(IllegalStateException(), PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED))
        assertEquals(
            Problem(UNSUPPORTED, forGood = true),
            problem(IllegalStateException(), PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED),
        )
        assertEquals(Problem(UNSUPPORTED, forGood = true), problem(IllegalStateException(), PlaybackException.ERROR_CODE_DRM_SCHEME_UNSUPPORTED))
    }

    @Test fun content_that_is_a_playlist_after_all_is_tried_as_one() {
        val unknown = UnrecognizedInputFormatException("None of the extractors", Uri.parse(ADDRESS), emptyList())
        val code = PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED
        assertEquals(Problem(UNSUPPORTED, tryAs = Container.HLS), problem(unknown, code, playlist = true))
        assertEquals(Problem(UNSUPPORTED), problem(unknown, code))
    }

    @Test fun a_playlist_address_with_a_stream_behind_it_is_tried_as_a_stream() {
        val malformed = ParserException.createForMalformedManifest("Input does not start with the #EXTM3U header.", null)
        val code = PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED
        assertEquals(Problem(UNSUPPORTED, tryAs = Container.PROGRESSIVE), problem(malformed, code, Container.HLS))
        assertEquals(Problem(UNSUPPORTED), problem(malformed, code, Container.HLS, playlist = true))
    }

    @Test fun a_server_that_ignores_the_place_is_asked_from_the_start() {
        assertEquals(
            Problem(UNSUPPORTED, onlyFromStart = true),
            problem(loading(RangeIgnoredException()), PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED),
        )
    }

    /** The table of places in an mkv is usually its last part. */
    @Test fun a_movie_whose_last_part_is_missing_is_tried_without_it() {
        val code = PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
        fun after(cause: Throwable, code: Int, canSeek: Boolean) =
            problemOf(PlaybackException("Source error", cause, code), Container.PROGRESSIVE, false, PastEnd(canSeek))
        assertEquals(Problem(UNREACHABLE, onlyFromStart = true), after(http(416), code, canSeek = false))
        // An exact cut looks like an empty rest instead.
        val empty = ParserException.createForMalformedContainer("x", null)
        assertEquals(
            Problem(UNREACHABLE, onlyFromStart = true),
            after(empty, PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED, canSeek = false),
        )
        assertEquals("It has its table, only the movie is cut", Problem(LOST), after(http(416), code, canSeek = true))
        val decoder = after(IllegalStateException(), PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED, canSeek = false)
        assertEquals("That has nothing to do with it", Problem(UNSUPPORTED, forGood = true), decoder)
    }

    @Test fun nothing_of_the_address_is_logged() {
        ShadowLog.clear()
        installQuietMediaLog()
        val error = PlaybackException("Failed $ADDRESS", IOException("line $ADDRESS", http(403)), PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
        Log.e("Test", "Playback error", error)
        Log.w("Test", "Loading $ADDRESS failed")
        Log.i("Test", "/live/demo/secret/1.ts", error)
        Log.d("Test", "user=demo&pass=secret", error)
        val written = ShadowLog.getLogs().filter { it.tag == "Test" }
        assertEquals(4, written.size)
        for (line in written) {
            assertEquals(null, line.throwable)
            assertFalse(line.msg, listOf("demo", "secret", "example").any { it in line.msg })
        }
        // Still says what went wrong.
        assertTrue(written[0].msg, "Playback error" in written[0].msg && "403" in written[0].msg)
    }
}
