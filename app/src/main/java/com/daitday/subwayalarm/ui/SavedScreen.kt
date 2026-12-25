package com.daitday.subwayalarm.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.daitday.subwayalarm.data.Favorite
import com.daitday.subwayalarm.data.PlanLeg
import java.time.Instant
import java.time.ZoneId

/**
 * 저장 목록: ⭐ 즐겨찾기 / 📁 저장한 경로 / 🕘 최근 검색(지하철)
 * 눌러서 불러오기, ▶ 바로 추적, ☆ 즐겨찾기 토글, ✎ 이름·알림 편집, 🗑 삭제
 */
@Composable
fun SavedScreen(
    vm: AppViewModel,
    onBack: () -> Unit,
    onStart: (Favorite) -> Unit,
    onEdit: (Favorite) -> Unit,
    /** 지금 내 경로를 새로 저장 (이름 입력 창) */
    onSaveNew: () -> Unit = {},
) {
    var tab by rememberSaveable { mutableIntStateOf(if (vm.starredFavorites.isNotEmpty()) 0 else 1) }
    var confirmDelete by remember { mutableStateOf<Favorite?>(null) }
    var confirmClearRecent by remember { mutableStateOf(false) }
    // 📁 경로 관리: 골라서 불러오기·덮어쓰기·삭제
    var managing by remember { mutableStateOf(false) }
    var mSel by remember { mutableStateOf(setOf<Long>()) }
    var manageAsk by remember { mutableStateOf<String?>(null) }
    // 📤 내보내기 / 📥 가져오기 (휴대폰에 파일로)
    var importItems by remember { mutableStateOf<List<com.daitday.subwayalarm.data.RouteBackup.Item>?>(null) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val exportLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val list = vm.favorites.filter { it.id in mSel }
        val ver = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: ""
        val ok = runCatching {
            ctx.contentResolver.openOutputStream(uri, "wt")?.use { it.write(com.daitday.subwayalarm.data.RouteBackup.export(list, ver).toByteArray()) } != null
        }.getOrDefault(false)
        vm.message = if (ok) "📤 ${list.size}개 경로를 파일로 저장했어요 (" + list.joinToString(", ") { it.title } + ")" else "파일 저장에 실패했어요"
        if (ok) { managing = false; mSel = emptySet() }
    }
    val importLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = runCatching { ctx.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() } }.getOrNull()
        val routes = text?.let { com.daitday.subwayalarm.data.RouteBackup.parse(it) }
        if (routes == null) vm.message = "지각노노 경로 파일이 아니에요"
        else importItems = com.daitday.subwayalarm.data.RouteBackup.compare(routes, vm.favorites)
    }
    // 🗑 골라서 지우기 (예전)
    var deleting by remember { mutableStateOf(false) }
    var delSel by remember { mutableStateOf(setOf<Long>()) }
    var confirmDeleteMany by remember { mutableStateOf(false) }
    // 🛰 자동 추적 고르기
    var selecting by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(setOf<Long>()) }
    var days by remember { mutableIntStateOf(vm.autoTrack.firstOrNull()?.days ?: Favorite.WEEKDAYS) }
    var autoError by remember { mutableStateOf<String?>(null) }
    var askBgLocation by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val bgLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { }
    // 🚇 탈 때 물어보기: 신체 활동(차량 이동 감지)·위치·알림 권한 → 그다음 '항상 허용'
    val rideLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        vm.setRideAsk(vm.rideAskOn)
        if (!com.daitday.subwayalarm.tracking.RideAsk.hasBackgroundLocation(context)) askBgLocation = true
    }
    fun rideAskPermissions() {
        val perms = buildList {
            add(android.Manifest.permission.ACCESS_FINE_LOCATION)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) add(android.Manifest.permission.ACTIVITY_RECOGNITION)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) add(android.Manifest.permission.POST_NOTIFICATIONS)
        }.filter { androidx.core.content.ContextCompat.checkSelfPermission(context, it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
        if (perms.isNotEmpty()) rideLauncher.launch(perms.toTypedArray())
        else if (!com.daitday.subwayalarm.tracking.RideAsk.hasBackgroundLocation(context)) askBgLocation = true
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "뒤로") }
            Text("경로 생성 및 관리", fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            TextButton(onClick = {
                managing = false
                selecting = !selecting
                selected = vm.autoTrack.mapNotNull { it.favoriteId }.toSet()
                autoError = null
                if (selecting && tab == 2) tab = 1
            }) { Text(if (selecting) "닫기" else "🛰 자동 추적", color = AppColors.Accent, fontWeight = FontWeight.Bold) }
        }
        if (selecting) AutoTrackPanel(
            count = selected.size,
            days = days,
            error = autoError,
            hasArmed = vm.autoTrack.isNotEmpty(),
            onDays = { days = it },
            onArm = {
                autoError = vm.armAutoTrack(selected, days)
                if (autoError == null) {
                    selecting = false
                    if (selected.isNotEmpty() && !com.daitday.subwayalarm.tracking.AutoTrack.hasBackgroundLocation(context)) askBgLocation = true
                }
            },
            onOffAll = { vm.disarmAutoTrack(); selected = emptySet(); selecting = false },
        )
        TabRow(selectedTabIndex = tab, containerColor = AppColors.Background, contentColor = AppColors.TextPrimary) {
            Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("⭐ 즐겨찾기 ${vm.starredFavorites.size}") })
            Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("📁 저장 ${vm.favorites.size}") })
            Tab(selected = tab == 2, onClick = { tab = 2 }, text = { Text("🕘 최근") })
        }

        // ---- 작은 관리 줄: [＋ 새 경로] [☑ 골라서 관리] / 고르는 중엔 [📂 불러오기] [💾 덮어쓰기] [🗑 삭제] [취소]
        if (tab != 2 && !selecting) {
            val one = vm.favorites.firstOrNull { it.id == mSel.singleOrNull() }
            val on = !vm.tracking.value.active
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp).background(AppColors.Card.copy(alpha = 0.6f), RoundedCornerShape(14.dp))
                    .horizontalScroll(rememberScrollState()).padding(horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                @Composable
                fun Tool(text: String, enabled: Boolean, color: Color = AppColors.TextPrimary, onClick: () -> Unit) =
                    TextButton(onClick = onClick, enabled = on && enabled, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp)) {
                        Text(text, fontSize = 13.sp, color = if (on && enabled) color else AppColors.Passed, maxLines = 1)
                    }
                if (!managing) {
                    Tool("＋ 새 경로", true, AppColors.Accent) { vm.newRoute(); onBack() }
                    Tool("💾 지금 경로 저장", (vm.draft ?: vm.plan).legs.isNotEmpty() && vm.favoriteForCurrent() == null) { onSaveNew() }
                    Tool("☑ 골라서 관리", vm.favorites.isNotEmpty()) { managing = true; mSel = emptySet() }
                    Tool("📥 파일 불러오기", true) { importLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream", "*/*")) }
                } else {
                    Tool("📂 불러오기", one != null) { one?.let { vm.applyFavorite(it); vm.message = "'${it.title}'을(를) 불러왔어요"; managing = false; mSel = emptySet(); onBack() } }
                    Tool("💾 덮어쓰기", one != null && (vm.draft ?: vm.plan).legs.isNotEmpty()) { manageAsk = "save" }
                    Tool("📤 파일로 저장" + if (mSel.size > 1) " ${mSel.size}" else "", mSel.isNotEmpty()) {
                        exportLauncher.launch("지각노노_경로_${java.time.LocalDate.now().toString().replace("-", "")}.json")
                    }
                    Tool("🗑 삭제" + if (mSel.size > 1) " ${mSel.size}" else "", mSel.isNotEmpty(), Color(0xFFFF8A80)) { manageAsk = "delete" }
                    Tool("취소", true, AppColors.TextSecondary) { managing = false; mSel = emptySet() }
                }
            }
            if (managing) Text(
                when (mSel.size) {
                    0 -> "경로를 눌러 고르세요 (여러 개 고르면 파일로 저장·삭제)"
                    1 -> "'${one?.title}' · 📂 상세경로로 불러오기 / 💾 지금 경로로 덮어쓰기 / 📤 파일로 저장 / 🗑 삭제"
                    else -> "${mSel.size}개 선택 · 📤 파일로 저장 / 🗑 삭제"
                },
                fontSize = 12.sp, color = AppColors.TextSecondary, modifier = Modifier.padding(start = 6.dp, top = 2.dp),
            )
        }

        // 📜 베타: 문제가 있을 때 진단 로그 보내기 (메뉴를 숨겨서 여기로)
        // (메뉴를 다시 켜서 기록·진단 로그는 ☰ → 관리자에서)
        // 🛰 지금 자동 추적이 켜진 경로 (여기서 [🛰 자동 추적]으로 관리)
        if (!selecting && vm.autoTrack.isNotEmpty()) {
            val names = vm.autoTrack.mapNotNull { a -> vm.favorites.firstOrNull { it.id == a.favoriteId }?.title }
            Text(
                "🛰 자동 추적 켜짐: " + names.joinToString(", ") + " · 위 [🛰 자동 추적]에서 바꾸기·끄기",
                fontSize = 13.sp, color = AppColors.Accent, modifier = Modifier.padding(start = 6.dp, top = 6.dp),
            )
        }

        // 🚇 탈 때 물어보기 (일회성 하차 알람)
        if (!selecting && !managing) RideAskCard(vm, onNeedPermissions = { rideAskPermissions() })

        when (tab) {
            0, 1 -> {
                val list = (if (tab == 0) vm.starredFavorites else vm.favorites).sortedByDescending { it.savedAt }
                if (list.isEmpty()) {
                    EmptyText(
                        if (tab == 0) "즐겨찾기가 없어요.\n내 경로에서 ☆를 누르거나, 저장 탭에서 ☆를 눌러 추가하세요."
                        else "저장한 경로가 없어요.\n메인 화면 '📁 저장 경로' 줄의 💾 새로 저장으로 저장하세요.",
                    )
                }
                LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 12.dp)) {
                    items(list, key = { it.id }) { fav ->
                        SavedRow(
                            fav = fav,
                            auto = vm.autoTrackFor(fav.id),
                            selecting = selecting || managing,
                            selected = if (managing) fav.id in mSel else fav.id in selected,
                            onSelect = {
                                if (managing) mSel = if (fav.id in mSel) mSel - fav.id else mSel + fav.id
                                else { selected = if (fav.id in selected) selected - fav.id else selected + fav.id; autoError = null }
                            },
                            hasAlarm = vm.alarms.any { it.enabled && it.favoriteId == fav.id },
                            enabled = !vm.tracking.value.active,
                            onLoad = { vm.applyFavorite(fav); onBack() },
                            onStart = { onStart(fav) },
                            onToggleStar = { vm.toggleStar(fav) },
                            onEdit = { onEdit(fav) },
                            onReverse = { vm.requestReverse(fav, fromEditing = false) },
                            onEditRoute = { vm.editFavoriteRoute(fav); onBack() },
                            onDelete = { confirmDelete = fav },
                            vm = vm,
                        )
                    }
                }
            }
            else -> {
                if (vm.recent.isEmpty()) EmptyText("최근 검색한 지하철 구간이 없어요.")
                LazyColumn(Modifier.padding(top = 8.dp)) {
                    items(vm.recent, key = { it.first + ">" + it.second }) { pair ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { vm.applyRecent(pair); onBack() }
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("🚇", fontSize = 18.sp, modifier = Modifier.width(32.dp))
                            Text("${pair.first} → ${pair.second}", fontSize = 17.sp, modifier = Modifier.weight(1f))
                            IconButton(onClick = { vm.removeRecent(pair) }) {
                                Icon(Icons.Default.Delete, "삭제", tint = AppColors.TextSecondary)
                            }
                        }
                    }
                    if (vm.recent.isNotEmpty()) item {
                        TextButton(onClick = { confirmClearRecent = true }) { Text("최근 검색 모두 지우기", color = Color(0xFFFF8A80)) }
                    }
                }
            }
        }
    }

    importItems?.let { items ->
        var picked by remember(items) { mutableStateOf(items.indices.filter { items[it].status != com.daitday.subwayalarm.data.RouteBackup.Status.SAME }.toSet()) }
        var update by remember(items) { mutableStateOf(mapOf<Int, Boolean>()) }
        val conflicts = items.indices.filter { items[it].status == com.daitday.subwayalarm.data.RouteBackup.Status.CONFLICT }
        AlertDialog(
            onDismissRequest = { importItems = null },
            title = { Text("📥 파일에서 경로 불러오기 (${items.size}개)") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("되살릴 경로를 고르세요.", fontSize = 13.sp, color = AppColors.TextSecondary)
                    if (conflicts.isNotEmpty()) Text(
                        "⚠ 이름이 같은데 내용이 다른 경로가 ${conflicts.size}개 있어요. 경로마다 [갱신](파일 내용으로 바꿈) 또는 [보존](지금 것 그대로)을 골라 주세요.",
                        fontSize = 13.sp, color = Color(0xFFFFC947),
                    )
                    items.forEachIndexed { i, it ->
                        val f = it.incoming
                        Column(
                            Modifier.fillMaxWidth().background(AppColors.Card, RoundedCornerShape(12.dp)).padding(8.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                androidx.compose.material3.Checkbox(
                                    checked = i in picked, enabled = it.status != com.daitday.subwayalarm.data.RouteBackup.Status.SAME,
                                    onCheckedChange = { c -> picked = if (c) picked + i else picked - i },
                                )
                                Column(Modifier.weight(1f)) {
                                    Text(f.title, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                    Text(f.summary, fontSize = 12.sp, color = AppColors.TextSecondary, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                    Text(
                                        when (it.status) {
                                            com.daitday.subwayalarm.data.RouteBackup.Status.NEW -> "🆕 새 경로로 추가"
                                            com.daitday.subwayalarm.data.RouteBackup.Status.SAME -> "✓ 지금 것과 똑같아요 (건너뜀)"
                                            com.daitday.subwayalarm.data.RouteBackup.Status.CONFLICT ->
                                                "⚠ 같은 이름, 다른 내용: " + com.daitday.subwayalarm.data.RouteBackup.diffText(it.existing!!, f)
                                        },
                                        fontSize = 12.sp,
                                        color = if (it.status == com.daitday.subwayalarm.data.RouteBackup.Status.CONFLICT) Color(0xFFFFC947) else AppColors.TextSecondary,
                                    )
                                }
                            }
                            if (it.status == com.daitday.subwayalarm.data.RouteBackup.Status.CONFLICT && i in picked) Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(start = 40.dp),
                            ) {
                                androidx.compose.material3.FilterChip(
                                    selected = update[i] == true, onClick = { update = update + (i to true) },
                                    label = { Text("갱신 (파일 내용으로)", fontSize = 12.sp) },
                                )
                                androidx.compose.material3.FilterChip(
                                    selected = update[i] == false, onClick = { update = update + (i to false) },
                                    label = { Text("보존 (지금 것)", fontSize = 12.sp) },
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                val undecided = conflicts.any { it in picked && update[it] == null }
                TextButton(
                    onClick = { vm.importRoutes(items, picked, update); importItems = null },
                    enabled = picked.isNotEmpty() && !undecided,
                ) { Text(if (undecided) "갱신/보존을 골라 주세요" else "불러오기") }
            },
            dismissButton = { TextButton(onClick = { importItems = null }) { Text("취소") } },
        )
    }

    when (manageAsk) {
        "save" -> vm.favorites.firstOrNull { it.id == mSel.singleOrNull() }?.let { f ->
            AlertDialog(
                onDismissRequest = { manageAsk = null },
                title = { Text("'${f.title}'에 덮어쓸까요?") },
                text = { Text("지금 내 경로(${(vm.draft ?: vm.plan).summary()})로 '${f.title}'을(를) 바꿔요. 이름·알람·약속 시각은 그대로예요.") },
                confirmButton = { TextButton(onClick = { vm.saveCurrentInto(f.id); mSel = emptySet(); managing = false; manageAsk = null }) { Text("덮어쓰기") } },
                dismissButton = { TextButton(onClick = { manageAsk = null }) { Text("취소") } },
            )
        }
        "delete" -> {
            val names = vm.favorites.filter { it.id in mSel }.joinToString(", ") { "'${it.title}'" }
            AlertDialog(
                onDismissRequest = { manageAsk = null },
                title = { Text("${mSel.size}개 경로를 삭제할까요?") },
                text = { Text("$names\n\n저장 목록에서 지워지고, 이 경로를 쓰던 알람·자동 추적은 꺼져요. 학습 기록도 함께 지워져요.") },
                confirmButton = {
                    TextButton(onClick = {
                        val n = mSel.size
                        mSel.forEach { vm.deleteFavoriteAndClear(it) }
                        vm.message = "${n}개 경로를 삭제했어요"
                        mSel = emptySet(); managing = false; manageAsk = null
                    }) { Text("삭제", color = Color(0xFFFF8A80)) }
                },
                dismissButton = { TextButton(onClick = { manageAsk = null }) { Text("취소") } },
            )
        }
    }

    if (confirmDeleteMany) {
        val names = vm.favorites.filter { it.id in delSel }.joinToString(", ") { "'${it.title}'" }
        AlertDialog(
            onDismissRequest = { confirmDeleteMany = false },
            title = { Text("${delSel.size}개 경로를 삭제할까요?") },
            text = { Text("$names\n\n저장 목록에서 지워지고, 이 경로들을 쓰던 알람·자동 추적은 꺼져요. 학습 기록도 함께 지워져요.") },
            confirmButton = {
                TextButton(onClick = {
                    delSel.forEach { vm.deleteFavoriteAndClear(it) }
                    vm.message = "${delSel.size}개 경로를 삭제했어요"
                    delSel = emptySet(); deleting = false; confirmDeleteMany = false
                }) { Text("삭제", color = Color(0xFFFF8A80)) }
            },
            dismissButton = { TextButton(onClick = { confirmDeleteMany = false }) { Text("취소") } },
        )
    }

    confirmDelete?.let { fav ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("삭제할까요?") },
            text = { Text("'${fav.title}'을(를) 목록에서 지워요. 이 경로의 매일 알림도 함께 꺼져요.") },
            confirmButton = {
                TextButton(onClick = { vm.deleteFavoriteAndClear(fav.id); confirmDelete = null }) { Text("삭제", color = Color(0xFFFF8A80)) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("취소") } },
        )
    }
    if (askBgLocation) {
        AlertDialog(
            onDismissRequest = { askBgLocation = false },
            title = { Text("🛰 화면이 꺼져 있어도 자동으로 시작할까요?") },
            text = {
                Text(
                    "위치 권한을 '항상 허용'으로 바꾸면 계획 시각에 앱을 열지 않아도 추적이 스스로 시작돼요.\n" +
                        "지금처럼 '앱 사용 중에만 허용'이면 시각이 됐을 때 알림이 오고, 알림을 한 번 누르면 시작돼요.\n" +
                        "위치는 휴대폰 안에서만 쓰고 어디에도 보내지 않아요.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    askBgLocation = false
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) bgLauncher.launch(android.Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                }) { Text("항상 허용하러 가기") }
            },
            dismissButton = { TextButton(onClick = { askBgLocation = false }) { Text("알림으로 시작할게요") } },
        )
    }
    if (confirmClearRecent) {
        AlertDialog(
            onDismissRequest = { confirmClearRecent = false },
            title = { Text("최근 검색을 모두 지울까요?") },
            confirmButton = { TextButton(onClick = { vm.clearRecent(); confirmClearRecent = false }) { Text("지우기", color = Color(0xFFFF8A80)) } },
            dismissButton = { TextButton(onClick = { confirmClearRecent = false }) { Text("취소") } },
        )
    }
}

@Composable
private fun EmptyText(text: String) {
    Text(text, color = AppColors.TextSecondary, fontSize = 15.sp, modifier = Modifier.padding(vertical = 32.dp, horizontal = 8.dp))
}

@Composable
private fun SavedRow(
    fav: Favorite,
    auto: com.daitday.subwayalarm.data.AlarmItem?,
    selecting: Boolean,
    selected: Boolean,
    onSelect: () -> Unit,
    hasAlarm: Boolean,
    enabled: Boolean,
    onLoad: () -> Unit,
    onStart: () -> Unit,
    onToggleStar: () -> Unit,
    onEdit: () -> Unit,
    onReverse: () -> Unit,
    onEditRoute: () -> Unit,
    onDelete: () -> Unit,
    vm: AppViewModel,
) {
    val plan = fav.effectivePlan()
    Column(
        Modifier
            .fillMaxWidth()
            .background(AppColors.Card, RoundedCornerShape(20.dp))
            .clickable(enabled = enabled || selecting, onClick = if (selecting) onSelect else onLoad)
            .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (selecting) androidx.compose.material3.Checkbox(checked = selected, onCheckedChange = { onSelect() }, modifier = Modifier.size(32.dp))
            else IconButton(onClick = onToggleStar, modifier = Modifier.size(32.dp)) {
                Icon(
                    if (fav.starred) Icons.Default.Star else Icons.Default.StarBorder,
                    if (fav.starred) "즐겨찾기 해제" else "즐겨찾기",
                    tint = if (fav.starred) Color(0xFFFFC947) else AppColors.TextSecondary,
                )
            }
            Spacer(Modifier.width(6.dp))
            Column(Modifier.weight(1f)) {
                Text(fav.title, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                // 구간 아이콘 줄: 🚶 → 🚌 470 → 🚇 신도림→강남
                Text(
                    plan.legs.joinToString(" → ") {
                        when (it) {
                            is PlanLeg.Walk -> "🚶${it.minutes}분"
                            is PlanLeg.Bus -> "🚌${it.leg.routeName}"
                            is PlanLeg.Subway -> "🚇${it.from}→${it.to}"
                        }
                    },
                    fontSize = 13.sp, color = AppColors.TextSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                val meta = listOfNotNull(
                    if (hasAlarm) "⏰ 알람 있음" else null,
                    fav.targetMinute?.let { "📍 약속 %02d:%02d".format(it / 60, it % 60) },
                    "저장 " + savedText(fav.savedAt),
                ).joinToString(" · ")
                Text(meta, fontSize = 12.sp, color = AppColors.TextSecondary)
                if (auto != null) Text(
                    "🛰 출발 자동 인식 · ${auto.repeatText()} · 출발지에 가면 시작 (평소 ${com.daitday.subwayalarm.data.AlarmItem.hhmm(if (auto.readyMinute >= 0) auto.readyMinute else auto.leaveMinute)} 앞뒤 3시간)",
                    fontSize = 12.sp, color = AppColors.Accent, fontWeight = FontWeight.Bold,
                )
                else if (selecting && fav.targetMinute == null) Text("약속 시각이 없어 자동 추적을 못 해요", fontSize = 12.sp, color = Color(0xFFFFB74D))
            }
            FilledIconButton(
                onClick = onStart, enabled = enabled,
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = AppColors.Accent),
            ) { Icon(Icons.Default.PlayArrow, "바로 추적 시작", tint = Color.White) }
        }
        var calib by remember { mutableStateOf(false) }
        if (calib) CalibrateDialog(vm, fav.title, plan, tracking = !enabled, onStopTracking = { vm.stopTracking() }, onDismiss = { calib = false })
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = { calib = true }) {
                Text("⏱ 시간 보정", fontSize = 13.sp, color = AppColors.Lavender)
            }
            TextButton(onClick = onEditRoute, enabled = enabled) {
                Text("✏️ 경로 편집", fontSize = 13.sp, color = AppColors.Accent)
            }
            TextButton(onClick = onReverse) {
                Text("↩ 역순", fontSize = 13.sp, color = AppColors.TextSecondary)
            }
            TextButton(onClick = onEdit) {
                Icon(Icons.Default.Edit, null, Modifier.size(16.dp), tint = AppColors.TextSecondary)
                Spacer(Modifier.width(4.dp))
                Text("이름", fontSize = 13.sp, color = AppColors.TextSecondary)
            }
        }
    }
}


/** 🛰 자동 추적 고르기 패널: 요일 + 켜기/모두 끄기 */
@Composable
private fun AutoTrackPanel(
    count: Int,
    days: Int,
    error: String?,
    hasArmed: Boolean,
    onDays: (Int) -> Unit,
    onArm: () -> Unit,
    onOffAll: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().padding(top = 8.dp).background(AppColors.Card, RoundedCornerShape(18.dp)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("🛰 자동 추적할 경로를 고르세요", fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Text(
            "고른 경로마다 계획 시각(나서야 할 시각 ${com.daitday.subwayalarm.tracking.AutoTrack.LEAD_MIN}분 전)에 추적이 스스로 시작돼요. " +
                "한 번에 하나만 추적하고, 계획 시간이 겹치는 경로는 함께 켤 수 없어요.",
            fontSize = 12.sp, color = AppColors.TextSecondary,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("평일" to Favorite.WEEKDAYS, "매일" to 0b1111111, "주말" to 0b1100000).forEach { (label, v) ->
                androidx.compose.material3.FilterChip(selected = days == v, onClick = { onDays(v) }, label = { Text(label) })
            }
        }
        error?.let { Text("⚠ $it", fontSize = 13.sp, color = Color(0xFFFFB74D)) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (hasArmed) androidx.compose.material3.OutlinedButton(onClick = onOffAll, modifier = Modifier.weight(1f)) {
                Text("모두 끄기", color = Color(0xFFFF8A80))
            }
            androidx.compose.material3.Button(
                onClick = onArm, enabled = count > 0, modifier = Modifier.weight(1.4f),
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = AppColors.Accent, contentColor = Color.White),
            ) { Text(if (count > 0) "🛰 ${count}개 자동 추적 켜기" else "경로를 고르세요", fontWeight = FontWeight.Bold) }
        }
    }
}


/** 저장 시각: 올해면 '12/10 18:41', 아니면 '2025/12/10 18:41' */
private fun savedText(ms: Long): String {
    val t = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
    val time = "%d/%d %02d:%02d".format(t.monthValue, t.dayOfMonth, t.hour, t.minute)
    return if (t.year == java.time.LocalDate.now().year) time else "${t.year}/$time"
}
