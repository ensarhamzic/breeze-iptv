package io.github.ensarhamzic.breeze.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import io.github.ensarhamzic.breeze.R

// Every role a Material component reads is set here, so none of the default purple shows up.
val DarkColors: ColorScheme = breezeColors(
    base = darkColorScheme(),
    background = Color(0xFF101A1F),
    surface = Color(0xFF19272E),
    raisedSurface = Color(0xFF243640),
    text = Color(0xFFEDF3F3),
    mutedText = Color(0xFF9DB0B6),
    accent = Color(0xFFFF7A45),
    onAccent = Color(0xFF1D0D05),
)

val LightColors: ColorScheme = breezeColors(
    base = lightColorScheme(),
    background = Color(0xFFEEF2F2),
    surface = Color(0xFFFFFFFF),
    raisedSurface = Color(0xFFDCE5E6),
    text = Color(0xFF14232A),
    mutedText = Color(0xFF51666E),
    accent = Color(0xFFB83F12),
    onAccent = Color(0xFFFFFFFF),
)

private fun breezeColors(
    base: ColorScheme,
    background: Color,
    surface: Color,
    raisedSurface: Color,
    text: Color,
    mutedText: Color,
    accent: Color,
    onAccent: Color,
): ColorScheme = base.copy(
    primary = accent,
    onPrimary = onAccent,
    primaryContainer = accent,
    onPrimaryContainer = onAccent,
    inversePrimary = accent,
    secondary = accent,
    onSecondary = onAccent,
    secondaryContainer = raisedSurface,
    onSecondaryContainer = text,
    tertiary = accent,
    onTertiary = onAccent,
    tertiaryContainer = raisedSurface,
    onTertiaryContainer = text,
    background = background,
    onBackground = text,
    surface = surface,
    onSurface = text,
    surfaceVariant = raisedSurface,
    onSurfaceVariant = mutedText,
    surfaceTint = accent,
    surfaceBright = raisedSurface,
    surfaceDim = background,
    surfaceContainerLowest = background,
    surfaceContainerLow = surface,
    surfaceContainer = surface,
    surfaceContainerHigh = surface,
    surfaceContainerHighest = raisedSurface,
    inverseSurface = text,
    inverseOnSurface = background,
    outline = mutedText,
    outlineVariant = raisedSurface,
)

@OptIn(ExperimentalTextApi::class)
private val Onest = FontFamily(
    listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold).map { weight ->
        Font(
            resId = R.font.onest,
            weight = weight,
            variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)),
        )
    },
)

private val BreezeTypography = Typography().run {
    copy(
        displayLarge = displayLarge.copy(fontFamily = Onest),
        displayMedium = displayMedium.copy(fontFamily = Onest),
        displaySmall = displaySmall.copy(fontFamily = Onest),
        headlineLarge = headlineLarge.copy(fontFamily = Onest),
        headlineMedium = headlineMedium.copy(fontFamily = Onest),
        headlineSmall = headlineSmall.copy(fontFamily = Onest),
        titleLarge = titleLarge.copy(fontFamily = Onest),
        titleMedium = titleMedium.copy(fontFamily = Onest),
        titleSmall = titleSmall.copy(fontFamily = Onest),
        bodyLarge = bodyLarge.copy(fontFamily = Onest),
        bodyMedium = bodyMedium.copy(fontFamily = Onest),
        bodySmall = bodySmall.copy(fontFamily = Onest),
        labelLarge = labelLarge.copy(fontFamily = Onest),
        labelMedium = labelMedium.copy(fontFamily = Onest),
        labelSmall = labelSmall.copy(fontFamily = Onest),
    )
}

@Composable
fun BreezeTheme(dark: Boolean, content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (dark) DarkColors else LightColors,
        typography = BreezeTypography,
        content = content,
    )
}
