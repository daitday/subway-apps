package com.daitday.subwayalarm.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.daitday.subwayalarm.data.BuiltPlan
import com.daitday.subwayalarm.data.Journey
import com.daitday.subwayalarm.data.PlanLeg
import com.daitday.subwayalarm.data.TimeItem
import com.daitday.subwayalarm.data.BoardLog
import com.daitday.subwayalarm.data.Predictor
import com.daitday.subwayalarm.data.formatDuration
import java.time.LocalTime

// ======================= 경로 구성 =======================

/** 구간 목록: 걷기/버스/지하철을 순서대로. 눌러서 수정, ↑↓로 순서 변경, ✕로 삭제 */
@Composable
fun PlanLegList(
    vm: AppViewModel,
    editable: Boolean,
    onAddBus: (insertIndex: Int, editLegId: Long?) -> Unit,
) {
    val legs = vm.editingPlan.legs
    var editingWalk by remember { mutableStateOf<PlanLeg.Walk?>(null) }
    var editingWait by remember { mutableStateOf<PlanLeg?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (legs.isEmpty()) {
            Text(
                "아래 버튼으로 집에서 목적지까지 구간을 순서대로 추가하세요.\n예) 🚶 걷기 → 🚌 버스 → 🚇 지하철 → 🚶 걷기",
                color = AppColors.TextSecondary, fontSize = 14.sp, modifier = Modifier.padding(vertical = 8.dp),
            )
        }
        legs.forEachIndexed { i, leg ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .border(BorderStroke(1.dp, AppColors.Button), RoundedCornerShape(16.dp))
                    .clickable(enabled = editable) {
                        when (leg) {
                            is PlanLeg.Walk -> editingWalk = leg
                            is PlanLeg.Subway -> vm.startEditSubway(leg.id)
                            is PlanLeg.Bus -> onAddBus(i, leg.id)
                        }
                    }
                    .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("${i + 1}", color = AppColors.TextSecondary, fontSize = 13.sp, modifier = Modifier.width(18.dp))
                when (leg) {
                    is PlanLeg.Walk -> {
                        Text("🚶", fontSize = 20.sp, modifier = Modifier.width(36.dp))
                        Column(Modifier.weight(1f)) {
                            Text(leg.label.ifBlank { vm.editingPlan.defaultWalkLabel(i) }, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                            Text("걷기 ${leg.minutes}분", fontSize = 13.sp, color = AppColors.TextSecondary)
                        }
                    }
                    is PlanLeg.Subway -> {
                        val st = vm.data.station(leg.from)
                        val r = remember(leg) {
                            val a = vm.data.station(leg.from); val b = vm.data.station(leg.to)
                            if (a != null && b != null) vm.data.findRoute(a, b) else null
                        }
                        val line = r?.stops?.first()?.line ?: st?.let { vm.data.linesOf(it).firstOrNull() }
                        if (line != null) LineBadge(line, 28.dp) else Text("🚇", fontSize = 20.sp)
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text("${leg.from} → ${leg.to}", fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                if (r == null) "경로 없음" else "${r.firstDirection().name} 방향 · ${r.stationCount}역 · 환승 ${r.transfers}회",
                                fontSize = 13.sp, color = AppColors.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            WaitChip(vm, leg, editable) { editingWait = leg }
                        }
                    }
                    is PlanLeg.Bus -> {
                        LineBadge(Journey.busLine(leg.leg), 28.dp)
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text("${leg.leg.board.name} → ${leg.leg.alight.name}", fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text("${leg.leg.stops.size - 1}정류장", fontSize = 13.sp, color = AppColors.TextSecondary)
                            WaitChip(vm, leg, editable) { editingWait = leg }
                        }
                    }
                }
                if (editable) {
                    Column {
                        IconButton(onClick = { vm.moveLeg(leg.id, -1) }, enabled = i > 0, modifier = Modifier.size(30.dp)) {
                            Icon(Icons.Default.KeyboardArrowUp, "위로", tint = if (i > 0) AppColors.TextSecondary else AppColors.Passed)
                        }
                        IconButton(onClick = { vm.moveLeg(leg.id, 1) }, enabled = i < legs.lastIndex, modifier = Modifier.size(30.dp)) {
                            Icon(Icons.Default.KeyboardArrowDown, "아래로", tint = if (i < legs.lastIndex) AppColors.TextSecondary else AppColors.Passed)
                        }
                    }
                    IconButton(onClick = { vm.removeLeg(leg.id) }, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Default.Close, "삭제", tint = AppColors.TextSecondary)
                    }
                }
            }
        }
        if (editable) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AddChip("🚶 걷기", Modifier.weight(1f)) {
                    val id = vm.addWalk()
                    editingWalk = vm.editingPlan.legs.firstOrNull { it.id == id } as? PlanLeg.Walk
                }
                AddChip("🚌 버스", Modifier.weight(1f)) { onAddBus(legs.size, null) }
                AddChip("🚇 지하철", Modifier.weight(1f)) { vm.startAddSubway() }
            }
        }
        vm.built.problems.forEach { Text("⚠ $it", color = Color(0xFFFF8A80), fontSize = 13.sp) }
    }

    editingWait?.let { leg ->
        val key = vm.waitKeyOf(leg)
        if (key != null) WaitDialog(
            isBus = leg is PlanLeg.Bus,
            current = vm.legMinutes[key],
            onSave = { m -> vm.setLegMinutes(key, m); editingWait = null },
            onDismiss = { editingWait = null },
        ) else editingWait = null
    }

    editingWalk?.let { w ->
        WalkDialog(
            initialLabel = w.label,
            initialMinutes = w.minutes,
            onSave = { label, min -> vm.updateWalk(w.id, label, min); editingWalk = null },
            onDismiss = { editingWalk = null },
        )
    }
}

@Composable
private fun AddChip(text: String, modifier: Modifier, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick, modifier = modifier,
        border = BorderStroke(1.dp, AppColors.Outline),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp, vertical = 8.dp),
    ) {
        Text("+ $text", fontSize = 14.sp, color = AppColors.TextPrimary, maxLines = 1)
    }
}

@Composable
internal fun WalkDialog(
    initialLabel: String,
    initialMinutes: Int,
    onSave: (String, Int) -> Unit,
    onDismiss: () -> Unit,
    title: String = "걷기 구간",
    labelHint: String = "이름 (예: 집 → 정류장, 역 → 회사)",
) {
    var label by remember { mutableStateOf(initialLabel) }
    var text by remember { mutableStateOf(initialMinutes.toString()) }
    val minutes = text.toIntOrNull()?.takeIf { it in 0..300 }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = label, onValueChange = { label = it.take(20) },
                    label = { Text(labelHint) }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = { text = ((minutes ?: 0) - 1).coerceAtLeast(0).toString() }) { Text("−") }
                    OutlinedTextField(
                        value = text, onValueChange = { v -> text = v.filter { it.isDigit() }.take(3) },
                        singleLine = true, suffix = { Text("분") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                    )
                    OutlinedButton(onClick = { text = ((minutes ?: 0) + 1).coerceAtMost(300).toString() }) { Text("+") }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(label.trim(), minutes ?: 0) }, enabled = minutes != null) { Text("저장") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("취소") } },
    )
}

// ======================= 시간 계획 =======================

/** 시간 계획 계산 결과 (현황판과 시간 계획 화면이 같은 값을 쓰도록 한 곳에서 계산) */
/** 나서야 할 시각 뒤 이 안의 '나설 수 있는 시각'만 반영 (그보다 멀면 다른 때의 값으로 보고 무시) */
const val READY_WINDOW_MIN = 180

data class TimeCalc(
    val byArrival: Boolean,
    val buffer: Int,
    val boardLearn: BoardLog.Learned?,
    val overrides: Map<String, Int>,
    val total: Int,
    /** 계산상 나서야 할 시각 */
    val startNeed: LocalTime,
    /** 🎯 도착 목표 */
    val arriveGoal: LocalTime,
    /** 나설 수 있는 시각 때문에 늦어지는 분 */
    val readyLate: Int,
    /** 실제로 나설 시각 */
    val start: LocalTime,
    /** 도착 (예상) */
    val arrive: LocalTime,
    /** 첫 탈것 타는 시각과 이름 */
    val boardAt: LocalTime?,
    val firstRide: TimeItem?,
    /** 🛡 지각 방지 조건으로 더 일찍 나서는 분 */
    val guardMin: Int = 0
)

fun timePlanCalc(ctx: android.content.Context, vm: AppViewModel, built: BuiltPlan, now: LocalTime = LocalTime.now()): TimeCalc {
    val byArrival = vm.planByArrival
    val baseMinute = vm.planMinute
    val buffer = if (byArrival) vm.bufferMinutes else 0
    // 🤖 요일별 보정: 오늘 시각이 이미 지났으면 내일 요일 기준
    val firstGuess = if (byArrival) LocalTime.of(0, 0).plusMinutes(baseMinute.coerceAtLeast(0).toLong())
        .minusSeconds(built.totalSeconds(vm.legMinutes).toLong()).minusMinutes(buffer.toLong()) else null
    val planDay = if (firstGuess != null && now.isAfter(firstGuess)) java.time.LocalDate.now().plusDays(1) else java.time.LocalDate.now()
    val rawOverrides = vm.effectiveLegs(planDay)
    val start0: LocalTime = if (byArrival) {
        LocalTime.of(0, 0).plusMinutes(baseMinute.coerceAtLeast(0).toLong())
            .minusSeconds(built.totalSeconds(rawOverrides).toLong()).minusMinutes(buffer.toLong())
    } else if (baseMinute < 0) now else LocalTime.of(0, 0).plusMinutes(baseMinute.toLong())
    // 첫 수단이 버스면: 최근 3일 실제 탑승 기록으로 '평소 타는 버스'에 맞춤 (첫날은 기준표대로)
    val firstRideItem = built.items.firstOrNull { it.kind == TimeItem.Kind.RIDE }
    val preItems = if (firstRideItem == null) emptyList() else built.items.takeWhile { it !== firstRideItem }
    val boardLearn: BoardLog.Learned? = if (byArrival && firstRideItem?.isBus == true) {
        val boardAt0 = start0.plusSeconds(preItems.sumOf { built.itemSeconds(it, rawOverrides) }.toLong())
        val day = if (now.isAfter(start0)) java.time.LocalDate.now().plusDays(1) else java.time.LocalDate.now()
        BoardLog.learn(ctx, firstRideItem.key, BoardLog.isWeekend(day), boardAt0.hour * 60 + boardAt0.minute)
    } else null
    val learnedBoard = boardLearn?.minute?.takeIf { it >= 0 }
    val firstWaitItem = preItems.lastOrNull { it.kind == TimeItem.Kind.WAIT }
    val overrides = if (learnedBoard != null && firstWaitItem != null) rawOverrides + (firstWaitItem.key to BoardLog.MARGIN_MIN) else rawOverrides
    val total = built.totalSeconds(overrides)
    val startNeed: LocalTime = if (learnedBoard != null) {
        LocalTime.of(learnedBoard / 60, learnedBoard % 60).minusSeconds(preItems.sumOf { built.itemSeconds(it, overrides) }.toLong())
    } else start0
    val arriveGoal = startNeed.plusSeconds(total.toLong())
    // 🛡 지각 방지 조건: 늦었던 날 AI가 붙인 만큼 더 일찍 나섬 (목표 도착 시각은 그대로)
    val guardMin = if (byArrival) vm.guardMin(planDay) else 0
    val startGuard = startNeed.minusMinutes(guardMin.toLong())
    val readyLate: Int = if (byArrival && vm.planReady >= 0) {
        var d = vm.planReady + vm.planReadyDelay - (startGuard.hour * 60 + startGuard.minute)
        if (d > 720) d -= 1440
        if (d < -720) d += 1440
        // 나서야 할 시각 뒤 3시간 안의 값만 '나설 수 있는 시각'으로 인정 (아침 경로에 남은 퇴근 18:30 같은 값은 무시)
        if (d > READY_WINDOW_MIN) 0 else d.coerceAtLeast(0)
    } else 0
    val start: LocalTime = startGuard.plusMinutes(readyLate.toLong())
    val arrive = start.plusSeconds(total.toLong())
    val boardAt = firstRideItem?.let { r -> start.plusSeconds(built.items.takeWhile { it !== r }.sumOf { built.itemSeconds(it, overrides) }.toLong()) }
    return TimeCalc(byArrival, buffer, boardLearn, overrides, total, startNeed, arriveGoal, readyLate, start, arrive, boardAt, firstRideItem, guardMin)
}

/**
 * 출발 시각 기준 → 도착 예정, 또는 도착 목표 → 나가야 할 시각.
 * 단계마다 시각을 보여주고, 눌러서 내 기록(분)을 입력합니다.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimePlanner(vm: AppViewModel, built: BuiltPlan) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val now = LocalTime.now()
    val calc = timePlanCalc(ctx, vm, built, now)
    val byArrival = calc.byArrival
    val baseMinute = vm.planMinute
    val buffer = calc.buffer
    val boardLearn = calc.boardLearn
    val overrides = calc.overrides
    val total = calc.total
    val startNeed = calc.startNeed
    val arriveGoal = calc.arriveGoal
    val readyLate = calc.readyLate
    val start = calc.start
    val arrive = calc.arrive
    var picking by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<TimeItem?>(null) }
    var editingWalkId by remember { mutableStateOf<Long?>(null) }
    var editingRoutine by remember { mutableStateOf<com.daitday.subwayalarm.data.RoutineItem?>(null) }
    var addingRoutine by remember { mutableStateOf(false) }
    var pickingSound by remember { mutableStateOf(false) }

    Column(
        Modifier
            .fillMaxWidth()
            .background(AppColors.Card, RoundedCornerShape(28.dp))
            .padding(horizontal = 18.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("⏰ 시간 계획", fontSize = 20.sp, fontWeight = FontWeight.Bold)
        vm.departHabit().first.takeIf { it > 0 }?.let { h ->
            Text("🚪 출발 습관 보정: 기상·나서기 알람이 ${h}분 먼저 울려요 (나설 시각 ${hhmm(calc.start)} 그대로)", fontSize = 13.sp, color = Color(0xFF7FD6E8))
        }
        if (calc.guardMin > 0) Text(
            "🛡 지각 방지 조건 +${calc.guardMin}분 → 나설 시각을 그만큼 당겼어요 (경로 카드에서 확인·해제)",
            fontSize = 13.sp, color = Color(0xFFFFC947),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !byArrival, onClick = { vm.setPlanMode(false) }, label = { Text("나서는 시각 기준") })
            FilterChip(selected = byArrival, onClick = { vm.setPlanMode(true) }, label = { Text("약속 시각 기준") })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = { picking = true }) {
                Text(
                    if (byArrival) "📍 약속 ${hhmm(LocalTime.of(0, 0).plusMinutes(baseMinute.coerceAtLeast(0).toLong()))}"
                    else if (baseMinute < 0) "출발: 지금 (${hhmm(now)})" else "출발 ${hhmm(start)}",
                    fontSize = 16.sp,
                )
            }
            if (!byArrival && baseMinute >= 0) {
                TextButton(onClick = { vm.setPlanTime(-1) }) { Text("지금") }
            }
        }

        // 결과 한 줄
        Column(
            Modifier
                .fillMaxWidth()
                .background(AppColors.Accent.copy(alpha = 0.25f), RoundedCornerShape(16.dp))
                .padding(14.dp),
        ) {
            if (byArrival) {
                val prep = vm.effectivePrepMinutes
                // 핵심: 첫 수단을 몇 시에 타야 하는지
                val firstRide = built.items.firstOrNull { it.kind == TimeItem.Kind.RIDE }
                if (firstRide != null) {
                    val boardAt = start.plusSeconds(
                        built.items.takeWhile { it !== firstRide }.sumOf { built.itemSeconds(it, overrides) }.toLong()
                    )
                    Text(
                        "${if (firstRide.isBus) "🚌" else "🚇"} ${hhmm(boardAt)}에 ${firstRide.label} 타기",
                        fontSize = 20.sp, fontWeight = FontWeight.Bold,
                    )
                    Text("${firstRide.detail.substringBefore(" →")}에서", fontSize = 13.sp, color = AppColors.TextSecondary)
                    if (firstRide.isBus && boardLearn != null) BoardSourceNote(boardLearn)
                }
                if (readyLate > 0) {
                    Text(
                        "🚪 ${hhmm(start)}에 나서요 (${hhmm(LocalTime.of(vm.planReady / 60, vm.planReady % 60))}" +
                            (if (vm.planReadyDelay > 0) " +${vm.planReadyDelay}분" else "") + "부터 가능)",
                        fontSize = 17.sp, fontWeight = FontWeight.Bold,
                    )
                    Text("원래는 ${hhmm(startNeed)}까지 나서야 해요", fontSize = 13.sp, color = AppColors.TextSecondary)
                } else Text("🚪 ${hhmm(start)}까지 나서야 해요", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                if (prep > 0) Text("⏰ ${hhmm(start.minusMinutes(prep.toLong()))}에 일어나기 (준비 ${prep}분)", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                val left = java.time.Duration.between(now, start).toMinutes()
                val place = com.daitday.subwayalarm.data.Place.of(vm.planPlace)
                if (readyLate > 0) {
                    // 약속 = 목표의 기준. 나설 수 있는 시각 때문에 여유를 다 못 지키면 '허용되는 만큼만' 여유를 두고 목표를 맞춤
                    val spare = buffer - readyLate
                    val appt = hhmm(arriveGoal.plusMinutes(buffer.toLong()))
                    Text(
                        if (spare >= 0) "🎯 ${hhmm(arrive)} 도착 목표 (약속 $appt · 여유 ${buffer}분 중 ${spare}분만 가능)"
                        else "🚨 가장 빨라도 ${hhmm(arrive)} 도착 · 약속 $appt 에 ${-spare}분 늦어요",
                        fontSize = 15.sp, fontWeight = FontWeight.Bold, color = if (spare >= 0) Color(0xFFFFB74D) else Color(0xFFFF8A80),
                    )
                    Text(
                        "${hhmm(start)}보다 일찍 나설 수 없어서 더 당길 수 없어요 · 그 안에서 가장 빨리 도착하게 맞췄어요",
                        fontSize = 13.sp, color = AppColors.TextSecondary,
                    )
                } else Text(
                    "🎯 ${hhmm(arrive)} 도착 목표" + (if (buffer > 0) " (약속 ${buffer}분 전" + (place?.let { " · ${it.emoji} ${it.name}" } ?: "") + ")" else ""),
                    fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color(0xFF8BD17C),
                )
                Text(
                    "총 ${formatDuration(total)}" + if (left in 0..720) " · 지금부터 ${left}분 뒤 출발" else "",
                    fontSize = 13.sp, color = AppColors.TextSecondary,
                )
            } else {
                Text("🏁 ${hhmm(arrive)} 도착 예정", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text("🚪 ${hhmm(start)} 출발 · 총 ${formatDuration(total)}", fontSize = 14.sp, color = AppColors.TextSecondary)
            }
        }

        // 언제부터 나설 수 있는지 (퇴근·수업 끝): 나서야 할 시각보다 늦으면 경고와 해결책
        if (byArrival) ReadySection(vm, startNeed, arriveGoal, buffer)
        // 🤖 AI 예측: 이 경로·요일·날씨면 오늘 몇 분 일찍 나서야 하는지
        if (byArrival && vm.favoriteForCurrent() != null) AiSection(vm, start, now)

        // 아침 준비 (약속 시각 기준일 때) — 경로마다 따로: 퇴근길엔 없음
        if (byArrival && vm.effectiveRoutine.isEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("⏰ 이 경로는 아침 준비 없음 (기상 계산 안 함)", fontSize = 13.sp, color = AppColors.TextSecondary, modifier = Modifier.weight(1f))
                TextButton(onClick = { vm.useDefaultPrep() }) { Text("+ 아침 준비", color = AppColors.Accent) }
            }
        }
        if (byArrival && vm.effectiveRoutine.isNotEmpty()) {
            var rt = start.minusMinutes(vm.effectivePrepMinutes.toLong())
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(hhmm(rt), fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(50.dp))
                Text("⏰ 기상 (이 경로 전용)", fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(onClick = { vm.clearRoutePrep() }) { Text("준비 없음", color = AppColors.TextSecondary, fontSize = 12.sp) }
            }
            vm.effectiveRoutine.forEach { item ->
                Row(
                    Modifier.fillMaxWidth().clickable { editingRoutine = item }.padding(vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(hhmm(rt), fontSize = 14.sp, color = AppColors.TextSecondary, modifier = Modifier.width(50.dp))
                    Text(item.emoji, fontSize = 15.sp, modifier = Modifier.width(30.dp))
                    Text(item.label, fontSize = 14.sp, modifier = Modifier.weight(1f))
                    Text("${item.minutes}분", fontSize = 14.sp, color = Color(0xFFFFC947), fontWeight = FontWeight.Bold)
                }
                rt = rt.plusMinutes(item.minutes.toLong())
            }
        }

        // 단계별 시각
        var t = start
        built.items.forEach { item ->
            val sec = built.itemSeconds(item, overrides)
            val custom = item.kind != TimeItem.Kind.WALK && overrides[item.key] != null
            val isRide = item.kind == TimeItem.Kind.RIDE
            val icon = when (item.kind) {
                TimeItem.Kind.WALK, TimeItem.Kind.TRANSFER -> "🚶"
                TimeItem.Kind.WAIT -> "⏳"
                TimeItem.Kind.RIDE -> if (item.isBus) "🚌" else "🚇"
            }
            val clock = hhmm(t)
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable {
                        if (item.kind == TimeItem.Kind.WALK) editingWalkId = item.walkLegId else editing = item
                    }
                    .padding(vertical = if (isRide) 6.dp else 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(clock, fontSize = 14.sp, color = AppColors.TextSecondary, modifier = Modifier.width(50.dp))
                Text(icon, fontSize = if (isRide) 18.sp else 15.sp, modifier = Modifier.width(30.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        item.label, fontSize = if (isRide) 15.sp else 14.sp,
                        fontWeight = if (isRide) FontWeight.Bold else FontWeight.Normal,
                        color = if (isRide || item.kind == TimeItem.Kind.WALK) AppColors.TextPrimary else AppColors.TextSecondary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    if (isRide) Text(item.detail, fontSize = 12.sp, color = AppColors.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text(
                    if (custom || item.kind == TimeItem.Kind.WALK) "${sec / 60}분" else formatDuration(sec),
                    fontSize = if (isRide) 16.sp else 14.sp,
                    fontWeight = if (isRide || custom) FontWeight.Bold else FontWeight.Normal,
                    color = when {
                        custom || item.kind == TimeItem.Kind.WALK -> Color(0xFFFFC947)
                        isRide -> AppColors.TextPrimary
                        else -> AppColors.TextSecondary
                    },
                )
            }
            t = t.plusSeconds(sec.toLong())
        }
        HorizontalDivider(color = AppColors.Outline.copy(alpha = 0.4f))
        Row {
            Text(hhmm(arrive), fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(50.dp))
            Text(if (byArrival && readyLate == 0) "🎯 도착 목표" else "🏁 도착", fontSize = 15.sp, fontWeight = FontWeight.Bold)
        }
        if (byArrival) {
            Row {
                Text(hhmm(arriveGoal.plusMinutes(buffer.toLong())), fontSize = 14.sp, color = AppColors.TextSecondary, modifier = Modifier.width(50.dp))
                Text("📍 약속 시각 (${buffer}분 일찍 도착)", fontSize = 14.sp, color = AppColors.TextSecondary)
            }
            PlaceSection(vm, buffer)

            // 알람·아침 준비·여유 시간은 전용 '알람' 화면에서 설정
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
                    .background(AppColors.Accent.copy(alpha = 0.18f), RoundedCornerShape(14.dp))
                    .clickable { vm.screen = if (vm.favoriteForCurrent() != null && vm.routeAlarms().isEmpty()) Screen.AlarmEdit(null) else Screen.Alarm }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("⏰ 이 경로 전용 알람", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Text(vm.alarmSummary(), fontSize = 12.sp, color = AppColors.TextSecondary)
                }
                Text("설정 ▸", fontSize = 14.sp, color = AppColors.Lavender)
            }
        }
        Text("노란 숫자 = 내가 입력한 시간 · 나머지는 추정 (눌러서 입력)", fontSize = 11.sp, color = AppColors.TextSecondary)
    }

    if (picking) {
        val init = when {
            byArrival -> LocalTime.of(0, 0).plusMinutes(baseMinute.coerceAtLeast(0).toLong())
            baseMinute < 0 -> now
            else -> start
        }
        val state = rememberTimePickerState(initialHour = init.hour, initialMinute = init.minute, is24Hour = false)
        AlertDialog(
            onDismissRequest = { picking = false },
            title = { Text(if (byArrival) "도착 목표 시각" else "나서는 시각") },
            text = { TimePicker(state = state) },
            confirmButton = {
                TextButton(onClick = { vm.setPlanTime(state.hour * 60 + state.minute); picking = false }) { Text("확인") }
            },
            dismissButton = { TextButton(onClick = { picking = false }) { Text("취소") } },
        )
    }

    editingRoutine?.let { item ->
        WalkDialog(
            initialLabel = item.label, initialMinutes = item.minutes,
            title = "${item.emoji} 준비 항목", labelHint = "이름 (예: 씻기)",
            onSave = { label, min -> vm.updateRoutine(item.id, label.ifBlank { item.label }, min); editingRoutine = null },
            onDismiss = { editingRoutine = null },
        )
    }
    if (pickingSound) {
        WakeSoundDialog(
            currentKey = vm.wakeSound, currentName = vm.wakeSoundName,
            onSave = { k, n -> vm.setWakeSound(k, n); pickingSound = false },
            onDismiss = { pickingSound = false },
        )
    }
    if (addingRoutine) {
        RoutineAddDialog(
            onAdd = { emoji, label, min -> vm.addRoutine(emoji, label, min); addingRoutine = false },
            onDismiss = { addingRoutine = false },
        )
    }
    editing?.let { item ->
        LegTimeDialog(
            title = item.label,
            subtitle = item.detail,
            estimateMinutes = (item.estimateSec + 59) / 60,
            current = overrides[item.key],
            onSave = { vm.setLegMinutes(item.key, it); editing = null },
            onDismiss = { editing = null },
        )
    }
    editingWalkId?.let { id ->
        val w = vm.editingPlan.legs.firstOrNull { it.id == id } as? PlanLeg.Walk
        if (w != null) WalkDialog(
            initialLabel = w.label, initialMinutes = w.minutes,
            onSave = { label, min -> vm.updateWalk(id, label, min); editingWalkId = null },
            onDismiss = { editingWalkId = null },
        )
    }
}

private fun hhmm(t: LocalTime): String = "%02d:%02d".format(t.hour, t.minute)

/** 준비 항목 추가: 예시를 누르거나 직접 입력 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun RoutineAddDialog(onAdd: (String, String, Int) -> Unit, onDismiss: () -> Unit) {
    var emoji by remember { mutableStateOf("•") }
    var label by remember { mutableStateOf("") }
    var text by remember { mutableStateOf("10") }
    val minutes = text.toIntOrNull()?.takeIf { it in 1..240 }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("준비 항목 추가") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    com.daitday.subwayalarm.data.RoutineItem.presets.forEach { (e, l) ->
                        FilterChip(selected = label == l, onClick = { emoji = e; label = l }, label = { Text("$e $l") })
                    }
                }
                OutlinedTextField(
                    value = label, onValueChange = { label = it.take(15) },
                    label = { Text("이름") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = text, onValueChange = { v -> text = v.filter { it.isDigit() }.take(3) },
                    label = { Text("시간") }, singleLine = true, suffix = { Text("분") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onAdd(emoji, label.trim(), minutes ?: 10) }, enabled = label.isNotBlank() && minutes != null) { Text("추가") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("취소") } },
    )
}

/** 버스 탈 시각이 어디서 나왔는지: 최근 탑승 기록 / 기준표(기록 쌓는 중) */
@Composable
internal fun BoardSourceNote(l: BoardLog.Learned) {
    val text = when {
        l.minute >= 0 && l.count >= 3 -> "📊 최근 3일 실제 탑승 기록 기준 (평소 %02d:%02d 버스)".format(l.minute / 60, l.minute % 60)
        l.minute >= 0 -> "📊 탑승 기록 ${l.count}일 기준 (평소 %02d:%02d 버스 · 3일까지 쌓는 중)".format(l.minute / 60, l.minute % 60)
        l.minute == -2 -> "⚠ 기록된 버스로는 약속에 빠듯해서 기준표로 계산했어요"
        else -> "📋 기준표 기준 · 탑승 기록 쌓는 중 (${l.samples.coerceAtMost(3)}/3) · 추적을 켜고 다니면 실제 버스 시각을 배워요"
    }
    Text(text, fontSize = 13.sp, color = if (l.minute >= 0) AppColors.Accent else AppColors.TextSecondary)
}


/** 탈것 구간 아래 '⏱ 대기 3분' — 눌러서 기다리는 시간을 바로 고름 */
@Composable
private fun WaitChip(vm: AppViewModel, leg: PlanLeg, editable: Boolean, onClick: () -> Unit) {
    val key = vm.waitKeyOf(leg) ?: return
    val set = vm.legMinutes[key]
    val def = if (leg is PlanLeg.Bus) 5 else 3
    Text(
        "⏱ 대기 ${set ?: def}분" + (if (set == null) " (추정)" else "") + if (editable) " ▸" else "",
        fontSize = 13.sp, fontWeight = FontWeight.Bold,
        color = if (set != null) AppColors.Accent else AppColors.Lavender,
        modifier = Modifier
            .padding(top = 2.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(enabled = editable, onClick = onClick)
            .padding(vertical = 2.dp, horizontal = 2.dp),
    )
}

/** 대기 시간 고르기: 자주 쓰는 분을 바로 누름 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun WaitDialog(isBus: Boolean, current: Int?, onSave: (Int?) -> Unit, onDismiss: () -> Unit) {
    val def = if (isBus) 5 else 3
    var text by remember { mutableStateOf((current ?: def).toString()) }
    val minutes = text.toIntOrNull()?.takeIf { it in 0..60 }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isBus) "🚌 버스 기다리는 시간" else "🚇 지하철 기다리는 시간") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (isBus) "정류장에 도착해서 버스를 탈 때까지 보통 몇 분 기다리나요? (배차 간격의 절반쯤이 평균이에요)"
                    else "승강장에 내려가서 열차를 탈 때까지 몇 분 잡을까요? (출근 시간대 보통 2~5분, 배차가 긴 노선은 더)",
                    fontSize = 13.sp, color = AppColors.TextSecondary,
                )
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(0, 1, 2, 3, 5, 7, 10, 15).forEach { m ->
                        FilterChip(selected = minutes == m, onClick = { text = m.toString() }, label = { Text(if (m == 0) "바로" else "${m}분") })
                    }
                }
                OutlinedTextField(
                    value = text, onValueChange = { v -> text = v.filter { it.isDigit() }.take(2) },
                    label = { Text("직접 입력") }, singleLine = true, suffix = { Text("분") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = { TextButton(onClick = { onSave(minutes) }, enabled = minutes != null) { Text("확인") } },
        dismissButton = {
            Row {
                if (current != null) TextButton(onClick = { onSave(null) }) { Text("추정값(${def}분)") }
                TextButton(onClick = onDismiss) { Text("취소") }
            }
        },
    )
}


/**
 * 📍 어디 가세요? 장소 종류를 고르면 '약속 몇 분 전 도착'을 권하고(장소 권장 + 경로 지연 대비),
 * 도착 목표를 앞당겨 나서야 할 시각·기상 알람까지 모두 당겨요.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun PlaceSection(vm: AppViewModel, buffer: Int) {
    val place = com.daitday.subwayalarm.data.Place.of(vm.planPlace)
    Text("📍 어디 가세요? (지각하면 안 되는 정도에 맞춰 일찍 도착)", fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
    androidx.compose.foundation.layout.FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        com.daitday.subwayalarm.data.Place.types.forEach { t ->
            FilterChip(selected = vm.planPlace == t.key, onClick = { vm.setPlace(t.key) }, label = { Text("${t.emoji} ${t.name}") })
        }
    }
    if (place != null) {
        val risk = com.daitday.subwayalarm.data.Place.delayRisk(vm.plan)
        val rec = place.early + risk
        Column(
            Modifier.fillMaxWidth().background(AppColors.Background, RoundedCornerShape(14.dp)).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text("${place.emoji} ${place.name} · 약속 ${place.early}분 전 도착 권장", fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Text(place.why, fontSize = 13.sp, color = AppColors.TextSecondary)
            if (risk > 0) Text(
                "🚦 이 경로는 ${com.daitday.subwayalarm.data.Place.riskText(vm.plan)}이 있어 놓치거나 막힐 때를 대비해 ${risk}분 더 → 권장 ${rec}분",
                fontSize = 13.sp, color = AppColors.TextSecondary,
            )
            if (buffer != rec) TextButton(onClick = { vm.setBuffer(rec) }) { Text("권장 ${rec}분으로 맞추기", color = AppColors.Accent) }
            else Text("✅ 권장대로 맞춰져 있어요 · 기상·출발 알람도 이 기준", fontSize = 13.sp, color = Color(0xFF8BD17C))
        }
    }
    // 직접 조절
    Text("🛟 약속보다 몇 분 일찍 도착할까요?", fontSize = 14.sp, color = AppColors.TextSecondary, modifier = Modifier.padding(top = 4.dp))
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        (listOf(0, 5, 10, 15, 20, 30) + listOfNotNull(vm.recommendedBuffer, buffer)).distinct().sorted().forEach { m ->
            FilterChip(
                selected = buffer == m, onClick = { vm.setBuffer(m) },
                label = { Text((if (m == 0) "딱 맞게" else "${m}분") + if (m == vm.recommendedBuffer) " (권장)" else "") },
            )
        }
    }
}


/**
 * 🏢 언제부터 나설 수 있어요? (퇴근·수업이 끝나는 시각)
 * 계산상 '나서야 할 시각'이 그보다 이르면, 실제로 나서게 될 시각(+보통 늦어지는 분)으로 다시 계산해
 * 도착 목표·약속에 얼마나 늦는지 보여주고, 약속 미루기 같은 해결책을 줘요.
 * 실제로 추적을 시작한 시각을 기록해 '보통 몇 시에 나서는지'도 알려줘요.
 */
@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun ReadySection(vm: AppViewModel, start: LocalTime, arrive: LocalTime, buffer: Int) {
    var pickingReady by remember { mutableStateOf(false) }
    val ready = vm.planReady
    fun hm(m: Int) = "%02d:%02d".format(Math.floorMod(m, 1440) / 60, Math.floorMod(m, 1440) % 60)
    val needMin = start.hour * 60 + start.minute

    Column(
        Modifier.fillMaxWidth().background(AppColors.Background, RoundedCornerShape(14.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("🏢 언제부터 나설 수 있어요?", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Text("퇴근·수업이 끝나는 시각 (집에서 나설 땐 비워 두세요)", fontSize = 12.sp, color = AppColors.TextSecondary)
            }
            OutlinedButton(onClick = { pickingReady = true }) { Text(if (ready >= 0) hm(ready) else "정하기") }
            if (ready >= 0) TextButton(onClick = { vm.setReady(-1) }) { Text("없음", color = AppColors.TextSecondary) }
        }
        // 실제 출발 기록
        val leaves = vm.routeLeaves()
        val usual = vm.usualLeave()
        if (usual != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "📊 실제로 나선 시각: ${leaves.takeLast(5).joinToString(" · ") { hm(it) }} → 보통 ${hm(usual)}",
                    fontSize = 12.sp, color = AppColors.TextSecondary, modifier = Modifier.weight(1f),
                )
                if (ready >= 0 && ready + vm.planReadyDelay != usual) TextButton(onClick = { vm.setReadyDelay(Math.floorMod(usual - ready, 1440).coerceAtMost(60)) }) {
                    Text("반영", color = AppColors.Accent)
                }
                else if (ready < 0) TextButton(onClick = { vm.setReady(usual) }) { Text("이 시각으로", color = AppColors.Accent) }
            }
        } else if (leaves.isNotEmpty()) {
            Text("📊 실제 출발 기록 ${leaves.size}/3번 · 3번 모이면 보통 몇 시에 나서는지 알려줘요", fontSize = 12.sp, color = AppColors.TextSecondary)
        }
        if (ready >= 0) {
            Text("보통 몇 분 늦게 나서게 돼요? (정리·인사·엘리베이터)", fontSize = 12.sp, color = AppColors.TextSecondary)
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(0, 5, 10, 15, 20, 30).forEach { m ->
                    FilterChip(selected = vm.planReadyDelay == m, onClick = { vm.setReadyDelay(m) }, label = { Text(if (m == 0) "정시" else "+${m}분") })
                }
            }
            val real = ready + vm.planReadyDelay
            var late = real - needMin
            if (late > 720) late -= 1440
            if (late < -720) late += 1440
            val goal = arrive.hour * 60 + arrive.minute
            if (late <= 0) {
                Text(
                    "✅ ${hm(real)}에 나서도 🎯 ${hm(goal)} 도착 목표에 맞아요" + (if (late < 0) " · ${-late}분 여유 (${hm(needMin)}까지만 나서면 돼요)" else ""),
                    fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color(0xFF8BD17C),
                )
            } else {
                val arriveReal = goal + late
                val appt = goal + buffer
                val over = arriveReal - appt
                Text(
                    "⚠ ${hm(needMin)}에 나서야 하는데 ${hm(ready)}" + (if (vm.planReadyDelay > 0) "+${vm.planReadyDelay}분" else "") +
                        " → 실제로는 ${hm(real)}에 나서게 돼요 → ${hm(arriveReal)} 도착 (🎯 목표보다 ${late}분 늦음)",
                    fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color(0xFFFFB74D),
                )
                if (over <= 0) {
                    Text("약속 ${hm(appt)}에는 ${-over}분 전에 도착해요. 일찍 도착할 여유를 그만큼 쓰는 거예요. 출발 알림은 ${hm(real)}에 울려요.",
                        fontSize = 12.sp, color = AppColors.TextSecondary)
                } else {
                    Text("🚨 이대로면 약속 ${hm(appt)}에 ${over}분 늦어요", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color(0xFFFF8A80))
                    Text("해결 방법: ① 약속을 미루고 미리 알리기 ② 더 빠른 경로(환승 줄이기·택시 구간)로 바꾸기 ③ 일찍 나설 수 있게 조정하기",
                        fontSize = 12.sp, color = AppColors.TextSecondary)
                    val suggested = ((appt + over + 4) / 5) * 5   // 5분 단위로 올림
                    TextButton(onClick = { vm.moveAppointment(suggested) }) { Text("📍 약속을 ${hm(suggested)}로 미루기", color = AppColors.Accent) }
                }
            }
        }
    }

    if (pickingReady) {
        val init = if (ready >= 0) ready else 18 * 60
        val state = rememberTimePickerState(initialHour = init / 60, initialMinute = init % 60, is24Hour = false)
        AlertDialog(
            onDismissRequest = { pickingReady = false },
            title = { Text("언제부터 나설 수 있어요?") },
            text = { TimePicker(state = state) },
            confirmButton = { TextButton(onClick = { vm.setReady(state.hour * 60 + state.minute); pickingReady = false }) { Text("확인") } },
            dismissButton = { TextButton(onClick = { pickingReady = false }) { Text("취소") } },
        )
    }
}


/** 🤖 AI 예측 카드: 지난 이동 기록(도착 목표 대비)·요일·날씨로 오늘 앞당길 분을 예측 */
@Composable
private fun AiSection(vm: AppViewModel, start: LocalTime, now: LocalTime) {
    val day = if (now.isAfter(start)) java.time.LocalDate.now().plusDays(1) else java.time.LocalDate.now()
    val dayWord = if (day == java.time.LocalDate.now()) "오늘" else "내일"
    val p = vm.routePrediction(day)
    val trips = vm.routeTrips().size
    Column(
        Modifier.fillMaxWidth().background(Color(0xFF2A2446), RoundedCornerShape(14.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("🤖 AI 예측", fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            androidx.compose.material3.Switch(checked = vm.aiPredict, onCheckedChange = { vm.changeAiPredict(it) })
        }
        when {
            p == null -> Text(
                "학습 중 ${trips.coerceAtMost(Predictor.MIN_TRIPS)}/${Predictor.MIN_TRIPS} · 이 경로로 추적해서 도착할 때마다 🎯 목표보다 몇 분 늦었는지 배워요. 3번부터 요일·날씨까지 보고 $dayWord 몇 분 일찍 나서야 하는지 예측해요.",
                fontSize = 13.sp, color = AppColors.TextSecondary,
            )
            p.minutes > 0 -> {
                Text(
                    "$dayWord 평소보다 ${p.minutes}분 일찍 나서세요 → 🚪 ${hhmm(start.minusMinutes(p.minutes.toLong()))}",
                    fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Color(0xFFFFC947),
                )
                p.reasons.forEach { Text("· $it", fontSize = 13.sp, color = AppColors.TextSecondary) }
                Text(
                    if (vm.aiPredict) "기상·출발 알람도 ${p.minutes}분 앞당겨 뒀어요" else "켜면 기상·출발 알람을 ${p.minutes}분 앞당겨요",
                    fontSize = 12.sp, color = AppColors.Lavender,
                )
            }
            else -> {
                Text("$dayWord 계획대로 나서도 늦지 않을 것 같아요 ✅", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color(0xFF8BD17C))
                p.reasons.forEach { Text("· $it", fontSize = 13.sp, color = AppColors.TextSecondary) }
            }
        }
        Text("휴대폰 안에서만 학습해요 (기록 ${trips}번, 최근 90일)", fontSize = 11.sp, color = AppColors.TextSecondary)
    }
}


/** 🛡 이 경로에 AI가 붙인 지각 방지 조건 (경로 카드) */
@Composable
fun GuardList(vm: AppViewModel) {
    val list = vm.guards()
    val (habit, hist) = vm.departHabit()
    if (hist.isNotEmpty()) {
        val recent = hist.takeLast(5)
        Column(
            Modifier.fillMaxWidth().background(Color(0xFF1E2A2E), RoundedCornerShape(14.dp)).padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (habit > 0) "🚪 출발 습관: 평소 ${habit}분 늦게 나서요 → 알람 ${habit}분 먼저" else "🚪 출발 습관: 제때 나서고 있어요 👍",
                    fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color(0xFF7FD6E8), modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { vm.resetHabit() }) { Text("초기화", fontSize = 12.sp) }
            }
            Text(
                "최근 나선 기록: " + recent.joinToString("  ") { e ->
                    val d = java.time.LocalDate.ofEpochDay(e.day)
                    "${d.monthValue}/${d.dayOfMonth} " + (if (e.leaveDelay > 0) "+${e.leaveDelay}분" else if (e.leaveDelay < 0) "${e.leaveDelay}분" else "정시") +
                        (e.wakeLate?.takeIf { it > 0 }?.let { "(기상+$it)" } ?: "")
                },
                fontSize = 12.sp, color = AppColors.TextSecondary,
            )
            Text("나설 시각은 그대로, 알람만 먼저 울려서 제때 나서게 해요. 제때 나서는 날이 이어지면 저절로 줄어요.", fontSize = 12.sp, color = AppColors.TextSecondary)
        }
    }
    if (list.isEmpty()) return
    Column(
        Modifier.fillMaxWidth().background(Color(0xFF2E2A1E), RoundedCornerShape(14.dp)).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text("🛡 AI가 추가한 조건 · 늦었던 날을 분석해서 더 일찍 나서게 해요", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color(0xFFFFC947))
        list.forEach { g ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("+${g.minutes}분 · ${g.scopeText()} · ${g.cause}", fontSize = 14.sp, color = AppColors.TextPrimary)
                    Text(g.why + " · 여유 있게 도착하는 날이 이어지면 스스로 줄여요", fontSize = 12.sp, color = AppColors.TextSecondary)
                }
                TextButton(onClick = { vm.removeGuard(g.id) }) { Text("해제", fontSize = 13.sp) }
            }
        }
    }
}
