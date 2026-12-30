package io.github.ensarhamzic.breeze.data.xtream

import java.io.IOException

data class XtreamLogin(val server: String, val username: String, val password: String) {
    /** The server is as private as the name and password. */
    override fun toString() = "XtreamLogin(hidden)"
}

/** [expiresAt] is in epoch milliseconds, null if the account does not expire. */
data class Account(
    val expiresAt: Long?,
    val maxConnections: Int?,
    val liveExt: String,
    /** The time zone the server gives its times in, by a name that [java.time.ZoneId] knows, or null if that is not known. */
    val timeZone: String? = null,
)

/** A channel, movie or series. [name] is empty if the server sent none. */
data class XtreamItem(
    val key: String,
    val name: String,
    val logo: String?,
    val categoryKey: String?,
    val epgId: String?,
    val ext: String?,
    /** For how many days past programs can be watched. Null if they can't be. */
    val archiveDays: Int? = null,
)

data class XtreamCategory(val key: String, val name: String)

/** A program of one channel. The times are in epoch milliseconds. */
data class ShortProgramme(val start: Long, val stop: Long, val title: String)

data class MovieInfo(
    val plot: String?,
    val genre: String?,
    val year: String?,
    val durationSec: Int?,
    val backdrop: String?,
    val cast: String? = null,
    /** From 0.1 to 10.0, with one decimal. */
    val rating: String? = null,
)

data class SeriesInfo(
    val plot: String?,
    val genre: String?,
    val episodes: List<XtreamEpisode>,
    val year: String? = null,
    val cast: String? = null,
    val rating: String? = null,
)

data class XtreamEpisode(
    val key: String,
    val season: Int,
    val number: Int,
    val name: String,
    val ext: String?,
    val durationSec: Int? = null,
    val picture: String? = null,
)

enum class LoadError {
    BAD_LOGIN,
    EXPIRED,
    UNREACHABLE,
    NOT_A_PLAYLIST,
    INTERRUPTED,

    /** The list could not be saved on the device, most likely because it is full. */
    STORAGE,
}

/** Has no cause and no detail, because those could quote the address and with it the login. */
class LoadException(val error: LoadError) : IOException(error.name)
