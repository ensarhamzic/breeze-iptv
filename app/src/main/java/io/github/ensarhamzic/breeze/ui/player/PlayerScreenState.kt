package io.github.ensarhamzic.breeze.ui.player

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Why the picture fills the screen. */
enum class FullScreen {
    /** With the button. Only the person ends it. */
    ASKED,

    /** By turning the phone. Turning it back ends it. */
    TURNED,
}

/** What can be chosen in a panel over the picture. */
enum class PlayerSheet { AUDIO, SUBTITLES, ASPECT, PROGRAMS }

/** A tablet as large as this in both directions shows the full screen the way it is held. */
private const val LARGE_TABLET = 840

/** Smaller than this in one direction is a phone, for Android as well. */
private const val SMALLEST_TABLET = 600

/** How the player is shown. Outlives the activity, and knows nothing about what plays. */
@Stable
class PlayerScreenState {
    /** Null while the picture shares the screen with the list. */
    var fullScreen by mutableStateOf<FullScreen?>(null)
        private set

    /** Movies and episodes have no other place than the whole screen, so leaving that closes the player. */
    var isAlwaysWhole = false

    var isLocked by mutableStateOf(false)
        private set

    /** The controls over the picture. While it is locked, only the button that unlocks it. */
    var isShown by mutableStateOf(false)
        private set

    var sheet by mutableStateOf<PlayerSheet?>(null)
        private set

    /** The picture is alone in the small window that Android keeps over other apps. */
    var isPictureInPicture by mutableStateOf(false)

    /** Full screen is over, but the phone still has to turn back. Until then the picture stays alone. */
    var isTurning by mutableStateOf(false)
        private set

    /** Another number whenever the time after which the controls hide has to start over. */
    var touches by mutableIntStateOf(0)
        private set

    private var isLandscape by mutableStateOf<Boolean?>(null)
    private var smallestWidth by mutableIntStateOf(0)

    /** Whether the window has to be sideways, however the phone is held. */
    val wantsLandscape: Boolean
        get() = smallestWidth < LARGE_TABLET &&
            // A locked picture must not go away because the phone is turned.
            (fullScreen == FullScreen.ASKED || (fullScreen != null && isLocked))

    fun tap() = if (isShown) hide() else show()

    fun show() {
        isShown = true
        touches++
    }

    fun hide() {
        isShown = false
    }

    fun enterFullScreen() {
        fullScreen = FullScreen.ASKED
        isTurning = false
        show()
    }

    /** The phone did not turn back, because it is held sideways. */
    fun stayed() {
        isTurning = false
    }

    fun leaveFullScreen() {
        isTurning = wantsLandscape && isLandscape == true
        fullScreen = null
        isLocked = false
        sheet = null
    }

    fun lock() {
        if (fullScreen == null) return
        isLocked = true
        sheet = null
        hide()
    }

    fun unlock() {
        isLocked = false
        show()
    }

    fun open(sheet: PlayerSheet) {
        if (!isLocked) this.sheet = sheet
    }

    fun closeSheet() {
        sheet = null
        // For another while, now that they can be seen again.
        show()
    }

    /** Goes one step back. Returns false if the next step is to close the player. */
    fun back(): Boolean {
        when {
            sheet != null -> closeSheet()
            isLocked -> show()
            fullScreen != null && !isAlwaysWhole -> leaveFullScreen()
            else -> return false
        }
        return true
    }

    /**
     * The window has another shape, in dp. [isWhole] is false next to another app, where that does not
     * mean that the phone was turned. Not for picture in picture, whose shape is that of the picture.
     */
    fun windowChanged(landscape: Boolean, smallestWidth: Int, isWatching: Boolean, isWhole: Boolean = true) {
        val before = isLandscape
        isLandscape = landscape
        this.smallestWidth = smallestWidth
        if (before != landscape) isTurning = false
        if (before == null || before == landscape || !isWhole) return
        if (landscape) {
            if (isWatching && fullScreen == null && smallestWidth < SMALLEST_TABLET) {
                fullScreen = FullScreen.TURNED
                show()
            }
        } else if (fullScreen == FullScreen.TURNED && !isLocked) {
            leaveFullScreen()
        }
    }

    /** For when the player is closed. */
    fun reset() {
        leaveFullScreen()
        // A movie covers its page until the phone has turned back.
        if (!isAlwaysWhole) isTurning = false
        hide()
    }
}
