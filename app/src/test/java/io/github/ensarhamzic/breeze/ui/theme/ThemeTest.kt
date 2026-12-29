package io.github.ensarhamzic.breeze.ui.theme

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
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
}
