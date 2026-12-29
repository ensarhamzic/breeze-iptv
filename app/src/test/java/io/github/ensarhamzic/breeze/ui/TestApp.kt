package io.github.ensarhamzic.breeze.ui

import android.os.Looper
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import io.github.ensarhamzic.breeze.data.SettingsStore
import io.github.ensarhamzic.breeze.data.db.BreezeDb
import io.github.ensarhamzic.breeze.data.db.CatalogDao
import io.github.ensarhamzic.breeze.data.db.Playlist
import io.github.ensarhamzic.breeze.data.m3u.M3uClient
import io.github.ensarhamzic.breeze.data.playlist.PlaylistRepository
import io.github.ensarhamzic.breeze.data.playlist.SecretBox
import io.github.ensarhamzic.breeze.data.playlist.SecretLostException
import io.github.ensarhamzic.breeze.data.refresh.CatalogImporter
import io.github.ensarhamzic.breeze.data.refresh.CatalogLabels
import io.github.ensarhamzic.breeze.data.refresh.RefreshService
import io.github.ensarhamzic.breeze.data.xtream.XtreamClient
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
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
    private val db =
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), BreezeDb::class.java).build()
    private val settings =
        SettingsStore(PreferenceDataStoreFactory.create(scope = scope) { File(folder, "settings.preferences_pb") })
    val playlists: PlaylistRepository
    val refresh: RefreshService
    val address: String

    init {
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
        val xtream = XtreamClient(http)
        val m3u = M3uClient(http)
        val real = db.catalogDao()
        val dao = object : CatalogDao by real {
            override suspend fun insertPlaylist(playlist: Playlist): Long {
                beforeWrite()
                return real.insertPlaylist(playlist)
            }

            override suspend fun updatePlaylist(playlist: Playlist) {
                beforeWrite()
                real.updatePlaylist(playlist)
            }
        }
        playlists = PlaylistRepository(dao, box, settings, xtream, m3u)
        refresh = RefreshService(
            CatalogImporter(db, playlists, xtream, m3u, CatalogLabels("Other", "Untitled")), scope,
        )
    }

    /** Really loads the playlist, unlike [loads] alone. */
    fun load(id: Long) {
        loads += id
        scope.launch { refresh.refresh(id) }
    }

    fun saved(): List<Playlist> = runBlocking { playlists.playlists.first() }

    fun activeId(): Long? = runBlocking { playlists.active.first()?.id }

    override fun close() {
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        db.close()
        server.close()
    }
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
