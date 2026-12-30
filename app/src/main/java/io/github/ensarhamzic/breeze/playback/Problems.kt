package io.github.ensarhamzic.breeze.playback

import androidx.annotation.OptIn
import androidx.media3.common.ParserException
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.Log
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
import androidx.media3.exoplayer.mediacodec.MediaCodecRenderer.DecoderInitializationException
import java.net.UnknownServiceException

internal fun Throwable.causes(): Sequence<Throwable> = generateSequence(this) { it.cause }.take(10)

/** [canSeek] if the player knows the places in the content all the same. */
internal class PastEnd(val canSeek: Boolean)

/** The codes for errors of the network and of what came from it. */
private val ABOUT_CONTENT = PlaybackException.ERROR_CODE_IO_UNSPECIFIED until PlaybackException.ERROR_CODE_DECODER_INIT_FAILED

/**
 * What an error of the player means. The error itself holds the address, so it goes no further than
 * this. [sawPlaylist] says whether the content began like a playlist, and [pastEnd] is null unless
 * something behind the end of the content was asked for.
 */
@OptIn(UnstableApi::class)
internal fun problemOf(error: PlaybackException, container: Container, sawPlaylist: Boolean, pastEnd: PastEnd? = null): Problem {
    val causes = error.causes()
    // Media3 wraps what OkHttp throws once more than it unwraps, so its code for this can't be relied on.
    if (causes.any { it is UnknownServiceException && it.message.orEmpty().startsWith("CLEARTEXT") }) {
        return Problem(FailReason.UNREACHABLE, forGood = true)
    }
    if (causes.any { it is RangeIgnoredException }) return Problem(FailReason.UNSUPPORTED, onlyFromStart = true)
    if (pastEnd != null && error.errorCode in ABOUT_CONTENT) {
        // Where to find its places was at the end, and that is missing. It can still be read from its start.
        return if (pastEnd.canSeek) Problem(FailReason.LOST) else Problem(FailReason.UNREACHABLE, onlyFromStart = true)
    }
    causes.firstNotNullOfOrNull { it as? InvalidResponseCodeException }?.let {
        return Problem(FailReason.REFUSED, isMissing = it.responseCode == 404 || it.responseCode == 410)
    }

    return when (error.errorCode) {
        PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED -> Problem(FailReason.UNREACHABLE, forGood = true)

        // Often just a page that says the account is in use, so it is retried.
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ->
            Problem(FailReason.UNSUPPORTED, tryAs = Container.HLS.takeIf { sawPlaylist && container != it })
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ->
            Problem(FailReason.UNSUPPORTED, tryAs = Container.PROGRESSIVE.takeIf { !sawPlaylist && container != it })

        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED -> {
            // With a name, there is a decoder that would not start, which can pass.
            val hasDecoder = causes.any { it is DecoderInitializationException && it.codecInfo != null }
            Problem(FailReason.UNSUPPORTED, forGood = !hasDecoder)
        }
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
        -> Problem(FailReason.UNSUPPORTED, forGood = true)

        in PlaybackException.ERROR_CODE_DRM_UNSPECIFIED..PlaybackException.ERROR_CODE_DRM_LICENSE_EXPIRED ->
            Problem(FailReason.UNSUPPORTED, forGood = true)

        else -> Problem(FailReason.UNREACHABLE)
    }
}

/**
 * Media3 logs whole errors, and their messages can hold addresses and lines of playlists. This keeps the
 * kind of each error and drops everything that could be a part of an address, in every kind of build.
 */
@OptIn(UnstableApi::class)
internal fun installQuietMediaLog() = Log.setLogger(QuietLogger)

private val addressPart = Regex("""\S*[/?=&@%]\S*""")

@OptIn(UnstableApi::class)
private object QuietLogger : Log.Logger {
    override fun d(tag: String, message: String, throwable: Throwable?) {
        android.util.Log.d(tag, clean(message, throwable))
    }

    override fun i(tag: String, message: String, throwable: Throwable?) {
        android.util.Log.i(tag, clean(message, throwable))
    }

    override fun w(tag: String, message: String, throwable: Throwable?) {
        android.util.Log.w(tag, clean(message, throwable))
    }

    override fun e(tag: String, message: String, throwable: Throwable?) {
        android.util.Log.e(tag, clean(message, throwable))
    }

    private fun clean(message: String, throwable: Throwable?): String =
        message.replace(addressPart, "...") +
            throwable?.causes().orEmpty().joinToString("") { " < " + nameOf(it) }

    private fun nameOf(error: Throwable): String = error.javaClass.simpleName + when (error) {
        is PlaybackException -> "(${error.errorCodeName})"
        is InvalidResponseCodeException -> "(${error.responseCode})"
        is ParserException -> "(${error.dataType})"
        else -> ""
    }
}
