package io.github.ensarhamzic.breeze.data

import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

data class Settings(val activePlaylist: Long? = null)

private val activePlaylist = longPreferencesKey("activePlaylist")

/** A damaged file is replaced by the defaults instead of stopping the app. */
fun settingsStore(
    scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
    file: () -> File,
) = SettingsStore(
    PreferenceDataStoreFactory.create(
        corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
        scope = scope,
        produceFile = file,
    ),
)

class SettingsStore(private val store: DataStore<Preferences>) {
    val settings: Flow<Settings> = store.data.map(::read)

    suspend fun update(change: (Settings) -> Settings) {
        store.edit { preferences ->
            val new = change(read(preferences))
            val id = new.activePlaylist
            if (id == null) preferences.remove(activePlaylist) else preferences[activePlaylist] = id
        }
    }

    private fun read(preferences: Preferences) = Settings(preferences[activePlaylist])
}
