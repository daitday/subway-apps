package com.daitday.subwayalarm.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import com.daitday.subwayalarm.data.AlarmItem
import com.daitday.subwayalarm.data.Favorite
import com.daitday.subwayalarm.data.RoutineItem
import com.daitday.subwayalarm.data.formatDuration
import com.daitday.subwayalarm.tracking.WakeSound

private val Danger = Color(0xFFFF8A80)
private fun hm(minuteOfDay: Int) = AlarmItem.hhmm(Math.floorMod(minuteOfDay, 24 * 60))
private fun ampm(minuteOfDay: Int): String {
    val m = Math.floorMod(minuteOfDay, 24 * 60)
    val h = m / 60
    return (if (h < 12) "오전 " else "오후 ") + "%d:%02d".format(if (h % 12 == 0) 12 else h % 12, m % 60)
}

// ============================ 알람 목록 ============================

/** 시계 앱처럼: 알람 카드 목록, 스위치로 켜고 끄기, 눌러서 편집, [+ 알람 추가] */
@Composable
fun AlarmListScreen(vm: AppViewModel, onBack: () -> Unit, onEdit: (Long?) -> Unit) {
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "뒤로") }
                Text("⏰ 알람", fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            }
            vm.nextAlarm()?.let { (a, _) ->
                Text(vm.untilText(a) ?: "", fontSize = 15.sp, color = AppColors.Lavender, modifier = Modifier.padding(start = 8.dp, bottom = 8.dp))
            }
            AlarmHealthCard(vm)
            if (vm.alarms.isEmpty()) {
                Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("알람이 없어요", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "약속(도착) 시각만 정하면 경로와 아침 준비 시간을 거꾸로 계산해서\n⏰ 일어날 시각과 🏠 나갈 시각에 알려드려요.",
                        fontSize = 14.sp, color = AppColors.TextSecondary,
                    )
                }
            }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.weight(1f)) {
                items(vm.alarms.sortedBy { it.wakeMinute }, key = { it.id }) { a -> AlarmRow(vm, a) { onEdit(a.id) } }
                item { Spacer(Modifier.height(90.dp)) }
            }
        }
        Button(
            onClick = { onEdit(null) },
            modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp).fillMaxWidth().height(60.dp),
            shape = RoundedCornerShape(22.dp),
            colors = ButtonDefaults.buttonColors(containerColor = AppColors.Accent, contentColor = Color.White),
        ) {
            Icon(Icons.Default.Add, null)
            Spacer(Modifier.width(8.dp))
            Text("알람 추가", fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
    }
}

/**
 * 알람 점검: 알람이 확실히 울리기 위한 권한을 하나씩 보여주고 [허용하기]로 바로 설정 화면에 보내요.
 * 모두 괜찮으면 한 줄로 접히고, [1분 뒤 테스트 알람]으로 실제로 울리는지 확인할 수 있어요.
 */
@Composable
private fun AlarmHealthCard(vm: AppViewModel) {
    val context = LocalContext.current
    var tick by remember { mutableStateOf(0) }
    // 설정 화면에서 돌아오면 다시 점검
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) { tick++ }
    val checks = remember(tick) { com.daitday.subwayalarm.tracking.AlarmHealth.checks(context) }
    val hint = remember { com.daitday.subwayalarm.tracking.AlarmHealth.vendorHint() }
    val bad = checks.filter { !it.ok }
    var expanded by remember { mutableStateOf(false) }
    val notifLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { tick++ }

    Column(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 10.dp)
            .background(if (bad.isEmpty()) AppColors.Card else Color(0x33FFB74D), RoundedCornerShape(18.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }, verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (bad.isEmpty()) "✅ 알람이 울릴 준비가 됐어요" else "⚠ 알람이 안 울릴 수 있어요 (${bad.size}개 확인 필요)",
                fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f),
            )
            Text(if (expanded || bad.isNotEmpty()) "▲" else "▼", color = AppColors.TextSecondary)
        }
        if (expanded || bad.isNotEmpty()) {
            checks.forEach { c ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (c.ok) "✅" else "⚠", modifier = Modifier.width(28.dp))
                    Column(Modifier.weight(1f)) {
                        Text(c.title, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        Text(c.detail, fontSize = 12.sp, color = AppColors.TextSecondary)
                    }
                    if (!c.ok && c.fix != null) {
                        TextButton(onClick = {
                            if (c.title == "알림 허용" && android.os.Build.VERSION.SDK_INT >= 33) {
                                notifLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                runCatching { context.startActivity(c.fix) }
                                    .onFailure { runCatching { context.startActivity(com.daitday.subwayalarm.tracking.AlarmHealth.appSettings(context)) } }
                            }
                        }) { Text("허용하기") }
                    }
                }
            }
            if (hint != null) {
                Text("📱 이 휴대폰은 따로 확인해 주세요", fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 4.dp))
                Text(hint, fontSize = 12.sp, color = AppColors.TextSecondary)
                TextButton(onClick = { runCatching { context.startActivity(com.daitday.subwayalarm.tracking.AlarmHealth.appSettings(context)) } }) {
                    Text("앱 설정 열기")
                }
            }
        }
        OutlinedButton(
            onClick = {
                val sound = vm.alarms.firstOrNull()?.sound ?: vm.wakeSound
                com.daitday.subwayalarm.tracking.DepartureAlarm.scheduleTest(context, 60, sound)
                vm.message = "🔔 1분 뒤에 테스트 알람이 울려요. 화면을 끄고 기다려 보세요"
            },
            modifier = Modifier.fillMaxWidth(),
            border = BorderStroke(1.dp, AppColors.Outline),
        ) { Text("🔔 1분 뒤 테스트 알람", color = AppColors.TextPrimary) }
    }
}

@Composable
private fun AlarmRow(vm: AppViewModel, a: AlarmItem, onClick: () -> Unit) {
    val dim = if (a.enabled) AppColors.TextPrimary else AppColors.Passed
    Row(
        Modifier
            .fillMaxWidth()
            .background(AppColors.Card, RoundedCornerShape(22.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                if (a.wakeOn) ampm(a.wakeMinute) else ampm(a.leaveMinute),
                fontSize = 30.sp, fontWeight = FontWeight.Bold, color = dim,
            )
            Text(
                (if (a.wakeOn) "⏰ 기상" else "🏠 출발") + " · 📍 ${hm(a.targetMinute)} ${a.name.ifBlank { "도착" }}",
                fontSize = 14.sp, color = if (a.enabled) AppColors.TextSecondary else AppColors.Passed,
            )
            Text(
                "${a.repeatText()} · ${vm.planNameFor(a)}" + if (a.wakeOn && a.departOn) " · 🏠 ${hm(a.leaveMinute)} 출발" else "",
                fontSize = 13.sp, color = if (a.enabled) AppColors.TextSecondary else AppColors.Passed,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Switch(checked = a.enabled, onCheckedChange = { vm.setAlarmEnabled(a.id, it) })
    }
}

/** 메인 화면에 항상 보이는 알람 카드 */
@Composable
fun AlarmCard(vm: AppViewModel, onOpen: () -> Unit) {
    val next = vm.nextAlarm()
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (next != null) AppColors.Accent.copy(alpha = 0.22f) else AppColors.Card, RoundedCornerShape(20.dp))
            .clickable(onClick = onOpen)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("⏰", fontSize = 26.sp, modifier = Modifier.width(40.dp))
        Column(Modifier.weight(1f)) {
            if (next != null) {
                val (a, at) = next
                Text("%s %02d:%02d %s".format(dayWord(at.toLocalDate()), at.hour, at.minute, if (a.wakeOn) "기상" else "출발 알림"), fontSize = 17.sp, fontWeight = FontWeight.Bold)
                Text("📍 ${hm(a.targetMinute)} ${a.name.ifBlank { "도착" }} · ${a.repeatText()}", fontSize = 13.sp, color = AppColors.TextSecondary)
            } else {
                Text("기상·출발 알람", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                Text("약속 시각만 정하면 일어날 시각을 계산해요", fontSize = 13.sp, color = AppColors.TextSecondary)
            }
        }
        Text("알람 ▸", fontSize = 14.sp, color = AppColors.Lavender)
    }
}

private fun dayWord(d: java.time.LocalDate): String {
    val today = java.time.LocalDate.now()
    return when (d) { today -> "오늘"; today.plusDays(1) -> "내일"; else -> "${d.monthValue}/${d.dayOfMonth}" }
}

// ============================ 알람 편집 ============================

/**
 * 알람 편집: 바꾼 내용은 [저장]을 눌러야 적용돼요.
 * 하단 고정 [삭제] [취소] [저장], 저장 안 하고 나가면 확인.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlarmEditScreen(vm: AppViewModel, id: Long?, onClose: () -> Unit) {
    val context = LocalContext.current
    val original = remember(id) { id?.let { i -> vm.alarms.firstOrNull { it.id == i } } ?: vm.newAlarmDraft() }
    val isNew = id == null
    var draft by remember(id) { mutableStateOf(original) }
    // 경로·아침 준비가 바뀐 결과를 화면에 바로 보여주기 위한 계산값
    val calc = vm.withComputed(draft)
    val changed = draft != original

    var pickingTime by remember { mutableStateOf(false) }
    var pickingSound by remember { mutableStateOf(false) }
    var pickingPlan by remember { mutableStateOf(false) }
    var editingRoutine by remember { mutableStateOf<RoutineItem?>(null) }
    var addingRoutine by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }

    fun tryClose() { if (changed) confirmDiscard = true else onClose() }
    // 저장할 때 알림 권한이 없으면 요청 (알람 화면·버튼이 뜨려면 필요)
    val notifLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { onClose() }
    BackHandler { tryClose() }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { tryClose() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "뒤로") }
                Text(if (isNew) "새 알람" else "알람 편집", fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                if (changed) Text("● 저장 안 됨", fontSize = 13.sp, color = Color(0xFFFFB74D))
            }
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 100.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // ① 약속 시각 + 계산 결과
                EditSection {
                    Text("📍 약속(도착) 시각", fontSize = 14.sp, color = AppColors.TextSecondary)
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .border(BorderStroke(1.5.dp, AppColors.Lavender), RoundedCornerShape(18.dp))
                            .clickable { pickingTime = true }
                            .padding(vertical = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) { Text(ampm(draft.targetMinute), fontSize = 34.sp, fontWeight = FontWeight.Bold) }
                    HorizontalDivider(color = AppColors.Outline.copy(alpha = 0.4f), modifier = Modifier.padding(vertical = 4.dp))
                    CalcRow("⏰", "일어나기", calc.wakeMinute, strong = draft.wakeOn, off = !draft.wakeOn)
                    CalcRow("🌅", "아침 준비 ${calc.routineMin}분", calc.wakeMinute, small = true)
                    CalcRow("🏠", "집에서 나가기", calc.leaveMinute, strong = true)
                    CalcRow("🚶", "이동 ${formatDuration(calc.offsetSec)}", calc.leaveMinute, small = true)
                    CalcRow("🏁", "도착 (여유 ${draft.bufferMin}분)", draft.targetMinute - draft.bufferMin, small = true)
                }

                // ② 경로
                EditSection {
                    Text("🗺 어떤 경로로 갈까요?", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    PickRow(vm.planNameFor(draft), calc.summary.ifBlank { "경로 없음 → 이동 0분으로 계산" }) { pickingPlan = true }
                }

                // ③ 반복
                EditSection {
                    Text("🔁 반복", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(0 to "한 번", Favorite.WEEKDAYS to "평일", Favorite.WEEKEND to "주말", Favorite.EVERYDAY to "매일").forEach { (d, t) ->
                            FilterChip(selected = draft.days == d, onClick = { draft = draft.copy(days = d) }, label = { Text(t) })
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        Favorite.DAY_LABELS.forEachIndexed { i, label ->
                            val bit = 1 shl i
                            FilterChip(
                                selected = draft.days and bit != 0,
                                onClick = { draft = draft.copy(days = draft.days xor bit) },
                                label = { Text(label, fontSize = 13.sp) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }

                // ④ 알림 종류
                EditSection {
                    ToggleRow("⏰ 기상 알람", "끌 때까지 울림 · 5분 뒤 다시 · 준비 단계마다 알림", draft.wakeOn) { draft = draft.copy(wakeOn = it) }
                    if (draft.wakeOn) {
                        PickRow("🔔 기상벨", WakeSound.displayName(context, draft.sound, draft.soundName)) { pickingSound = true }
                    }
                    HorizontalDivider(color = AppColors.Outline.copy(alpha = 0.4f))
                    ToggleRow("🏠 출발 알림", "5분 전 · 지금 나가세요(알람) · 누르면 추적 시작", draft.departOn) { draft = draft.copy(departOn = it) }
                    if (!draft.wakeOn && !draft.departOn) {
                        Text("⚠ 둘 다 끄면 아무것도 울리지 않아요", fontSize = 13.sp, color = Danger)
                    }
                }

                // ⑤ 여유
                EditSection {
                    Text("🛟 여유 시간 (약속보다 일찍 도착)", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(0, 5, 10, 15, 20).forEach { m ->
                            FilterChip(selected = draft.bufferMin == m, onClick = { draft = draft.copy(bufferMin = m) }, label = { Text(if (m == 0) "없음" else "${m}분") })
                        }
                    }
                }

                // ⑥ 아침 준비 (모든 알람 공통, 바로 적용)
                EditSection {
                    Text("🌅 아침 준비 · 총 ${vm.routineMinutes}분", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text("모든 알람에 공통으로 쓰여요 (바로 적용)", fontSize = 12.sp, color = AppColors.TextSecondary)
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

                // ⑦ 이름
                EditSection {
                    OutlinedTextField(
                        value = draft.name, onValueChange = { draft = draft.copy(name = it.take(20)) },
                        label = { Text("알람 이름 (예: 출근, 병원)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        // ---- 하단 고정 버튼: [삭제] [취소] [저장] ----
        Row(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(AppColors.Background)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (!isNew) {
                OutlinedButton(
                    onClick = { confirmDelete = true },
                    modifier = Modifier.height(56.dp),
                    border = BorderStroke(1.dp, Danger),
                    shape = RoundedCornerShape(18.dp),
                ) { Text("삭제", color = Danger, fontSize = 16.sp) }
            }
            OutlinedButton(
                onClick = { tryClose() },
                modifier = Modifier.weight(1f).height(56.dp),
                border = BorderStroke(1.dp, AppColors.Outline),
                shape = RoundedCornerShape(18.dp),
            ) { Text("취소", color = AppColors.TextPrimary, fontSize = 16.sp) }
            Button(
                onClick = {
                    vm.message = vm.saveAlarm(draft)
                    if (android.os.Build.VERSION.SDK_INT >= 33 && !com.daitday.subwayalarm.tracking.Notifications.canPost(context)) {
                        notifLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                    } else onClose()
                },
                enabled = draft.wakeOn || draft.departOn,
                modifier = Modifier.weight(1.4f).height(56.dp),
                shape = RoundedCornerShape(18.dp),
                colors = ButtonDefaults.buttonColors(containerColor = AppColors.Accent, contentColor = Color.White),
            ) { Text("저장", fontSize = 17.sp, fontWeight = FontWeight.Bold) }
        }
    }

    // ---- 대화상자 ----
    if (pickingTime) {
        val state = rememberTimePickerState(initialHour = draft.targetMinute / 60, initialMinute = draft.targetMinute % 60, is24Hour = false)
        AlertDialog(
            onDismissRequest = { pickingTime = false },
            title = { Text("약속(도착) 시각") },
            text = { TimePicker(state = state) },
            confirmButton = { TextButton(onClick = { draft = draft.copy(targetMinute = state.hour * 60 + state.minute); pickingTime = false }) { Text("확인") } },
            dismissButton = { TextButton(onClick = { pickingTime = false }) { Text("취소") } },
        )
    }
    if (pickingSound) {
        WakeSoundDialog(
            currentKey = draft.sound, currentName = draft.soundName,
            onSave = { k, n -> draft = draft.copy(sound = k, soundName = n); pickingSound = false },
            onDismiss = { pickingSound = false },
        )
    }
    if (pickingPlan) {
        AlertDialog(
            onDismissRequest = { pickingPlan = false },
            title = { Text("경로 고르기") },
            text = {
                LazyColumn {
                    item {
                        PlanChoice("지금 내 경로", vm.plan.summary().ifBlank { "비어 있음" }, draft.favoriteId == null) {
                            draft = draft.copy(favoriteId = null); pickingPlan = false
                        }
                    }
                    items(vm.favorites) { f ->
                        PlanChoice((if (f.starred) "⭐ " else "") + f.title, f.summary, draft.favoriteId == f.id) {
                            draft = draft.copy(favoriteId = f.id); pickingPlan = false
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { pickingPlan = false }) { Text("닫기") } },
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
    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("변경 내용을 버릴까요?") },
            text = { Text("저장하지 않은 내용은 적용되지 않아요.") },
            confirmButton = { TextButton(onClick = { confirmDiscard = false; onClose() }) { Text("버리기", color = Danger) } },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("계속 편집") } },
        )
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("알람을 삭제할까요?") },
            text = { Text("${ampm(calc.wakeMinute)} ${draft.name.ifBlank { "알람" }}을(를) 지워요.") },
            confirmButton = { TextButton(onClick = { confirmDelete = false; vm.deleteAlarm(draft.id); onClose() }) { Text("삭제", color = Danger) } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("취소") } },
        )
    }
}

@Composable
private fun EditSection(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(AppColors.Card, RoundedCornerShape(22.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) { content() }
}

@Composable
private fun CalcRow(icon: String, label: String, minute: Int, strong: Boolean = false, small: Boolean = false, off: Boolean = false) {
    val color = when { off -> AppColors.Passed; small -> AppColors.TextSecondary; else -> AppColors.TextPrimary }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(hm(minute), fontSize = if (strong) 22.sp else 15.sp, fontWeight = if (strong) FontWeight.Bold else FontWeight.Normal, color = color, modifier = Modifier.width(80.dp))
        Text(icon, fontSize = 15.sp, modifier = Modifier.width(30.dp))
        Text(label + if (off) " (알람 꺼짐)" else "", fontSize = if (strong) 17.sp else 14.sp, fontWeight = if (strong) FontWeight.Bold else FontWeight.Normal, color = color)
    }
}

@Composable
private fun ToggleRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Text(subtitle, fontSize = 12.sp, color = AppColors.TextSecondary)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun PickRow(title: String, value: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .border(BorderStroke(1.dp, AppColors.Button), RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(value, fontSize = 13.sp, color = AppColors.TextSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Text("바꾸기 ▸", fontSize = 13.sp, color = AppColors.Lavender)
    }
}

@Composable
private fun PlanChoice(title: String, subtitle: String, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = onClick)
        Column {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, fontSize = 12.sp, color = AppColors.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
