package com.mixva.app.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** 设计稿 A 方案：纸白 · 克制 */
object M {
    val Stage = Color(0xFFE7E8E5)
    val Bg = Color(0xFFF4F3F0)
    val Surface = Color(0xFFFFFFFF)
    val Surface2 = Color(0xFFFAF9F6)
    val Ink = Color(0xFF1B1E1D)
    val Muted = Color(0xFF6C7370)
    val Line = Color(0xFFE2E1DC)
    val Accent = Color(0xFF1E6B58)
    val AccentSoft = Color(0xFFE3EFE9)
    val AccentInk = Color(0xFFFFFFFF)
    val WaveRef = Color(0xFFB6BCB8)
    val WaveInt = Color(0xFF1E6B58)

    val Radius = 14.dp
    val RadiusSmall = 10.dp
    val RadiusMini = 9.dp
    val ScreenPad = 20.dp
}

@androidx.compose.runtime.Composable
fun MixVaTheme(content: @androidx.compose.runtime.Composable () -> Unit) {
    androidx.compose.material3.MaterialTheme(
        colorScheme = androidx.compose.material3.lightColorScheme(
            primary = M.Accent, onPrimary = M.AccentInk,
            background = M.Bg, onBackground = M.Ink,
            surface = M.Surface, onSurface = M.Ink,
            outline = M.Line
        ),
        content = content
    )
}
