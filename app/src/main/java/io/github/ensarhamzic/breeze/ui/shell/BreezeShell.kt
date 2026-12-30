package io.github.ensarhamzic.breeze.ui.shell

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import io.github.ensarhamzic.breeze.R
import io.github.ensarhamzic.breeze.data.db.Episode
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.playlist.PlaylistRepository
import io.github.ensarhamzic.breeze.data.retryUnreadable
import io.github.ensarhamzic.breeze.ui.add.AddPlaylistScreen
import io.github.ensarhamzic.breeze.ui.add.AddPlaylistViewModel
import io.github.ensarhamzic.breeze.ui.add.FormResult
import io.github.ensarhamzic.breeze.ui.live.LiveScreen
import io.github.ensarhamzic.breeze.ui.live.LiveViewModel
import io.github.ensarhamzic.breeze.ui.player.ChannelDetails
import io.github.ensarhamzic.breeze.ui.player.PlayerPane
import io.github.ensarhamzic.breeze.ui.player.PlayerViewModel
import io.github.ensarhamzic.breeze.ui.player.PlayerWindow
import io.github.ensarhamzic.breeze.ui.player.rememberSmallWindow
import io.github.ensarhamzic.breeze.ui.playlist.License
import io.github.ensarhamzic.breeze.ui.playlist.LicenseTextScreen
import io.github.ensarhamzic.breeze.ui.playlist.LicensesScreen
import io.github.ensarhamzic.breeze.ui.playlist.PlaylistButton
import io.github.ensarhamzic.breeze.ui.playlist.PlaylistScreen
import io.github.ensarhamzic.breeze.ui.playlist.PlaylistViewModel
import io.github.ensarhamzic.breeze.ui.search.SearchScreen
import io.github.ensarhamzic.breeze.ui.search.SearchViewModel
import io.github.ensarhamzic.breeze.ui.vod.DetailViewModel
import io.github.ensarhamzic.breeze.ui.vod.MovieDetailScreen
import io.github.ensarhamzic.breeze.ui.vod.PosterGridScreen
import io.github.ensarhamzic.breeze.ui.vod.SeriesDetailScreen
import io.github.ensarhamzic.breeze.ui.vod.VodViewModel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable

// Where the app can go. Routes are written to disk, so they never carry a login.

@Serializable data object Live

@Serializable data object Movies

@Serializable data object Series

@Serializable data object Search

/** Adds a playlist, or edits the one with [editId]. */
@Serializable data class AddPlaylist(val editId: Long? = null)

@Serializable data object PlaylistSettings

@Serializable data object Licenses

/** [name] is that of the [License]. */
@Serializable data class LicenseText(val name: String)

@Serializable data class MovieDetail(val key: String)

@Serializable data class SeriesDetail(val key: String)

private enum class Tab(val route: Any, @StringRes val label: Int, @DrawableRes val icon: Int) {
    LIVE(Live, R.string.tab_live, R.drawable.ic_live),
    MOVIES(Movies, R.string.tab_movies, R.drawable.ic_movies),
    SERIES(Series, R.string.tab_series, R.drawable.ic_series),
    SEARCH(Search, R.string.tab_search, R.drawable.ic_search),
}

/** The page of a movie or series. It belongs to the tab that it was opened from, which is right below it. */
private val NavDestination.isPage get() = hasRoute<MovieDetail>() || hasRoute<SeriesDetail>()

private fun tabOf(destination: NavDestination?, below: NavDestination?): Tab? {
    val root = if (destination?.isPage == true) below else destination
    return Tab.entries.firstOrNull { root?.hasRoute(it.route::class) == true }
}

private val NavHostController.tab: Tab? get() = tabOf(currentDestination, previousBackStackEntry?.destination)

/** What can be watched on this destination. */
private val NavDestination.watchable: ItemType?
    get() = when {
        hasRoute<Live>() || hasRoute<Search>() -> ItemType.LIVE
        hasRoute<MovieDetail>() -> ItemType.MOVIE
        hasRoute<SeriesDetail>() -> ItemType.SERIES
        else -> null
    }

/**
 * The menu and the screens. Every screen keeps clear of the system bars and the keyboard by itself;
 * what the menu already covers is taken off for it. [live] makes what is behind the Live tab, [vod] what is
 * behind Movies and Series, [detail] what is behind the page of one of them, [search] what is behind Search,
 * [watch] what is behind the player, [configure] what is behind the playlists and settings, and [load] starts
 * loading a playlist in the background.
 */
@Composable
fun BreezeShell(
    playlists: PlaylistRepository,
    live: () -> LiveViewModel,
    vod: (ItemType) -> VodViewModel,
    detail: (type: ItemType, key: String) -> DetailViewModel,
    search: () -> SearchViewModel,
    watch: () -> PlayerViewModel,
    configure: () -> PlaylistViewModel,
    pictures: Pictures,
    load: (playlistId: Long) -> Unit,
    navController: NavHostController = rememberNavController(),
) {
    // Saved, because the back stack that is restored belongs to this start.
    var startLive by rememberSaveable { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(playlists) {
        if (startLive == null) startLive = playlists.playlists.first().isNotEmpty()
    }
    val start: Any = if (startLive ?: return) Live else AddPlaylist()

    val player = viewModel { watch() }
    PlayerWindow(player)
    val smallWindow = rememberSmallWindow(player)

    val entry = navController.currentBackStackEntryAsState().value
    val destination = entry?.destination
    val selected = remember(entry) { tabOf(destination, navController.previousBackStackEntry?.destination) }
    // The first frame does not have a destination yet.
    val menu = selected != null || (destination == null && start == Live)
    val open = { tab: Tab -> navController.open(tab) }

    LaunchedEffect(playlists, navController) { followPlaylists(playlists, navController) }
    val active by remember(playlists) { playlists.active.retryUnreadable() }.collectAsStateWithLifecycle(null)
    val settings = @Composable {
        active?.let { PlaylistButton(it.name) { navController.navigate(PlaylistSettings) { launchSingleTop = true } } }
        Unit
    }

    // Nothing is watched, and nothing is heard, anywhere but in the place it was opened from: Live, Search, and
    // the page of what is watched.
    var here by rememberSaveable { mutableStateOf<String?>(null) }
    val hasLeft = destination != null && here != null && here != destination.route
    val channel = player.channel.collectAsStateWithLifecycle().value
        .takeIf { destination == null || (!hasLeft && it?.type == destination.watchable) }
    LaunchedEffect(destination) {
        if (destination == null) return@LaunchedEffect
        if (hasLeft || player.channel.value?.type != destination.watchable) player.close()
        here = destination.route
    }
    // A movie that was closed leaves the screen dark until the phone has turned back.
    val isLeaving = channel == null && player.screen.isTurning
    val isCovered = isLeaving || (channel != null && with(player.screen) { fullScreen != null || isTurning || isPictureInPicture })
    val window = LocalWindowInfo.current.containerDpSize
    // What the picture covers stays as it was, so that the list is in its place when it is seen again.
    val seen = remember { arrayOf(window) }
    if (!isCovered) seen[0] = window
    val size = seen[0]
    val rail = size.width >= wideFrom
    val uncovered = when {
        channel?.type != ItemType.LIVE -> PicturePlace.NONE
        rail || size.width > size.height -> PicturePlace.SIDE
        else -> PicturePlace.TOP
    }

    ShellLayout(
        place = if (isCovered) PicturePlace.WHOLE else uncovered,
        rail = { if (menu && rail) Rail(selected, open) },
        bar = { if (menu && !rail) BottomBar(selected, open) },
        screen = {
            val bar = if (menu && !rail) WindowInsets.navigationBars.only(WindowInsetsSides.Bottom) else WindowInsets()
            val left = if (menu && rail) WindowInsets.safeDrawing.only(WindowInsetsSides.Start) else WindowInsets()
            val picture = when (uncovered) {
                PicturePlace.TOP -> WindowInsets.safeDrawing.only(WindowInsetsSides.Top)
                PicturePlace.SIDE -> WindowInsets.safeDrawing.only(WindowInsetsSides.End)
                else -> WindowInsets()
            }
            CompositionLocalProvider(LocalIsWide provides rail) {
                Screens(
                    navController, start, playlists, live, vod, detail, configure, load, pictures, settings, watched = channel, player::watch,
                    Modifier.fillMaxSize().consumeWindowInsets(bar.union(left).union(picture)),
                    searchScreen = {
                        SearchScreen(
                            viewModel { search() }, pictures, player::openFound,
                            onOpen = { navController.openPage(Tab.SEARCH, if (it.type == ItemType.MOVIE) MovieDetail(it.key) else SeriesDetail(it.key)) },
                            playing = channel,
                            isCovered = isCovered,
                            settings = settings,
                        )
                    },
                ) { model ->
                    LiveScreen(
                        model, pictures, player::open,
                        playing = channel,
                        // The picture takes its room, and says itself what is on.
                        hasTitle = uncovered != PicturePlace.TOP,
                        isCovered = isCovered,
                        onPlayPast = player::openPast,
                        past = player.past.collectAsStateWithLifecycle().value,
                        settings = settings,
                    )
                }
            }
        },
        details = { if (channel?.type == ItemType.LIVE) ChannelDetails(player, channel, isBeside = uncovered == PicturePlace.SIDE) },
        picture = {
            if (channel != null) {
                PlayerPane(player, channel, pictures, smallWindow) { navController.navigate(AddPlaylist(it)) }
            } else if (isLeaving) {
                Box(Modifier.fillMaxSize().background(Color.Black))
            }
        },
    )
}

@Composable
private fun Screens(
    navController: NavHostController,
    start: Any,
    playlists: PlaylistRepository,
    live: () -> LiveViewModel,
    vod: (ItemType) -> VodViewModel,
    detail: (type: ItemType, key: String) -> DetailViewModel,
    configure: () -> PlaylistViewModel,
    load: (playlistId: Long) -> Unit,
    pictures: Pictures,
    settings: @Composable () -> Unit,
    watched: Item?,
    onWatch: (item: Item, episode: Episode?, fromStart: Boolean) -> Unit,
    modifier: Modifier,
    searchScreen: @Composable () -> Unit,
    liveScreen: @Composable (LiveViewModel) -> Unit,
) {
    // The graph is made once, so it must not hold on to the first one of these.
    val showLive by rememberUpdatedState(liveScreen)
    val showSearch by rememberUpdatedState(searchScreen)
    val showSettings by rememberUpdatedState(settings)
    val inPlayer by rememberUpdatedState(watched)
    // The player belongs to the page of the same type, so that need not be compared.
    NavHost(
        navController,
        startDestination = start,
        modifier = modifier,
        enterTransition = { EnterTransition.None },
        exitTransition = { ExitTransition.None },
    ) {
        composable<Live> { showLive(viewModel { live() }) }
        composable<Movies> {
            BackToLive(navController)
            PosterGridScreen(viewModel { vod(ItemType.MOVIE) }, pictures, { showSettings() }) { navController.openPage(Tab.MOVIES, MovieDetail(it.key)) }
        }
        composable<Series> {
            BackToLive(navController)
            PosterGridScreen(viewModel { vod(ItemType.SERIES) }, pictures, { showSettings() }) { navController.openPage(Tab.SERIES, SeriesDetail(it.key)) }
        }
        composable<MovieDetail> { entry ->
            val key = entry.toRoute<MovieDetail>().key
            MovieDetailScreen(
                viewModel { detail(ItemType.MOVIE, key) }, pictures,
                isWatched = inPlayer?.key == key,
                onPlay = { movie, fromStart -> onWatch(movie, null, fromStart) },
                onBack = { navController.leavePage() },
            )
        }
        composable<SeriesDetail> { entry ->
            val key = entry.toRoute<SeriesDetail>().key
            SeriesDetailScreen(
                viewModel { detail(ItemType.SERIES, key) }, pictures,
                isWatched = inPlayer?.key == key,
                onWatch,
                onBack = { navController.leavePage() },
            )
        }
        composable<Search> {
            BackToLive(navController)
            showSearch()
        }
        composable<AddPlaylist> { entry ->
            val editId = entry.toRoute<AddPlaylist>().editId
            val isFirst = remember(entry) { navController.previousBackStackEntry == null }
            AddPlaylistScreen(
                viewModel { AddPlaylistViewModel(playlists, load, editId) },
                onBack = if (isFirst) null else ({ navController.leave(entry) }),
            ) { result ->
                when (result) {
                    FormResult.ADDED -> navController.navigate(Live) {
                        popUpTo(navController.graph.id) { inclusive = true }
                    }
                    FormResult.SAVED, FormResult.GONE -> navController.popBackStack()
                }
            }
        }
        composable<PlaylistSettings> { entry ->
            PlaylistScreen(
                viewModel { configure() },
                onBack = { navController.leave(entry) },
                onAdd = { navController.navigate(AddPlaylist()) { launchSingleTop = true } },
                onEdit = { navController.navigate(AddPlaylist(it)) { launchSingleTop = true } },
                onLicenses = { navController.navigate(Licenses) { launchSingleTop = true } },
            )
        }
        composable<Licenses> { entry ->
            LicensesScreen({ navController.navigate(LicenseText(it.name)) { launchSingleTop = true } }) { navController.leave(entry) }
        }
        composable<LicenseText> { entry ->
            LicenseTextScreen(License.valueOf(entry.toRoute<LicenseText>().name)) { navController.leave(entry) }
        }
    }
}

/** Live always stays at the bottom of the stack, and every tab keeps its state. The tab of a page leads back to all of them. */
private fun NavHostController.open(tab: Tab) {
    if (currentDestination?.isPage == true && this.tab == tab) return leavePage()
    navigate(tab.route) {
        popUpTo<Live> { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

/** Only from the tab itself, because two of them can be tapped at once. */
private fun NavHostController.openPage(tab: Tab, page: Any) {
    if (currentDestination?.hasRoute(tab.route::class) == true) navigate(page)
}

/** Does nothing if [entry] was already left, because a button can be tapped twice. */
private fun NavHostController.leave(entry: NavBackStackEntry) {
    if (currentBackStackEntry?.id == entry.id) popBackStack()
}

/**
 * Another playlist forgets what the tabs had open in the one before. Without any only the form is left, and
 * Back from there leaves the app. Does not return.
 */
private suspend fun followPlaylists(playlists: PlaylistRepository, navController: NavHostController) {
    var before: Long? = null
    playlists.active.retryUnreadable().map { it?.id }.distinctUntilChanged().collect { id ->
        if (before != null && id != null) {
            for (tab in Tab.entries) navController.clearBackStack(tab.route)
        }
        // While the active one is being removed, none is for a moment, although there are others.
        if (before != null && id == null && playlists.playlists.first().isEmpty()) {
            navController.navigate(AddPlaylist()) { popUpTo(navController.graph.id) { inclusive = true } }
        }
        if (id != null) before = id
    }
}

/** Does nothing if the page was already left. */
private fun NavHostController.leavePage() {
    if (currentDestination?.isPage == true) popBackStack()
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

/** For the tabs other than Live, instead of the usual way back, which would forget their state. */
@Composable
private fun BackToLive(navController: NavHostController) = BackHandler { navController.open(Tab.LIVE) }
