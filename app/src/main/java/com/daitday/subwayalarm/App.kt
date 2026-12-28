package com.daitday.subwayalarm

import android.app.Application
import com.daitday.subwayalarm.data.AppLog

/** 앱 시작: 진단 로그(앱이 죽은 이유 포함) 준비 */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        AppLog.init(this)
        AppLog.i(this, "앱", "프로세스 시작 · 버전 ${BuildConfig.VERSION_NAME}")
        runCatching { fixGuard541() }
        runCatching { com.daitday.subwayalarm.tracking.RideAsk.register(this) }
        runCatching { migrate560() }
        runCatching { migrate561() }
        runCatching { migrate562() }
    }

    /**
     * 5.6.2: 도착 시각이 있는 경로에 남아 있던 먼 '나설 수 있는 시각'(예: 출근 경로의 퇴근 시각)을 지움.
     * 지금 모드(⏰ 도착 시각 있음 / 🛏 하차 지킴이)는 그대로 유지.
     */
    private fun migrate562() {
        val sp = getSharedPreferences("subway_alarm", MODE_PRIVATE)
        if (sp.getBoolean("migrate562", false)) return
        val prefs = com.daitday.subwayalarm.data.Prefs(this)
        val alarms = prefs.alarms
        val cleaned = mutableListOf<String>()
        val favs = prefs.favorites().map { f ->
            val r = f.readyMinute ?: return@map f
            val a = alarms.firstOrNull { it.favoriteId == f.id && it.hasTarget } ?: return@map f
            if (a.readyMinute < 0 || a.readyNearLeave() >= 0) return@map f
            cleaned += "${f.title} ${com.daitday.subwayalarm.data.AlarmItem.hhmm(r)}"
            f.copy(readyMinute = null, readyDelay = null, deadline = f.hasDeadline())
        }
        if (cleaned.isNotEmpty()) {
            prefs.saveFavorites(favs)
            val ids = favs.filter { it.readyMinute == null }.map { it.id }.toSet()
            prefs.alarms = alarms.map { if (it.favoriteId in ids) it.copy(readyMinute = -1) else it }
            val autos = prefs.autoTrack
            prefs.autoTrack = autos.map { if (it.favoriteId in ids) it.copy(readyMinute = -1) else it }
        }
        sp.edit().putBoolean("migrate562", true).apply()
        AppLog.i(this, "경로", "5.6.2 먼 '나설 수 있는 시각' 정리: ${cleaned.joinToString().ifBlank { "없음" }}")
        runCatching { com.daitday.subwayalarm.tracking.DepartureAlarm.schedule(this) }
        runCatching { com.daitday.subwayalarm.tracking.AutoTrack.schedule(this) }
    }

    /**
     * 5.6.1: 5.6.0의 기준 기상 시각이 잘못된 나서기(먼 '나설 수 있는 시각' 탓)로 계산된 경우가 있어
     * 고친 나서기 기준으로 한 번 다시 맞춤 (나서기 − 직접 정한 준비, 10분 단위)
     */
    private fun migrate561() {
        val sp = getSharedPreferences("subway_alarm", MODE_PRIVATE)
        if (sp.getBoolean("migrate561", false)) return
        val prefs = com.daitday.subwayalarm.data.Prefs(this)
        val favs = prefs.favorites()
        val notes = mutableListOf<String>()
        prefs.alarms = prefs.alarms.map { a ->
            if (!a.wakeOn || a.wakeAnchor < 0 || !a.hasTarget) return@map a
            val fav = a.favoriteId?.let { id -> favs.firstOrNull { it.id == id } }
            val items = a.prep ?: fav?.let { prefs.routePrepOf(it) } ?: prefs.currentPlanPrep()
            val raw = Math.floorMod(a.leaveMinute - prefs.basePrepMinutes(items), 24 * 60)
            val anchor = ((raw + 9) / 10 * 10) % (24 * 60)
            if (anchor != a.wakeAnchor) notes += "${a.name.ifBlank { "알람" }} ${com.daitday.subwayalarm.data.AlarmItem.hhmm(a.wakeAnchor)}→${com.daitday.subwayalarm.data.AlarmItem.hhmm(anchor)}"
            a.copy(wakeAnchor = anchor)
        }
        sp.edit().putBoolean("migrate561", true).apply()
        AppLog.i(this, "알람", "5.6.1 기준 기상 다시 맞춤: ${notes.joinToString().ifBlank { "변경 없음" }}")
        if (notes.isNotEmpty()) com.daitday.subwayalarm.tracking.Notifications.schedule(
            this, "⏰ 기준 기상 시각을 다시 맞췄어요", "${notes.joinToString()} · 알람 편집에서 바꿀 수 있어요",
        )
        runCatching { com.daitday.subwayalarm.tracking.DepartureAlarm.schedule(this) }
    }

    /**
     * 5.6.0: '기상 시각은 사용자가 정하고, 실패는 약속 시각 기준'으로 바꾸면서
     *  ① 기상 알람마다 기준 기상 시각을 지금 계산(나서기 − 직접 정한 준비)에서 10분 단위로 맞춰 둠
     *  ② 🎯 일찍 도착 여유 기준으로 쌓인 학습(늦음 기록·🛡 조건·🚪 출발 습관)을 약속 기준으로 다시 계산
     */
    private fun migrate560() {
        val sp = getSharedPreferences("subway_alarm", MODE_PRIVATE)
        if (sp.getBoolean("migrate560", false)) return
        val prefs = com.daitday.subwayalarm.data.Prefs(this)
        val favs = prefs.favorites()
        val anchors = mutableListOf<String>()
        prefs.alarms = prefs.alarms.map { a ->
            if (!a.wakeOn || a.wakeAnchor >= 0 || !a.hasTarget) return@map a
            val fav = a.favoriteId?.let { id -> favs.firstOrNull { it.id == id } }
            val items = a.prep ?: fav?.let { prefs.routePrepOf(it) } ?: prefs.currentPlanPrep()
            val raw = Math.floorMod(a.leaveMinute - prefs.basePrepMinutes(items), 24 * 60)
            val anchor = ((raw + 9) / 10 * 10) % (24 * 60)
            anchors += "${a.name.ifBlank { "알람" }} ${com.daitday.subwayalarm.data.AlarmItem.hhmm(anchor)}"
            a.copy(wakeAnchor = anchor)
        }
        for (f in favs) {
            val buf = f.bufferMin ?: prefs.bufferMinutes
            val trips = com.daitday.subwayalarm.data.Predictor.trips(this, f.id)
            if (trips.isNotEmpty()) {
                com.daitday.subwayalarm.data.Predictor.clear(this, f.id)
                trips.forEach { t ->
                    val appt = t.arriveDelay - buf
                    com.daitday.subwayalarm.data.Predictor.record(this, f.id, t.copy(arriveDelay = if (appt > 0) appt else t.arriveDelay.coerceAtMost(0)))
                }
            }
            com.daitday.subwayalarm.data.Guard.clear(this, f.id)
            com.daitday.subwayalarm.data.Habit.clear(this, f.id)
        }
        sp.edit().putBoolean("migrate560", true).apply()
        AppLog.i(this, "알람", "5.6.0 정리: 기준 기상 ${anchors.joinToString().ifBlank { "-" }} · 학습을 약속 기준으로 다시 계산 (조건·출발 습관 초기화)")
        if (anchors.isNotEmpty()) com.daitday.subwayalarm.tracking.Notifications.schedule(
            this, "⏰ 기상 시각을 직접 정한 기준으로 바꿨어요",
            "${anchors.joinToString()} · 학습은 최대 10분만 당기고, 그보다 일찍 필요하면 전날 물어볼게요. 알람 편집에서 바꿀 수 있어요",
        )
        runCatching { com.daitday.subwayalarm.tracking.DepartureAlarm.schedule(this) }
    }

    /**
     * 5.4.1: 출발 시각을 '추적을 켠 시각'으로 잘못 재서 생긴 🛡 '환승·걷기 등' 조건을 한 번 정리
     * (실제로는 늦게 나서거나 지하철이 오래 걸린 건데 원인을 환승·걷기로 돌려 기상 알람만 계속 당겨졌음)
     */
    private fun fixGuard541() {
        val sp = getSharedPreferences("subway_alarm", MODE_PRIVATE)
        if (sp.getBoolean("guardFix541", false)) return
        val prefs = com.daitday.subwayalarm.data.Prefs(this)
        var removed = 0
        for (f in prefs.favorites()) {
            val list = com.daitday.subwayalarm.data.Guard.list(this, f.id)
            list.filter { it.cause.contains("환승·걷기") }.forEach {
                com.daitday.subwayalarm.data.Guard.remove(this, f.id, it.id); removed++
                AppLog.i(this, "조건", "5.4.1 정리: '${f.title}' ${it.cause} ${it.minutes}분 해제 (잘못 잰 출발 시각 때문)")
            }
        }
        sp.edit().putBoolean("guardFix541", true).apply()
        if (removed > 0) {
            com.daitday.subwayalarm.tracking.Notifications.schedule(
                this, "🛡 잘못 붙은 조건 ${removed}개를 정리했어요",
                "출발 시각을 잘못 재서 '환승·걷기' 탓으로 기상 알람을 당기고 있었어요. 이제 실제로 나선 시각과 지하철 실제 소요로 다시 배워요",
            )
            runCatching { com.daitday.subwayalarm.tracking.DepartureAlarm.schedule(this) }
        }
    }
}
