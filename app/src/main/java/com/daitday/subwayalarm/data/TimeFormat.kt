package com.daitday.subwayalarm.data

import java.time.LocalTime
import java.time.format.DateTimeFormatter

/** 소요 시간 표기: "약 38분", "약 1시간 5분" */
fun formatDuration(seconds: Int): String {
    val min = ((seconds + 59) / 60).coerceAtLeast(1)
    return if (min < 60) "약 ${min}분" else "약 ${min / 60}시간" + (if (min % 60 > 0) " ${min % 60}분" else "")
}

/** 지금부터 [seconds] 뒤의 시각 "08:42" */
fun arrivalClock(seconds: Int): String =
    LocalTime.now().plusSeconds(seconds.toLong()).format(DateTimeFormatter.ofPattern("HH:mm"))
