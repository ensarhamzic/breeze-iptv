package io.github.ensarhamzic.breeze.ui.player

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.ensarhamzic.breeze.R
import io.github.ensarhamzic.breeze.ui.shell.progressOf

// The controls are white on dark in both themes, because what is behind them is a picture.

/** Dark enough for white icons and large text on a white picture. */
private val scrim = Color.Black.copy(alpha = 0.5f)
private val panel = Color(0xD90A1114)
private val faded = Color.White.copy(alpha = 0.5f)
private val buttonShape = RoundedCornerShape(14.dp)

/** What the controls need to know and what they can do. */
internal class PlayerActions(
    val name: String,
    val guide: ChannelGuide?,
    val isFavorite: Boolean,
    val hasAudio: Boolean,
    val hasSubtitles: Boolean,
    val onFavorite: () -> Unit,
    /** Null if this device has no picture in picture. */
    val onPictureInPicture: (() -> Unit)?,
    val canBeSmall: Boolean,
    val screen: PlayerScreenState,
    /** Which episode, under the name of the series. */
    val episode: String? = null,
    /** These three are for movies and episodes. [onBack] leads to their page. */
    val onBack: (() -> Unit)? = null,
    val onNextEpisode: (() -> Unit)? = null,
    val seekBar: (@Composable (Modifier) -> Unit)? = null,
    /** What is on the channel, null for everything else. */
    val onPrograms: (() -> Unit)? = null,
    /** From a program in the archive to what is on now. Null while that is what plays. */
    val onLive: (() -> Unit)? = null,
)

/** Over the picture above or next to the list. */
@Composable
internal fun SmallControls(actions: PlayerActions) = Box(Modifier.fillMaxSize().background(scrim)) {
    Row(Modifier.fillMaxWidth().align(Alignment.TopStart).padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            actions.onLive?.let { LiveButton(it) } ?: LiveBadge(Modifier.padding(start = 10.dp))
        }
        actions.onPrograms?.let { IconAction(R.drawable.ic_clock, stringResource(R.string.programs), it) }
        FavoriteButton(actions)
        actions.onPictureInPicture?.let {
            IconAction(R.drawable.ic_picture_in_picture, stringResource(R.string.picture_in_picture), it, enabled = actions.canBeSmall)
        }
    }
    Row(
        Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(4.dp), Arrangement.End, Alignment.CenterVertically,
    ) {
        actions.seekBar?.invoke(Modifier.weight(1f).padding(horizontal = 10.dp))
        IconAction(R.drawable.ic_full_screen, stringResource(R.string.full_screen), actions.screen::enterFullScreen)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FullControls(actions: PlayerActions, onPanelHeight: (Int) -> Unit) = Box(Modifier.fillMaxSize().background(scrim)) {
    val screen = actions.screen
    Row(
        Modifier
            .align(Alignment.TopStart)
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top))
            .padding(start = if (actions.onBack == null) 24.dp else 12.dp, top = 8.dp, end = 12.dp),
        Arrangement.spacedBy(12.dp),
        Alignment.CenterVertically,
    ) {
        actions.onBack?.let { IconAction(R.drawable.ic_back, stringResource(R.string.back), it) }
        Column(Modifier.weight(1f)) {
            Text(
                actions.name,
                Modifier.semantics { heading() },
                color = Color.White,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp),
            )
            actions.episode?.let {
                Text(
                    it,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        if (actions.onLive != null) LiveButton(actions.onLive) else if (actions.onBack == null) LiveBadge()
        FavoriteButton(actions)
    }
    Column(
        Modifier
            .align(Alignment.BottomStart)
            .fillMaxWidth()
            .onSizeChanged { onPanelHeight(it.height) }
            .background(panel)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
            .padding(start = 24.dp, top = 8.dp, end = 12.dp, bottom = 4.dp),
    ) {
        val now = actions.guide?.now
        if (now != null) {
            Text(
                now.title,
                Modifier.padding(top = 6.dp),
                color = Color.White,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium,
            )
            val done = progressOf(now, actions.guide.at)
            val color = MaterialTheme.colorScheme.primary
            Box(
                Modifier.padding(top = 9.dp, end = 12.dp).fillMaxWidth().height(3.dp).drawBehind {
                    val radius = CornerRadius(2.dp.toPx())
                    drawRoundRect(Color.White.copy(alpha = 0.25f), cornerRadius = radius)
                    drawRoundRect(color, size = Size(size.width * done, size.height), cornerRadius = radius)
                },
            )
        }
        actions.seekBar?.invoke(Modifier.padding(end = 12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            // On another line where large text does not fit.
            FlowRow(Modifier.weight(1f), SpreadOut) {
                actions.onPrograms?.let { TextAction(stringResource(R.string.programs), it) }
                TextAction(stringResource(R.string.audio), { screen.open(PlayerSheet.AUDIO) }, actions.hasAudio)
                TextAction(stringResource(R.string.subtitles), { screen.open(PlayerSheet.SUBTITLES) }, actions.hasSubtitles)
                TextAction(stringResource(R.string.aspect_ratio), { screen.open(PlayerSheet.ASPECT) })
                actions.onPictureInPicture?.let { TextAction(stringResource(R.string.picture_in_picture), it, actions.canBeSmall) }
                TextAction(stringResource(R.string.lock), screen::lock)
                actions.onNextEpisode?.let { TextAction(stringResource(R.string.next_episode), it) }
            }
            // A movie has nowhere else to be shown.
            if (actions.onBack == null) {
                IconAction(
                    R.drawable.ic_exit_full_screen, stringResource(R.string.exit_full_screen), screen::leaveFullScreen,
                    Modifier.padding(start = 8.dp),
                )
            }
        }
    }
}

/** Like [Arrangement.SpaceBetween], but a word that would touch the one before it goes to the next line. */
private object SpreadOut : Arrangement.Horizontal by Arrangement.SpaceBetween {
    override val spacing = 12.dp
}

/** All there is while the picture is locked. */
@Composable
internal fun BoxScope.UnlockButton(onClick: () -> Unit) = Row(
    Modifier
        .align(Alignment.BottomCenter)
        .windowInsetsPadding(WindowInsets.safeDrawing)
        .padding(bottom = 24.dp)
        .clip(buttonShape)
        .background(panel)
        .clickable(role = Role.Button, onClick = onClick)
        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
        .padding(horizontal = 18.dp, vertical = 12.dp),
    Arrangement.spacedBy(10.dp),
    Alignment.CenterVertically,
) {
    Icon(painterResource(R.drawable.ic_unlock), null, Modifier.size(20.dp), tint = Color.White)
    Text(
        stringResource(R.string.unlock),
        color = Color.White,
        fontWeight = FontWeight.SemiBold,
        style = MaterialTheme.typography.bodyMedium,
    )
}

@Composable
private fun FavoriteButton(actions: PlayerActions) = IconAction(
    if (actions.isFavorite) R.drawable.ic_star_filled else R.drawable.ic_star,
    stringResource(if (actions.isFavorite) R.string.remove_from_favorites else R.string.add_to_favorites),
    actions.onFavorite,
)

/** In the middle of the picture, or higher if a panel of [panelHeight] needs the room. With [onJump] there is a button on each side that goes a little back or forward. */
@Composable
internal fun BoxScope.MiddleButtons(isPlaying: Boolean, panelHeight: Int, onClick: () -> Unit, onJump: ((step: Int) -> Unit)?) = Row(
    Modifier.align { size, space, direction ->
        val middle = Alignment.Center.align(size, space, direction)
        middle.copy(y = middle.y.coerceAtMost(space.height - panelHeight - size.height).coerceAtLeast(0))
    },
    Arrangement.spacedBy(28.dp), Alignment.CenterVertically,
) {
    if (onJump != null) JumpButton(R.drawable.ic_back_10, R.string.back_10) { onJump(-1) }
    BigPlayButton(isPlaying, onClick)
    if (onJump != null) JumpButton(R.drawable.ic_forward_10, R.string.forward_10) { onJump(1) }
}

@Composable
private fun JumpButton(@DrawableRes icon: Int, @StringRes description: Int, onClick: () -> Unit) =
    IconAction(icon, stringResource(description), onClick, Modifier.background(panel, CircleShape))

@Composable
private fun BigPlayButton(isPlaying: Boolean, onClick: () -> Unit) = Box(
    Modifier
        .size(64.dp)
        .clip(CircleShape)
        .background(panel)
        .clickable(role = Role.Button, onClick = onClick),
    Alignment.Center,
) {
    Icon(
        painterResource(if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play),
        stringResource(if (isPlaying) R.string.pause else R.string.play),
        Modifier.size(32.dp),
        tint = Color.White,
    )
}

/** In the place of [LiveBadge] while a past program plays. */
@Composable
private fun LiveButton(onClick: () -> Unit) = Box(
    Modifier
        .clip(buttonShape)
        .clickable(role = Role.Button, onClick = onClick)
        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
        .padding(horizontal = 10.dp),
    Alignment.Center,
) {
    Text(
        stringResource(R.string.back_to_live),
        color = Color.White,
        fontWeight = FontWeight.Bold,
        maxLines = 2,
        style = MaterialTheme.typography.bodySmall,
    )
}

/** Orange with dark text in both themes, as in the logo. */
@Composable
internal fun LiveBadge(modifier: Modifier = Modifier) = Text(
    stringResource(R.string.live),
    modifier
        .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(5.dp))
        .padding(horizontal = 7.dp, vertical = 2.dp),
    color = MaterialTheme.colorScheme.onPrimary,
    fontWeight = FontWeight.Bold,
    maxLines = 1,
    style = MaterialTheme.typography.labelSmall,
)

@Composable
internal fun IconAction(
    @DrawableRes icon: Int, description: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
) = Box(
    modifier.size(48.dp).clip(CircleShape).clickable(enabled, role = Role.Button, onClick = onClick),
    Alignment.Center,
) {
    Icon(painterResource(icon), description, Modifier.size(24.dp), tint = if (enabled) Color.White else faded)
}

@Composable
private fun TextAction(text: String, onClick: () -> Unit, enabled: Boolean = true) = Box(
    Modifier
        .clip(buttonShape)
        .clickable(enabled, role = Role.Button, onClick = onClick)
        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
    Alignment.Center,
) {
    Text(
        text,
        color = if (enabled) Color.White else faded,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        style = MaterialTheme.typography.bodySmall,
    )
}

/** For what the picture says when something is wrong. [isMain] is the one that is most likely wanted. */
@Composable
internal fun MessageButton(text: String, isMain: Boolean, onClick: () -> Unit) = Box(
    Modifier
        .clip(buttonShape)
        .background(if (isMain) Color.White else Color.White.copy(alpha = 0.2f))
        .clickable(role = Role.Button, onClick = onClick)
        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
        .padding(horizontal = 18.dp, vertical = 12.dp),
    Alignment.Center,
) {
    Text(
        text,
        color = if (isMain) Color.Black else Color.White,
        fontWeight = FontWeight.Bold,
        style = MaterialTheme.typography.bodyMedium,
    )
}

/** A few words over the picture, such as how loud it is now. [isSmall] is for the small window. */
@Composable
internal fun Pill(modifier: Modifier = Modifier, isSmall: Boolean = false, content: @Composable () -> Unit) = Row(
    modifier.background(panel, buttonShape)
        .then(if (isSmall) Modifier.padding(horizontal = 10.dp, vertical = 6.dp) else Modifier.padding(horizontal = 14.dp, vertical = 10.dp)),
    Arrangement.spacedBy(if (isSmall) 6.dp else 10.dp),
    Alignment.CenterVertically,
) { content() }

@Composable
internal fun PillText(text: String, isSmall: Boolean = false) = Text(
    text,
    color = Color.White,
    fontWeight = FontWeight.SemiBold,
    style = if (isSmall) MaterialTheme.typography.labelSmall else MaterialTheme.typography.bodyMedium,
)
