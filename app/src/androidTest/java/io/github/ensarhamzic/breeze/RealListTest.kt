package io.github.ensarhamzic.breeze

import android.os.Bundle
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ensarhamzic.breeze.data.Downloads
import io.github.ensarhamzic.breeze.data.db.BreezeDb
import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.db.openBreezeDb
import io.github.ensarhamzic.breeze.data.db.search
import io.github.ensarhamzic.breeze.data.m3u.M3uClient
import io.github.ensarhamzic.breeze.data.playlist.KeystoreSecretBox
import io.github.ensarhamzic.breeze.data.playlist.PlaylistRepository
import io.github.ensarhamzic.breeze.data.playlist.Source
import io.github.ensarhamzic.breeze.data.refresh.CatalogImporter
import io.github.ensarhamzic.breeze.data.refresh.CatalogLabels
import io.github.ensarhamzic.breeze.data.refresh.RefreshService
import io.github.ensarhamzic.breeze.data.refresh.RefreshState
import io.github.ensarhamzic.breeze.data.settingsStore
import io.github.ensarhamzic.breeze.data.xtream.XtreamClient
import io.github.ensarhamzic.breeze.data.xtream.XtreamLogin
import io.github.ensarhamzic.breeze.data.xtream.webAddress
import java.io.File
import java.security.KeyStore
import java.util.Locale
import kotlin.time.DurationUnit
import kotlin.time.measureTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

private const val NAME = "real-list.db"
private const val KEY_ALIAS = "breeze.reallist"
private const val MANY_CHANNELS = 20_000
private const val RUNS = 20
private const val SEARCH_MS = 30.0
private val QUERIES = listOf("a", "hr", "sport", "the", "hrt 1", "zzzqqq")

/**
 * Loads a real list and searches in it, in all three parts of it as the app does. Run it with the arguments
 * server (like http://example.test:8080), username and password. Without them everything is skipped.
 * Nothing here may print them.
 */
@RunWith(AndroidJUnit4::class)
class RealListTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val arguments = InstrumentationRegistry.getArguments()
    private val login = XtreamLogin(
        arguments.getString("server").orEmpty(), arguments.getString("username").orEmpty(), arguments.getString("password").orEmpty(),
    )
    private val settingsFile = File(context.cacheDir, "real-list.preferences_pb")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Before fun open() {
        assumeTrue("No login given", login.server.isNotEmpty() && login.username.isNotEmpty() && login.password.isNotEmpty())
        clean()
    }

    @After fun close() {
        scope.cancel()
        clean()
    }

    private fun clean() {
        context.deleteDatabase(NAME)
        settingsFile.delete()
        KeyStore.getInstance("AndroidKeyStore").run {
            load(null)
            deleteEntry(KEY_ALIAS)
        }
    }

    @Test fun xtream_loads_and_is_searched_quickly() = check("xtream", Source.Xtream(login))

    @Test fun m3u_loads_and_is_searched_quickly() {
        val server = webAddress(login.server) ?: throw AssertionError("The server is not an address")
        val list = server.newBuilder().addPathSegment("get.php")
            .addQueryParameter("username", login.username).addQueryParameter("password", login.password)
            .addQueryParameter("type", "m3u_plus").addQueryParameter("output", "ts").build()
        check("m3u", Source.M3u(list.toString()))
    }

    private fun check(what: String, source: Source) = runBlocking {
        val db = openBreezeDb(context, NAME)
        try {
            val http = OkHttpClient()
            val xtream = XtreamClient(http)
            val m3u = M3uClient(http)
            val playlists = PlaylistRepository(db.catalogDao(), KeystoreSecretBox(KEY_ALIAS), settingsStore(scope) { settingsFile }, xtream, m3u)
            val refresh = RefreshService(CatalogImporter(db, playlists, xtream, m3u, CatalogLabels("Other", "Untitled"), Downloads(File(context.cacheDir, "lists-real"))), scope)
            val id = playlists.add("Real", source)
            val loading = measureTime { assertEquals(RefreshState.Idle, refresh.refresh(id)) }
            val counts = ItemType.entries.associateWith { count(db, it) }
            report("$what: loaded in ${loading.inWholeMilliseconds} ms, $counts")
            assertTrue("$counts", counts.getValue(ItemType.LIVE) > MANY_CHANNELS)
            assertTrue("$counts", counts.values.all { it > 0 })

            val slowest = QUERIES.maxOf { query -> median { ItemType.entries.forEach { db.catalogDao().search(id, it, query) } } }
            report("$what: slowest median search ${String.format(Locale.ROOT, "%.1f", slowest)} ms, limit $SEARCH_MS ms")
            assertTrue("slowest median $slowest ms", slowest < SEARCH_MS)
        } finally {
            db.close()
        }
    }

    private suspend fun median(work: suspend () -> Unit): Double =
        List(RUNS) { measureTime { work() }.toDouble(DurationUnit.MILLISECONDS) }.sorted()[RUNS / 2]

    private fun count(db: BreezeDb, type: ItemType): Int =
        db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM Item WHERE type = ?", arrayOf(type.name)).use {
            it.moveToFirst()
            it.getInt(0)
        }

    private fun report(line: String) {
        Log.i("RealListTest", line)
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString("stream", "$line\n") })
    }
}
