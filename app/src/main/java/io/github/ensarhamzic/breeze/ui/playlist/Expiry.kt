package io.github.ensarhamzic.breeze.ui.playlist

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import io.github.ensarhamzic.breeze.R
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** From how many days before the end the person is told. */
private const val WARN_DAYS = 7

/** Servers also send 0, or milliseconds where seconds belong. Such a date says nothing. */
private val believable = 2001..2100

/** When a subscription ends, as the calendar of the phone shows it. */
sealed interface Expiry {
    val date: LocalDate

    data class On(override val date: LocalDate) : Expiry

    /** So soon that it is worth a warning. With 0 [days] it is today. */
    data class Soon(override val date: LocalDate, val days: Int) : Expiry

    data class Over(override val date: LocalDate) : Expiry
}

/** Null if the server does not say it, or something that can't be right. */
fun expiryOf(expiresAt: Long?, now: Long, zone: ZoneId = ZoneId.systemDefault()): Expiry? {
    if (expiresAt == null || expiresAt !in 0..Instant.MAX.epochSecond) return null
    val date = Instant.ofEpochMilli(expiresAt).atZone(zone).toLocalDate()
    if (date.year !in believable) return null
    if (expiresAt <= now) return Expiry.Over(date)
    val days = ChronoUnit.DAYS.between(Instant.ofEpochMilli(now).atZone(zone).toLocalDate(), date)
    return if (days <= WARN_DAYS) Expiry.Soon(date, days.toInt()) else Expiry.On(date)
}

private val dateFormat = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)

@Composable
internal fun expiryText(expiry: Expiry): String = when (expiry) {
    is Expiry.On -> stringResource(R.string.expires_on, dateFormat.format(expiry.date))
    is Expiry.Over -> stringResource(R.string.expired_on, dateFormat.format(expiry.date))
    is Expiry.Soon -> when (expiry.days) {
        0 -> stringResource(R.string.expires_today)
        1 -> stringResource(R.string.expires_tomorrow)
        else -> pluralStringResource(R.plurals.expires_in, expiry.days, expiry.days)
    }
}

/** Only if there is something to do about it. */
@Composable
internal fun expiryWarning(expiresAt: Long?, now: Long): String? = when (expiryOf(expiresAt, now)) {
    null, is Expiry.On -> null
    is Expiry.Over -> stringResource(R.string.subscription_expired)
    is Expiry.Soon -> expiryText(expiryOf(expiresAt, now)!!)
}
