package io.github.ensarhamzic.breeze.ui

import android.os.Looper
import android.os.SystemClock
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.room.withTransaction
import io.github.ensarhamzic.breeze.data.Downloads
import io.github.ensarhamzic.breeze.data.SettingsStore
import io.github.ensarhamzic.breeze.data.VodDetails
import io.github.ensarhamzic.breeze.data.WatchTracker
import io.github.ensarhamzic.breeze.data.db.BreezeDb
import io.github.ensarhamzic.breeze.data.db.CatalogDao
import io.github.ensarhamzic.breeze.data.db.Category
import io.github.ensarhamzic.breeze.data.db.GuideDao
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.db.Playlist
import io.github.ensarhamzic.breeze.data.guide.GuideGaps
import io.github.ensarhamzic.breeze.data.m3u.M3uClient
import io.github.ensarhamzic.breeze.data.playlist.PlaylistRepository
import io.github.ensarhamzic.breeze.data.playlist.SecretBox
import io.github.ensarhamzic.breeze.data.playlist.SecretLostException
import io.github.ensarhamzic.breeze.data.playlist.Source
import io.github.ensarhamzic.breeze.data.refresh.CatalogImporter
import io.github.ensarhamzic.breeze.data.refresh.CatalogLabels
import io.github.ensarhamzic.breeze.data.refresh.GuideState
import io.github.ensarhamzic.breeze.data.refresh.RefreshService
import io.github.ensarhamzic.breeze.data.searchText
import io.github.ensarhamzic.breeze.data.xtream.XtreamClient
import io.github.ensarhamzic.breeze.data.xtream.XtreamLogin
import io.github.ensarhamzic.breeze.playback.FakeHeadphones
import io.github.ensarhamzic.breeze.playback.FakePlayer
import io.github.ensarhamzic.breeze.playback.FakeSound
import io.github.ensarhamzic.breeze.playback.PlayerController
import io.github.ensarhamzic.breeze.ui.live.LiveViewModel
import io.github.ensarhamzic.breeze.ui.player.PlayerViewModel
import io.github.ensarhamzic.breeze.ui.playlist.PlaylistViewModel
import io.github.ensarhamzic.breeze.ui.search.SearchViewModel
import io.github.ensarhamzic.breeze.ui.vod.DetailViewModel
import io.github.ensarhamzic.breeze.ui.vod.VodViewModel
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.rules.ExternalResource
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** The real parts of the app behind a screen, with a local server and a database in memory. */
class TestApp(folder: File) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val server = MockWebServer()

    /** What the server answers with. */
    @Volatile var reply: () -> MockResponse = { account() }

    /** What was asked for: the action, "account" for the first question to an Xtream server, or the path. */
    val requests = CopyOnWriteArrayList<String>()

    /** Runs when a checked playlist is about to be written. */
    @Volatile var beforeWrite: suspend () -> Unit = {}

    /** The playlists that were asked to load. */
    val loads = CopyOnWriteArrayList<Long>()

    val box = FakeSecretBox()
    val db =
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), BreezeDb::class.java).build()

    /** As with full storage: settings can be read but not written. */
    @Volatile var settingsFull = false

    val settings: SettingsStore
    val playlists: PlaylistRepository
    val refresh: RefreshService

    /** Whether the server is asked about channels without a program. Most tests want no such requests. */
    @Volatile var fillsGaps = false
    private val xtream = XtreamClient(OkHttpClient())
    private fun gaps(clock: () -> Long) = GuideGaps(db, playlists, xtream, online = { fillsGaps }, clock)

    val address: String

    init {
        val store = PreferenceDataStoreFactory.create(scope = scope) { File(folder, "settings.preferences_pb") }
        settings = SettingsStore(
            object : DataStore<Preferences> by store {
                override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
                    if (settingsFull) throw IOException("full")
                    return store.updateData(transform)
                }
            },
        )
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.url.encodedPath
                requests += request.url.queryParameter("action") ?: if (path == "/player_api.php") "account" else path
                return reply()
            }
        }
        server.start()
        address = server.url("/").toString().trimEnd('/')
        val http = OkHttpClient()
        val m3u = M3uClient(http)
        val real = db.catalogDao()
        val dao = object : CatalogDao by real {
            override suspend fun insertPlaylist(playlist: Playlist): Long {
                beforeWrite()
                return real.insertPlaylist(playlist)
            }

            override suspend fun replaceSource(playlist: Playlist) {
                beforeWrite()
                real.replaceSource(playlist)
            }
        }
        playlists = PlaylistRepository(dao, box, settings, xtream, m3u)
        refresh = RefreshService(
            CatalogImporter(db, playlists, xtream, m3u, CatalogLabels("Other", "Untitled"), Downloads(File(folder, "lists"))), scope,
        )
    }

    /** Really loads the playlist, unlike [loads] alone. */
    fun load(id: Long, acceptSmaller: Boolean = false) {
        loads += id
        scope.launch { refresh.refresh(id, acceptSmaller) }
    }

    /** What the Live tab works with. [clock] is what it takes for the time. */
    fun live(guide: GuideDao = db.guideDao(), clock: () -> Long = { NOW }) =
        LiveViewModel(playlists, db.libraryDao(), guide, settings, refresh, gaps(clock), ::load, clock).also { models += it }

    val tracker by lazy { WatchTracker(db.libraryDao(), db.catalogDao(), scope) { watchedAt.incrementAndGet() } }
    private val watchedAt = AtomicLong(NOW)
    private val details = VodDetails(db.catalogDao(), playlists, xtream)

    /** What the Movies or the Series tab works with. */
    fun vod(type: ItemType) =
        VodViewModel(type, playlists, db.libraryDao(), settings, refresh, tracker, ::load) { NOW }.also { models += it }

    /** What the page of a movie or series works with. */
    fun detail(type: ItemType, key: String) =
        DetailViewModel(type, key, playlists, db.libraryDao(), db.catalogDao(), details).also { models += it }

    /** What the Search tab works with. */
    fun search(catalog: CatalogDao = db.catalogDao(), clock: () -> Long = { NOW }) =
        SearchViewModel(playlists, catalog, db.libraryDao(), db.guideDao(), gaps(clock), clock).also { models += it }

    /** What the guide of every playlist says. */
    val guide = MutableStateFlow(GuideState.IDLE)

    /** What the screen with the playlists and settings works with. */
    fun settingsScreen(clock: () -> Long = { NOW }) = PlaylistViewModel(
        playlists, db.libraryDao(), settings, refresh, { guide }, refreshNow = { load(it) }, useNewList = { load(it, true) }, clock,
    ).also { models += it }

    val stream = FakePlayer(SystemClock::uptimeMillis)

    /** The one of the app. Its time is that of the main thread, which stands still unless a test moves it. */
    val controller by lazy {
        PlayerController(
            stream, FakeSound(), FakeHeadphones(), CoroutineScope(SupervisorJob(scope.coroutineContext.job) + Dispatchers.Main.immediate),
            wallClock = { NOW },
            clock = SystemClock::uptimeMillis,
        )
    }

    /** What the player works with. */
    fun player(clock: () -> Long = { NOW }) =
        PlayerViewModel(controller, playlists, db.libraryDao(), db.catalogDao(), db.guideDao(), settings, gaps(clock), tracker, clock)
            .also { models += it }

    private val models = CopyOnWriteArrayList<ViewModel>()

    /** A saved playlist that has these channels, movies and series, as if a refresh had brought them. */
    fun playlistWith(channels: List<Item>, updatedAt: Long? = NOW - HOUR, lastError: String? = null): Long = runBlocking {
        val id = playlists.add("Home", Source.Xtream(XtreamLogin(address, "demo", "secret")))
        requests.clear()
        val playlist = db.catalogDao().playlist(id)!!
        db.catalogDao().updatePlaylist(playlist.copy(updatedAt = updatedAt, lastError = lastError))
        replace(id, channels)
        id
    }

    /** Puts [channels] in the place of the old ones in one step, like a refresh. */
    suspend fun replace(id: Long, channels: List<Item>) = db.withTransaction {
        for ((type, items) in ItemType.entries.associateWith { type -> channels.filter { it.type == type } }) {
            db.stagingDao().deleteItems(id, type)
            db.stagingDao().deleteCategories(id, type)
            db.catalogDao().insertItems(items.mapIndexed { i, item -> item.copy(playlistId = id, position = i) })
            val categories = items.map { it.categoryKey }.distinct()
            db.catalogDao().insertCategories(
                categories.mapIndexed { i, key -> Category(id, type, key, key.ifEmpty { "Other" }, i) },
            )
        }
    }

    /** As with full storage: nothing can be added to [table]. */
    fun makeFull(table: String) = db.openHelper.writableDatabase.execSQL(
        "CREATE TRIGGER full$table BEFORE INSERT ON $table BEGIN SELECT RAISE(ABORT, 'full'); END",
    )

    fun saved(): List<Playlist> = runBlocking { playlists.playlists.first() }

    fun activeId(): Long? = runBlocking { playlists.active.first()?.id }

    /** After the content of the screen is gone, so that nothing asks for anything any more. */
    override fun close() {
        for (model in models) model.viewModelScope.cancel()
        waitUntil("the end of the models") { models.all { it.viewModelScope.coroutineContext.job.isCompleted } }
        scope.coroutineContext.job.cancel()
        // Settings that are being saved for a screen need the main thread once more, so do not block it.
        waitUntil("the end") { scope.coroutineContext.job.isCompleted }
        db.close()
        server.close()
        shadowOf(Looper.getMainLooper()).idle()
    }
}

const val HOUR = 3_600_000L

/** Noon somewhere, on a full minute. */
const val NOW = 1_800_000_000_000L

fun channel(key: String, category: String = "News", epgId: String? = null, name: String = "Channel $key") = Item(
    playlistId = 0, type = ItemType.LIVE, key = key, name = name, searchName = searchText(name), logo = null,
    categoryKey = category, position = 0, epgId = epgId, ext = null, url = null,
)

fun movie(key: String, category: String = "Drama", name: String = "Movie $key") =
    channel(key, category, name = name).copy(type = ItemType.MOVIE, ext = "mkv")

fun series(key: String, category: String = "Drama", name: String = "Series $key") =
    channel(key, category, name = name).copy(type = ItemType.SERIES)

/** The answer about a series with [seasons], which say how many episodes each has. Keys are like 102 for S1 E2. */
fun seriesInfo(vararg seasons: Int, plot: String = "About it."): MockResponse {
    val all = seasons.withIndex().joinToString(",") { (i, count) ->
        val season = i + 1
        val episodes = (1..count).joinToString(",") {
            """{"id":"${season * 100 + it}","episode_num":$it,"title":"Show - S0${season}E0$it - Part $season.$it",""" +
                """"container_extension":"mkv","season":$season,"info":{"duration_secs":3000}}"""
        }
        """"$season":[$episodes]"""
    }
    return response("""{"info":{"plot":"$plot","genre":"Drama","releaseDate":"2021-02-03"},"episodes":{$all}}""")
}

fun response(body: String, code: Int = 200): MockResponse = MockResponse.Builder().code(code).body(body).build()

fun account(extra: String = ""): MockResponse = response("""{"user_info":{"auth":1$extra}}""")

fun list(): MockResponse = response("#EXTM3U\n#EXTINF:-1,One\nhttp://example.test:8080/1.ts\n")

/** An answer that waits until it is let go. */
class Held(private val answer: MockResponse) : () -> MockResponse {
    private val release = CountDownLatch(1)

    override fun invoke(): MockResponse {
        release.await(10, TimeUnit.SECONDS)
        return answer
    }

    fun release() = release.countDown()
}

/**
 * Goes around the rule of a screen. Paging hands over its lists on the frame clock of the process, which
 * outlives a test. A frame that is still waited for when the main thread is reset never comes, and then
 * no later test gets a list. What a test without this rule left behind is cleared by the first thing that
 * runs there while nothing waits for a frame.
 */
class FinishFrames : ExternalResource() {
    override fun before() {
        val cleared = CoroutineScope(AndroidUiDispatcher.Main).launch {}
        shadowOf(Looper.getMainLooper()).idle()
        check(cleared.isCompleted) { "An earlier test left the frame clock stuck" }
    }

    override fun after() = shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
}

/** Lets the main thread work until [condition] holds. */
fun waitUntil(what: String, condition: () -> Boolean) {
    val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
    while (true) {
        shadowOf(Looper.getMainLooper()).idle()
        if (condition()) return
        if (System.nanoTime() > end) throw AssertionError("Timed out: $what")
        Thread.sleep(5)
    }
}

/** Scrambles instead of encrypting. */
class FakeSecretBox : SecretBox {
    @Volatile var lost = false
    @Volatile var sealFails = false

    override fun seal(text: String): ByteArray {
        if (sealFails) throw java.security.ProviderException("test")
        return text.reversed().toByteArray()
    }

    override fun open(data: ByteArray): String {
        if (lost) throw SecretLostException()
        return String(data).reversed()
    }
}
