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
