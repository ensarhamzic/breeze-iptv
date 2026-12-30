package io.github.ensarhamzic.breeze

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.ItemType.LIVE
import io.github.ensarhamzic.breeze.data.playlist.Source
import io.github.ensarhamzic.breeze.data.refresh.RefreshState.Idle
import io.github.ensarhamzic.breeze.data.refresh.RefreshState.MuchSmaller
import io.github.ensarhamzic.breeze.data.refresh.Shrunk
import io.github.ensarhamzic.breeze.ui.FakeSecretBox
import io.github.ensarhamzic.breeze.ui.FinishFrames
import io.github.ensarhamzic.breeze.ui.response
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities

@RunWith(RobolectricTestRunner::class)
class AppContainerTest {
    /** A refresh changes what screens watch, also when no screen is there. */
    @get:Rule val frames = FinishFrames()

    private val app: Application = RuntimeEnvironment.getApplication()
    private val container = AppContainer(app, FakeSecretBox())
    private val server = MockWebServer()
    private val requests = CopyOnWriteArrayList<String>()
    @Volatile private var listCode = 200

    @Before fun open() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.url.encodedPath
                requests += path
                if (path != "/list.m3u") return response("<tv></tv>")
                return response(
                    "#EXTM3U url-tvg=\"${server.url("/guide.xml")}\"\n" +
                        "#EXTINF:-1 tvg-id=\"one.test\",One\nhttp://example.test:8080/1.ts\n",
                    listCode,
                )
            }
        }
        server.start()
        val manager = app.getSystemService(ConnectivityManager::class.java)
        val capabilities = ShadowNetworkCapabilities.newInstance()
        shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, capabilities)
    }

    @After fun close() {
        container.db.close()
        server.close()
    }

    private fun add(): Long = runBlocking {
        container.playlists.add("Home", Source.M3u(server.url("/list.m3u").toString()))
    }.also { requests.clear() }

    @Test fun the_guide_loads_after_the_list() {
        val id = add()

        runBlocking { container.loadPlaylist(id).join() }

        assertEquals(listOf("/list.m3u", "/guide.xml"), requests)
    }

    @Test fun a_smaller_list_is_asked_about_and_can_be_accepted() {
        val id = add()
        val old = (1..10).map { Item(id, LIVE, "old$it", "Old", "old", null, "c", it, "one.test", null, null) }
        runBlocking { container.db.catalogDao().insertItems(old) }

        runBlocking { container.loadPlaylist(id).join() }
        assertEquals(MuchSmaller(listOf(Shrunk(LIVE, 10, 1))), container.refresh.state(id).value)

        runBlocking { container.loadPlaylist(id, acceptSmaller = true).join() }
        assertEquals(Idle, container.refresh.state(id).value)
    }

    @Test fun the_guide_loads_for_the_old_list_when_the_new_one_is_much_smaller() {
        val id = add()
        guideAddress(id)
        val old = (1..10).map { Item(id, LIVE, "old$it", "Old", "old", null, "c", it, "one.test", null, null) }
        runBlocking { container.db.catalogDao().insertItems(old) }

        runBlocking { container.loadPlaylist(id).join() }

        assertEquals(listOf("/list.m3u", "/guide.xml"), requests)
    }

    @Test fun pictures_get_another_chance_with_a_refresh_and_a_network() {
        val id = add()
        val pictures = container.pictures
        pictures.died("a")
        runBlocking { container.loadPlaylist(id).join() }
        assertFalse(pictures.isDead("a"))

        pictures.died("a")
        val manager = app.getSystemService(ConnectivityManager::class.java)
        shadowOf(manager).networkCallbacks.forEach { it.onAvailable(manager.activeNetwork!!) }
        assertFalse(pictures.isDead("a"))
    }

    @Test fun pictures_get_another_chance_with_an_automatic_refresh() {
        val id = add()
        val pictures = container.pictures
        pictures.died("a")

        runBlocking { container.autoRefresh.checkAll() }
        assertEquals("/list.m3u", requests.first())
        assertFalse(pictures.isDead("a"))

        // The list is new, so nothing is refreshed.
        pictures.died("a")
        runBlocking { container.autoRefresh.checkAll() }
        assertTrue(pictures.isDead("a"))
    }

    private fun guideAddress(id: Long) = container.db.openHelper.writableDatabase.execSQL(
        "UPDATE Playlist SET guideUrl = ? WHERE id = ?", arrayOf<Any>(server.url("/guide.xml").toString(), id),
    )

    @Test fun a_failed_list_is_not_followed_by_anything() {
        val id = add()
        listCode = 500

        runBlocking { container.loadPlaylist(id).join() }

        assertEquals(listOf("/list.m3u"), requests)
    }
}
