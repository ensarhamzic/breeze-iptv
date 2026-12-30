package io.github.ensarhamzic.breeze.playback

/** After so many failures in a row it is time to give up. */
internal val RETRIES get() = delays.size

private val delays = longArrayOf(1_000, 2_000, 4_000, 8_000, 15_000)

/** How long to wait before retry number [attempt], counted from 1. Null when it is time to give up. */
fun retryDelayMs(attempt: Int): Long? = delays.getOrNull(attempt - 1)
