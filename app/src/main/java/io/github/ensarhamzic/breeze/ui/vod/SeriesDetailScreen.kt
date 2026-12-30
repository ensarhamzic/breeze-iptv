package io.github.ensarhamzic.breeze.ui.vod

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.ensarhamzic.breeze.R
import io.github.ensarhamzic.breeze.data.db.Episode
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.Watch
import io.github.ensarhamzic.breeze.data.episodeTitle
import io.github.ensarhamzic.breeze.data.isFinished
import io.github.ensarhamzic.breeze.data.resumeMs
import io.github.ensarhamzic.breeze.ui.lengthText
import io.github.ensarhamzic.breeze.ui.shell.Pictures
import io.github.ensarhamzic.breeze.ui.shell.Progress
import io.github.ensarhamzic.breeze.ui.shell.rowShape

private val stillSize = DpSize(112.dp, 63.dp)

/** About one series, with its episodes. */
@Composable
fun SeriesDetailScreen(
    model: DetailViewModel,
    pictures: Pictures,
    isWatched: Boolean,
    onPlay: (series: Item, episode: Episode, fromStart: Boolean) -> Unit,
    onBack: () -> Unit,
) = DetailPage(model, pictures, isWatched, onBack) { state ->
    val main = state.main
    val episode = main?.episode
    if (episode != null || state.asking == Asking.ASKING) {
        item("play") {
            val mark = episode?.let { stringResource(R.string.episode_mark, it.season, it.number) }
            val text = when {
                mark == null -> stringResource(R.string.play)
                main.resumeMs > 0 -> stringResource(R.string.resume_episode, mark)
                else -> stringResource(R.string.play_episode, mark)
            }
            MainButton(text, enabled = episode != null) { if (episode != null) onPlay(state.item, episode, false) }
        }
    }
    if (episode != null && main.resumeMs > 0) {
        item("from the beginning") { FromBeginning { onPlay(state.item, episode, true) } }
    }
    val hasEpisodes = state.seasons.isNotEmpty()
    if (state.asking == Asking.FAILED) {
        item("failed") {
            NotLoaded(stringResource(if (hasEpisodes) R.string.details_failed else R.string.episodes_failed), model::load)
        }
    }
    item("plot") { Plot(state, isShort = true) }
    item("cast") { Cast(state) }
    if (!hasEpisodes) {
        item("no episodes") { NoEpisodes(state.asking) }
        return@DetailPage
    }
    item("seasons") { Seasons(state, model::choose) }
    val shown = state.seasons[state.season].orEmpty()
    val hasStills = shown.any { it.picture != null }
    items(shown, { "episode ${it.key}" }, { "episode" }) {
        EpisodeRow(it, state.item.name, state.watches[it.key], hasStills, model, pictures) { onPlay(state.item, it, false) }
    }
}

@Composable
private fun NoEpisodes(asking: Asking) = Box(Modifier.fillMaxWidth().heightIn(min = 96.dp).padding(top = 16.dp), Alignment.Center) {
    when (asking) {
        Asking.ASKING -> {
            val opening = stringResource(R.string.opening)
            CircularProgressIndicator(
                Modifier.size(32.dp).semantics { contentDescription = opening },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Asking.DONE -> Text(
            stringResource(R.string.no_episodes),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
        // Said above, with a way to try again.
        Asking.FAILED -> Unit
    }
}

@Composable
private fun Seasons(state: DetailState, onChoose: (Int) -> Unit) {
    val all = state.seasons.keys.toList()
    val list = rememberLazyListState(initialFirstVisibleItemIndex = all.indexOf(state.season).coerceAtLeast(0))
    LazyRow(Modifier.padding(top = 16.dp, bottom = 4.dp), list, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(all, { it }) { season ->
            FilterChip(
                season == state.season,
                { onChoose(season) },
                { Text(if (season == 0) stringResource(R.string.specials) else stringResource(R.string.season, season)) },
                shape = rowShape,
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.onSurface,
                    selectedLabelColor = MaterialTheme.colorScheme.surface,
                ),
            )
        }
    }
}

@Composable
private fun EpisodeRow(
    episode: Episode,
    series: String,
    watch: Watch?,
    hasStills: Boolean,
    model: DetailViewModel,
    pictures: Pictures,
    onPlay: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val urls by model.urls.collectAsStateWithLifecycle()
    val title = episodeTitle(episode, series)
    val name = when {
        title == null -> stringResource(R.string.episode_number, episode.number)
        episode.number == 0 -> title
        else -> stringResource(R.string.episode_named, episode.number, title)
    }
    val isWatched = watch?.isFinished == true
    val progress = watch?.takeIf { it.resumeMs > 0 }?.let { it.positionMs.toFloat() / it.durationMs }
    val status = when {
        isWatched -> stringResource(R.string.watched)
        progress != null -> stringResource(R.string.percent_watched, (progress * 100).toInt())
        else -> null
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(rowShape)
            .clickable(onClickLabel = stringResource(R.string.play), onClick = onPlay)
            .semantics { if (status != null) stateDescription = status }
            .heightIn(min = 56.dp)
            .padding(vertical = 8.dp),
        Arrangement.spacedBy(12.dp),
        Alignment.CenterVertically,
    ) {
        // Their names begin at the same place, with a picture or without.
        if (hasStills) {
            Poster(episode.number.toString(), episode.picture?.let { urls?.reveal(it) }, pictures, stillSize, Modifier.size(stillSize))
        }
        Column(Modifier.weight(1f)) {
            Text(
                name,
                color = if (isWatched) colors.onSurfaceVariant else colors.onSurface,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium,
            )
            episode.durationSec?.let {
                Text(lengthText(it * 1_000L), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            if (progress != null) Progress(progress)
        }
        if (isWatched) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(22.dp), tint = colors.onSurfaceVariant)
    }
}
