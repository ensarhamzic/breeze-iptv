package io.github.ensarhamzic.breeze

import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewTreeObserver
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.drawable.toDrawable
import io.github.ensarhamzic.breeze.data.ThemeMode
import io.github.ensarhamzic.breeze.ui.shell.BreezeShell
import io.github.ensarhamzic.breeze.ui.theme.BreezeTheme
import java.util.Locale

// What enableEdgeToEdge puts behind the navigation buttons if nothing else is said.
private val lightScrim = Color.argb(0xe6, 0xFF, 0xFF, 0xFF)
private val darkScrim = Color.argb(0x80, 0x1b, 0x1b, 0x1b)

class MainActivity : ComponentActivity() {
    /** The texts are in English only, so the rules for numbers and plurals must be too. */
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        // Everything that isn't set here goes on following the phone. The size of text counts as set unless it is 0.
        applyOverrideConfiguration(Configuration().apply { fontScale = 0f; setLocale(Locale.ENGLISH) })
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Otherwise the volume keys change the ringer until something is heard.
        volumeControlStream = AudioManager.STREAM_MUSIC
        val container = (application as BreezeApp).container
        var isKnown = false
        setContent {
            val theme by remember { container.settings.theme }.collectAsState(initial = null)
            theme?.let {
                Content(it, container)
                SideEffect { isKnown = true }
            }
        }
        // Until the theme is read nothing is drawn, so that the wrong colors never show.
        val content = findViewById<View>(android.R.id.content)
        content.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (isKnown) content.viewTreeObserver.removeOnPreDrawListener(this)
                return isKnown
            }
        })
    }

    @Composable
    private fun Content(theme: ThemeMode, container: AppContainer) {
        val dark = when (theme) {
            ThemeMode.SYSTEM -> isSystemInDarkTheme()
            ThemeMode.LIGHT -> false
            ThemeMode.DARK -> true
        }
        LaunchedEffect(theme) { tellSystem(theme) }
        LaunchedEffect(dark) {
            enableEdgeToEdge(
                statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark },
                navigationBarStyle = SystemBarStyle.auto(lightScrim, darkScrim) { dark },
            )
        }
        BreezeTheme(dark = dark) {
            val background = MaterialTheme.colorScheme.background.toArgb()
            // Seen for a moment while the window changes its size.
            LaunchedEffect(background) { window.setBackgroundDrawable(background.toDrawable()) }
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                BreezeShell(
                    container.playlists, container::liveViewModel, container::vodViewModel, container::detailViewModel,
                    container::searchViewModel, container::playerViewModel, container::playlistViewModel, container.pictures,
                    { container.loadPlaylist(it) },
                )
            }
        }
    }

    /** From Android 12 the window that shows before the app has drawn follows the choice too. */
    private fun tellSystem(theme: ThemeMode) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val mode = when (theme) {
            ThemeMode.SYSTEM -> UiModeManager.MODE_NIGHT_AUTO
            ThemeMode.LIGHT -> UiModeManager.MODE_NIGHT_NO
            ThemeMode.DARK -> UiModeManager.MODE_NIGHT_YES
        }
        getSystemService(UiModeManager::class.java).setApplicationNightMode(mode)
    }
}
