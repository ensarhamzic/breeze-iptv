package io.github.ensarhamzic.breeze.ui

import androidx.annotation.StringRes
import io.github.ensarhamzic.breeze.R
import io.github.ensarhamzic.breeze.data.xtream.LoadError

/** What to tell the person, on every screen. */
@get:StringRes
val LoadError.text: Int
    get() = when (this) {
        LoadError.BAD_LOGIN -> R.string.error_bad_login
        LoadError.EXPIRED -> R.string.error_expired
        LoadError.UNREACHABLE -> R.string.error_unreachable
        LoadError.NOT_A_PLAYLIST -> R.string.error_not_a_playlist
        LoadError.INTERRUPTED -> R.string.error_interrupted
        LoadError.STORAGE -> R.string.error_storage
    }
