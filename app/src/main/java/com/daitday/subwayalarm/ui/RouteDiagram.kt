package com.daitday.subwayalarm.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.daitday.subwayalarm.data.Route
import kotlin.math.ceil
import kotlin.math.floor

/**
 * 경로를 지그재그(뱀 모양)로 그립니다. 홀수 줄은 왼→오, 짝수 줄은 오→왼,
 * 줄 끝은 반원으로 이어집니다. [currentIndex]가 있으면 해당 역 위에 열차를 표시합니다.
 */
@Composable
fun RouteDiagram(route: Route, currentIndex: Int?, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val n = route.stops.size
        val widthDp = maxWidth.value
        val sidePad = 22f
        val minGap = 44f
        val perRow = (floor((widthDp - sidePad * 2 - 20f) / minGap).toInt() + 1).coerceIn(3, 9)
        val rows = ceil(n / perRow.toFloat()).toInt()
        val topPad = 40f
        val rowHeight = 150f
        val heightDp = topPad + (rows - 1) * rowHeight + 120f

        Canvas(Modifier.fillMaxWidth().height(heightDp.dp)) {
            val px = density
            val usable = size.width - (sidePad * 2 + 20f) * px
            val dx = if (perRow > 1) usable / (perRow - 1) else 0f
            val bulge = 26f * px

            fun pos(i: Int): Offset {
                val r = i / perRow
                val c = i % perRow
                val col = if (r % 2 == 0) c else perRow - 1 - c
                return Offset(sidePad * px + col * dx, (topPad + r * rowHeight) * px)
            }

            // 1) 구간 선
            for (i in 0 until n - 1) {
                val a = pos(i)
                val b = pos(i + 1)
                val passed = currentIndex != null && i < currentIndex
                val walk = route.isWalk(i)
                val color = if (passed) AppColors.Passed else if (walk) AppColors.Outline else Color(route.segmentLine(i).color)
                val stroke = if (walk) 3f * px else 5f * px
                // 지하철역 ↔ 버스 정류장 도보 구간은 점선
                val dash = if (walk) PathEffect.dashPathEffect(floatArrayOf(6f * px, 6f * px)) else null
                if (a.y == b.y) {
                    drawLine(color, a, b, strokeWidth = stroke, cap = StrokeCap.Round, pathEffect = dash)
                } else {
                    val dir = if ((i / perRow) % 2 == 0) 1f else -1f
                    val path = Path().apply {
                        moveTo(a.x, a.y)
                        cubicTo(a.x + bulge * dir * 1.3f, a.y, b.x + bulge * dir * 1.3f, b.y, b.x, b.y)
                    }
                    drawPath(path, color, style = Stroke(width = stroke, cap = StrokeCap.Round, pathEffect = dash))
                }
            }

            // 2) 역 점 + 역명
            val labelStyle = TextStyle(color = AppColors.Label, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            val strongLabel = labelStyle.copy(color = Color.White, fontWeight = FontWeight.Bold)
            for (i in 0 until n) {
                val p = pos(i)
                val stop = route.stops[i]
                val isEnd = i == 0 || i == n - 1
                val isTransfer = stop.transferFrom != null
                val isCurrent = currentIndex == i
                val lineColor = Color(stop.line.color)
                val passed = currentIndex != null && i < currentIndex

                when {
                    isEnd || isCurrent -> {
                        drawCircle(Color.White, radius = 11f * px, center = p)
                        drawCircle(if (passed && !isCurrent) AppColors.Passed else lineColor, radius = 8.5f * px, center = p)
                    }
                    isTransfer && !stop.station.isBus -> {
                        drawCircle(Color.White, radius = 8f * px, center = p)
                        drawCircle(Color(stop.transferFrom!!.color), radius = 8f * px, center = p, style = Stroke(2.5f * px))
                        drawCircle(lineColor, radius = 4f * px, center = p)
                    }
                    else -> {
                        drawCircle(if (passed) AppColors.Passed else lineColor, radius = 6.5f * px, center = p)
                        drawCircle(Color.White, radius = 3.8f * px, center = p)
                    }
                }

                val name = stop.station.name.let { if (it.length > 6) it.take(5) + ".." else it }
                val layout = measurer.measure(name, if (isEnd || isCurrent || isTransfer) strongLabel else labelStyle)
                val anchor = Offset(p.x + 2f * px, p.y + 14f * px)
                rotate(45f, pivot = anchor) {
                    drawText(layout, topLeft = anchor)
                }
            }

            // 3) 현재 위치의 열차
            if (currentIndex != null && currentIndex in 0 until n) {
                val p = pos(currentIndex)
                val forward = (currentIndex / perRow) % 2 == 0
                val train = measurer.measure("🚃" + if (forward) "▶" else "◀", TextStyle(fontSize = 16.sp, color = Color.White))
                drawText(train, topLeft = Offset(p.x - 14f * px, p.y - 38f * px))
            }
        }
    }
}
