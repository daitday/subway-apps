package com.daitday.subwayalarm.tracking

import android.Manifest
import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.daitday.subwayalarm.data.Prefs
import com.daitday.subwayalarm.data.Route
import com.daitday.subwayalarm.data.BuiltPlan
import com.daitday.subwayalarm.data.Plan
import com.daitday.subwayalarm.data.BoardLog
import com.daitday.subwayalarm.data.SubwayData
import com.daitday.subwayalarm.data.formatDuration
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 포그라운드 서비스로 GPS 위치를 받아 현재 역을 계산하고,
 * 종착역 2역 전 / 1역 전 / 도착 시(그리고 환승역 직전) 알림을 보냅니다.
 */
class TrackingService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var tickJob: Job? = null
    private lateinit var fused: FusedLocationProviderClient
    private lateinit var prefs: Prefs

    private var route: Route? = null
    private var built: BuiltPlan? = null

    // ---- 계획 대비 진행 ----
    /** 계획상 나서는 시각 (벽시계 ms) */
    private var plannedStartWall = 0L
    /** 계획상 도착 시각 */
    private var plannedArrivalWall = 0L
    /** 진행 판단 기준 도착 (보통 = 목표, 🏢 퇴근형이면 퇴근 시각에 나서서 도착하는 시각) */
    private var baselineArrivalWall = 0L
    /** 약속 시각 (도착 목표 기준일 때만) */
    private var appointmentWall: Long? = null
    /** 계획상 첫 탑승 시각 */
    private var plannedBoardWall = 0L
    /** 같은 이동 중에 추적을 다시 시작함 (이미 가는 중일 수 있음) */
    private var resumed = false
    /** 마지막으로 알린 차이(분). null = 아직 안 알림 */
    private var lastNotifiedMin: Int? = null
    private var tracker: StationTracker? = null
    private val firedAlerts = HashSet<String>()
    /** 시간 추정으로 '곧 도착'을 알린 시각 (내릴 곳별) — 한참 뒤에 GPS로 확인되면 조용히 처리 */
    private val estAlertAt = HashMap<String, Long>()
    /** 마지막 역(정류장)에 닿은 시각 (elapsedRealtime) */
    private var finalReachedAt: Long? = null
    private fun log(msg: String) = com.daitday.subwayalarm.data.AppLog.i(this, "추적", msg)
    private var lastLoggedState = ""

    private var motion: MotionSensors? = null
    private var lastLat = 0.0
    private var lastLon = 0.0
    private var lastLocAt = 0L

    private val callback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val t = tracker ?: return
            val loc = result.lastLocation ?: return
            val now = SystemClock.elapsedRealtime()
            if (loc.accuracy < 300) { lastLat = loc.latitude; lastLon = loc.longitude; lastLocAt = now }
            val before = t.currentIndex
            var changed = t.onLocation(loc.latitude, loc.longitude, loc.accuracy, now)
            // 🧭 경로 이탈(다른 역·반대 방향·다른 버스) → 추적 중단 + 이번 이동 기록은 모두 버림
            if (!changed && t.checkOffRoute(loc.latitude, loc.longitude, loc.accuracy, now)) {
                abandonTrip(t.offRouteNote)
                return
            }
            if (changed) log("GPS 확인: ${route?.stops?.getOrNull(t.currentIndex)?.station?.name}(#${t.currentIndex}, 전 #$before) 정확도 ${loc.accuracy.toInt()}m")
            // 버스: 경로를 따라 시속 15km 이상으로 움직이면 탑승으로 봄 (버튼 없이)
            if (loc.hasSpeed() && loc.speed >= BUS_BOARD_SPEED_MS && loc.accuracy < 100 && nearUpcomingBusStop(loc.latitude, loc.longitude)) {
                changed = t.onBoarded(now) || changed
            }
            TrackingState.update { it.copy(accuracy = loc.accuracy, hasFix = true) }
            if (changed) onProgress()
        }
    }

    /** 현재 위치가 다음 버스 탑승 구간의 정류장 근처(400m)인지 */
    private fun nearUpcomingBusStop(lat: Double, lon: Double): Boolean {
        val r = route ?: return false
        val t = tracker ?: return false
        val from = t.currentIndex
        val to = minOf(r.stops.lastIndex, from + 3)
        return (from..to).any { i ->
            val st = r.stops[i].station
            st.isBus && SubwayData.distanceMeters(lat, lon, st.lat, st.lon) < 400
        }
    }

    /** 센서 신호 처리 */
    private val motionListener = object : MotionListener {
        override fun onVehicleEnter() {
            scope.launch { if (tracker?.onBoarded(SystemClock.elapsedRealtime()) == true) onProgress() }
        }

        override fun onTrainStop() {
            scope.launch {
                val t = tracker ?: return@launch
                // GPS가 30초 넘게 안 잡히는 지하철 탑승 중일 때만
                if (SystemClock.elapsedRealtime() - t.lastFixAt < 30_000) return@launch
                val ok = t.onTrainStop(SystemClock.elapsedRealtime())
                log("지하철 정차 감지: ${t.lastStopNote}")
                if (ok) onProgress()
                else TrackingState.update { it.copy(stopNote = t.lastStopNote) }
            }
        }

        override fun onDescend() {
            scope.launch {
                val r = route ?: return@launch
                val t = tracker ?: return@launch
                val now = SystemClock.elapsedRealtime()
                // 다음 지하철 승차 역 찾기 (현재 위치부터 앞쪽에서 처음 나오는 지하철 탑승 시작 지점)
                val idx = (t.currentIndex..r.stops.lastIndex).firstOrNull { i ->
                    !r.stops[i].station.isBus && (t.isRideStart(i) || t.isSubwayRide(i))
                } ?: return@launch
                val st = r.stops[idx].station
                // 최근 위치가 그 역 근처(500m)였거나, 위치를 모르면 출발 전 상태일 때만 인정
                val near = lastLocAt > 0 && now - lastLocAt < 180_000 &&
                    SubwayData.distanceMeters(lastLat, lastLon, st.lat, st.lon) < 500
                if (!near && !(lastLocAt == 0L && t.awaitingFirstFix)) return@launch
                if (t.onStationEntered(idx, now)) onProgress()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        fused = LocationServices.getFusedLocationProviderClient(this)
        prefs = Prefs(this)
        Notifications.createChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_BOARDED -> {
                if (tracker?.onBoarded(SystemClock.elapsedRealtime()) == true) onProgress()
                return START_REDELIVER_INTENT
            }
            ACTION_STOP -> {
                stopTracking()
                return START_NOT_STICKY
            }
            ACTION_START -> startTracking(intent)
            ACTION_SIMULATE -> { simulateArrival(intent); return START_NOT_STICKY }
            else -> {
                // 시스템이 인텐트 없이 재시작한 경우 등: 경로가 없으니 종료
                if (route == null) { stopSelfSafely(); return START_NOT_STICKY }
            }
        }
        return START_REDELIVER_INTENT
    }

    private fun startTracking(intent: Intent) {
        val plan = Plan.fromJson(intent.getStringExtra(EXTRA_PLAN))
        val b = plan?.build(SubwayData.get(this))
        val r = b?.route
        if (r == null || !hasLocationPermission()) {
            stopSelfSafely()
            return
        }

        // 5초 안에 포그라운드로 올려야 합니다.
        val notification = Notifications.tracking(this, "${r.from.name} → ${r.to.name}", "현재 위치를 확인하는 중…")
        ServiceCompat.startForeground(
            this, Notifications.ID_TRACKING, notification,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0,
        )

        fused.removeLocationUpdates(callback)
        route = r
        built = b
        tripFavId = intent.getLongExtra(EXTRA_FAV, -1L)
        // 시간 추정은 시간 계획의 구간별 시간(내 기록·대기·환승 걷기 반영)을 따름
        val segments = b?.expectedSegmentSeconds(legs())?.takeIf { it.size == r.stops.lastIndex }
            ?: DoubleArray(r.stops.lastIndex) { r.segmentSeconds(it) }
        val overrides = legs()
        val waits = b?.waitSecondsByIndex(overrides)?.takeIf { it.size == r.stops.size } ?: DoubleArray(r.stops.size)
        val startAt = SystemClock.elapsedRealtime()
        val arriveAt = startAt + (b?.homeWalkSeconds(overrides) ?: 0) * 1000L
        // 계획상 승차 시각 + 3분이 지나도 아무 신호가 없으면 계획대로 탔다고 가정
        val fallbackAt = arriveAt + (waits.getOrElse(0) { 0.0 } * 1000).toLong() + FALLBACK_GRACE_MS
        tracker = StationTracker(r, true, segments, waits, startAt, arriveAt, fallbackAt)
        // 첫 수단이 버스면 실제 탑승 시각을 기록해서 다음 알람에 반영 (최근 3일 학습)
        val firstRide = b?.items?.firstOrNull { it.kind == com.daitday.subwayalarm.data.TimeItem.Kind.RIDE }
        boardKey = firstRide?.takeIf { it.isBus }?.key ?: ""
        recordedBoardAt = null
        trackingStartedAt = startAt
        if (firstRide != null && boardKey.isNotEmpty()) tracker?.watchBoarding(firstRide.start, firstRide.end)
        motion?.stop()
        motion = MotionSensors(this, motionListener).also { it.start() }
        // 아침 준비 학습: 집을 나선 시각 기록 (일어난 지 3시간 안일 때만 짝지어짐)
        tripApplied = intent.getIntExtra(EXTRA_APPLIED, 0)
        autoStarted = intent.getBooleanExtra(EXTRA_AUTO, false)
        autoStartedAt = System.currentTimeMillis()
        tripLeaveAt = 0L
        oneShot = intent.getBooleanExtra(EXTRA_ONE_SHOT, false)
        if (!autoStarted && !oneShot) { tripLeaveAt = System.currentTimeMillis(); prefs.recordLeave(tripLeaveAt) }
        Voice.warmUp(this)
        setupSchedule(b, overrides, waits)
        MorningCoach.stop(this, "추적 시작 (출발)")
        firedAlerts.clear()
        estAlertAt.clear()
        tripBoardLog = null
        finalReachedAt = null
        log(
            "추적 시작: '${intent.getStringExtra(EXTRA_NAME).orEmpty()}' favId=${intent.getLongExtra(EXTRA_FAV, -1)} 자동=${intent.getBooleanExtra(EXTRA_AUTO, false)} " +
                "경로 ${r.from.name}→${r.to.name} ${r.stops.size}곳",
        )
        AlarmPlayer.stop(this)
        TrackingState.update {
            TrackingSnapshot(
                active = true, stationNames = r.stops.map { s -> s.station.name },
                routeName = intent.getStringExtra(EXTRA_NAME).orEmpty(),
                favId = intent.getLongExtra(EXTRA_FAV, -1L),
                auto = intent.getBooleanExtra(EXTRA_AUTO, false),
            )
        }
        requestLocationUpdates()
        holdCpu()

        tickJob?.cancel()
        tickJob = scope.launch {
            while (isActive) {
                delay(TICK_MS)
                val t = tracker ?: break
                if (t.onTick(SystemClock.elapsedRealtime())) onProgress() else updateSchedule()
                // 시간 추정으로 마지막 역에 닿았는데 GPS 확인이 끝내 안 옴(지하·실내) → 내려서 걷는 시간 + 10분 뒤 조용히 도착 처리.
                // 예전엔 추적이 안 끝나서 '늦어지고 있어요' 알림·진동이 계속되고, 한참 뒤 GPS가 잡히면 도착 알람이 울렸음
                val rr = route
                val estAt = rr?.let { estAlertAt["leg${it.stops.lastIndex}"] }
                if (rr != null && estAt != null && t.currentIndex >= rr.stops.lastIndex && t.estimated) {
                    val walkMs = (built?.remainingSeconds(rr.stops.lastIndex, legs()) ?: 0) * 1000L
                    if (SystemClock.elapsedRealtime() - estAt > walkMs + END_GRACE_MS) {
                        log("마지막 역 추정 도착 후 ${(walkMs + END_GRACE_MS) / 60_000}분 동안 GPS 확인 없음 → 조용히 도착 처리")
                        Notifications.alert(this@TrackingService, "${rr.to.name} 도착한 것으로 처리했어요", "GPS 확인은 없었지만 시간상 도착했어요. 기록에 남겼어요.", arrival = false)
                        finishAfterArrival(); break
                    }
                }
                if (autoStarted && autoShouldStop(t)) {
                    Notifications.schedule(this@TrackingService, "🛰 자동 추적을 껐어요", "오늘은 이 경로로 이동하지 않는 것 같아요. 필요하면 앱에서 다시 시작하세요.")
                    stopTracking(); break
                }
            }
        }
        onProgress()
    }

    /**
     * GPS가 안 잡힐 때 시간 추정에 쓰는 역당 평균 시간.
     * 사용자가 지하철 소요 시간을 직접 입력했다면 그 기록(분 ÷ 역 수)으로, 없으면 2분.
     */
    private fun learnedSecondsPerStation(b: BuiltPlan?): Int {
        val minutes = legs()
        val ride = b?.items?.firstOrNull {
            it.kind == com.daitday.subwayalarm.data.TimeItem.Kind.RIDE && !it.isBus && minutes[it.key] != null && it.end > it.start
        } ?: return 120
        return (minutes.getValue(ride.key) * 60 / (ride.end - ride.start)).coerceIn(60, 300)
    }

    @SuppressLint("MissingPermission")
    private fun requestLocationUpdates() {
        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, LOCATION_INTERVAL_MS)
            .setMinUpdateIntervalMillis(LOCATION_MIN_INTERVAL_MS)
            .setWaitForAccurateLocation(false)
            .build()
        try {
            fused.requestLocationUpdates(request, callback, Looper.getMainLooper())
        } catch (_: SecurityException) {
            stopTracking()
        }
    }

    private var autoStarted = false
    private var autoStartedAt = 0L

    /** 자동 추적: 한참 지나도 출발하지 않았거나, 계획 도착보다 한참 지나면 끔 (배터리 보호) */
    private fun autoShouldStop(t: StationTracker): Boolean {
        val now = System.currentTimeMillis()
        if (t.awaitingFirstFix && now - autoStartedAt > AUTO_NO_MOVE_MS) return true
        return baselineArrivalWall > 0 && now > baselineArrivalWall + AUTO_OVERTIME_MS
    }

    private var boardKey = ""
    private var recordedBoardAt: Long? = null
    private var trackingStartedAt = 0L

    /** 첫 버스 탑승을 확인하면 기록하고 알람을 다시 예약 (내일 알람부터 그 버스 시각 반영) */
    private fun maybeRecordBoard() {
        val t = tracker ?: return
        val at = t.watchedBoardAt ?: return
        if (boardKey.isEmpty() || at == recordedBoardAt) return
        // 추적 시작 뒤 2시간 안의 탑승만 (오래 켜 둔 추적의 엉뚱한 기록 방지)
        if (at < trackingStartedAt - 10 * 60_000L || at - trackingStartedAt > 2 * 3600_000L) return
        recordedBoardAt = at
        val wall = System.currentTimeMillis() - (SystemClock.elapsedRealtime() - at)
        BoardLog.record(this, boardKey, wall, t.watchedBoardInferred)
        tripBoardLog = boardKey to wall
        runCatching { DepartureAlarm.schedule(this) }
    }

    private fun onProgress() {
        maybeRecordBoard()
        val r = route ?: return
        val t = tracker ?: return
        val idx = t.currentIndex
        val remaining = t.remaining
        val current = r.stops[idx].station.name
        val sound = prefs.soundEnabled

        // 지하철 탑승 중 GPS가 끊기면 가속도 정차 세기를 켬
        motion?.setTrainStopDetection(!t.awaitingFirstFix && t.isSubwayRide(idx))

        // 남은 시간: 시간 계획 기준 × 오늘 실제 속도
        // 오늘 속도는 '지금 타고 있는 탈것'의 남은 구간에만 (버스가 막혀도 지하철은 계획대로)
        val pace = t.activePace
        val parts = built?.remainingParts(idx, legs(), pace ?: 1.0, t.paceRideIndex)
        // 지금 지점부터 계획 (이번 구간에서 이미 지나온 시간은 updateSchedule 에서 매번 뺌)
        remainBase = parts?.sumOf { it.second }
            ?: (r.estimateSeconds(idx, legs()) * (pace ?: 1.0)).toInt()
        val remainSec = liveRemain(t)
        val partsText = parts.orEmpty().filter { it.second >= 30 }.joinToString(" · ") { (item, sec) ->
            val icon = when (item.kind) {
                com.daitday.subwayalarm.data.TimeItem.Kind.RIDE -> if (item.isBus) "🚌" else "🚇"
                com.daitday.subwayalarm.data.TimeItem.Kind.WAIT -> "⏳"
                else -> "🚶"
            }
            // 근거: 기본 추정과 다르면 무엇으로 바뀐 값인지 (직접 입력 / 🤖 보정)
            val def = Math.round(item.estimateSec / 60.0).toInt()
            val basis = if (item.kind == com.daitday.subwayalarm.data.TimeItem.Kind.RIDE && legs()[item.key] != null && legs()[item.key] != def) {
                if (prefs.legMinutes()[item.key] == legs()[item.key]) " (직접 입력, 기본 ${def}분)" else " (🤖 보정, 기본 ${def}분)"
            } else ""
            "$icon ${item.label} ${Math.round(sec / 60.0)}분$basis"
        }
        TrackingState.update {
            it.copy(
                currentIndex = idx, estimated = t.estimated, arrived = remaining == 0 && !t.estimated,
                awaitingFirstFix = t.awaitingFirstFix, remainingSec = remainSec, paceRatio = pace, trainStops = t.trainStops, remainParts = partsText, stopNote = listOf(t.lastStopNote, t.holdNote).filter { it.isNotEmpty() }.joinToString(" / "),
            )
        }
        updateSchedule()
        TrackingState.state.value.let { s ->
            val st = "#$idx ${current}${if (t.estimated) "(추정)" else ""} 출발대기=${t.awaitingFirstFix} 남은 ${remainSec / 60}분 " +
                "도착예정 ${s.etaWallMs?.let { hhmm(it) } ?: "-"} 계획대비 ${s.scheduleDeltaSec?.let { it / 60 } ?: "-"}분" +
                (pace?.let { " 속도x${"%.2f".format(it)}" } ?: "") + (t.holdNote.takeIf { it.isNotEmpty() }?.let { " · $it" } ?: "")
            if (st != lastLoggedState) { lastLoggedState = st; log("진행: $st") }
        }

        // 추적 알림 갱신
        val text = if (t.awaitingFirstFix) "출발 감지 중 · ${r.stops[0].station.name}에서 타면 자동으로 추적해요"
        else if (remaining == 0) "도착: ${r.to.name}"
        else "현재 ${current}${if (t.estimated) "(추정)" else ""} · ${remaining}정거장 · ${formatDuration(remainSec)} 남음"
        NotificationManagerCompat.from(this).let { nm ->
            if (Notifications.canPost(this)) {
                try { nm.notify(Notifications.ID_TRACKING, Notifications.tracking(this, "${r.from.name} → ${r.to.name}", text)) } catch (_: SecurityException) {}
            }
        }

        // 하차 알림: 다음에 내려야 할 지점(지하철→버스 환승역 또는 최종 목적지) 기준
        val legEnd = r.legEnds().firstOrNull { it >= idx } ?: r.stops.lastIndex
        // 지하에서 시간으로만 추정 중이면 '빠를 수도 있는' 위치로 알림 (늦게 깨우면 못 내림)
        val safeIdx = t.safeIndex(SystemClock.elapsedRealtime()).coerceAtMost(legEnd)
        val rem = legEnd - maxOf(idx, safeIdx)
        val isFinal = legEnd == r.stops.lastIndex
        val target = r.stops[legEnd].station
        val unit = if (target.isBus) "정류장" else "역"
        val k = "leg$legEnd"
        val est = if (t.estimated || safeIdx > idx) " (예상)" else ""
        // GPS 확인 전에는 하차 알림을 하지 않음 (걷기·대기 중 오알림 방지)
        if (t.awaitingFirstFix) return
        when {
            // 시간 추정으로만 내릴 곳에 '도착'한 경우: 확정 알람 대신 확인 요청. GPS가 확인하면 그때 확정 알람.
            rem == 0 && (t.estimated || safeIdx > idx) -> {
                // 빠른 열차 대비로 일찍 깨운 뒤, 보통 속도 추정으로도 도착할 때 한 번 더 (다시 잠들어 지나치지 않게)
                if (idx >= legEnd && firedAlerts.contains("$k-early") && firedAlerts.add("$k-est2")) {
                    log("시간 추정으로 '${target.name}' 도착 예상 (두 번째 알림)")
                    TripAlerts.estimatedArrival(this, target.name, sound, unit, second = true)
                    return
                }
                if (firedAlerts.add("$k-est")) {
                    if (idx < legEnd) firedAlerts += "$k-early"
                    firedAlerts += listOf("$k-1", "$k-2")
                    estAlertAt[k] = SystemClock.elapsedRealtime()
                    log("시간 추정으로 '${target.name}' 곧 도착 알림")
                    TripAlerts.estimatedArrival(this, target.name, sound, unit)
                }
                return
            }
            rem == 0 && firedAlerts.add("$k-0") -> {
                firedAlerts += listOf("$k-1", "$k-2")
                // 시간 추정으로 이미 '곧 도착'을 알렸고 한참(3분+) 지나서야 GPS로 확인 = 이미 내려서 걸어가는 중
                // → 큰 도착 알람 대신 조용히 기록만 (목적지에 다 와서 갑자기 알람이 울리던 문제)
                val lateConfirm = estAlertAt[k]?.let { SystemClock.elapsedRealtime() - it > LATE_CONFIRM_MS } == true
                // 마지막에 닿은 시각: 늦게 확인됐으면 '곧 도착' 추정 시각 (그 사이는 이미 내려서 걸은 시간)
                if (isFinal) finalReachedAt = if (lateConfirm) estAlertAt[k] else SystemClock.elapsedRealtime()
                log("GPS로 '${target.name}' 도착 확인 (최종=$isFinal, 추정 알림 뒤 늦은 확인=$lateConfirm)")
                if (isFinal) {
                    if (lateConfirm) Notifications.alert(this, "${target.name} 도착 확인", "GPS로 도착을 확인했어요. 기록에 남겼어요.", arrival = false)
                    else TripAlerts.arrived(this, target.name, sound, unit)
                    finishAfterArrival()
                } else {
                    val next = r.stops[legEnd + 1]
                    val title = if (target.isBus) "${target.name} 정류장에서 내리세요" else "${target.name}역에서 내리세요"
                    val text = if (next.station.isBus) "${next.station.name} 정류장에서 ${next.line.short}번 버스로 갈아타세요"
                    else "${next.station.name}역에서 ${next.line.name}을 타세요"
                    TripAlerts.alightTransfer(this, title, text, sound)
                }
                return
            }
            rem == 1 && prefs.alertOneBefore && firedAlerts.add("$k-1") -> {
                firedAlerts += "$k-2"
                TripAlerts.oneBefore(this, target.name, unit, current, est, sound)
                return
            }
            rem == 2 && prefs.alertTwoBefore && firedAlerts.add("$k-2") -> {
                TripAlerts.twoBefore(this, target.name, current, est, sound, unit)
                return
            }
        }

        // 지하철 노선끼리 갈아타는 환승역 직전 알림
        if (true) { // 환승 알림은 항상 켬 (설정 단순화)
            val next = idx + 1
            if (next < r.stops.lastIndex) {
                val stop = r.stops[next]
                val from = stop.transferFrom
                if (from != null && !stop.station.isBus && !stop.walkBefore && !from.id.startsWith("bus:") && firedAlerts.add("transfer-$next")) {
                    TripAlerts.alightTransfer(this, "다음 역 ${stop.station.name}에서 환승", "${from.name}에서 ${stop.line.name}으로 갈아타세요", sound)
                }
            }
        }
    }

    /**
     * 계획 시각표 정하기 — 계획 도착 시각은 '상수'입니다.
     *  - 약속(도착 목표) 기준: 계획 도착 = 약속 − 여유. 경로를 고쳐도, 추적을 다시 시작해도 그대로.
     *  - 그 밖(나가는 시각 기준·지금 출발): 처음 추적을 시작할 때 계획 도착을 정해 저장하고,
     *    같은 이동 중에(4시간 안, 도착 전) 다시 시작하면 저장해 둔 값을 그대로 씀.
     * 다시 시작한 경우([resumed])에는 이미 가는 중일 수 있으니, GPS로 위치를 확인하기 전에는 차이를 말하지 않음.
     */
    private fun setupSchedule(b: BuiltPlan?, overrides: Map<String, Int>, waits: DoubleArray) {
        val now = System.currentTimeMillis()
        val total = (b?.totalSeconds(overrides) ?: 0) * 1000L
        val preBoard = (b?.homeWalkSeconds(overrides) ?: 0) * 1000L + (waits.getOrElse(0) { 0.0 } * 1000).toLong()
        val zone = java.time.ZoneId.systemDefault()
        val minute = prefs.planMinuteOfDay
        val saved = prefs.tripBaseline?.takeIf { it[4] == 0L && now - it[0] < TRIP_MAX_MS && now < it[1] + 90 * 60_000L }
        resumed = saved != null

        var arrival: Long? = null
        var appointment: Long? = null
        // ⏰ 도착 시각이 없는 경로(퇴근·귀가)는 🛏 하차 지킴이만: 계획·목표 비교를 하지 않음
        tripDeadline = !oneShot && prefs.favorites().firstOrNull { it.id == tripFavId }?.hasDeadline() ?: (prefs.planByArrival && minute >= 0)
        if (!tripDeadline) {
            appointmentWall = null; plannedArrivalWall = 0L; baselineArrivalWall = 0L; fixedReadyWall = null
            plannedStartWall = now
            log("하차 지킴이 모드 (도착 시각 없는 경로): 목표 비교 없이 내릴 곳 알림만")
            return
        }
        // 1) 약속 기준: 가장 가까운 약속(1시간 지난 것 ~ 5시간 뒤) = 고정
        if (prefs.planByArrival && minute >= 0) {
            val today = java.time.LocalDate.now()
            val best = listOf(today.minusDays(1), today, today.plusDays(1))
                .map { it.atTime(minute / 60, minute % 60).atZone(zone).toInstant().toEpochMilli() }
                .filter { it - now in -60 * 60_000L..5 * 3600_000L }
                .minByOrNull { kotlin.math.abs(it - now) }
            if (best != null) { appointment = best; arrival = best - prefs.bufferMinutes * 60_000L }
        }
        // 2) 같은 이동을 다시 시작: 처음 정한 계획 그대로
        if (arrival == null && saved != null) {
            arrival = saved[1]
            appointment = saved[3].takeIf { it > 0 }
        }
        // 3) 나가는 시각 지정 (지금과 1시간 이내)
        if (arrival == null && !prefs.planByArrival && minute >= 0) {
            val today = java.time.LocalDate.now()
            val best = listOf(today.minusDays(1), today, today.plusDays(1))
                .map { it.atTime(minute / 60, minute % 60).atZone(zone).toInstant().toEpochMilli() }
                .minByOrNull { kotlin.math.abs(it - now) }!!
            if (kotlin.math.abs(best - now) <= 60 * 60_000L) arrival = best + total
        }
        // 4) 지금 출발
        val fixedArrival = arrival ?: (now + total)
        // 🎯 도착 목표는 사용자가 정한 값 그대로 (화면·기록 기준)
        plannedArrivalWall = fixedArrival
        // 🏢 퇴근형: 나설 수 있는 시각(퇴근) + 평소 나서는 지연보다 일찍 나서는 계획은 없음
        //   → '현실적인 계획'(진행 판단 기준) = 그 시각에 나서서 도착하는 시각. 목표보다 늦으면 그 차이를 알려줌
        var baseline = fixedArrival
        fixedReadyWall = null
        readyWallFor(fixedArrival - total)?.let { rw ->
            fixedReadyWall = rw
            val earliest = rw + total
            if (earliest > fixedArrival) {
                baseline = earliest
                // 약속과 목표는 같은 기준: 여유(약속 − N분)를 다 못 지키면 허용되는 만큼만 → 목표 = 가장 빠른 도착(약속을 넘지 않는 선)
                plannedArrivalWall = appointment?.let { minOf(earliest, it) } ?: earliest
            }
        }
        baselineArrivalWall = baseline
        originalGoalWall = fixedArrival
        plannedTotalMs = total
        plannedStartWall = baseline - total
        appointmentWall = appointment
        // 계획상 탈 시각: 처음 정한 값 유지 (경로가 바뀌면 고정 도착에서 거꾸로)
        plannedBoardWall = if (saved != null && saved[1] == fixedArrival) saved[2] else plannedStartWall + preBoard
        prefs.tripBaseline = longArrayOf(saved?.get(0) ?: now, fixedArrival, plannedBoardWall, appointment ?: 0L, 0L)
        lastNotifiedMin = null
    }

    /** ⏰ 이번 이동이 도착 시각이 있는 경로인지 (false = 🛏 하차 지킴이만) */
    private var tripDeadline = true
    /** 🔔 일회성 하차 알람 (탈 때 물어보기) */
    private var oneShot = false

    /** 원래 🎯 목표(약속 − 여유)와 계획 소요 — 퇴근형 제약을 풀 때 되돌림 */
    private var originalGoalWall = 0L
    private var plannedTotalMs = 0L

    /** 위치로 잰 실제 나선 시각 (벽시계 ms, 모르면 null) */
    private fun departEstimate(t: StationTracker): Long? {
        val now = System.currentTimeMillis(); val nowEl = SystemClock.elapsedRealtime()
        return departFrom(t) { el -> now - (nowEl - el) }
    }

    /**
     * 🚶 실제로 나선 시각 = 첫 승차 구간에서 가까이 확인된 지점 시각 − (나서서 거기까지의 계획 시간).
     * 처음 잡힌 지점과 그 바로 다음 지점(2정거장 안)으로 각각 계산해 더 늦은 값을 씀:
     *  집이 첫 정류장 근처면 집에 있을 때부터 '정류장 도착'으로 잡혀 추적을 켠 때 나선 것처럼 기록되던 문제
     *  → 다음 정류장에 닿은 시각으로 거꾸로 재면 실제로 탄 차 기준의 출발이 나와요.
     */
    private fun departFrom(t: StationTracker, toWall: (Long) -> Long): Long? {
        val b = built ?: return null
        val ov = legs()
        val firstRideEnd = b.items.firstOrNull { it.kind == com.daitday.subwayalarm.data.TimeItem.Kind.RIDE }?.end ?: 0
        val seen = t.firstSeen.filterKeys { it <= firstRideEnd }.toSortedMap()
        val first = seen.keys.firstOrNull() ?: return null
        fun est(i: Int): Long {
            val before = b.homeWalkSeconds(ov) + (b.remainingSeconds(0, ov) - b.remainingSeconds(i, ov)).coerceAtLeast(0)
            return toWall(seen[i]!!) - before * 1000L
        }
        val next = seen.keys.firstOrNull { it > first && it <= first + 2 }
        return if (next != null) maxOf(est(first), est(next)) else est(first)
    }

    /** 🏢 퇴근형이면 이번 퇴근의 '나설 수 있는 시각'(벽시계 ms) */
    private var fixedReadyWall: Long? = null

    private fun readyWallFor(now: Long): Long? {
        val fav = prefs.favorites().firstOrNull { it.id == tripFavId }
        val readyMin = fav?.readyMinute ?: prefs.planReady.takeIf { it >= 0 && tripFavId < 0 } ?: return null
        val userDelay = fav?.readyDelay ?: prefs.planReadyDelay
        val learned = com.daitday.subwayalarm.data.Habit.fixedDelay(this, tripFavId)
        val m = readyMin + maxOf(userDelay, learned)
        // [now] = 계획상 나서야 할 시각. 그 뒤 3시간 안의 '나설 수 있는 시각'만 반영
        //   (아침 경로에 남은 퇴근 18:30 때문에 '계획보다 640분 빠름'·'약속에 626분 늦어요'가 나오던 문제)
        val zone = java.time.ZoneId.systemDefault()
        val today = java.time.LocalDate.now()
        return listOf(today.minusDays(1), today, today.plusDays(1))
            .map { it.atStartOfDay(zone).toInstant().toEpochMilli() + m * 60_000L }
            .firstOrNull { it >= now && it <= now + 3 * 3600_000L }
    }

    /** 도착하면 이번 이동의 고정 계획을 끝냄 (다음 이동은 새 계획) */
    private fun closeTrip() {
        prefs.tripBaseline?.let { prefs.tripBaseline = it.copyOf().also { a -> a[4] = 1L } }
    }

    private fun hhmm(ms: Long): String =
        java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).toLocalTime().let { "%02d:%02d".format(it.hour, it.minute) }

    /**
     * 계획 대비 차이 계산 + 알림.
     * 예상 도착 = 지금 + (현재 위치부터 남은 시간 × 오늘 실제 속도), 차이 = 예상 도착 − 고정된 계획 도착.
     * 출발 감지 전(처음 시작일 때만)에는 '계획상 탈 시각'이 얼마나 지났는지로 계산.
     * 2분 이상 차이 나면 알리고, 그 뒤로는 3분 이상 더 바뀌거나 늦음↔빠름이 바뀔 때만 다시 알림.
     */
    /** 마지막으로 계산한 '지금 지점부터 남은 계획 시간'(초) */
    private var remainBase = 0

    /** 남은 시간 = 지금 지점부터 계획 − 이번 구간에서 이미 지나온 시간 (매 틱 다시 계산해서 다음 역 확인 전에도 자연스럽게 줄어듦) */
    private fun liveRemain(t: StationTracker): Int =
        (remainBase - t.spentInCurrentSec(SystemClock.elapsedRealtime())).toInt().coerceAtLeast(0)

    /** 지금 늦어지는 이유 (알림용 한 줄) */
    private fun lateReason(t: StationTracker): String {
        val r = route ?: return "예상보다 오래 걸려요"
        val here = r.stops.getOrNull(t.currentIndex)?.station?.name.orEmpty()
        return when {
            t.awaitingFirstFix -> "아직 출발이 확인되지 않았어요 (안내보다 늦게 나섬)"
            t.holdNote.contains("기다리는") -> "${here}에서 계획보다 오래 기다리고 있어요 (버스가 늦게 옴)"
            (t.activePace ?: 1.0) >= 1.1 -> "지금 탄 ${if (r.stops[t.currentIndex].station.isBus) "버스" else "차"}가 계획보다 ${Math.round(((t.activePace ?: 1.0) - 1) * 100)}% 느려요 (정체)"
            t.estimated && !r.stops[t.currentIndex].station.isBus -> "지하철 구간이라 위치를 시간으로 추정 중 · 앞 구간에서 늦어졌어요"
            else -> "$here 까지 오는 동안 계획보다 늦어졌어요"
        }
    }

    private fun updateSchedule() {
        val r = route ?: return
        val t = tracker ?: return
        if (plannedArrivalWall == 0L) return
        val now = System.currentTimeMillis()
        val remainSec = liveRemain(t)
        if (remainSec != TrackingState.state.value.remainingSec) TrackingState.update { it.copy(remainingSec = remainSec) }
        // 🏢 퇴근형인데 실제로는 '나설 수 있는 시각'보다 일찍 나섰으면 그 제약은 의미 없음
        //   → 원래 🎯 목표 기준으로 판단 (예: 18:50 기준 '가장 빨라도 20:15·계획보다 17분 빠름' 대신 목표 20:00 대비 2분 빠름)
        fixedReadyWall?.let { rw ->
            if (!t.awaitingFirstFix) {
                val dep = departEstimate(t) ?: now.takeIf { it < rw }
                if (dep != null && dep < rw - 60_000L) {
                    log("퇴근형: ${hhmm(dep)}에 이미 출발(나설 수 있는 시각 ${hhmm(rw)}보다 일찍) → 원래 목표 ${hhmm(originalGoalWall)} 기준")
                    fixedReadyWall = null
                    plannedArrivalWall = originalGoalWall
                    baselineArrivalWall = originalGoalWall
                    plannedStartWall = originalGoalWall - plannedTotalMs
                    lastNotifiedMin = null
                }
            }
        }
        val deltaMs: Long? = if (t.awaitingFirstFix) {
            // 다시 시작한 경우엔 이미 타고 있을 수 있어 위치 확인 전까지 판단하지 않음
            if (resumed) null else (now - plannedBoardWall).takeIf { it > 0 }
        } else {
            now + remainSec * 1000L - baselineArrivalWall
        }
        val eta = if (deltaMs != null) baselineArrivalWall + deltaMs else baselineArrivalWall
        val slack = appointmentWall?.let { ((it - eta) / 1000).toInt() }
        TrackingState.update { it.copy(scheduleDeltaSec = deltaMs?.let { d -> (d / 1000).toInt() }, slackSec = slack, etaWallMs = eta, plannedArrivalMs = plannedArrivalWall,
                fixedLateMin = ((baselineArrivalWall - plannedArrivalWall) / 60_000L).toInt().coerceAtLeast(0), fixedReadyMs = fixedReadyWall,
                bufferWantMin = if (appointmentWall != null) prefs.bufferMinutes else 0,
                bufferGotMin = appointmentWall?.let { ((it - plannedArrivalWall) / 60_000L).toInt().coerceAtLeast(0) } ?: 0) }
        // 마지막 역(추정 포함)에 닿은 뒤로는 '늦어지고 있어요' 알림·진동을 하지 않음
        if (deltaMs == null || t.remaining == 0) return
        // 🏢 퇴근형: 아직 안 나섰으면 재촉하지 않고, 퇴근 시각 10분 뒤에 한 번만 '지금 나서면 몇 시 도착'
        fixedReadyWall?.let { rw ->
            if (t.awaitingFirstFix) {
                if (now >= rw + 10 * 60_000L && firedAlerts.add("fixed-wait")) {
                    val eta = now + (built?.totalSeconds(legs()) ?: 0) * 1000L
                    Notifications.schedule(
                        this, "🏢 퇴근 시간이 지났어요",
                        "지금 나서면 ${hhmm(eta)} 도착 예정" + (appointmentWall?.let { a -> if (eta > a) " · 약속에 ${(eta - a) / 60_000}분 늦을 수 있어요" else " · 약속까지 여유 ${(a - eta) / 60_000}분" } ?: ""),
                    )
                    log("퇴근형: 퇴근 10분 뒤 아직 출발 전 → 안내 1회")
                }
                return
            }
        }

        val min = (deltaMs / 60_000L).toInt()   // 0쪽으로 버림
        val last = lastNotifiedMin
        val left = ((eta - now) / 60_000L).coerceAtLeast(0)
        val detail = "도착 예정 ${hhmm(eta)} (🎯 목표 ${hhmm(plannedArrivalWall)}" +
            (if (baselineArrivalWall > plannedArrivalWall + 60_000) " · 퇴근 시각 기준 ${hhmm(baselineArrivalWall)}" else "") + ") · 남은 시간 ${left}분" +
            (slack?.let { s -> if (s >= 0) " · 약속까지 여유 ${s / 60}분" else " · 약속에 ${(-s + 59) / 60}분 늦을 수 있어요" } ?: "")
        when {
            kotlin.math.abs(min) < 2 -> {
                if (last != null && kotlin.math.abs(last) >= 2) {
                    Notifications.schedule(this, "⏱ 다시 계획대로 가고 있어요", detail)
                    lastNotifiedMin = 0
                }
            }
            last == null || kotlin.math.abs(min - last) >= 3 || (min > 0) != (last > 0) -> {
                val title = when {
                    t.awaitingFirstFix -> "⏱ 출발이 계획보다 ${min}분 늦어지고 있어요"
                    min > 0 -> "⏱ 계획보다 ${min}분 늦어지고 있어요"
                    else -> "⏱ 계획보다 ${-min}분 빨리 가고 있어요"
                }
                Notifications.schedule(this, title, if (min > 0) "왜: ${lateReason(t)} · $detail" else detail)
                log("알림: $title · $detail" + if (slack != null && slack < 0) " (진동)" else "")
                // 약속에 늦을 상황이면 진동으로 확실히 알림
                // 아직 안 나섰는데 나설 시각이 2분 넘게 지났어도 진동 (출발부터 늦지 않게)
                if ((slack != null && slack < 0) || (t.awaitingFirstFix && min >= 2)) AlarmPlayer.short(this, false)
                lastNotifiedMin = min
            }
        }
        if (r.stops.isEmpty()) return
    }

    /**
     * 개발자 모드: 도착 알람 시뮬레이션. 실제 추적과 같은 포그라운드 서비스 안에서
     * [delay]초 뒤 2정거장 전 → 5초 → 1정거장 전 → 5초 → 도착 알람을 실제 함수로 울립니다. 화면을 꺼 두고 확인할 수 있어요.
     */
    private fun simulateArrival(intent: Intent) {
        if (route != null) return   // 실제 추적 중에는 하지 않음
        val names = intent.getStringArrayExtra(EXTRA_SIM_NAMES)?.takeIf { it.size >= 3 } ?: arrayOf("○○", "△△", "도착역")
        val delaySec = intent.getIntExtra(EXTRA_SIM_DELAY, 0).coerceIn(0, 600)
        val unit = intent.getStringExtra(EXTRA_SIM_UNIT) ?: "역"
        val sound = prefs.soundEnabled
        try {
            ServiceCompat.startForeground(
                this, Notifications.ID_TRACKING,
                Notifications.tracking(this, "🧪 도착 알람 테스트", "${delaySec}초 뒤 '${names[2]}' 2정거장 전 알림부터 시작해요"),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0,
            )
        } catch (_: Exception) {
            stopSelf(); return
        }
        AlarmPlayer.stop(this)
        tickJob?.cancel()
        tickJob = scope.launch {
            delay(delaySec * 1000L)
            TripAlerts.twoBefore(this@TrackingService, names[2], names[0], "", sound, unit)
            delay(SIM_STEP_MS)
            TripAlerts.oneBefore(this@TrackingService, names[2], unit, names[1], "", sound)
            delay(SIM_STEP_MS)
            TripAlerts.arrived(this@TrackingService, names[2], sound, unit)
            delay(ARRIVAL_HOLD_MS)
            ServiceCompat.stopForeground(this@TrackingService, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private var tripFavId = -1L

    /** 이 경로·오늘 요일에 쓸 구간 시간 (직접 입력 + 🤖 요일별 보정) */
    private fun legs(): Map<String, Int> = com.daitday.subwayalarm.data.Calibrator.legsFor(
        this, tripFavId, java.time.LocalDate.now().dayOfWeek.value, prefs.legMinutes(),
    )
    private var tripApplied = 0

    /** 🤖 도착하면 '🎯 목표보다 몇 분 늦었/빨랐는지'를 그 경로의 예측 학습 데이터로 기록 */
    private fun recordTripOutcome() {
        if (tripFavId < 0) return
        if (!tripDeadline) { recordSegmentsOnly(); return }
        if (appointmentWall == null || plannedArrivalWall == 0L) return
        val now = System.currentTimeMillis()
        val nowEl = SystemClock.elapsedRealtime()
        fun wall(el: Long) = now - (nowEl - el)
        val today = java.time.LocalDate.now()
        val b = built
        val t = tracker
        val r0 = route
        val ov = legs()
        // 🎯 목적지 도착 = 마지막 역에 닿은 시각 + 내려서 걷는 계획 시간
        //   (예전: 추적이 끝난 시각 = 늦게 잡힌 GPS·10분 뒤 자동 종료 시각이라 늦게 기록됨)
        val lastEl = finalReachedAt ?: t?.reachedLastAt ?: estAlertAt[r0?.let { "leg${it.stops.lastIndex}" }] ?: nowEl
        val endWalkMs = if (b != null && r0 != null) b.remainingSeconds(r0.stops.lastIndex, ov) * 1000L else 0L
        val destArrival = wall(lastEl) + endWalkMs
        val arriveDelay = Math.round((destArrival - plannedArrivalWall) / 60_000.0).toInt().coerceIn(-60, 90)
        // 📍 실패의 기준은 약속 시각: 약속 전에 도착했으면 '늦음'으로 배우지 않음 (🎯 일찍 도착 여유를 못 채운 건 벌점 아님)
        val apptDelay = appointmentWall?.let { Math.round((destArrival - it) / 60_000.0).toInt().coerceIn(-90, 90) } ?: arriveDelay
        val learnDelay = if (apptDelay > 0) apptDelay else arriveDelay.coerceAtMost(0)
        // 🚶 실제로 나선 시각 = 처음 가까이서 확인된 승차 지점 시각 − (나서서 거기까지 계획 시간)
        //   (예전: 추적을 시작한 시각 = 자동 추적은 나서기 전에 켜져서 '출발 −44분'·소요 122분처럼 엉터리)
        val departWall: Long? = if (b != null && t != null) departFrom(t) { el -> wall(el) } else null
        // 🧴 아침 준비 시간 학습도 '추적을 켠 시각'이 아니라 실제로 나선 시각 기준으로
        departWall?.let { prefs.recordRealLeave(it) }
        val startedAt = prefs.tripBaseline?.getOrNull(0) ?: now
        // 위치로 못 잡았으면: 직접 시작한 추적은 시작 시각, 자동 추적은 모름(계획대로 나섰다고 봄)
        val departUsed = departWall ?: if (!autoStarted) startedAt else null
        val leaveDelay = departUsed?.let { Math.round((it - plannedStartWall) / 60_000.0).toInt().coerceIn(-60, 60) } ?: 0
        // 구간별 계획 vs 실제: 타는 곳 도착 → 내리는 곳 도착 (가까이서 확인된 시각만)
        val segs = mutableListOf<com.daitday.subwayalarm.data.Predictor.Seg>()
        var plannedTotal = -1
        if (b != null && t != null) {
            plannedTotal = Math.round(b.totalSeconds(ov) / 60.0).toInt()
            val times = t.firstSeen.toMutableMap()
            // 마지막은 GPS로 확인된 때만 (시간 추정이면 계획을 그대로 되받아 적는 셈이라 제외)
            if (finalReachedAt != null && estAlertAt[r0?.let { "leg${it.stops.lastIndex}" }] == null) r0?.stops?.lastIndex?.let { times.putIfAbsent(it, finalReachedAt!!) }
            b.items.forEachIndexed { i, item ->
                if (item.kind != com.daitday.subwayalarm.data.TimeItem.Kind.RIDE) return@forEachIndexed
                val s0 = times[item.start] ?: return@forEachIndexed
                val e0 = times[item.end] ?: return@forEachIndexed
                if (e0 <= s0) return@forEachIndexed
                val waitItem = b.items.getOrNull(i - 1)?.takeIf { it.kind == com.daitday.subwayalarm.data.TimeItem.Kind.WAIT }
                val pw = waitItem?.let { b.itemSeconds(it, ov) } ?: 0
                val pr = b.itemSeconds(item, ov)
                segs += com.daitday.subwayalarm.data.Predictor.Seg(
                    item.key, "${item.label} ${item.detail.substringBefore(" ·")}".trim().take(40), waitItem?.key.orEmpty(),
                    Math.round((pw + pr) / 60.0).toInt(), Math.round((e0 - s0) / 60_000.0).toInt(), Math.round(pw / 60.0).toInt(),
                )
            }
        }
        val actualTotal = departUsed?.let { Math.round((destArrival - it) / 60_000.0).toInt() } ?: -1
        log("이동 기록: 출발 지연 ${leaveDelay}분 · 목표 대비 ${arriveDelay}분 · 약속 대비 ${apptDelay}분 (학습 ${learnDelay}분) · 소요 계획 ${plannedTotal}분/실제 ${actualTotal}분 · 구간 ${segs.joinToString { "${it.label} ${it.planned}→${it.actual}" }}")
        com.daitday.subwayalarm.data.Predictor.record(
            this, tripFavId,
            com.daitday.subwayalarm.data.Predictor.Trip(
                today.toEpochDay(), today.dayOfWeek.value, DepartureAlarm.weatherKindFor(prefs, tripFavId, today),
                leaveDelay, learnDelay, tripApplied, segs, plannedTotal, actualTotal.takeIf { plannedTotal > 0 } ?: -1,
            ),
        )
        // 🤖 3번 이상 모인 구간은 실제에 맞춰 구간 시간 보정
        val changes = com.daitday.subwayalarm.data.Calibrator.run(
            this, tripFavId, prefs.legMinutes(),
            rideDefault = { key -> b?.items?.firstOrNull { it.key == key }?.let { Math.round(b.itemSeconds(it, emptyMap()) / 60.0).toInt() } },
        )
        val name = prefs.favorites().firstOrNull { it.id == tripFavId }?.title ?: "이 경로"
        // 🛡 목표보다 늦었으면 원인을 따져 '다음부터 이만큼 일찍' 조건을 경로에 붙임 (넉넉했으면 줄임)
        val calibratedMin = changes.filter { it.dow == com.daitday.subwayalarm.data.Calibrator.ALL || it.dow == today.dayOfWeek.value }
            .sumOf { (it.to - it.fromShown).coerceAtLeast(0) }
        val segOver = com.daitday.subwayalarm.data.Calibrator.usable(
            segs, com.daitday.subwayalarm.data.Predictor.trips(this, tripFavId).flatMap { it.segs },
        ).map { it.label to (it.actual - it.planned) }
        // 🚪 출발 습관: 위치로 나선 시각을 잰 날만 기록. 늦게 나선 건 '알람 먼저'로 막고, 🛡 조건은 이동 중 늦어진 것만
        val departLate = if (departWall != null) leaveDelay else 0
        if (departWall != null) {
            val wakeLate = com.daitday.subwayalarm.data.Habit.wakeLateToday(this, tripFavId)
            val before = com.daitday.subwayalarm.data.Habit.shiftMin(this, tripFavId)
            // 늦게 나서도 약속 전에 도착했으면 습관 벌점 없음
            com.daitday.subwayalarm.data.Habit.record(this, tripFavId, today, if (apptDelay > 0 || fixedReadyWall != null) leaveDelay else leaveDelay.coerceAtMost(0), wakeLate)
            val after = com.daitday.subwayalarm.data.Habit.shiftMin(this, tripFavId)
            log("출발 습관: 오늘 ${leaveDelay}분 (기상 ${wakeLate ?: "-"}분 늦음) · 알람 먼저 ${before}→${after}분")
            if (fixedReadyWall != null) {
                // 🏢 퇴근형: 늦게 나선 걸 탓하지 않고, 평소 퇴근 후 나서는 시간을 배워 도착 예정에 반영
                val fd = com.daitday.subwayalarm.data.Habit.fixedDelay(this, tripFavId)
                if (fd >= 2) Notifications.schedule(
                    this, "🏢 '$name' 퇴근 후 평소 ${fd}분 뒤에 나서요",
                    "다음 퇴근부터 도착 예정과 자동 추적을 그만큼 늦춰서 계산할게요",
                )
            } else if (leaveDelay >= 2 && apptDelay > 0) {
                Notifications.schedule(
                    this, "🚪 '$name' 안내보다 ${leaveDelay}분 늦게 나섰어요",
                    "원인: ${com.daitday.subwayalarm.data.Habit.cause(leaveDelay, wakeLate)}. " +
                        (if (after > 0) "다음부터 기상·나서기 알람을 ${after}분 먼저 울려서 제때 나서게 할게요" else "다음엔 알람에 맞춰 나서 볼까요?"),
                )
            } else if (before > after) {
                Notifications.schedule(this, "🚪 '$name' 제때 나섰어요 👍", "알람을 먼저 울리는 시간을 ${before}→${after}분으로 줄였어요")
            }
        }
        val guard = com.daitday.subwayalarm.data.Guard.learn(
            this, tripFavId, name, today, DepartureAlarm.weatherKindFor(prefs, tripFavId, today),
            // 🏢 퇴근형은 나서는 시각을 당길 수 없으니 조건(더 일찍 나서기)을 만들지 않음
            late = if (fixedReadyWall != null) 0 else if (learnDelay > 0) (learnDelay - departLate.coerceAtLeast(0)).coerceAtLeast(0) else learnDelay, leaveDelay = 0, segOver = segOver, calibratedMin = calibratedMin,
        )
        if (guard != null) Notifications.schedule(this, guard.title, guard.text)
        else if (changes.isNotEmpty()) {
            Notifications.schedule(
                this, "🤖 '$name' 분석 → 구간 시간 보정",
                changes.joinToString(" · ") { "${com.daitday.subwayalarm.data.Calibrator.dowName(it.dow)} ${it.label} ${it.fromShown}→${it.to}분" } + " · 다음 알람부터 반영돼요",
            )
        }
        runCatching { DepartureAlarm.schedule(this) }   // 내일 알람부터 바로 반영
    }

    /** 🛏 하차 지킴이(도착 시각 없는 경로): 구간 시간만 배워서 도착 예정 정확도에 씀 (지각 판단·조건·출발 습관 없음) */
    private fun recordSegmentsOnly() {
        val b = built ?: return
        val t = tracker ?: return
        val r0 = route ?: return
        val ov = legs()
        val times = t.firstSeen.toMutableMap()
        if (finalReachedAt != null && estAlertAt["leg${r0.stops.lastIndex}"] == null) times.putIfAbsent(r0.stops.lastIndex, finalReachedAt!!)
        val segs = mutableListOf<com.daitday.subwayalarm.data.Predictor.Seg>()
        b.items.forEachIndexed { i, item ->
            if (item.kind != com.daitday.subwayalarm.data.TimeItem.Kind.RIDE) return@forEachIndexed
            val s0 = times[item.start] ?: return@forEachIndexed
            val e0 = times[item.end] ?: return@forEachIndexed
            if (e0 <= s0) return@forEachIndexed
            val waitItem = b.items.getOrNull(i - 1)?.takeIf { it.kind == com.daitday.subwayalarm.data.TimeItem.Kind.WAIT }
            val pw = waitItem?.let { b.itemSeconds(it, ov) } ?: 0
            val pr = b.itemSeconds(item, ov)
            segs += com.daitday.subwayalarm.data.Predictor.Seg(
                item.key, "${item.label} ${item.detail.substringBefore(" ·")}".trim().take(40), waitItem?.key.orEmpty(),
                Math.round((pw + pr) / 60.0).toInt(), Math.round((e0 - s0) / 60_000.0).toInt(), Math.round(pw / 60.0).toInt(),
            )
        }
        if (segs.isEmpty()) return
        val today = java.time.LocalDate.now()
        log("하차 지킴이 기록: 구간 ${segs.joinToString { "${it.label} ${it.planned}→${it.actual}" }}")
        com.daitday.subwayalarm.data.Predictor.record(
            this, tripFavId,
            com.daitday.subwayalarm.data.Predictor.Trip(today.toEpochDay(), today.dayOfWeek.value, "", 0, 0, 0, segs, -1, -1),
        )
        com.daitday.subwayalarm.data.Calibrator.run(
            this, tripFavId, prefs.legMinutes(),
            rideDefault = { key -> b.items.firstOrNull { it.key == key }?.let { Math.round(b.itemSeconds(it, emptyMap()) / 60.0).toInt() } },
        )
    }

    private fun finishAfterArrival() {
        log("도착 처리: 기록 저장·추적 종료")
        recordTripOutcome()
        motion?.stop(); motion = null
        fused.removeLocationUpdates(callback)
        tickJob?.cancel()
        tracker = null
        route = null
        built = null
        TrackingState.update { it.copy(active = false, arrived = true) }
        closeTrip()
        // 음성 안내 → 도착 알람이 이어서 울릴 동안 서비스를 잠깐 더 유지 (화면이 꺼져 있어도 끊기지 않게)
        scope.launch {
            delay(ARRIVAL_HOLD_MS)
            if (route == null) { ServiceCompat.stopForeground(this@TrackingService, ServiceCompat.STOP_FOREGROUND_REMOVE); stopSelf() }
        }
    }

    /** 이번 이동 중 남긴 기록 (경로를 벗어나면 되돌림) */
    private var tripBoardLog: Pair<String, Long>? = null
    private var tripLeaveAt = 0L

    /** 🧭 경로를 벗어남: 알리고, 이번 이동의 기록을 하나도 남기지 않고 추적을 멈춤 */
    private fun abandonTrip(why: String) {
        log("경로 이탈 → 추적 중단·기록 폐기 ($why)")
        tripBoardLog?.let { (k, at) -> BoardLog.removeDay(this, k, at) }
        if (tripLeaveAt > 0) prefs.undoLeave(tripLeaveAt)
        prefs.tripBaseline = null
        tripFavId = -1L
        Notifications.schedule(
            this, "🧭 경로를 벗어났어요",
            "${route?.let { "'${prefs.favorites().firstOrNull { f -> f.id == TrackingState.state.value.favId }?.title ?: "${it.from.name}→${it.to.name}"}'" } ?: "경로"}에서 벗어나 추적을 멈췄어요. " +
                "이번 이동은 정확하지 않아서 기록(도착·구간 시간·출발 습관·학습)을 남기지 않았어요. 다시 경로로 가면 [바로 시작]을 눌러 주세요.",
        )
        stopTracking()
    }

    /**
     * 🔋 화면이 꺼져도 CPU를 깨워 둠 (추적하는 동안만, 최대 4시간).
     * 지하에선 GPS가 안 와서 CPU를 깨울 게 없는데, 그러면 10초마다 도는 시간 추정이 멈춰
     * 잠든 사이 하차 알림이 늦게(또는 화면을 켤 때에야) 울릴 수 있었음.
     */
    private var cpuLock: android.os.PowerManager.WakeLock? = null

    private fun holdCpu() {
        runCatching {
            val pm = getSystemService(POWER_SERVICE) as android.os.PowerManager
            if (cpuLock == null) cpuLock = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "jigaknono:tracking").apply { setReferenceCounted(false) }
            cpuLock?.acquire(4 * 3600_000L)
        }.onFailure { log("CPU 깨우기 실패: ${it.message}") }
    }

    private fun releaseCpu() {
        runCatching { cpuLock?.takeIf { it.isHeld }?.release() }
    }

    private fun stopTracking() {
        log("추적 중지 (사용자/앱)")
        releaseCpu()
        motion?.stop(); motion = null
        fused.removeLocationUpdates(callback)
        tickJob?.cancel()
        tracker = null
        route = null
        built = null
        AlarmPlayer.stop(this)
        TrackingState.update { TrackingSnapshot() }
        stopSelfSafely()
    }

    private fun stopSelfSafely() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun hasLocationPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    override fun onDestroy() {
        releaseCpu()
        motion?.stop(); motion = null
        fused.removeLocationUpdates(callback)
        scope.cancel()
        TrackingState.update { it.copy(active = false) }
        super.onDestroy()
    }

    companion object {
        /** 시간 추정 '곧 도착' 뒤 이보다 늦게 GPS로 확인되면 조용히 처리 */
        const val LATE_CONFIRM_MS = 3 * 60_000L
        /** 마지막 역 추정 도착 뒤 (내려서 걷는 시간 +) 이만큼 GPS 확인이 없으면 도착으로 처리 */
        const val END_GRACE_MS = 10 * 60_000L
        const val ACTION_START = "com.daitday.subwayalarm.START"
        const val ACTION_STOP = "com.daitday.subwayalarm.STOP"
        const val ACTION_BOARDED = "com.daitday.subwayalarm.BOARDED"
        const val ACTION_SIMULATE = "com.daitday.subwayalarm.SIMULATE"
        private const val EXTRA_AUTO = "auto"
        private const val EXTRA_FAV = "favId"
        private const val EXTRA_APPLIED = "applied"
        private const val EXTRA_NAME = "routeName"
        /** 자동 추적인데 이만큼 지나도 출발(첫 위치 확인)이 없으면 끔 */
        private const val AUTO_NO_MOVE_MS = 40 * 60_000L
        /** 자동 추적이 계획 도착보다 이만큼 지나도 안 끝나면 끔 */
        private const val AUTO_OVERTIME_MS = 60 * 60_000L
        private const val EXTRA_SIM_NAMES = "simNames"
        private const val EXTRA_SIM_DELAY = "simDelay"
        private const val EXTRA_SIM_UNIT = "simUnit"
        private const val SIM_STEP_MS = 6_000L
        private const val ARRIVAL_HOLD_MS = 25_000L
        /** 같은 이동으로 보는 최대 시간 */
        private const val TRIP_MAX_MS = 4 * 3600_000L
        private const val BUS_BOARD_SPEED_MS = 4.2f   // 시속 15km
        private const val FALLBACK_GRACE_MS = 180_000L
        private const val EXTRA_PLAN = "plan"
        private const val EXTRA_ONE_SHOT = "oneShot"
        private const val LOCATION_INTERVAL_MS = 5_000L
        private const val LOCATION_MIN_INTERVAL_MS = 2_000L
        private const val TICK_MS = 10_000L

        /** [auto] = 🛰 자동 추적으로 시작 (출발 기록 안 남김, 움직임이 없으면 알아서 끔) */
        /** [favId] = 저장 경로(도착하면 AI 예측 학습 기록), [applied] = 그날 예측으로 앞당긴 분 */
        /** [oneShot] = 🔔 일회성 하차 알람 (탈 때 물어보기): 하차 지킴이로만, 아무 기록도 남기지 않음 */
        fun start(context: Context, plan: Plan, auto: Boolean = false, favId: Long? = null, applied: Int = 0, name: String = "", oneShot: Boolean = false) {
            val intent = Intent(context, TrackingService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_PLAN, plan.toJson().toString())
                .putExtra(EXTRA_AUTO, auto)
                .putExtra(EXTRA_FAV, favId ?: -1L)
                .putExtra(EXTRA_APPLIED, applied)
                .putExtra(EXTRA_NAME, name)
                .putExtra(EXTRA_ONE_SHOT, oneShot)
            ContextCompat.startForegroundService(context, intent)
        }

        /** '탔어요': GPS 대신 승차 확인 */
        fun boarded(context: Context) {
            context.startService(Intent(context, TrackingService::class.java).setAction(ACTION_BOARDED))
        }

        /** 개발자 모드: [names] = (2정거장 전 역, 1정거장 전 역, 도착역) */
        fun simulate(context: Context, names: List<String>, unit: String, delaySec: Int) {
            val intent = Intent(context, TrackingService::class.java)
                .setAction(ACTION_SIMULATE)
                .putExtra(EXTRA_SIM_NAMES, names.toTypedArray())
                .putExtra(EXTRA_SIM_UNIT, unit)
                .putExtra(EXTRA_SIM_DELAY, delaySec)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.startService(Intent(context, TrackingService::class.java).setAction(ACTION_STOP))
        }
    }
}
