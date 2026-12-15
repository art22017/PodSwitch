package com.podswitch.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

@Composable
fun PodSwitchTheme(content: @Composable () -> Unit) {
    val scheme = if (isSystemInDarkTheme()) darkColorScheme(
        background = Color(0xFF101113), surface = Color(0xFF1D1E21),
        primary = Color(0xFF78B9FF), onSurface = Color(0xFFF6F6F9),
        onSurfaceVariant = Color(0xFFB2B3B9), surfaceVariant = Color(0xFF303136),
        outlineVariant = Color(0xFF38393D)
    ) else lightColorScheme(
        background = Color(0xFFF4F5F8), surface = Color.White,
        primary = Color(0xFF0067D9), onSurface = Color(0xFF17181C),
        onSurfaceVariant = Color(0xFF656871), surfaceVariant = Color(0xFFE4E6EC),
        outlineVariant = Color(0xFFE7E8ED)
    )
    MaterialTheme(colorScheme = scheme, content = content)
}
