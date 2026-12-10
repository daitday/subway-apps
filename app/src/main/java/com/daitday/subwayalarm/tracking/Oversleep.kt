package com.daitday.subwayalarm.tracking

import android.content.Context
import com.daitday.subwayalarm.data.AlarmItem
import com.daitday.subwayalarm.data.Prefs
import com.daitday.subwayalarm.data.RoutineItem

/**
 * 늦잠의 대가: 지금(또는 몇 분 더 자고) 일어나면, 나서야 할 시각까지 남은 시간에
 * 내가 정한 아침 준비 항목이 다 들어가는지 맞춰 보고, 무엇을 줄이거나 빼야 하는지 알려줘요.
 *
 * 줄이는 순서 (내 계획을 최대한 지키도록):
 *  1. 꼭 필요하지 않은 항목(식사·커피·화장·머리·짐 등)을 목록의 뒤에서부터 줄이고, 다 줄이면 빼기
 *  2. 그래도 모자라면 꼭 필요한 항목(씻기·옷 입기)을 최소 [MIN_ESSENTIAL]분까지 줄이기
 *  3. 그래도 모자라면 나서는 게 늦어짐 → 🎯 도착 목표·약속에 몇 분 늦는지
 */
object Oversleep {
    private const val MIN_ESSENTIAL = 3

    data class Result(
        /** 화면·알림용 (예: '🍚 식사는 못 하고, 🚿 씻기는 10분만') */
        val text: String,
        /** 음성용 */
        val speech: String,
        /** 계획대로 가능하면 true */
        val ok: Boolean,
    )

    /** 받침이 있으면 '은', 없으면 '는' */
    private fun eun(word: String): String {
        val c = word.trim().lastOrNull() ?: return "는"
        if (c !in '가'..'힣') return "는"
        return if ((c - '가') % 28 != 0) "은" else "는"
    }

    private fun essential(i: RoutineItem) = i.label.contains("씻") || i.label.contains("옷") || i.label.contains("샤워")

    /**
     * [available] = 일어나서 나서야 할 시각까지 쓸 수 있는 분, [buffer] = 약속보다 일찍 도착하는 분.
     */
    fun squeeze(items: List<RoutineItem>, available: Int, buffer: Int): Result {
        val total = items.sumOf { it.minutes }
        var deficit = total - available
        if (deficit <= 0) {
            val spare = -deficit
            return Result(
                "지금 일어나면 계획대로 준비할 수 있어요" + (if (spare > 0) " (여유 ${spare}분)" else ""),
                "지금 일어나면 계획대로 준비할 수 있어요.", true,
            )
        }
        val minutes = items.associate { it.id to it.minutes }.toMutableMap()
        val dropped = mutableListOf<RoutineItem>()
        val shortened = mutableListOf<RoutineItem>()
        // 1) 필수가 아닌 것부터, 목록 뒤에서부터
        for (i in items.reversed().filterNot { essential(it) }) {
            if (deficit <= 0) break
            val m = minutes[i.id]!!
            if (m <= deficit) { deficit -= m; minutes[i.id] = 0; dropped += i }
            else { minutes[i.id] = m - deficit; deficit = 0; shortened += i }
        }
        // 2) 필수 항목은 최소한까지
        for (i in items.reversed().filter { essential(it) }) {
            if (deficit <= 0) break
            val m = minutes[i.id]!!
            val cut = minOf(deficit, (m - MIN_ESSENTIAL).coerceAtLeast(0))
            if (cut > 0) { minutes[i.id] = m - cut; deficit -= cut; shortened += i }
        }
        val parts = mutableListOf<String>()
        val says = mutableListOf<String>()
        if (dropped.isNotEmpty()) {
            parts += dropped.joinToString(", ") { "${it.emoji} ${it.label}" } + eun(dropped.last().label) + " 못 하고"
            says += dropped.joinToString(", ") { it.label } + eun(dropped.last().label) + " 못 하고"
        }
        shortened.distinctBy { it.id }.forEach { i ->
            parts += "${i.emoji} ${i.label}${eun(i.label)} ${minutes[i.id]}분만"
            says += "${i.label}${eun(i.label)} ${minutes[i.id]}분만 하고"
        }
        // 3) 그래도 모자라면 늦게 나섬
        val late = deficit
        val lateText = when {
            late <= 0 -> "가야 해요"
            late <= buffer -> "가도 ${late}분 늦게 나서요 (약속엔 ${buffer - late}분 전 도착)"
            else -> "가도 약속에 ${late - buffer}분 늦어요"
        }
        val lateSpeech = when {
            late <= 0 -> "가야 해요."
            late <= buffer -> "가도 ${late}분 늦게 나서요."
            else -> "가도 약속에 ${late - buffer}분 늦어요."
        }
        return Result(
            parts.joinToString(", ") + " " + lateText,
            "지금 일어나지 않으면 " + says.joinToString(", ") + " " + lateSpeech,
            false,
        )
    }

    /**
     * 알람 [alarmId]에서, 지금부터 [extraMin]분 더 자고 일어나면 어떻게 되는지.
     * [leaveAt] = 그날 나서야 할 시각(벽시계 ms).
     */
    fun forAlarm(context: Context, alarmId: Long, leaveAt: Long, extraMin: Int): Result? {
        val prefs = Prefs(context)
        val a = prefs.alarms.firstOrNull { it.id == alarmId }?.let { AlarmItem.withLearning(context, it) } ?: return null
        val items = DepartureAlarm.prepFor(prefs, a)
        if (items.isEmpty() || leaveAt <= 0) return null
        val available = ((leaveAt - System.currentTimeMillis()) / 60_000L).toInt() - extraMin
        return squeeze(items, available, a.bufferMin)
    }
}
