package io.github.ensarhamzic.breeze.ui.player

import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Rect
import android.graphics.drawable.Icon
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.content.ContextCompat
import androidx.core.util.Consumer
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.ensarhamzic.breeze.R
import io.github.ensarhamzic.breeze.playback.PictureSize
import io.github.ensarhamzic.breeze.playback.PlayState

/** Carries nothing: it only says that the button in the small window was pressed. */
private const val TOGGLE = "io.github.ensarhamzic.breeze.TOGGLE_PLAYING"

/** The window of Android that keeps the picture over other apps. */
internal class SmallWindow(private val activity: ComponentActivity) {
    /** Where the picture is now, so that the window grows out of it. */
    var from by mutableStateOf<Rect?>(null)

    private var picture: PictureSize? = null
    private var isPlaying = false
    private var isPaused = false

    fun enter() {
        activity.enterPictureInPictureMode(params())
    }

    /** Before Android 12 the app has to ask when it is left. */
    fun appIsLeft() {
        if (isPlaying && Build.VERSION.SDK_INT < Build.VERSION_CODES.S) enter()
    }

    fun update(state: PlayState, picture: PictureSize?) {
        isPlaying = state == PlayState.Playing
        isPaused = state == PlayState.Paused
        if (picture != null) this.picture = picture
        activity.setPictureInPictureParams(params())
    }

    private fun params(): PictureInPictureParams {
        val label = activity.getString(if (isPaused) R.string.play else R.string.pause)
        val icon = Icon.createWithResource(activity, if (isPaused) R.drawable.ic_play else R.drawable.ic_pause)
        val toggle = PendingIntent.getBroadcast(
            activity, 0, Intent(TOGGLE).setPackage(activity.packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return PictureInPictureParams.Builder()
            .setAspectRatio(windowRatio(picture))
            .setActions(listOf(RemoteAction(icon, label, label, toggle)))
            .setSourceRectHint(from)
            .apply { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setAutoEnterEnabled(isPlaying) }
            .build()
    }
}

/** Null if this device has no picture in picture. */
@Composable
internal fun rememberSmallWindow(player: PlayerViewModel): SmallWindow? {
    val activity = LocalActivity.current as? ComponentActivity ?: return null
    val window = remember(activity) {
        val isPossible = activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
        if (isPossible) SmallWindow(activity) else null
    } ?: return null
    val state by player.controller.state.collectAsStateWithLifecycle()
    val picture by player.controller.picture.collectAsStateWithLifecycle()
    // Not while it is small: it would be asked to grow out of itself.
    val from = window.from.takeIf { !player.screen.isPictureInPicture }
    LaunchedEffect(state, picture, from) { window.update(state, picture) }

    DisposableEffect(activity) {
        val left = Runnable { window.appIsLeft() }
        val changed = Consumer<PictureInPictureModeChangedInfo> { player.smallWindowChanged(activity, it.isInPictureInPictureMode) }
        // With the screen off nobody sees the window, so it counts as leaving like for the whole app.
        val seen = LifecycleEventObserver { _, event ->
            if (!player.screen.isPictureInPicture) return@LifecycleEventObserver
            if (event == Lifecycle.Event.ON_STOP) player.controller.setPictureInPicture(false)
            if (event == Lifecycle.Event.ON_START) player.controller.setPictureInPicture(true)
        }
        val toggle = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = player.togglePlaying()
        }
        activity.addOnUserLeaveHintListener(left)
        activity.addOnPictureInPictureModeChangedListener(changed)
        activity.lifecycle.addObserver(seen)
        ContextCompat.registerReceiver(activity, toggle, IntentFilter(TOGGLE), ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose {
            activity.removeOnUserLeaveHintListener(left)
            activity.removeOnPictureInPictureModeChangedListener(changed)
            activity.lifecycle.removeObserver(seen)
            activity.unregisterReceiver(toggle)
        }
    }
    return window
}

private fun PlayerViewModel.smallWindowChanged(activity: ComponentActivity, isSmall: Boolean) {
    screen.isPictureInPicture = isSmall
    val isSeen = activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    controller.setPictureInPicture(isSmall && isSeen)
    if (!isSmall && !isSeen) {
        // It was closed and not made large again. The screen is only drawn when the app is opened the
        // next time, and until then it would keep the direction of a full screen.
        close()
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }
}
