package io.github.ensarhamzic.breeze.ui.vod

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.github.ensarhamzic.breeze.R
import io.github.ensarhamzic.breeze.data.db.Item
import io.github.ensarhamzic.breeze.ui.clockText
import io.github.ensarhamzic.breeze.ui.shell.Pictures

/** About one movie, and where it is played from. */
@Composable
fun MovieDetailScreen(
    model: DetailViewModel,
    pictures: Pictures,
    isWatched: Boolean,
    onPlay: (movie: Item, fromStart: Boolean) -> Unit,
    onBack: () -> Unit,
) = DetailPage(model, pictures, isWatched, onBack) { state ->
    val resumeMs = state.main?.resumeMs ?: 0
    MainButton(if (resumeMs > 0) stringResource(R.string.resume_from, clockText(resumeMs)) else stringResource(R.string.play)) {
        onPlay(state.item, false)
    }
    if (resumeMs > 0) FromBeginning { onPlay(state.item, true) }
    if (state.asking == Asking.FAILED) NotLoaded(stringResource(R.string.details_failed), model::load)
    Plot(state, isShort = false)
    Cast(state)
}
