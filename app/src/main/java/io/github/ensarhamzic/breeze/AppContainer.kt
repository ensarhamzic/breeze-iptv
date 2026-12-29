package io.github.ensarhamzic.breeze

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.room.Room
import io.github.ensarhamzic.breeze.data.SettingsStore
import io.github.ensarhamzic.breeze.data.db.BreezeDb
import io.github.ensarhamzic.breeze.data.m3u.M3uClient
import io.github.ensarhamzic.breeze.data.playlist.KeystoreSecretBox
import io.github.ensarhamzic.breeze.data.playlist.PlaylistRepository
import io.github.ensarhamzic.breeze.data.xtream.XtreamClient
import okhttp3.OkHttpClient

/** The one place where the parts of the app are created and connected. */
class AppContainer(context: Context) {
    val appContext: Context = context.applicationContext

    val db: BreezeDb by lazy {
        Room.databaseBuilder(appContext, BreezeDb::class.java, "breeze.db").build()
    }

    /** Shared by everything that talks to a server. */
    val http: OkHttpClient by lazy { OkHttpClient() }

    val xtream: XtreamClient by lazy { XtreamClient(http) }

    val m3u: M3uClient by lazy { M3uClient(http) }

    val settings: SettingsStore by lazy {
        SettingsStore(
            PreferenceDataStoreFactory.create { appContext.preferencesDataStoreFile("settings") },
        )
    }

    val playlists: PlaylistRepository by lazy {
        PlaylistRepository(db.catalogDao(), KeystoreSecretBox(), settings, xtream, m3u)
    }
}
