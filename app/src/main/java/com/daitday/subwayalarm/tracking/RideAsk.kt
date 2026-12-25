package com.daitday.subwayalarm.tracking

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.daitday.subwayalarm.R
import com.daitday.subwayalarm.data.AppLog
import com.daitday.subwayalarm.data.Plan
import com.daitday.subwayalarm.data.PlanLeg
import com.daitday.subwayalarm.data.SubwayData
import com.daitday.subwayalarm.ui.MainActivity
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionRequest
import com.google.android.gms.location.ActivityTransitionResult
import com.google.android.gms.location.DetectedActivity
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource

/**
 * 🚇 탈 때 물어보기 (일회성 하차 알람)
 *
 * 정해 둔 시간대(예: 22:00~02:00)에 차량 이동이 감지되고 지하철역 가까이에 있으면
 * "어디서 내리세요? 도착 전에 알려드릴까요?" 알림을 띄워요. 내릴 역을 고르면 그 이동만
 * 🛏 하차 지킴이로 추적하고, 도착하면 끝 — 경로로 저장하지 않고 기록·학습도 남기지 않아요.
 *
 * 엉뚱하게 자주 묻지 않게: 시간대 밖, 이미 추적 중, 1시간 안에 이미 물어봄, [오늘은 그만]을 누름,
 * 반경 500m 안에 지하철역이 없음(차·버스로 보고 건너뜀)이면 묻지 않아요.
 */
object RideAsk {
    const val EXTRA_ASK = "rideAsk"
    const val EXTRA_FROM = "rideAskFrom"
    private const val ACTION_MUTE = "com.daitday.subwayalarm.RIDE_ASK_MUTE"
    private const val REQ = 8200
    private const val NOTI_ID = 8201
    private const val NEAR_M = 500.0
    private const val COOLDOWN_MS = 60 * 60_000L

    private fun sp(c: Context) = c.applicationContext.getSharedPreferences("subway_alarm", Context.MODE_PRIVATE)

    fun enabled(c: Context) = sp(c).getBoolean("rideAskOn", false)
    /** 시간대 시작·끝 (하루 중 분). 끝이 시작보다 작으면 자정을 넘김 */
    fun fromMin(c: Context) = sp(c).getInt("rideAskFrom", 22 * 60)
    fun toMin(c: Context) = sp(c).getInt("rideAskTo", 2 * 60)

    fun set(c: Context, on: Boolean, from: Int = fromMin(c), to: Int = toMin(c)) {
        sp(c).edit().putBoolean("rideAskOn", on).putInt("rideAskFrom", from).putInt("rideAskTo", to).apply()
        register(c)
    }

    fun inWindow(c: Context, minuteOfDay: Int): Boolean {
        val f = fromMin(c); val t = toMin(c)
        return if (f <= t) minuteOfDay in f until t else minuteOfDay >= f || minuteOfDay < t
    }

    private fun hasActivity(c: Context) = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
        ContextCompat.checkSelfPermission(c, Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED

    fun hasBackgroundLocation(c: Context) =
        ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED &&
            (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
                ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED)

    private fun pi(c: Context): PendingIntent {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
        return PendingIntent.getBroadcast(c, REQ, Intent(c, RideAskReceiver::class.java), flags)
    }

    /** 켜져 있으면 차량 이동 감지를 등록, 꺼져 있으면 해제 (앱 시작·재부팅·설정 변경 때) */
    @SuppressLint("MissingPermission")
    fun register(c: Context) {
        val client = ActivityRecognition.getClient(c)
        runCatching { client.removeActivityTransitionUpdates(pi(c)) }
        if (!enabled(c)) return
        if (!hasActivity(c)) { AppLog.i(c, "탈때묻기", "신체 활동 권한이 없어 차량 이동 감지를 못 해요"); return }
        val req = ActivityTransitionRequest(
            listOf(
                ActivityTransition.Builder().setActivityType(DetectedActivity.IN_VEHICLE)
                    .setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_ENTER).build(),
            ),
        )
        runCatching {
            client.requestActivityTransitionUpdates(req, pi(c))
                .addOnSuccessListener { AppLog.i(c, "탈때묻기", "차량 이동 감지 등록 (${hm(fromMin(c))}~${hm(toMin(c))})") }
                .addOnFailureListener { e -> AppLog.i(c, "탈때묻기", "감지 등록 실패: ${e.message}") }
        }.onFailure { AppLog.i(c, "탈때묻기", "감지 등록 실패: ${it.message}") }
    }

    fun hm(m: Int) = "%02d:%02d".format(m / 60, m % 60)

    /** 차량 이동이 감지됨: 조건을 따져 물어볼지 결정 */
    @SuppressLint("MissingPermission")
    internal fun onVehicle(c: Context, done: () -> Unit) {
        val now = System.currentTimeMillis()
        val t = java.time.LocalTime.now()
        fun skip(why: String) { AppLog.i(c, "탈때묻기", "차량 이동 감지 · 안 물어봄: $why"); done() }
        when {
            !enabled(c) -> return skip("꺼짐")
            !inWindow(c, t.hour * 60 + t.minute) -> return skip("시간대 밖 (${hm(fromMin(c))}~${hm(toMin(c))})")
            TrackingState.state.value.active -> return skip("이미 추적 중")
            now < sp(c).getLong("rideAskMuteUntil", 0) -> return skip("오늘은 그만")
            now - sp(c).getLong("rideAskLast", 0) < COOLDOWN_MS -> return skip("1시간 안에 이미 물어봄")
            !hasBackgroundLocation(c) -> return skip("위치 '항상 허용'이 없음")
        }
        val client = LocationServices.getFusedLocationProviderClient(c)
        runCatching {
            client.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, CancellationTokenSource().token)
                .addOnCompleteListener { task ->
                    val loc = task.result
                    if (loc == null) {
                        client.lastLocation.addOnCompleteListener { last -> decide(c, last.result, done) }
                    } else decide(c, loc, done)
                }
        }.onFailure { skip("위치 오류: ${it.message}") }
    }

    private fun decide(c: Context, loc: android.location.Location?, done: () -> Unit) {
        try {
            if (loc == null) { AppLog.i(c, "탈때묻기", "안 물어봄: 위치를 못 잡음"); return }
            val near = SubwayData.get(c).nearest(loc.latitude, loc.longitude, 3).firstOrNull { !it.first.isBus }
            if (near == null || near.second > NEAR_M) {
                AppLog.i(c, "탈때묻기", "안 물어봄: 500m 안에 지하철역 없음 (가장 가까운 ${near?.first?.name} ${near?.second?.toInt()}m)")
                return
            }
            sp(c).edit().putLong("rideAskLast", System.currentTimeMillis()).apply()
            ask(c, near.first.name, near.second.toInt())
        } finally { done() }
    }

    private fun ask(c: Context, station: String, dist: Int) {
        AppLog.i(c, "탈때묻기", "물어봄: $station 근처 ${dist}m")
        if (!Notifications.canPost(c)) return
        val open = PendingIntent.getActivity(
            c, REQ + 1,
            Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_ASK, true).putExtra(EXTRA_FROM, station),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val mute = PendingIntent.getBroadcast(
            c, REQ + 2, Intent(c, RideAskReceiver::class.java).setAction(ACTION_MUTE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(c, Notifications.CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat_train)
            .setContentTitle("🚇 $station 에서 타셨나요? 어디서 내리세요?")
            .setContentText("내릴 역을 고르면 도착 전에 알람으로 깨워 드릴게요 (이번 한 번만)")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(open)
            .addAction(0, "🔔 내릴 역 고르기", open)
            .addAction(0, "오늘은 그만", mute)
            .build()
        try { NotificationManagerCompat.from(c).notify(NOTI_ID, n) } catch (_: SecurityException) {}
    }

    fun dismiss(c: Context) = NotificationManagerCompat.from(c).cancel(NOTI_ID)

    /** 내릴 역을 골랐을 때: 이 이동만 🛏 하차 지킴이로 추적 (저장·학습 없음, 끝나면 폐기) */
    fun start(c: Context, from: String, to: String): Boolean {
        val plan = Plan(listOf(PlanLeg.Subway(PlanLeg.newId(), from, to)))
        if (plan.build(SubwayData.get(c)).route == null) return false
        dismiss(c)
        AppLog.i(c, "탈때묻기", "일회성 하차 알람 시작: $from → $to")
        TrackingService.start(c, plan, name = "🔔 일회성 $from→$to", oneShot = true)
        return true
    }

    internal fun mute(c: Context) {
        // 오늘 시간대가 끝날 때까지 (최대 12시간)
        sp(c).edit().putLong("rideAskMuteUntil", System.currentTimeMillis() + 12 * 3600_000L).apply()
        dismiss(c)
        AppLog.i(c, "탈때묻기", "오늘은 그만 (12시간)")
    }

    internal fun isMute(intent: Intent) = intent.action == ACTION_MUTE
}

/** 차량 이동 감지 / [오늘은 그만] 수신 */
class RideAskReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (RideAsk.isMute(intent)) { RideAsk.mute(context); return }
        if (!ActivityTransitionResult.hasResult(intent)) return
        val result = ActivityTransitionResult.extractResult(intent) ?: return
        val vehicle = result.transitionEvents.any {
            it.activityType == DetectedActivity.IN_VEHICLE && it.transitionType == ActivityTransition.ACTIVITY_TRANSITION_ENTER
        }
        if (!vehicle) return
        val pending = goAsync()
        RideAsk.onVehicle(context) { runCatching { pending.finish() } }
    }
}
