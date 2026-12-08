package com.phoneagent.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Success = Color(0xFF3E9B6B)
val Warning = Color(0xFFD9961F)

private val Light = lightColorScheme(
    primary = Color(0xFFC15F3C),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFF7E1D7),
    onPrimaryContainer = Color(0xFF5A2410),
    background = Color(0xFFFAF9F5),
    onBackground = Color(0xFF1F1E1D),
    surface = Color.White,
    onSurface = Color(0xFF1F1E1D),
    surfaceVariant = Color(0xFFF1EFE8),
    onSurfaceVariant = Color(0xFF5E5D59),
    outline = Color(0xFFDAD6CC),
    outlineVariant = Color(0xFFE8E5DC),
    error = Color(0xFFC24141),
    secondaryContainer = Color(0xFFF7E1D7),
    onSecondaryContainer = Color(0xFF5A2410),
)

private val Dark = darkColorScheme(
    primary = Color(0xFFE08A68),
    onPrimary = Color(0xFF2A1408),
    primaryContainer = Color(0xFF5A2A18),
    onPrimaryContainer = Color(0xFFF7D2C2),
    background = Color(0xFF1C1B19),
    onBackground = Color(0xFFF2F0EA),
    surface = Color(0xFF262523),
    onSurface = Color(0xFFF2F0EA),
    surfaceVariant = Color(0xFF33312D),
    onSurfaceVariant = Color(0xFFB5B2AA),
    outline = Color(0xFF4A4743),
    outlineVariant = Color(0xFF3A3835),
    error = Color(0xFFE57373),
    secondaryContainer = Color(0xFF5A2A18),
    onSecondaryContainer = Color(0xFFF7D2C2),
)

@Composable
fun PhoneAgentTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, content = content)
}
