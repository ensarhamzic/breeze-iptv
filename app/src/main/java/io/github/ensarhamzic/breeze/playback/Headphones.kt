package io.github.ensarhamzic.breeze.playback

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager

/**
 * Says when headphones are unplugged and the phone would go on through its speaker. Kept apart from the
 * player, which only listens for this while a stream is open. All calls are on the main thread.
 */
interface Headphones {
    /** [unplugged] is called until [stop]. */
    fun watch(unplugged: () -> Unit)

    fun stop()
}

class AndroidHeadphones(private val context: Context) : Headphones {
    private var receiver: BroadcastReceiver? = null

    override fun watch(unplugged: () -> Unit) {
        stop()
        val watching = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (receiver === this && intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) unplugged()
            }
        }
        receiver = watching
        // Only Android itself can send this.
        context.registerReceiver(watching, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
    }

    override fun stop() {
        receiver?.let(context::unregisterReceiver)
        receiver = null
    }
}
