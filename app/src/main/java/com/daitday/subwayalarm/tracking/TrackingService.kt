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
    private var tracker: StationTracker? = null
    private val firedAlerts = HashSet<String>()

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
            var changed = t.onLocation(loc.latitude, loc.longitude, loc.accuracy, now)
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
                if (t.onTrainStop(SystemClock.elapsedRealtime())) onProgress()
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
                if (tracker?.confirmBoarding(SystemClock.elapsedRealtime()) == true) onProgress()
                return START_REDELIVER_INTENT
            }
            ACTION_STOP -> {
                stopTracking()
                return START_NOT_STICKY
            }
            ACTION_START -> startTracking(intent)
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
        // 시간 추정은 시간 계획의 구간별 시간(내 기록·대기·환승 걷기 반영)을 따름
        val segments = b?.expectedSegmentSeconds(prefs.legMinutes())?.takeIf { it.size == r.stops.lastIndex }
            ?: DoubleArray(r.stops.lastIndex) { r.segmentSeconds(it) }
        val overrides = prefs.legMinutes()
        val waits = b?.waitSecondsByIndex(overrides)?.takeIf { it.size == r.stops.size } ?: DoubleArray(r.stops.size)
        val startAt = SystemClock.elapsedRealtime()
        val arriveAt = startAt + (b?.homeWalkSeconds(overrides) ?: 0) * 1000L
        // 계획상 승차 시각 + 3분이 지나도 아무 신호가 없으면 계획대로 탔다고 가정
        val fallbackAt = arriveAt + (waits.getOrElse(0) { 0.0 } * 1000).toLong() + FALLBACK_GRACE_MS
        tracker = StationTracker(r, true, segments, waits, startAt, arriveAt, fallbackAt)
        motion?.stop()
        motion = MotionSensors(this, motionListener).also { it.start() }
        firedAlerts.clear()
        AlarmPlayer.stop(this)
        TrackingState.update {
            TrackingSnapshot(active = true, stationNames = r.stops.map { s -> s.station.name })
        }
        requestLocationUpdates()

        tickJob?.cancel()
        tickJob = scope.launch {
            while (isActive) {
                delay(TICK_MS)
                val t = tracker ?: break
                if (t.onTick(SystemClock.elapsedRealtime())) onProgress()
            }
        }
        onProgress()
    }

    /**
     * GPS가 안 잡힐 때 시간 추정에 쓰는 역당 평균 시간.
     * 사용자가 지하철 소요 시간을 직접 입력했다면 그 기록(분 ÷ 역 수)으로, 없으면 2분.
     */
    private fun learnedSecondsPerStation(b: BuiltPlan?): Int {
        val minutes = prefs.legMinutes()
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

    private fun onProgress() {
        val r = route ?: return
        val t = tracker ?: return
        val idx = t.currentIndex
        val remaining = t.remaining
        val current = r.stops[idx].station.name
        val sound = prefs.soundEnabled

        // 지하철 탑승 중 GPS가 끊기면 가속도 정차 세기를 켬
        motion?.setTrainStopDetection(!t.awaitingFirstFix && t.isSubwayRide(idx))

        // 남은 시간: 시간 계획 기준 × 오늘 실제 속도
        val baseRemain = built?.remainingSeconds(idx, prefs.legMinutes()) ?: r.estimateSeconds(idx, prefs.legMinutes())
        val remainSec = (baseRemain * (t.paceRatio ?: 1.0)).toInt()
        TrackingState.update {
            it.copy(
                currentIndex = idx, estimated = t.estimated, arrived = remaining == 0 && !t.estimated,
                awaitingFirstFix = t.awaitingFirstFix, remainingSec = remainSec, paceRatio = t.paceRatio,
            )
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
        val rem = legEnd - idx
        val isFinal = legEnd == r.stops.lastIndex
        val target = r.stops[legEnd].station
        val unit = if (target.isBus) "정류장" else "역"
        val k = "leg$legEnd"
        val est = if (t.estimated) " (예상)" else ""
        // GPS 확인 전에는 하차 알림을 하지 않음 (걷기·대기 중 오알림 방지)
        if (t.awaitingFirstFix) return
        when {
            // 시간 추정으로만 내릴 곳에 '도착'한 경우: 확정 알람 대신 확인 요청. GPS가 확인하면 그때 확정 알람.
            rem == 0 && t.estimated -> {
                if (firedAlerts.add("$k-est")) {
                    firedAlerts += listOf("$k-1", "$k-2")
                    Notifications.alert(
                        this, "곧 ${target.name} 도착 예정",
                        "GPS 신호가 약해서 시간으로 계산했어요. 안내 방송·역 이름을 확인하고 내리세요.", arrival = false,
                    )
                    AlarmPlayer.short(this, sound)
                }
                return
            }
            rem == 0 && firedAlerts.add("$k-0") -> {
                firedAlerts += listOf("$k-1", "$k-2")
                if (isFinal) {
                    Notifications.alert(this, "${target.name} 도착!", "지금 내리세요. 알림을 눌러 알람을 끌 수 있어요.", arrival = true)
                    AlarmPlayer.arrival(this, sound)
                    finishAfterArrival()
                } else {
                    val next = r.stops[legEnd + 1]
                    val title = if (target.isBus) "${target.name} 정류장에서 내리세요" else "${target.name}역에서 내리세요"
                    val text = if (next.station.isBus) "${next.station.name} 정류장에서 ${next.line.short}번 버스로 갈아타세요"
                    else "${next.station.name}역에서 ${next.line.name}을 타세요"
                    Notifications.alert(this, title, text, arrival = false)
                    AlarmPlayer.short(this, sound)
                }
                return
            }
            rem == 1 && prefs.alertOneBefore && firedAlerts.add("$k-1") -> {
                firedAlerts += "$k-2"
                Notifications.alert(this, "다음 ${unit}은 ${target.name}입니다$est", "내릴 준비를 하세요 (현재 $current$est)", arrival = false)
                AlarmPlayer.short(this, sound)
                return
            }
            rem == 2 && prefs.alertTwoBefore && firedAlerts.add("$k-2") -> {
                Notifications.alert(this, "${target.name}까지 2정거장$est", "현재 $current$est · 곧 도착합니다", arrival = false)
                AlarmPlayer.short(this, sound)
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
                    Notifications.alert(
                        this, "다음 역 ${stop.station.name}에서 환승",
                        "${from.name} → ${stop.line.name}으로 갈아타세요", arrival = false,
                    )
                    AlarmPlayer.short(this, sound)
                }
            }
        }
    }

    private fun finishAfterArrival() {
        motion?.stop(); motion = null
        fused.removeLocationUpdates(callback)
        tickJob?.cancel()
        tracker = null
        route = null
        built = null
        TrackingState.update { it.copy(active = false, arrived = true) }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun stopTracking() {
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
        motion?.stop(); motion = null
        fused.removeLocationUpdates(callback)
        scope.cancel()
        TrackingState.update { it.copy(active = false) }
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.daitday.subwayalarm.START"
        const val ACTION_STOP = "com.daitday.subwayalarm.STOP"
        const val ACTION_BOARDED = "com.daitday.subwayalarm.BOARDED"
        private const val BUS_BOARD_SPEED_MS = 4.2f   // 시속 15km
        private const val FALLBACK_GRACE_MS = 180_000L
        private const val EXTRA_PLAN = "plan"
        private const val LOCATION_INTERVAL_MS = 5_000L
        private const val LOCATION_MIN_INTERVAL_MS = 2_000L
        private const val TICK_MS = 10_000L

        fun start(context: Context, plan: Plan) {
            val intent = Intent(context, TrackingService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_PLAN, plan.toJson().toString())
            ContextCompat.startForegroundService(context, intent)
        }

        /** '탔어요': GPS 대신 승차 확인 */
        fun boarded(context: Context) {
            context.startService(Intent(context, TrackingService::class.java).setAction(ACTION_BOARDED))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, TrackingService::class.java).setAction(ACTION_STOP))
        }
    }
}
