package com.dconnect.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val LightColorScheme =
    lightColorScheme(
        primary = Color(0xFF6C8EF5),
        secondary = Color(0xFF8FBF8F),
        background = Color(0xFFFAF9F5),
        surface = Color(0xFFFAF9F5),
        error = Color(0xFFC96A5E),
    )

@Composable
fun DconnectTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = LightColorScheme,
        content = content,
    )
}
