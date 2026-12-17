package com.daitday.subwayalarm.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.media.AudioManager
import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.daitday.subwayalarm.data.AlarmItem
import com.daitday.subwayalarm.data.BoardLog
import com.daitday.subwayalarm.data.TimeItem
import com.daitday.subwayalarm.tracking.AlarmHealth
import com.daitday.subwayalarm.tracking.AlarmPlayer
import com.daitday.subwayalarm.tracking.DepartureAlarm
import com.daitday.subwayalarm.tracking.Notifications
import com.daitday.subwayalarm.tracking.TrackingService
import com.daitday.subwayalarm.tracking.TrackingState
import com.daitday.subwayalarm.tracking.TripAlerts
import com.daitday.subwayalarm.tracking.WakeSound
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * 🛠 개발자 모드: 실제와 같은 경로(같은 함수·같은 서비스)로 알람·도착 알림을 울려 보는 기능 테스트,
 * 알람이 울리기 위한 조건, 센서, 학습 기록을 한 화면에서 확인합니다.
 * 라이선스 화면의 버전을 7번 누르면 켜지고, 메뉴에 나타나요.
 */
@Composable
fun DevScreen(vm: AppViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val tracking by TrackingState.state.collectAsStateWithLifecycle()
    var log by remember { mutableStateOf(listOf<String>()) }
    var refresh by remember { mutableIntStateOf(0) }
    fun note(t: String) { vm.message = t }

    // 지금 경로의 마지막 3곳 (도착 알람 테스트에 씀)
    val route = vm.built.route
    val stops = route?.stops?.map { it.station.name }.orEmpty()
    val simNames = if (stops.size >= 3) stops.takeLast(3) else listOf("가산디지털단지", "남구로", "대림")
    val simUnit = if (route?.stops?.lastOrNull()?.station?.isBus == true) "정류장" else "역"
    val hasLocation = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    var wakeKey by remember { mutableStateOf(vm.alarms.firstOrNull()?.sound ?: vm.wakeSoundKey) }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "뒤로") }
            Text("📊 기록 · AI 학습", fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxSize()) {




            // ---------- 4. 예약 상태 ----------
            item {
                DevCard("📅 예약된 알람") {
                    refresh
                    val next = DepartureAlarm.nextSystemAlarm(context)
                    Text("시스템 알람 시계: " + (next?.let { fmt(it) } ?: "예약 없음"), fontSize = 14.sp)
                    if (vm.alarms.isEmpty()) Text("알람이 없어요", fontSize = 13.sp, color = AppColors.TextSecondary)
                    vm.alarms.forEach { raw ->
                        val a = AlarmItem.withLearning(context, raw)
                        val ring = DepartureAlarm.nextFirstRing(a)
                        Text(
                            "${if (a.enabled) "🟢" else "⚪"} ${a.name.ifBlank { a.summary.take(18) }} · ${a.repeatText()}\n" +
                                "   기상 ${AlarmItem.hhmm(a.wakeMinute)} · 나서기 ${AlarmItem.hhmm(a.leaveMinute)} · 탑승 ${AlarmItem.hhmm(a.boardMinute)}" +
                                (if (a.boardKey.isNotEmpty()) " (${if (a.usesLearned(a.primaryWeekend)) "학습" else "기준표"})" else "") +
                                "\n   다음 울림: " + (ring?.let { it.toString().replace('T', ' ').take(16) } ?: "-"),
                            fontSize = 13.sp, fontFamily = FontFamily.Monospace,
                        )
                    }
                    DevButton("모든 알람 다시 예약", Modifier.fillMaxWidth()) { vm.onBoardLogChanged(); refresh++; note("알람 다시 예약") }
                }
            }


            // ---------- 6. 버스 탑승 기록 ----------
            item {
                DevCard("🚌 버스 탑승 기록 (최근 3일 학습)") {
                    refresh
                    val firstBus = vm.built.items.firstOrNull { it.kind == TimeItem.Kind.RIDE }?.takeIf { it.isBus }
                    val keys = BoardLog.keys(context)
                    if (keys.isEmpty()) Text("아직 기록이 없어요. 첫 수단이 버스인 경로로 추적하면 쌓여요.", fontSize = 13.sp, color = AppColors.TextSecondary)
                    keys.forEach { key ->
                        val samples = BoardLog.samples(context, key)
                        Text((if (key == firstBus?.key) "▶ 지금 경로 · " else "") + key, fontSize = 12.sp, color = AppColors.Lavender)
                        samples.takeLast(8).reversed().forEach { s ->
                            Text(
                                "   ${LocalDate.ofEpochDay(s.day)} ${AlarmItem.hhmm(s.minute)} · ${if (s.weekend) "주말" else "평일"} · ${if (s.inferred) "역산" else "감지"}",
                                fontSize = 13.sp, fontFamily = FontFamily.Monospace,
                            )
                        }
                        TextButton(onClick = { BoardLog.clear(context, key); vm.onBoardLogChanged(); refresh++; note("기록 삭제: $key") }) {
                            Text("이 기록 지우기", color = Color(0xFFFF8A80))
                        }
                    }
                    if (firstBus != null) Text("지금 경로의 첫 버스: ${firstBus.label}", fontSize = 13.sp)
                }
            }

            // ---------- 📜 진단 로그 ----------
            item {
                DevCard("📜 진단 로그 (원인 분석용)") {
                    refresh
                    var lines by remember { mutableStateOf(com.daitday.subwayalarm.data.AppLog.tail(context, 80)) }
                    val files = com.daitday.subwayalarm.data.AppLog.files(context)
                    Text(
                        "알람 예약·울림·끄기, 추적 진행·GPS·도착 판단, 자동 추적, 보정, 앱 종료(오류)를 날짜별로 쌓아요 (14일 보관). " +
                            "파일 ${files.size}개 · ${files.sumOf { it.length() } / 1024}KB",
                        fontSize = 12.sp, color = AppColors.TextSecondary,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DevButton("새로고침", Modifier.weight(1f)) { lines = com.daitday.subwayalarm.data.AppLog.tail(context, 80) }
                        DevButton("다운로드 폴더로", Modifier.weight(1f)) {
                            val n = com.daitday.subwayalarm.data.AppLog.exportToDownloads(context)
                            note(if (n >= 0) "다운로드/지각노노 로그 폴더에 ${n}개 저장" else "저장 실패 (공유를 써 주세요)")
                        }
                        DevButton("공유", Modifier.weight(1f)) {
                            val f = com.daitday.subwayalarm.data.AppLog.bundle(context)
                            val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".files", f)
                            val send = android.content.Intent(android.content.Intent.ACTION_SEND)
                                .setType("text/plain")
                                .putExtra(android.content.Intent.EXTRA_STREAM, uri)
                                .putExtra(android.content.Intent.EXTRA_SUBJECT, "지각노노 진단 로그")
                                .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            context.startActivity(android.content.Intent.createChooser(send, "로그 보내기").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                        }
                    }
                    androidx.compose.foundation.layout.Box(
                        Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                    ) {
                        Text(
                            lines.takeLast(80).reversed().joinToString("\n").ifEmpty { "아직 기록이 없어요" },
                            fontSize = 10.sp, fontFamily = FontFamily.Monospace, lineHeight = 13.sp,
                        )
                    }
                }
            }

            // ---------- 📊 경로별 기록·정확도·보정 ----------
            item {
                DevCard("📊 경로별 기록 · 정확도 · AI 보정 · 🛡 조건") {
                    refresh
                    var pick by remember { mutableStateOf(vm.favoriteForCurrent()?.id ?: vm.favorites.firstOrNull()?.id) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("🤖 도착할 때마다 자동 보정", fontSize = 14.sp, modifier = Modifier.weight(1f))
                        Switch(checked = vm.aiCalibrate, onCheckedChange = { vm.changeAiCalibrate(it) })
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(vm.favorites) { f -> FilterChip(selected = pick == f.id, onClick = { pick = f.id }, label = { Text(f.title) }) }
                    }
                    val favId = pick
                    if (favId == null) Text("저장한 경로가 없어요", fontSize = 13.sp, color = AppColors.TextSecondary)
                    else {
                        val st = vm.routeStats(favId)
                        Text(
                            "기록 ${st.trips}번 · 🎯 정시 도착 ${st.onTime}/${st.trips}" +
                                (st.mae?.let { " · 소요 예측 오차 평균 ±${"%.1f".format(it)}분" } ?: "") +
                                (st.avgTotalErr?.let { " (실제가 ${if (it >= 0) "+" else ""}${"%.1f".format(it)}분)" } ?: "") +
                                (st.avgLeaveDelay?.let { " · 출발 지연 평균 ${"%.1f".format(it)}분" } ?: ""),
                            fontSize = 13.sp, fontWeight = FontWeight.Bold,
                        )
                        if (st.byDow.isNotEmpty()) {
                            Text("요일별 (3번부터 그 요일 전용 보정)", fontSize = 12.sp, color = AppColors.TextSecondary)
                            st.byDow.forEach { d ->
                                Text(
                                    "  ${com.daitday.subwayalarm.data.Calibrator.dowName(d.dow)} ${d.n}번${if (d.n < 3) "(${d.n}/3)" else ""} · 정시 ${d.onTime}/${d.n} · 목표 대비 평균 ${"%+.1f".format(d.avgLate)}분" +
                                        (d.avgActual?.let { " · 소요 ${"%.0f".format(it)}분" } ?: "") +
                                        (if (d.extraMin != 0) " · 보정 ${if (d.extraMin > 0) "+" else ""}${d.extraMin}분" else ""),
                                    fontSize = 12.sp, fontFamily = FontFamily.Monospace,
                                )
                            }
                        }
                        if (st.segs.isNotEmpty()) {
                            Text("구간별 (대기+탑승) 계획 → 실제 중앙값 (전체)", fontSize = 12.sp, color = AppColors.TextSecondary)
                            st.segs.forEach { g ->
                                val diff = g.median - g.planned
                                Text(
                                    "  ${g.label}: ${g.planned}분 → ${g.median}분 (${g.n}번)" + if (kotlin.math.abs(diff) >= 2) "  ⚠ ${if (diff > 0) "+" else ""}$diff" else "",
                                    fontSize = 12.sp, fontFamily = FontFamily.Monospace,
                                    color = if (kotlin.math.abs(diff) >= 2) Color(0xFFFFB74D) else AppColors.TextPrimary,
                                )
                            }
                        }
                        val log = vm.calibLog(favId)
                        if (log.isNotEmpty()) {
                            Text("보정 기록", fontSize = 12.sp, color = AppColors.TextSecondary)
                            log.takeLast(6).reversed().forEach { c ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        "  ${fmt(c.at).drop(5)} [${com.daitday.subwayalarm.data.Calibrator.dowName(c.dow)}] ${c.label} ${c.fromShown}→${c.to}분",
                                        fontSize = 12.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f),
                                    )
                                    TextButton(onClick = { vm.undoCalibration(favId, c); refresh++; note("보정 되돌림: ${c.label}") }) { Text("되돌리기", fontSize = 12.sp) }
                                }
                            }
                        }
                        val trips = vm.routeTripsOf(favId)
                        if (trips.isNotEmpty()) {
                            Text("최근 기록", fontSize = 12.sp, color = AppColors.TextSecondary)
                            trips.takeLast(8).reversed().forEach { t ->
                                Text(
                                    "  ${LocalDate.ofEpochDay(t.day).toString().drop(5)} ${"월화수목금토일"[t.dow - 1]} ${t.weather.ifEmpty { "맑음" }} · 출발 ${sgn(t.leaveDelay)} · 목표 대비 ${sgn(t.arriveDelay)}" +
                                        (if (t.plannedTotal > 0) " · 소요 ${t.plannedTotal}→${if (t.actualTotal > 0) "${t.actualTotal}분" else "?"}" +
                                            (if (!com.daitday.subwayalarm.data.Calibrator.plausibleTotal(t)) " (분석 제외)" else "") else "") +
                                        t.segs.filterNot { com.daitday.subwayalarm.data.Calibrator.plausible(it) }.joinToString("") { " · ${it.label} ${it.planned}→${it.actual}분 측정오류 제외" },
                                    fontSize = 12.sp, fontFamily = FontFamily.Monospace,
                                )
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            DevButton("지금 보정 분석", Modifier.weight(1f)) { vm.runCalibrationNow(favId); refresh++; note("보정 분석 실행") }
                            DevButton("이 경로 기록 지우기", Modifier.weight(1f)) { vm.clearRouteRecords(favId); refresh++; note("경로 기록 지움") }
                        }
                    }
                }
            }


            // ---------- 7. 아침 준비 기록 ----------
            item {
                DevCard("🤖 아침 준비 기록") {
                    val s = vm.prepSamples()
                    Text("기록 ${s.size}개: ${if (s.isEmpty()) "-" else s.joinToString(", ") { "${it}분" }}", fontSize = 13.sp)
                    Text("추정 준비 시간: ${vm.learnedPrepMinutes?.let { "${it}분" } ?: "3번 이상 기록되면 계산"} · 자동 조정 ${if (vm.autoPrep) "켜짐" else "꺼짐"}", fontSize = 13.sp)
                }
            }


            item {
                val pi = remember { runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull() }
                Text(
                    "지각노노 v${pi?.versionName ?: "?"} 베타 · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}\n" +
                        "문제가 있으면 위 📜 진단 로그의 [공유]로 보내 주세요.",
                    fontSize = 12.sp, color = AppColors.TextSecondary,
                )
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
    LaunchedEffect(Unit) { vm.refreshAlarms() }
}

private fun sgn(m: Int) = if (m > 0) "+${m}분" else if (m < 0) "${m}분" else "정시"

private fun fmt(ms: Long): String =
    Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDateTime().toString().replace('T', ' ').take(16)

@Composable
private fun DevCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(AppColors.Card, RoundedCornerShape(18.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        content()
    }
}

@Composable
private fun StatusLine(title: String, ok: Boolean, detail: String) {
    Row(verticalAlignment = Alignment.Top) {
        Text(if (ok) "✅" else "⚠️", fontSize = 14.sp, modifier = Modifier.width(28.dp))
        Column {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = if (ok) AppColors.TextPrimary else Color(0xFFFFB74D))
            Text(detail, fontSize = 12.sp, color = AppColors.TextSecondary)
        }
    }
}

@Composable
private fun DevButton(text: String, modifier: Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick, enabled = enabled, modifier = modifier.height(48.dp),
        border = BorderStroke(1.dp, AppColors.Outline), shape = RoundedCornerShape(14.dp),
    ) { Text(text, color = if (enabled) AppColors.TextPrimary else AppColors.Passed, fontSize = 14.sp, maxLines = 1) }
}

/** 🔐 관리자: 처음엔 admin 계정(비밀번호) 만들기, 그다음부턴 로그인 */
@Composable
fun AdminLoginDialog(vm: AppViewModel, onDismiss: () -> Unit, onLoggedIn: () -> Unit) {
    val creating = !vm.hasAdmin
    var id by remember { mutableStateOf(ADMIN_ID) }
    var pw by remember { mutableStateOf("") }
    var pw2 by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (creating) "🔐 관리자 계정 만들기" else "🔐 관리자 로그인") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (creating) Text("관리자로 로그인하면 알람·도착 알림 기능 테스트 화면을 쓸 수 있어요. 계정은 이 휴대폰에만 저장돼요.",
                    fontSize = 13.sp, color = AppColors.TextSecondary)
                androidx.compose.material3.OutlinedTextField(
                    value = id, onValueChange = { id = it }, label = { Text("아이디") }, singleLine = true,
                    readOnly = creating, modifier = Modifier.fillMaxWidth(),
                )
                androidx.compose.material3.OutlinedTextField(
                    value = pw, onValueChange = { pw = it; error = null }, label = { Text(if (creating) "비밀번호 (4자 이상)" else "비밀번호") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Password),
                )
                if (creating) androidx.compose.material3.OutlinedTextField(
                    value = pw2, onValueChange = { pw2 = it; error = null }, label = { Text("비밀번호 확인") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Password),
                )
                error?.let { Text(it, color = Color(0xFFFF8A80), fontSize = 13.sp) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (creating) {
                    when {
                        pw.length < 4 -> error = "비밀번호를 4자 이상 입력해 주세요"
                        pw != pw2 -> error = "비밀번호가 서로 달라요"
                        else -> { vm.createAdmin(pw); onLoggedIn() }
                    }
                } else if (vm.loginAdmin(id, pw)) onLoggedIn() else error = "아이디 또는 비밀번호가 맞지 않아요"
            }) { Text(if (creating) "만들고 로그인" else "로그인") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("취소") } },
    )
}
