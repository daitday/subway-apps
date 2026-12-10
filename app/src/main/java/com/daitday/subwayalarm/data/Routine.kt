package com.daitday.subwayalarm.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * 아침 준비 항목 (예: 🚿 씻기 20분).
 * [cond]가 있으면 날씨 항목: [COND_RAIN] 비 오는 날만, [COND_SNOW] 눈 오는 날만 [minutes]만큼 더 일찍 깨워요.
 */
data class RoutineItem(val id: Long, val emoji: String, val label: String, val minutes: Int, val cond: String = "") {
    val isWeather: Boolean get() = cond.isNotEmpty()

    fun toJson(): JSONObject = JSONObject().put("id", id).put("emoji", emoji).put("label", label).put("minutes", minutes).put("cond", cond)

    companion object {
        const val COND_RAIN = "rain"
        const val COND_SNOW = "snow"

        fun fromJson(o: JSONObject) = RoutineItem(
            o.optLong("id", PlanLeg.newId()), o.optString("emoji", "•"), o.optString("label"), o.optInt("minutes", 10), o.optString("cond", ""),
        )

        fun listToJson(list: List<RoutineItem>): String = JSONArray().apply { list.forEach { put(it.toJson()) } }.toString()

        fun listFromJson(text: String?): List<RoutineItem>? {
            if (text == null) return null
            return runCatching {
                val arr = JSONArray(text)
                (0 until arr.length()).map { fromJson(arr.getJSONObject(it)) }
            }.getOrNull()
        }

        /** 처음 쓰는 사람을 위한 기본 루틴 */
        fun defaults() = listOf(
            RoutineItem(PlanLeg.newId(), "🚿", "씻기", 20),
            RoutineItem(PlanLeg.newId(), "👔", "옷 입기", 10),
        )

        /** 추가할 때 고를 수 있는 예시 */
        val presets = listOf(
            "🚿" to "씻기", "👔" to "옷 입기", "🍞" to "아침 식사", "💄" to "화장", "☕" to "커피", "🧴" to "머리 손질", "🎒" to "짐 챙기기",
        )

        /** 알람 편집의 [+] 버튼들: (이모지, 이름, 기본 분, 날씨 조건) */
        data class Preset(val emoji: String, val label: String, val minutes: Int, val cond: String = "")
        val quickAdd = listOf(
            Preset("🚿", "씻기", 20),
            Preset("🍚", "식사", 15),
            Preset("👔", "옷 입기", 10),
            Preset("💄", "화장", 15),
            Preset("🎒", "짐 챙기기", 5),
            Preset("🌧", "비 오면", 15, COND_RAIN),
            Preset("❄️", "눈 오면", 30, COND_SNOW),
        )

        fun from(p: Preset) = RoutineItem(PlanLeg.newId(), p.emoji, p.label, p.minutes, p.cond)
    }
}
