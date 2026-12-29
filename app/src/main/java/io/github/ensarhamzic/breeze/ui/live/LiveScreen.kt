package io.github.ensarhamzic.breeze.ui.live

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.ensarhamzic.breeze.R
import io.github.ensarhamzic.breeze.data.db.Playlist
import io.github.ensarhamzic.breeze.data.playlist.PlaylistRepository
import io.github.ensarhamzic.breeze.data.refresh.RefreshService
import io.github.ensarhamzic.breeze.data.refresh.RefreshState
import io.github.ensarhamzic.breeze.data.retryUnreadable
import io.github.ensarhamzic.breeze.data.xtream.LoadError
import io.github.ensarhamzic.breeze.ui.text

/** Stands in for the channels until they are built: how loading the active playlist goes. */
@Composable
fun LiveScreen(playlists: PlaylistRepository, refresh: RefreshService, load: (playlistId: Long) -> Unit) {
    val active by remember(playlists) { playlists.active.retryUnreadable() }
        .collectAsStateWithLifecycle(initialValue = null)
    val playlist = active ?: return
    val state by remember(playlist.id) { refresh.state(playlist.id) }.collectAsStateWithLifecycle()

    Column(
        Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(start = 18.dp, top = 12.dp, end = 18.dp, bottom = 14.dp),
    ) {
        Text(
            playlist.name,
            Modifier.semantics { heading() },
            style = MaterialTheme.typography.headlineSmall,
        )
        val loading = state as? RefreshState.Loading
        val error = if (loading == null) errorOf(state, playlist) else null
        if (loading != null) {
            Text(
                pluralStringResource(R.plurals.items_loaded, loading.count, loading.count),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        // Always there, because a screen reader announces a change in it, not its arrival.
        Box(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
            if (error != null) {
                Text(
                    stringResource(error.text),
                    Modifier.padding(top = 14.dp, bottom = 10.dp),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        if (error != null) {
            Button(
                onClick = { load(playlist.id) },
                modifier = Modifier.heightIn(min = 48.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ),
            ) {
                Text(
                    stringResource(R.string.retry),
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

/** The stored one is from before the app was restarted. */
private fun errorOf(state: RefreshState, playlist: Playlist): LoadError? = when (state) {
    is RefreshState.Failed -> state.error
    else -> LoadError.entries.firstOrNull { it.name == playlist.lastError }
}
