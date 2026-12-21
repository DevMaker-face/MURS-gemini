package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val MurDarkColorScheme = darkColorScheme(
    primary = Copper,
    onPrimary = CopperInk,
    primaryContainer = CopperHot,
    onPrimaryContainer = CopperInk,
    secondary = Aqua,
    onSecondary = AquaInk,
    secondaryContainer = AquaDim,
    onSecondaryContainer = Bone,
    background = Ink,
    onBackground = Bone,
    surface = Ink2,
    onSurface = Bone,
    surfaceVariant = StageMid,
    onSurfaceVariant = Muted,
    outline = Line,
    outlineVariant = LineStrong,
    error = Danger,
    onError = Ink,
)

@Composable
fun MurTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = MurDarkColorScheme,
        typography = MurTypography,
        content = content,
    )
}
