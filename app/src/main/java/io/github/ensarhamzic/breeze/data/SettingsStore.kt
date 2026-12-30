package io.github.ensarhamzic.breeze.data

import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.db.Shelf
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen

/** How often lists are refreshed by themselves. */
enum class RefreshEvery(val hours: Int?) { H12(12), H24(24), H48(48), MANUAL(null) }

enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** How a picture is fitted to the screen: whole, stretched over all of it, or cut off at the edges. */
enum class Aspect { FIT, FILL, ZOOM }

data class Settings(
    val refreshEvery: RefreshEvery = RefreshEvery.H24,
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val activePlaylist: Long? = null,
)

private val refreshEvery = stringPreferencesKey("refreshEvery")
private val themeKey = stringPreferencesKey("theme")
private val aspectKey = stringPreferencesKey("aspect")
private val activePlaylist = longPreferencesKey("activePlaylist")

private fun shelfKey(playlistId: Long, type: ItemType) = stringPreferencesKey("${type.name.lowercase(Locale.ROOT)}Shelf.$playlistId")

private const val CATEGORY = "category:"

private fun writeShelf(shelf: Shelf): String = when (shelf) {
    Shelf.All -> "all"
    Shelf.Favorites -> "favorites"
    Shelf.Recent -> "recent"
    is Shelf.Of -> CATEGORY + shelf.categoryKey
}

private fun readShelf(text: String?): Shelf = when {
    text == "favorites" -> Shelf.Favorites
    text == "recent" -> Shelf.Recent
    text?.startsWith(CATEGORY) == true -> Shelf.Of(text.removePrefix(CATEGORY))
    else -> Shelf.All
}

private val readAgainAfter = 10.seconds

/**
 * Reads again after a failed read, for as long as it takes. [meanwhile] can stand in for the value
 * that could not be read.
 */
fun <T> Flow<T>.retryUnreadable(meanwhile: suspend FlowCollector<T>.() -> Unit = {}): Flow<T> =
    retryWhen { cause, _ ->
        if (cause !is IOException) return@retryWhen false
        meanwhile()
        delay(readAgainAfter)
        true
    }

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

    /** The default while the settings cannot be read. */
    val theme: Flow<ThemeMode> = settings
        .map { it.theme }
        .retryUnreadable { emit(Settings().theme) }
        .distinctUntilChanged()

    suspend fun update(change: (Settings) -> Settings) {
        store.edit { preferences ->
            val new = change(read(preferences))
            preferences[refreshEvery] = new.refreshEvery.name
            preferences[themeKey] = new.theme.name
            val id = new.activePlaylist
            if (id == null) preferences.remove(activePlaylist) else preferences[activePlaylist] = id
        }
    }

    /** What the tab with that [type] showed last for a playlist. */
    fun shelf(playlistId: Long, type: ItemType): Flow<Shelf> =
        store.data.map { readShelf(it[shelfKey(playlistId, type)]) }.distinctUntilChanged()

    suspend fun setShelf(playlistId: Long, type: ItemType, shelf: Shelf) {
        store.edit { it[shelfKey(playlistId, type)] = writeShelf(shelf) }
    }

    val aspect: Flow<Aspect> = store.data.map { named(it[aspectKey]) ?: Aspect.FIT }.distinctUntilChanged()

    suspend fun setAspect(aspect: Aspect) {
        store.edit { it[aspectKey] = aspect.name }
    }

    /** For a playlist that is removed. */
    suspend fun forgetShelves(playlistId: Long) {
        store.edit { for (type in ItemType.entries) it.remove(shelfKey(playlistId, type)) }
    }

    private fun read(preferences: Preferences): Settings {
        val defaults = Settings()
        return Settings(
            refreshEvery = named(preferences[refreshEvery]) ?: defaults.refreshEvery,
            theme = named(preferences[themeKey]) ?: defaults.theme,
            activePlaylist = preferences[activePlaylist],
        )
    }

    /** Null also for a value that this version of the app does not know. */
    private inline fun <reified T : Enum<T>> named(name: String?): T? = enumValues<T>().firstOrNull { it.name == name }
}
