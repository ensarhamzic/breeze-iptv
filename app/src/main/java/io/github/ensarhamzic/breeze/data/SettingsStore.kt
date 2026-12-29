package io.github.ensarhamzic.breeze.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

data class Settings(val activePlaylist: Long? = null)

private val activePlaylist = longPreferencesKey("activePlaylist")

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
