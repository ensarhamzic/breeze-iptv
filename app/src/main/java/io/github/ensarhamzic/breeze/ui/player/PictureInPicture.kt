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
import androidx.compose.runtime.remember
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.content.ContextCompat
import androidx.core.util.Consumer
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import io.github.ensarhamzic.breeze.R
import io.github.ensarhamzic.breeze.playback.PictureSize
import io.github.ensarhamzic.breeze.playback.PlayState
import kotlinx.coroutines.flow.combine

/** Carries nothing: it only says that the button in the small window was pressed. */
private const val TOGGLE = "io.github.ensarhamzic.breeze.TOGGLE_PLAYING"

/** Whether there is something to watch in a small window: a picture that moves, or soon will again. */
internal fun canBeSmall(state: PlayState, hasPlayed: Boolean): Boolean =
    state == PlayState.Playing || (state is PlayState.Opening && hasPlayed)

/** The window of Android that keeps the picture over other apps. */
internal class SmallWindow(private val activity: ComponentActivity) {
    /** Where the picture is, or was before the window became small, so that it grows out of there. */
    private var from: Rect? = null
    private var picture: PictureSize? = null
    private var state: PlayState = PlayState.Idle
    private var canStart = false

    fun enter() {
        if (canStart) activity.enterPictureInPictureMode(params())
    }

    /** Before Android 12 the app has to ask when it is left. */
    fun appIsLeft() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) enter()
    }

    /** Tells only Android. Nothing in the app is drawn again for it. */
    fun movedTo(bounds: Rect) {
        // While it is small these are its own bounds.
        if (bounds == from || activity.isInPictureInPictureMode) return
        from = bounds
        activity.setPictureInPictureParams(params())
    }

    fun update(state: PlayState, hasPlayed: Boolean, picture: PictureSize?) {
        this.state = state
        canStart = canBeSmall(state, hasPlayed)
        if (picture != null) this.picture = picture
        activity.setPictureInPictureParams(params())
    }

    internal fun params(): PictureInPictureParams {
        val (text, image) = when (state) {
            PlayState.Paused, PlayState.Ended -> R.string.play to R.drawable.ic_play
            is PlayState.Failed -> R.string.retry to R.drawable.ic_retry
            else -> R.string.pause to R.drawable.ic_pause
        }
        val label = activity.getString(text)
        val icon = Icon.createWithResource(activity, image)
        val toggle = PendingIntent.getBroadcast(
            activity, 0, Intent(TOGGLE).setPackage(activity.packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return PictureInPictureParams.Builder()
            .setAspectRatio(windowRatio(picture))
            .setActions(listOf(RemoteAction(icon, label, label, toggle)))
            .setSourceRectHint(from)
            .apply { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setAutoEnterEnabled(canStart) }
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
    LaunchedEffect(window, player) {
        with(player.controller) { combine(state, hasPlayed, picture, ::Triple) }
            .collect { (state, hasPlayed, picture) -> window.update(state, hasPlayed, picture) }
    }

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
    screen.hide()
    val isSeen = activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    controller.setPictureInPicture(isSmall && isSeen)
    if (!isSmall && !isSeen) {
        // It was closed and not made large again. The screen is only drawn when the app is opened the
        // next time, and until then it would keep the direction of a full screen.
        close()
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }
}
