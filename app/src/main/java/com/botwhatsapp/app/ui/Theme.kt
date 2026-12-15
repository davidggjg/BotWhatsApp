package com.botwhatsapp.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Green = Color(0xFF25D366)
private val DarkGreen = Color(0xFF0B3D2E)

private val DarkScheme = darkColorScheme(
    primary = Green,
    onPrimary = Color(0xFF07251B),
    secondary = Color(0xFF7FD1AE),
    background = Color(0xFF101413),
    surface = Color(0xFF171C1A),
)

private val LightScheme = lightColorScheme(
    primary = DarkGreen,
    onPrimary = Color.White,
    secondary = Green,
)

@Composable
fun BotTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkScheme else LightScheme,
        content = content,
    )
}
