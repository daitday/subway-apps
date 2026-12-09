package com.daitday.subwayalarm.data

import org.json.JSONArray
import org.json.JSONObject

/** 아침 준비 루틴의 한 항목 (예: 🚿 씻기 20분) */
data class RoutineItem(val id: Long, val emoji: String, val label: String, val minutes: Int) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("emoji", emoji).put("label", label).put("minutes", minutes)

    companion object {
        fun fromJson(o: JSONObject) = RoutineItem(o.optLong("id", PlanLeg.newId()), o.optString("emoji", "•"), o.optString("label"), o.optInt("minutes", 10))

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
    }
}
