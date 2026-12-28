package com.daitday.subwayalarm.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DirectionsBus
import androidx.compose.material.icons.filled.DirectionsSubway
import androidx.compose.material.icons.filled.BookmarkAdded
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.daitday.subwayalarm.data.BusLeg
import com.daitday.subwayalarm.data.Favorite
import com.daitday.subwayalarm.data.Journey
import com.daitday.subwayalarm.data.arrivalClock
import com.daitday.subwayalarm.data.formatDuration
import com.daitday.subwayalarm.data.Line
import com.daitday.subwayalarm.data.Station
import com.daitday.subwayalarm.tracking.TrackingSnapshot

@Composable
fun MainScreen(
    vm: AppViewModel,
    tracking: TrackingSnapshot,
    onStartTracking: () -> Unit,
    onExit: () -> Unit,
    onShowSaved: () -> Unit,
    onShowSettings: () -> Unit,
    onShowInfo: () -> Unit,
    onShowHelp: () -> Unit,
    onEditFavorite: (Favorite) -> Unit,
    /** 지금 계획을 새로 저장 (starred = 즐겨찾기로 저장) */
    onSaveCurrent: (starred: Boolean) -> Unit,
    onStartFavorite: (Favorite) -> Unit,
    onAddBus: (insertIndex: Int, editLegId: Long?) -> Unit,
) {
    val built = vm.built
    val journey = built.route
    val trackingThisRoute = journey != null && tracking.stationNames == journey.stops.map { it.station.name }
    val isActive = tracking.active && trackingThisRoute
    val currentIndex = if (trackingThisRoute && (tracking.active || tracking.arrived)) tracking.currentIndex else null
    var showAdmin by remember { mutableStateOf(false) }
    var applyAsk by remember { mutableStateOf(false) }
    // 🛰 자동 추적이 앱 밖에서 내 경로를 바꿨으면 화면에 반영
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) { vm.syncFromPrefs() }
    if (applyAsk && vm.draft != null) {
        val saved = vm.favoriteForCurrent()
        ApplySaveDialog(
            savedTitle = saved?.title, savedName = saved?.name.orEmpty(), isReverse = vm.draftIsReverse,
            onSave = { overwrite, name -> vm.applyDraftAndSave(overwrite, name); applyAsk = false },
            onDismiss = { applyAsk = false },
        )
    }

    // ＋ 새 경로 만들기: 경로 지정과 저장하기만 (사용자 입장에서 단순하게)
    if (vm.creatingRoute) {
        NewRouteScreen(vm, onAddBus = onAddBus, onSave = { vm.commitNewRoute(); onSaveCurrent(false) })
        return
    }

    Column(
        Modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Header(
            onShowSettings, onShowInfo, onShowHelp,
            adminLabel = if (vm.devMode) "🛠 관리자 · 기능 테스트" else "🔐 관리자",
            onShowAdmin = { if (vm.devMode) vm.screen = Screen.Dev else showAdmin = true },
            onShowRideAsk = { vm.screen = Screen.RideAsk },
        ) { vm.screen = Screen.Alarm }
        if (showAdmin) AdminLoginDialog(vm, onDismiss = { showAdmin = false }, onLoggedIn = { showAdmin = false; vm.screen = Screen.Dev })

        // ===== 현황판: 지금 무엇을 해야 하는지 (추적 상태·경로 이름·다음 행동·알람·자동 추적) =====
        StatusBoard(
            vm = vm, tracking = tracking, built = built,
            trackingThisRoute = trackingThisRoute, currentIndex = currentIndex,
            onStartTracking = onStartTracking,
            onSave = {
                when {
                    vm.draft != null -> applyAsk = true
                    vm.favoriteForCurrent() != null -> vm.saveTimePlan()
                    else -> onSaveCurrent(false)
                }
            },
        )

        // 메인 버튼은 [바로 시작](현황판)과 [저장 목록]만. 경로 목록·관리는 저장 목록에서
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PillButton("경로 생성 및 관리", Icons.Default.Bookmarks, Modifier.weight(1f), onClick = onShowSaved)
            // 🔔 경로와 별개: 탈 때 내릴 역만 골라 한 번 쓰는 하차 알람
            PillButton("탈 때 하차 알람", Icons.Default.NotificationsActive, Modifier.weight(1f), onClick = { vm.screen = Screen.RideAsk })
        }

        // ---- 내 경로 (구간 구성) ----
        Column(
            Modifier
                .fillMaxWidth()
                .background(AppColors.Card, RoundedCornerShape(28.dp))
                .padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // 저장된 경로를 보고 있으면 이름도: "🗺 내 경로 (출근)"
                val shownName = vm.favoriteForCurrent()?.title
                Column(Modifier.weight(1f)) {
                    Text(
                        "🗺 상세경로" + (shownName?.let { " ($it)" } ?: ""),
                        fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    if (journey != null) Text(
                        buildString {
                            append("환승 ${journey.transfers}회")
                            if (journey.subwayHops > 0) append(" · ${journey.subwayHops}역")
                            if (journey.busHops > 0) append(" · 버스 ${journey.busHops}")
                        },
                        fontSize = 13.sp, color = AppColors.TextSecondary, maxLines = 1,
                    )
                }
                if (vm.plan.legs.isNotEmpty() && vm.draft == null) {
                    val saved = vm.favoriteForCurrent()
                    // ☆ 즐겨찾기: 저장된 경로면 바로 토글, 아니면 즐겨찾기로 저장
                    IconButton(onClick = { if (saved != null) vm.toggleStar(saved) else onSaveCurrent(true) }) {
                        Icon(
                            if (saved?.starred == true) Icons.Default.Star else Icons.Default.StarBorder,
                            contentDescription = if (saved?.starred == true) "즐겨찾기 해제" else "즐겨찾기",
                            tint = if (saved?.starred == true) Color(0xFFFFC947) else AppColors.Lavender,
                            modifier = Modifier.size(26.dp),
                        )
                    }
                }
                IconButton(onClick = vm::toggleSound) {
                    Icon(
                        if (vm.soundEnabled) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff,
                        contentDescription = if (vm.soundEnabled) "소리 켜짐" else "소리 꺼짐(진동만)",
                        tint = AppColors.Lavender, modifier = Modifier.size(26.dp),
                    )
                }
                IconButton(onClick = vm::reversePlan, enabled = !isActive && vm.editingPlan.legs.isNotEmpty()) {
                    Icon(Icons.Default.SwapVert, "방향 뒤집기(퇴근길)", tint = AppColors.Lavender, modifier = Modifier.size(26.dp))
                }
            }

            // 저장 목록의 [✏️ 경로 편집]으로 불러온 경우
            val editingFav = vm.editingFavoriteId?.let { id -> vm.favorites.firstOrNull { it.id == id } }
            if (editingFav != null && !isActive && (vm.draft != null || vm.favoriteForCurrent()?.id == editingFav.id)) {
                Row(
                    Modifier.fillMaxWidth().background(AppColors.Background, RoundedCornerShape(12.dp)).padding(start = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("✏️ 저장 경로 '${editingFav.title}' 편집 중", fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    TextButton(onClick = { vm.editingFavoriteId = null }) { Text("편집 끝", color = AppColors.TextSecondary) }
                }
            }

            PlanLegList(vm, editable = !isActive, onAddBus = onAddBus)

            // 편집했으면: [되돌리기] [적용] (적용해야 시간·알람이 이 경로로 다시 계산·저장됨)
            if (vm.draft != null) DraftBar(vm) { applyAsk = true }
            else if (vm.plan.legs.isNotEmpty() && !isActive) SaveRow(vm, onSaveCurrent, onEditFavorite)

            if (journey != null) {
                Spacer(Modifier.height(4.dp))
                RouteDiagram(journey, currentIndex)
                // 마지막 역에서 내린 뒤 걷는 시간 (노선도엔 안 그려져서 따로 표시)
                (vm.draft ?: vm.plan).endWalks().forEach { w ->
                    Text(
                        "🚶 ${journey.to.name}에서 내려서 ${w.label.ifBlank { "목적지까지 걷기" }} ${w.minutes}분 → 도착",
                        fontSize = 15.sp, fontWeight = FontWeight.Bold, color = AppColors.TextPrimary,
                        modifier = Modifier.fillMaxWidth().background(AppColors.Background, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
                // ⏰ 도착 시각 있음(지각 방지) / 없음(🛏 하차 지킴이만)
                if (vm.draft == null && vm.favoriteForCurrent() != null) Row(
                    Modifier.fillMaxWidth().background(AppColors.Background, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(if (vm.hasDeadline) "⏰ 도착 시각 있음 · 지각 방지" else "🛏 하차 지킴이만", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        Text(
                            if (vm.hasDeadline) "출근·약속: 알람·도착 목표·AI 지각 방지까지" else "퇴근·귀가: 언제 타도 내릴 곳 전에 깨워줘요 (목표 비교 없음)",
                            fontSize = 12.sp, color = AppColors.TextSecondary,
                        )
                    }
                    Switch(checked = vm.hasDeadline, onCheckedChange = { vm.setDeadline(it) }, enabled = !isActive)
                }
                if (vm.draft == null && vm.hasDeadline) GuardList(vm)
                if (vm.draft == null) {
                    var calib by remember { mutableStateOf(false) }
                    TextButton(onClick = { calib = true }) {
                        Text("⏱ 실제 소요시간으로 보정" + if (isActive) " (추적 중지 후)" else "", fontSize = 14.sp, color = AppColors.Lavender)
                    }
                    if (calib) CalibrateDialog(
                        vm, vm.favoriteForCurrent()?.title ?: "내 경로", vm.plan, tracking = isActive,
                        onStopTracking = { vm.stopTracking() }, onDismiss = { calib = false },
                    )
                }
            }
        }

        // ---- 시간 계획 (자세히: 접어 두고 필요할 때 펼침) ----
        if (journey != null && currentIndex == null && vm.hasDeadline) {
            var openPlan by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(AppColors.Card, RoundedCornerShape(20.dp))
                    .clickable { openPlan = !openPlan }
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("⏰ 시간 계획 자세히", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    Text("약속·장소·나설 수 있는 시각·아침 준비·구간별 시간", fontSize = 12.sp, color = AppColors.TextSecondary)
                }
                Text(if (openPlan) "접기 ▴" else "펼치기 ▾", color = AppColors.Lavender, fontSize = 14.sp)
            }
            if (openPlan) TimePlanner(vm, built)
        }

        TextButton(onClick = onExit, modifier = Modifier.fillMaxWidth()) {
            Text("앱 종료", fontSize = 15.sp, color = AppColors.TextSecondary)
        }
    }
}

@Composable
private fun Header(onShowSettings: () -> Unit, onShowInfo: () -> Unit, onShowHelp: () -> Unit, adminLabel: String, onShowAdmin: () -> Unit, onShowRideAsk: () -> Unit, onShowAlarm: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        // 앱 아이콘(지각노노)과 같은 모양
        Box(
            Modifier
                .size(52.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFFFF5A36)),
            contentAlignment = Alignment.Center,
        ) {
            androidx.compose.foundation.Image(
                painter = androidx.compose.ui.res.painterResource(com.daitday.subwayalarm.R.drawable.ic_launcher_foreground),
                contentDescription = "지각노노",
                modifier = Modifier.requiredSize(80.dp),
            )
        }
        Spacer(Modifier.width(16.dp))
        Text("지각노노", fontSize = 30.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        // 베타: 오른쪽 위 메뉴(알람·도움말·설정·라이선스·기록)는 숨김.
        // 알람은 현황판의 '⏰' 줄, 기록·진단 로그는 '경로 생성 및 관리'에서 열어요.
        if (MENU_ENABLED) Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Default.Menu, "메뉴", Modifier.size(30.dp)) }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("⏰ 알람") }, onClick = { menu = false; onShowAlarm() })
                DropdownMenuItem(text = { Text("🔔 탈 때 하차 알람") }, onClick = { menu = false; onShowRideAsk() })
                DropdownMenuItem(text = { Text("❓ 도움말") }, onClick = { menu = false; onShowHelp() })
                DropdownMenuItem(text = { Text("⚙ 설정") }, onClick = { menu = false; onShowSettings() })
                DropdownMenuItem(text = { Text("📄 라이선스 · 개인정보") }, onClick = { menu = false; onShowInfo() })
                DropdownMenuItem(text = { Text(adminLabel) }, onClick = { menu = false; onShowAdmin() })
            }
        }
    }
}

/** 오른쪽 위 ☰ 메뉴 보이기 (베타에서는 끔) */
private const val MENU_ENABLED = true

@Composable
private fun PillButton(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector, modifier: Modifier, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = modifier.height(64.dp),
        shape = RoundedCornerShape(32.dp),
        colors = ButtonDefaults.buttonColors(containerColor = AppColors.Button, contentColor = AppColors.TextPrimary),
    ) {
        Icon(icon, null, Modifier.size(26.dp))
        Spacer(Modifier.width(10.dp))
        Text(text, fontSize = 20.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun StationField(
    label: String,
    station: Station?,
    line: Line?,
    suffix: String?,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = AppColors.TextSecondary, fontSize = 18.sp, modifier = Modifier.width(60.dp))
        Row(
            Modifier
                .weight(1f)
                .height(60.dp)
                .border(BorderStroke(1.5.dp, AppColors.Button), RoundedCornerShape(20.dp))
                .clickable(enabled = enabled, onClick = onClick)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (station == null) {
                Text("역 선택", color = AppColors.TextSecondary, fontSize = 18.sp)
            } else {
                if (line != null) LineBadge(line, 32.dp)
                Spacer(Modifier.width(12.dp))
                Text(station.name, fontSize = 21.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                if (suffix != null) {
                    Text(suffix, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun TrackingStatus(current: String, remaining: Int, t: TrackingSnapshot, remainingSec: Int, onBoarded: () -> Unit) {
    if (t.awaitingFirstFix) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(AppColors.Button.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text("📡 출발 감지 중…", fontSize = 18.sp, fontWeight = FontWeight.Bold)
            ScheduleLine(t)
            Text(
                "$current 에서 타면 자동으로 알아채요 (GPS·움직임·역 진입 감지). 걷거나 기다리는 동안엔 하차 알림이 울리지 않아요.",
                fontSize = 14.sp, color = AppColors.TextSecondary,
            )
        }
        return
    }
    val gps = when {
        t.estimated -> "GPS 신호 없음 · 시간 계획으로 추정 중 (GPS가 잡히면 바로 보정)"
        t.accuracy != null -> "GPS 정확도 ±${t.accuracy.toInt()}m"
        else -> "GPS 위치 확인 중…"
    }
    Column(
        Modifier
            .fillMaxWidth()
            .background(AppColors.Button.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
            .padding(14.dp),
    ) {
        Text(
            if (remaining == 0) "도착했어요: $current" else "현재 $current · ${remaining}정거장 남음",
            fontSize = 18.sp, fontWeight = FontWeight.Bold,
        )
        if (remaining > 0) {
            Text(
                "남은 시간 ${formatDuration(remainingSec)} · ${arrivalClock(remainingSec)} 도착 예정",
                fontSize = 16.sp, color = AppColors.TextPrimary,
            )
            if (t.remainParts.contains("·")) Text("남은 시간 = ${t.remainParts}", fontSize = 13.sp, color = AppColors.TextSecondary)
            ScheduleLine(t)
            t.paceRatio?.let { p ->
                val pct = ((p - 1.0) * 100).toInt()
                if (kotlin.math.abs(pct) >= 5) {
                    Text(
                        if (pct > 0) "🐢 지금 타는 차가 계획보다 ${pct}% 느려요 (이 구간만 반영)" else "🐇 지금 타는 차가 계획보다 ${-pct}% 빨라요 (이 구간만 반영)",
                        fontSize = 13.sp, color = AppColors.TextSecondary,
                    )
                }
            }
        }
        Text(gps, color = AppColors.TextSecondary, fontSize = 14.sp)
    }
}

@Composable
private fun BigButton(
    text: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    color: Color,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().height(64.dp),
        shape = RoundedCornerShape(24.dp),
        colors = ButtonDefaults.buttonColors(containerColor = color, contentColor = Color.White),
    ) {
        Icon(icon, null, Modifier.size(28.dp))
        Spacer(Modifier.width(12.dp))
        Text(text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun AddBusButton(text: String, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Icon(Icons.Default.DirectionsBus, null)
        Spacer(Modifier.width(8.dp))
        Text(text, fontSize = 16.sp)
    }
}

@Composable
private fun BusLegRow(leg: BusLeg, isActive: Boolean, onClick: () -> Unit, onRemove: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("버스", color = AppColors.TextSecondary, fontSize = 18.sp, modifier = Modifier.width(60.dp))
        Column(
            Modifier
                .weight(1f)
                .border(BorderStroke(1.5.dp, AppColors.Button), RoundedCornerShape(20.dp))
                .clickable(enabled = !isActive, onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LineBadge(Journey.busLine(leg), 28.dp)
                Spacer(Modifier.width(8.dp))
                Text("${leg.stops.size - 1}정류장", color = AppColors.TextSecondary, fontSize = 15.sp)
                Spacer(Modifier.weight(1f))
                if (!isActive) {
                    IconButton(onClick = onRemove, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.Close, "버스 구간 삭제", tint = AppColors.TextSecondary)
                    }
                }
            }
            Text("${leg.board.name} → ${leg.alight.name}", fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 2)
        }
    }
}

/** 문에서 문까지 단계별 소요 시간: 직접 입력한 값(내 기록)이 있으면 그 값, 없으면 추정값 */
@Composable
private fun TimeBreakdown(
    journey: com.daitday.subwayalarm.data.Route,
    overrides: Map<String, Int>,
    enabled: Boolean,
    onSave: (String, Int?) -> Unit,
) {
    val steps = remember(journey) { journey.steps() }
    var editing by remember { mutableStateOf<com.daitday.subwayalarm.data.Route.Step?>(null) }
    val total = journey.estimateSeconds(0, overrides, includeHome = true)

    Column(
        Modifier
            .fillMaxWidth()
            .background(AppColors.Button.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Text("소요 시간 (눌러서 내 기록 입력)", fontSize = 13.sp, color = AppColors.TextSecondary, modifier = Modifier.padding(bottom = 4.dp))
        steps.forEach { step ->
            val custom = overrides[step.key]
            val isRide = step.kind == com.daitday.subwayalarm.data.Route.StepKind.RIDE
            val icon = when (step.kind) {
                com.daitday.subwayalarm.data.Route.StepKind.HOME_WALK -> "🏠"
                com.daitday.subwayalarm.data.Route.StepKind.WAIT -> "⏳"
                com.daitday.subwayalarm.data.Route.StepKind.RIDE -> if (step.leg?.isBus == true) "🚌" else "🚇"
                com.daitday.subwayalarm.data.Route.StepKind.TRANSFER_WALK -> "🚶"
                com.daitday.subwayalarm.data.Route.StepKind.END_WALK -> "🏁"
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(enabled = enabled) { editing = step }
                    .padding(vertical = if (isRide) 7.dp else 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(icon, fontSize = if (isRide) 18.sp else 15.sp, modifier = Modifier.width(30.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        step.label,
                        fontSize = if (isRide) 15.sp else 14.sp,
                        fontWeight = if (isRide) FontWeight.Bold else FontWeight.Normal,
                        color = if (isRide) AppColors.TextPrimary else AppColors.TextSecondary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    if (isRide) Text(step.detail, fontSize = 12.sp, color = AppColors.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text(
                    when {
                        custom != null -> "${custom}분"
                        step.estimateSeconds == 0 -> "입력 ✎"
                        else -> formatDuration(step.estimateSeconds)
                    },
                    fontSize = if (isRide) 16.sp else 14.sp,
                    fontWeight = if (isRide || custom != null) FontWeight.Bold else FontWeight.Normal,
                    color = when {
                        custom != null -> Color(0xFFFFC947)
                        isRide -> AppColors.TextPrimary
                        else -> AppColors.TextSecondary
                    },
                )
            }
        }
        HorizontalDivider(color = AppColors.Outline.copy(alpha = 0.4f), modifier = Modifier.padding(vertical = 6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("⏱ 합계 ${formatDuration(total)}", fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Text("지금 출발 → ${arrivalClock(total)} 도착", fontSize = 14.sp, color = AppColors.TextSecondary)
        }
        Text("노란 숫자 = 내 기록, 흰/회색 = 추정", fontSize = 11.sp, color = AppColors.TextSecondary, modifier = Modifier.padding(top = 2.dp))
    }

    editing?.let { step ->
        LegTimeDialog(
            title = step.label,
            subtitle = step.detail,
            estimateMinutes = (step.estimateSeconds + 59) / 60,
            current = overrides[step.key],
            onSave = { onSave(step.key, it); editing = null },
            onDismiss = { editing = null },
        )
    }
}

@Composable
internal fun LegTimeDialog(
    title: String,
    subtitle: String,
    estimateMinutes: Int,
    current: Int?,
    onSave: (Int?) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember { mutableStateOf((current ?: estimateMinutes).toString()) }
    val minutes = text.toIntOrNull()?.takeIf { it in 0..600 }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(subtitle, fontSize = 14.sp, color = AppColors.TextSecondary)
                Text(
                    if (estimateMinutes > 0) "실제로 걸린 시간을 분 단위로 입력하세요. (추정 약 ${estimateMinutes}분)"
                    else "실제로 걸린 시간을 분 단위로 입력하세요.",
                    fontSize = 14.sp,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = { text = ((minutes ?: estimateMinutes) - 1).coerceAtLeast(0).toString() }) { Text("−") }
                    OutlinedTextField(
                        value = text,
                        onValueChange = { v -> text = v.filter { it.isDigit() }.take(3) },
                        singleLine = true,
                        suffix = { Text("분") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                    )
                    OutlinedButton(onClick = { text = ((minutes ?: estimateMinutes) + 1).coerceAtMost(600).toString() }) { Text("+") }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(minutes) }, enabled = minutes != null) { Text("저장") } },
        dismissButton = {
            Row {
                if (current != null) TextButton(onClick = { onSave(null) }) { Text(if (estimateMinutes > 0) "추정값 사용" else "지우기") }
                TextButton(onClick = onDismiss) { Text("취소") }
            }
        },
    )
}

/** 계획 대비 차이 한 줄: "⏱ 계획보다 3분 늦음 · 약속까지 여유 2분" */
@Composable
private fun ScheduleLine(t: TrackingSnapshot) {
    val d = t.scheduleDeltaSec ?: return
    val min = d / 60
    val (text, color) = when {
        kotlin.math.abs(min) < 2 -> "⏱ 계획대로 가고 있어요" to Color(0xFF8BD17C)
        min > 0 -> "⏱ 계획보다 ${min}분 늦음" to Color(0xFFFFB74D)
        else -> "⏱ 계획보다 ${-min}분 빠름" to Color(0xFF8BD17C)
    }
    val slack = t.slackSec?.let { s ->
        if (s >= 0) " · 약속까지 여유 ${s / 60}분" else " · 약속에 ${(-s + 59) / 60}분 늦을 수 있어요"
    } ?: ""
    Text(text + slack, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = if (t.slackSec != null && t.slackSec < 0) Color(0xFFFF8A80) else color)
    val eta = t.etaWallMs
    val plan = t.plannedArrivalMs
    if (eta != null && plan != null) {
        fun hm(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).toLocalTime().let { "%02d:%02d".format(it.hour, it.minute) }
        val left = ((eta - System.currentTimeMillis()) / 60_000L).coerceAtLeast(0)
        Text("도착 예정 ${hm(eta)} · 🎯 목표 ${hm(plan)} · 남은 시간 ${left}분", fontSize = 13.sp, color = AppColors.TextSecondary)
        // 🏢 나설 시각이 정해져 더 당길 수 없을 때: 허용되는 만큼만 여유를 두고 목표를 맞춘 걸 설명
        if (t.fixedReadyMs != null && (t.fixedLateMin > 0 || t.bufferGotMin < t.bufferWantMin)) Text(
            if (t.fixedLateMin > 0) "🏢 ${hm(t.fixedReadyMs)}보다 일찍 나설 수 없어서 가장 빨라도 ${hm(plan + t.fixedLateMin * 60_000L)} 도착 · 약속에 ${t.fixedLateMin}분 늦어요"
            else "🏢 ${hm(t.fixedReadyMs)}보다 일찍 나설 수 없어서 여유 ${t.bufferWantMin}분 중 ${t.bufferGotMin}분만 가능 · 🎯 목표를 ${hm(plan)}로 맞췄어요",
            fontSize = 13.sp, color = Color(0xFFFFC947),
        )
    }
}

@Composable
private fun DraftBar(vm: AppViewModel, onApplyAndSave: () -> Unit) {
    val saved = vm.favoriteForCurrent()
    Column(
        Modifier
            .fillMaxWidth()
            .background(Color(0x33FFB74D), RoundedCornerShape(16.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("✏️ 경로를 바꿨어요 (아직 적용 전)", fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Text(
            "아래 시간표는 미리보기예요. [적용하고 저장]을 누르면 첫 탑승·나서야 할 시각·기상 시각과 알람을 이 경로로 다시 계산하고 " +
                (saved?.let { "이름을 정해 새 경로로 저장하거나 '${it.title}'에 덮어써요." } ?: "이름을 물어보고 저장 목록에 넣어요."),
            fontSize = 13.sp, color = AppColors.TextSecondary,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(
                onClick = vm::discardDraft, modifier = Modifier.weight(1f).height(50.dp),
                border = BorderStroke(1.dp, AppColors.Outline), shape = RoundedCornerShape(16.dp),
            ) { Text("되돌리기", color = AppColors.TextPrimary) }
            Button(
                onClick = onApplyAndSave,
                modifier = Modifier.weight(1.6f).height(50.dp), shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(containerColor = AppColors.Accent, contentColor = Color.White),
            ) { Text("✓ 적용하고 저장", fontWeight = FontWeight.Bold, fontSize = 16.sp, maxLines = 1) }
        }
    }
}

/** 편집 중이 아닐 때: 저장 안 된 경로면 눈에 띄는 [💾 이 경로 저장], 저장된 경로면 저장 상태 표시 */
@Composable
private fun SaveRow(
    vm: AppViewModel,
    onSaveCurrent: (starred: Boolean) -> Unit,
    onEditFavorite: (com.daitday.subwayalarm.data.Favorite) -> Unit,
) {
    val saved = vm.favoriteForCurrent()
    // 저장 버튼은 위 '📁 저장 경로' 관리 줄의 💾 하나로 (여기선 상태만)
    if (saved == null) {
        Text("📁 아직 저장 안 한 경로예요 · 위 '📁 저장 경로' 줄의 💾 저장으로 저장해요", fontSize = 13.sp, color = AppColors.TextSecondary)
    } else {
        Row(
            Modifier.fillMaxWidth().clickable { onEditFavorite(saved) }.padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("📁 '${saved.title}' 경로", fontSize = 13.sp, color = AppColors.TextSecondary, modifier = Modifier.weight(1f))
            Text("이름·알림 편집", fontSize = 13.sp, color = AppColors.Accent)
        }
    }
}


/**
 * 🟦 현황판: 화면 맨 위에서 '지금 상태와 다음 행동'을 한눈에.
 *  - 추적 중: ▶ 직접 / 🛰 자동 추적 중 + 경로 이름, 지금 위치·도착 예정·목표 대비, [추적 중지]
 *  - 대기 중: 보고 있는 경로 이름, 탈 시각·나설 시각·🎯 도착 목표, 다음 알람, 자동 추적 예정, 🤖 예측, [💾 저장] [▶ 추적 시작]
 */
@Composable
private fun StatusBoard(
    vm: AppViewModel,
    tracking: TrackingSnapshot,
    built: com.daitday.subwayalarm.data.BuiltPlan,
    trackingThisRoute: Boolean,
    currentIndex: Int?,
    onStartTracking: () -> Unit,
    onSave: () -> Unit,
) {
    fun hm(t: java.time.LocalTime) = "%02d:%02d".format(t.hour, t.minute)
    fun hmMs(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).toLocalTime().let { hm(it) }
    fun dayWord(d: java.time.LocalDate): String {
        val today = java.time.LocalDate.now()
        return when (d) { today -> "오늘"; today.plusDays(1) -> "내일"; else -> "${"월화수목금토일"[d.dayOfWeek.value - 1]}요일" }
    }
    val journey = built.route
    val saved = vm.favoriteForCurrent()
    val ctx = androidx.compose.ui.platform.LocalContext.current

    Column(
        Modifier
            .fillMaxWidth()
            .background(
                if (tracking.active) AppColors.Accent.copy(alpha = 0.28f) else AppColors.Card,
                RoundedCornerShape(28.dp),
            )
            .padding(horizontal = 18.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (tracking.alarmRinging) {
            BigButton("알람 끄기", Icons.Default.NotificationsOff, Color(0xFFD14343)) { vm.stopAlarm() }
        }
        when {
            // ---------- 추적 중 ----------
            tracking.active -> {
                Text(
                    (if (tracking.auto) "🛰 자동 추적 중" else "▶ 추적 중") + " · " + tracking.routeName.ifBlank { "내 경로" },
                    fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (trackingThisRoute && journey != null && currentIndex != null) {
                    TrackingStatus(
                        journey.stops[currentIndex].station.name, journey.stops.lastIndex - currentIndex, tracking,
                        if (tracking.remainingSec > 0) tracking.remainingSec else built.remainingSeconds(currentIndex, vm.effectiveLegs()),
                        onBoarded = {},
                    )
                } else {
                    // 아래 화면엔 다른 경로가 열려 있을 때: 추적 중인 경로의 현황만
                    tracking.etaWallMs?.let { eta ->
                        Text("🏁 ${hmMs(eta)} 도착 예정", fontSize = 26.sp, fontWeight = FontWeight.Bold)
                    }
                    tracking.plannedArrivalMs?.let { Text("🎯 목표 ${hmMs(it)}", fontSize = 15.sp, color = AppColors.TextSecondary) }
                    ScheduleLine(tracking)
                    Text("아래에는 다른 경로가 열려 있어요", fontSize = 12.sp, color = AppColors.TextSecondary)
                    if (tracking.favId >= 0) TextButton(onClick = { vm.showTrackedRoute(tracking.favId) }) {
                        Text("추적 중인 '${tracking.routeName}' 보기", color = AppColors.Accent)
                    }
                }
                BigButton("추적 중지", Icons.Default.Stop, Color(0xFF5B5868)) { vm.stopTracking() }
            }
            // ---------- 대기 중 ----------
            else -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "🗺 " + (saved?.title ?: if (vm.plan.legs.isEmpty()) "경로를 만들어 주세요" else "저장 안 한 경로"),
                        fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (tracking.arrived) Text("✅ 도착 완료", fontSize = 13.sp, color = Color(0xFF8BD17C))
                }
                if (journey != null) {
                    val c = timePlanCalc(ctx, vm, built)
                    if (!vm.hasDeadline) {
                        Text("🛏 하차 지킴이", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                        Text(
                            "언제 타도 [바로 시작]하면 ${journey.to.name} 2정거장 전부터 알리고, 도착하면 끌 때까지 울려요",
                            fontSize = 14.sp, color = AppColors.TextSecondary,
                        )
                    } else if (c.byArrival) {
                        if (c.boardAt != null && c.firstRide != null) {
                            Text(
                                "${if (c.firstRide.isBus) "🚌" else "🚇"} ${hm(c.boardAt)} ${c.firstRide.label} 타기",
                                fontSize = 24.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            (if (c.readyLate > 0) "🚪 ${hm(c.start)}에 나서요" else "🚪 ${hm(c.start)}까지 나서기") +
                                " · 🎯 ${hm(c.arrive)} 도착" + (if (c.readyLate > 0) " (여유 ${(c.buffer - c.readyLate).coerceAtLeast(0)}/${c.buffer}분)" else ""),
                            fontSize = 16.sp, fontWeight = FontWeight.Bold,
                        )
                        Text(
                            "📍 약속 ${hm(c.arriveGoal.plusMinutes(c.buffer.toLong()))}" +
                                (com.daitday.subwayalarm.data.Place.of(vm.planPlace)?.let { " · ${it.emoji} ${it.name}" } ?: "") +
                                (if (c.buffer > 0) " · ${c.buffer}분 일찍 도착" else ""),
                            fontSize = 13.sp, color = AppColors.TextSecondary,
                        )
                    } else {
                        Text("🚪 ${hm(c.start)} 출발 → 🏁 ${hm(c.arrive)} 도착", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    }
                }
                // 이 경로의 알람·자동 추적·예측 (한 줄씩)
                HorizontalDivider(color = AppColors.Outline.copy(alpha = 0.35f))
                val nextAlarm = vm.nextRouteAlarm()
                Row(
                    Modifier.fillMaxWidth().clickable { vm.screen = if (saved != null && vm.routeAlarms().isEmpty()) Screen.AlarmEdit(null) else Screen.Alarm },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        when {
                            nextAlarm != null -> "⏰ ${dayWord(nextAlarm.second.toLocalDate())} ${hm(nextAlarm.second.toLocalTime())} ${if (vm.nextIsWake(nextAlarm.first)) "기상" else "출발 알림"}"
                            saved != null -> "⏰ 이 경로 알람 없음 · 만들기"
                            else -> "⏰ 경로를 저장하면 알람을 만들 수 있어요"
                        },
                        fontSize = 14.sp, modifier = Modifier.weight(1f),
                    )
                    Text("▸", color = AppColors.Lavender)
                }
                val myAuto = saved?.let { vm.autoTrackFor(it.id) }
                val nextAuto = vm.nextAutoTrack()
                when {
                    myAuto != null -> Text(
                        "🛰 출발 자동 인식 켜짐 · ${journey?.from?.name ?: "출발지"}에 가면 스스로 시작",
                        fontSize = 14.sp, color = AppColors.Lavender,
                    )
                    nextAuto != null -> Text(
                        "🛰 다음 자동 추적: '${nextAuto.first}' ${dayWord(nextAuto.second.toLocalDate())} ${hm(nextAuto.second.toLocalTime())}",
                        fontSize = 13.sp, color = AppColors.TextSecondary,
                    )
                }
                vm.coachLine()?.let { Text(it, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color(0xFF7FD6E8)) }
                vm.aiSummary()?.let { Text(it, fontSize = 13.sp, color = AppColors.Lavender) }
                vm.guards().takeIf { it.isNotEmpty() }?.let { g ->
                    Text("🛡 조건 ${g.size}개 · 그날 해당하는 만큼 일찍 나서요 (최대 +${g.sumOf { it.minutes }.coerceAtMost(20)}분)", fontSize = 13.sp, color = Color(0xFFFFC947))
                }
                if (saved != null && vm.aiPredict) {
                    vm.routePrediction(java.time.LocalDate.now())?.takeIf { it.minutes > 0 }?.let { p ->
                        Text("🤖 오늘은 ${p.minutes}분 일찍 나서세요 (알람에 반영됨)", fontSize = 14.sp, color = Color(0xFFFFC947))
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 4.dp)) {
                    // 경로 저장은 저장 목록에서. 여기선 편집 중일 때만 [✓ 편집 적용]
                    if (vm.draft != null) OutlinedButton(
                        onClick = onSave,
                        enabled = vm.editingPlan.legs.isNotEmpty(),
                        modifier = Modifier.weight(1f).height(64.dp),
                        shape = RoundedCornerShape(24.dp),
                        border = BorderStroke(1.dp, AppColors.Accent),
                    ) {
                        Text(
                            "✓ 편집 적용",
                            fontSize = 16.sp, fontWeight = FontWeight.Bold, color = AppColors.TextPrimary, maxLines = 1,
                        )
                    }
                    Box(Modifier.weight(1.6f)) {
                        BigButton(
                            "바로 시작", Icons.Default.PlayArrow, AppColors.Accent,
                            enabled = journey != null, onClick = onStartTracking,
                        )
                    }
                }
                if (myAuto != null) Text(
                    "자동 추적이 켜진 경로예요. 지금 누르면 바로 시작하고, 예정된 자동 추적은 이미 추적 중이면 건너뛰어요.",
                    fontSize = 11.sp, color = AppColors.TextSecondary,
                )
            }
        }
    }
}


/** ＋ 새 경로 만들기: 집에서 목적지까지 구간을 순서대로 추가 → [저장하기] (이름 입력). 다른 건 숨김 */
@Composable
private fun NewRouteScreen(vm: AppViewModel, onAddBus: (insertIndex: Int, editLegId: Long?) -> Unit, onSave: () -> Unit) {
    androidx.activity.compose.BackHandler { vm.cancelNewRoute() }
    // 저장이 끝나면(내 경로가 저장 경로가 되면) 닫기
    val saved = vm.favoriteForCurrent()
    LaunchedEffect(saved?.id) { if (saved != null && vm.plan.legs.isNotEmpty()) { vm.finishNewRoute(); vm.screen = Screen.Saved } }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { vm.cancelNewRoute() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "취소") }
            Text("＋ 새 경로 만들기", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
        Text("① 집에서 목적지까지 타는 순서대로 추가하세요\n예) 🚶 걷기 → 🚌 버스 → 🚇 지하철 → 🚶 걷기", fontSize = 15.sp, color = AppColors.TextSecondary)
        Column(
            Modifier.fillMaxWidth().background(AppColors.Card, RoundedCornerShape(24.dp)).padding(14.dp),
        ) { PlanLegList(vm, editable = true, onAddBus = onAddBus) }
        Text("② 이름을 붙여 저장하면 저장 목록에 생기고, 거기서 [▶ 바로 시작]할 수 있어요", fontSize = 15.sp, color = AppColors.TextSecondary)
        Button(
            onClick = onSave, enabled = vm.editingPlan.legs.isNotEmpty(),
            modifier = Modifier.fillMaxWidth().height(60.dp), shape = RoundedCornerShape(22.dp),
            colors = ButtonDefaults.buttonColors(containerColor = AppColors.Accent, contentColor = Color.White),
        ) { Text("💾 저장하기", fontSize = 20.sp, fontWeight = FontWeight.Bold) }
        TextButton(onClick = { vm.cancelNewRoute() }, modifier = Modifier.fillMaxWidth()) { Text("취소", color = AppColors.TextSecondary) }
    }
}
