package io.github.ensarhamzic.breeze.ui.shell

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import coil3.ImageLoader

private const val DEAD_FOR = 10 * 60_000L
private const val MAX_DEAD = 2_000

/**
 * Loads logos and pictures, and remembers for a while which ones cannot be loaded, so that scrolling
 * past them again does not ask for them again.
 */
class Pictures(val loader: ImageLoader, private val clock: () -> Long = System::currentTimeMillis) {
    /** When each address failed, the oldest first. They can hold a login, so they are never logged. */
    private val dead = LinkedHashMap<String, Long>()

    /** What each loaded logo needs behind it. */
    internal val tones = LogoTones()

    /** Changes when everything that failed may be tried again. */
    var chance by mutableIntStateOf(0)
        private set

    fun died(address: String): Unit = synchronized(dead) {
        dead.remove(address)
        dead[address] = clock()
        if (dead.size > MAX_DEAD) dead.remove(dead.keys.first())
    }

    fun isDead(address: String): Boolean = synchronized(dead) {
        val since = dead[address] ?: return false
        if (clock() - since < DEAD_FOR) return true
        dead.remove(address)
        false
    }

    /** For when a refresh begins or the network is back. */
    fun forgetDead(): Unit = synchronized(dead) {
        dead.clear()
        chance++
    }
}
