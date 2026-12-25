package com.daitday.subwayalarm.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.daitday.subwayalarm.data.Favorite
import com.daitday.subwayalarm.data.SubwayData
import com.daitday.subwayalarm.tracking.DepartureAlarm
import com.daitday.subwayalarm.tracking.Notifications
import com.daitday.subwayalarm.tracking.ReminderScheduler
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // 일부 휴대폰(삼성·샤오미 등)의 '앱 강제 다크 모드'가 노선도 글자색을 뒤집는 것 방지
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window.decorView.isForceDarkAllowed = false
        Notifications.createChannels(this)
        ReminderScheduler.createChannel(this)
        handleIntent(intent)
        setContent {
            SubwayTheme {
                // Surface가 글자·아이콘 기본색(밝은 색)을 정해 줍니다. 없으면 기본값이 검정이라 어두운 배경에서 안 보여요.
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = AppColors.Background,
                    contentColor = AppColors.TextPrimary,
                ) {
                    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                        App(vm, onExit = {
                            vm.stopTracking()
                            finishAndRemoveTask()
                        })
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** 즐겨찾기 알림에서 열린 경우 자동 추적 시작 예약 */
    private fun handleIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(com.daitday.subwayalarm.tracking.Notifications.EXTRA_STOP_ALARM, false) == true) {
            com.daitday.subwayalarm.tracking.AlarmPlayer.stop(this)
            intent.removeExtra(com.daitday.subwayalarm.tracking.Notifications.EXTRA_STOP_ALARM)
        }
        if (intent?.getBooleanExtra(DepartureAlarm.EXTRA_START_PLAN, false) == true) {
            intent.getLongExtra(DepartureAlarm.EXTRA_ALARM_ID, -1).takeIf { it >= 0 }?.let { vm.pendingAlarmId = it }
            vm.pendingStartPlan = true
            intent.removeExtra(DepartureAlarm.EXTRA_START_PLAN)
        }
        if (intent?.getBooleanExtra(com.daitday.subwayalarm.tracking.RideAsk.EXTRA_ASK, false) == true) {
            vm.rideAskFrom = intent.getStringExtra(com.daitday.subwayalarm.tracking.RideAsk.EXTRA_FROM)
            intent.removeExtra(com.daitday.subwayalarm.tracking.RideAsk.EXTRA_ASK)
        }
        if (intent?.getBooleanExtra(ReminderScheduler.EXTRA_AUTO_START, false) == true) {
            val id = intent.getLongExtra(ReminderScheduler.EXTRA_FAVORITE_ID, -1)
            if (id >= 0) vm.pendingAutoStart = id
            intent.removeExtra(ReminderScheduler.EXTRA_AUTO_START)
        }
    }
}

private enum class PendingAction { NONE, START_TRACKING, FIND_NEARBY }

@Composable
private fun App(vm: AppViewModel, onExit: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val tracking by vm.tracking.collectAsStateWithLifecycle()
    var showRecent by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showInfo by remember { mutableStateOf(false) }
    var findingNearby by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf(PendingAction.NONE) }
    /** 편집 중인 즐겨찾기 (새 항목이면 isNew) */
    var editingFavorite by remember { mutableStateOf<Pair<Favorite, Boolean>?>(null) }
    val notificationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) vm.message = "알림 권한이 없으면 즐겨찾기 시간 알림을 받을 수 없어요"
    }

    fun hasLocation() =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    fun findNearby() {
        findingNearby = true
        scope.launch {
            try {
                val client = LocationServices.getFusedLocationProviderClient(context)
                val loc = client.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, CancellationTokenSource().token).await()
                    ?: client.lastLocation.await()
                if (loc == null) vm.message = "현재 위치를 가져오지 못했어요. 잠시 후 다시 시도하세요."
                else vm.nearby = vm.data.nearest(loc.latitude, loc.longitude)
            } catch (e: Exception) {
                vm.message = "위치를 가져오지 못했어요: ${e.message}"
            } finally {
                findingNearby = false
            }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val action = pending
        pending = PendingAction.NONE
        if (!hasLocation()) {
            vm.message = "위치 권한이 있어야 현재 역을 알 수 있어요"
            return@rememberLauncherForActivityResult
        }
        when (action) {
            PendingAction.START_TRACKING -> {
                if (!Notifications.canPost(context)) vm.message = "알림 권한이 꺼져 있으면 하차 알림이 화면에 표시되지 않아요"
                vm.startTracking()
            }
            PendingAction.FIND_NEARBY -> findNearby()
            PendingAction.NONE -> Unit
        }
    }

    fun requestThen(action: PendingAction) {
        val perms = buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (action == PendingAction.START_TRACKING && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
            // 탑승 자동 감지(걷기 → 차량). 거절해도 추적은 됨
            if (action == PendingAction.START_TRACKING && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(Manifest.permission.ACTIVITY_RECOGNITION)
            }
        }
        val missing = perms.filter { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) {
            when (action) {
                PendingAction.START_TRACKING -> vm.startTracking()
                PendingAction.FIND_NEARBY -> findNearby()
                PendingAction.NONE -> Unit
            }
        } else {
            pending = action
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    // 즐겨찾기 알림을 눌러 들어온 경우: 경로를 불러오고 바로 추적 시작
    LaunchedEffect(vm.pendingAutoStart) {
        val id = vm.pendingAutoStart ?: return@LaunchedEffect
        vm.pendingAutoStart = null
        val fav = vm.favorites.find { it.id == id } ?: return@LaunchedEffect
        vm.screen = Screen.Main
        if (!tracking.active && vm.applyFavorite(fav)) requestThen(PendingAction.START_TRACKING)
    }

    // '지금 나서세요' 출발 알림을 눌러 들어온 경우: 알람 끄고 현재 계획으로 추적 시작
    LaunchedEffect(vm.pendingStartPlan) {
        if (!vm.pendingStartPlan) return@LaunchedEffect
        vm.pendingStartPlan = false
        vm.stopAlarm()
        // 그 알람의 경로·약속 시각으로 맞춘 뒤 추적
        vm.pendingAlarmId?.let { vm.applyAlarm(it); vm.pendingAlarmId = null }
        vm.screen = Screen.Main
        if (!tracking.active && vm.journey != null) requestThen(PendingAction.START_TRACKING)
    }

    LaunchedEffect(vm.message) {
        vm.message?.let {
            Toast.makeText(context, it, Toast.LENGTH_LONG).show()
            vm.message = null
        }
    }

    // 🚇 탈 때 물어보기 알림에서 들어옴: 내릴 역만 고르면 일회성 하차 알람
    vm.rideAskFrom?.let { from ->
        BackHandler { vm.rideAskFrom = null }
        RideAskScreen(vm, from, onClose = { vm.rideAskFrom = null })
        return
    }

    when (val s = vm.screen) {
        is Screen.Main -> MainScreen(
            vm = vm,
            tracking = tracking,
            onStartTracking = { requestThen(PendingAction.START_TRACKING) },
            onExit = onExit,
            onShowSaved = { vm.screen = Screen.Saved },
            onShowSettings = { showSettings = true },
            onShowInfo = { vm.screen = Screen.About },
            onShowHelp = { vm.screen = Screen.Help },
            onEditFavorite = { fav -> editingFavorite = fav to false },
            onSaveCurrent = { starred -> editingFavorite = vm.newFavoriteForCurrent(starred)?.let { it to true } },
            onAddBus = { insertIndex, editLegId ->
                if (!vm.hasBusKey) {
                    vm.message = "먼저 메뉴 → 설정에서 공공데이터포털 인증키를 입력해 주세요"
                    showSettings = true
                } else vm.openBusSearch(insertIndex, editLegId)
            },
            onStartFavorite = { fav -> if (vm.applyFavorite(fav)) requestThen(PendingAction.START_TRACKING) },
        )
        is Screen.Pick -> {
            BackHandler { vm.screen = Screen.Main }
            SearchScreen(
                vm = vm,
                target = s.target,
                onBack = { vm.screen = Screen.Main },
                onPicked = { st ->
                    vm.select(s.target, st)
                },
                onFindNearby = { requestThen(PendingAction.FIND_NEARBY) },
                findingNearby = findingNearby,
            )
        }
        is Screen.Saved -> {
            BackHandler { vm.screen = Screen.Main }
            SavedScreen(
                vm = vm,
                onBack = { vm.screen = Screen.Main },
                onStart = { fav ->
                    vm.screen = Screen.Main
                    if (vm.applyFavorite(fav)) requestThen(PendingAction.START_TRACKING)
                },
                onEdit = { fav -> editingFavorite = fav to false },
                onSaveNew = { editingFavorite = vm.newFavoriteForCurrent(false)?.let { it to true } },
            )
        }
        is Screen.Alarm -> {
            BackHandler { vm.screen = Screen.Main }
            AlarmListScreen(vm, onBack = { vm.screen = Screen.Main }, onEdit = { id -> vm.screen = Screen.AlarmEdit(id) })
        }
        is Screen.AlarmEdit -> {
            AlarmEditScreen(vm, s.id, onClose = { vm.screen = Screen.Alarm })
        }
        is Screen.RideAsk -> {
            BackHandler { vm.screen = Screen.Main }
            RideAskHome(vm, onBack = { vm.screen = Screen.Main })
        }
        is Screen.Help -> {
            BackHandler { vm.screen = Screen.Main }
            HelpScreen(onBack = { vm.screen = Screen.Main })
        }
        is Screen.About -> {
            BackHandler { vm.screen = Screen.Main }
            AboutScreen(onBack = { vm.screen = Screen.Main })
        }
        is Screen.Dev -> {
            BackHandler { vm.screen = Screen.Main }
            DevScreen(vm, onBack = { vm.screen = Screen.Main })
        }
        is Screen.Bus -> {
            BackHandler { if (vm.busRoute != null) vm.closeBusRoute() else vm.screen = Screen.Main }
            BusScreen(vm, onBack = { vm.screen = Screen.Main })
        }
    }

    if (showRecent) RecentDialog(vm) { showRecent = false }
    if (showSettings) SettingsDialog(vm) { showSettings = false }
    if (showInfo) InfoDialog(vm.data) { showInfo = false }
    vm.reverseAsk?.let { ask ->
        ReverseSaveDialog(
            ask = ask,
            onSave = { name -> vm.confirmReverse(save = true, name = name) },
            onSkip = { vm.confirmReverse(save = false, name = "") },
            onDismiss = { vm.cancelReverse() },
        )
    }
    editingFavorite?.let { (fav, isNew) ->
        FavoriteDialog(
            initial = fav,
            isNew = isNew,
            onSave = { saved, reverseName ->
                vm.saveFavorite(saved)
                if (reverseName != null) vm.saveReverseOf(saved, reverseName)
                editingFavorite = null
                if (saved.reminder && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !Notifications.canPost(context)) {
                    notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            },
            onDelete = { vm.deleteFavorite(fav.id); editingFavorite = null },
            onDismiss = { editingFavorite = null },
        )
    }
}

@Composable
private fun RecentDialog(vm: AppViewModel, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("최근 검색") },
        text = {
            if (vm.recent.isEmpty()) Text("최근 검색한 경로가 없어요")
            else LazyColumn(Modifier.heightIn(max = 400.dp)) {
                items(vm.recent) { pair ->
                    Text(
                        "${pair.first}  →  ${pair.second}",
                        fontSize = 18.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { vm.applyRecent(pair); onDismiss() }
                            .padding(vertical = 12.dp),
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("닫기") } },
        dismissButton = {
            if (vm.recent.isNotEmpty()) TextButton(onClick = { vm.clearRecent() }) { Text("기록 삭제") }
        },
    )
}

@Composable
private fun SettingsDialog(vm: AppViewModel, onDismiss: () -> Unit) {
    var level by remember { mutableStateOf(vm.alertLevel) }
    var key by remember { mutableStateOf(vm.apiKey) }
    var keyGg by remember { mutableStateOf(vm.apiKeyGyeonggi) }
    var showKeys by remember { mutableStateOf(vm.hasBusKey && !vm.hasBuiltInBusKey) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("설정") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("내릴 곳 미리 알림", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                listOf(
                    2 to "2정거장 전부터 (2·1정거장 전 + 도착)",
                    1 to "1정거장 전 (1정거장 전 + 도착)",
                    0 to "도착할 때만",
                ).forEach { (v, label) ->
                    Row(
                        Modifier.fillMaxWidth().clickable { level = v }.padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = level == v, onClick = { level = v })
                        Text(label, fontSize = 15.sp)
                    }
                }
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("🗣 음성 안내", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        Text("\"신도림역까지 2정거장 남았습니다\"처럼 말로 알려줘요", fontSize = 12.sp, color = AppColors.TextSecondary)
                    }
                    Switch(checked = vm.voiceGuide, onCheckedChange = { vm.changeVoiceGuide(it) })
                }
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("🧴 아침 준비 코치", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        Text("기상 알람을 끄면 준비 항목마다 '씻기 끝났죠? 다음은…', '머리 말릴 시간은 없어요'처럼 나설 때까지 안내해요", fontSize = 12.sp, color = AppColors.TextSecondary)
                    }
                    Switch(checked = vm.morningCoach, onCheckedChange = { vm.changeMorningCoach(it) })
                }
                Text(
                    "환승 안내와 GPS가 약할 때 시간 추정은 자동이에요. 소리는 메인 화면 🔊 버튼으로 켜고 꺼요 (끄면 음성 없이 진동만).",
                    fontSize = 12.sp, color = AppColors.TextSecondary,
                )

                Row(
                    Modifier.fillMaxWidth().clickable { showKeys = !showKeys }.padding(top = 14.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("버스 정보 인증키", fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    Text(
                        when {
                            vm.apiKey.isNotBlank() || vm.apiKeyGyeonggi.isNotBlank() -> "직접 입력함 "
                            vm.hasBuiltInBusKey -> "기본 키 사용 중 "
                            else -> ""
                        },
                        fontSize = 13.sp, color = AppColors.TextSecondary,
                    )
                    Text(if (showKeys) "▲" else "▼", color = AppColors.TextSecondary)
                }
                if (showKeys) {
                    OutlinedTextField(
                        value = key, onValueChange = { key = it.trim() },
                        label = { Text("서울 버스 인증키") },
                        singleLine = true, modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = keyGg, onValueChange = { keyGg = it.trim() },
                        label = { Text("경기 버스 인증키 (같으면 비워두기)") },
                        singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    )
                    Text(
                        if (vm.hasBuiltInBusKey) "앱에 기본 인증키가 들어 있어서 비워 두면 그대로 버스 검색이 돼요. 내 키를 넣으면 그 키를 먼저 써요(이 휴대폰에만 저장)."
                        else "공공데이터포털 일반 인증키. 받는 방법은 메뉴 → 도움말을 보세요. 이 휴대폰에만 저장돼요.",
                        fontSize = 12.sp, color = AppColors.TextSecondary,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                vm.setAlertLevel(level)
                vm.saveApiKeys(key, keyGg)
                onDismiss()
            }) { Text("저장") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("취소") } },
    )
}

@Composable
private fun SwitchRow(text: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun InfoDialog(data: SubwayData, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val version = remember {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: ""
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("지각노노 v$version") },
        text = {
            Text(
                "GPS로 현재 위치에서 가장 가까운 경로상의 역을 찾아 종착역 2역 전·1역 전·도착 시 알려줍니다. 지하철에서 내린 뒤 버스(서울·경기)까지 이어서 추적할 수 있어요.\n\n" +
                    "• 지하 구간에서는 GPS가 약해 Wi-Fi·기지국 위치를 함께 쓰고, 그래도 잡히지 않으면 경과 시간으로 위치를 추정해요.\n" +
                    "• 수도권 ${data.lines.size}개 노선, ${data.stations.size}개 역 지원\n\n" +
                    "역 데이터: © OpenStreetMap contributors (ODbL 1.0), korea-mcp 프로젝트 가공본\n" +
                    "버스 데이터: 서울특별시, 경기도 (공공데이터포털)",
                fontSize = 14.sp,
            )
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("확인") } },
    )
}
