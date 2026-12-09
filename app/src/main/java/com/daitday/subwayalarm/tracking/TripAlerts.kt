package com.daitday.subwayalarm.tracking

import android.content.Context

/**
 * 추적 중 하차·도착 알림. 실제 추적과 개발자 모드의 기능 테스트가 같은 함수를 써서
 * 테스트에서 울리는 소리·진동·알림이 실제와 똑같습니다.
 */
object TripAlerts {
    fun twoBefore(context: Context, target: String, current: String, est: String, sound: Boolean) {
        Notifications.alert(context, "${target}까지 2정거장$est", "현재 $current$est · 곧 도착합니다", arrival = false)
        AlarmPlayer.short(context, sound)
    }

    fun oneBefore(context: Context, target: String, unit: String, current: String, est: String, sound: Boolean) {
        Notifications.alert(context, "다음 ${unit}은 ${target}입니다$est", "내릴 준비를 하세요 (현재 $current$est)", arrival = false)
        AlarmPlayer.short(context, sound)
    }

    /** 최종 목적지 도착: 끌 때까지 울리는 도착 알람 */
    fun arrived(context: Context, target: String, sound: Boolean) {
        Notifications.alert(context, "$target 도착!", "지금 내리세요. 알림을 눌러 알람을 끌 수 있어요.", arrival = true)
        AlarmPlayer.arrival(context, sound)
    }

    /** 시간으로만 도착을 추정했을 때(GPS 미확인): 확인 요청 */
    fun estimatedArrival(context: Context, target: String, sound: Boolean) {
        Notifications.alert(
            context, "곧 $target 도착 예정",
            "GPS 신호가 약해서 시간으로 계산했어요. 안내 방송·역 이름을 확인하고 내리세요.", arrival = false,
        )
        AlarmPlayer.short(context, sound)
    }

    /** 갈아탈 곳에서 내리기 */
    fun alightTransfer(context: Context, title: String, text: String, sound: Boolean) {
        Notifications.alert(context, title, text, arrival = false)
        AlarmPlayer.short(context, sound)
    }
}
