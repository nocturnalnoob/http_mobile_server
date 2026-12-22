package com.example.http_server.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Colors = darkColorScheme(
    primary = Accent,
    onPrimary = Color.White,
    background = Background,
    onBackground = Text,
    surface = Background,
    onSurface = Text,
    surfaceVariant = Surface,
    onSurfaceVariant = Muted,
    surfaceContainerLowest = Background,
    surfaceContainerLow = Surface,
    surfaceContainer = Surface,
    surfaceContainerHigh = Surface,
    surfaceContainerHighest = Raised,
    outline = Line,
    outlineVariant = Raised,
    error = Color(0xFFFF8A80),
)

/** Always dark, like the app on the TV. */
@Composable
fun AppTheme(content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = Colors, typography = Typography, content = content)
