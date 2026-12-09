package com.daitday.subwayalarm.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object AppColors {
    val Background = Color(0xFF16141B)
    val Card = Color(0xFF23222A)
    val Button = Color(0xFF4A4458)
    val Outline = Color(0xFF6E6A78)
    val Accent = Color(0xFF3473D1)
    val Lavender = Color(0xFFCDB9FF)
    val TextPrimary = Color(0xFFECE6F0)
    val TextSecondary = Color(0xFFB4AEBE)
    val Passed = Color(0xFF5A5763)
    /** 노선도 역 이름 (어두운 카드 위에서 잘 보이는 밝은 색) */
    val Label = Color(0xFFE2DCEA)
}

@Composable
fun SubwayTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = AppColors.Lavender,
            onPrimary = Color(0xFF2A1F4A),
            secondary = AppColors.Accent,
            background = AppColors.Background,
            onBackground = AppColors.TextPrimary,
            surface = AppColors.Card,
            onSurface = AppColors.TextPrimary,
            surfaceVariant = AppColors.Button,
            onSurfaceVariant = AppColors.TextPrimary,
            outline = AppColors.Outline,
        ),
        content = content,
    )
}
