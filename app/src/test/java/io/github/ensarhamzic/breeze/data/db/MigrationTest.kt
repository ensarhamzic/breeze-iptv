package io.github.ensarhamzic.breeze.data.db

import android.database.sqlite.SQLiteDatabase
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** Room itself compares the migrated tables with the current entities when it opens the database. */
@RunWith(RobolectricTestRunner::class)
class MigrationTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun from_1_keeps_playlists_and_lists() = runBlocking {
        val file = File(folder.root, "test.db")
        create(file, version = 1).use {
            it.execSQL("INSERT INTO Playlist VALUES (5, 'Demo', 'M3U', x'0102', 1, 2, 3, 4, 'UNREACHABLE')")
            it.execSQL("INSERT INTO Item VALUES (5, 'LIVE', 'k', 'One', 'one', NULL, '', 0, NULL, 'ts', NULL)")
        }

        val db = openBreezeDb(RuntimeEnvironment.getApplication(), file.path)
        try {
            val playlist = db.catalogDao().playlist(5)!!
            assertArrayEquals(byteArrayOf(1, 2), playlist.secret)
            assertEquals(
                Playlist(5, "Demo", PlaylistKind.M3U, playlist.secret, 1, 2, 3, 4, "UNREACHABLE"),
                playlist,
            )
            assertNull(playlist.guideUrl)
            assertEquals(listOf("One"), db.catalogDao().search(5, ItemType.LIVE, "one").map { it.name })
            db.stagingDao().clearAllItems()
        } finally {
            db.close()
        }
    }

    @Test fun from_2_keeps_the_list_and_adds_the_guide() = runBlocking {
        val file = File(folder.root, "test.db")
        create(file, version = 2).use {
            it.execSQL("INSERT INTO Playlist VALUES (5, 'Demo', 'M3U', x'0102', 1, 2, 3, 4, NULL, 'http://example.test')")
            it.execSQL("INSERT INTO Item VALUES (5, 'LIVE', 'k', 'One', 'one', NULL, '', 0, 'one.hr', 'ts', NULL)")
        }

        val db = openBreezeDb(RuntimeEnvironment.getApplication(), file.path)
        try {
            val playlist = db.catalogDao().playlist(5)!!
            assertEquals("http://example.test", playlist.guideUrl)
            assertEquals(4L, playlist.guideUpdatedAt)
            assertEquals(listOf("One"), db.catalogDao().search(5, ItemType.LIVE, "one").map { it.name })
            val guide = db.guideDao().nowNext(5, listOf("one.hr"), 0).first()
            assertEquals(mapOf("one.hr" to NowNext(null, null)), guide)
        } finally {
            db.close()
        }
    }

    @Test fun from_3_adds_the_attempt_times() = runBlocking {
        val file = File(folder.root, "test.db")
        create(file, version = 3).use {
            it.execSQL("INSERT INTO Playlist VALUES (5, 'Demo', 'M3U', x'0102', 1, 2, 3, 4, NULL, 'http://example.test')")
            it.execSQL("INSERT INTO Programme VALUES (5, 'one.hr', 0, 10, 'News')")
        }

        val db = openBreezeDb(RuntimeEnvironment.getApplication(), file.path)
        try {
            val playlist = db.catalogDao().playlist(5)!!
            assertEquals(4L, playlist.guideUpdatedAt)
            assertNull(playlist.triedAt)
            assertNull(playlist.guideTriedAt)
            val guide = db.guideDao().nowNext(5, listOf("one.hr"), 0).first()
            assertEquals("News", guide.getValue("one.hr").now?.title)
        } finally {
            db.close()
        }
    }

    @Test fun from_4_keeps_the_list_and_adds_the_library() = runBlocking {
        val file = File(folder.root, "test.db")
        create(file, version = 4).use {
            it.execSQL("INSERT INTO Playlist VALUES (5, 'Demo', 'M3U', x'0102', 1, 2, 3, 4, NULL, NULL, 6, 7)")
            it.execSQL("INSERT INTO Item VALUES (5, 'LIVE', 'k', 'One', 'one', NULL, 'c', 0, 'one.hr', 'ts', NULL)")
            it.execSQL("INSERT INTO Category VALUES (5, 'LIVE', 'c', 'News', 0)")
        }

        val db = openBreezeDb(RuntimeEnvironment.getApplication(), file.path)
        try {
            assertEquals(6L, db.catalogDao().playlist(5)!!.triedAt)
            assertEquals(listOf("One"), db.catalogDao().search(5, ItemType.LIVE, "one").map { it.name })
            val library = db.libraryDao()
            library.setFavorite(5, ItemType.LIVE, "k", true)
            library.recordWatch(Watch(5, ItemType.LIVE, "k", positionMs = 0, durationMs = 0, watchedAt = 1))
            library.setHidden(5, ItemType.LIVE, "c", true)
            val shelves = library.shelves(5, ItemType.LIVE).first()
            assertEquals(Shelves(emptyList(), listOf(CategoryCount("c", "News", 1, true)), 1, 1), shelves)
        } finally {
            db.close()
        }
    }

    @Test fun from_5_keeps_what_was_watched_and_the_episodes() = runBlocking {
        val file = File(folder.root, "test.db")
        create(file, version = 5).use {
            it.execSQL("INSERT INTO Playlist VALUES (5, 'Demo', 'M3U', x'0102', 1, 2, 3, 4, NULL, NULL, 6, 7)")
            it.execSQL("INSERT INTO Item VALUES (5, 'MOVIE', 'm', 'One', 'one', NULL, 'c', 0, NULL, 'mkv', NULL)")
            it.execSQL("INSERT INTO Watch VALUES (5, 'MOVIE', 'm', '', 600000, 6000000, 9, 1)")
            it.execSQL("INSERT INTO Item VALUES (5, 'SERIES', 's', 'Show', 'show', NULL, 'c', 0, NULL, NULL, NULL)")
            it.execSQL("INSERT INTO Watch VALUES (5, 'SERIES', 's', 'e', 700000, 6000000, 10, 1)")
            it.execSQL("INSERT INTO Episode VALUES (5, 's', 'e', 1, 2, 'Two', 'mkv', NULL)")
            // The same number twice, which stay in the order they came in, and not in that of their keys.
            it.execSQL("INSERT INTO Episode VALUES (5, 's', 'z', 1, 3, 'Three', 'mkv', 'http://example.test/z')")
            it.execSQL("INSERT INTO Episode VALUES (5, 's', 'a', 1, 3, 'Three again', NULL, 'http://example.test/a')")
            it.execSQL("INSERT INTO Episode VALUES (5, 't', 'x', 1, 1, 'Other', 'mp4', NULL)")
        }

        val db = openBreezeDb(RuntimeEnvironment.getApplication(), file.path)
        try {
            assertEquals(listOf("m"), db.libraryDao().lastWatches(5, ItemType.MOVIE).map { it.item.key })
            val dao = db.catalogDao()
            assertEquals(
                listOf(
                    Episode(5, "s", "e", 1, 2, "Two", "mkv", null),
                    Episode(5, "s", "z", 1, 3, "Three", "mkv", "http://example.test/z"),
                    Episode(5, "s", "a", 1, 3, "Three again", null, "http://example.test/a"),
                ),
                dao.episodes(5, "s").first(),
            )
            assertEquals(listOf(Episode(5, "t", "x", 1, 1, "Other", "mp4", null)), dao.episodes(5, "t").first())
            assertEquals(700_000L, db.libraryDao().watch(5, ItemType.SERIES, "s", "e")?.positionMs)
            assertEquals(listOf("e"), db.libraryDao().lastWatches(5, ItemType.SERIES).map { it.episodeKey })
            // The same episode in another series, which version 5 could not hold.
            dao.insertEpisodes(listOf(Episode(5, "t", "e", 1, 2, "Two", "mkv", null)))
            assertEquals(listOf("x", "e"), dao.episodes(5, "t").first().map { it.key })
            assertEquals(3, dao.episodes(5, "s").first().size)
            dao.deletePlaylist(5)
            assertEquals(emptyList<Episode>(), dao.episodes(5, "s").first())
        } finally {
            db.close()
        }
    }

    @Test fun from_6_keeps_everything_and_knows_no_archive_yet() = runBlocking {
        val file = File(folder.root, "test.db")
        create(file, version = 6).use {
            it.execSQL("INSERT INTO Playlist VALUES (5, 'Demo', 'XTREAM', x'0102', 1, 2, 3, 4, NULL, NULL, 6, 7)")
            it.execSQL("INSERT INTO Item VALUES (5, 'LIVE', 'k', 'One', 'one', NULL, 'c', 0, 'one.hr', NULL, NULL)")
            it.execSQL("INSERT INTO Category VALUES (5, 'LIVE', 'c', 'News', 0)")
            it.execSQL("INSERT INTO Programme VALUES (5, 'one.hr', 0, 10, 'News')")
            it.execSQL("INSERT INTO Favorite VALUES (5, 'LIVE', 'k', 0)")
            it.execSQL("INSERT INTO Watch VALUES (5, 'LIVE', 'k', '', 0, 0, 9, 1, 0)")
            it.execSQL("INSERT INTO Episode VALUES (5, 's', 'e', 1, 2, 'Two', 'mkv', NULL, 60, 'http://example.test/p')")
        }

        val db = openBreezeDb(RuntimeEnvironment.getApplication(), file.path)
        try {
            val playlist = db.catalogDao().playlist(5)!!
            assertEquals(7L, playlist.guideTriedAt)
            assertNull(playlist.serverZone)
            val item = db.catalogDao().search(5, ItemType.LIVE, "one").single()
            assertEquals(Item(5, ItemType.LIVE, "k", "One", "one", null, "c", 0, "one.hr", null, null), item)
            assertNull(item.archiveDays)
            assertNull(item.archiveUrl)
            val shelves = db.libraryDao().shelves(5, ItemType.LIVE).first()
            assertEquals(Shelves(listOf(CategoryCount("c", "News", 1, false)), emptyList(), 1, 1), shelves)
            assertEquals("News", db.guideDao().nowNext(5, listOf("one.hr"), 0).first().getValue("one.hr").now?.title)
            assertEquals(60, db.catalogDao().episodes(5, "s").first().single().durationSec)
        } finally {
            db.close()
        }
    }

    /** The database as an app with that [version] left it, made from the exported schema. */
    private fun create(file: File, version: Int): SQLiteDatabase {
        val schema = File("schemas/${BreezeDb::class.java.name}/$version.json").readText()
        val database = JSONObject(schema).getJSONObject("database")
        val db = SQLiteDatabase.openOrCreateDatabase(file, null)
        for (table in database.getJSONArray("entities").objects()) {
            val name = table.getString("tableName")
            db.execSQL(table.getString("createSql").replace("\${TABLE_NAME}", name))
            for (index in table.optJSONArray("indices")?.objects().orEmpty()) {
                db.execSQL(index.getString("createSql").replace("\${TABLE_NAME}", name))
            }
        }
        val setup = database.getJSONArray("setupQueries")
        for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
        db.version = version
        return db
    }

    private fun JSONArray.objects(): List<JSONObject> = List(length(), ::getJSONObject)
}
