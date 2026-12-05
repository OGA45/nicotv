package com.example.nicotv.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.darkColorScheme

val Accent = Color(0xFFFF7A59)
val Bg = Color(0xFF0E1014)
val SurfaceCard = Color(0xFF1B1F27)
val SurfaceFocused = Color(0xFF2A303B)

private val scheme = darkColorScheme(
    primary = Accent,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF5A2A1E),
    onPrimaryContainer = Color(0xFFFFDBD0),
    secondary = Color(0xFF9FB4D6),
    background = Bg,
    onBackground = Color(0xFFECEFF4),
    surface = SurfaceCard,
    onSurface = Color(0xFFECEFF4),
    surfaceVariant = SurfaceFocused,
    onSurfaceVariant = Color(0xFFB8C0CC),
    error = Color(0xFFFF8A80),
    border = Color(0xFF3A4150),
)

@Composable
fun NicoTvTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, content = content)
}
