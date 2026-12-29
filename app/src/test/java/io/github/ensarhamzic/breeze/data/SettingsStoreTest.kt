package io.github.ensarhamzic.breeze.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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

    @Test fun unknown_saved_values_fall_back_to_the_defaults() = runBlocking {
        withStore { store, preferences ->
            preferences.edit {
                it[stringPreferencesKey("refreshEvery")] = "H1"
                it[stringPreferencesKey("theme")] = "SEPIA"
            }
            assertEquals(Settings(RefreshEvery.H24, ThemeMode.SYSTEM), store.settings.first())
        }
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
