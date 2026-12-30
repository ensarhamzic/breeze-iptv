package io.github.ensarhamzic.breeze.ui.player

import android.content.Context
import android.os.Looper
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import io.github.ensarhamzic.breeze.R
import io.github.ensarhamzic.breeze.data.db.ItemType.LIVE
import io.github.ensarhamzic.breeze.playback.PlayState
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Lets headsets and the system pause and change what plays, but only while the player is open and somebody can
 * see it. Without a service, so there is no playback in the background.
 */
@androidx.annotation.OptIn(UnstableApi::class)
fun PlayerViewModel.followMediaButtons(context: Context) = viewModelScope.launch {
    combine(channel, controller.isAway) { channel, isAway -> channel != null && !isAway }.distinctUntilChanged().collectLatest { isOpen ->
        if (!isOpen) return@collectLatest
        val remote = RemotePlayer(context, this@followMediaButtons)
        val session = MediaSession.Builder(context, remote).build()
        try {
            combine(listOf(channel, episode, controller.state, isLoginLost, hasNeighbors, previousEpisode, nextEpisode)) {}.collect { remote.changed() }
        } finally {
            session.release()
        }
    }
}

/**
 * What a media session sees and controls: the buttons of the screen, not the real player, whose sound focus,
 * waiting and reconnecting are the business of the controller. It tells nothing but the name.
 */
@UnstableApi
internal class RemotePlayer(private val context: Context, private val model: PlayerViewModel) : SimpleBasePlayer(Looper.getMainLooper()) {
    /** What would be paused, also while it is still opening. */
    private val isGoing
        get() = !model.isLoginLost.value && model.controller.state.value.let { it != PlayState.Paused && it != PlayState.Ended && it !is PlayState.Failed }

    fun changed() = invalidateState()

    override fun getState(): State {
        val channel = model.channel.value ?: return State.Builder().build()
        val state = model.controller.state.value
        val isLive = channel.type == LIVE
        val hasPrevious = if (isLive) model.hasNeighbors.value else model.previousEpisode.value != null
        val hasNext = if (isLive) model.hasNeighbors.value else model.nextEpisode.value != null
        val commands = Player.Commands.Builder()
            .addAll(Player.COMMAND_PLAY_PAUSE, Player.COMMAND_GET_CURRENT_MEDIA_ITEM, Player.COMMAND_GET_METADATA, Player.COMMAND_GET_TIMELINE)
            .addIf(Player.COMMAND_SEEK_TO_PREVIOUS, hasPrevious)
            .addIf(Player.COMMAND_SEEK_TO_NEXT, hasNext)
        val name = model.episode.value.let {
            if (it == null) channel.name else context.getString(R.string.and_also, channel.name, context.getString(R.string.episode_mark, it.season, it.number))
        }
        // Next and previous exist only for a player that has something there.
        val items = listOfNotNull("before".takeIf { hasPrevious }, "now", "after".takeIf { hasNext })
        return State.Builder()
            .setAvailableCommands(commands.build())
            .setPlaylist(
                items.map {
                    val metadata = MediaMetadata.Builder().setTitle(name.takeIf { _ -> it == "now" }).build()
                    MediaItemData.Builder(it).setMediaItem(MediaItem.Builder().setMediaId(it).setMediaMetadata(metadata).build()).build()
                },
            )
            .setCurrentMediaItemIndex(items.indexOf("now"))
            // Previous must never mean the beginning of this one.
            .setMaxSeekToPreviousPositionMs(Long.MAX_VALUE)
            .setPlayWhenReady(isGoing, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackState(
                if (model.isLoginLost.value) Player.STATE_IDLE else when (state) {
                    PlayState.Idle, is PlayState.Opening -> Player.STATE_BUFFERING
                    PlayState.Playing, PlayState.Paused -> Player.STATE_READY
                    PlayState.Ended -> Player.STATE_ENDED
                    is PlayState.Failed -> Player.STATE_IDLE
                },
            )
            .build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        if (isGoing != playWhenReady) model.togglePlaying()
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        val step = if (seekCommand == Player.COMMAND_SEEK_TO_PREVIOUS) -1 else 1
        when {
            model.channel.value?.type == LIVE -> model.zap(step)
            step == 1 -> model.playNext()
            else -> model.playPrevious()
        }
        return Futures.immediateVoidFuture()
    }
}
