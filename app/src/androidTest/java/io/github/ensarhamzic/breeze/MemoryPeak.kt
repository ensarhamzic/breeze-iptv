package io.github.ensarhamzic.breeze

import android.os.Debug
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

internal const val MEGABYTE = 1024.0 * 1024.0

/**
 * Samples the used Java heap plus the allocated native heap, where SQLite keeps its pages, every
 * 20 ms, and compares the highest sum with the one before. Garbage that has not been collected
 * yet and the local server count too, so the real need is lower.
 */
internal class MemoryPeak {
    private val before: Long
    private val peak = AtomicLong()
    @Volatile private var running = true
    private val sampling: Thread

    init {
        repeat(2) {
            Runtime.getRuntime().gc()
            Thread.sleep(200)
        }
        before = used()
        sampling = thread {
            while (running) {
                peak.set(maxOf(peak.get(), used()))
                Thread.sleep(20)
            }
        }
    }

    fun stop(): Double {
        running = false
        sampling.join()
        return (peak.get() - before) / MEGABYTE
    }

    private fun used() = Runtime.getRuntime().run { totalMemory() - freeMemory() } +
        Debug.getNativeHeapAllocatedSize()
}
