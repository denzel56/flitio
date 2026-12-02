package com.dconnect.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val LightColorScheme =
    lightColorScheme(
        primary = Color(0xFF6C8EF5),
        secondary = Color(0xFF8FBF8F),
        background = Color(0xFFF7F7F8),
        surface = Color(0xFFFFFFFF),
        surfaceVariant = Color(0xFFF2F2F4),
        onBackground = Color(0xFF1F1E1D),
        onSurfaceVariant = Color(0xFF6E6E73),
        outline = Color(0xFFE5E5E8),
        error = Color(0xFFC96A5E),
    )

@Composable
fun DconnectTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = LightColorScheme,
        content = content,
    )
}
