package io.github.ensarhamzic.breeze.ui

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.github.ensarhamzic.breeze.R
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The clock that the person uses. The app knows it and not the screen, which is always in English: without
 * a choice in the settings of the phone it depends on the language.
 */
internal fun clockPattern(context: Context): String =
    if (DateFormat.is24HourFormat(context.applicationContext)) "HH:mm" else "h:mm a"

/** Such as 20:00 or 8:00 PM. */
internal fun timeText(context: Context, time: Long): String =
    Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern(clockPattern(context), Locale.ENGLISH))

private val dayFormat = DateTimeFormatter.ofPattern("EEEE, MMMM d", Locale.ENGLISH)

/** Such as Monday, December 28. */
internal fun dayName(day: LocalDate): String = dayFormat.format(day)

/** Such as 1 h 52 min. Never less than a minute. */
@Composable
internal fun lengthText(ms: Long): String {
    val minutes = ((ms + 30_000) / 60_000).toInt().coerceAtLeast(1)
    val hours = minutes / 60
    val rest = minutes % 60
    return when {
        hours == 0 -> stringResource(R.string.minutes, rest)
        rest == 0 -> stringResource(R.string.hours, hours)
        else -> stringResource(R.string.hours_minutes, hours, rest)
    }
}

/** Such as 42:10 or 1:02:10. */
internal fun clockText(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1_000
    val hours = seconds / 3_600
    val minutes = seconds / 60 % 60
    return if (hours > 0) {
        String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds % 60)
    } else {
        String.format(Locale.ROOT, "%d:%02d", minutes, seconds % 60)
    }
}

/** What there is of [parts], with dots between them. */
@Composable
internal fun joined(parts: List<String?>): String =
    parts.filterNot { it.isNullOrBlank() }.filterNotNull().let { found ->
        var text = found.firstOrNull().orEmpty()
        for (part in found.drop(1)) text = stringResource(R.string.and_also, text, part)
        text
    }
