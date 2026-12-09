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
import com.daitday.subwayalarm.data.SubwayData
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
    private var tracker: StationTracker? = null
    private val firedAlerts = HashSet<String>()

    private val callback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val t = tracker ?: return
            val loc = result.lastLocation ?: return
            val changed = t.onLocation(loc.latitude, loc.longitude, loc.accuracy, SystemClock.elapsedRealtime())
            TrackingState.update { it.copy(accuracy = loc.accuracy, hasFix = true) }
            if (changed) onProgress()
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
        val data = SubwayData.get(this)
        val r = data.restoreRoute(
            intent.getStringArrayListExtra(EXTRA_NAMES).orEmpty(),
            intent.getStringArrayListExtra(EXTRA_LINES).orEmpty(),
            intent.getStringArrayListExtra(EXTRA_TRANSFERS).orEmpty(),
        )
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
        tracker = StationTracker(r, prefs.estimateWhenNoGps, prefs.secondsPerStation, SystemClock.elapsedRealtime())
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

        TrackingState.update {
            it.copy(currentIndex = idx, estimated = t.estimated, arrived = remaining == 0)
        }

        // 추적 알림 갱신
        val text = if (remaining == 0) "도착: ${r.to.name}"
        else "현재 ${current}${if (t.estimated) "(추정)" else ""} · ${remaining}역 남음"
        NotificationManagerCompat.from(this).let { nm ->
            if (Notifications.canPost(this)) {
                try { nm.notify(Notifications.ID_TRACKING, Notifications.tracking(this, "${r.from.name} → ${r.to.name}", text)) } catch (_: SecurityException) {}
            }
        }

        // 하차 알림 (가장 가까운 단계부터 확인하고, 건너뛴 이전 단계는 함께 처리)
        when {
            remaining == 0 && firedAlerts.add("arrive") -> {
                firedAlerts += listOf("one", "two")
                Notifications.alert(this, "${r.to.name}역 도착!", "지금 내리세요. 알림을 눌러 알람을 끌 수 있어요.", arrival = true)
                AlarmPlayer.arrival(this, sound)
                finishAfterArrival()
                return
            }
            remaining == 1 && prefs.alertOneBefore && firedAlerts.add("one") -> {
                firedAlerts += "two"
                Notifications.alert(this, "다음 역이 ${r.to.name}입니다", "내릴 준비를 하세요 (현재 $current)", arrival = false)
                AlarmPlayer.short(this, sound)
                return
            }
            remaining == 2 && prefs.alertTwoBefore && firedAlerts.add("two") -> {
                Notifications.alert(this, "${r.to.name}까지 2정거장", "현재 $current · 곧 도착합니다", arrival = false)
                AlarmPlayer.short(this, sound)
                return
            }
        }

        // 환승역 직전 알림
        if (prefs.alertTransfer) {
            val next = idx + 1
            if (next < r.stops.lastIndex) {
                val stop = r.stops[next]
                val from = stop.transferFrom
                if (from != null && firedAlerts.add("transfer-$next")) {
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
        fused.removeLocationUpdates(callback)
        tickJob?.cancel()
        tracker = null
        route = null
        TrackingState.update { it.copy(active = false, arrived = true) }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun stopTracking() {
        fused.removeLocationUpdates(callback)
        tickJob?.cancel()
        tracker = null
        route = null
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
        fused.removeLocationUpdates(callback)
        scope.cancel()
        TrackingState.update { it.copy(active = false) }
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.daitday.subwayalarm.START"
        const val ACTION_STOP = "com.daitday.subwayalarm.STOP"
        private const val EXTRA_NAMES = "names"
        private const val EXTRA_LINES = "lines"
        private const val EXTRA_TRANSFERS = "transfers"
        private const val LOCATION_INTERVAL_MS = 5_000L
        private const val LOCATION_MIN_INTERVAL_MS = 2_000L
        private const val TICK_MS = 10_000L

        fun start(context: Context, route: Route) {
            val intent = Intent(context, TrackingService::class.java)
                .setAction(ACTION_START)
                .putStringArrayListExtra(EXTRA_NAMES, ArrayList(route.stops.map { it.station.name }))
                .putStringArrayListExtra(EXTRA_LINES, ArrayList(route.stops.map { it.line.id }))
                .putStringArrayListExtra(EXTRA_TRANSFERS, ArrayList(route.stops.map { it.transferFrom?.id ?: "" }))
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.startService(Intent(context, TrackingService::class.java).setAction(ACTION_STOP))
        }
    }
}
