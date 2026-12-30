package io.github.ensarhamzic.breeze.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.ensarhamzic.breeze.R
import io.github.ensarhamzic.breeze.data.Aspect
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.Programme
import io.github.ensarhamzic.breeze.playback.Track
import io.github.ensarhamzic.breeze.playback.TrackKind
import io.github.ensarhamzic.breeze.ui.live.ProgramList
import io.github.ensarhamzic.breeze.ui.live.Programs
import io.github.ensarhamzic.breeze.ui.shell.rowShape
import java.util.Locale
import kotlinx.coroutines.flow.Flow

/** Codes that say there is no language, or none in particular. */
private val noLanguage = setOf("", "und", "mis", "mul", "zxx")

/** The language in English, or null if [code] names none that is known. */
private fun languageName(code: String?): String? {
    if (code == null || code.lowercase() in noLanguage) return null
    val locale = Locale.forLanguageTag(code)
    // What is not known comes back as it is.
    return locale.getDisplayLanguage(Locale.ENGLISH).takeIf { it.isNotEmpty() && !it.equals(locale.language, ignoreCase = true) }
}

/** What to call each of [tracks], which are all of one kind. [numbered] gives the name for a number. */
internal fun trackNames(tracks: List<Track>, numbered: (Int) -> String): List<String> {
    val labels = tracks.map { it.label?.trim()?.ifEmpty { null } }
    val languages = tracks.map { languageName(it.language) }
    return tracks.indices.map { i ->
        val number = numbered(i + 1)
        val language = languages[i] ?: return@map labels[i] ?: number
        if (languages.count { it == language } == 1) language else "$language (${labels[i] ?: number})"
    }
}

/** One line of a [ChoiceSheet]. [note] says why it can't be chosen. */
internal class Choice(val name: String, val isChosen: Boolean, val note: String? = null, val choose: () -> Unit)

/** The sound tracks or subtitles there are. Subtitles can also be off. */
@Composable
internal fun TrackSheet(kind: TrackKind, tracks: List<Track>, onChoose: (id: String?) -> Unit, onClosed: () -> Unit) {
    val resources = LocalResources.current
    val ofKind = tracks.filter { it.kind == kind }
    val names = remember(ofKind.map { it.language to it.label }) { trackNames(ofKind) { resources.getString(R.string.track, it) } }
    val unavailable = stringResource(R.string.track_unavailable)
    val choices = ofKind.mapIndexed { i, track ->
        Choice(names[i], track.selected, unavailable.takeIf { !track.playable }) { onChoose(track.id) }
    }
    if (kind == TrackKind.AUDIO) {
        ChoiceSheet(stringResource(R.string.audio), choices, onClosed)
    } else {
        val off = Choice(stringResource(R.string.track_off), ofKind.none { it.selected }) { onChoose(null) }
        ChoiceSheet(stringResource(R.string.subtitles), listOf(off) + choices, onClosed)
    }
}

@Composable
internal fun AspectSheet(current: Aspect, onChoose: (Aspect) -> Unit, onClosed: () -> Unit) {
    val choices = Aspect.entries.map { aspect ->
        val name = when (aspect) {
            Aspect.FIT -> R.string.aspect_fit
            Aspect.FILL -> R.string.aspect_fill
            Aspect.ZOOM -> R.string.aspect_zoom
        }
        Choice(stringResource(name), aspect == current) { onChoose(aspect) }
    }
    ChoiceSheet(stringResource(R.string.aspect_ratio), choices, onClosed)
}

@Composable
private fun ChoiceSheet(title: String, choices: List<Choice>, onClosed: () -> Unit) = PicturePanel(
    title, onClosed, Modifier.verticalScroll(rememberScrollState()), Modifier.selectableGroup(),
) { for (choice in choices) ChoiceRow(choice, onClosed) }

/** What is on [channel], while its picture fills the screen. */
@Composable
internal fun ProgramPanel(
    channel: Item, programs: (Item) -> Flow<Programs>, playing: Programme?, onPlay: (Programme) -> Unit, onClosed: () -> Unit,
) = PicturePanel(channel.name, onClosed) {
    ProgramList(channel, programs, playing) {
        onPlay(it)
        onClosed()
    }
}

/**
 * A panel from the bottom of the picture. Not a window of its own like the other panels, because that
 * would bring the bars of Android back over a full screen. [scroll] is for what does not scroll by itself.
 */
@Composable
private fun PicturePanel(
    title: String, onClosed: () -> Unit, scroll: Modifier = Modifier, group: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit,
) = Box(Modifier.fillMaxSize()) {
    // A tap next to the panel closes it. With a screen reader Back does.
    Box(Modifier.matchParentSize().pointerInput(Unit) { detectTapGestures { onClosed() } })
    Column(
        Modifier
            .align(Alignment.BottomCenter)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .padding(top = 16.dp)
            .widthIn(max = 420.dp)
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
            // Nothing in here is a tap next to it.
            .pointerInput(Unit) { detectTapGestures {} }
            .semantics { paneTitle = title }
            .then(scroll)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
            .padding(start = 18.dp, top = 18.dp, end = 18.dp, bottom = 12.dp)
            .then(group),
    ) {
        Text(
            title,
            Modifier.padding(horizontal = 4.dp).semantics { heading() },
            color = MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.headlineSmall.copy(fontSize = 20.sp, lineHeight = 23.sp),
        )
        content()
    }
}

@Composable
internal fun ChoiceRow(choice: Choice, onClosed: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .clip(rowShape)
            .selectable(choice.isChosen, enabled = choice.note == null, role = Role.RadioButton) {
                choice.choose()
                onClosed()
            }
            .heightIn(min = 48.dp)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        Arrangement.spacedBy(12.dp),
        Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                choice.name,
                color = if (choice.note == null) colors.onSurface else colors.onSurfaceVariant,
                fontWeight = if (choice.isChosen) FontWeight.Bold else FontWeight.Medium,
                style = MaterialTheme.typography.bodyMedium,
            )
            if (choice.note != null) {
                Text(choice.note, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
        }
        if (choice.isChosen) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(20.dp), tint = colors.onSurface)
    }
}
