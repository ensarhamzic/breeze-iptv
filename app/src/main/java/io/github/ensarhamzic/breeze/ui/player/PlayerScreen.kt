package io.github.ensarhamzic.breeze.ui.player

import android.graphics.Rect
import android.text.format.DateFormat
import android.view.SurfaceView
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.SubtitleView
import io.github.ensarhamzic.breeze.R
import io.github.ensarhamzic.breeze.data.Aspect
import io.github.ensarhamzic.breeze.data.db.Episode
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.ItemType
import io.github.ensarhamzic.breeze.data.db.Programme
import io.github.ensarhamzic.breeze.data.episodeTitle
import io.github.ensarhamzic.breeze.playback.FailReason
import io.github.ensarhamzic.breeze.playback.PictureSize
import io.github.ensarhamzic.breeze.playback.PlayState
import io.github.ensarhamzic.breeze.playback.PlayerController
import io.github.ensarhamzic.breeze.playback.TrackKind
import io.github.ensarhamzic.breeze.ui.clockText
import io.github.ensarhamzic.breeze.ui.joined
import io.github.ensarhamzic.breeze.ui.live.ProgramSheet
import io.github.ensarhamzic.breeze.ui.shell.Logo
import io.github.ensarhamzic.breeze.ui.shell.Pictures
import io.github.ensarhamzic.breeze.ui.theme.BreezeTheme
import io.github.ensarhamzic.breeze.ui.theme.DarkColors
import java.util.Date
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private const val CONTROLS_MS = 3_000L
private const val SPINNER_AFTER_MS = 500L
private const val LEVEL_MS = 800L
private const val MESSAGE_MS = 3_000L

private val fade = tween<Float>(120)

/** How long sound may play before a missing picture means that there is none. */
private const val NO_PICTURE_MS = 500L

/** What a failed one is called, by what it is. */
private val Item.failedText: Int
    get() = when (type) {
        ItemType.LIVE -> R.string.channel_failed
        ItemType.MOVIE -> R.string.movie_failed
        ItemType.SERIES -> R.string.episode_failed
    }

/** The same for a program from an archive. */
private fun pastFailedText(state: PlayState): Int =
    if ((state as? PlayState.Failed)?.reason == FailReason.REFUSED) R.string.program_gone else R.string.program_failed

/**
 * [channel] with its picture and everything that is shown over it. Fills the place it is given, and
 * keeps the view it draws on for as long as something is watched.
 */
@Composable
internal fun PlayerPane(
    player: PlayerViewModel,
    channel: Item,
    pictures: Pictures,
    smallWindow: SmallWindow?,
    onEnterLogin: (playlistId: Long) -> Unit,
) {
    val screen = player.screen
    val controller = player.controller
    val state by controller.state.collectAsStateWithLifecycle()
    val isLoginLost by player.isLoginLost.collectAsStateWithLifecycle()
    val episode by player.episode.collectAsStateWithLifecycle()
    val past by player.past.collectAsStateWithLifecycle()
    val name = "${channel.playlistId} ${channel.key} ${episode?.key} ${past?.start}"
    val cover = coverFor(controller, name)
    var isTouched by remember { mutableStateOf(false) }
    BackHandler { if (!screen.back()) player.close() }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .clipToBounds()
            .onGloballyPositioned {
                val bounds = it.boundsInWindow()
                smallWindow?.movedTo(Rect(bounds.left.toInt(), bounds.top.toInt(), bounds.right.toInt(), bounds.bottom.toInt()))
            }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) isTouched = awaitPointerEvent(PointerEventPass.Initial).changes.any { it.pressed }
                }
            },
    ) {
        Picture(player, isOn = !isLoginLost && (state == PlayState.Playing || state is PlayState.Opening))
        // What is over a picture looks the same in both themes.
        BreezeTheme(dark = true) {
            when (cover) {
                Cover.NAME -> NoPicture(player, channel, pictures)
                Cover.BLACK -> Box(Modifier.fillMaxSize().testTag("cover").background(Color.Black))
                null -> Unit
            }
            if (screen.isPictureInPicture) {
                OverSmall(player, channel, name, state, isFailed = isLoginLost || state is PlayState.Failed)
            } else if (!screen.isTurning) {
                Over(player, channel, episode, past, name, state, isLoginLost, isTouched, smallWindow) { onEnterLogin(channel.playlistId) }
            }
        }
    }
    // Next to the list there is little room in the picture, and there are no bars that a window could bring back.
    if (screen.sheet == PlayerSheet.PROGRAMS && screen.fullScreen == null && !screen.isPictureInPicture) {
        ProgramSheet(channel, player::programs, player::watchPast, screen::closeSheet, past)
    }
}

/** What is in the place of the picture. */
private enum class Cover {
    /** For a channel that turned out to send only sound. */
    NAME,

    /** For the one after it, until it has a picture. Below is still that of a channel from before. */
    BLACK,
}

@Composable
private fun coverFor(controller: PlayerController, name: String): Cover? {
    /** The last channel without a picture, for as long as none has come since. */
    var soundOnly by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(name) {
        combine(controller.state, controller.picture, ::Pair).collectLatest { (state, picture) ->
            if (picture != null) {
                soundOnly = null
            } else if (state == PlayState.Playing) {
                delay(NO_PICTURE_MS)
                soundOnly = name
            }
        }
    }
    return when (soundOnly) {
        null -> null
        name -> Cover.NAME
        else -> Cover.BLACK
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun Picture(player: PlayerViewModel, isOn: Boolean) {
    val controller = player.controller
    val size by controller.picture.collectAsStateWithLifecycle()
    val chosen by player.aspect.collectAsStateWithLifecycle()
    val cues by controller.cues.collectAsStateWithLifecycle()
    // The old picture stays until the next channel has one, and with it its shape.
    var last by remember { mutableStateOf<PictureSize?>(null) }
    LaunchedEffect(size) { size?.let { last = it } }
    val shape = size ?: last
    // The small window has the shape of the picture already.
    val aspect = if (player.screen.isPictureInPicture) Aspect.FIT else chosen

    AndroidView(
        factory = { SurfaceView(it).also(controller::show) },
        modifier = Modifier.sizedFor(shape, aspect, inside = false),
        onRelease = controller::hide,
        update = { it.keepScreenOn = isOn },
    )
    AndroidView(
        factory = ::SubtitleView,
        modifier = Modifier.sizedFor(shape, aspect, inside = true),
        update = {
            it.setUserDefaultStyle()
            it.setUserDefaultTextSize()
            it.setCues(cues)
        },
    )
}

/** In the middle, as large as the picture is drawn. With [inside] never larger than the space there is. */
private fun Modifier.sizedFor(picture: PictureSize?, aspect: Aspect, inside: Boolean) = layout { measurable, constraints ->
    val box = IntSize(constraints.maxWidth, constraints.maxHeight)
    var size = pictureIn(box, picture, aspect)
    if (inside) size = IntSize(minOf(size.width, box.width), minOf(size.height, box.height))
    val placeable = measurable.measure(Constraints.fixed(size.width, size.height))
    layout(box.width, box.height) { placeable.place((box.width - size.width) / 2, (box.height - size.height) / 2) }
}

/** All that is over the picture in the small window, where nothing can be tapped. */
@Composable
private fun OverSmall(player: PlayerViewModel, channel: Item, name: String, state: PlayState, isFailed: Boolean) = Box(Modifier.fillMaxSize()) {
    val nextUp by player.nextUp.collectAsStateWithLifecycle()
    nextUp?.let { next ->
        return@Box Pill(Modifier.align(Alignment.Center), isSmall = true) {
            PillText(pluralStringResource(R.plurals.starts_in, next.seconds, next.seconds), isSmall = true)
        }
    }
    val past by player.past.collectAsStateWithLifecycle()
    val pastEnd by player.pastEnd.collectAsStateWithLifecycle()
    if (pastEnd != null) {
        return@Box Pill(Modifier.align(Alignment.Center), isSmall = true) { PillText(stringResource(R.string.program_over), isSmall = true) }
    }
    if (!isFailed) return@Box Waiting(player.controller, state, name, isSmall = true)
    Box(Modifier.fillMaxSize().background(failedScrim), Alignment.Center) {
        Text(
            stringResource(if (past == null) channel.failedText else pastFailedText(state)),
            Modifier.padding(8.dp).semantics { liveRegion = LiveRegionMode.Polite },
            color = Color.White,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

/** Leaves hardly anything of the last picture, which can be that of another channel. */
private val failedScrim = Color.Black.copy(alpha = 0.85f)

/** The logo and the name, for radio. Also covers the last picture of the channel before. */
@Composable
private fun NoPicture(player: PlayerViewModel, channel: Item, pictures: Pictures) {
    val logo by player.logo.collectAsStateWithLifecycle()
    Column(
        Modifier
            .fillMaxSize()
            .background(DarkColors.background)
            .padding(16.dp)
            .clearAndSetSemantics { contentDescription = channel.name },
        Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        Alignment.CenterHorizontally,
    ) {
        Logo(channel.name, logo, pictures, size = 72.dp)
        Text(
            channel.name,
            color = DarkColors.onBackground,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleMedium,
        )
    }
}

/** Everything over the picture: what it has to say, the controls, and the gestures. */
@Composable
private fun Over(
    player: PlayerViewModel,
    channel: Item,
    episode: Episode?,
    past: Programme?,
    name: String,
    state: PlayState,
    isLoginLost: Boolean,
    isTouched: Boolean,
    smallWindow: SmallWindow?,
    onEnterLogin: () -> Unit,
) {
    val screen = player.screen
    val controller = player.controller
    val isFullScreen = screen.fullScreen != null
    val levels = rememberLevels(isFullScreen)
    val isFavorite by player.isFavorite.collectAsStateWithLifecycle()
    val guide by player.guide.collectAsStateWithLifecycle()
    val tracks by controller.tracks.collectAsStateWithLifecycle()
    val hasPlayed by controller.hasPlayed.collectAsStateWithLifecycle()
    val others by player.hasNeighbors.collectAsStateWithLifecycle()
    // A swipe looks for a place in a past program, as in a movie.
    val hasNeighbors = others && past == null
    val hasScreenReader = hasScreenReader()
    val nextEpisode by player.nextEpisode.collectAsStateWithLifecycle()
    val nextUp by player.nextUp.collectAsStateWithLifecycle()
    val pastEnd by player.pastEnd.collectAsStateWithLifecycle()
    val isOver = nextUp != null || pastEnd != null
    val seeking = rememberSeeking(controller)
    val canSeek by remember(controller) {
        controller.progress.map { it.canSeek && it.durationMs != null }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(false)
    val isFailed = isLoginLost || state is PlayState.Failed
    // A sheet has the picture to itself, and so does what comes next.
    val isShown = (screen.isShown || hasScreenReader) && screen.sheet == null && (!isOver || screen.isLocked)

    HideControls(screen, isStill = !isTouched && !hasScreenReader && screen.sheet == null)
    val zap = { step: Int ->
        if (hasNeighbors) {
            player.zap(step)
            // Its name shows before its picture.
            if (isFullScreen) screen.show()
        }
    }

    val picture = stringResource(R.string.picture)
    val showControls = stringResource(R.string.show_controls)
    val next = stringResource(R.string.next_channel)
    val previous = stringResource(R.string.previous_channel)
    val gestures = if (screen.sheet == null) {
        Modifier.playerGestures(
            isFullScreen, screen.isLocked, channel.type == ItemType.LIVE && past == null, canSeek && !isOver, screen::tap,
            onSlideStart = {
                levels.start(it)
                if (it == DragAction.SEEK) seeking.start()
            },
            onSlide = levels::slide,
            onChannel = zap,
            onJump = { seeking.jump(it * JUMP_MS) },
            onSeek = seeking::drag,
            onSeekEnd = seeking::end,
        )
    } else {
        Modifier
    }
    var panelHeight by remember { mutableIntStateOf(0) }
    Box(Modifier.fillMaxSize().then(gestures)) {
        Box(
            Modifier
                .fillMaxSize()
                .semantics {
                    contentDescription = picture
                    onClick(showControls) { screen.show(); true }
                    if (!screen.isLocked && hasNeighbors) {
                        customActions = listOf(
                            CustomAccessibilityAction(next) { zap(1); true },
                            CustomAccessibilityAction(previous) { zap(-1); true },
                        )
                    }
                },
        )
        if (isFailed || isOver) Box(Modifier.fillMaxSize().background(failedScrim))

        // Apart, so that one of them is never seen while the other one fades.
        AnimatedVisibility(isShown && screen.isLocked, Modifier.fillMaxSize(), enter = fadeIn(fade), exit = fadeOut(fade)) {
            Box(Modifier.fillMaxSize()) { UnlockButton(screen::unlock) }
        }
        AnimatedVisibility(isShown && !screen.isLocked, Modifier.fillMaxSize(), enter = fadeIn(fade), exit = fadeOut(fade)) {
            val actions = PlayerActions(
                past?.title ?: channel.name, guide.takeIf { past == null }, isFavorite,
                hasAudio = tracks.any { it.kind == TrackKind.AUDIO },
                hasSubtitles = tracks.any { it.kind == TrackKind.TEXT },
                onFavorite = { player.setFavorite(!isFavorite); screen.show() },
                onPictureInPicture = smallWindow?.let {
                    {
                        screen.hide()
                        it.enter()
                    }
                },
                canBeSmall = canBeSmall(state, hasPlayed),
                screen = screen,
                episode = episode?.let { episodeText(it, channel.name) } ?: past?.let { joined(listOf(channel.name, timesText(it))) },
                onBack = player::close.takeIf { channel.type != ItemType.LIVE },
                onNextEpisode = nextEpisode?.let { player::playNext },
                seekBar = if (canSeek) ({ SeekBar(controller, seeking, it) }) else null,
                onPrograms = { screen.open(PlayerSheet.PROGRAMS) }.takeIf { channel.type == ItemType.LIVE },
                onLive = player::backToLive.takeIf { past != null },
            )
            if (isFullScreen) FullControls(actions) { panelHeight = it } else SmallControls(actions)
        }

        if (isFailed) {
            val next = when {
                past != null -> R.string.back_to_live to player::backToLive
                hasNeighbors -> R.string.next_channel to { player.zap(1) }
                nextEpisode != null -> R.string.next_episode to player::playNext
                else -> null
            }
            val isGone = past != null && pastFailedText(state) == R.string.program_gone
            Failure(
                if (past == null) channel.failedText else pastFailedText(state), isLoginLost,
                (state as? PlayState.Failed)?.reason.takeIf { !isGone }, screen.isLocked, controller::retry, next, onEnterLogin,
                isNextBetter = isGone,
            )
        } else {
            val isPaused = state == PlayState.Paused
            val hasButton = !screen.isLocked && (isPaused || (isShown && state == PlayState.Playing))
            AnimatedVisibility(hasButton, Modifier.fillMaxSize(), enter = fadeIn(fade), exit = fadeOut(fade)) {
                Box(Modifier.fillMaxSize()) {
                    MiddleButtons(
                        !isPaused,
                        if (isFullScreen) panelHeight else 0,
                        onClick = {
                            player.togglePlaying()
                            screen.show()
                        },
                        onJump = if (!canSeek || !isShown) {
                            null
                        } else {
                            { step: Int ->
                                seeking.jump(step * JUMP_MS)
                                screen.show()
                            }
                        },
                    )
                }
            }
            Waiting(controller, state, name)
        }
        nextUp?.let { NextUpMessage(it, channel.name, screen.isLocked, player::playNext, player::close) }
        pastEnd?.let { PastEndMessage(it.next, screen.isLocked, player::playNextPast, player::backToLive) }
        Pills(player, levels, seeking)
    }

    when (screen.sheet) {
        PlayerSheet.AUDIO -> TrackSheet(TrackKind.AUDIO, tracks, { controller.choose(TrackKind.AUDIO, it) }, screen::closeSheet)
        PlayerSheet.SUBTITLES -> TrackSheet(TrackKind.TEXT, tracks, { controller.choose(TrackKind.TEXT, it) }, screen::closeSheet)
        PlayerSheet.ASPECT -> {
            val aspect by player.aspect.collectAsStateWithLifecycle()
            AspectSheet(aspect, player::setAspect, screen::closeSheet)
        }
        PlayerSheet.PROGRAMS -> if (isFullScreen) ProgramPanel(channel, player::programs, past, player::watchPast, screen::closeSheet)
        null -> Unit
    }
}

/** Hides the controls after a while in which nothing happened. Only while [isStill]. */
@Composable
private fun HideControls(screen: PlayerScreenState, isStill: Boolean) {
    // Longer for people who have asked Android for more time.
    val time = LocalAccessibilityManager.current
        ?.calculateRecommendedTimeoutMillis(CONTROLS_MS, containsIcons = true, containsText = true, containsControls = true)
        ?: CONTROLS_MS
    LaunchedEffect(screen.isShown, screen.touches, isStill, time) {
        if (!screen.isShown || !isStill) return@LaunchedEffect
        delay(time)
        screen.hide()
    }
}

/** While there is no moving picture yet, or not again. */
@Composable
private fun BoxScope.Waiting(controller: PlayerController, state: PlayState, name: String, isSmall: Boolean = false) {
    val buffering by remember(controller) { controller.progress.map { it.buffering }.distinctUntilChanged() }
        .collectAsStateWithLifecycle(false)
    val hasPlayed by controller.hasPlayed.collectAsStateWithLifecycle()
    val isOpening = state == PlayState.Idle || state is PlayState.Opening
    val isBusy = isOpening || (state == PlayState.Playing && buffering)
    var isLong by remember { mutableStateOf(false) }
    LaunchedEffect(isBusy, name) {
        isLong = false
        if (!isBusy) return@LaunchedEffect
        delay(SPINNER_AFTER_MS)
        isLong = true
    }
    val text = when {
        isOpening && !hasPlayed && isLong -> R.string.connecting
        hasPlayed && state is PlayState.Opening && state.attempt > 0 -> R.string.reconnecting
        else -> null
    }
    if (text != null) {
        val place = Modifier.align(Alignment.Center).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
        Pill(place, isSmall) {
            CircularProgressIndicator(Modifier.size(if (isSmall) 12.dp else 18.dp), color = Color.White, strokeWidth = 2.dp)
            PillText(stringResource(text), isSmall)
        }
    } else if (isBusy && isLong) {
        val opening = stringResource(R.string.opening)
        CircularProgressIndicator(
            Modifier.align(Alignment.Center).size(if (isSmall) 24.dp else 44.dp).semantics { contentDescription = opening },
            color = Color.White,
            trackColor = Color.Black.copy(alpha = 0.5f),
        )
    }
}

private val FailReason.text: Int
    get() = when (this) {
        FailReason.UNREACHABLE -> R.string.failed_unreachable
        FailReason.REFUSED -> R.string.failed_refused
        FailReason.UNSUPPORTED -> R.string.failed_unsupported
        FailReason.LOST -> R.string.failed_lost
    }

/**
 * Why nothing plays, and what can be done. [next] is null if there is no other channel or episode. While the
 * picture is locked it only says why. With [isNextBetter] trying again hardly helps.
 */
@kotlin.OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BoxScope.Failure(
    @StringRes title: Int,
    isLoginLost: Boolean,
    reason: FailReason?,
    isLocked: Boolean,
    onRetry: () -> Unit,
    next: Pair<Int, () -> Unit>?,
    onEnterLogin: () -> Unit,
    isNextBetter: Boolean = false,
) = Column(
    // It scrolls where large text does not fit.
    Modifier.align(Alignment.Center).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp),
    Arrangement.spacedBy(12.dp),
    Alignment.CenterHorizontally,
) {
    Column(
        Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            stringResource(if (isLoginLost) R.string.enter_login_again else title),
            color = Color.White,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyLarge,
        )
        if (!isLoginLost && reason != null) {
            Text(
                stringResource(reason.text),
                color = Color.White,
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
    if (!isLocked) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (isLoginLost) {
                MessageButton(stringResource(R.string.enter_login), isMain = true, onEnterLogin)
            } else {
                val other: @Composable () -> Unit = {
                    next?.let { (text, onNext) -> MessageButton(stringResource(text), isMain = isNextBetter, onNext) }
                }
                if (isNextBetter) other()
                MessageButton(stringResource(R.string.retry), isMain = !isNextBetter, onRetry)
                if (!isNextBetter) other()
            }
        }
    }
}

/** Such as S1 E3 · The Storm. */
@Composable
private fun episodeText(episode: Episode, series: String): String =
    joined(listOf(stringResource(R.string.episode_mark, episode.season, episode.number), episodeTitle(episode, series)))

/** After an episode: what comes next, and when. While the picture is locked it only says that. */
@kotlin.OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BoxScope.NextUpMessage(next: NextUp, series: String, isLocked: Boolean, onPlay: () -> Unit, onCancel: () -> Unit) = Column(
    Modifier.align(Alignment.Center).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp),
    Arrangement.spacedBy(12.dp),
    Alignment.CenterHorizontally,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Column(
            Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(stringResource(R.string.next_episode), color = Color.White, style = MaterialTheme.typography.bodySmall)
            Text(
                episodeText(next.episode, series),
                color = Color.White,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyLarge,
            )
        }
        // Apart, or it would be read out every second.
        Text(
            pluralStringResource(R.plurals.starts_in, next.seconds, next.seconds),
            color = Color.White,
            style = MaterialTheme.typography.bodySmall,
        )
    }
    if (!isLocked) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MessageButton(stringResource(R.string.play_now), isMain = true, onPlay)
            MessageButton(stringResource(R.string.cancel), isMain = false, onCancel)
        }
    }
}

/** When [program] was on, such as 20:00 – 21:00. */
@Composable
private fun timesText(program: Programme): String {
    val format = DateFormat.getTimeFormat(LocalContext.current)
    return stringResource(R.string.from_until, format.format(Date(program.start)), format.format(Date(program.stop)))
}

/** After a program from the archive: the [next] one, or what is on now. While the picture is locked it only says that. */
@kotlin.OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BoxScope.PastEndMessage(next: Programme?, isLocked: Boolean, onPlay: () -> Unit, onLive: () -> Unit) = Column(
    Modifier.align(Alignment.Center).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp),
    Arrangement.spacedBy(12.dp),
    Alignment.CenterHorizontally,
) {
    Column(
        Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            stringResource(R.string.program_over),
            color = Color.White,
            fontWeight = if (next == null) FontWeight.Bold else null,
            style = if (next == null) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodySmall,
        )
        if (next != null) {
            Text(
                stringResource(R.string.next_programme, next.title),
                color = Color.White,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyLarge,
            )
        }
    }
    if (!isLocked) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (next != null) MessageButton(stringResource(R.string.play_next), isMain = true, onPlay)
            MessageButton(stringResource(R.string.back_to_live), isMain = next == null, onLive)
        }
    }
}

/** What says something for a moment: the place in a movie, how loud or bright it is now, or that a favorite was not saved. */
@Composable
private fun BoxScope.Pills(player: PlayerViewModel, levels: Levels, seeking: Seeking) {
    val notSaved by player.notSaved.collectAsStateWithLifecycle()
    LaunchedEffect(notSaved) {
        if (!notSaved) return@LaunchedEffect
        delay(MESSAGE_MS)
        player.notSavedShown()
    }
    LaunchedEffect(levels.shown) {
        delay(LEVEL_MS)
        levels.shown = null
    }
    LaunchedEffect(seeking.shown, seeking.target == null) {
        // As long as the finger is on the picture.
        if (seeking.target != null) return@LaunchedEffect
        delay(LEVEL_MS)
        seeking.shown = null
    }
    val level = levels.shown
    val place = seeking.shown
    val text = when {
        place != null -> stringResource(R.string.position_short, clockText(place.positionMs), clockText(place.durationMs))
        level != null -> stringResource(
            if (level.action == DragAction.BRIGHTNESS) R.string.brightness_level else R.string.volume_level, level.percent,
        )
        notSaved -> stringResource(R.string.not_saved)
        else -> return
    }
    Pill(
        Modifier
            .align(Alignment.TopCenter)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
            .padding(horizontal = 16.dp)
            .padding(top = 16.dp)
            .semantics(mergeDescendants = true) { if (notSaved) liveRegion = LiveRegionMode.Polite },
    ) { PillText(text) }
}

/**
 * The name of the channel, what is on, and what comes next, below the picture. [isBeside] is for the
 * larger space next to the list, where more of the guide fits.
 */
@Composable
internal fun ChannelDetails(player: PlayerViewModel, channel: Item, isBeside: Boolean) {
    val guide by player.guide.collectAsStateWithLifecycle()
    val format = DateFormat.getTimeFormat(LocalContext.current)
    val time = { ms: Long -> format.format(Date(ms)) }
    val colors = MaterialTheme.colorScheme
    val past by player.past.collectAsStateWithLifecycle()
    val now = guide?.now.takeIf { past == null }
    val later = if (past == null) guide?.later.orEmpty() else emptyList()
    val small = if (isBeside) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall
    val lines = if (isBeside) 2 else 1

    val space = if (isBeside) {
        Modifier
            .fillMaxSize()
            .background(colors.surface)
            .verticalScroll(rememberScrollState())
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.End + WindowInsetsSides.Bottom))
            .padding(18.dp)
    } else {
        Modifier
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .padding(start = 18.dp, top = 12.dp, end = 18.dp, bottom = 8.dp)
    }
    Column(space) {
        Text(
            channel.name,
            Modifier.semantics { heading() },
            maxLines = lines,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.headlineSmall.copy(fontSize = 20.sp, lineHeight = 23.sp),
        )
        past?.let {
            Text(
                joined(listOf(it.title, timesText(it))),
                Modifier.padding(top = if (isBeside) 6.dp else 2.dp),
                color = colors.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = small,
            )
        }
        if (now != null) {
            Row(
                Modifier.padding(top = if (isBeside) 6.dp else 2.dp).semantics(mergeDescendants = true) {},
                Arrangement.spacedBy(4.dp),
                Alignment.Bottom,
            ) {
                // Only the title gives way when there is not enough room.
                Text(
                    now.title,
                    Modifier.weight(1f, fill = false),
                    color = colors.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = small,
                )
                Text(stringResource(R.string.until, time(now.stop)), color = colors.onSurfaceVariant, style = small)
            }
        }
        if (later.isEmpty()) return@Column
        if (isBeside) {
            Text(
                stringResource(R.string.next),
                Modifier.padding(top = 20.dp),
                fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.bodyMedium,
            )
            for (programme in later) {
                Text(
                    stringResource(R.string.at_time, time(programme.start), programme.title),
                    color = colors.onSurfaceVariant,
                    maxLines = lines,
                    overflow = TextOverflow.Ellipsis,
                    style = small,
                )
            }
        } else {
            Text(
                stringResource(R.string.next_programme, later.first().title),
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = small,
            )
        }
    }
}
