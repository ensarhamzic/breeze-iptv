package io.github.ensarhamzic.breeze.ui.live

import android.content.Context
import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.ensarhamzic.breeze.R
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.Programme
import io.github.ensarhamzic.breeze.ui.joined
import io.github.ensarhamzic.breeze.ui.shell.rowShape
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date
import kotlinx.coroutines.flow.Flow

/** The programs of [channel]. [playing] is the past one that is watched, and [onPlay] gets another one. */
@Composable
internal fun ProgramSheet(
    channel: Item,
    programs: (Item) -> Flow<Programs>,
    onPlay: (Programme) -> Unit,
    onClosed: () -> Unit,
    playing: Programme? = null,
) = Sheet(onClosed) { close ->
    // As high as it can be, so that it does not jump when more arrives.
    Column(Modifier.fillMaxHeight(0.92f).padding(horizontal = 18.dp)) {
        Text(
            channel.name,
            Modifier.semantics { heading() },
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
        )
        ProgramList(channel, programs, playing, Modifier.padding(top = 8.dp)) { close { onPlay(it) } }
    }
}

/** By day, and opened at the one that is on. */
@Composable
internal fun ProgramList(
    channel: Item,
    programs: (Item) -> Flow<Programs>,
    playing: Programme?,
    modifier: Modifier = Modifier,
    onPlay: (Programme) -> Unit,
) {
    val found by remember(channel.playlistId, channel.key) { programs(channel) }.collectAsStateWithLifecycle(null)
    val known = found
    if (known == null || known.all.isEmpty()) return NoPrograms(isLoading = known == null || known.isAsking, modifier)

    val zone = ZoneId.systemDefault()
    val days = remember(known.all, zone) { known.all.groupBy { Instant.ofEpochMilli(it.start).atZone(zone).toLocalDate() } }
    val today = Instant.ofEpochMilli(known.at).atZone(zone).toLocalDate()
    val list = rememberLazyListState(remember { placeOfNow(days, known.at) })
    val context = LocalContext.current
    val format = remember(context) { DateFormat.getTimeFormat(context) }
    LazyColumn(modifier.fillMaxWidth(), list, PaddingValues(bottom = 12.dp)) {
        for ((day, all) in days) {
            stickyHeader(day.toEpochDay(), "day") { DayHeader(dayText(context, day, today, zone)) }
            items(all, { "${it.start}" }, { "program" }) { program ->
                val isOn = program.start <= known.at && program.stop > known.at
                ProgramRow(
                    program, format.format(Date(program.start)), isOn,
                    isPlaying = playing?.start == program.start,
                    onPlay = if (known.canPlay(program)) ({ onPlay(program) }) else null,
                )
            }
        }
    }
}

/** Which line to begin with, so that what is on is near the top and a little of what is over is seen too. */
private fun placeOfNow(days: Map<LocalDate, List<Programme>>, at: Long): Int {
    var place = 0
    for (all in days.values) {
        val now = all.indexOfFirst { it.stop > at }
        if (now >= 0) return (place + 1 + now - 2).coerceAtLeast(0)
        place += 1 + all.size
    }
    return (place - 2).coerceAtLeast(0)
}

@Composable
private fun dayText(context: Context, day: LocalDate, today: LocalDate, zone: ZoneId): String = when (day) {
    today -> stringResource(R.string.today)
    today.minusDays(1) -> stringResource(R.string.yesterday)
    today.plusDays(1) -> stringResource(R.string.tomorrow)
    else -> DateUtils.formatDateTime(
        context, day.atStartOfDay(zone).toInstant().toEpochMilli(),
        DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_NO_YEAR,
    )
}

@Composable
private fun DayHeader(text: String) = Text(
    text,
    // Rows go by behind it.
    Modifier
        .fillMaxWidth()
        .background(MaterialTheme.colorScheme.surface)
        .padding(horizontal = 4.dp, vertical = 10.dp)
        .semantics { heading() },
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    fontWeight = FontWeight.SemiBold,
    style = MaterialTheme.typography.bodySmall,
)

/** Without [onPlay] it only says what is on then. */
@Composable
private fun ProgramRow(program: Programme, time: String, isOn: Boolean, isPlaying: Boolean, onPlay: (() -> Unit)?) {
    val colors = MaterialTheme.colorScheme
    val tap = if (onPlay == null) {
        Modifier.semantics(mergeDescendants = true) {}
    } else {
        Modifier.clickable(onClickLabel = stringResource(R.string.play), role = Role.Button, onClick = onPlay)
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(rowShape)
            .then(if (isPlaying) Modifier.background(colors.surfaceVariant) else Modifier)
            .then(tap)
            .semantics { if (isPlaying) selected = true }
            .heightIn(min = 48.dp)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        Arrangement.spacedBy(12.dp),
        Alignment.CenterVertically,
    ) {
        Text(
            time,
            Modifier.widthIn(min = 52.dp),
            color = colors.onSurfaceVariant,
            maxLines = 1,
            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
        )
        Column(Modifier.weight(1f)) {
            Text(
                program.title,
                color = when {
                    isOn -> colors.primary
                    onPlay == null -> colors.onSurfaceVariant
                    else -> colors.onSurface
                },
                fontWeight = if (isOn) FontWeight.Bold else FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium,
            )
            if (isOn) {
                Text(
                    joined(listOf(stringResource(R.string.now), if (onPlay == null) null else stringResource(R.string.watch_from_start))),
                    color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        if (onPlay != null) Icon(painterResource(R.drawable.ic_play), null, Modifier.size(20.dp), tint = colors.onSurfaceVariant)
    }
}

@Composable
private fun NoPrograms(isLoading: Boolean, modifier: Modifier) = Box(
    modifier.fillMaxWidth().padding(vertical = 24.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
    Alignment.Center,
) {
    if (isLoading) {
        val opening = stringResource(R.string.opening)
        CircularProgressIndicator(
            Modifier.size(32.dp).semantics { contentDescription = opening },
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    } else {
        Text(
            stringResource(R.string.no_programs),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}
