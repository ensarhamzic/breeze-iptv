package io.github.ensarhamzic.breeze.ui.live

import io.github.ensarhamzic.breeze.data.db.GuideDao
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.data.db.Programme
import io.github.ensarhamzic.breeze.data.db.programsOn
import io.github.ensarhamzic.breeze.data.guide.GuideGaps
import io.github.ensarhamzic.breeze.data.guide.dayMs
import io.github.ensarhamzic.breeze.data.guide.keptAfter
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * What is known of a channel as of [at], in order. Those that began from [playableFrom] until [at] can be
 * watched, or none if that is null. With [isAsking] the server may still say more.
 */
data class Programs(val at: Long, val all: List<Programme>, val playableFrom: Long?, val isAsking: Boolean) {
    fun canPlay(program: Programme): Boolean = playableFrom != null && program.start in playableFrom..at
}

/** The programs of [channel]: those that can still be watched, the one that is on, and what comes. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun programsOf(channel: Item, guideDao: GuideDao, gaps: GuideGaps, clock: () -> Long): Flow<Programs> = channelFlow {
    val isAsking = MutableStateFlow(channel.archiveDays != null)
    launch {
        gaps.fillPast(channel)
        isAsking.value = false
    }
    val known = minutes(clock).flatMapLatest { at ->
        val from = channel.archiveDays?.let { at - it * dayMs }
        guideDao.programsOn(channel, from ?: at, at + keptAfter).map { all ->
            // The beginning of what was on then is gone.
            Programs(at, if (from == null) all else all.filter { it.start >= from || it.stop > at }, from, isAsking = false)
        }
    }
    combine(known, isAsking) { programs, asking -> programs.copy(isAsking = asking) }.collect(::send)
}
