package io.github.ensarhamzic.breeze.ui.player

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.content.res.Resources
import android.media.AudioManager
import android.os.Build
import android.provider.Settings
import android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
import android.view.accessibility.AccessibilityManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.util.Consumer
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** How long a phone can take to turn. After that it is held sideways. */
private const val TURN_MS = 1_000L

/** Turns the window and hides the bars of Android as [PlayerViewModel.screen] says, and tells it when the phone is turned. */
@Composable
internal fun PlayerWindow(player: PlayerViewModel) {
    val activity = LocalActivity.current as? ComponentActivity ?: return
    val screen = player.screen
    DisposableEffect(activity) {
        // From the activity and not from the composition, so that nothing is drawn in between.
        val changed = Consumer<Configuration> { now ->
            // The window for picture in picture has a shape of its own.
            if (activity.isInPictureInPictureMode || screen.isPictureInPicture) return@Consumer
            screen.windowChanged(
                landscape = now.orientation == Configuration.ORIENTATION_LANDSCAPE,
                smallestWidth = now.smallestScreenWidthDp,
                isWatching = player.channel.value != null,
                isWhole = !activity.isInMultiWindowMode,
            )
        }
        changed.accept(activity.resources.configuration)
        activity.addOnConfigurationChangedListener(changed)
        onDispose { activity.removeOnConfigurationChangedListener(changed) }
    }
    if (screen.wantsLandscape) {
        DisposableEffect(activity) {
            // An activity that was created again still has the one from here.
            val before = activity.requestedOrientation.takeIf { it != ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE }
                ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            onDispose { activity.requestedOrientation = before }
        }
    }
    if (screen.isTurning) {
        LaunchedEffect(screen) {
            delay(TURN_MS)
            screen.stayed()
        }
    }
    if (screen.fullScreen != null) {
        DisposableEffect(activity) {
            val bars = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
            bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            bars.hide(WindowInsetsCompat.Type.systemBars())
            onDispose { bars.show(WindowInsetsCompat.Type.systemBars()) }
        }
    }
}

/** How loud or bright it is now, to show it for a moment. A new one for every change. */
internal class Level(val action: DragAction, val percent: Int)

/** Where the setting for the brightness ends on phones that do not say it: 8 to 14 bits. */
private val usualEnds = listOf(255, 1023, 2047, 4095, 8191, 16383)

/**
 * The brightness of the phone from 0 to 1. [stored] is its setting, which begins with 1 and ends with
 * [most]. If it does not fit in there, the range is not known. Then it is the smallest usual one that
 * has room for it, so that the first swipe does not make the picture dark.
 */
internal fun brightnessOf(stored: Int?, most: Int?): Float {
    if (stored == null || stored < 1) return 0.5f
    val end = most?.takeIf { it > 1 && stored <= it } ?: usualEnds.firstOrNull { stored <= it } ?: return 0.5f
    return (stored - 1f) / (end - 1)
}

/** The volume of the phone and the brightness of this window alone. */
internal class Levels(private val context: Context, private val activity: Activity?) {
    private val audio = context.getSystemService(AudioManager::class.java)

    /** Null as long as it is that of the phone. */
    var brightness by mutableStateOf<Float?>(null)
    var shown by mutableStateOf<Level?>(null)

    /** From 0 to 1, more exact than the steps of the volume, so that slow swipes add up. */
    private var level = 0f

    private val volumes: IntRange
        get() {
            val least = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) audio.getStreamMinVolume(AudioManager.STREAM_MUSIC) else 0
            return least..audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        }

    private fun volumeLevel(): Float {
        val (least, most) = volumes.first to volumes.last
        return if (most > least) (audio.getStreamVolume(AudioManager.STREAM_MUSIC) - least).toFloat() / (most - least) else 1f
    }

    fun start(action: DragAction) {
        level = when (action) {
            DragAction.VOLUME -> volumeLevel()
            DragAction.BRIGHTNESS -> brightness ?: phoneBrightness()
            else -> return
        }
    }

    @SuppressLint("DiscouragedApi")
    private fun phoneBrightness(): Float {
        val stored = Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, -1)
        // Android has no question for this, but the makers of phones have to set it here.
        val system = Resources.getSystem()
        val id = system.getIdentifier("config_screenBrightnessSettingMaximum", "integer", "android")
        return brightnessOf(stored, if (id == 0) null else system.getInteger(id))
    }

    fun slide(action: DragAction, up: Float, height: Float) {
        level = levelAfter(level, up, height)
        if (action == DragAction.BRIGHTNESS) {
            brightness = level
            shown = Level(action, (level * 100).roundToInt())
        } else {
            setVolume()
            shown = Level(action, (volumeLevel() * 100).roundToInt())
        }
    }

    private fun setVolume() {
        val wanted = volumes.first + (level * (volumes.last - volumes.first)).roundToInt()
        val before = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        if (wanted == before) return
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, wanted, 0)
        // Android asks before it goes louder than is safe for the ears, but only with its own panel.
        if (wanted > before && audio.getStreamVolume(AudioManager.STREAM_MUSIC) == before) {
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, wanted, AudioManager.FLAG_SHOW_UI)
        }
    }

    fun applyBrightness(value: Float?) {
        val window = activity?.window ?: return
        val wanted = value ?: BRIGHTNESS_OVERRIDE_NONE
        if (window.attributes.screenBrightness == wanted) return
        window.attributes = window.attributes.apply { screenBrightness = wanted }
    }
}

/** The brightness of the phone is back when full screen is left, and while this is not on the screen. */
@Composable
internal fun rememberLevels(isFullScreen: Boolean): Levels {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val levels = remember(context, activity) { Levels(context, activity) }
    LaunchedEffect(isFullScreen) { if (!isFullScreen) levels.brightness = null }
    val brightness = levels.brightness.takeIf { isFullScreen }
    SideEffect { levels.applyBrightness(brightness) }
    DisposableEffect(levels) { onDispose { levels.applyBrightness(null) } }
    return levels
}

/** Whether the screen is explored by touch, as with TalkBack. */
@Composable
internal fun hasScreenReader(): Boolean {
    val manager = LocalContext.current.getSystemService(AccessibilityManager::class.java)
    var isOn by remember(manager) { mutableStateOf(manager.isTouchExplorationEnabled) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { isOn = it }
        manager.addTouchExplorationStateChangeListener(listener)
        onDispose { manager.removeTouchExplorationStateChangeListener(listener) }
    }
    return isOn
}
