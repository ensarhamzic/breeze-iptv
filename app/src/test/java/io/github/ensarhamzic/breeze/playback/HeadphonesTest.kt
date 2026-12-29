package io.github.ensarhamzic.breeze.playback

import android.app.Application
import android.content.Intent
import android.media.AudioManager
import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class HeadphonesTest {
    private val app: Application = RuntimeEnvironment.getApplication()

    private fun unplug() {
        app.sendBroadcast(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun unplugging_is_told_only_while_watching() {
        var times = 0
        val headphones = AndroidHeadphones(app)
        unplug()
        headphones.stop()
        headphones.watch { times++ }
        unplug()
        assertEquals(1, times)
        headphones.stop()
        unplug()
        assertEquals(1, times)
        headphones.watch { times++ }
        unplug()
        assertEquals(2, times)
        headphones.stop()
    }
}
