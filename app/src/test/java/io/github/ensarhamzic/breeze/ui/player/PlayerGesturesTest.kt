package io.github.ensarhamzic.breeze.ui.player

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import io.github.ensarhamzic.breeze.ui.player.DragAction.BRIGHTNESS
import io.github.ensarhamzic.breeze.ui.player.DragAction.CHANNEL
import io.github.ensarhamzic.breeze.ui.player.DragAction.NONE
import io.github.ensarhamzic.breeze.ui.player.DragAction.SEEK
import io.github.ensarhamzic.breeze.ui.player.DragAction.VOLUME
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerGesturesTest {
    @Test fun gestures() {
        assertEquals(BRIGHTNESS, dragAction(100f, 1000f, 5f, 80f, live = true, locked = false))
        assertEquals(VOLUME, dragAction(900f, 1000f, 5f, 80f, live = true, locked = false))
        assertEquals(CHANNEL, dragAction(500f, 1000f, 120f, 5f, live = true, locked = false))
        assertEquals(SEEK, dragAction(500f, 1000f, 120f, 5f, live = false, locked = false))
        assertEquals(NONE, dragAction(500f, 1000f, 120f, 5f, live = true, locked = true))
    }

    @Test fun the_direction_does_not_matter_for_the_kind_of_drag() {
        assertEquals(BRIGHTNESS, dragAction(100f, 1000f, -5f, -80f, live = true, locked = false))
        assertEquals(CHANNEL, dragAction(900f, 1000f, -120f, 5f, live = true, locked = false))
        assertEquals(NONE, dragAction(100f, 1000f, 5f, 80f, live = true, locked = true))
    }

    @Test fun swipes_from_any_edge_belong_to_the_system() {
        val size = IntSize(1000, 500)
        for (start in listOf(Offset(10f, 250f), Offset(990f, 250f), Offset(500f, 10f), Offset(500f, 490f))) {
            assertTrue("$start", isAtEdge(start, size, 24f))
        }
        assertFalse(isAtEdge(Offset(25f, 25f), size, 24f))
        assertFalse(isAtEdge(Offset(975f, 475f), size, 24f))
    }

    @Test fun one_swipe_reaches_every_step_of_the_volume() {
        // From the lowest place that is not at the edge, a pixel at a time.
        val height = 1000f
        var level = 0f
        val seen = sortedSetOf<Int>()
        repeat(850) {
            level = levelAfter(level, up = 1f, height)
            seen += (level * 25).roundToInt()
        }
        assertEquals((0..25).toSet(), seen)
        assertEquals(1f, level)
        assertEquals(0f, levelAfter(0.1f, up = -500f, height))
    }
}
