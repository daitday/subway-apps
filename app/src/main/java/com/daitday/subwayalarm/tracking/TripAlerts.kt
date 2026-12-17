package com.daitday.subwayalarm.tracking

import android.content.Context
import com.daitday.subwayalarm.data.Prefs

/**
 * 추적 중 하차·도착 알림. 실제 추적과 관리자 화면의 기능 테스트가 같은 함수를 써서
 * 테스트에서 울리는 음성·소리·진동·알림이 실제와 똑같습니다.
 *
 * 알림은 항상 화면에 띄우고, 소리는 음성 안내로 말해 줍니다 (예: "신도림역까지 2정거장 남았습니다").
 * 음성 안내를 끄거나 음성 엔진을 못 쓰면 기존 알림음, 소리를 끄면 진동만.
 */
object TripAlerts {
    private fun voiceOn(context: Context, sound: Boolean) = sound && Prefs(context).voiceGuide

    /** 진동 + 음성(못 쓰면 알림음) */
    private fun announce(context: Context, sound: Boolean, speech: String) {
        if (voiceOn(context, sound)) {
            AlarmPlayer.short(context, false)
            Voice.speak(context, speech, fallback = { AlarmPlayer.short(context, true) })
        } else AlarmPlayer.short(context, sound)
    }

    private fun place(name: String, unit: String) = if (name.endsWith(unit)) name else "$name$unit"

    fun twoBefore(context: Context, target: String, current: String, est: String, sound: Boolean, unit: String = "역") {
        Notifications.alert(context, "${target}까지 2정거장$est", "현재 $current$est · 곧 도착합니다", arrival = false)
        announce(context, sound, "${place(target, unit)}까지 2정거장 남았습니다.")
    }

    fun oneBefore(context: Context, target: String, unit: String, current: String, est: String, sound: Boolean) {
        Notifications.alert(context, "다음 ${unit}은 ${target}입니다$est", "내릴 준비를 하세요 (현재 $current$est)", arrival = false)
        announce(context, sound, "다음 ${unit}은 ${place(target, unit)}입니다. 내릴 준비를 하세요.")
    }

    /** 최종 목적지 도착: 음성으로 알린 뒤 진동 10회(약 12초) 울리는 도착 알람 */
    fun arrived(context: Context, target: String, sound: Boolean, unit: String = "역") {
        Notifications.alert(context, "$target 도착!", "지금 내리세요. 알림을 눌러 알람을 끌 수 있어요.", arrival = true)
        if (voiceOn(context, sound)) {
            AlarmPlayer.short(context, false)
            val gen = AlarmPlayer.generation
            Voice.speak(
                context, "${place(target, unit)}에 도착했습니다. 지금 내리세요.",
                // 말하는 동안 알림을 지우거나 끄기를 눌렀으면 알람을 다시 울리지 않음
                onDone = { if (AlarmPlayer.generation == gen) AlarmPlayer.arrival(context, sound) },
            )
        } else AlarmPlayer.arrival(context, sound)
    }

    /** 시간으로만 도착을 추정했을 때(GPS 미확인): 확인 요청 */
    fun estimatedArrival(context: Context, target: String, sound: Boolean, unit: String = "역") {
        Notifications.alert(
            context, "곧 $target 도착 예정",
            "GPS 신호가 약해서 시간으로 계산했어요. 안내 방송·역 이름을 확인하고 내리세요.", arrival = false,
        )
        announce(context, sound, "곧 ${place(target, unit)}입니다. 안내 방송을 확인하고 내리세요.")
    }

    /** 갈아탈 곳에서 내리기·환승 안내 */
    fun alightTransfer(context: Context, title: String, text: String, sound: Boolean) {
        Notifications.alert(context, title, text, arrival = false)
        announce(context, sound, "$title. $text")
    }
}
