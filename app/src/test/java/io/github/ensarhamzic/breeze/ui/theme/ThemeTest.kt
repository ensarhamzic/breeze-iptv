package io.github.ensarhamzic.breeze.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeTest {
    @Test fun colors_match_spec() {
        assertEquals(Color(0xFF101A1F), DarkColors.background)
        assertEquals(Color(0xFF19272E), DarkColors.surface)
        assertEquals(Color(0xFFFF7A45), DarkColors.primary)
        assertEquals(Color(0xFFEEF2F2), LightColors.background)
        assertEquals(Color(0xFFB83F12), LightColors.primary)
    }

    @Test fun text_colors_match_spec() {
        assertEquals(Color(0xFFEDF3F3), DarkColors.onBackground)
        assertEquals(Color(0xFFEDF3F3), DarkColors.onSurface)
        assertEquals(Color(0xFF9DB0B6), DarkColors.onSurfaceVariant)
        assertEquals(Color(0xFFFFFFFF), LightColors.surface)
        assertEquals(Color(0xFF14232A), LightColors.onBackground)
        assertEquals(Color(0xFF14232A), LightColors.onSurface)
        assertEquals(Color(0xFF51666E), LightColors.onSurfaceVariant)
    }

    @Test fun no_role_is_left_at_the_material_default() {
        for ((colors, default) in listOf(DarkColors to darkColorScheme(), LightColors to lightColorScheme())) {
            val defaults = roles(default)
            val left = roles(colors).filter { (role, color) -> color == defaults[role] }
            // These are black and white by default as well.
            assertEquals(emptySet<String>(), left.filterValues { it != Color.Black && it != Color.White }.keys)
        }
    }

    @Test fun text_has_enough_contrast() {
        for (colors in listOf(DarkColors, LightColors)) with(colors) {
            val pairs = listOf(background, surface, surfaceVariant).flatMap { behind ->
                listOf(onSurface, onSurfaceVariant, error).map { it to behind }
            } + listOf(
                primary to background, primary to surface, onPrimary to primary,
                onError to error, onErrorContainer to errorContainer,
                inverseOnSurface to inverseSurface, inversePrimary to inverseSurface,
            )
            for ((text, behind) in pairs) {
                assertTrue("$text on $behind: ${contrast(text, behind)}", contrast(text, behind) >= 4.5f)
            }
        }
    }

    /** A press lays 10 % of the color of the text over a row or a button, its text included. */
    @Test fun pressed_text_has_enough_contrast() {
        for (colors in listOf(DarkColors, LightColors)) with(colors) {
            val rows = listOf(background, surface).flatMap { behind ->
                listOf(onSurface, onSurfaceVariant, primary).map { Triple(it, behind, onSurface) }
            }
            val buttons = listOf(
                Triple(onSurface, surfaceVariant, onSurface),
                Triple(onPrimary, primary, onPrimary),
                Triple(inverseOnSurface, inverseSurface, inverseOnSurface),
            )
            for ((text, behind, press) in rows + buttons) {
                val over = press.copy(alpha = 0.1f)
                val pressed = contrast(over.compositeOver(text), over.compositeOver(behind))
                assertTrue("$text on $behind: $pressed", pressed >= 4.5f)
            }
        }
    }

    private fun contrast(a: Color, b: Color): Float {
        val (dark, light) = listOf(a.luminance(), b.luminance()).sorted()
        return (light + 0.05f) / (dark + 0.05f)
    }

    /** Read from the class, so that a role added by a new version of the library is noticed. */
    private fun roles(colors: ColorScheme): Map<String, Color> = ColorScheme::class.java.methods
        .filter { it.name.startsWith("get") && it.parameterCount == 0 && it.returnType == Long::class.java }
        .associate { it.name.removePrefix("get").substringBefore('-') to Color((it.invoke(colors) as Long).toULong()) }
        .also { assertTrue("$it", it.size >= 48) }
}
