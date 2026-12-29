package io.github.ensarhamzic.breeze.playback

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper

enum class FocusAnswer {
    GRANTED,

    /** Something like a call has the sound. [FocusChange.GAINED] follows when it is over. */
    LATER,

    REFUSED,
}

enum class FocusChange {
    GAINED,

    /** For a moment, as during a call. */
    LOST_FOR_NOW,

    /** Another app plays now, and nothing more will be said. */
    LOST,
}

/**
 * The right to be heard. Kept apart from the player, because the player gives it up whenever a stream
 * fails, and then nobody says when a call has ended. All calls and changes are on the main thread.
 */
interface SoundFocus {
    /** After [release] nothing is sent to [changes]. */
    fun request(changes: (FocusChange) -> Unit): FocusAnswer

    fun release()
}

class AndroidSoundFocus(context: Context) : SoundFocus {
    private val manager = context.getSystemService(AudioManager::class.java)
    private var held: AudioFocusRequest? = null

    override fun request(changes: (FocusChange) -> Unit): FocusAnswer {
        release()
        lateinit var request: AudioFocusRequest
        // Android lowers the sound by itself for something short, so that is not among these.
        val listener = AudioManager.OnAudioFocusChangeListener { change ->
            if (held !== request) return@OnAudioFocusChangeListener
            when (change) {
                AudioManager.AUDIOFOCUS_GAIN -> changes(FocusChange.GAINED)
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> changes(FocusChange.LOST_FOR_NOW)
                AudioManager.AUDIOFOCUS_LOSS -> changes(FocusChange.LOST)
            }
        }
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
            .build()
        request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attributes)
            .setAcceptsDelayedFocusGain(true)
            .setOnAudioFocusChangeListener(listener, Handler(Looper.getMainLooper()))
            .build()
        val answer = when (manager.requestAudioFocus(request)) {
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> FocusAnswer.GRANTED
            AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> FocusAnswer.LATER
            else -> FocusAnswer.REFUSED
        }
        if (answer != FocusAnswer.REFUSED) held = request
        return answer
    }

    override fun release() {
        held?.let(manager::abandonAudioFocusRequest)
        held = null
    }
}
