package io.github.ensarhamzic.breeze.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.db.ItemType.LIVE
import io.github.ensarhamzic.breeze.data.db.ItemType.MOVIE
import io.github.ensarhamzic.breeze.data.db.ItemType.SERIES
import io.github.ensarhamzic.breeze.data.db.Shelf
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SettingsStoreTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun a_damaged_file_starts_over() = runBlocking {
        val file = File(folder.root, "settings.preferences_pb").apply { writeBytes(ByteArray(64) { -1 }) }
        val job = Job()
        val store = settingsStore(CoroutineScope(Dispatchers.IO + job)) { file }

        assertEquals(Settings(), store.settings.first())
        store.update { it.copy(activePlaylist = 7) }
        assertEquals(Settings(activePlaylist = 7), store.settings.first())
        job.cancelAndJoin()
    }

    @Test fun keeps_every_setting() = runBlocking {
        withStore { store, _ ->
            val chosen = Settings(RefreshEvery.MANUAL, ThemeMode.DARK, activePlaylist = 7)
            store.update { chosen }
            assertEquals(chosen, store.settings.first())
        }
    }

    @Test fun keeps_a_shelf_for_every_playlist() = runBlocking {
        withStore { store, _ ->
            val shelves = listOf(Shelf.Favorites, Shelf.Recent, Shelf.All, Shelf.Of("favorites"), Shelf.Of(""))
            shelves.forEachIndexed { i, shelf -> store.setShelf(i.toLong(), LIVE, shelf) }
            store.update { it.copy(theme = ThemeMode.DARK) }

            assertEquals(shelves, shelves.indices.map { store.shelf(it.toLong(), LIVE).first() })
            assertEquals(Shelf.All, store.shelf(99, LIVE).first())
        }
    }

    @Test fun every_tab_has_its_own_shelf() = runBlocking {
        withStore { store, _ ->
            store.setShelf(1, MOVIE, Shelf.Recent)
            store.setShelf(1, SERIES, Shelf.Favorites)
            assertEquals(listOf(Shelf.All, Shelf.Recent, Shelf.Favorites), ItemType.entries.map { store.shelf(1, it).first() })

            store.forgetShelves(1)
            assertEquals(List(3) { Shelf.All }, ItemType.entries.map { store.shelf(1, it).first() })
        }
    }

    @Test fun keeps_the_aspect_ratio() = runBlocking {
        withStore { store, preferences ->
            assertEquals(Aspect.FIT, store.aspect.first())
            store.setAspect(Aspect.ZOOM)
            store.update { it.copy(theme = ThemeMode.DARK) }
            assertEquals(Aspect.ZOOM, store.aspect.first())

            preferences.edit { it[stringPreferencesKey("aspect")] = "OVAL" }
            assertEquals(Aspect.FIT, store.aspect.first())
        }
    }

    @Test fun unknown_saved_values_fall_back_to_the_defaults() = runBlocking {
        withStore { store, preferences ->
            preferences.edit {
                it[stringPreferencesKey("refreshEvery")] = "H1"
                it[stringPreferencesKey("theme")] = "SEPIA"
            }
            assertEquals(Settings(RefreshEvery.H24, ThemeMode.SYSTEM), store.settings.first())
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun the_theme_is_the_default_while_unreadable_and_then_the_saved_one() = runTest {
        var reads = 0
        val store = SettingsStore(
            object : DataStore<Preferences> {
                override val data = flow {
                    if (reads++ == 0) throw IOException("busy")
                    emit(preferencesOf(stringPreferencesKey("theme") to "DARK"))
                }

                override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences) =
                    error("Not written")
            },
        )

        assertEquals(listOf(ThemeMode.SYSTEM, ThemeMode.DARK), store.theme.take(2).toList())
        assertTrue(testScheduler.currentTime > 0)
    }

    private suspend fun withStore(block: suspend (SettingsStore, DataStore<Preferences>) -> Unit) {
        val job = Job()
        val preferences = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) {
            File(folder.root, "settings.preferences_pb")
        }
        block(SettingsStore(preferences), preferences)
        job.cancelAndJoin()
    }
}
