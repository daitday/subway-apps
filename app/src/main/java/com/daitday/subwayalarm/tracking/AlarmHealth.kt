package com.daitday.subwayalarm.tracking

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings

/** 알람이 확실히 울리기 위한 조건 점검 */
object AlarmHealth {
    data class Check(
        val title: String,
        val detail: String,
        val ok: Boolean,
        /** 고치러 갈 설정 화면 (null = 안내만) */
        val fix: Intent?,
    )

    fun checks(context: Context): List<Check> {
        val pkg = context.packageName
        val list = ArrayList<Check>()
        list += Check(
            "알림 허용", "알람 화면과 버튼이 뜨려면 필요해요",
            Notifications.canPost(context),
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, pkg),
        )
        list += Check(
            "정확한 시각에 알람", "꺼져 있으면 몇 분씩 늦게 울릴 수 있어요",
            ReminderScheduler.canExact(context),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$pkg")) else null,
        )
        if (Build.VERSION.SDK_INT >= 34) {
            val nm = context.getSystemService(NotificationManager::class.java)
            list += Check(
                "잠금 화면에 알람 띄우기", "화면이 꺼져 있을 때 전체 화면 알람을 띄워요",
                nm.canUseFullScreenIntent(),
                Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:$pkg")),
            )
        }
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        list += Check(
            "배터리 최적화 제외", "절전 기능이 알람을 막지 않게 해요",
            pm.isIgnoringBatteryOptimizations(pkg),
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$pkg")),
        )
        return list
    }

    /** 제조사별로 따로 켜야 하는 설정 안내 (확인할 방법이 없어 안내만) */
    fun vendorHint(): String? {
        val m = Build.MANUFACTURER.lowercase()
        return when {
            m.contains("xiaomi") || m.contains("redmi") || m.contains("poco") ->
                "샤오미·레드미: 설정 → 앱 → 앱 관리 → 이 앱 → '자동 시작' 켜기, '배터리 절약' → '제한 없음'"
            m.contains("samsung") ->
                "삼성: 설정 → 배터리 → 백그라운드 사용 제한 → '절전 예외 앱'에 이 앱 추가"
            m.contains("oppo") || m.contains("realme") || m.contains("oneplus") || m.contains("vivo") ->
                "설정 → 배터리 → 이 앱 → '백그라운드 활동 허용', '자동 실행' 켜기"
            m.contains("huawei") || m.contains("honor") ->
                "설정 → 배터리 → 앱 실행 → 이 앱 '수동 관리'로 바꾸고 모두 켜기"
            else -> null
        }
    }

    fun appSettings(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
}
