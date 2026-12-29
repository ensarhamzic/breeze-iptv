package io.github.ensarhamzic.breeze

import android.content.Context
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.work.WorkManager
import io.github.ensarhamzic.breeze.data.SettingsStore
import io.github.ensarhamzic.breeze.data.settingsStore
import io.github.ensarhamzic.breeze.data.db.BreezeDb
import io.github.ensarhamzic.breeze.data.db.openBreezeDb
import io.github.ensarhamzic.breeze.data.guide.GuideImporter
import io.github.ensarhamzic.breeze.data.m3u.M3uClient
import io.github.ensarhamzic.breeze.data.playlist.KeystoreSecretBox
import io.github.ensarhamzic.breeze.data.playlist.PlaylistRepository
import io.github.ensarhamzic.breeze.data.playlist.SecretBox
import io.github.ensarhamzic.breeze.data.refresh.AutoRefresh
import io.github.ensarhamzic.breeze.data.refresh.CatalogImporter
import io.github.ensarhamzic.breeze.data.refresh.CatalogLabels
import io.github.ensarhamzic.breeze.data.refresh.RefreshService
import io.github.ensarhamzic.breeze.data.refresh.RefreshState
import io.github.ensarhamzic.breeze.data.refresh.followSettings
import io.github.ensarhamzic.breeze.data.refresh.isOnline
import io.github.ensarhamzic.breeze.data.xtream.XtreamClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/** The one place where the parts of the app are created and connected. */
class AppContainer(context: Context, private val secretBox: SecretBox = KeystoreSecretBox()) {
    val appContext: Context = context.applicationContext

    /** For work that goes on when the screen that started it is gone. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val db: BreezeDb by lazy { openBreezeDb(appContext, "breeze.db") }

    /** Shared by everything that talks to a server. */
    val http: OkHttpClient by lazy { OkHttpClient() }

    val xtream: XtreamClient by lazy { XtreamClient(http) }

    val m3u: M3uClient by lazy { M3uClient(http) }

    val settings: SettingsStore by lazy {
        settingsStore { appContext.preferencesDataStoreFile("settings") }
    }

    val playlists: PlaylistRepository by lazy {
        PlaylistRepository(db.catalogDao(), secretBox, settings, xtream, m3u)
    }

    val refresh: RefreshService by lazy {
        val labels = CatalogLabels(
            other = appContext.getString(R.string.category_other),
            untitled = appContext.getString(R.string.untitled),
        )
        RefreshService(CatalogImporter(db, playlists, xtream, m3u, labels), scope)
    }

    val guide: GuideImporter by lazy { GuideImporter(db, playlists, http) }

    val autoRefresh: AutoRefresh by lazy {
        AutoRefresh(db.catalogDao(), playlists, settings, refresh, guide, online = { isOnline(appContext) })
    }

    /** Returns at once; the check goes on by itself. */
    fun appOpened() {
        scope.launch { autoRefresh.checkActive() }
    }

    /**
     * For when the person asks for it. Returns at once; the list, and after it the guide, load by
     * themselves. [acceptSmaller] is as in [RefreshService.refresh].
     */
    fun loadPlaylist(id: Long, acceptSmaller: Boolean = false): Job = scope.launch {
        // After a failed list, the guide would only ask the same server again.
        if (refresh.refresh(id, acceptSmaller) !is RefreshState.Failed) autoRefresh.loadGuide(id)
    }

    /** Keeps the background job in line with the settings for as long as the process lives. */
    fun keepRefreshScheduled() {
        scope.launch { followSettings(settings, WorkManager.getInstance(appContext)) }
    }
}
