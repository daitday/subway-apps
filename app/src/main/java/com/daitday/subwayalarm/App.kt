package com.daitday.subwayalarm

import android.app.Application
import com.daitday.subwayalarm.data.AppLog

/** 앱 시작: 진단 로그(앱이 죽은 이유 포함) 준비 */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        AppLog.init(this)
        AppLog.i(this, "앱", "프로세스 시작 · 버전 ${BuildConfig.VERSION_NAME}")
    }
}
