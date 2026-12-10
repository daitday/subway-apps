package com.daitday.subwayalarm.data

/**
 * 어디 가는지(장소 종류)에 따라 '약속 몇 분 전에 도착해야 지각이 아닌지' 권장값.
 * 약속 시각 − 권장 분 = 🎯 도착 목표. 알람·나서야 할 시각·기상 시각이 모두 이 도착 목표에 맞춰 앞당겨져요.
 * 권장값은 일반적인 기준이고, 사용자가 여유 시간을 직접 바꿀 수 있어요.
 */
object Place {
    data class Type(val key: String, val emoji: String, val name: String, val early: Int, val why: String)

    val types = listOf(
        Type("work", "🏢", "회사 출근", 15, "출근 시각엔 이미 자리에 앉아 있어야 해요. 엘리베이터·옷 정리·자리 준비까지 15분 전 도착을 권해요."),
        Type("meeting", "💼", "업무 미팅", 10, "건물 출입 등록·회의실 찾기·인사까지 10분 전이면 여유 있어요."),
        Type("interview", "🎤", "면접·시험", 30, "입실 마감·신분 확인·마음 정리까지 30분 전. 늦으면 기회 자체가 사라져요."),
        Type("friend", "🤝", "친구 약속", 5, "식당·카페 약속은 5분 전이면 충분해요."),
        Type("event", "🎫", "행사·공연", 20, "입장 줄·짐 검사·좌석 찾기에 20분 전을 권해요."),
        Type("hospital", "🏥", "병원 진료", 15, "접수·문진표 작성에 15분 전을 권해요."),
        Type("school", "🏫", "학교·학원", 10, "출석 확인 전에 자리에 앉을 수 있게 10분 전."),
        Type("train", "🚄", "기차·고속버스", 20, "표 확인·승강장 찾기, 출발 직전엔 문이 닫히니 20분 전."),
    )

    fun of(key: String?): Type? = types.firstOrNull { it.key == key }

    /**
     * 경로가 복잡할수록 늦을 위험이 커서 더하는 '지연 대비' 분:
     * 환승 1회당 2분(놓치면 다음 차), 버스가 있으면 3분(신호·막힘), 탈것이 3개 이상이면 2분 더.
     */
    fun delayRisk(plan: Plan): Int {
        val rides = plan.legs.count { it !is PlanLeg.Walk }
        val transfers = (rides - 1).coerceAtLeast(0)
        val bus = plan.legs.any { it is PlanLeg.Bus }
        return transfers * 2 + (if (bus) 3 else 0) + (if (rides >= 3) 2 else 0)
    }

    fun riskText(plan: Plan): String {
        val rides = plan.legs.count { it !is PlanLeg.Walk }
        val parts = buildList {
            if (rides > 1) add("환승 ${rides - 1}회")
            if (plan.legs.any { it is PlanLeg.Bus }) add("버스")
        }
        return parts.joinToString("·")
    }

    /** 권장 여유 = 장소 권장 + 지연 대비 */
    fun recommended(type: Type, plan: Plan): Int = type.early + delayRisk(plan)
}
