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
    item("play") {
        val resumeMs = state.main?.resumeMs ?: 0
        MainButton(if (resumeMs > 0) stringResource(R.string.resume_from, clockText(resumeMs)) else stringResource(R.string.play)) {
            onPlay(state.item, false)
        }
    }
    if ((state.main?.resumeMs ?: 0) > 0) item("from the beginning") { FromBeginning { onPlay(state.item, true) } }
    if (state.asking == Asking.FAILED) item("failed") { NotLoaded(stringResource(R.string.details_failed), model::load) }
    item("plot") { Plot(state, isShort = false) }
    item("cast") { Cast(state) }
}
