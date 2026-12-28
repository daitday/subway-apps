package com.daitday.subwayalarm.tracking

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.daitday.subwayalarm.R
import com.daitday.subwayalarm.data.AlarmItem
import com.daitday.subwayalarm.data.Favorite
import com.daitday.subwayalarm.data.Prefs
import com.daitday.subwayalarm.ui.MainActivity
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 🛰 자동 추적(출발 자동 인식): 자동 추적을 켠 경로는 시각이 아니라, 그 경로의 출발지(첫 승차 정류장·역)에
 * 실제로 가면(위치 감지 영역에 들어가면) 스스로 추적을 시작해요. 평소 나서는 시각 앞뒤 3시간·요일 안에서만.
 *  - 한 번에 하나만: 이미 추적 중이면 그 회차는 건너뛰고 알려줘요.
 *  - 계획 시간이 겹치는 경로는 함께 켤 수 없어요(켤 때 막음).
 *  - 위치 '항상 허용'이면 화면이 꺼져 있어도 바로 시작, 아니면 알림을 한 번 눌러 시작.
 * 예약 정보는 알람과 같은 [AlarmItem] 형식(경로·약속·소요 시간 계산 결과)으로 저장해요.
 */
object AutoTrack {
    const val LEAD_MIN = 5
    const val EXTRA_FAV = "autoTrackFav"
    private const val REQ_BASE = 700_000
    private const val CHANNEL = "autotrack"
    private const val NOTI_BASE = 7_000

    /** 시작 ~ 약속 시각 (겹침 확인·표시용, 하루 중 분) */
    fun startMinute(a: AlarmItem): Int = Math.floorMod(a.leaveMinute - LEAD_MIN, 24 * 60)

    fun hasBackgroundLocation(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** 다음 시작 시각 */
    fun nextStart(a: AlarmItem, now: LocalDateTime = LocalDateTime.now()): LocalDateTime? =
        DepartureAlarm.nextLeave(a.copy(wakeOn = false), now)?.minusMinutes(LEAD_MIN.toLong())

    /** 🏢 퇴근형이면 퇴근 시각 5분 전보다 일찍 시작하지 않음 */
    private fun notBeforeReady(a: AlarmItem, st: LocalDateTime): LocalDateTime {
        if (a.readyMinute < 0) return st
        // 시작 시각 뒤 3시간 안의 값만 (아침 경로에 남은 퇴근 시각 같은 값은 무시)
        val near = listOf(-1L, 0L, 1L).map { st.toLocalDate().plusDays(it).atTime(a.readyMinute / 60, a.readyMinute % 60).minusMinutes(LEAD_MIN.toLong()) }
            .firstOrNull { !it.isBefore(st) && !it.isAfter(st.plusHours(3)) } ?: return st
        return near
    }

    private fun pending(context: Context, favId: Long, flags: Int): PendingIntent? =
        PendingIntent.getBroadcast(
            context, REQ_BASE + Math.floorMod(favId, 100_000L).toInt(),
            Intent(context, AutoTrackReceiver::class.java).putExtra(EXTRA_FAV, favId),
            flags or PendingIntent.FLAG_IMMUTABLE,
        )

    // ---------------- 🛰 출발 자동 인식 (위치) ----------------
    /** 출발지(첫 승차 정류장·역) 둘레: 버스 150m, 지하철 300m */
    private const val BUS_RADIUS_M = 150f
    private const val SUBWAY_RADIUS_M = 300f
    /** 평소 나서는 시각 앞뒤 이 안에서만 자동 시작 (점심때 그 역을 지나가도 안 켜지게) */
    private const val WINDOW_MIN = 180
    /** 같은 경로는 이 시간 안에 다시 자동 시작하지 않음 */
    private const val COOLDOWN_MS = 3 * 3600_000L
    private const val GEO_PREFIX = "dep_"

    private fun geoPending(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, REQ_BASE - 1, Intent(context, DepartureGeofenceReceiver::class.java),
        // 위치 서비스가 트리거 정보를 채워 넣어야 해서 MUTABLE
        PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0),
    )

    /**
     * 자동 추적을 켠 경로들의 '출발지'(첫 승차 정류장·역)에 위치 감지 영역을 걸어요.
     * 시각이 아니라 실제로 그곳에 가면(들어가면) 추적을 시작 → 5시에 퇴근하든 7시에 퇴근하든 알아서.
     * 경로·자동 추적이 바뀌거나 재부팅 뒤 다시 불러요.
     */
    fun schedule(context: Context) {
        val prefs = Prefs(context)
        // 예전 시각 예약은 모두 지움 (시각 기준 → 위치 기준으로 바뀜)
        val am = context.getSystemService(AlarmManager::class.java)
        prefs.autoTrackCodes.forEach { id -> pending(context, id, PendingIntent.FLAG_NO_CREATE)?.let { am.cancel(it); it.cancel() } }
        prefs.autoTrackCodes = emptyList()

        val client = com.google.android.gms.location.LocationServices.getGeofencingClient(context)
        runCatching { client.removeGeofences(geoPending(context)) }
        val fences = mutableListOf<com.google.android.gms.location.Geofence>()
        val data = com.daitday.subwayalarm.data.SubwayData.get(context)
        for (raw in prefs.autoTrack) {
            if (!raw.enabled) continue
            val favId = raw.favoriteId ?: continue
            val fav = prefs.favorites().firstOrNull { it.id == favId } ?: continue
            val first = runCatching { fav.effectivePlan().build(data).route?.stops?.firstOrNull()?.station }.getOrNull() ?: continue
            fences += com.google.android.gms.location.Geofence.Builder()
                .setRequestId("$GEO_PREFIX$favId")
                .setCircularRegion(first.lat, first.lon, if (first.isBus) BUS_RADIUS_M else SUBWAY_RADIUS_M)
                .setExpirationDuration(com.google.android.gms.location.Geofence.NEVER_EXPIRE)
                .setTransitionTypes(com.google.android.gms.location.Geofence.GEOFENCE_TRANSITION_ENTER)
                .build()
            com.daitday.subwayalarm.data.AppLog.i(context, "자동추적", "출발 감지 영역: '${fav.title}' ${first.name} (${if (first.isBus) 150 else 300}m)")
        }
        if (fences.isEmpty()) return
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!fine || !hasBackgroundLocation(context)) {
            com.daitday.subwayalarm.data.AppLog.i(context, "자동추적", "위치 '항상 허용'이 없어 출발 자동 인식을 못 걸어요")
            return
        }
        val req = com.google.android.gms.location.GeofencingRequest.Builder()
            .setInitialTrigger(0)   // 이미 그 안에 있을 때 바로 켜지지 않게 (들어갈 때만)
            .addGeofences(fences)
            .build()
        try {
            client.addGeofences(req, geoPending(context))
                .addOnFailureListener { e -> com.daitday.subwayalarm.data.AppLog.i(context, "자동추적", "감지 영역 등록 실패: ${e.message}") }
        } catch (e: SecurityException) {
            com.daitday.subwayalarm.data.AppLog.i(context, "자동추적", "감지 영역 등록 실패(권한): ${e.message}")
        }
    }

    /** 출발지에 들어감 → 조건이 맞으면 그 경로로 추적 시작 */
    fun onEnter(context: Context, favId: Long) {
        val prefs = Prefs(context)
        val item = prefs.autoTrack.firstOrNull { it.favoriteId == favId && it.enabled } ?: return
        val fav = prefs.favorites().firstOrNull { it.id == favId } ?: return
        val now = LocalDateTime.now()
        val sp = context.getSharedPreferences("subway_alarm", Context.MODE_PRIVATE)
        fun skip(why: String) = com.daitday.subwayalarm.data.AppLog.i(context, "자동추적", "'${fav.title}' 출발지 도착 · 시작 안 함: $why")
        // 요일
        if (item.days != 0 && item.days and (1 shl (now.dayOfWeek.value - 1)) == 0) return skip("오늘은 이 경로 요일이 아님")
        // 평소 나서는 시각 앞뒤 3시간 (출근 07:55 → 04:55~10:55, 퇴근 18:30 → 15:30~21:30)
        // (출근 경로에 남은 퇴근 18:30 같은 먼 값은 무시 — 아침 출발 인식이 막히던 문제)
        val usual = item.readyNearLeave().takeIf { it >= 0 } ?: item.leaveMinute
        val diff = Math.floorMod(now.hour * 60 + now.minute - usual + 720, 1440) - 720
        if (kotlin.math.abs(diff) > WINDOW_MIN) return skip("평소 나서는 시각(${AlarmItem.hhmm(usual)})과 ${kotlin.math.abs(diff)}분 차이")
        // 같은 경로를 방금 시작했으면
        val last = sp.getLong("depFired_$favId", 0L)
        if (System.currentTimeMillis() - last < COOLDOWN_MS) return skip("${(System.currentTimeMillis() - last) / 60_000}분 전에 이미 시작함")
        val cur = TrackingState.state.value
        if (cur.active) return skip(if (cur.favId == favId) "이미 추적 중" else "'${cur.routeName}' 추적 중 (한 번에 하나)")
        sp.edit().putLong("depFired_$favId", System.currentTimeMillis()).apply()
        com.daitday.subwayalarm.data.AppLog.i(context, "자동추적", "'${fav.title}' 출발 감지 → 추적 시작")
        start(context, fav)
        if (TrackingState.state.value.active || hasBackgroundLocation(context)) notify(
            context, favId, "🛰 '${fav.title}' 출발을 감지했어요",
            "출발지에 도착해서 추적을 시작했어요. 내릴 곳 전에 깨워드릴게요.", null,
        )
    }

    /** 시각이 됐을 때 */
    fun fire(context: Context, favId: Long) {
        val prefs = Prefs(context)
        val item = prefs.autoTrack.firstOrNull { it.favoriteId == favId && it.enabled }
        val fav = prefs.favorites().firstOrNull { it.id == favId }
        com.daitday.subwayalarm.data.AppLog.i(context, "자동추적", "시각 도래: '${fav?.title}' 켜짐=${item != null} 추적중=${TrackingState.state.value.active}")
        // 이 회차는 처리한 것으로 (다시 잡히지 않게)
        context.getSharedPreferences("subway_alarm", Context.MODE_PRIVATE).let { sp ->
            sp.getString("autoPending_$favId", null)?.let { sp.edit().putString("autoFired_$favId", it).apply() }
        }
        if (item != null && fav != null && fav.targetMinute != null) {
            val cur = TrackingState.state.value
            if (cur.active) {
                val why = if (cur.favId == favId) "이미 '${fav.title}'을(를) 추적 중이에요." else "'${cur.routeName.ifBlank { "다른 경로" }}'을(를) 추적 중이라 한 번에 하나만 추적해요."
                notify(context, favId, "🛰 '${fav.title}' 자동 추적은 건너뛰었어요", why, null)
            } else start(context, fav)
        }
        schedule(context)   // 다음 회차
    }

    internal fun start(context: Context, fav: Favorite) {
        val prefs = Prefs(context)
        // 이 경로와 약속 시각을 '내 경로'로 (추적의 계획 시각 기준이 되고, 앱을 열면 이 경로가 보임)
        val plan = fav.effectivePlan()
        prefs.plan = plan
        prefs.planByArrival = fav.targetMinute != null
        fav.targetMinute?.let { prefs.planMinuteOfDay = it }
        fav.bufferMin?.let { prefs.bufferMinutes = it }
        prefs.planPrep = fav.prep
        prefs.planPlace = fav.place
        prefs.planRev = prefs.planRev + 1
        val started = hasBackgroundLocation(context) && runCatching {
            TrackingService.start(
                context, plan, auto = true, favId = fav.id, name = fav.title,
                applied = if (!com.daitday.subwayalarm.data.Predictor.enabled(context)) 0
                else com.daitday.subwayalarm.data.Predictor.predict(context, fav.id, java.time.LocalDate.now(), DepartureAlarm.weatherKindFor(prefs, fav.id, java.time.LocalDate.now()))?.minutes ?: 0,
            )
        }.isSuccess
        if (!started) {
            notify(
                context, fav.id, "🛰 '${fav.title}' 추적을 시작할 시간이에요",
                "눌러서 추적을 시작하세요. 위치를 '항상 허용'하면 다음부터 자동으로 시작해요.",
                Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(ReminderScheduler.EXTRA_AUTO_START, true)
                    .putExtra(ReminderScheduler.EXTRA_FAVORITE_ID, fav.id),
            )
        }
    }

    private fun notify(context: Context, favId: Long, title: String, text: String, open: Intent?) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "자동 추적", NotificationManager.IMPORTANCE_HIGH))
        val intent = open ?: Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = PendingIntent.getActivity(
            context, NOTI_BASE + Math.floorMod(favId, 1000L).toInt(), intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val b = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_train)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi)
        if (open != null) b.addAction(0, "추적 시작", pi)
        runCatching { nm.notify(NOTI_BASE + Math.floorMod(favId, 1000L).toInt(), b.build()) }
    }
}

class AutoTrackReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getLongExtra(AutoTrack.EXTRA_FAV, -1)
        if (id >= 0) AutoTrack.fire(context, id)
    }
}


/** 🛰 출발지 위치 감지 영역에 들어감 */
class DepartureGeofenceReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val ev = com.google.android.gms.location.GeofencingEvent.fromIntent(intent) ?: return
        if (ev.hasError()) { com.daitday.subwayalarm.data.AppLog.i(context, "자동추적", "감지 오류 ${ev.errorCode}"); return }
        if (ev.geofenceTransition != com.google.android.gms.location.Geofence.GEOFENCE_TRANSITION_ENTER) return
        ev.triggeringGeofences?.forEach { g ->
            g.requestId.removePrefix("dep_").toLongOrNull()?.let { AutoTrack.onEnter(context, it) }
        }
    }
}
