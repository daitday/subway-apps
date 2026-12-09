package com.daitday.subwayalarm.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.daitday.subwayalarm.data.Line

/** 노선 배지: 숫자 노선은 원, 나머지는 알약 모양 */
@Composable
fun LineBadge(line: Line, size: Dp = 30.dp) {
    val color = Color(line.color)
    if (line.short.length <= 1) {
        Box(
            Modifier.size(size).background(color, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(line.short, color = Color.White, fontWeight = FontWeight.Bold, fontSize = (size.value * 0.5f).sp)
        }
    } else {
        Box(
            Modifier
                .defaultMinSize(minHeight = size * 0.8f)
                .background(color, RoundedCornerShape(50))
                .padding(horizontal = 8.dp, vertical = 2.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(line.short, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 12.sp, maxLines = 1)
        }
    }
}
