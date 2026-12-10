package com.daitday.subwayalarm.ui

import android.app.Activity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.viewinterop.AndroidView
import com.daitday.subwayalarm.BuildConfig
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.MobileAds
import com.google.android.ump.ConsentRequestParameters
import com.google.android.ump.UserMessagingPlatform
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 광고: 메인 화면 맨 아래 배너 한 개만. 알람·추적·도착 화면에는 넣지 않아요.
 * 앱을 열 때 광고 동의(UMP, 필요한 지역에서만 동의 창)를 확인하고, 광고를 보여도 될 때만 광고 SDK를 시작합니다.
 */
object Ads {
    var ready by mutableStateOf(false)
        private set
    private val started = AtomicBoolean(false)

    fun init(activity: Activity) {
        val consent = UserMessagingPlatform.getConsentInformation(activity)
        consent.requestConsentInfoUpdate(
            activity, ConsentRequestParameters.Builder().build(),
            {
                UserMessagingPlatform.loadAndShowConsentFormIfRequired(activity) {
                    if (consent.canRequestAds()) start(activity)
                }
            },
            { if (consent.canRequestAds()) start(activity) },
        )
        if (consent.canRequestAds()) start(activity)
    }

    /** 개인정보 옵션(광고 동의 다시 고르기)이 필요한 지역인지 */
    fun privacyOptionsRequired(activity: Activity): Boolean =
        UserMessagingPlatform.getConsentInformation(activity).privacyOptionsRequirementStatus ==
            com.google.android.ump.ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED

    fun showPrivacyOptions(activity: Activity) = UserMessagingPlatform.showPrivacyOptionsForm(activity) {}

    private fun start(activity: Activity) {
        if (!started.compareAndSet(false, true)) return
        Thread { MobileAds.initialize(activity.applicationContext) { activity.runOnUiThread { ready = true } } }.start()
    }
}

/** 메인 화면 아래 배너 (화면 폭에 맞는 적응형) */
@Composable
fun AdBanner(modifier: Modifier = Modifier) {
    if (!Ads.ready) return
    val widthDp = LocalConfiguration.current.screenWidthDp
    var view by remember { mutableStateOf<AdView?>(null) }
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        AndroidView(
            factory = { ctx ->
                AdView(ctx).apply {
                    setAdSize(AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(ctx, widthDp))
                    adUnitId = BuildConfig.ADMOB_BANNER_ID
                    loadAd(AdRequest.Builder().build())
                    view = this
                }
            },
        )
    }
    DisposableEffect(Unit) { onDispose { view?.destroy() } }
}
