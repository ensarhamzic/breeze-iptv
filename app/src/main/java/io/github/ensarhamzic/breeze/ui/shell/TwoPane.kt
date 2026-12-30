package io.github.ensarhamzic.breeze.ui.shell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalWithComputedDefaultOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp

/** From this window width on the menu is on the left, and there is room for two things side by side. */
internal val wideFrom = 840.dp

/** How wide a list is next to something else. */
internal val listWidth = 400.dp

/** Of the window, but the shell keeps it as it was while the picture covers everything. */
internal val LocalIsWide = compositionLocalWithComputedDefaultOf { LocalWindowInfo.currentValue.containerDpSize.width >= wideFrom }

/**
 * [first] over the whole width, or as wide as a list with [second] beside it. [first] stays in its place
 * in the code when the second one comes or goes, so that it keeps what it remembers.
 */
@Composable
internal fun TwoPane(second: (@Composable () -> Unit)?, first: @Composable () -> Unit) = Row(Modifier.fillMaxSize()) {
    Box((if (second == null) Modifier.weight(1f) else Modifier.width(listWidth)).fillMaxHeight()) { first() }
    if (second != null) Box(Modifier.weight(1f).fillMaxHeight()) { second() }
}
