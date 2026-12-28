package com.daitday.subwayalarm.ui

import android.app.Application
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.daitday.subwayalarm.data.BuiltPlan
import com.daitday.subwayalarm.data.BusApi
import com.daitday.subwayalarm.data.BusLeg
import com.daitday.subwayalarm.data.BusRouteInfo
import com.daitday.subwayalarm.data.BusStop
import com.daitday.subwayalarm.data.Favorite
import com.daitday.subwayalarm.data.BusReverse
import com.daitday.subwayalarm.data.Plan
import com.daitday.subwayalarm.data.PlanLeg
import com.daitday.subwayalarm.data.Prefs
import com.daitday.subwayalarm.data.Route
import com.daitday.subwayalarm.data.Station
import com.daitday.subwayalarm.data.SubwayData
import com.daitday.subwayalarm.tracking.AlarmPlayer
import com.daitday.subwayalarm.tracking.DepartureAlarm
import com.daitday.subwayalarm.tracking.ReminderScheduler
import com.daitday.subwayalarm.tracking.TrackingService
import com.daitday.subwayalarm.tracking.TrackingState
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

enum class PickTarget { FROM, TO }

sealed interface Screen {
    data object Main : Screen
    /** 지하철 구간의 역 고르기. 출발역을 고르면 이어서 도착역을 고릅니다. */
    data class Pick(val target: PickTarget) : Screen
    data object Bus : Screen
    data object Help : Screen
    /** 저장한 경로·즐겨찾기·최근 검색 목록 */
    data object Saved : Screen
    data object About : Screen
    /** 기상·출발 알람, 아침 준비, 여유 시간 */
    data object Alarm : Screen
    /** 알람 편집. id = null 이면 새 알람 */
    data class AlarmEdit(val id: Long?) : Screen
    /** 개발자 모드: 기능 테스트·상태·기록 */
    data object Dev : Screen
    /** 🔔 탈 때 하차 알람 (경로와 별개인 일회성 기능) */
    data object RideAsk : Screen
}

const val ADMIN_ID = "admin"

class AppViewModel(app: Application) : AndroidViewModel(app) {
    val data: SubwayData = SubwayData.get(app)
    private val prefs = Prefs(app)

    var screen by mutableStateOf<Screen>(Screen.Main)
    var message by mutableStateOf<String?>(null)

    // ---------- 이동 계획 ----------

    /** 사용자가 구성한 구간 목록 (걷기/버스/지하철) */
    var plan by mutableStateOf(prefs.plan ?: migrateLegacy())
        private set

    /**
     * 편집 중인 경로(아직 적용 전). null = 바뀐 것 없음.
     * 구간을 추가·수정하면 여기에 쌓이고, [적용]을 눌러야 [plan]에 확정되어 시간·알람이 다시 계산돼요.
     */
    var draft by mutableStateOf<Plan?>(null)
        private set

    /** 화면에 보이는 경로: 편집 중이면 편집본(미리보기), 아니면 확정된 경로 */
    val editingPlan: Plan get() = draft ?: plan

    /** 계획으로 만든 경로 + 소요 시간 표 (편집 중이면 미리보기) */
    val built: BuiltPlan by derivedStateOf { (draft ?: plan).build(data) }

    /** 추적에 쓰는 전체 경로 */
    val journey: Route? get() = built.route

    private fun migrateLegacy(): Plan {
        val minutes = prefs.legMinutes()
        return Plan.fromLegacy(
            prefs.lastFrom, prefs.lastTo, prefs.busBefore, prefs.busLeg,
            minutes.entries.firstOrNull { it.key.startsWith("home:") }?.value,
            minutes.entries.firstOrNull { it.key.startsWith("end:") }?.value,
        ).also { prefs.plan = it }
    }

    private fun updatePlan(legs: List<PlanLeg>) {
        plan = Plan(legs)
        prefs.plan = plan
        built.problems.firstOrNull()?.let { message = it }
        rescheduleDeparture()
    }

    fun clearPlan() { draft = null; updatePlan(emptyList()) }

    /** ＋ 새 경로 만들기 화면 중인지 (경로 지정 + 저장하기만 보이는 단순 화면) */
    var creatingRoute by mutableStateOf(false)
        private set
    private var beforeNew: Plan? = null

    /** ＋ 새 경로: 빈 경로로 시작 (저장 경로는 그대로) → 구간을 추가하고 저장하기 */
    fun newRoute() {
        beforeNew = plan
        draft = null; draftIsReverse = false; editingFavoriteId = null
        // 새 경로는 다른 경로의 '나설 수 있는 시각'(예: 퇴근 18:30)을 물려받지 않음
        planReady = -1; prefs.planReady = -1; planReadyDelay = 0; prefs.planReadyDelay = 0
        updatePlan(emptyList())
        creatingRoute = true
    }

    /** 새 경로 만들기에서 [저장하기] 전에: 추가한 구간을 내 경로로 확정 */
    fun commitNewRoute() { if (draft != null) applyDraft() }

    /** 저장까지 끝났으면 새 경로 화면 닫기 */
    fun finishNewRoute() { creatingRoute = false; beforeNew = null }

    /** [취소]: 새 경로 만들기 전 경로로 되돌림 */
    fun cancelNewRoute() {
        draft = null
        beforeNew?.let { updatePlan(it.legs) }
        beforeNew = null
        creatingRoute = false
    }

    /** ⏰ 지금 경로가 도착 시각이 있는 경로인지 (저장 안 한 경로는 약속 기준이면 있음) */
    val hasDeadline: Boolean get() = favoriteForCurrent()?.hasDeadline() ?: planByArrival

    fun setDeadline(on: Boolean) {
        val f = favoriteForCurrent() ?: return
        saveFavorite(f.copy(deadline = on))
        rescheduleDeparture()
        message = if (on) "⏰ '${f.title}': 도착 시각 기준 지각 방지까지 해요" else "🛏 '${f.title}': 하차 지킴이만 (언제 타도 내릴 곳 전에 깨워요)"
    }

    /** 💾 고른 저장 경로에 지금 내 경로(편집본 포함)를 덮어쓰기 — 이름·알람·약속 시각은 그대로 */
    fun saveCurrentInto(id: Long) {
        val p = draft ?: plan
        val f = favorites.firstOrNull { it.id == id } ?: return
        saveFavorite(f.copy(plan = p, savedAt = System.currentTimeMillis()))
        draft = null; draftIsReverse = false
        updatePlan(p.legs)
        message = "'${f.title}'에 지금 내 경로를 저장했어요"
    }

    /**
     * 📥 백업 파일에서 되살리기. [choices]: 들일 항목과, 같은 이름인데 내용이 다른 경우 갱신(true)/보존(false).
     * 갱신하면 기존 경로 id를 그대로 써서 알람·자동 추적·학습 기록이 이어져요.
     */
    fun importRoutes(items: List<com.daitday.subwayalarm.data.RouteBackup.Item>, picked: Set<Int>, update: Map<Int, Boolean>): String {
        var added = 0; var updated = 0; var kept = 0; var same = 0
        val now = System.currentTimeMillis()
        items.forEachIndexed { i, it ->
            if (i !in picked) return@forEachIndexed
            when (it.status) {
                com.daitday.subwayalarm.data.RouteBackup.Status.NEW -> {
                    val id = if (favorites.any { f -> f.id == it.incoming.id }) now + i else it.incoming.id
                    saveFavorite(it.incoming.copy(id = id, savedAt = now)); added++
                }
                com.daitday.subwayalarm.data.RouteBackup.Status.SAME -> same++
                com.daitday.subwayalarm.data.RouteBackup.Status.CONFLICT -> {
                    if (update[i] == true) {
                        val ex = it.existing!!
                        saveFavorite(it.incoming.copy(id = ex.id, starred = ex.starred, savedAt = now)); updated++
                    } else kept++
                }
            }
        }
        rescheduleDeparture()
        val msg = listOfNotNull(
            "추가 $added".takeIf { added > 0 }, "갱신 $updated".takeIf { updated > 0 },
            "보존 $kept".takeIf { kept > 0 }, "이미 같음 $same".takeIf { same > 0 },
        ).joinToString(" · ").ifEmpty { "바뀐 것 없음" }
        com.daitday.subwayalarm.data.AppLog.i(getApplication(), "경로", "가져오기: $msg")
        message = "📥 불러오기 완료 · $msg"
        return msg
    }

    /** 🗑 저장 경로 삭제 + 학습 기록 정리 + 내 경로 비우기 */
    fun deleteFavoriteAndClear(id: Long) {
        val title = favorites.firstOrNull { it.id == id }?.title
        val wasCurrent = favoriteForCurrent()?.id == id
        com.daitday.subwayalarm.data.Guard.clear(getApplication(), id)
        com.daitday.subwayalarm.data.Habit.clear(getApplication(), id)
        com.daitday.subwayalarm.data.Predictor.clear(getApplication(), id)
        com.daitday.subwayalarm.data.Calibrator.clear(getApplication(), id)
        deleteFavorite(id)
        if (wasCurrent) { draft = null; editingFavoriteId = null; updatePlan(emptyList()) }
        if (message == null) message = "'$title' 경로를 삭제했어요"
    }

    /** 구간 편집은 편집본(draft)에만 반영 */
    private fun editLegs(legs: List<PlanLeg>) {
        val p = Plan(legs)
        draft = if (p.signature() == plan.signature()) null else p
        built.problems.firstOrNull()?.let { message = it }
    }

    /**
     * [적용]: 편집본을 확정 → 시간 계획·첫 탑승·기상 시각·모든 알람을 이 경로 기준으로 다시 추정하고 저장.
     * 저장한 경로를 불러와 고친 거라면 그 저장 경로에도 같이 저장.
     */
    fun applyDraft() {
        val d = draft ?: return
        val saved = favoriteForCurrent()   // 편집 전 경로와 같은 저장 경로
        if (saved != null) {
            favorites = favorites.map { if (it.id == saved.id) it.copy(plan = d, savedAt = System.currentTimeMillis()) else it }
            prefs.saveFavorites(favorites)
        }
        draft = null
        updatePlan(d.legs)
        message = if (saved != null) "적용했어요 · '${saved.title}'에도 저장하고 시간·알람을 다시 계산했어요"
        else "적용했어요 · 이 경로 기준으로 시간·알람을 다시 계산했어요"
    }

    /** [되돌리기]: 편집 전 경로로 */
    fun discardDraft() { draft = null; draftIsReverse = false }

    /** 지금 편집이 ⇅(역순 뒤집기)에서 시작됐는지 → 저장할 때 기본값을 '새 경로로 저장'으로 */
    var draftIsReverse by mutableStateOf(false)
        private set

    /**
     * [✓ 적용하고 저장] 확인 창의 결과.
     * [overwrite]면 불러온 저장 경로를 이 경로·이름으로 바꾸고, 아니면 [name]으로 새 경로를 따로 저장(기존 경로는 그대로).
     * 어느 쪽이든 내 경로에 적용하고 시간·알람을 다시 계산해요.
     */
    fun applyDraftAndSave(overwrite: Boolean, name: String) {
        val d = draft ?: return
        val saved = favoriteForCurrent()
        val now = System.currentTimeMillis()
        val clean = name.trim().take(20)
        val fav = if (overwrite && saved != null) saved.copy(plan = d, name = clean, savedAt = now)
        else Favorite(
            now, clean, "", "", plan = d, starred = saved?.starred ?: false, savedAt = now,
            // 역순(돌아오는 길)은 약속 시각이 다르니 비움, 그 밖엔 지금 약속 시각 유지
            targetMinute = if (draftIsReverse) null else (saved?.targetMinute ?: if (planByArrival && planMinute >= 0) planMinute else null),
            bufferMin = saved?.bufferMin ?: bufferMinutes, place = if (draftIsReverse) null else (saved?.place ?: planPlace),
            readyMinute = if (draftIsReverse) null else (saved?.readyMinute ?: planReady.takeIf { it >= 0 }),
            readyDelay = if (draftIsReverse) null else (saved?.readyDelay ?: planReadyDelay.takeIf { planReady >= 0 }),
            prep = if (draftIsReverse) emptyList() else (saved?.prep ?: planPrep),
        )
        saveFavorite(fav)
        draft = null
        draftIsReverse = false
        editingFavoriteId = null
        updatePlan(d.legs)
        message = if (overwrite && saved != null) "적용했어요 · '${fav.title}'에 저장하고 시간·알람을 다시 계산했어요"
        else "적용했어요 · '${fav.title}'(으)로 새로 저장했어요" + (saved?.let { " ('${it.title}'은 그대로)" } ?: "")
    }

    fun removeLeg(id: Long) = editLegs(editingPlan.legs.filterNot { it.id == id })

    fun moveLeg(id: Long, delta: Int) {
        val list = editingPlan.legs.toMutableList()
        val i = list.indexOfFirst { it.id == id }
        val j = i + delta
        if (i < 0 || j !in list.indices) return
        list.add(j, list.removeAt(i))
        editLegs(list)
    }

    fun addWalk(): Long {
        val leg = PlanLeg.Walk(PlanLeg.newId(), if (editingPlan.legs.isEmpty()) "집 → 정류장" else "걷기", 5)
        editLegs(editingPlan.legs + leg)
        return leg.id
    }

    fun updateWalk(id: Long, label: String, minutes: Int) =
        editLegs(editingPlan.legs.map { if (it.id == id) PlanLeg.Walk(id, label, minutes) else it })

    /** 출발·도착을 뒤집음 (퇴근길). 버스 구간은 반대 방향 정류장이 달라서 지웁니다. */
    /** ⇅ 방향 바꾸기: 역순 경로를 만들고, 저장할지(이름과 함께) 물어봄 */
    fun reversePlan() = requestReverse(null, fromEditing = true)

    /** 역순 경로 저장 확인 창 정보 */
    data class ReverseAsk(
        val source: Favorite?,
        val plan: Plan,
        val dropped: Int,
        val fromEditing: Boolean,
        val suggestedName: String,
        val note: String?,
    )
    var reverseAsk by mutableStateOf<ReverseAsk?>(null)
        private set

    /** 역순 경로를 만들어 확인 창을 띄움. [fav] = 저장 목록에서 고른 경로, null이면 지금 내 경로 */
    fun requestReverse(fav: Favorite?, fromEditing: Boolean) {
        val src = if (fromEditing) editingPlan else (fav ?: return).effectivePlan()
        if (src.legs.isEmpty()) return
        val base = (fav ?: favoriteForCurrent())
        viewModelScope.launch {
            val (rp, dropped) = reversed(src)
            if (rp.legs.isEmpty()) { message = "역순으로 만들 구간이 없어요"; return@launch }
            val name = base?.name?.trim().orEmpty()
            reverseAsk = ReverseAsk(
                base, rp, dropped, fromEditing,
                if (name.isEmpty()) "" else "$name (돌아오는 길)".take(20),
                reverseNote(src, dropped),
            )
        }
    }

    fun cancelReverse() { reverseAsk = null }

    /** 확인 창 결과: [save]면 [name]으로 저장 (⇅에서 왔으면 내 경로도 역순으로), 아니면 ⇅는 뒤집기만 */
    fun confirmReverse(save: Boolean, name: String) {
        val a = reverseAsk ?: return
        reverseAsk = null
        if (!save) {
            if (a.fromEditing) {
                editLegs(a.plan.legs)
                draftIsReverse = true
                message = "방향을 바꿨어요 (저장 안 함) · [적용]을 눌러야 시간·알람에 반영돼요"
            }
            return
        }
        favorites.find { it.effectivePlan().signature() == a.plan.signature() }?.let { same ->
            if (a.fromEditing) applyFavorite(same)
            message = "이 역순 경로는 이미 '${same.title}'(으)로 저장돼 있어요" + if (a.fromEditing) " · 불러왔어요" else ""
            return
        }
        val now = System.currentTimeMillis()
        val fav = Favorite(
            now, name.trim().take(20), "", "",
            plan = a.plan, starred = a.source?.starred ?: false, savedAt = now,
            targetMinute = null, bufferMin = a.source?.bufferMin ?: bufferMinutes, prep = emptyList(),
        )
        saveFavorite(fav)
        if (a.fromEditing) applyFavorite(fav)
        message = "↩ '${fav.title}' 저장했어요" + (if (a.fromEditing) " · 내 경로도 이 경로로 바꿨어요" else "") +
            " · 약속 시각은 불러와서 정해 주세요"
    }

    /**
     * 역순(돌아오는 길) 경로 만들기.
     * 걷기·지하철은 순서와 방향을 뒤집고, 버스는 같은 노선의 반대 방향 정류장을 찾아 뒤집어요(버스 인증키 필요).
     * @return 역순 경로와 못 뒤집어서 뺀 버스 구간 수
     */
    suspend fun reversed(p: Plan): Pair<Plan, Int> {
        var dropped = 0
        val legs = p.legs.reversed().mapNotNull { leg ->
            when (leg) {
                is PlanLeg.Subway -> PlanLeg.Subway(leg.id, leg.to, leg.from)
                is PlanLeg.Walk -> leg.copy(label = reverseWalkLabel(leg.label))
                is PlanLeg.Bus -> {
                    val seg = if (busKeys.isEmpty) null else runCatching {
                        val b = leg.leg
                        val all = BusApi.stops(busKeys, BusRouteInfo(b.region, b.routeId, b.routeName, b.typeName, "", b.color))
                        BusReverse.segment(all, b)
                    }.getOrNull()
                    if (seg == null) { dropped++; null } else PlanLeg.Bus(leg.id, leg.leg.copy(stops = seg))
                }
            }
        }
        return Plan(legs) to dropped
    }

    private fun reverseWalkLabel(label: String): String = when {
        label.contains("→") -> label.split("→").map { it.trim() }.reversed().joinToString(" → ")
        label == "목적지까지 걷기" -> "출발지 → 정류장"
        else -> label
    }

    /** 버스 구간을 어떻게 뒤집었는지 안내 (없으면 null) */
    private fun reverseNote(src: Plan, dropped: Int): String? = when {
        dropped == 0 && src.legs.any { it is PlanLeg.Bus } -> "버스는 같은 노선의 반대 방향(길 건너편) 정류장으로 바꿨어요"
        dropped == 0 -> null
        busKeys.isEmpty -> "버스 인증키가 없어서 버스 구간 ${dropped}개는 뺐어요. 저장한 뒤 반대 방향 버스를 다시 추가해 주세요"
        else -> "반대 방향 정류장을 못 찾은 버스 구간 ${dropped}개는 뺐어요. 저장한 뒤 다시 추가해 주세요"
    }

    /** 경로 저장 창에서 '돌아오는 길도 저장'을 켰을 때: [name]으로 역순 경로도 저장 */
    fun saveReverseOf(fav: Favorite, name: String) {
        val src = fav.effectivePlan()
        if (src.legs.isEmpty()) return
        viewModelScope.launch {
            val (rp, dropped) = reversed(src)
            if (rp.legs.isEmpty()) { message = "역순으로 만들 구간이 없어요"; return@launch }
            if (favorites.any { it.effectivePlan().signature() == rp.signature() }) { message = "역순 경로는 이미 저장돼 있어요"; return@launch }
            val now = System.currentTimeMillis() + 1
            val r = Favorite(
                now, name.trim().take(20), "", "", plan = rp, starred = fav.starred, savedAt = now,
                targetMinute = null, bufferMin = fav.bufferMin ?: bufferMinutes, prep = emptyList(),
            )
            saveFavorite(r)
            message = "↩ '${r.title}'도 저장했어요" + (reverseNote(src, dropped)?.let { " · $it" } ?: "")
        }
    }

    // ---------- 지하철 구간 고르기 ----------

    /** 고르는 중인 지하철 구간: null = 새로 추가 */
    private var subwayEditLegId: Long? = null
    /** 새 지하철 구간을 기존 첫 지하철 구간 대신 넣을지(경로 검색/최근 검색) */
    private var subwayReplaceFirst = false
    var pendingFrom by mutableStateOf<Station?>(null)
        private set

    /** 경로 검색 버튼: 첫 지하철 구간을 새로 고름 */
    fun startSubwaySearch() {
        subwayEditLegId = null; subwayReplaceFirst = true; pendingFrom = null
        screen = Screen.Pick(PickTarget.FROM)
    }

    /** + 지하철 버튼 */
    fun startAddSubway() {
        subwayEditLegId = null; subwayReplaceFirst = false; pendingFrom = null
        screen = Screen.Pick(PickTarget.FROM)
    }

    fun startEditSubway(id: Long) {
        subwayEditLegId = id; subwayReplaceFirst = false; pendingFrom = null
        screen = Screen.Pick(PickTarget.FROM)
    }

    fun select(target: PickTarget, station: Station) {
        if (target == PickTarget.FROM) {
            pendingFrom = station
            screen = Screen.Pick(PickTarget.TO)
            return
        }
        val f = pendingFrom ?: return
        if (f.id == station.id) { message = "출발역과 도착역이 같아요"; return }
        if (data.findRoute(f, station) == null) { message = "경로를 찾을 수 없어요"; return }
        setSubway(f.name, station.name)
        recent = prefs.addRecent(f.name, station.name)
        screen = Screen.Main
    }

    private fun setSubway(from: String, to: String) {
        val editId = subwayEditLegId
        val firstSubway = editingPlan.legs.indexOfFirst { it is PlanLeg.Subway }
        val legs = when {
            editId != null -> editingPlan.legs.map { if (it.id == editId) PlanLeg.Subway(editId, from, to) else it }
            subwayReplaceFirst && firstSubway >= 0 ->
                editingPlan.legs.mapIndexed { i, l -> if (i == firstSubway) PlanLeg.Subway(l.id, from, to) else l }
            else -> editingPlan.legs + PlanLeg.Subway(PlanLeg.newId(), from, to)
        }
        subwayEditLegId = null
        editLegs(legs)
    }

    fun applyRecent(pair: Pair<String, String>) {
        if (data.station(pair.first) == null || data.station(pair.second) == null) { message = "역 정보를 찾을 수 없어요"; return }
        subwayEditLegId = null; subwayReplaceFirst = true
        setSubway(pair.first, pair.second)
        recent = prefs.addRecent(pair.first, pair.second)
    }

    // ---------- 버스 구간 ----------

    /** 새 버스 구간을 넣을 위치, 또는 바꿀 구간 id */
    private var busInsertIndex = 0
    private var busEditLegId: Long? = null

    fun openBusSearch(insertIndex: Int = editingPlan.legs.size, editLegId: Long? = null) {
        busInsertIndex = insertIndex
        busEditLegId = editLegId
        busRoute = null; busStops = emptyList(); busBoardIndex = null; busAlightIndex = null; busError = null
        screen = Screen.Bus
    }

    /** 정류장 목록에서 🚇 '근처' 표시의 기준 역: 버스 바로 앞 지하철의 도착역, 없으면 바로 뒤 지하철의 출발역 */
    val busAnchor: Station?
        get() {
            val legs = editingPlan.legs
            val pos = busEditLegId?.let { id -> legs.indexOfFirst { it.id == id } }?.takeIf { it >= 0 } ?: busInsertIndex
            for (i in (pos - 1) downTo 0) {
                val l = legs.getOrNull(i)
                if (l is PlanLeg.Subway) return data.station(l.to)
                if (l is PlanLeg.Bus) break
            }
            val startAfter = if (busEditLegId != null) pos + 1 else pos
            for (i in startAfter until legs.size) {
                val l = legs[i]
                if (l is PlanLeg.Subway) return data.station(l.from)
                if (l is PlanLeg.Bus) break
            }
            return null
        }

    /** 버스 화면 제목 등에 쓰는 표시: 지하철 타기 전 버스인지 */
    val busPickBefore: Boolean
        get() {
            val legs = editingPlan.legs
            val pos = busEditLegId?.let { id -> legs.indexOfFirst { it.id == id } }?.takeIf { it >= 0 } ?: busInsertIndex
            return legs.drop(pos).any { it is PlanLeg.Subway } && legs.take(pos).none { it is PlanLeg.Subway }
        }

    var apiKey by mutableStateOf(prefs.apiKey)
        private set
    var apiKeyGyeonggi by mutableStateOf(prefs.apiKeyGyeonggi)
        private set
    /** 직접 입력한 키가 우선, 없으면 앱에 들어 있는 기본 키 */
    private val busKeys get() = BusApi.Keys(
        apiKey.ifBlank { com.daitday.subwayalarm.BuildConfig.BUS_KEY_SEOUL },
        apiKeyGyeonggi.ifBlank { com.daitday.subwayalarm.BuildConfig.BUS_KEY_GYEONGGI },
    )
    val hasBusKey: Boolean get() = !busKeys.isEmpty
    /** 앱에 기본 버스 인증키가 들어 있는지 */
    val hasBuiltInBusKey: Boolean get() =
        com.daitday.subwayalarm.BuildConfig.BUS_KEY_SEOUL.isNotBlank() || com.daitday.subwayalarm.BuildConfig.BUS_KEY_GYEONGGI.isNotBlank()

    fun saveApiKeys(seoul: String, gyeonggi: String) {
        apiKey = seoul.trim(); prefs.apiKey = apiKey
        apiKeyGyeonggi = gyeonggi.trim(); prefs.apiKeyGyeonggi = apiKeyGyeonggi
    }

    var busQuery by mutableStateOf("")
    var busResults by mutableStateOf<List<BusRouteInfo>>(emptyList())
        private set
    var busLoading by mutableStateOf(false)
        private set
    var busError by mutableStateOf<String?>(null)
        private set
    var busRoute by mutableStateOf<BusRouteInfo?>(null)
        private set
    var busStops by mutableStateOf<List<BusStop>>(emptyList())
        private set
    var busBoardIndex by mutableStateOf<Int?>(null)
        private set
    var busAlightIndex by mutableStateOf<Int?>(null)
        private set
    private var busJob: Job? = null

    fun searchBus() {
        val q = busQuery.trim()
        if (q.isEmpty()) return
        busJob?.cancel()
        busJob = viewModelScope.launch {
            busLoading = true; busError = null; busResults = emptyList()
            try {
                busResults = BusApi.searchRoutes(busKeys, q)
                if (busResults.isEmpty()) busError = "'$q' 버스를 찾지 못했어요"
            } catch (e: Exception) {
                busError = e.message ?: "버스 정보를 가져오지 못했어요"
            } finally {
                busLoading = false
            }
        }
    }

    fun openBusRoute(r: BusRouteInfo) {
        busJob?.cancel()
        busRoute = r; busStops = emptyList(); busBoardIndex = null; busAlightIndex = null; busError = null
        busJob = viewModelScope.launch {
            busLoading = true
            try {
                busStops = BusApi.stops(busKeys, r)
                if (busStops.size < 2) busError = "정류장 정보를 찾지 못했어요"
            } catch (e: Exception) {
                busError = e.message ?: "정류장 정보를 가져오지 못했어요"
            } finally {
                busLoading = false
            }
        }
    }

    /** 노선 목록으로 돌아가기 */
    fun closeBusRoute() {
        busJob?.cancel()
        busRoute = null; busStops = emptyList(); busBoardIndex = null; busAlightIndex = null; busError = null; busLoading = false
    }

    /** 첫 번째 탭 = 승차, 두 번째 탭 = 하차(다른 정류장을 누르면 하차만 바뀜). 적용 버튼으로 확정. */
    fun pickBusStop(i: Int) {
        val board = busBoardIndex
        when {
            board == null -> busBoardIndex = i
            i == board -> { busBoardIndex = null; busAlightIndex = null } // 승차 다시 누르면 취소
            i == busAlightIndex -> busAlightIndex = null
            else -> busAlightIndex = i
        }
    }

    /** 선택한 승차~하차 구간의 정류장들 (적용 전 미리보기에도 사용) */
    fun selectedBusStops(): List<BusStop>? {
        val board = busBoardIndex ?: return null
        val i = busAlightIndex ?: return null
        val stops = if (i > board) {
            busStops.subList(board, i + 1).toList()
        } else {
            // 탈 정류장보다 위(앞)를 고르면 종점을 지나 한 바퀴 더 가는 것으로 봅니다.
            val first = busStops.first(); val last = busStops.last()
            val skipFirst = SubwayData.distanceMeters(first.lat, first.lon, last.lat, last.lon) < 150
            busStops.subList(board, busStops.size) + busStops.subList(if (skipFirst) 1 else 0, i + 1)
        }
        return stops.takeIf { it.size >= 2 }
    }

    fun confirmBusLeg() {
        val r = busRoute ?: return
        val stops = selectedBusStops() ?: return
        val leg = BusLeg(r.region, r.routeId, r.name, r.typeName, r.color, stops)
        val editId = busEditLegId
        editLegs(
            if (editId != null) editingPlan.legs.map { if (it.id == editId) PlanLeg.Bus(editId, leg) else it }
            else editingPlan.legs.toMutableList().apply { add(busInsertIndex.coerceIn(0, size), PlanLeg.Bus(PlanLeg.newId(), leg)) }
        )
        screen = Screen.Main
        closeBusRoute()
    }

    fun resetBusBoard() { busBoardIndex = null; busAlightIndex = null }

    // ---------- 시간 계획 ----------

    /** true = 도착 목표 시각 기준으로 나서야 할 시각 계산, false = 출발 시각 기준으로 도착 시각 계산 */
    var planByArrival by mutableStateOf(prefs.planByArrival)
        private set
    /** 기준 시각(하루 중 분), -1 = 지금 */
    var planMinute by mutableStateOf(prefs.planMinuteOfDay)
        private set

    fun setPlanMode(byArrival: Boolean) {
        planByArrival = byArrival; prefs.planByArrival = byArrival
        if (byArrival && planMinute < 0) setPlanTime(9 * 60) else { syncTimeToSavedRoute(); rescheduleDeparture() }
    }

    /**
     * 하단 [💾 저장]: 시간 계획(방식·약속/나서는 시각·장소·나설 수 있는 시각)을 지금 보고 있는 저장 경로에 저장.
     * @return 저장한 경로 이름 (저장 경로가 아니면 null → 이름 입력 창)
     */
    fun saveTimePlan(): String? {
        val fav = favoriteForCurrent() ?: return null
        syncTimeToSavedRoute()
        rescheduleDeparture()
        val f = favorites.firstOrNull { it.id == fav.id } ?: fav
        fun hm(m: Int) = com.daitday.subwayalarm.data.AlarmItem.hhmm(Math.floorMod(m, 24 * 60))
        message = "💾 '${f.title}'에 저장했어요 · " + if (planByArrival) {
            "📍 약속 ${hm(planMinute)}" + (if (bufferMinutes > 0) " (${bufferMinutes}분 일찍)" else "") +
                (if (planReady >= 0) " · 🏢 ${hm(planReady)}" + (if (planReadyDelay > 0) "+${planReadyDelay}분" else "") + "부터 나섬" else "") +
                " · 알람도 다시 계산했어요"
        } else "🚪 나서는 시각 기준 " + (if (planMinute >= 0) hm(planMinute) else "(지금)")
        return f.title
    }

    fun setPlanTime(minuteOfDay: Int) {
        planMinute = minuteOfDay; prefs.planMinuteOfDay = minuteOfDay
        syncTimeToSavedRoute()
        rescheduleDeparture()
    }

    /** 약속보다 미리 도착할 여유(분) */
    var bufferMinutes by mutableStateOf(prefs.bufferMinutes)
        private set
    fun setBuffer(min: Int) { bufferMinutes = min; prefs.bufferMinutes = min; syncTimeToSavedRoute(); rescheduleDeparture() }

    /** 장소 종류: 어디 가는지 (회사·면접…) */
    var planPlace by mutableStateOf(prefs.planPlace)
        private set

    /** 장소를 고르면 권장 여유(장소 권장 + 지연 대비)로 도착 목표를 앞당김. 같은 걸 다시 누르면 해제 */
    fun setPlace(key: String?) {
        val k = if (key == planPlace) null else key
        planPlace = k; prefs.planPlace = k
        val t = com.daitday.subwayalarm.data.Place.of(k)
        if (t != null) {
            val rec = com.daitday.subwayalarm.data.Place.recommended(t, plan)
            bufferMinutes = rec; prefs.bufferMinutes = rec
            message = "${t.emoji} ${t.name}: 약속 ${rec}분 전 도착으로 맞췄어요 · 알람·나서야 할 시각도 함께 앞당겼어요"
        }
        syncTimeToSavedRoute(); rescheduleDeparture()
    }

    // ---- 나설 수 있는 시각 (퇴근·수업 끝) ----
    /** -1 = 제한 없음 */
    var planReady by mutableStateOf(prefs.planReady)
        private set
    var planReadyDelay by mutableStateOf(prefs.planReadyDelay)
        private set

    fun setReady(minuteOfDay: Int) {
        planReady = minuteOfDay; prefs.planReady = minuteOfDay
        syncTimeToSavedRoute(); rescheduleDeparture()
    }

    fun setReadyDelay(min: Int) {
        planReadyDelay = min; prefs.planReadyDelay = min
        syncTimeToSavedRoute(); rescheduleDeparture()
    }

    /** 이 경로의 실제 출발 기록 (직접 추적을 시작한 시각) */
    fun routeLeaves(): List<Int> { readyTick; return favoriteForCurrent()?.let { prefs.routeLeaves(it.id) } ?: emptyList() }
    private var readyTick by mutableStateOf(0)

    /** 실제 출발 기록 3번 이상이면 보통 나서는 시각(중앙값) */
    fun usualLeave(): Int? {
        val l = routeLeaves().takeLast(5)
        if (l.size < 3) return null
        return l.sorted()[l.size / 2]
    }

    // ---- 🤖 AI 예측 ----
    var aiPredict by mutableStateOf(com.daitday.subwayalarm.data.Predictor.enabled(app))
        private set
    private var aiTick by mutableStateOf(0)

    fun changeAiPredict(on: Boolean) {
        aiPredict = on
        com.daitday.subwayalarm.data.Predictor.setEnabled(getApplication(), on)
        rescheduleDeparture()
    }

    /** 지금 경로(저장된 경로)의 [date] 예측. 기록이 부족하면 null */
    fun routePrediction(date: java.time.LocalDate): com.daitday.subwayalarm.data.Predictor.Prediction? {
        aiTick
        val f = favoriteForCurrent() ?: return null
        return com.daitday.subwayalarm.data.Predictor.predict(
            getApplication(), f.id, date, DepartureAlarm.weatherKindFor(prefs, f.id, date),
        )
    }

    fun routeTrips(): List<com.daitday.subwayalarm.data.Predictor.Trip> {
        aiTick
        val f = favoriteForCurrent() ?: return emptyList()
        return com.daitday.subwayalarm.data.Predictor.trips(getApplication(), f.id)
    }

    // ---- 🤖 AI 보정 (경로별 기록 분석) ----
    var aiCalibrate by mutableStateOf(com.daitday.subwayalarm.data.Calibrator.enabled(app))
        private set
    fun changeAiCalibrate(on: Boolean) { aiCalibrate = on; com.daitday.subwayalarm.data.Calibrator.setEnabled(getApplication(), on) }

    fun routeStats(favId: Long): com.daitday.subwayalarm.data.Calibrator.Stats { aiTick; return com.daitday.subwayalarm.data.Calibrator.stats(getApplication(), favId) }
    fun routeTripsOf(favId: Long): List<com.daitday.subwayalarm.data.Predictor.Trip> { aiTick; return com.daitday.subwayalarm.data.Predictor.trips(getApplication(), favId) }
    fun calibLog(favId: Long): List<com.daitday.subwayalarm.data.Calibrator.Change> { aiTick; return com.daitday.subwayalarm.data.Calibrator.log(getApplication(), favId) }

    fun undoCalibration(favId: Long, c: com.daitday.subwayalarm.data.Calibrator.Change) {
        com.daitday.subwayalarm.data.Calibrator.undo(getApplication(), favId, c, legMinutes) { prefs.saveLegMinutes(it); legMinutes = it }
        aiTick++; rescheduleDeparture()
        message = "↩ '${c.label}' 보정을 되돌렸어요 (${c.to}→${c.fromShown}분)"
    }

    /** 관리자: 그 경로 기록에서 지금 바로 보정 분석 실행 */
    fun runCalibrationNow(favId: Long) {
        val fav = favorites.firstOrNull { it.id == favId } ?: return
        val b = fav.effectivePlan().build(data)
        val ch = com.daitday.subwayalarm.data.Calibrator.run(
            getApplication(), favId, legMinutes,
            rideDefault = { key -> b.items.firstOrNull { it.key == key }?.let { Math.round(b.itemSeconds(it, emptyMap()) / 60.0).toInt() } },
        )
        aiTick++; rescheduleDeparture()
        message = if (ch.isEmpty()) "보정할 구간이 없어요 (같은 요일 3번 이상 기록 + 2분 이상 차이일 때 보정)"
        else "🤖 보정: " + ch.joinToString { "${com.daitday.subwayalarm.data.Calibrator.dowName(it.dow)} ${it.label} ${it.fromShown}→${it.to}분" }
    }

    fun clearRouteRecords(favId: Long) {
        com.daitday.subwayalarm.data.Guard.clear(getApplication(), favId)
        com.daitday.subwayalarm.data.Habit.clear(getApplication(), favId)
        com.daitday.subwayalarm.data.Predictor.clear(getApplication(), favId)
        com.daitday.subwayalarm.data.Calibrator.clear(getApplication(), favId)
        aiTick++; rescheduleDeparture()
    }

    /** 이 경로·그날 요일에 쓸 구간 시간 (직접 입력 + 🤖 요일별 보정) */
    fun effectiveLegs(date: java.time.LocalDate = java.time.LocalDate.now()): Map<String, Int> {
        aiTick
        val f = favoriteForCurrent() ?: return legMinutes
        return com.daitday.subwayalarm.data.Calibrator.legsFor(getApplication(), f.id, date.dayOfWeek.value, legMinutes)
    }

    /** 현황판 한 줄: '🤖 출근 · 월요일 3번 분석 · 월요일 +5분 반영 · 🎯 정시 2/3' / '🤖 월요일 분석 중 1/3' */
    fun aiSummary(): String? {
        aiTick
        val f = favoriteForCurrent() ?: return null
        val C = com.daitday.subwayalarm.data.Calibrator
        val app = getApplication<Application>()
        val dow = java.time.LocalDate.now().dayOfWeek.value
        val dn = C.dowName(dow) + "요일"
        val n = C.countFor(app, f.id, dow)
        val st = C.stats(app, f.id)
        val extra = C.extraMinFor(app, f.id, dow)
        val ds = st.byDow.firstOrNull { it.dow == dow }
        val head = if (n < C.MIN_SAMPLES) "🤖 '${f.title}' $dn 분석 중 $n/${C.MIN_SAMPLES}" + (if (st.trips > n) " (전체 ${st.trips}번)" else "")
        else "🤖 '${f.title}' $dn ${n}번 분석"
        val adj = when {
            extra > 0 -> " · $dn +${extra}분 반영"
            extra < 0 -> " · $dn ${extra}분 반영"
            else -> ""
        }
        val ok = ds?.let { " · 🎯 정시 ${it.onTime}/${it.n}" } ?: ""
        return head + adj + ok + if (n < C.MIN_SAMPLES && extra == 0) " · 도착하면 알아서 배워요" else ""
    }

    // ---- 🛡 지각 방지 조건 ----
    fun guards(): List<com.daitday.subwayalarm.data.Guard.Cond> {
        aiTick
        val f = favoriteForCurrent() ?: return emptyList()
        return com.daitday.subwayalarm.data.Guard.list(getApplication(), f.id)
    }

    fun guardMin(date: java.time.LocalDate): Int {
        aiTick
        val f = favoriteForCurrent() ?: return 0
        return com.daitday.subwayalarm.data.Guard.extraMin(getApplication(), f.id, date, DepartureAlarm.weatherKindFor(prefs, f.id, date))
    }

    /** 관리자: 목표보다 [late]분 늦게 도착한 것으로 조건 만들기 시험 */
    fun testGuard(favId: Long, late: Int) {
        val f = favorites.firstOrNull { it.id == favId } ?: return
        val d = java.time.LocalDate.now()
        val o = com.daitday.subwayalarm.data.Guard.learn(
            getApplication(), favId, f.title, d, "", late = late, leaveDelay = 0,
            segOver = listOf("○○번 버스" to (late - 1).coerceAtLeast(0)), calibratedMin = 0,
        )
        o?.let { com.daitday.subwayalarm.tracking.Notifications.schedule(getApplication(), it.title, it.text) }
        aiTick++; rescheduleDeparture()
        message = o?.title ?: "조건 변화 없음"
    }

    /** 🚪 이 경로 출발 습관: 알람을 먼저 울리는 분과 최근 기록 */
    fun departHabit(): Pair<Int, List<com.daitday.subwayalarm.data.Habit.Entry>> {
        aiTick
        val f = favoriteForCurrent() ?: return 0 to emptyList()
        return com.daitday.subwayalarm.data.Habit.shiftMin(getApplication(), f.id) to com.daitday.subwayalarm.data.Habit.entries(getApplication(), f.id)
    }

    fun resetHabit() {
        val f = favoriteForCurrent() ?: return
        com.daitday.subwayalarm.data.Habit.clear(getApplication(), f.id)
        aiTick++; rescheduleDeparture()
        message = "🚪 출발 습관 기록을 지웠어요"
    }

    fun removeGuard(id: Long) {
        val f = favoriteForCurrent() ?: return
        com.daitday.subwayalarm.data.Guard.remove(getApplication(), f.id, id)
        aiTick++; rescheduleDeparture()
        message = "🛡 조건을 해제했어요"
    }

    /** 관리자: 그 요일 날짜로 가짜 기록 [count]개 (요일별 보정 시험용) */
    fun addFakeTripsOn(dow: Int, late: Int, count: Int = 3) {
        val today = java.time.LocalDate.now()
        val back = Math.floorMod(today.dayOfWeek.value - dow, 7).let { if (it == 0) 7 else it }
        repeat(count) { i -> addFakeTrip(back + 7 * i, late) }
    }

    /** 관리자: 예측 시험용 가짜 이동 기록 ([daysAgo]일 전, 목표보다 [late]분 늦음) */
    fun addFakeTrip(daysAgo: Int, late: Int, weather: String = "") {
        val f = favoriteForCurrent() ?: run { message = "저장한 경로를 불러온 뒤 해 주세요"; return }
        val d = java.time.LocalDate.now().minusDays(daysAgo.toLong())
        // 첫 탈것 구간이 계획보다 late분 더 걸린 것으로 (보정 시험용)
        val b = f.effectivePlan().build(data)
        val ov = com.daitday.subwayalarm.data.Calibrator.legsFor(getApplication(), f.id, d.dayOfWeek.value, legMinutes)
        var first = true
        val segs = b.items.mapIndexedNotNull { i, item ->
            if (item.kind != com.daitday.subwayalarm.data.TimeItem.Kind.RIDE) return@mapIndexedNotNull null
            val w = b.items.getOrNull(i - 1)?.takeIf { it.kind == com.daitday.subwayalarm.data.TimeItem.Kind.WAIT }
            val pw = Math.round((w?.let { b.itemSeconds(it, ov) } ?: 0) / 60.0).toInt()
            val planned = pw + Math.round(b.itemSeconds(item, ov) / 60.0).toInt()
            val extra = if (first) late else 0
            first = false
            // 실제 = 보정 전 원래 계획 + late (반복 시험해도 값이 계속 커지지 않게)
            val orig = Math.round(((w?.let { b.itemSeconds(it, legMinutes) } ?: 0) + b.itemSeconds(item, legMinutes)) / 60.0).toInt()
            com.daitday.subwayalarm.data.Predictor.Seg(item.key, "${item.label} ${item.detail.substringBefore(" ·")}".trim().take(40), w?.key.orEmpty(), planned, orig + extra, pw)
        }
        val total = Math.round(b.totalSeconds(ov) / 60.0).toInt()
        com.daitday.subwayalarm.data.Predictor.record(
            getApplication(), f.id,
            com.daitday.subwayalarm.data.Predictor.Trip(d.toEpochDay(), d.dayOfWeek.value, weather, late, late, 0, segs, total, total + late),
        )
        aiTick++; rescheduleDeparture()
    }

    fun clearTrips() {
        favoriteForCurrent()?.let { com.daitday.subwayalarm.data.Predictor.clear(getApplication(), it.id) }
        aiTick++; rescheduleDeparture()
    }

    /** 약속을 미룸 (나설 수 있는 시각 때문에 늦을 때) */
    fun moveAppointment(minuteOfDay: Int) {
        setPlanTime(Math.floorMod(minuteOfDay, 24 * 60))
        message = "📍 약속을 ${com.daitday.subwayalarm.data.AlarmItem.hhmm(Math.floorMod(minuteOfDay, 24 * 60))}로 바꿨어요 · 상대에게 미리 알려 주세요"
    }

    /** 지금 경로·장소 기준 권장 여유 (장소를 안 골랐으면 null) */
    val recommendedBuffer: Int? get() = com.daitday.subwayalarm.data.Place.of(planPlace)?.let { com.daitday.subwayalarm.data.Place.recommended(it, plan) }

    /** 지금 내 경로가 저장된 경로와 같으면, 시간 계획의 약속 시각·여유를 그 저장 경로에도 반영 */
    private fun syncTimeToSavedRoute() {
        val fav = favoriteForCurrent() ?: return
        if (!planByArrival) {
            // 나서는 시각 기준: 방식과 시각만 저장 (약속 시각은 그대로 두어 알람은 유지)
            val dep = planMinute.takeIf { it >= 0 }
            if (fav.byArrival == false && fav.departMinute == dep) return
            val upd = fav.copy(byArrival = false, departMinute = dep)
            favorites = favorites.map { if (it.id == fav.id) upd else it }
            prefs.saveFavorites(favorites)
            return
        }
        if (planMinute < 0) return
        val ready = planReady.takeIf { it >= 0 }
        val delay = planReadyDelay.takeIf { ready != null }
        if (fav.targetMinute == planMinute && fav.bufferMin == bufferMinutes && fav.place == planPlace &&
            fav.readyMinute == ready && fav.readyDelay == delay && fav.byArrival != false) return
        val updated = fav.copy(targetMinute = planMinute, bufferMin = bufferMinutes, place = planPlace, readyMinute = ready, readyDelay = delay, byArrival = true)
        favorites = favorites.map { if (it.id == fav.id) updated else it }
        prefs.saveFavorites(favorites)
    }

    // ---- 출발 알림 (도착 목표 기준) ----
    var departAlarmOn by mutableStateOf(prefs.departAlarmOn)
        private set
    var prepMinutes by mutableStateOf(prefs.prepMinutes)
        private set
    /** 0 = 한 번, 1 = 평일, 2 = 매일 */
    var departRepeat by mutableStateOf(prefs.departRepeat)
        private set

    fun setDepartAlarm(on: Boolean) {
        departAlarmOn = on; prefs.departAlarmOn = on
        // 알람은 '도착 목표 기준' 계획으로 계산
        if (on && !planByArrival) setPlanMode(true) else rescheduleDeparture()
    }
    fun setPrep(min: Int) { prepMinutes = min; prefs.prepMinutes = min; rescheduleDeparture() }

    // ---- 아침 준비 루틴 / 기상 알람 ----
    var routine by mutableStateOf(prefs.routine)
        private set
    val routineMinutes: Int get() = routine.sumOf { it.minutes }
    var wakeAlarmOn by mutableStateOf(prefs.wakeAlarmOn)
        private set

    /** 기상벨 */
    var wakeSound by mutableStateOf(prefs.wakeSound)
        private set
    var wakeSoundName by mutableStateOf(prefs.wakeSoundName)
        private set
    fun setWakeSound(key: String, name: String) {
        wakeSound = key; prefs.wakeSound = key
        wakeSoundName = name; prefs.wakeSoundName = name
    }

    // ---- 경로별 아침 준비 (시간 계획의 기상 시각) ----
    /** 지금 내 경로의 아침 준비 (null = 안 정함 → 오전 약속이면 기본, 오후·저녁이면 없음) */
    var planPrep by mutableStateOf(prefs.planPrep)
        private set
    /** 지금 내 경로에 실제로 쓰는 준비 항목 */
    val routePrep: List<com.daitday.subwayalarm.data.RoutineItem>
        get() { routine; return planPrep ?: prefs.defaultPrepFor(if (planByArrival && planMinute >= 0) planMinute else null) }

    /** 이 경로에 기본 아침 준비(씻기·옷 입기) 넣기 / 이 경로는 아침 준비 없음 */
    fun useDefaultPrep() = saveRoutine(routine.map { it.copy(id = PlanLeg.newId()) })
    fun clearRoutePrep() = saveRoutine(emptyList())

    private fun saveRoutine(list: List<com.daitday.subwayalarm.data.RoutineItem>) {
        planPrep = list; prefs.planPrep = list
        syncPrepToSavedRoute()
        rescheduleDeparture()
    }
    fun addRoutine(emoji: String, label: String, minutes: Int) =
        saveRoutine(routePrep + com.daitday.subwayalarm.data.RoutineItem(PlanLeg.newId(), emoji, label, minutes))
    fun addRoutinePreset(p: com.daitday.subwayalarm.data.RoutineItem.Companion.Preset) =
        saveRoutine(routePrep + com.daitday.subwayalarm.data.RoutineItem.from(p))
    fun updateRoutine(id: Long, label: String, minutes: Int) =
        saveRoutine(routePrep.map { if (it.id == id) it.copy(label = label, minutes = minutes) else it })
    fun removeRoutine(id: Long) = saveRoutine(routePrep.filterNot { it.id == id })
    fun moveRoutine(id: Long, delta: Int) {
        val list = routePrep.toMutableList()
        val i = list.indexOfFirst { it.id == id }; val j = i + delta
        if (i < 0 || j !in list.indices) return
        list.add(j, list.removeAt(i)); saveRoutine(list)
    }

    /** 지금 내 경로가 저장 경로면 준비 항목도 그 경로에 저장 */
    private fun syncPrepToSavedRoute() {
        val fav = favoriteForCurrent() ?: return
        if (fav.prep == planPrep) return
        favorites = favorites.map { if (it.id == fav.id) it.copy(prep = planPrep) else it }
        prefs.saveFavorites(favorites)
    }

    /** 기상 알람은 출발 알림과 따로 켜고 끌 수 있음 */
    fun setWakeAlarm(on: Boolean) {
        wakeAlarmOn = on; prefs.wakeAlarmOn = on
        if (on && !planByArrival) setPlanMode(true) else rescheduleDeparture()
    }

    fun setRepeat(r: Int) { departRepeat = r; prefs.departRepeat = r; rescheduleDeparture() }

    // ================= 알람 목록 =================

    var alarms by mutableStateOf(prefs.alarms)
        private set

    /**
     * 알람이 쓰는 경로: 알람은 항상 '저장한 경로' 하나에 붙어요 (내 경로를 바꿔도 알람은 그대로).
     * 경로가 지워졌으면 빈 경로 → 약속 시각이 없어 울리지 않음.
     */
    fun planFor(a: com.daitday.subwayalarm.data.AlarmItem): Plan =
        a.favoriteId?.let { id -> favorites.firstOrNull { it.id == id }?.effectivePlan() } ?: Plan(emptyList())

    fun planNameFor(a: com.daitday.subwayalarm.data.AlarmItem): String =
        a.favoriteId?.let { id -> favorites.firstOrNull { it.id == id }?.title } ?: "경로를 고르세요"

    /** 알람이 쓰는 저장 경로 (없으면 null = 지금 내 경로) */
    private fun favFor(a: com.daitday.subwayalarm.data.AlarmItem): Favorite? =
        a.favoriteId?.let { id -> favorites.firstOrNull { it.id == id } }

    /** 경로의 약속 시각: 저장 경로면 그 경로에 저장된 시각, 지금 내 경로면 시간 계획의 도착 목표 */
    fun targetFor(a: com.daitday.subwayalarm.data.AlarmItem): Int? = favFor(a)?.targetMinute

    // ---- 경로별 알람 ----
    /** 지금 내 경로(저장된 경로일 때)에 붙은 알람들 */
    fun routeAlarms(): List<com.daitday.subwayalarm.data.AlarmItem> {
        val id = favoriteForCurrent()?.id ?: return emptyList()
        return alarms.filter { it.favoriteId == id }
    }

    /** 다음 울림이 기상 알람인지 (아니면 5분 전·나서기 같은 출발 알림) */
    fun nextIsWake(a: com.daitday.subwayalarm.data.AlarmItem): Boolean =
        DepartureAlarm.scheduledNext(getApplication(), a)?.second?.let { it == DepartureAlarm.STAGE_WAKE } ?: a.wakeOn

    fun nextRouteAlarm(): Pair<com.daitday.subwayalarm.data.AlarmItem, java.time.LocalDateTime>? =
        routeAlarms().filter { it.enabled }.mapNotNull { a -> DepartureAlarm.nextFirstRing(a, context = getApplication())?.let { a to it } }.minByOrNull { it.second }

    /** 지금 내 경로를 저장하고 그 id를 돌려줌 (알람에 쓰려고) */
    fun saveCurrentRoute(name: String): Long? {
        val fav = newFavoriteForCurrent(false)?.copy(name = name.trim().take(20)) ?: return null
        saveFavorite(fav)
        return fav.id
    }

    /** 예전 알람('지금 내 경로'를 따라가던 알람)을 저장 경로에 붙임 — 한 번만 */
    private fun migrateAlarmsToRoutes() {
        val loose = prefs.alarms.filter { it.favoriteId == null }
        if (loose.isEmpty()) return
        var favId = favoriteForCurrent()?.id
        val anyMatch = loose.all { a -> favorites.any { (a.name.isNotBlank() && it.title == a.name) || (it.targetMinute != null && it.targetMinute == a.targetMinute) } }
        if (favId == null && !anyMatch && plan.legs.isNotEmpty()) {
            val now = System.currentTimeMillis()
            val f = Favorite(
                now, loose.first().name.ifBlank { "알람 경로" }.take(20), "", "", plan = plan, starred = false, savedAt = now,
                targetMinute = if (planByArrival && planMinute >= 0) planMinute else loose.first().targetMinute,
                bufferMin = bufferMinutes, place = planPlace,
            )
            favorites = favorites + f
            prefs.saveFavorites(favorites)
            favId = f.id
        }
        // 알람마다 가장 맞는 저장 경로: 이름이 같은 경로 → 약속 시각이 같은 경로 → 지금 경로
        fun bestFor(a: com.daitday.subwayalarm.data.AlarmItem): Long? =
            favorites.firstOrNull { a.name.isNotBlank() && it.title == a.name }?.id
                ?: favorites.firstOrNull { it.targetMinute != null && it.targetMinute == a.targetMinute }?.id
                ?: favId
        prefs.alarms = prefs.alarms.map { if (it.favoriteId == null) it.copy(favoriteId = bestFor(it)) else it }
        alarms = prefs.alarms
        val names = alarms.filter { a -> loose.any { it.id == a.id } }.joinToString { a -> "'${a.name.ifBlank { "알람" }}'→'${planNameFor(a)}'" }
        message = "⏰ 알람을 경로별로 바꿨어요 · $names · 다르면 알람에서 경로를 바꿔 주세요"
    }

    private fun bufferFor(a: com.daitday.subwayalarm.data.AlarmItem): Int = favFor(a)?.bufferMin ?: bufferMinutes

    /** 알람 경로의 장소 종류 (저장 경로면 그 경로 것, 지금 내 경로면 시간 계획의 것) */
    fun placeFor(a: com.daitday.subwayalarm.data.AlarmItem): com.daitday.subwayalarm.data.Place.Type? =
        com.daitday.subwayalarm.data.Place.of(favFor(a)?.place ?: if (a.favoriteId == null) planPlace else null)

    /**
     * 알람 시각은 모두 경로에서 계산: 약속 시각·여유(경로) → 이동 → 첫 탑승 → 나서기 → 아침 준비 → 기상
     */
    fun withComputed(a: com.daitday.subwayalarm.data.AlarmItem): com.daitday.subwayalarm.data.AlarmItem {
        val p = planFor(a)
        val b = p.build(data)
        val target = targetFor(a)
        val firstRide = b.items.firstOrNull { it.kind == com.daitday.subwayalarm.data.TimeItem.Kind.RIDE }
        val firstWait = b.items.firstOrNull { it.kind == com.daitday.subwayalarm.data.TimeItem.Kind.WAIT }
        val computed = a.copy(
            targetMinute = target ?: a.targetMinute,
            hasTarget = target != null,
            bufferMin = bufferFor(a),
            offsetSec = b.totalSeconds(legMinutes),
            routineMin = run { prepTick; autoPrep; prefs.effectivePrep(a.prep ?: routePrepFor(a)).sumOf { it.minutes } },
            summary = p.summary(),
            lat = b.route?.stops?.firstOrNull()?.station?.lat ?: a.lat,
            lon = b.route?.stops?.firstOrNull()?.station?.lon ?: a.lon,
            homeWalkSec = b.homeWalkSeconds(legMinutes),
            firstWaitSec = firstWait?.let { b.itemSeconds(it, legMinutes) } ?: 0,
            firstRide = firstRide?.let { if (it.isBus) it.label else "지하철 " + (b.route?.stops?.getOrNull(it.start)?.line?.name ?: "") }?.trim() ?: "",
            firstStop = firstRide?.let { b.route?.stops?.getOrNull(it.start)?.station?.name } ?: "",
            boardKey = firstRide?.takeIf { it.isBus }?.key ?: "",
            // 나설 수 있는 시각(+보통 늦어지는 분)보다 일찍 나서야 하면 그 시각에 '지금 나서세요'
            readyMinute = favFor(a)?.readyMinute?.let { it + (favFor(a)?.readyDelay ?: 0) } ?: -1,
        )
        return com.daitday.subwayalarm.data.AlarmItem.withLearning(getApplication(), computed)
    }

    // ---- 아침 준비 스마트 추정 ----
    /** 기록으로 추정한 실제 준비 시간(분), 기록이 3번 미만이면 null */
    val learnedPrepMinutes: Int? get() { prepTick; return prefs.learnedPrepMinutes() }
    val prepSampleCount: Int get() { prepTick; return prefs.prepSamples().size }
    var autoPrep by mutableStateOf(prefs.autoPrep)
        private set
    private var prepTick by mutableStateOf(0)
    fun changeAutoPrep(on: Boolean) { autoPrep = on; prefs.autoPrep = on; rescheduleDeparture() }
    /** 알람에 실제로 쓰는 준비 시간: 자동 조정이면 기록 기반, 아니면 내가 정한 항목 합 */
    /** 지금 내 경로의 준비 시간(분): 날씨 항목 빼고, 아침 기록 비율 적용 */
    val effectivePrepMinutes: Int get() = effectiveRoutine.sumOf { it.minutes }
    val effectiveRoutine: List<com.daitday.subwayalarm.data.RoutineItem> get() { prepTick; autoPrep; return prefs.effectivePrep(routePrep) }
    /** 화면이 다시 보일 때 새 기록 반영 */
    fun refreshPrepLearning() { prepTick++; rescheduleDeparture() }

    /** 알람 편집에서 '경로 시간 계획 열기': 그 경로를 불러와 메인 화면(시간 계획)으로 */
    fun openRouteTimePlan(a: com.daitday.subwayalarm.data.AlarmItem) {
        favFor(a)?.let { applyFavorite(it) }
        if (!planByArrival) setPlanMode(true)
        screen = Screen.Main
    }

    /** 경로·내 기록·아침 준비가 바뀌면 모든 알람 시각을 다시 계산해서 다시 예약 */
    private fun rescheduleDeparture() {
        val list = prefs.alarms.map { withComputed(it) }
        prefs.alarms = list
        DepartureAlarm.schedule(getApplication<Application>())
        alarms = prefs.alarms   // 한 번만 알람이 울려 꺼졌을 수 있으니 다시 읽음
        // 🛰 자동 추적도 경로·소요 시간이 바뀌었을 수 있으니 다시 계산
        val autos = prefs.autoTrack.filter { a -> favorites.any { it.id == a.favoriteId } }.map { withComputed(it) }
        prefs.autoTrack = autos
        autoTrack = autos
        com.daitday.subwayalarm.tracking.AutoTrack.schedule(getApplication<Application>())
    }

    // ---------- 🚇 탈 때 물어보기 (일회성 하차 알람) ----------

    /** 알림에서 들어왔을 때 출발역 이름 (null = 화면 안 띄움) */
    var rideAskFrom by mutableStateOf<String?>(null)
    var rideAskOn by mutableStateOf(com.daitday.subwayalarm.tracking.RideAsk.enabled(getApplication()))
        private set
    var rideAskWindow by mutableStateOf(
        com.daitday.subwayalarm.tracking.RideAsk.fromMin(getApplication()) to com.daitday.subwayalarm.tracking.RideAsk.toMin(getApplication())
    )
        private set

    fun setRideAsk(on: Boolean, from: Int = rideAskWindow.first, to: Int = rideAskWindow.second) {
        com.daitday.subwayalarm.tracking.RideAsk.set(getApplication(), on, from, to)
        rideAskOn = on; rideAskWindow = from to to
    }

    /** 내릴 역을 고름 → 이번 이동만 하차 알람 */
    fun startRideAsk(from: String, to: String) {
        if (from == to) { message = "타신 역과 내릴 역이 같아요"; return }
        if (com.daitday.subwayalarm.tracking.RideAsk.start(getApplication(), from, to)) {
            message = "🔔 $to 도착 전에 알려드릴게요 (이번 한 번만, 저장 안 해요)"
            rideAskFrom = null
        } else message = "$from → $to 경로를 찾지 못했어요"
    }

    // ---------- 🛰 자동 추적 ----------

    var autoTrack by mutableStateOf(prefs.autoTrack)
        private set

    fun autoTrackFor(favId: Long): com.daitday.subwayalarm.data.AlarmItem? = autoTrack.firstOrNull { it.favoriteId == favId }

    /** 🛰 다음 자동 추적 (경로 이름, 시작 시각) — 현황판 표시용 */
    fun nextAutoTrack(): Pair<String, java.time.LocalDateTime>? =
        autoTrack.filter { it.enabled }.mapNotNull { a ->
            com.daitday.subwayalarm.tracking.AutoTrack.nextStart(a)?.let { (a.name.ifBlank { favorites.firstOrNull { f -> f.id == a.favoriteId }?.title ?: "경로" }) to it }
        }.minByOrNull { it.second }

    /** 추적 중인 저장 경로를 내 경로로 불러오기 (다른 경로를 보고 있을 때) */
    fun showTrackedRoute(favId: Long) { favorites.firstOrNull { it.id == favId }?.let { applyFavorite(it) } }

    /**
     * 고른 경로들을 자동 추적으로 켜요 (고른 것만 남기고 나머지는 끔).
     * 약속 시각이 없거나, 계획 시간(시작 ~ 약속)이 겹치는 경로가 있으면 켜지 않고 이유를 돌려줘요.
     */
    fun armAutoTrack(ids: Set<Long>, days: Int): String? {
        val favs = ids.mapNotNull { id -> favorites.firstOrNull { it.id == id } }
        favs.filter { it.targetMinute == null }.takeIf { it.isNotEmpty() }?.let { missing ->
            return "약속 시각이 없는 경로가 있어요: ${missing.joinToString { "'${it.title}'" }}. 불러와서 시간 계획에서 약속(도착) 시각을 정하고 저장해 주세요."
        }
        val items = favs.map { f ->
            withComputed(
                com.daitday.subwayalarm.data.AlarmItem(
                    id = f.id, name = f.title, favoriteId = f.id, days = days,
                    wakeOn = false, departOn = false, targetMinute = f.targetMinute!!,
                )
            )
        }
        // 겹침 확인: [시작(나서야 할 시각 5분 전), 약속 시각]
        fun range(a: com.daitday.subwayalarm.data.AlarmItem): IntRange {
            val st = com.daitday.subwayalarm.tracking.AutoTrack.startMinute(a)
            val end = a.targetMinute.let { if (it < st) it + 24 * 60 else it }
            return st..end
        }
        for (i in items.indices) for (j in i + 1 until items.size) {
            val a = items[i]; val b = items[j]
            val ra = range(a); val rb = range(b)
            // 위치로 시작하니 같은 출발지(첫 승차 정류장·역)만 아니면 함께 켜도 됨
            val fa = favorites.firstOrNull { it.id == a.favoriteId }?.effectivePlan()?.build(data)?.route?.stops?.firstOrNull()?.station?.id
            val fb = favorites.firstOrNull { it.id == b.favoriteId }?.effectivePlan()?.build(data)?.route?.stops?.firstOrNull()?.station?.id
            if (fa != null && fa == fb && ra.first <= rb.last && rb.first <= ra.last) {
                fun t(m: Int) = com.daitday.subwayalarm.data.AlarmItem.hhmm(Math.floorMod(m, 24 * 60))
                return "'${a.name}'(${t(ra.first)}~${t(ra.last)})과 '${b.name}'(${t(rb.first)}~${t(rb.last)})의 계획 시간이 겹쳐요. 한 번에 하나만 추적할 수 있어서 둘 중 하나만 골라 주세요."
            }
        }
        prefs.autoTrack = items
        autoTrack = items
        com.daitday.subwayalarm.tracking.AutoTrack.schedule(getApplication<Application>())
        message = if (items.isEmpty()) "🛰 자동 추적을 모두 껐어요"
        else "🛰 자동 추적을 켰어요: " + items.joinToString { "'${it.name}' ${com.daitday.subwayalarm.data.AlarmItem.hhmm(com.daitday.subwayalarm.tracking.AutoTrack.startMinute(it))}" }
        return null
    }

    fun disarmAutoTrack() { armAutoTrack(emptySet(), com.daitday.subwayalarm.data.Favorite.WEEKDAYS) }

    /** 자동 추적이 앱 밖에서 '내 경로'를 바꿨으면 다시 읽음 (화면이 다시 보일 때) */
    private var seenPlanRev = prefs.planRev
    /** 앱을 열 때 한 번: 근거 없는(측정 오류) 보정을 정리하고 알람을 다시 맞춤 */
    private var prunedOnce = false
    fun pruneCalibrations() {
        if (prunedOnce) return
        prunedOnce = true
        val removed = favorites.flatMap { f -> com.daitday.subwayalarm.data.Calibrator.prune(getApplication(), f.id).map { "${f.title} $it" } }
        if (removed.isNotEmpty()) {
            aiTick++; rescheduleDeparture()
            message = "🧹 측정 오류로 생긴 보정을 지웠어요: " + removed.joinToString(", ")
        }
    }

    fun syncFromPrefs() {
        pruneCalibrations()
        // 🤖 도착 때 구간 시간이 보정됐을 수 있으니 항상 다시 읽음
        prefs.legMinutes().let { if (it != legMinutes) { legMinutes = it; aiTick++ } }
        if (prefs.planRev == seenPlanRev) return
        seenPlanRev = prefs.planRev
        if (draft != null) return
        prefs.plan?.let { plan = it }
        planByArrival = prefs.planByArrival
        planMinute = prefs.planMinuteOfDay
        bufferMinutes = prefs.bufferMinutes
        planPlace = prefs.planPlace
        planPrep = prefs.planPrep
        planReady = prefs.planReady
        planReadyDelay = prefs.planReadyDelay
    }

    fun refreshAlarms() { alarms = prefs.alarms }

    // ---- 개발자 모드 ----
    var devMode by mutableStateOf(prefs.devMode)
        private set
    fun changeDevMode(on: Boolean) { devMode = on; prefs.devMode = on }

    // ---- 관리자 계정 (admin) ----
    var hasAdmin by mutableStateOf(prefs.adminHash != null)
        private set
    private fun hash(pw: String): String =
        java.security.MessageDigest.getInstance("SHA-256").digest((prefs.adminSalt + ":" + pw).toByteArray())
            .joinToString("") { "%02x".format(it) }
    /** admin 계정 만들기 + 바로 로그인 */
    fun createAdmin(pw: String) {
        prefs.adminSalt = java.util.UUID.randomUUID().toString()
        prefs.adminHash = hash(pw)
        hasAdmin = true
        changeDevMode(true)
    }
    fun loginAdmin(id: String, pw: String): Boolean {
        val ok = id.trim().equals(ADMIN_ID, ignoreCase = true) && prefs.adminHash == hash(pw)
        if (ok) changeDevMode(true)
        return ok
    }
    fun logoutAdmin() = changeDevMode(false)
    fun changeAdminPassword(pw: String) { prefs.adminHash = hash(pw) }

    // ---- 음성 안내 ----
    var voiceGuide by mutableStateOf(prefs.voiceGuide)
        private set
    fun changeVoiceGuide(on: Boolean) { voiceGuide = on; prefs.voiceGuide = on }
    var morningCoach by mutableStateOf(com.daitday.subwayalarm.tracking.MorningCoach.enabled(app))
        private set
    fun changeMorningCoach(on: Boolean) { morningCoach = on; com.daitday.subwayalarm.tracking.MorningCoach.setEnabled(getApplication(), on) }
    /** 🧴 아침 준비 코치 진행 상황 (현황판) */
    fun coachLine(): String? { aiTick; return com.daitday.subwayalarm.tracking.MorningCoach.statusLine(getApplication()) }
    /** 탑승 기록이 바뀌면(테스트 기록 추가·삭제) 화면·알람 다시 계산 */
    fun onBoardLogChanged() { rescheduleDeparture() }
    val wakeSoundKey: String get() = prefs.wakeSound
    fun prepSamples(): List<Int> = prefs.prepSamples()

    /** 새 알람 기본값 (편집 화면에서 저장해야 실제로 생김) */
    fun newAlarmDraft(): com.daitday.subwayalarm.data.AlarmItem = withComputed(
        com.daitday.subwayalarm.data.AlarmItem(
            id = System.currentTimeMillis(),
            // 지금 내 경로가 저장된 경로와 같으면 그 저장 경로를 씀
            favoriteId = favoriteForCurrent()?.id,
            sound = wakeSound, soundName = wakeSoundName,
            // 준비 항목: 처음엔 그 경로의 아침 준비에서 시작 (퇴근길처럼 준비가 없는 경로면 비어 있음)
            prep = prepForRoute(favoriteForCurrent()?.id),
        )
    )

    // ---- 알람 준비 항목 (편집 중인 알람에만 적용, [저장]으로 확정) ----
    /** 이 알람의 준비 항목 (예전 알람이면 공통 항목에서 시작) */
    fun prepOf(a: com.daitday.subwayalarm.data.AlarmItem): List<com.daitday.subwayalarm.data.RoutineItem> = a.prep ?: routePrepFor(a)

    /** 알람이 쓰는 경로의 아침 준비 (저장 경로면 그 경로 것, 아니면 지금 내 경로 것) */
    fun routePrepFor(a: com.daitday.subwayalarm.data.AlarmItem): List<com.daitday.subwayalarm.data.RoutineItem> =
        favFor(a)?.let { prefs.routePrepOf(it) } ?: routePrep

    /** 경로를 골랐을 때 알람 준비 항목을 그 경로 것으로 (새 id) */
    fun prepForRoute(favId: Long?): List<com.daitday.subwayalarm.data.RoutineItem> =
        (favId?.let { id -> favorites.firstOrNull { it.id == id } }?.let { prefs.routePrepOf(it) } ?: routePrep)
            .map { it.copy(id = PlanLeg.newId()) }

    /** 화면 표시용: 평소 항목에 아침 기록 비율을 적용한 분 */
    fun effectivePrepOf(a: com.daitday.subwayalarm.data.AlarmItem): List<com.daitday.subwayalarm.data.RoutineItem> {
        prepTick; autoPrep
        return prefs.effectivePrep(prepOf(a))
    }

    /** 날씨 확인 결과 (화면 표시용) */
    var weatherTick by mutableStateOf(0)
        private set
    fun weatherOf(a: com.daitday.subwayalarm.data.AlarmItem): com.daitday.subwayalarm.data.Prefs.WeatherCheck? { weatherTick; return prefs.weatherFor(a.id) }

    /** 편집 중인 알람의 출발 날 날씨를 지금 확인 (인터넷) */
    fun refreshWeather(a: com.daitday.subwayalarm.data.AlarmItem) {
        if (!a.hasWeather || !a.hasTarget) return
        viewModelScope.launch {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                com.daitday.subwayalarm.tracking.Weather.checkAlarm(getApplication(), a)
            }
            weatherTick++
            if (alarms.any { it.id == a.id }) DepartureAlarm.schedule(getApplication<Application>())
        }
    }

    /** 알람 목록을 볼 때: 날씨 항목이 있는 알람들 날씨 새로 확인 */
    fun refreshAllWeather() { alarms.filter { it.enabled && it.hasWeather }.forEach { refreshWeather(it) } }

    /** 저장: 있으면 바꾸고 없으면 추가. @return 다음 알람 안내 문구 */
    fun saveAlarm(a: com.daitday.subwayalarm.data.AlarmItem): String {
        val item = withComputed(a.copy(enabled = true))
        val list = if (alarms.any { it.id == item.id }) alarms.map { if (it.id == item.id) item else it } else alarms + item
        prefs.alarms = list
        DepartureAlarm.schedule(getApplication<Application>())
        alarms = prefs.alarms
        return untilText(item) ?: "알람을 저장했어요"
    }

    fun deleteAlarm(id: Long) {
        prefs.alarms = alarms.filterNot { it.id == id }
        DepartureAlarm.schedule(getApplication<Application>())
        alarms = prefs.alarms
        message = "알람을 삭제했어요"
    }

    fun setAlarmEnabled(id: Long, on: Boolean) {
        prefs.alarms = alarms.map { if (it.id == id) withComputed(it.copy(enabled = on)) else it }
        DepartureAlarm.schedule(getApplication<Application>())
        alarms = prefs.alarms
        if (on) alarms.firstOrNull { it.id == id }?.let { untilText(it) }?.let { message = it }
    }

    /** "⏰ 7시간 52분 후에 깨워드릴게요" */
    fun untilText(a: com.daitday.subwayalarm.data.AlarmItem): String? {
        val first = DepartureAlarm.nextFirstRing(a, context = getApplication()) ?: return null
        val mins = java.time.Duration.between(java.time.LocalDateTime.now(), first).toMinutes().coerceAtLeast(0)
        val d = mins / 1440; val h = (mins % 1440) / 60; val m = mins % 60
        val span = when {
            d > 0 -> "${d}일 ${h}시간"
            h > 0 -> "${h}시간 ${m}분"
            else -> "${m}분"
        }
        // 언제인지 바로 보이게: '월요일(12/14) 오전 7:08'
        val today = java.time.LocalDate.now()
        val day = when (first.toLocalDate()) {
            today -> "오늘"
            today.plusDays(1) -> "내일"
            else -> "${"월화수목금토일"[first.dayOfWeek.value - 1]}요일(${first.monthValue}/${first.dayOfMonth})"
        }
        val clock = "${if (first.hour < 12) "오전" else "오후"} ${(first.hour + 11) % 12 + 1}:%02d".format(first.minute)
        return if (a.wakeOn) "⏰ $day $clock 에 깨워드릴게요 · $span 후" else "🚪 $day $clock 에 출발 알림 · $span 후"
    }

    /** 가장 가까운 알람 (메인 카드용) */
    fun nextAlarm(): Pair<com.daitday.subwayalarm.data.AlarmItem, java.time.LocalDateTime>? =
        alarms.filter { it.enabled }.mapNotNull { a -> DepartureAlarm.nextFirstRing(a, context = getApplication())?.let { a to it } }.minByOrNull { it.second }

    /** 시간 계획 카드의 바로가기 요약: 이 경로의 알람만 */
    fun alarmSummary(): String {
        if (favoriteForCurrent() == null) return "경로를 저장하면 이 경로 전용 알람을 만들 수 있어요"
        val next = nextRouteAlarm() ?: return if (routeAlarms().isEmpty()) "이 경로엔 알람이 없어요 · 눌러서 만들기" else "이 경로 알람이 꺼져 있어요"
        val (a, at) = next
        val today = java.time.LocalDate.now()
        val day = when (at.toLocalDate()) { today -> "오늘"; today.plusDays(1) -> "내일"; else -> "${at.monthValue}/${at.dayOfMonth}" }
        val clock = "%02d:%02d".format(at.hour, at.minute)
        return "다음: $day $clock · 📍 ${com.daitday.subwayalarm.data.AlarmItem.hhmm(a.targetMinute)} ${a.name.ifBlank { "도착" }}"
    }

    /** 출발 알림을 눌러 열렸을 때 이 알람의 경로·시각으로 추적 */
    var pendingAlarmId by mutableStateOf<Long?>(null)

    /** 알람의 경로와 약속 시각을 지금 계획으로 불러옴 (추적·계획 대비 비교용) */
    fun applyAlarm(id: Long) {
        val a = alarms.firstOrNull { it.id == id } ?: return
        draft = null
        updatePlan(planFor(a).legs)
        planByArrival = true; prefs.planByArrival = true
        planMinute = a.targetMinute; prefs.planMinuteOfDay = a.targetMinute
        bufferMinutes = a.bufferMin; prefs.bufferMinutes = a.bufferMin
    }

    /** 출발 알림을 눌러 열렸을 때 현재 계획으로 바로 추적 시작 */
    var pendingStartPlan by mutableStateOf(false)

    /** 직접 입력한 단계별 소요 시간(분) */
    var legMinutes by mutableStateOf(prefs.legMinutes())
        private set

    /** [minutes]가 null이면 추정값으로 되돌림 */
    /** 탈것(지하철·버스) 구간의 대기 시간 키 */
    fun waitKeyOf(leg: PlanLeg): String? = when (leg) {
        is PlanLeg.Subway -> "wait:subway:${leg.from}|${leg.to}"
        is PlanLeg.Bus -> "wait:${com.daitday.subwayalarm.data.Journey.busLine(leg.leg).id}:${leg.leg.board.name}|${leg.leg.alight.name}"
        else -> null
    }

    // ---- ⏱ 소요시간 보정 (특정 역 → 내리는 곳 실제 분) ----
    private fun segShare(b: com.daitday.subwayalarm.data.BuiltPlan, item: com.daitday.subwayalarm.data.TimeItem, from: Int): Double {
        val r = b.route ?: return 1.0
        val all = (item.start until item.end).sumOf { r.segmentSeconds(it) }
        val rest = (from.coerceIn(item.start, item.end) until item.end).sumOf { r.segmentSeconds(it) }
        return if (all > 0) rest / all else 1.0
    }

    /** 그 탈것 구간 전체 분 (오늘 요일 보정 포함) */
    fun rideTotalMinutes(b: com.daitday.subwayalarm.data.BuiltPlan, item: com.daitday.subwayalarm.data.TimeItem): Int =
        Math.round(b.itemSeconds(item, effectiveLegs()) / 60.0).toInt()

    /** [from] 역에서 내리는 곳까지 지금 앱이 계산하는 분 */
    fun rideRestMinutes(b: com.daitday.subwayalarm.data.BuiltPlan, item: com.daitday.subwayalarm.data.TimeItem, from: Int): Int {
        aiTick; legMinutes
        return Math.round(b.itemSeconds(item, effectiveLegs()) * segShare(b, item, from) / 60.0).toInt()
    }

    /** [from]→내리는 곳이 [minutes]분이면 구간 전체는 몇 분인지 */
    fun calibratedRideMinutes(b: com.daitday.subwayalarm.data.BuiltPlan, item: com.daitday.subwayalarm.data.TimeItem, from: Int, minutes: Int): Int =
        Math.round(minutes / segShare(b, item, from).coerceAtLeast(0.05)).toInt().coerceAtLeast(1)

    fun calibrateRide(b: com.daitday.subwayalarm.data.BuiltPlan, item: com.daitday.subwayalarm.data.TimeItem, from: Int, minutes: Int) {
        val before = rideTotalMinutes(b, item)
        val whole = calibratedRideMinutes(b, item, from, minutes)
        setLegMinutes(item.key, whole)
        val name = b.route?.let { "${it.stops[from].station.name}→${it.stops[item.end].station.name}" } ?: item.label
        message = "⏱ $name ${minutes}분 기준으로 ${item.label} 전체 ${before}→${whole}분 보정했어요"
    }

    fun setLegMinutes(key: String, minutes: Int?) {
        // 직접 입력이 우선: 그 구간의 🤖 보정은 지움
        com.daitday.subwayalarm.data.Calibrator.forgetKey(getApplication(), favorites.map { it.id }, key)
        aiTick++
        legMinutes = if (minutes == null) legMinutes - key else legMinutes + (key to minutes)
        prefs.saveLegMinutes(legMinutes)
        rescheduleDeparture()
    }

    // ---------- 설정 ----------

    var soundEnabled by mutableStateOf(prefs.soundEnabled)
        private set
    var recent by mutableStateOf(prefs.recent())
        private set
    var alertTwoBefore by mutableStateOf(prefs.alertTwoBefore)
        private set
    var alertOneBefore by mutableStateOf(prefs.alertOneBefore)
        private set
    var alertTransfer by mutableStateOf(prefs.alertTransfer)
        private set
    var estimateWhenNoGps by mutableStateOf(prefs.estimateWhenNoGps)
        private set
    var secondsPerStation by mutableStateOf(prefs.secondsPerStation)
        private set

    fun clearRecent() {
        prefs.clearRecent(); recent = emptyList()
    }

    fun toggleSound() {
        soundEnabled = !soundEnabled
        prefs.soundEnabled = soundEnabled
    }

    /** 하차 미리 알림: 2 = 2정거장 전부터, 1 = 1정거장 전, 0 = 도착할 때만 */
    val alertLevel: Int get() = when { alertTwoBefore -> 2; alertOneBefore -> 1; else -> 0 }

    fun setAlertLevel(level: Int) {
        alertTwoBefore = level >= 2; prefs.alertTwoBefore = alertTwoBefore
        alertOneBefore = level >= 1; prefs.alertOneBefore = alertOneBefore
    }

    // ---------- 즐겨찾기 ----------

    var favorites by mutableStateOf(migrateFavoriteReminders())
        private set

    /**
     * 예전 '저장한 경로의 매일 같은 시간 알림'을 없애고,
     * 약속 시각이 있는 경로는 같은 요일의 경로 기반 알람(출발 알림)으로 옮김.
     */
    private fun migrateFavoriteReminders(): List<Favorite> {
        val list = prefs.favorites()
        val withReminder = list.filter { it.reminder }
        if (withReminder.isEmpty()) return list
        val app = getApplication<Application>()
        var moved = 0
        val alarmsNow = prefs.alarms.toMutableList()
        for (f in withReminder) {
            ReminderScheduler.cancel(app, f.id)
            if (f.targetMinute != null && alarmsNow.none { it.favoriteId == f.id }) {
                alarmsNow += com.daitday.subwayalarm.data.AlarmItem(
                    id = System.currentTimeMillis() + moved, favoriteId = f.id, days = f.days,
                    wakeOn = false, departOn = true, name = f.name,
                )
                moved++
            }
        }
        prefs.alarms = alarmsNow
        val cleaned = list.map { if (it.reminder) it.copy(reminder = false) else it }
        prefs.saveFavorites(cleaned)
        message = if (moved > 0) "예전 '매일 알림' ${moved}개를 경로 기반 알람으로 옮겼어요"
        else "예전 '매일 알림'을 정리했어요. 알람 화면에서 경로로 다시 만들어 주세요"
        return cleaned
    }

    /** 즐겨찾기 알림을 눌러 앱이 열렸을 때 자동으로 추적을 시작할 즐겨찾기 id */
    var pendingAutoStart by mutableStateOf<Long?>(null)

    fun favoriteForCurrent(): Favorite? {
        val sig = plan.signature()
        return favorites.find { it.effectivePlan().signature() == sig }
    }

    fun newFavoriteForCurrent(starred: Boolean = false): Favorite? {
        if (plan.legs.isEmpty()) return null
        val now = System.currentTimeMillis()
        return Favorite(
            now, "", "", "", plan = plan, starred = starred, savedAt = now,
            targetMinute = if (planByArrival && planMinute >= 0) planMinute else null,
            bufferMin = bufferMinutes, place = planPlace, prep = planPrep,
            readyMinute = planReady.takeIf { it >= 0 }, readyDelay = planReadyDelay.takeIf { planReady >= 0 },
            byArrival = planByArrival, departMinute = if (!planByArrival) planMinute.takeIf { it >= 0 } else null,
        )
    }

    /** ⭐ 켜고 끄기 */
    fun toggleStar(fav: Favorite) {
        saveFavorite(fav.copy(starred = !fav.starred))
        message = if (fav.starred) "즐겨찾기에서 뺐어요 (저장 목록에는 남아 있어요)" else "⭐ 즐겨찾기에 추가했어요"
    }

    fun removeRecent(pair: Pair<String, String>) { recent = prefs.removeRecent(pair) }

    /** 즐겨찾기만 (메인 화면용) */
    val starredFavorites: List<Favorite> get() = favorites.filter { it.starred }

    fun saveFavorite(fav: Favorite) {
        val exists = favorites.any { it.id == fav.id }
        val list = if (exists) favorites.map { if (it.id == fav.id) fav else it } else favorites + fav
        favorites = list
        prefs.saveFavorites(list)
        ReminderScheduler.schedule(getApplication<Application>(), fav)
    }

    fun deleteFavorite(id: Long) {
        favorites = favorites.filterNot { it.id == id }
        prefs.saveFavorites(favorites)
        ReminderScheduler.cancel(getApplication<Application>(), id)
        // 이 경로를 쓰던 알람은 끔 (다른 경로로 바꾸거나 지우면 됨)
        val used = prefs.alarms.count { it.favoriteId == id && it.enabled }
        if (used > 0) {
            prefs.alarms = prefs.alarms.map { if (it.favoriteId == id) it.copy(enabled = false) else it }
            message = "이 경로를 쓰던 알람 ${used}개는 껐어요 · 알람에서 다른 경로를 골라 주세요"
        }
        rescheduleDeparture()
    }

    /** 저장 목록의 [✏️ 경로 편집]: 그 경로를 내 경로로 불러와서 고치게 함 ([적용하고 저장] 기본 = 이 경로에 덮어쓰기) */
    fun editFavoriteRoute(fav: Favorite) {
        applyFavorite(fav)
        editingFavoriteId = fav.id
        message = "✏️ '${fav.title}' 편집 중 · 구간을 고친 뒤 [✓ 적용하고 저장]을 누르면 이 경로에 저장돼요"
    }

    /** 저장 목록에서 편집하려고 불러온 경로 (내 경로 카드에 '편집 중' 표시) */
    var editingFavoriteId by mutableStateOf<Long?>(null)

    /** @return 경로를 불러왔으면 true */
    fun applyFavorite(fav: Favorite): Boolean {
        draft = null
        updatePlan(fav.effectivePlan().legs)
        if (fav.byArrival == false) {
            // 나서는 시각 기준으로 저장한 경로
            planByArrival = false; prefs.planByArrival = false
            val d = fav.departMinute ?: -1
            planMinute = d; prefs.planMinuteOfDay = d
        } else fav.targetMinute?.let { t ->
            planByArrival = true; prefs.planByArrival = true
            planMinute = t; prefs.planMinuteOfDay = t
        }
        fav.bufferMin?.let { bufferMinutes = it; prefs.bufferMinutes = it }
        planPlace = fav.place; prefs.planPlace = fav.place
        planPrep = fav.prep; prefs.planPrep = fav.prep
        planReady = fav.readyMinute ?: -1; prefs.planReady = planReady
        planReadyDelay = fav.readyDelay ?: 0; prefs.planReadyDelay = planReadyDelay
        return journey != null
    }

    // ---------- 추적 ----------

    /** 주변 역 검색 결과 (역, 거리 m) */
    var nearby by mutableStateOf<List<Pair<Station, Double>>>(emptyList())

    val tracking = TrackingState.state

    fun startTracking() {
        // 적용 안 한 편집이 있으면 먼저 적용
        if (draft != null) applyDraft()
        if (journey == null) { message = "탈 구간(버스·지하철)을 먼저 추가해 주세요"; return }
        TrackingService.start(
            getApplication<Application>(), plan,
            favId = favoriteForCurrent()?.id,
            name = favoriteForCurrent()?.title ?: plan.summary(),
            applied = if (aiPredict) routePrediction(java.time.LocalDate.now())?.minutes ?: 0 else 0,
        )
        // 이 경로를 실제로 나선 시각 기록 → '보통 몇 시에 나서는지' 학습 (퇴근 시각 보정)
        favoriteForCurrent()?.let { f ->
            val t = java.time.LocalTime.now()
            prefs.recordRouteLeave(f.id, t.hour * 60 + t.minute); readyTick++
        }
    }

    fun stopTracking() {
        try { TrackingService.stop(getApplication<Application>()) } catch (_: Exception) {}
        AlarmPlayer.stop(getApplication<Application>())
        TrackingState.update { it.copy(active = false, arrived = false, alarmRinging = false) }
    }

    fun stopAlarm() = AlarmPlayer.stop(getApplication<Application>())

    /** GPS가 첫 승차 지점을 못 잡을 때 직접 승차 확인 */
    fun boarded() = TrackingService.boarded(getApplication<Application>())

    init {
        // 모든 상태가 준비된 뒤: 예전 공통 알람을 경로별로 옮기고, 알람 시각을 다시 계산해 예약
        migrateAlarmsToRoutes()
        rescheduleDeparture()
    }
}
