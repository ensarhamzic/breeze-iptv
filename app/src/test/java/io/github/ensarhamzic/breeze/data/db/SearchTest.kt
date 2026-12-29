package io.github.ensarhamzic.breeze.data.db

import androidx.room.Room
import io.github.ensarhamzic.breeze.data.searchText
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class SearchTest {
    private lateinit var db: BreezeDb
    private lateinit var dao: CatalogDao

    @Before
    fun open() {
        db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), BreezeDb::class.java).build()
        dao = db.catalogDao()
    }

    @After
    fun close() = db.close()

    @Test
    fun finds_part_of_word_and_all_words() = runTest {
        insertLive("Šport Klub 1 HD", "Eurosport 2", "HRT 1 HD")

        assertEquals(listOf("Šport Klub 1 HD", "Eurosport 2"), names(search("sport")))
        assertEquals(listOf("Šport Klub 1 HD"), names(search("hd šport")))
        assertEquals(emptyList<String>(), names(search("100%_")))
    }

    @Test
    fun orders_by_first_word_prefix_then_length_then_position() = runTest {
        insertLive("Arena Sport 1", "Sport Klub Premium", "Sport TV 2", "Sport TV 1")

        assertEquals(
            listOf("Sport TV 2", "Sport TV 1", "Sport Klub Premium", "Arena Sport 1"),
            names(search("sport")),
        )
    }

    @Test
    fun blank_query_finds_nothing() = runTest {
        insertLive("HRT 1 HD")

        assertEquals(emptyList<String>(), names(search("")))
        assertEquals(emptyList<String>(), names(search("   ")))
    }

    @Test
    fun uses_only_the_first_six_words() = runTest {
        insertLive("a b c d e f")

        assertEquals(listOf("a b c d e f"), names(search("a b c d e f missing")))
        assertEquals(emptyList<String>(), names(search("a b c d e missing")))
    }

    @Test
    fun stays_within_playlist_type_and_limit() = runTest {
        insertLive("HRT 1", "HRT 2")
        dao.insertPlaylist(playlist(id = 2))
        dao.insertItems(listOf(item(2, ItemType.LIVE, "x", "HRT 3", 0), item(1, ItemType.MOVIE, "m", "HRT film", 0)))

        assertEquals(listOf("HRT 1", "HRT 2"), names(search("hrt")))
        assertEquals(listOf("HRT 1"), names(dao.search(1, ItemType.LIVE, "hrt", limit = 1)))
    }

    @Test
    fun removing_a_playlist_removes_what_it_owns() = runTest {
        insertLive("HRT 1")
        dao.insertCategories(listOf(Category(1, ItemType.LIVE, "c", "News", 0)))
        dao.insertEpisodes(listOf(Episode(1, "s", "e", 1, 1, "Pilot", null, null)))

        dao.deletePlaylist(1)

        for (table in listOf("Playlist", "Item", "Category", "Episode")) {
            assertEquals(table, 0, rows(table))
        }
    }

    private suspend fun insertLive(vararg names: String) {
        dao.insertPlaylist(playlist(id = 1))
        dao.insertItems(names.mapIndexed { i, name -> item(1, ItemType.LIVE, "$i", name, i) })
    }

    private suspend fun search(query: String) = dao.search(1, ItemType.LIVE, query)

    private fun names(items: List<Item>) = items.map { it.name }

    private fun rows(table: String): Int =
        db.openHelper.writableDatabase.query("SELECT COUNT(*) FROM $table").use {
            it.moveToFirst()
            it.getInt(0)
        }

    private fun playlist(id: Long) =
        Playlist(id, "Demo", PlaylistKind.XTREAM, byteArrayOf(1), null, null, null, null, null)

    private fun item(playlistId: Long, type: ItemType, key: String, name: String, position: Int) =
        Item(playlistId, type, key, name, searchText(name), null, "c", position, null, null, null)
}
