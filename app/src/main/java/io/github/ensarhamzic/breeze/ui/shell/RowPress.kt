package io.github.ensarhamzic.breeze.ui.shell

import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.material3.ripple
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.node.DelegatableNode

/**
 * What is drawn when a row is pressed, inside [rowShape]. Clipping every row of a list costs a layer for
 * each of them, so a row is clipped only from the first time it is touched. [modifier] has to come before
 * the one that makes the row clickable.
 */
class RowPress : IndicationNodeFactory {
    private val ripple = ripple()
    private var used by mutableStateOf(false)

    val modifier = Modifier.drawWithContent {
        if (used) {
            val shape = Path().apply { addOutline(rowShape.createOutline(size, layoutDirection, this@drawWithContent)) }
            clipPath(shape) { this@drawWithContent.drawContent() }
        } else {
            drawContent()
        }
    }

    /** Called when there is something to draw for the first time, as long as the row has no interaction source. */
    override fun create(interactionSource: InteractionSource): DelegatableNode {
        used = true
        return ripple.create(interactionSource)
    }

    override fun equals(other: Any?) = this === other

    override fun hashCode() = System.identityHashCode(this)
}
