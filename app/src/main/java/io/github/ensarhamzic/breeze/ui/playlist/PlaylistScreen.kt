package io.github.ensarhamzic.breeze.ui.playlist

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.ensarhamzic.breeze.R
import io.github.ensarhamzic.breeze.data.RefreshEvery
import io.github.ensarhamzic.breeze.data.ThemeMode
import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.db.Playlist
import io.github.ensarhamzic.breeze.data.db.PlaylistKind
import io.github.ensarhamzic.breeze.data.refresh.GuideState
import io.github.ensarhamzic.breeze.data.refresh.RefreshState
import io.github.ensarhamzic.breeze.ui.joined
import io.github.ensarhamzic.breeze.ui.live.HiddenRow
import io.github.ensarhamzic.breeze.ui.live.NoticeBar
import io.github.ensarhamzic.breeze.ui.live.QuietButton
import io.github.ensarhamzic.breeze.ui.live.Sheet
import io.github.ensarhamzic.breeze.ui.live.shortTime
import io.github.ensarhamzic.breeze.ui.player.Choice
import io.github.ensarhamzic.breeze.ui.player.ChoiceRow
import io.github.ensarhamzic.breeze.ui.shell.TwoPane
import io.github.ensarhamzic.breeze.ui.shell.LocalIsWide
import io.github.ensarhamzic.breeze.ui.shell.rowShape
import java.time.Instant
import java.time.ZoneId

/** Wider than this, a label and its value are too far from each other. */
private val widest = 640.dp

private enum class Panel { HIDDEN, REFRESH, THEME }

/** Leads to the playlists and settings. It shows which playlist this is by the first letter of its name. */
@Composable
internal fun PlaylistButton(name: String, onOpen: () -> Unit) {
    val description = stringResource(R.string.open_settings, name)
    Box(
        Modifier
            .clip(rowShape)
            .clickable(role = Role.Button, onClick = onOpen)
            .semantics { contentDescription = description }
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp),
        Alignment.Center,
    ) { Letter(name) }
}

@Composable
private fun Letter(name: String) = Box(
    Modifier.sizeIn(minWidth = 38.dp, minHeight = 38.dp).background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp)),
    Alignment.Center,
) {
    // By code point, because a Char can be only half of a letter.
    val first = name.trim().let { if (it.isEmpty()) "" else String(Character.toChars(it.codePointAt(0))) }
    Text(first.uppercase(), Modifier.clearAndSetSemantics {}, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun Title(text: String, modifier: Modifier = Modifier) = Text(
    text, modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall.copy(fontSize = 20.sp, lineHeight = 23.sp),
)

/** A screen with Back and a [title] above [content]. */
@Composable
internal fun Page(title: String, onBack: () -> Unit, maxWidth: Dp = widest, content: @Composable () -> Unit) =
    Box(Modifier.fillMaxSize().safeDrawingPadding(), Alignment.TopCenter) {
        Column(Modifier.widthIn(max = maxWidth).fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically,
            ) {
                IconButton(onBack, Modifier.size(48.dp)) {
                    Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back), Modifier.size(24.dp))
                }
                Title(title, Modifier.weight(1f))
            }
            content()
        }
    }

/** The playlists, and the settings of the one in use and of the app. */
@Composable
fun PlaylistScreen(
    model: PlaylistViewModel,
    onBack: () -> Unit,
    onAdd: () -> Unit,
    onEdit: (playlistId: Long) -> Unit,
    onLicenses: () -> Unit,
) {
    val state = model.state.collectAsStateWithLifecycle().value ?: return
    var panel by rememberSaveable { mutableStateOf<Panel?>(null) }
    var asked by rememberSaveable { mutableStateOf<Long?>(null) }
    val snackbars = remember { SnackbarHostState() }
    val notSaved by model.notSaved.collectAsStateWithLifecycle()
    val message = stringResource(R.string.not_saved)
    LaunchedEffect(notSaved) {
        if (!notSaved) return@LaunchedEffect
        snackbars.showSnackbar(message)
        model.notSavedShown()
    }

    val wide = LocalIsWide.current
    val settings = @Composable { SettingsRows(state, model, onLicenses) { panel = it } }
    Box {
        Page(stringResource(R.string.settings), onBack, maxWidth = if (wide) 1080.dp else widest) {
            TwoPane(second = if (wide) ({ Scrolling(settings) }) else null) {
                Scrolling {
                    Playlists(state, model, onAdd, onEdit) { asked = it }
                    if (!wide) settings()
                }
            }
        }
        SnackbarHost(snackbars, Modifier.align(Alignment.BottomCenter).safeDrawingPadding()) { Snackbar(it, shape = rowShape) }
    }

    state.playlists.firstOrNull { it.id == asked }?.let { playlist ->
        ConfirmRemoval(playlist, { model.remove(playlist.id) }) { asked = null }
    }
    when (panel) {
        null -> Unit
        Panel.HIDDEN -> HiddenSheet(state, model::show) { panel = null }
        Panel.REFRESH -> ChoiceSheet(
            R.string.refresh_every, RefreshEvery.entries.map { Choice(everyText(it), it == state.refreshEvery) { model.setRefreshEvery(it) } },
        ) { panel = null }
        Panel.THEME -> ChoiceSheet(
            R.string.theme, ThemeMode.entries.map { Choice(themeText(it), it == state.theme) { model.setTheme(it) } },
        ) { panel = null }
    }
}

@Composable
private fun Scrolling(content: @Composable () -> Unit) = Column(
    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 18.dp, end = 18.dp, bottom = 24.dp),
) { content() }

@Composable
private fun Heading(text: String) = Text(
    text,
    Modifier.padding(top = 24.dp, bottom = 4.dp).semantics { heading() },
    fontWeight = FontWeight.Bold,
    style = MaterialTheme.typography.bodyMedium,
)

@Composable
private fun Playlists(state: PlaylistState, model: PlaylistViewModel, onAdd: () -> Unit, onEdit: (Long) -> Unit, onRemove: (Long) -> Unit) {
    Column(Modifier.padding(top = 8.dp).selectableGroup(), Arrangement.spacedBy(8.dp)) {
        for (playlist in state.playlists) {
            PlaylistCard(
                playlist, playlist.id == state.active.id, playlist.id in state.removing, model.clock(),
                { model.select(playlist.id) }, { onEdit(playlist.id) }, { onRemove(playlist.id) },
            )
        }
    }
    QuietButton(stringResource(R.string.add_button), onAdd, Modifier.padding(top = 10.dp).fillMaxWidth())
}

@Composable
private fun PlaylistCard(
    playlist: Playlist, isActive: Boolean, isRemoving: Boolean, now: Long, onUse: () -> Unit, onEdit: () -> Unit, onRemove: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var menuOpen by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clip(rowShape).background(colors.surface), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier
                .weight(1f)
                .selectable(isActive, enabled = !isRemoving, role = Role.RadioButton, onClick = onUse)
                .heightIn(min = 64.dp)
                .padding(start = 12.dp, top = 12.dp, bottom = 12.dp),
            Arrangement.spacedBy(12.dp),
            Alignment.CenterVertically,
        ) {
            Letter(playlist.name)
            Column(Modifier.weight(1f)) {
                Text(
                    playlist.name,
                    color = if (isActive) colors.primary else colors.onSurface,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                )
                for (line in if (isRemoving) listOf(stringResource(R.string.removing)) else about(playlist, now)) {
                    if (line.isNotEmpty()) Text(line, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
            }
            if (isActive) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(20.dp), tint = colors.primary)
        }
        Box {
            IconButton({ menuOpen = true }, Modifier.size(48.dp), enabled = !isRemoving) {
                Icon(
                    painterResource(R.drawable.ic_more), stringResource(R.string.playlist_options, playlist.name), Modifier.size(22.dp),
                    tint = colors.onSurfaceVariant,
                )
            }
            DropdownMenu(menuOpen, { menuOpen = false }, containerColor = colors.surfaceVariant, shape = RoundedCornerShape(10.dp)) {
                for ((text, act) in listOf(R.string.edit to onEdit, R.string.remove to onRemove)) {
                    DropdownMenuItem(
                        text = { Text(stringResource(text), style = MaterialTheme.typography.bodyMedium) },
                        onClick = {
                            menuOpen = false
                            act()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun about(playlist: Playlist, now: Long): List<String> {
    val context = LocalContext.current
    return listOf(
        joined(
            listOf(
                stringResource(if (playlist.kind == PlaylistKind.XTREAM) R.string.kind_xtream else R.string.kind_m3u),
                expiryOf(playlist.expiresAt, now)?.let { expiryText(it) },
            ),
        ),
        joined(
            listOf(
                playlist.updatedAt?.let { stringResource(R.string.updated_at, shortTime(context, it, now)) },
                playlist.maxConnections?.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.connections, it, it) },
            ),
        ),
    )
}

@Composable
private fun SettingsRows(state: PlaylistState, model: PlaylistViewModel, onLicenses: () -> Unit, onPanel: (Panel) -> Unit) {
    val context = LocalContext.current
    val now = model.clock()
    // With one playlist it is clear which one is meant.
    if (state.playlists.size > 1) Heading(state.active.name)
    RefreshButton(state.isBusy, model::refreshNow)
    Box(Modifier.padding(top = 10.dp)) {
        NoticeBar(state.notice, model.clock, model::refreshNow, model::useNewList, model::keepCurrentList, side = 0.dp)
    }
    val loading = state.list as? RefreshState.Loading
    ProgressRow(
        stringResource(R.string.search_hint),
        when {
            loading == null -> whenText(context, state.active.updatedAt, now)
            loading.count == 0 -> stringResource(R.string.loading_now)
            else -> pluralStringResource(R.plurals.items_loaded, loading.count, loading.count)
        },
        isLoading = loading != null,
    )
    val guideLoads = state.guide == GuideState.LOADING
    ProgressRow(
        stringResource(R.string.tv_guide),
        if (guideLoads) stringResource(R.string.loading_now) else whenText(context, state.active.guideUpdatedAt, now),
        isLoading = guideLoads,
        note = stringResource(R.string.guide_failed).takeIf { state.guide == GuideState.FAILED },
    )
    val hasHidden = state.hiddenCount > 0
    ValueRow(
        stringResource(R.string.hidden_categories_title),
        if (hasHidden) stringResource(R.string.count, state.hiddenCount) else stringResource(R.string.none),
        onClick = if (hasHidden) ({ onPanel(Panel.HIDDEN) }) else null,
    )

    Heading(stringResource(R.string.general))
    ValueRow(stringResource(R.string.refresh_every), everyText(state.refreshEvery)) { onPanel(Panel.REFRESH) }
    ValueRow(stringResource(R.string.theme), themeText(state.theme)) { onPanel(Panel.THEME) }

    Heading(stringResource(R.string.about))
    val links = LocalUriHandler.current
    val address = stringResource(R.string.source_link)
    ValueRow(stringResource(R.string.source_code), address.removePrefix("https://")) {
        try {
            links.openUri(address)
        } catch (e: IllegalArgumentException) {
            // Nothing on this device opens links. The address can still be read.
        }
    }
    ValueRow(stringResource(R.string.licenses), "", onClick = onLicenses)
    val version = remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty() }
    ValueRow(stringResource(R.string.version), version, onClick = null)
}

@Composable
private fun RefreshButton(isBusy: Boolean, onRefresh: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Button(
        onRefresh,
        Modifier.padding(top = 12.dp).fillMaxWidth().heightIn(min = 50.dp),
        enabled = !isBusy,
        shape = rowShape,
        colors = ButtonDefaults.buttonColors(disabledContainerColor = colors.surfaceVariant, disabledContentColor = colors.onSurfaceVariant),
    ) {
        Text(
            stringResource(if (isBusy) R.string.refreshing else R.string.refresh_now),
            fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

/** A label and its value. They are under each other if they don't fit side by side. */
@Composable
private fun ValueRow(label: String, value: String, note: String? = null, onClick: (() -> Unit)?) = Column(
    Modifier
        .fillMaxWidth()
        .clip(rowShape)
        .then(if (onClick == null) Modifier.semantics(mergeDescendants = true) {} else Modifier.clickable(role = Role.Button, onClick = onClick))
        .heightIn(min = 48.dp)
        .padding(vertical = 12.dp),
    Arrangement.Center,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    FlowRow(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
        Text(label, Modifier.padding(end = 12.dp), fontWeight = FontWeight.Medium, style = MaterialTheme.typography.bodyMedium)
        if (value.isNotEmpty()) Text(value, color = muted, style = MaterialTheme.typography.bodyMedium)
    }
    if (note != null) Text(note, color = muted, style = MaterialTheme.typography.bodySmall)
}

/** The bar has its room all the time, so that nothing moves when it comes. */
@Composable
private fun ProgressRow(label: String, value: String, isLoading: Boolean, note: String? = null) = Column {
    ValueRow(label, value, note, onClick = null)
    Box(Modifier.fillMaxWidth().height(3.dp)) {
        if (isLoading) {
            LinearProgressIndicator(
                Modifier.fillMaxWidth().height(3.dp).clearAndSetSemantics {},
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
            )
        }
    }
}

@Composable
private fun whenText(context: Context, time: Long?, now: Long): String {
    if (time == null) return stringResource(R.string.not_loaded)
    val (day, today) = listOf(time, now).map { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDate() }
    val text = shortTime(context, time, now)
    return if (day == today) stringResource(R.string.today_at, text) else text
}

@Composable
private fun everyText(every: RefreshEvery): String =
    every.hours?.let { stringResource(R.string.every_hours, it) } ?: stringResource(R.string.manually)

@Composable
private fun themeText(theme: ThemeMode): String = stringResource(
    when (theme) {
        ThemeMode.SYSTEM -> R.string.theme_system
        ThemeMode.LIGHT -> R.string.theme_light
        ThemeMode.DARK -> R.string.theme_dark
    },
)

@Composable
private fun ConfirmRemoval(playlist: Playlist, onRemove: () -> Unit, onClosed: () -> Unit) = AlertDialog(
    onDismissRequest = onClosed,
    confirmButton = {
        QuietButton(stringResource(R.string.remove), {
            onClosed()
            onRemove()
        })
    },
    dismissButton = { QuietButton(stringResource(R.string.cancel), onClosed) },
    title = { Title(stringResource(R.string.remove_title, playlist.name)) },
    // Large text on a small phone needs more room than there is.
    text = { Text(stringResource(R.string.remove_text), Modifier.verticalScroll(rememberScrollState()), style = MaterialTheme.typography.bodyMedium) },
    containerColor = MaterialTheme.colorScheme.surface,
    shape = RoundedCornerShape(24.dp),
)

@Composable
private fun ChoiceSheet(title: Int, choices: List<Choice>, onClosed: () -> Unit) = Sheet(onClosed) { close ->
    Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 18.dp, end = 18.dp, bottom = 16.dp).selectableGroup()) {
        Title(stringResource(title), Modifier.padding(horizontal = 4.dp))
        for (choice in choices) ChoiceRow(choice) { close {} }
    }
}

/** The hidden categories of all three types. It closes with the last one. */
@Composable
private fun HiddenSheet(state: PlaylistState, onShow: (ItemType, String) -> Unit, onClosed: () -> Unit) {
    if (state.hiddenCount == 0) return LaunchedEffect(Unit) { onClosed() }
    Sheet(onClosed) {
        LazyColumn(contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 16.dp)) {
            item { Title(stringResource(R.string.hidden_categories_title), Modifier.padding(horizontal = 4.dp)) }
            for ((type, categories) in state.hidden) {
                item {
                    Heading(
                        stringResource(
                            when (type) {
                                ItemType.LIVE -> R.string.tab_live
                                ItemType.MOVIE -> R.string.tab_movies
                                ItemType.SERIES -> R.string.tab_series
                            },
                        ),
                    )
                }
                items(categories) { category -> HiddenRow(category) { onShow(type, it.key) } }
            }
        }
    }
}
