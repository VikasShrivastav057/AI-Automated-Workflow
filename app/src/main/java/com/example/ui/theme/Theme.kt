package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

data class AiflowExtendedColors(
    val success: Color,
    val warning: Color,
    val danger: Color,
    val info: Color,
    val aiAccent: Color,
    val cardBorder: Color,
    val canvasGrid: Color,
    val codeSurface: Color
)

val LocalAiflowColors = staticCompositionLocalOf {
    AiflowExtendedColors(
        success = Emerald500,
        warning = Amber400,
        danger = Rose500,
        info = Cyan400,
        aiAccent = Violet500,
        cardBorder = ObsidianBorder,
        canvasGrid = Color(0xFF1A253A),
        codeSurface = ObsidianDeep
    )
}

private val AiflowDarkScheme = darkColorScheme(
    primary = Indigo400,
    onPrimary = ObsidianDeep,
    primaryContainer = Indigo950,
    onPrimaryContainer = Indigo200,
    secondary = Cyan400,
    onSecondary = ObsidianDeep,
    secondaryContainer = Cyan950,
    onSecondaryContainer = Cyan100,
    tertiary = Amber400,
    onTertiary = ObsidianDeep,
    tertiaryContainer = Amber950,
    onTertiaryContainer = Amber100,
    background = ObsidianBase,
    onBackground = ObsidianTextPrimary,
    surface = ObsidianSurface,
    onSurface = ObsidianTextPrimary,
    surfaceVariant = ObsidianElevated,
    onSurfaceVariant = ObsidianTextSecondary,
    outline = ObsidianBorder,
    outlineVariant = Color(0xFF1C273C),
    error = Rose500,
    onError = Color.White,
    errorContainer = Color(0xFF4C0519),
    onErrorContainer = Color(0xFFFECDD3)
)

private val AiflowLightScheme = lightColorScheme(
    primary = Indigo600,
    onPrimary = Color.White,
    primaryContainer = Indigo100,
    onPrimaryContainer = Indigo950,
    secondary = Cyan600,
    onSecondary = Color.White,
    secondaryContainer = Cyan100,
    onSecondaryContainer = Cyan950,
    tertiary = Amber600,
    onTertiary = Color.White,
    tertiaryContainer = Amber100,
    onTertiaryContainer = Amber950,
    background = PorcelainBase,
    onBackground = InkPrimary,
    surface = PorcelainSurface,
    onSurface = InkPrimary,
    surfaceVariant = PorcelainElevated,
    onSurfaceVariant = InkSecondary,
    outline = PorcelainBorder,
    outlineVariant = Color(0xFFE5EAF2),
    error = Rose600,
    onError = Color.White,
    errorContainer = Color(0xFFFFE4E6),
    onErrorContainer = Color(0xFF881337)
)

val AiflowShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

@Composable
fun AiflowTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) AiflowDarkScheme else AiflowLightScheme
    val extended = if (darkTheme) {
        AiflowExtendedColors(
            success = Emerald500,
            warning = Amber400,
            danger = Rose500,
            info = Cyan400,
            aiAccent = Indigo400,
            cardBorder = ObsidianBorder,
            canvasGrid = Color(0xFF1A253A),
            codeSurface = ObsidianDeep
        )
    } else {
        AiflowExtendedColors(
            success = Emerald600,
            warning = Amber600,
            danger = Rose600,
            info = Cyan600,
            aiAccent = Indigo600,
            cardBorder = PorcelainBorder,
            canvasGrid = Color(0xFFE2E8F0),
            codeSurface = Color(0xFF0F172A)
        )
    }

    CompositionLocalProvider(LocalAiflowColors provides extended) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = AiflowTypography,
            shapes = AiflowShapes,
            content = content
        )
    }
}
