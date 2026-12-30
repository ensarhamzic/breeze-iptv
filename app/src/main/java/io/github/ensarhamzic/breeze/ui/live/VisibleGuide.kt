package io.github.ensarhamzic.breeze.ui.live

import io.github.ensarhamzic.breeze.data.db.GuideDao
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.NowNext
import io.github.ensarhamzic.breeze.data.db.nowNextOn
import io.github.ensarhamzic.breeze.data.guide.GuideGaps
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private const val MINUTE = 60_000L

/** How long the visible rows have to stay the same before the server is asked about those that have no program. */
private val gapsWait = 500.milliseconds

/** What is on, as of [at], by the key of the channel. One that was looked up is in there, also without a program. */
data class Guide(val at: Long, val programmes: Map<String, NowNext>)

/** The time now, and again whenever a minute begins. */
internal fun minutes(clock: () -> Long): Flow<Long> = flow {
    while (true) {
        val now = clock()
        emit(now)
        delay(MINUTE - now % MINUTE)
    }
}

/** What is on, for the channels of a list that can be seen. They are looked up once they stay the same for [wait]. */
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class VisibleGuide(
    private val playlistId: Flow<Long?>,
    private val guideDao: GuideDao,
    private val gaps: GuideGaps,
    private val wait: Duration,
    private val clock: () -> Long,
) {
    private val visible = MutableStateFlow(emptyList<Item>())

    /** Also asks the server about channels that have no program, for as long as this is collected. */
    val guide: Flow<Guide> = channelFlow {
        launch { fillGaps() }
        programmes().collect(::send)
    }

    private fun programmes(): Flow<Guide> = combine(playlistId, visible.debounce(wait), minutes(clock), ::Triple)
        .flatMapLatest { (id, channels, at) ->
            guideDao.nowNextOn(channels.filter { it.playlistId == id }, at).map { Guide(at, it) }
        }

    /** What it finds shows up in [programmes]. */
    private suspend fun fillGaps() = combine(playlistId, visible, ::Pair).collectLatest { (id, channels) ->
        val here = channels.filter { it.playlistId == id }
        // Here and not with debounce, so that what waits is dropped as soon as the list moves.
        delay(gapsWait)
        // Again every minute, because programs end.
        if (here.isNotEmpty()) minutes(clock).collect { gaps.fill(here) }
    }

    /** The channels that are on the screen now, from top to bottom. */
    fun showing(channels: List<Item>) {
        visible.value = channels
    }
}
