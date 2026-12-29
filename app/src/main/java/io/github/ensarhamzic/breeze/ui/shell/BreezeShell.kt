package io.github.ensarhamzic.breeze.ui.shell

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import coil3.ImageLoader
import io.github.ensarhamzic.breeze.R
import io.github.ensarhamzic.breeze.data.playlist.PlaylistRepository
import io.github.ensarhamzic.breeze.ui.add.AddPlaylistScreen
import io.github.ensarhamzic.breeze.ui.add.AddPlaylistViewModel
import io.github.ensarhamzic.breeze.ui.add.FormResult
import io.github.ensarhamzic.breeze.ui.live.LiveScreen
import io.github.ensarhamzic.breeze.ui.live.LiveViewModel
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable

// Where the app can go. Routes are written to disk, so they never carry a login.

@Serializable data object Live

@Serializable data object Movies

@Serializable data object Series

@Serializable data object Search

/** Adds a playlist, or edits the one with [editId]. */
@Serializable data class AddPlaylist(val editId: Long? = null)

@Serializable data object PlaylistSettings

@Serializable data class MovieDetail(val key: String)

@Serializable data class SeriesDetail(val key: String)

private enum class Tab(val route: Any, @StringRes val label: Int, @DrawableRes val icon: Int) {
    LIVE(Live, R.string.tab_live, R.drawable.ic_live),
    MOVIES(Movies, R.string.tab_movies, R.drawable.ic_movies),
    SERIES(Series, R.string.tab_series, R.drawable.ic_series),
    SEARCH(Search, R.string.tab_search, R.drawable.ic_search),
}

/** From this window width on the menu is on the left. */
private val railFrom = 840.dp

/**
 * The menu and the screens. Every screen keeps clear of the system bars and the keyboard by itself;
 * what the menu already covers is taken off for it. [live] makes what is behind the Live tab, and [load]
 * starts loading a playlist in the background.
 */
@Composable
fun BreezeShell(
    playlists: PlaylistRepository,
    live: () -> LiveViewModel,
    images: ImageLoader,
    load: (playlistId: Long) -> Unit,
    navController: NavHostController = rememberNavController(),
) {
    // Saved, because the back stack that is restored belongs to this start.
    var startLive by rememberSaveable { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(playlists) {
        if (startLive == null) startLive = playlists.playlists.first().isNotEmpty()
    }
    val start: Any = if (startLive ?: return) Live else AddPlaylist()

    val destination = navController.currentBackStackEntryAsState().value?.destination
    val selected = Tab.entries.firstOrNull { destination?.hasRoute(it.route::class) == true }
    // The first frame does not have a destination yet.
    val menu = selected != null || (destination == null && start == Live)
    val rail = LocalWindowInfo.current.containerDpSize.width >= railFrom
    val open = { tab: Tab -> navController.open(tab) }

    Row(Modifier.fillMaxSize()) {
        if (menu && rail) Rail(selected, open)
        Column(Modifier.weight(1f)) {
            val covered = when {
                !menu -> WindowInsets()
                rail -> WindowInsets.safeDrawing.only(WindowInsetsSides.Start)
                else -> WindowInsets.navigationBars.only(WindowInsetsSides.Bottom)
            }
            Screens(
                navController, start, playlists, live, images, load,
                Modifier.weight(1f).consumeWindowInsets(covered),
            )
            if (menu && !rail) BottomBar(selected, open)
        }
    }
}

@Composable
private fun Screens(
    navController: NavHostController,
    start: Any,
    playlists: PlaylistRepository,
    live: () -> LiveViewModel,
    images: ImageLoader,
    load: (playlistId: Long) -> Unit,
    modifier: Modifier,
) {
    NavHost(
        navController,
        startDestination = start,
        modifier = modifier,
        enterTransition = { EnterTransition.None },
        exitTransition = { ExitTransition.None },
    ) {
        composable<Live> { LiveScreen(viewModel { live() }, images, onPlay = {}) }
        composable<Movies> { NotReady(Tab.MOVIES, navController) }
        composable<Series> { NotReady(Tab.SERIES, navController) }
        composable<Search> { NotReady(Tab.SEARCH, navController) }
        composable<AddPlaylist> { entry ->
            val editId = entry.toRoute<AddPlaylist>().editId
            AddPlaylistScreen(viewModel { AddPlaylistViewModel(playlists, load, editId) }) { result ->
                when (result) {
                    FormResult.ADDED -> navController.navigate(Live) {
                        popUpTo(navController.graph.id) { inclusive = true }
                    }
                    FormResult.SAVED, FormResult.GONE -> navController.popBackStack()
                }
            }
        }
    }
}

/** Live always stays at the bottom of the stack, and every tab keeps its state. */
private fun NavHostController.open(tab: Tab) = navigate(tab.route) {
    popUpTo<Live> { saveState = true }
    launchSingleTop = true
    restoreState = true
}

@Composable
private fun BottomBar(selected: Tab?, onOpen: (Tab) -> Unit) = Row(
    Modifier
        .fillMaxWidth()
        .background(MaterialTheme.colorScheme.surface)
        .windowInsetsPadding(
            WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal).union(
                WindowInsets.navigationBars.only(WindowInsetsSides.Bottom),
            ),
        )
        .padding(horizontal = 8.dp, vertical = 4.dp)
        .selectableGroup(),
) {
    for (tab in Tab.entries) MenuItem(tab, tab == selected, onOpen, Modifier.weight(1f))
}

@Composable
private fun Rail(selected: Tab?, onOpen: (Tab) -> Unit) = Column(
    Modifier
        .fillMaxHeight()
        .background(MaterialTheme.colorScheme.surface)
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Start + WindowInsetsSides.Vertical))
        // For a phone on its side with large text.
        .verticalScroll(rememberScrollState())
        .padding(vertical = 18.dp)
        .width(IntrinsicSize.Max)
        .widthIn(min = 76.dp)
        .selectableGroup(),
    verticalArrangement = Arrangement.spacedBy(12.dp),
) {
    for (tab in Tab.entries) MenuItem(tab, tab == selected, onOpen, Modifier.fillMaxWidth(), Modifier.padding(horizontal = 6.dp))
}

@Composable
private fun MenuItem(
    tab: Tab,
    selected: Boolean,
    onOpen: (Tab) -> Unit,
    modifier: Modifier,
    labelModifier: Modifier = Modifier,
) {
    val color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        modifier
            .selectable(selected, role = Role.Tab) { onOpen(tab) }
            .heightIn(min = 48.dp)
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(painterResource(tab.icon), contentDescription = null, Modifier.size(23.dp), tint = color)
        Text(
            stringResource(tab.label),
            labelModifier.padding(top = 3.dp),
            color = color,
            textAlign = TextAlign.Center,
            maxLines = 1,
            style = MaterialTheme.typography.labelSmall,
        )
    }
}

@Composable
private fun NotReady(tab: Tab, navController: NavHostController) {
    BackToLive(navController)
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 18.dp, vertical = 12.dp)) {
        Text(
            stringResource(tab.label),
            Modifier.semantics { heading() },
            style = MaterialTheme.typography.headlineSmall,
        )
        Text(
            stringResource(R.string.not_ready),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

/** For the tabs other than Live, instead of the usual way back, which would forget their state. */
@Composable
private fun BackToLive(navController: NavHostController) = BackHandler { navController.open(Tab.LIVE) }
