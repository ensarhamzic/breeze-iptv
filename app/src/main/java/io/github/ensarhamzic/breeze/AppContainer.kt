package io.github.ensarhamzic.breeze

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.SystemClock
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.work.WorkManager
import coil3.ImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import coil3.serviceLoaderEnabled
import io.github.ensarhamzic.breeze.data.Downloads
import io.github.ensarhamzic.breeze.data.FREE_FOR_LIST
import io.github.ensarhamzic.breeze.data.SettingsStore
import io.github.ensarhamzic.breeze.data.VodDetails
import io.github.ensarhamzic.breeze.data.WatchTracker
import io.github.ensarhamzic.breeze.data.settingsStore
import io.github.ensarhamzic.breeze.data.db.BreezeDb
import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.db.openBreezeDb
import io.github.ensarhamzic.breeze.data.guide.GuideGaps
import io.github.ensarhamzic.breeze.data.guide.GuideImporter
import io.github.ensarhamzic.breeze.data.m3u.M3uClient
import io.github.ensarhamzic.breeze.data.playlist.KeystoreSecretBox
import io.github.ensarhamzic.breeze.data.playlist.PlaylistRepository
import io.github.ensarhamzic.breeze.data.playlist.SecretBox
import io.github.ensarhamzic.breeze.data.refresh.AutoRefresh
import io.github.ensarhamzic.breeze.data.refresh.CatalogImporter
import io.github.ensarhamzic.breeze.data.refresh.CatalogLabels
import io.github.ensarhamzic.breeze.data.refresh.RefreshService
import io.github.ensarhamzic.breeze.data.refresh.RefreshState
import io.github.ensarhamzic.breeze.data.refresh.followSettings
import io.github.ensarhamzic.breeze.data.refresh.isOnline
import io.github.ensarhamzic.breeze.data.xtream.XtreamClient
import io.github.ensarhamzic.breeze.playback.AndroidHeadphones
import io.github.ensarhamzic.breeze.playback.AndroidSoundFocus
import io.github.ensarhamzic.breeze.playback.ExoStreamPlayer
import io.github.ensarhamzic.breeze.playback.PlayerController
import io.github.ensarhamzic.breeze.playback.watchFor
import io.github.ensarhamzic.breeze.ui.live.LiveViewModel
import io.github.ensarhamzic.breeze.ui.player.PlayerViewModel
import io.github.ensarhamzic.breeze.ui.player.followMediaButtons
import io.github.ensarhamzic.breeze.ui.playlist.PlaylistViewModel
import io.github.ensarhamzic.breeze.ui.search.SearchViewModel
import io.github.ensarhamzic.breeze.ui.shell.Pictures
import io.github.ensarhamzic.breeze.ui.vod.DetailViewModel
import io.github.ensarhamzic.breeze.ui.vod.VodViewModel
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import okhttp3.Dispatcher
import okhttp3.OkHttpClient

private const val PICTURE_CACHE = 64L * 1024 * 1024

/** The one place where the parts of the app are created and connected. */
class AppContainer(context: Context, private val secretBox: SecretBox = KeystoreSecretBox()) {
    val appContext: Context = context.applicationContext

    /** For work that goes on when the screen that started it is gone. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val db: BreezeDb by lazy { openBreezeDb(appContext, "breeze.db") }

    /** Shared by everything that talks to a server. */
    val http: OkHttpClient by lazy { OkHttpClient() }

    val xtream: XtreamClient by lazy { XtreamClient(http) }

    val m3u: M3uClient by lazy { M3uClient(http) }

    val settings: SettingsStore by lazy {
        settingsStore { appContext.preferencesDataStoreFile("settings") }
    }

    val playlists: PlaylistRepository by lazy {
        PlaylistRepository(db.catalogDao(), secretBox, settings, xtream, m3u) { id, change -> autoRefresh.whileStopped(id, change) }
    }

    val refresh: RefreshService by lazy {
        val labels = CatalogLabels(
            other = appContext.getString(R.string.category_other),
            untitled = appContext.getString(R.string.untitled),
        )
        RefreshService(CatalogImporter(db, playlists, xtream, m3u, labels, Downloads(appContext.cacheDir.resolve("lists"), FREE_FOR_LIST)), scope, onStart = { pictures.forgetDead() })
    }

    val guide: GuideImporter by lazy { GuideImporter(db, playlists, http, Downloads(appContext.cacheDir.resolve("guide"))) }

    private val guideGaps: GuideGaps by lazy { GuideGaps(db, playlists, xtream, online = { isOnline(appContext) }) }

    val autoRefresh: AutoRefresh by lazy {
        AutoRefresh(db.catalogDao(), playlists, settings, refresh, guide, online = { isOnline(appContext) })
    }

    private val tracker: WatchTracker by lazy { WatchTracker(db.libraryDao(), db.catalogDao(), scope) }

    private val vodDetails: VodDetails by lazy { VodDetails(db.catalogDao(), playlists, xtream) }

    val pictures: Pictures by lazy {
        Pictures(imageLoader()).also { pictures ->
            val network = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = pictures.forgetDead()
            }
            // Never taken back: it lives as long as the app.
            appContext.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(network)
        }
    }

    private val lazyPlayer = lazy {
        val version = appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName
        PlayerController(
            ExoStreamPlayer(appContext, http, "Breeze/$version"),
            AndroidSoundFocus(appContext),
            AndroidHeadphones(appContext),
            CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            // Stands still in deep sleep, like the delays on the main thread.
            clock = SystemClock::uptimeMillis,
        ).also { player ->
            // Never taken back: it lives as long as the app.
            appContext.getSystemService(ConnectivityManager::class.java).watchFor(player)
        }
    }

    /** The only player there is. Everything that plays goes through it. */
    val player: PlayerController by lazyPlayer

    /** It never logs, because the addresses of pictures can hold a login. */
    private fun imageLoader(): ImageLoader {
        // With its own queue, so that a screen full of logos does not hold up a list or a stream.
        val client = http.newBuilder().dispatcher(Dispatcher()).callTimeout(15.seconds).build()
        return ImageLoader.Builder(appContext)
            // Otherwise a second client is found and used.
            .serviceLoaderEnabled(false)
            .components { add(OkHttpNetworkFetcherFactory(callFactory = { client })) }
            .diskCache {
                DiskCache.Builder().directory(appContext.cacheDir.resolve("pictures")).maxSizeBytes(PICTURE_CACHE).build()
            }
            .crossfade(false)
            .build()
    }

    fun liveViewModel() = LiveViewModel(
        playlists, db.libraryDao(), db.guideDao(), settings, refresh, guideGaps,
        load = { id, acceptSmaller -> loadPlaylist(id, acceptSmaller) },
    )

    /** The Movies or the Series tab. */
    fun vodViewModel(type: ItemType) = VodViewModel(
        type, playlists, db.libraryDao(), settings, refresh, tracker,
        load = { id, acceptSmaller -> loadPlaylist(id, acceptSmaller) },
    )

    fun searchViewModel() = SearchViewModel(playlists, db.catalogDao(), db.libraryDao(), db.guideDao(), guideGaps)

    fun detailViewModel(type: ItemType, key: String) =
        DetailViewModel(type, key, playlists, db.libraryDao(), db.catalogDao(), vodDetails)

    fun playerViewModel() =
        PlayerViewModel(player, playlists, db.libraryDao(), db.catalogDao(), db.guideDao(), settings, guideGaps, tracker)
            .also { it.followMediaButtons(appContext) }

    fun playlistViewModel() = PlaylistViewModel(
        playlists, db.libraryDao(), settings, refresh, autoRefresh::guide,
        refreshNow = { refreshNow(it) }, useNewList = { loadPlaylist(it, acceptSmaller = true) },
    )

    /** Returns at once; the check goes on by itself. */
    fun appOpened() {
        if (lazyPlayer.isInitialized()) player.appReturned()
        scope.launch { autoRefresh.checkActive() }
    }

    fun appLeft() {
        if (lazyPlayer.isInitialized()) player.appLeft()
    }

    /**
     * For when the person asks for it. Returns at once; the list, and after it the guide, load by
     * themselves. [acceptSmaller] is as in [RefreshService.refresh].
     */
    fun loadPlaylist(id: Long, acceptSmaller: Boolean = false): Job = scope.launch {
        // After a failed list, the guide would only ask the same server again.
        if (refresh.refresh(id, acceptSmaller) !is RefreshState.Failed) autoRefresh.loadGuide(id)
    }

    /** The same for the button that says so, which does not leave out a guide that is not due yet. */
    fun refreshNow(id: Long): Job = scope.launch {
        if (refresh.refresh(id) !is RefreshState.Failed) autoRefresh.loadGuide(id, evenFresh = true)
    }

    /** Keeps the background job in line with the settings for as long as the process lives. */
    fun keepRefreshScheduled() {
        scope.launch {
            val hasPlaylists = playlists.playlists.map { it.isNotEmpty() }
            followSettings(settings, hasPlaylists, WorkManager.getInstance(appContext))
        }
    }
}
