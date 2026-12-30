package io.github.ensarhamzic.breeze.ui.live

import android.content.Context
import android.content.res.Resources
import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.ensarhamzic.breeze.R
import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.refresh.Shrunk
import io.github.ensarhamzic.breeze.ui.text
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Says above a list, which stays usable, that something went wrong with the new one. */
@Composable
internal fun NoticeBar(notice: Notice?, now: () -> Long, onRetry: () -> Unit, onUse: () -> Unit, onKeep: () -> Unit, side: Dp = 18.dp) {
    val colors = MaterialTheme.colorScheme
    val card = if (notice == null) {
        Modifier
    } else {
        Modifier.padding(start = side, end = side, bottom = 8.dp)
            .background(colors.surface, RoundedCornerShape(14.dp))
            .padding(start = 14.dp, top = 12.dp, end = 14.dp, bottom = 12.dp)
    }
    Column(card.fillMaxWidth()) {
        // Always there, because a screen reader announces a change in it, not its arrival.
        Box(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
            when (notice) {
                null -> Unit
                is Notice.Failed -> Column {
                    val context = LocalContext.current
                    Text(
                        if (notice.updatedAt == null) {
                            stringResource(R.string.not_all_loaded)
                        } else {
                            stringResource(R.string.not_updated_since, shortTime(context, notice.updatedAt, now()))
                        },
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        stringResource(notice.error.text),
                        color = colors.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                is Notice.Smaller -> Text(
                    smallerText(LocalResources.current, notice.types),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        if (notice != null) {
            FlowRow(Modifier.padding(top = 10.dp), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
                when (notice) {
                    is Notice.Failed -> QuietButton(stringResource(R.string.retry), onRetry)
                    is Notice.Smaller -> {
                        QuietButton(stringResource(R.string.use_new_list), onUse)
                        QuietButton(stringResource(R.string.keep_current_list), onKeep)
                    }
                }
            }
        }
    }
}

/** A button that is not the main thing on the screen, so not orange. */
@Composable
internal fun QuietButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) = Button(
    onClick,
    modifier.heightIn(min = 48.dp),
    shape = RoundedCornerShape(14.dp),
    colors = ButtonDefaults.buttonColors(
        containerColor = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ),
) {
    Text(text, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
}

/** Says for every type that shrank how many items it has now and before, in one sentence. */
internal fun smallerText(resources: Resources, types: List<Shrunk>): String {
    val parts = types.map { (type, before, after) ->
        val items = when (type) {
            ItemType.LIVE -> R.plurals.channels
            ItemType.MOVIE -> R.plurals.movies
            ItemType.SERIES -> R.plurals.series
        }
        resources.getString(R.string.smaller_part, resources.getQuantityString(items, after, after), before)
    }
    val all = parts.reduceIndexed { index, joined, part ->
        resources.getString(if (index == parts.lastIndex) R.string.join_last else R.string.join_more, joined, part)
    }
    return resources.getString(R.string.smaller_list, all)
}

/**
 * [time] with the date only if that is not today, and the year only if that is not this one. The
 * clock is the one the person uses; the rest is in the language of the app.
 */
internal fun shortTime(
    context: Context,
    time: Long,
    now: Long,
    zone: ZoneId = ZoneId.systemDefault(),
): String {
    val moment = Instant.ofEpochMilli(time).atZone(zone)
    val today = Instant.ofEpochMilli(now).atZone(zone)
    val pattern = when {
        moment.toLocalDate() == today.toLocalDate() -> ""
        moment.year == today.year -> "d MMM, "
        else -> "d MMM yyyy, "
    } + if (DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm a"
    return moment.format(DateTimeFormatter.ofPattern(pattern, Locale.ENGLISH))
}
