package com.xfmnaga.radio.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val XfmRed = Color(0xFFE4002B)
val XfmRedDeep = Color(0xFFA3001C)
val XfmInk = Color(0xFF1B0710)
val XfmInkSoft = Color(0xFF6B5560)

@Composable
fun XfmTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = XfmRed,
            onPrimary = Color.White,
            surface = Color.White,
            onSurface = XfmInk,
            background = XfmRedDeep,
            onBackground = Color.White,
        ),
        content = content,
    )
}
