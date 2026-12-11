package com.mixva.app.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val Paper = lightColorScheme(
    primary = Color(0xFF1F1F1F), onPrimary = Color.White,
    background = Color(0xFFF7F5F0), onBackground = Color(0xFF1F1F1F),
    surface = Color.White, onSurface = Color(0xFF1F1F1F),
    surfaceVariant = Color(0xFFEDEAE3), outline = Color(0xFFD6D1C7)
)
private val Shape = Shapes(
    small = RoundedCornerShape(8.dp), medium = RoundedCornerShape(12.dp), large = RoundedCornerShape(16.dp)
)

@Composable
fun MixVaTheme(content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = Paper, typography = Typography(), shapes = Shape, content = content)
