package com.daitday.subwayalarm.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.daitday.subwayalarm.data.Plan
import com.daitday.subwayalarm.data.TimeItem

/**
 * ⏱ 소요시간 보정: 탈것 구간 하나를 고르고, 그 안의 역(정류장)에서 내리는 곳까지 실제 걸리는 분을 넣으면
 * 그 구간 전체 시간을 같은 비율로 맞춤. 예) 2호선 대림→잠실 중 '교대 → 잠실 14분'.
 * 추적 중에는 바꾸지 않음 (추적 중지 후).
 */
@Composable
fun CalibrateDialog(vm: AppViewModel, title: String, plan: Plan, tracking: Boolean, onStopTracking: () -> Unit, onDismiss: () -> Unit) {
    val b = remember(plan) { plan.build(vm.data) }
    val r = b.route
    val rides = b.items.filter { it.kind == TimeItem.Kind.RIDE && it.end > it.start }
    var ride by remember { mutableStateOf(rides.lastOrNull { !it.isBus } ?: rides.firstOrNull()) }
    var from by remember(ride) { mutableIntStateOf(ride?.start ?: 0) }
    val current = ride?.let { vm.rideRestMinutes(b, it, from) } ?: 0
    var minutes by remember(ride, from) { mutableIntStateOf(current.coerceAtLeast(1)) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("⏱ 소요시간 보정 · $title", fontSize = 18.sp) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (tracking) {
                    Text("추적 중에는 바꿀 수 없어요. 추적을 멈춘 뒤 보정해 주세요.", fontSize = 14.sp, color = AppColors.Accent)
                    return@Column
                }
                if (r == null || ride == null) {
                    Text("보정할 탈것 구간이 없어요.", fontSize = 14.sp)
                    return@Column
                }
                Text(
                    "다른 지도 앱이나 실제로 잰 시간을 넣으면, 그 구간 전체 시간을 같은 비율로 맞춰요. 대기 시간은 빼고 '타고 가는 시간'만 넣어 주세요.",
                    fontSize = 13.sp, color = AppColors.TextSecondary,
                )
                if (rides.size > 1) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(rides) { it2 ->
                            FilterChip(selected = ride == it2, onClick = { ride = it2 }, label = { Text(rideName(it2), fontSize = 13.sp) })
                        }
                    }
                }
                val cur = ride!!
                Text("어디서부터? (→ ${r.stops[cur.end].station.name}까지)", fontSize = 13.sp, color = AppColors.TextSecondary)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items((cur.start until cur.end).toList()) { i ->
                        FilterChip(selected = from == i, onClick = { from = i }, label = { Text(r.stops[i].station.name, fontSize = 13.sp) })
                    }
                }
                Text(
                    "${r.stops[from].station.name} → ${r.stops[cur.end].station.name} · ${cur.end - from}${if (cur.isBus) "정거장" else "역"}\n지금 앱 계산 ${current}분",
                    fontSize = 14.sp,
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = { if (minutes > 1) minutes-- }) { Text("−1") }
                    Text("실제 ${minutes}분", fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(110.dp))
                    OutlinedButton(onClick = { minutes++ }) { Text("+1") }
                }
                // 내린 뒤 걷기·환승 등은 따로 더해짐을 알려 줌
                val after = b.items.dropWhile { it !== cur }.drop(1).filter { it.kind != TimeItem.Kind.RIDE && it.kind != TimeItem.Kind.WAIT }
                if (after.isNotEmpty() && b.items.none { it.kind == TimeItem.Kind.RIDE && it.start >= cur.end }) {
                    Text(
                        "※ 내린 뒤 " + after.joinToString(" + ") { "🚶 ${it.label} ${Math.round(b.itemSeconds(it, vm.legMinutes) / 60.0)}분" } + "은 따로 더해져요 (도착 예정·남은 시간에 포함)",
                        fontSize = 13.sp, color = AppColors.TextSecondary,
                    )
                }
                if (minutes != current) {
                    val whole = vm.calibratedRideMinutes(b, cur, from, minutes)
                    Text("→ ${rideName(cur)} 전체 ${vm.rideTotalMinutes(b, cur)}분 → ${whole}분으로 맞춰요", fontSize = 13.sp, color = AppColors.Accent)
                }
                TextButton(onClick = { vm.setLegMinutes(cur.key, null); minutes = vm.rideRestMinutes(b, cur, from) }) {
                    Text("이 구간 기본 추정값으로 되돌리기", fontSize = 13.sp, color = AppColors.TextSecondary)
                }
            }
        },
        confirmButton = {
            when {
                tracking -> TextButton(onClick = { onStopTracking() }) { Text("추적 중지") }
                ride != null && r != null -> TextButton(onClick = { vm.calibrateRide(b, ride!!, from, minutes); onDismiss() }, enabled = minutes != current) { Text("저장") }
                else -> {}
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("닫기") } },
    )
}

private fun rideName(t: TimeItem) = (if (t.isBus) "🚌 " else "🚇 ") + "${t.label} ${t.detail.substringBefore(" ·")}".trim().take(24)
