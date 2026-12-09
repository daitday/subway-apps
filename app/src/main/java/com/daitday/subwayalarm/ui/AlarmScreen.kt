package com.daitday.subwayalarm.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.daitday.subwayalarm.data.RoutineItem
import com.daitday.subwayalarm.data.formatDuration
import com.daitday.subwayalarm.tracking.WakeSound
import java.time.LocalTime

/**
 * 알람 화면: 약속 시각 하나만 정하면 기상·준비·출발 시각이 계산되고, 알람을 켜고 끕니다.
 * 기상 알람과 출발 알림은 따로 켤 수 있어요.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlarmScreen(vm: AppViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val total = vm.built.totalSeconds(vm.legMinutes)
    val targetMin = if (vm.planByArrival && vm.planMinute >= 0) vm.planMinute else 9 * 60
    val target = LocalTime.of(0, 0).plusMinutes(targetMin.toLong())
    val leave = target.minusSeconds(total.toLong()).minusMinutes(vm.bufferMinutes.toLong())
    val wake = leave.minusMinutes(vm.routineMinutes.toLong())
    var pickingTime by remember { mutableStateOf(false) }
    var pickingSound by remember { mutableStateOf(false) }
    var editingRoutine by remember { mutableStateOf<RoutineItem?>(null) }
    var addingRoutine by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "뒤로") }
            Text("⏰ 알람", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // ---- 한눈에 보기 ----
            Section {
                Text("📍 약속(도착) 시각", fontSize = 14.sp, color = AppColors.TextSecondary)
                OutlinedButton(onClick = { pickingTime = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(hhmm(target), fontSize = 28.sp, fontWeight = FontWeight.Bold)
                }
                TimeRow("⏰", "일어나기", wake, bold = true)
                if (vm.routineMinutes > 0) TimeRow("🌅", "아침 준비 ${vm.routineMinutes}분", wake)
                TimeRow("🏠", "집에서 나가기", leave, bold = true)
                TimeRow("🚶🚌🚇", "이동 ${formatDuration(total)}", leave)
                TimeRow("🏁", "도착 (여유 ${vm.bufferMinutes}분)", target.minusMinutes(vm.bufferMinutes.toLong()))
                if (vm.journey == null) {
                    Text(
                        "아직 '내 경로'가 없어서 이동 시간을 0분으로 계산했어요. 경로를 만들면 자동으로 반영돼요.",
                        fontSize = 12.sp, color = Color(0xFFFFB74D),
                    )
                }
            }

            // ---- 알람 켜기 ----
            Section {
                SwitchRow2(
                    "⏰ 기상 알람",
                    if (vm.wakeAlarmOn) "${hhmm(wake)} · 끌 때까지 울림 · 5분 뒤 다시 · 준비 단계마다 알림" else "꺼짐",
                    vm.wakeAlarmOn,
                ) { vm.setWakeAlarm(it) }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .border(BorderStroke(1.dp, AppColors.Button), RoundedCornerShape(14.dp))
                        .clickable { pickingSound = true }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("🔔 기상벨", fontSize = 14.sp, color = AppColors.TextSecondary, modifier = Modifier.width(72.dp))
                    Text(
                        WakeSound.displayName(context, vm.wakeSound, vm.wakeSoundName),
                        fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text("바꾸기 ▸", fontSize = 13.sp, color = AppColors.Lavender)
                }
                SwitchRow2(
                    "🏠 출발 알림",
                    if (vm.departAlarmOn) "${hhmm(leave.minusMinutes(5))} 5분 전 · ${hhmm(leave)} 지금 나가세요(알람, 누르면 추적 시작)" else "꺼짐",
                    vm.departAlarmOn,
                ) { vm.setDepartAlarm(it) }
                Text("반복", fontSize = 13.sp, color = AppColors.TextSecondary)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(0 to "한 번", 1 to "평일", 2 to "매일").forEach { (r, t) ->
                        FilterChip(selected = vm.departRepeat == r, onClick = { vm.setRepeat(r) }, label = { Text(t) })
                    }
                }
                vm.nextAlarmText()?.let { Text("다음 알람: $it", fontSize = 13.sp, color = AppColors.TextPrimary) }
            }

            // ---- 아침 준비 ----
            Section {
                Text("🌅 아침 준비 (총 ${vm.routineMinutes}분)", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                vm.routine.forEachIndexed { i, item ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .border(BorderStroke(1.dp, AppColors.Button), RoundedCornerShape(14.dp))
                            .clickable { editingRoutine = item }
                            .padding(start = 12.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(item.emoji, fontSize = 18.sp, modifier = Modifier.width(32.dp))
                        Text(item.label, fontSize = 15.sp, modifier = Modifier.weight(1f))
                        Text("${item.minutes}분", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        IconButton(onClick = { vm.moveRoutine(item.id, -1) }, enabled = i > 0, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Default.KeyboardArrowUp, "위로", tint = if (i > 0) AppColors.TextSecondary else AppColors.Passed)
                        }
                        IconButton(onClick = { vm.removeRoutine(item.id) }, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Default.Close, "삭제", tint = AppColors.TextSecondary)
                        }
                    }
                }
                OutlinedButton(onClick = { addingRoutine = true }, border = BorderStroke(1.dp, AppColors.Outline)) {
                    Text("+ 준비 항목 추가", color = AppColors.TextPrimary)
                }
            }

            // ---- 여유 시간 ----
            Section {
                Text("🛟 여유 시간", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                Text("약속보다 몇 분 일찍 도착할까요?", fontSize = 13.sp, color = AppColors.TextSecondary)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(0, 5, 10, 15).forEach { m ->
                        FilterChip(selected = vm.bufferMinutes == m, onClick = { vm.setBuffer(m) }, label = { Text(if (m == 0) "없음" else "${m}분") })
                    }
                }
            }
        }
    }

    if (pickingTime) {
        val state = rememberTimePickerState(initialHour = target.hour, initialMinute = target.minute, is24Hour = false)
        AlertDialog(
            onDismissRequest = { pickingTime = false },
            title = { Text("약속(도착) 시각") },
            text = { TimePicker(state = state) },
            confirmButton = {
                TextButton(onClick = {
                    vm.setPlanMode(true)
                    vm.setPlanTime(state.hour * 60 + state.minute)
                    pickingTime = false
                }) { Text("확인") }
            },
            dismissButton = { TextButton(onClick = { pickingTime = false }) { Text("취소") } },
        )
    }
    if (pickingSound) {
        WakeSoundDialog(
            currentKey = vm.wakeSound, currentName = vm.wakeSoundName,
            onSave = { k, n -> vm.setWakeSound(k, n); pickingSound = false },
            onDismiss = { pickingSound = false },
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
    if (addingRoutine) {
        RoutineAddDialog(
            onAdd = { emoji, label, min -> vm.addRoutine(emoji, label, min); addingRoutine = false },
            onDismiss = { addingRoutine = false },
        )
    }
}

@Composable
private fun Section(content: @Composable () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(AppColors.Card, RoundedCornerShape(24.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) { content() }
}

@Composable
private fun TimeRow(icon: String, label: String, time: LocalTime, bold: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(hhmm(time), fontSize = if (bold) 20.sp else 15.sp, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal, modifier = Modifier.width(72.dp))
        Text(icon, fontSize = 15.sp, modifier = Modifier.width(56.dp))
        Text(label, fontSize = if (bold) 17.sp else 14.sp, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
            color = if (bold) AppColors.TextPrimary else AppColors.TextSecondary)
    }
}

@Composable
private fun SwitchRow2(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Text(subtitle, fontSize = 12.sp, color = AppColors.TextSecondary)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

private fun hhmm(t: LocalTime): String = "%02d:%02d".format(t.hour, t.minute)

/** 메인 화면에 항상 보이는 알람 카드 */
@Composable
fun AlarmCard(vm: AppViewModel, onOpen: () -> Unit) {
    val on = vm.wakeAlarmOn || vm.departAlarmOn
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (on) AppColors.Accent.copy(alpha = 0.22f) else AppColors.Card, RoundedCornerShape(20.dp))
            .clickable(onClick = onOpen)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("⏰", fontSize = 26.sp, modifier = Modifier.width(40.dp))
        Column(Modifier.weight(1f)) {
            Text(if (on) "알람 켜짐" else "기상·출발 알람", fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Text(if (on) vm.alarmSummary() else "약속 시각만 정하면 일어날 시각을 계산해요", fontSize = 13.sp, color = AppColors.TextSecondary)
        }
        Text("설정 ▸", fontSize = 14.sp, color = AppColors.Lavender)
    }
}
