package com.daitday.subwayalarm

import android.app.AlarmManager
import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.daitday.subwayalarm.data.AlarmItem
import com.daitday.subwayalarm.data.Calibrator
import com.daitday.subwayalarm.data.Favorite
import com.daitday.subwayalarm.data.Guard
import com.daitday.subwayalarm.data.Habit
import com.daitday.subwayalarm.data.Plan
import com.daitday.subwayalarm.data.PlanLeg
import com.daitday.subwayalarm.data.Predictor
import com.daitday.subwayalarm.data.Prefs
import com.daitday.subwayalarm.data.RoutineItem
import com.daitday.subwayalarm.data.SubwayData
import com.daitday.subwayalarm.tracking.AutoTrack
import com.daitday.subwayalarm.tracking.DepartureAlarm
import com.daitday.subwayalarm.tracking.RideAsk
import com.daitday.subwayalarm.ui.AppViewModel
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * 전체 구동 시뮬레이션: 실제 앱과 같은 경로(뷰모델 → 알람 계산 → 예약)로 여러 상황을 돌려 보고
 * 지켜야 할 규칙(불변식)을 검사한다. 결과는 build/sim-report.txt 에 사람이 읽을 수 있게 남김.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = App::class)
class SimulationTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val report = StringBuilder()
    private val issues = mutableListOf<String>()

    private fun r(s: String) { report.append(s).append('\n'); println("SIM| $s") }
    private fun check(ok: Boolean, what: String) { if (ok) r("   ✅ $what") else { r("   ❌ $what"); issues += what } }

    @After fun dump() {
        val f = File("build/sim-report.txt")
        f.parentFile?.mkdirs()
        f.appendText(report.toString())
    }

    // ---------- 공통 준비 ----------
    private val prep42 = listOf(
        RoutineItem(1L, "🚿", "준비 A", 15), RoutineItem(2L, "👔", "준비 B", 12), RoutineItem(3L, "🍚", "준비 C", 15),
    )

    private fun commute(readyLeftover: Boolean) = Favorite(
        id = 101, name = "아침", from = "시청", to = "종각",
        plan = Plan(listOf(PlanLeg.Walk(11L, "걷기", 5), PlanLeg.Subway(12L, "시청", "종각"), PlanLeg.Walk(13L, "걷기", 10))),
        targetMinute = 10 * 60, bufferMin = 15, prep = prep42,
        readyMinute = if (readyLeftover) 19 * 60 else null, deadline = true,
    )

    private fun homebound() = Favorite(
        id = 102, name = "저녁", from = "종각", to = "시청",
        plan = Plan(listOf(PlanLeg.Subway(21L, "종각", "시청"), PlanLeg.Walk(22L, "걷기", 5))),
        targetMinute = 21 * 60, bufferMin = 0, readyMinute = 19 * 60, deadline = false,
    )

    private fun prefs() = Prefs(app)

    private fun freshVm(): AppViewModel = AppViewModel(app)

    private fun setupAlarm(vm: AppViewModel, fav: Favorite, anchor: Int = -1): AlarmItem {
        vm.saveFavorite(fav)
        vm.applyFavorite(fav)
        val d = vm.newAlarmDraft().copy(name = "${fav.name} 기상", favoriteId = fav.id, prep = fav.prep, days = Favorite.EVERYDAY, wakeAnchor = anchor)
        vm.saveAlarm(d)
        return prefs().alarms.first { it.favoriteId == fav.id }
    }

    /** 마지막 예약 로그 한 줄 */
    /** 진단 로그는 백그라운드로 쓰이고 폴더가 프로세스 단위로 고정됨 → 그 폴더를 기다렸다 읽음 */
    private fun logLines(): List<String> {
        Thread.sleep(400)
        return com.daitday.subwayalarm.data.AppLog.folder(app).listFiles()?.sortedBy { it.name }?.flatMap { it.readLines() }.orEmpty()
    }

    private fun lastPlan(name: String): String? {
        Thread.sleep(400)
        val dir = com.daitday.subwayalarm.data.AppLog.folder(app)
        return dir.listFiles()?.sortedBy { it.name }?.flatMap { it.readLines() }
            ?.lastOrNull { it.contains("[알람] 예약 '$name'") }
    }

    private fun timeOf(line: String, label: String): LocalTime? =
        Regex("$label (\\d{2}):(\\d{2})").find(line)?.let { LocalTime.of(it.groupValues[1].toInt(), it.groupValues[2].toInt()) }

    private fun leaveOf(line: String): LocalTime? = Regex("나서기 \\d{4}-\\d{2}-\\d{2} (\\d{2}):(\\d{2})").find(line)
        ?.let { LocalTime.of(it.groupValues[1].toInt(), it.groupValues[2].toInt()) }

    private fun baseOf(line: String): LocalTime? = Regex("기본 (\\d{2}):(\\d{2})").find(line)
        ?.let { LocalTime.of(it.groupValues[1].toInt(), it.groupValues[2].toInt()) }

    private fun mins(a: LocalTime, b: LocalTime) = Math.floorMod(b.toSecondOfDay() / 60 - a.toSecondOfDay() / 60, 24 * 60)

    private fun scheduledCount(): Int = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms.size

    /** 공통 불변식: 기상 ≤ 나서기, 당김 ≤ 30분, 기준 기상 −10분 아래로 안 내려감(승인 없으면) */
    private fun invariants(line: String, anchor: Int) {
        val wake = timeOf(line, "기상"); val leave = leaveOf(line); val base = baseOf(line)
        r("   예약: ${line.substringAfter("): ")}")
        if (leave != null && base != null) check(mins(leave, base) in 0..30, "나서기는 기본보다 0~30분 이르게 (실제 ${mins(leave, base)}분)")
        if (wake != null && leave != null) check(mins(wake, leave) in 1..180, "기상 → 나서기 1~180분 (실제 ${mins(wake, leave)}분)")
        if (wake != null && anchor >= 0) {
            val a = LocalTime.of(anchor / 60, anchor % 60)
            val diff = Math.floorMod(a.toSecondOfDay() / 60 - wake.toSecondOfDay() / 60 + 720, 1440) - 720
            check(diff in 0..DepartureAlarm.WAKE_PULL, "기준 기상 ${a} 에서 0~${DepartureAlarm.WAKE_PULL}분만 당김 (실제 ${diff}분)")
        }
    }

    // ---------- 시나리오 ----------

    @Test fun s01_아침_기본_계산() {
        r("\n== S1 아침 경로 기본 계산 (학습 없음, 기준 기상 자동) ==")
        val vm = freshVm(); val a = setupAlarm(vm, commute(false))
        r("   알람: 약속 ${AlarmItem.hhmm(a.targetMinute)} · 여유 ${a.bufferMin}분 · 이동 ${a.offsetSec / 60}분 · 나서기 ${AlarmItem.hhmm(a.leaveMinute)} · 기상 ${AlarmItem.hhmm(a.wakeMinute)}")
        check(a.offsetSec > 0, "이동 시간이 계산됨")
        val line = lastPlan("아침 기상"); check(line != null, "예약 로그가 남음")
        line?.let { invariants(it, -1); check(timeOf(it, "기상") == LocalTime.of(a.wakeMinute / 60, a.wakeMinute % 60), "예약 기상 = 화면 기상") }
        check(scheduledCount() > 0, "시스템 알람이 예약됨 (${scheduledCount()}개)")
        assertTrue(issues.joinToString("\n"), issues.isEmpty())
    }

    @Test fun s02_아침에_저녁_나설시각이_남아있어도() {
        r("\n== S2 아침 경로에 저녁용 '나설 수 있는 시각 19:00'이 남아 있음 ==")
        val vm = freshVm(); val a = setupAlarm(vm, commute(true))
        r("   lateByReady=${a.lateByReady(false)} · 나서기 ${AlarmItem.hhmm(a.leaveMinute)} · 탑승 ${AlarmItem.hhmm(a.boardMinute)}")
        check(a.lateByReady(false) == 0, "먼 나설 수 있는 시각은 무시")
        check(a.leaveMinute in 6 * 60..10 * 60, "나서기가 아침 (${AlarmItem.hhmm(a.leaveMinute)})")
        check(a.boardMinute in 6 * 60..10 * 60, "탑승이 아침 (${AlarmItem.hhmm(a.boardMinute)})")
        lastPlan("아침 기상")?.let { invariants(it, -1) }
        assertTrue(issues.joinToString("\n"), issues.isEmpty())
    }

    @Test fun s03_기준기상_있음_학습_과다() {
        r("\n== S3 기준 기상 08:00 + 학습이 잔뜩 쌓인 경우 (준비 76분·조건·예측·보정·습관) ==")
        val vm = freshVm(); val fav = commute(false)
        val a0 = setupAlarm(vm, fav, anchor = 8 * 60)
        val c: Context = app
        // 🧴 준비 76분 기록 3번
        val p = prefs()
        repeat(3) { i ->
            val wake = System.currentTimeMillis() - (i + 1) * 86_400_000L
            p.recordWake(wake); p.recordRealLeave(wake + 76 * 60_000L)
        }
        r("   준비 학습: ${p.learnedPrepMinutes()}분 (기록 ${p.prepSamples()})")
        // 🛡 조건, 🚪 습관, 🤖 예측 기록
        val today = LocalDate.now()
        Guard.learn(c, fav.id, fav.title, today, "", late = 15, leaveDelay = 0, segOver = listOf("지하철" to 13), calibratedMin = 0)
        repeat(3) { i -> Habit.record(c, fav.id, today.minusDays(i + 1L), 25, 20) }
        repeat(5) { i ->
            Predictor.record(c, fav.id, Predictor.Trip(today.minusDays(i + 1L).toEpochDay(), today.minusDays(i + 1L).dayOfWeek.value, "", 20, 12, 0, emptyList(), 70, 85))
        }
        r("   조건 ${Guard.extraMin(c, fav.id, today.plusDays(1), "")}분 · 습관 ${Habit.shiftMin(c, fav.id)}분 · 예측 ${Predictor.predict(c, fav.id, today.plusDays(1), "")?.minutes}분")
        DepartureAlarm.schedule(c)
        val line = lastPlan("아침 기상"); check(line != null, "예약 로그")
        line?.let { invariants(it, a0.wakeAnchor) }
        val ask = logLines().any { it.contains("보다 일찍 필요") }
        r("   기준보다 일찍 필요 → 물어봄: $ask")
        assertTrue(issues.joinToString("\n"), issues.isEmpty())
    }

    @Test fun s04_그날만_기상_승인() {
        r("\n== S4 '07:40에 깨워 주세요' 승인한 날 ==")
        val vm = freshVm(); val a = setupAlarm(vm, commute(false), anchor = 8 * 60)
        val leave = DepartureAlarm.nextLeave(a) ?: return
        val day = leave.toLocalDate()
        DepartureAlarm.setWakeOverride(app, a.id, day.toEpochDay(), 7 * 60 + 40)
        val line = lastPlan("아침 기상")
        r("   ${line?.substringAfter("): ")}")
        check(line?.let { timeOf(it, "기상") } == LocalTime.of(7, 40), "승인한 날은 07:40")
        assertTrue(issues.joinToString("\n"), issues.isEmpty())
    }

    @Test fun s05_저녁형_알람() {
        r("\n== S5 저녁형(나설 수 있는 19:00) 출발 알림 ==")
        val vm = freshVm(); val fav = homebound()
        vm.saveFavorite(fav); vm.applyFavorite(fav)
        val d = vm.newAlarmDraft().copy(name = "저녁 출발", favoriteId = fav.id, wakeOn = false, departOn = true, days = Favorite.EVERYDAY)
        vm.saveAlarm(d)
        val a = prefs().alarms.first { it.favoriteId == fav.id }
        r("   hasTarget=${a.hasTarget} · 나서기 ${AlarmItem.hhmm(a.leaveMinute)} · ready ${a.readyMinute}")
        val line = lastPlan("저녁 출발")
        r("   ${line?.substringAfter("): ") ?: "(예약 없음)"}")
        line?.let { l -> leaveOf(l)?.let { check(!it.isBefore(LocalTime.of(19, 0)), "나설 수 있는 시각 전에 나서라고 하지 않음 (${it})") } }
        assertTrue(issues.joinToString("\n"), issues.isEmpty())
    }

    @Test fun s06_현황판_다음알람_표시() {
        r("\n== S6 현황판 '다음 알람' = 실제 예약 ==")
        val vm = freshVm(); val a = setupAlarm(vm, commute(false), anchor = 8 * 60)
        val shown = DepartureAlarm.nextFirstRing(a, context = app)
        val stored = DepartureAlarm.scheduledNext(app, a)
        r("   표시 $shown · 예약 ${stored?.first} (단계 ${stored?.second}) · 기상 표시=${vm.nextIsWake(a)}")
        check(shown != null && shown == stored?.first, "표시 시각 = 예약 시각")
        assertTrue(issues.joinToString("\n"), issues.isEmpty())
    }

    @Test fun s07_마이그레이션_꼬인상태() {
        r("\n== S7 업데이트 마이그레이션: 아침 경로에 19:00 남음 + 학습 기록 ==")
        val sp = app.getSharedPreferences("subway_alarm", Context.MODE_PRIVATE)
        val vm = freshVm(); val a = setupAlarm(vm, commute(true))
        sp.edit().remove("migrate560").remove("migrate561").apply()
        val m560 = App::class.java.getDeclaredMethod("migrate560").apply { isAccessible = true }
        val m561 = App::class.java.getDeclaredMethod("migrate561").apply { isAccessible = true }
        m560.invoke(app); m561.invoke(app)
        val after = prefs().alarms.first { it.id == a.id }
        r("   기준 기상 ${AlarmItem.hhmm(after.wakeAnchor)} · 나서기 ${AlarmItem.hhmm(after.leaveMinute)}")
        val expect = Math.floorMod(after.leaveMinute - 42, 1440).let { ((it + 9) / 10 * 10) % 1440 }
        check(after.wakeAnchor == expect, "기준 기상 = 나서기 − 준비 42분 (10분 올림) = ${AlarmItem.hhmm(expect)}")
        check(after.wakeAnchor in 5 * 60..10 * 60, "기준 기상이 아침")
        assertTrue(issues.joinToString("\n"), issues.isEmpty())
    }

    @Test fun s08_자동추적_위치진입_조건() {
        r("\n== S8 🛰 출발 자동 인식: 요일·시각 창·쿨다운 ==")
        val vm = freshVm(); val fav = commute(false); vm.saveFavorite(fav)
        val src = AutoTrack::class.java.declaredMethods.map { it.name }
        r("   AutoTrack 메서드: ${src.filter { !it.contains("$") }.sorted().joinToString()}")
        val now = LocalTime.now()
        r("   지금 ${now} · 평소 나서기 ±3시간 밖이면 시작 안 함 (로그 확인)")
        vm.applyFavorite(fav)
        val item = vm.newAlarmDraft().copy(id = 555, favoriteId = fav.id, days = Favorite.EVERYDAY, enabled = true)
        prefs().autoTrack = listOf(item)
        r("   자동 추적 항목: 평소 나서기 ${AlarmItem.hhmm(item.leaveMinute)} · ready ${item.readyMinute} → 기준 ${AlarmItem.hhmm(item.readyNearLeave().takeIf { it >= 0 } ?: item.leaveMinute)}")
        runCatching { AutoTrack.onEnter(app, fav.id) }.onFailure { r("   onEnter 예외: ${it}"); issues += "AutoTrack.onEnter 예외: $it" }
        val log = logLines().filter { it.contains("[자동추적]") }.takeLast(3)
        r("   로그: ${log.joinToString(" / ")}")
        val usualMin = item.readyNearLeave().takeIf { it >= 0 } ?: item.leaveMinute
        val diff = Math.abs(Math.floorMod(now.hour * 60 + now.minute - usualMin + 720, 1440) - 720)
        if (diff > 180) check(log.any { it.contains("시작 안 함") }, "평소 시각 밖(${diff}분)이면 시작 안 함")
        else check(log.any { it.contains("출발 감지") || it.contains("추적 중") }, "평소 시각 안(${diff}분)이면 시작")
        // 아침 경로에 저녁 19:00이 남아 있어도 기준은 아침 나서기여야 함
        val bad = item.copy(readyMinute = 19 * 60)
        check(bad.readyNearLeave() < 0, "먼 나설 수 있는 시각(19:00)은 출발 인식 기준에서 제외")
        assertTrue(issues.joinToString("\n"), issues.isEmpty())
    }

    @Test fun s09_탈때물어보기_시간대() {
        r("\n== S9 🔔 탈 때 물어보기: 자정 넘는 시간대·일회성 경로 ==")
        RideAsk.set(app, true, 22 * 60, 2 * 60)
        check(RideAsk.inWindow(app, 23 * 60), "23:00 은 창 안")
        check(RideAsk.inWindow(app, 60), "01:00 은 창 안")
        check(!RideAsk.inWindow(app, 2 * 60), "02:00 은 창 밖")
        check(!RideAsk.inWindow(app, 12 * 60), "12:00 은 창 밖")
        RideAsk.set(app, true, 9 * 60, 18 * 60)
        check(RideAsk.inWindow(app, 10 * 60) && !RideAsk.inWindow(app, 20 * 60), "낮 시간대 창")
        val plan = Plan(listOf(PlanLeg.Subway(1L, "시청", "종각")))
        check(plan.build(SubwayData.get(app)).route != null, "일회성 경로 시청→종각 만들어짐")
        assertTrue(issues.joinToString("\n"), issues.isEmpty())
    }

    @Test fun s10_보정_반복이상치() {
        r("\n== S10 🤖 구간 보정: 지하철이 매번 13분 더 걸림 ==")
        val sg = { a: Int -> Predictor.Seg("subway:test", "지하철 test", "", 32, a, 0) }
        val segs = listOf(sg(45), sg(47), sg(46))
        check(Calibrator.usable(segs).size == 3, "반복된 큰 차이는 진짜 소요로 인정")
        check(Calibrator.usable(listOf(sg(45))).isEmpty(), "한 번뿐인 큰 차이는 측정 오류로 봄")
        check(Calibrator.usable(listOf(sg(45), sg(20))).size == 0 || Calibrator.usable(listOf(sg(45), sg(20))).all { it.actual != 45 }, "엇갈린 값은 인정 안 함")
        assertTrue(issues.joinToString("\n"), issues.isEmpty())
    }

    @Test fun s11_주말_요일() {
        r("\n== S11 평일만 알람이면 주말엔 안 울림 ==")
        val vm = freshVm(); val fav = commute(false)
        vm.saveFavorite(fav); vm.applyFavorite(fav)
        vm.saveAlarm(vm.newAlarmDraft().copy(name = "평일 기상", favoriteId = fav.id, prep = prep42, days = Favorite.WEEKDAYS))
        val a = prefs().alarms.first { it.name == "평일 기상" }
        val next = DepartureAlarm.nextLeave(a, LocalDateTime.of(2027, 1, 1, 20, 0)) // 금요일 밤
        r("   금요일 밤 기준 다음 나서기: $next")
        check(next?.dayOfWeek?.value == 1, "다음은 월요일")
        assertTrue(issues.joinToString("\n"), issues.isEmpty())
    }

    @Test fun s12_기준보다_훨씬_일찍_필요하면_묻기() {
        r("\n== S12 기준 기상 08:40인데 학습상 더 일찍 필요 → 혼자 안 바꾸고 물어봄 ==")
        val vm = freshVm(); val fav = commute(false)
        setupAlarm(vm, fav, anchor = 8 * 60 + 40)
        val c: Context = app; val p = prefs(); val today = LocalDate.now()
        repeat(3) { i -> val w = System.currentTimeMillis() - (i + 1) * 86_400_000L; p.recordWake(w); p.recordRealLeave(w + 76 * 60_000L) }
        Guard.learn(c, fav.id, fav.title, today, "", late = 15, leaveDelay = 0, segOver = listOf("지하철" to 13), calibratedMin = 0)
        DepartureAlarm.schedule(c)
        val line = lastPlan("아침 기상"); check(line != null, "예약 로그")
        line?.let { invariants(it, 8 * 60 + 40) }
        val asked = logLines().any { it.contains("보다 일찍 필요") }
        check(asked, "기준보다 10분 넘게 일찍 필요하면 물어봄 (로그)")
        val posted = shadowOf(app.getSystemService(android.app.NotificationManager::class.java)).allNotifications
            .any { it.extras.getCharSequence(android.app.Notification.EXTRA_TITLE)?.contains("일어나야") == true }
        r("   알림 표시: $posted (알림 권한 없으면 로그만)")
        // 같은 날 다시 예약해도 또 묻지 않음
        val before = logLines().count { it.contains("보다 일찍 필요") }
        DepartureAlarm.schedule(c)
        check(logLines().count { it.contains("보다 일찍 필요") } == before, "같은 내용은 한 번만 물어봄")
        assertTrue(issues.joinToString("\n"), issues.isEmpty())
    }

    // ---------- 🛏 하차 지킴이 핵심: 지하(GPS 없음)에서 몇 정거장 전에 깨우는가 ----------

    private data class RideResult(val warn2Lead: Double, val warn1Lead: Double, val arriveLag: Double, val secondLag: Double = Double.NaN)

    /**
     * 지하철 [from]→[to]를 실제 속도 [f](계획 대비, 0.8 = 20% 빠름)로 달린다고 보고, 매 5초 tick.
     * [stopsSeen] = 정차 감지(가속도)가 잡히는 비율, [gpsEvery] = 몇 역마다 지상 GPS가 잡히는지 (0 = 없음)
     * 반환: 2정거장 전 알림이 실제 '도착 몇 초 전'에 왔는지, 1정거장 전, 도착 알림이 실제 도착보다 몇 초 늦었는지
     */
    private fun ride(from: String, to: String, f: Double, stopsSeen: Double, gpsEvery: Int, seed: Int = 1): RideResult {
        val b = Plan(listOf(PlanLeg.Subway(1L, from, to))).build(SubwayData.get(app))
        val r = b.route!!
        val segs = b.expectedSegmentSeconds(emptyMap())
        val waits = DoubleArray(r.stops.size)
        val t0 = 1_000_000L
        val tr = com.daitday.subwayalarm.tracking.StationTracker(r, true, segs, waits, t0, t0, t0)
        tr.onBoarded(t0)
        val last = r.stops.lastIndex
        val dwell = 30_000L
        // 실제 도착 시각 (역마다 30초 정차 포함)
        val arrive = LongArray(r.stops.size); arrive[0] = t0
        // 계획 구간 시간에는 정차가 이미 들어 있음 → 실제 = 계획 × f
        for (i in 0 until last) arrive[i + 1] = arrive[i] + (segs[i] * f * 1000).toLong()
        val rnd = java.util.Random(seed.toLong())
        var w2 = Double.NaN; var w1 = Double.NaN; var a0 = Double.NaN; var a1 = Double.NaN
        var t = t0
        val events = (1..last).map { it to arrive[it] + 8_000L }.toMutableList()
        while (t < arrive[last] + 15 * 60_000L && (a0.isNaN() || a1.isNaN())) {
            t += 5_000L
            // 정차 감지
            events.filter { it.second in (t - 5_000L + 1)..t }.forEach { (i, at) ->
                if (rnd.nextDouble() < stopsSeen) tr.onTrainStop(at)
                if (gpsEvery > 0 && i % gpsEvery == 0) {
                    val st = r.stops[i].station
                    tr.onLocation(st.lat, st.lon, 30f, at)
                }
            }
            tr.onTick(t)
            // 앱과 똑같이: 알림은 추정 위치와 '빠를 수도 있는' 안전 위치 중 앞선 쪽 기준
            val rem = last - maxOf(tr.currentIndex, tr.safeIndex(t))
            if (rem <= 2 && w2.isNaN()) w2 = (arrive[last - 2].coerceAtLeast(arrive[0]) - t) / 1000.0
            if (rem <= 1 && w1.isNaN()) w1 = (arrive[last - 1] - t) / 1000.0
            if (rem <= 0 && a0.isNaN()) a0 = (t - arrive[last]) / 1000.0
            if (tr.currentIndex >= last && a1.isNaN()) a1 = (t - arrive[last]) / 1000.0
        }
        return RideResult(w2, w1, a0, a1)
    }

    @Test fun s13_지하_하차알림_타이밍() {
        r("\n== S13 🛏 지하에서 GPS 없이: 실제 속도가 계획과 다를 때 하차 알림 타이밍 ==")
        r("   (2정거장/1정거장 전 값 = 그 역 실제 도착보다 몇 초 앞서 알렸나, 음수면 이미 지난 뒤 · 도착 값 = 실제 도착보다 몇 초 늦게 알렸나)")
        val cases = listOf(
            Triple(1.0, 0.0, 0), Triple(0.8, 0.0, 0), Triple(0.7, 0.0, 0), Triple(1.3, 0.0, 0),
            Triple(0.8, 1.0, 0), Triple(0.8, 0.5, 0), Triple(0.7, 1.0, 0), Triple(1.3, 1.0, 0), Triple(0.8, 0.0, 4), Triple(1.0, 1.0, 0),
        )
        for ((f, sp, g) in cases) {
            val res = ride("시청", "강변", f, sp, g)
            val name = "속도 ${"%.1f".format(f)}배 · 정차감지 ${(sp * 100).toInt()}% · GPS ${if (g == 0) "없음" else "${g}역마다"}"
            r("   $name → 2전 ${res.warn2Lead.toInt()}초 · 1전 ${res.warn1Lead.toInt()}초 · 첫 하차알람 ${res.arriveLag.toInt()}초 · 두번째(보통 추정) ${res.secondLag.toInt()}초 (음수=도착 전)")
            // 잠들어도 못 내리는 일이 없으려면: 문 닫히기(도착+30초) 전에 '도착' 알림, 1정거장 전 알림은 그 역 도착 전후 1분 안
            // 알려진 한계: 계획보다 30% 빠른데 정차·GPS 신호가 전혀 없으면 시간만으로는 따라갈 수 없음 (보고만)
            if (f < 0.75 && sp == 0.0 && g == 0) { r("   ⚠ 알려진 한계(신호 없음 + 30% 빠름): 첫 알람 ${res.arriveLag.toInt()}초"); continue }
            check(!res.arriveLag.isNaN() && res.arriveLag <= 30, "$name: 도착 알림이 문 닫히기 전 (${res.arriveLag.toInt()}초)")
            check(!res.warn1Lead.isNaN() && res.warn1Lead >= -60, "$name: 1정거장 전 알림이 너무 늦지 않음 (${res.warn1Lead.toInt()}초)")
            check(res.arriveLag >= -900, "$name: 너무 일찍(15분 넘게) 깨우지 않음 (${res.arriveLag.toInt()}초)")
        }
        assertTrue(issues.joinToString("\n"), issues.isEmpty())
    }

    // ---------- 🚌 버스 하차: GPS가 드문드문 올 때 (화면 꺼짐·절전으로 위치 간격이 늘어남) ----------

    private fun busRide(gpsSec: Int, f: Double, acc: Float, seed: Int = 7): RideResult {
        val n = 15
        val stops = (0 until n).map { i -> com.daitday.subwayalarm.data.BusStop("정류장$i", 37.50 + i * 0.0036, 127.00) } // 약 400m 간격
        val leg = com.daitday.subwayalarm.data.BusLeg("sim", "r1", "99", "간선", 0xFF3366FF, stops)
        val b = Plan(listOf(PlanLeg.Bus(1L, leg))).build(SubwayData.get(app))
        val r = b.route!!
        val segs = b.expectedSegmentSeconds(emptyMap())
        val waits = DoubleArray(r.stops.size)
        val t0 = 1_000_000L
        val tr = com.daitday.subwayalarm.tracking.StationTracker(r, true, segs, waits, t0, t0, t0)
        tr.onBoarded(t0)
        val last = r.stops.lastIndex
        val arrive = LongArray(r.stops.size); arrive[0] = t0
        for (i in 0 until last) arrive[i + 1] = arrive[i] + (segs[i] * f * 1000).toLong()
        val secPerDeg = (arrive[last] - arrive[0]) / 1000.0 / (stops.last().lat - stops.first().lat)
        // 실제 위치: 정류장 사이 선형, 마지막 뒤로도 같은 속도로 계속 감 (못 내린 경우)
        fun latAt(t: Long): Double {
            if (t >= arrive[last]) return stops.last().lat + (t - arrive[last]) / 1000.0 / secPerDeg
            val i = (0 until last).first { t < arrive[it + 1] }
            val k = (t - arrive[i]).toDouble() / (arrive[i + 1] - arrive[i])
            return stops[i].lat + k * (stops[i + 1].lat - stops[i].lat)
        }
        val rnd = java.util.Random(seed.toLong())
        var w1 = Double.NaN; var a0 = Double.NaN
        var t = t0; var nextFix = t0 + gpsSec * 1000L
        while (t < arrive[last] + 15 * 60_000L && a0.isNaN()) {
            t += 5_000L
            if (t >= nextFix) {
                nextFix += gpsSec * 1000L
                val noise = (rnd.nextGaussian() * acc / 2) / 111_000.0
                tr.onLocation(latAt(t) + noise, 127.00, acc, t)
            }
            tr.onTick(t)
            val rem = last - maxOf(tr.currentIndex, tr.safeIndex(t))
            if (rem <= 1 && w1.isNaN()) w1 = (arrive[last - 1] - t) / 1000.0
            if (rem <= 0 && a0.isNaN()) a0 = (t - arrive[last]) / 1000.0
        }
        return RideResult(Double.NaN, w1, a0)
    }

    @Test fun s14_버스_하차_GPS_간격() {
        r("\n== S14 🚌 버스 하차: GPS 간격·교통 속도별 (정류장 400m 간격, 내릴 곳 지나쳐도 계속 달림) ==")
        r("   (1전 = 직전 정류장 실제 도착보다 몇 초 앞서 알렸나 · 도착 = 실제 도착보다 몇 초 늦게 · 버스 문 닫힘 ≈ 도착 +20초)")
        for (g in listOf(10, 30, 60, 120, 300)) for (f in listOf(0.7, 1.0, 1.5)) for (acc in listOf(20f, 80f)) {
            val res = busRide(g, f, acc)
            val name = "GPS ${g}초마다 · 속도 ${"%.1f".format(f)}배 · 정확도 ${acc.toInt()}m"
            r("   $name → 1전 ${if (res.warn1Lead.isNaN()) "없음" else "${res.warn1Lead.toInt()}초"} · 도착 ${if (res.arriveLag.isNaN()) "안 울림" else "${res.arriveLag.toInt()}초"}")
            if (g <= 120) check(!res.arriveLag.isNaN() && res.arriveLag <= 20, "$name: 문 닫히기 전 도착 알림")
            else if (res.arriveLag.isNaN() || res.arriveLag > 20) r("   ⚠ $name: 위치가 드물면 늦음 (${res.arriveLag.toInt()}초)")
        }
        assertTrue(issues.joinToString("\n"), issues.isEmpty())
    }

    @Test fun s15_버스_정류장에서_오래_기다림() {
        r("\n== S15 🚌 타는 정류장에서 버스를 15분 기다림 (위치 2분마다) → 오알림 없어야 ==")
        val stops = (0 until 8).map { i -> com.daitday.subwayalarm.data.BusStop("정류장$i", 37.50 + i * 0.0036, 127.00) }
        val leg = com.daitday.subwayalarm.data.BusLeg("sim", "r1", "99", "간선", 0xFF3366FF, stops)
        val b = Plan(listOf(PlanLeg.Bus(1L, leg))).build(SubwayData.get(app))
        val tr = com.daitday.subwayalarm.tracking.StationTracker(b.route!!, true, b.expectedSegmentSeconds(emptyMap()), DoubleArray(8), 1_000_000L, 1_000_000L, 1_000_000L)
        var t = 1_000_000L
        var worst = 0
        while (t < 1_000_000L + 15 * 60_000L) {
            t += 5_000L
            if ((t - 1_000_000L) % 120_000L == 0L) tr.onLocation(37.50, 127.00, 15f, t)
            tr.onTick(t)
            worst = maxOf(worst, tr.currentIndex, tr.safeIndex(t))
        }
        r("   기다리는 동안 가장 앞선 위치: #$worst")
        check(worst == 0, "기다리는 동안 앞으로 가지 않음 (#$worst)")
        assertTrue(issues.joinToString("\n"), issues.isEmpty())
    }
}
