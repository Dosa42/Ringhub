package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp

private val AmoledColorScheme = darkColorScheme(
    primary = EmeraldOnline,
    onPrimary = TextOnAccent,
    primaryContainer = EmeraldDim,
    onPrimaryContainer = EmeraldOnline,
    secondary = CyanLink,
    onSecondary = TextOnAccent,
    secondaryContainer = CyanDim,
    onSecondaryContainer = CyanLink,
    tertiary = AmberPivot,
    onTertiary = TextOnAccent,
    tertiaryContainer = AmberDim,
    onTertiaryContainer = AmberPivot,
    error = CrimsonOffline,
    onError = TextPrimary,
    errorContainer = CrimsonDim,
    onErrorContainer = CrimsonOffline,
    background = VoidBlack,
    onBackground = TextPrimary,
    surface = ObsidianBg,
    onSurface = TextPrimary,
    surfaceVariant = SurfaceLevel2,
    onSurfaceVariant = TextSecondary,
    surfaceContainerLowest = VoidBlack,
    surfaceContainerLow = SurfaceLevel1,
    surfaceContainer = SurfaceLevel1,
    surfaceContainerHigh = SurfaceLevel2,
    surfaceContainerHighest = SurfaceLevel3,
    outline = BorderHairline,
    outlineVariant = BorderBright
)

private val SlateDarkColorScheme = darkColorScheme(
    primary = EmeraldOnline,
    onPrimary = TextOnAccent,
    primaryContainer = EmeraldDim,
    onPrimaryContainer = EmeraldOnline,
    secondary = CyanLink,
    onSecondary = TextOnAccent,
    secondaryContainer = CyanDim,
    onSecondaryContainer = CyanLink,
    tertiary = AmberPivot,
    onTertiary = TextOnAccent,
    tertiaryContainer = AmberDim,
    onTertiaryContainer = AmberPivot,
    error = CrimsonOffline,
    onError = TextPrimary,
    errorContainer = CrimsonDim,
    onErrorContainer = CrimsonOffline,
    background = SlateBg,
    onBackground = TextPrimary,
    surface = SlateBg,
    onSurface = TextPrimary,
    surfaceVariant = SlateSurface2,
    onSurfaceVariant = TextSecondary,
    surfaceContainerLowest = SlateBg,
    surfaceContainerLow = SlateSurface1,
    surfaceContainer = SlateSurface1,
    surfaceContainerHigh = SlateSurface2,
    surfaceContainerHighest = SurfaceLevel3,
    outline = BorderHairline,
    outlineVariant = BorderBright
)

private val RingLightColorScheme = lightColorScheme(
    primary = EmeraldOnline,
    onPrimary = TextPrimary,
    secondary = CyanDim,
    onSecondary = TextPrimary,
    tertiary = AmberPivot,
    error = CrimsonOffline,
    background = LightBg,
    onBackground = LightTextPrimary,
    surface = LightSurface,
    onSurface = LightTextPrimary,
    surfaceVariant = LightSurfaceVar,
    onSurfaceVariant = LightTextSecondary,
    outline = BorderHairline
)

val RingShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

@Composable
fun RingHubTheme(
    amoledMode: Boolean = true,
    darkTheme: Boolean = true,
    content: @Composable () -> Unit
) {
    val scheme = when {
        !darkTheme -> RingLightColorScheme
        amoledMode -> AmoledColorScheme
        else -> SlateDarkColorScheme
    }

    MaterialTheme(
        colorScheme = scheme,
        typography = Typography,
        shapes = RingShapes,
        content = content
    )
}
