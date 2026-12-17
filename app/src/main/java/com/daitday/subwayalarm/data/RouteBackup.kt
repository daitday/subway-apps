package com.daitday.subwayalarm.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * 📤📥 경로 백업 파일: 고른 저장 경로를 휴대폰에 파일(.json)로 저장하고, 나중에 그 파일을 불러와 되살려요.
 * 파일에는 경로 구간·이름·약속 시각·여유·장소·준비 항목·나설 수 있는 시각 등 '경로 설정'만 들어가요
 * (학습 기록·알람·자동 추적은 안 들어감).
 */
object RouteBackup {
    const val KIND = "jigaknono-routes"

    fun export(list: List<Favorite>, appVersion: String): String = JSONObject()
        .put("kind", KIND).put("version", 1).put("app", appVersion)
        .put("exportedAt", System.currentTimeMillis())
        .put("routes", JSONArray().apply { list.forEach { put(it.toJson()) } })
        .toString(2)

    /** 파일 내용 → 경로 목록 (형식이 아니면 null) */
    fun parse(text: String): List<Favorite>? = runCatching {
        val t = text.trim()
        val arr = if (t.startsWith("[")) JSONArray(t) else JSONObject(t).getJSONArray("routes")
        (0 until arr.length()).map { Favorite.fromJson(arr.getJSONObject(it)) }
    }.getOrNull()?.takeIf { it.isNotEmpty() }

    /** 내용 비교용 (id·저장 시각·즐겨찾기·알림 표시는 빼고) */
    fun contentKey(f: Favorite): String {
        val o = f.copy(plan = f.effectivePlan()).toJson()
        listOf("id", "savedAt", "starred", "reminder", "hour", "minute", "days", "from", "to", "bus", "busBefore").forEach { o.remove(it) }
        return o.toString()
    }

    enum class Status { NEW, SAME, CONFLICT }

    data class Item(val incoming: Favorite, val status: Status, val existing: Favorite?)

    /** 같은 이름(없으면 같은 요약)의 저장 경로와 비교 */
    fun compare(incoming: List<Favorite>, current: List<Favorite>): List<Item> = incoming.map { f ->
        val ex = current.firstOrNull { it.title == f.title }
        when {
            ex == null -> Item(f, Status.NEW, null)
            contentKey(ex) == contentKey(f) -> Item(f, Status.SAME, ex)
            else -> Item(f, Status.CONFLICT, ex)
        }
    }

    /** 두 경로가 무엇이 다른지 한 줄로 */
    fun diffText(a: Favorite, b: Favorite): String {
        val d = mutableListOf<String>()
        if (a.effectivePlan().signature() != b.effectivePlan().signature()) d += "구간"
        if (a.targetMinute != b.targetMinute || a.byArrival != b.byArrival || a.departMinute != b.departMinute) d += "약속·나서는 시각"
        if (a.bufferMin != b.bufferMin) d += "여유"
        if (a.place != b.place) d += "장소"
        if (a.prep != b.prep) d += "준비 항목"
        if (a.readyMinute != b.readyMinute || a.readyDelay != b.readyDelay) d += "나설 수 있는 시각"
        return d.ifEmpty { listOf("세부 설정") }.joinToString(", ")
    }
}
