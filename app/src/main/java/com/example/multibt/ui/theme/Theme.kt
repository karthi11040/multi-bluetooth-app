package com.example.multibt.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val DarkColorScheme = darkColorScheme(
    primary = Color(0xFF7CB4FF),
    secondary = Color(0xFF4FD8C4),
    tertiary = Color(0xFFFFB86C),
    background = Color(0xFF0E131A),
    surface = Color(0xFF161D27)
)

private val LightColorScheme = lightColorScheme(
    primary = Color(0xFF1565C0),
    secondary = Color(0xFF00796B),
    tertiary = Color(0xFFE65100),
    background = Color(0xFFF5F7FB),
    surface = Color(0xFFFFFFFF)
)

@Composable
fun MultiBTConnectTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme
    MaterialTheme(
        colorScheme = colorScheme,
        content = content
    )
}
