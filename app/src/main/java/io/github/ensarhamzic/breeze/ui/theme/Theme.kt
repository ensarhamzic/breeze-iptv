package io.github.ensarhamzic.breeze.ui.theme

import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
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
    otherAccent = Color(0xFFB83F12),
    error = Color(0xFFFF9AA2),
    onError = Color(0xFF2B0509),
    errorContainer = Color(0xFF5A1F28),
    onErrorContainer = Color(0xFFFFDADC),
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
    otherAccent = Color(0xFFFF7A45),
    error = Color(0xFFB00F2E),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFD9DC),
    onErrorContainer = Color(0xFF5C0615),
)

/** Behind logos that are too light or too dark for the tile of the theme. */
val DarkTile: Color = DarkColors.surfaceVariant
val LightTile: Color = LightColors.surfaceVariant

/**
 * [otherAccent] is the accent of the other theme, for text on [ColorScheme.inverseSurface]. The error
 * colors are pink and red rather than orange, so that they are not taken for the accent.
 */
private fun breezeColors(
    base: ColorScheme,
    background: Color,
    surface: Color,
    raisedSurface: Color,
    text: Color,
    mutedText: Color,
    accent: Color,
    onAccent: Color,
    otherAccent: Color,
    error: Color,
    onError: Color,
    errorContainer: Color,
    onErrorContainer: Color,
): ColorScheme = base.copy(
    primary = accent,
    onPrimary = onAccent,
    primaryContainer = accent,
    onPrimaryContainer = onAccent,
    inversePrimary = otherAccent,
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
    error = error,
    onError = onError,
    errorContainer = errorContainer,
    onErrorContainer = onErrorContainer,
    scrim = Color.Black,
    primaryFixed = accent,
    primaryFixedDim = accent,
    onPrimaryFixed = onAccent,
    onPrimaryFixedVariant = onAccent,
    secondaryFixed = raisedSurface,
    secondaryFixedDim = raisedSurface,
    onSecondaryFixed = text,
    onSecondaryFixedVariant = mutedText,
    tertiaryFixed = raisedSurface,
    tertiaryFixedDim = raisedSurface,
    onTertiaryFixed = text,
    onTertiaryFixedVariant = mutedText,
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
        headlineSmall = headlineSmall.copy(
            fontFamily = Onest,
            fontWeight = FontWeight.Bold,
            fontSize = 25.sp,
            lineHeight = 29.sp,
            letterSpacing = (-0.025).em,
        ),
        titleLarge = titleLarge.copy(fontFamily = Onest),
        titleMedium = titleMedium.copy(fontFamily = Onest),
        titleSmall = titleSmall.copy(fontFamily = Onest),
        bodyLarge = bodyLarge.copy(fontFamily = Onest),
        bodyMedium = bodyMedium.copy(fontFamily = Onest, letterSpacing = 0.sp),
        bodySmall = bodySmall.copy(fontFamily = Onest, letterSpacing = 0.sp),
        labelLarge = labelLarge.copy(fontFamily = Onest),
        labelMedium = labelMedium.copy(fontFamily = Onest),
        labelSmall = labelSmall.copy(fontFamily = Onest, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
    )
}

@Composable
fun BreezeTheme(dark: Boolean, content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (dark) DarkColors else LightColors,
        typography = BreezeTypography,
    ) {
        val text = MaterialTheme.colorScheme.onSurface
        // The default is the accent, which is only for what is selected and the main button.
        val selection = remember(text) { TextSelectionColors(text, text.copy(alpha = 0.25f)) }
        CompositionLocalProvider(LocalTextSelectionColors provides selection, content = content)
    }
}
