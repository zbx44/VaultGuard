package com.vaultguard.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val LightColors = lightColorScheme(
    primary = Color(0xFF1B3A5C),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD8E6F5),
    onPrimaryContainer = Color(0xFF0E243C),
    secondary = Color(0xFF2E6B6B),
    error = Color(0xFFB3261E),
    background = Color(0xFFF6F8FB),
    surface = Color.White,
    surfaceVariant = Color(0xFFEEF2F7)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF9CC8FF),
    onPrimary = Color(0xFF0A2038),
    primaryContainer = Color(0xFF1A3A5C),
    onPrimaryContainer = Color(0xFFD8E6F5),
    secondary = Color(0xFF80D0C8),
    error = Color(0xFFF2B8B5),
    background = Color(0xFF0F141B),
    surface = Color(0xFF171E27),
    surfaceVariant = Color(0xFF222C38)
)

@Composable
fun VaultGuardTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors,
        content = content
    )
}
