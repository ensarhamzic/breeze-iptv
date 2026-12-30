package io.github.ensarhamzic.breeze

import android.app.UiModeManager
import android.graphics.Color
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import io.github.ensarhamzic.breeze.data.ThemeMode
import io.github.ensarhamzic.breeze.ui.shell.BreezeShell
import io.github.ensarhamzic.breeze.ui.theme.BreezeTheme

// What enableEdgeToEdge puts behind the navigation buttons if nothing else is said.
private val lightScrim = Color.argb(0xe6, 0xFF, 0xFF, 0xFF)
private val darkScrim = Color.argb(0x80, 0x1b, 0x1b, 0x1b)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Otherwise the volume keys change the ringer until something is heard.
        volumeControlStream = AudioManager.STREAM_MUSIC
        val container = (application as BreezeApp).container
        setContent {
            val theme by remember { container.settings.theme }.collectAsState(initial = null)
            // Until it is read only the window shows, so that the wrong colors never do.
            theme?.let { Content(it, container) }
        }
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
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                BreezeShell(
                    container.playlists, container::liveViewModel, container::vodViewModel, container::detailViewModel,
                    container::searchViewModel, container::playerViewModel, container.pictures,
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
