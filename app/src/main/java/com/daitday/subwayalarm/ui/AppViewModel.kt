package com.daitday.subwayalarm.ui

import android.app.Application
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.daitday.subwayalarm.data.BusApi
import com.daitday.subwayalarm.data.BusLeg
import com.daitday.subwayalarm.data.BusRouteInfo
import com.daitday.subwayalarm.data.BusStop
import com.daitday.subwayalarm.data.Favorite
import com.daitday.subwayalarm.data.Journey
import com.daitday.subwayalarm.data.Prefs
import com.daitday.subwayalarm.data.Route
import com.daitday.subwayalarm.data.Station
import com.daitday.subwayalarm.data.SubwayData
import com.daitday.subwayalarm.tracking.AlarmPlayer
import com.daitday.subwayalarm.tracking.ReminderScheduler
import com.daitday.subwayalarm.tracking.TrackingService
import com.daitday.subwayalarm.tracking.TrackingState
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

enum class PickTarget { FROM, TO }

sealed interface Screen {
    data object Main : Screen
    /** [thenPickTo]: 출발역 선택 후 바로 도착역 선택으로 이어짐(경로 검색 흐름) */
    data class Pick(val target: PickTarget, val thenPickTo: Boolean = false) : Screen
    data object Bus : Screen
}

class AppViewModel(app: Application) : AndroidViewModel(app) {
    val data: SubwayData = SubwayData.get(app)
    private val prefs = Prefs(app)

    var screen by mutableStateOf<Screen>(Screen.Main)
    var from by mutableStateOf<Station?>(null)
        private set
    var to by mutableStateOf<Station?>(null)
        private set
    var route by mutableStateOf<Route?>(null)
        private set
    var message by mutableStateOf<String?>(null)

    /** 지하철 다음에 탈 버스 구간 */
    var busLeg by mutableStateOf(prefs.busLeg)
        private set

    /** 지하철 타기 전에 탈 버스 구간 */
    var busBefore by mutableStateOf(prefs.busBefore)
        private set

    /** 지금 고르고 있는 버스가 지하철 전(true)인지 후(false)인지 */
    var busPickBefore by mutableStateOf(false)
        private set

    /** 지하철 + 버스를 합친 실제 추적 경로 */
    val journey: Route? by derivedStateOf { Journey.build(route, busLeg, busBefore) }

    var apiKey by mutableStateOf(prefs.apiKey)
        private set
    var apiKeyGyeonggi by mutableStateOf(prefs.apiKeyGyeonggi)
        private set
    private val busKeys get() = BusApi.Keys(apiKey, apiKeyGyeonggi)
    val hasBusKey: Boolean get() = !busKeys.isEmpty

    // ---- 버스 검색 화면 상태 ----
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

    var favorites by mutableStateOf(prefs.favorites())
        private set

    /** 직접 입력한 구간별 소요 시간(분) */
    var legMinutes by mutableStateOf(prefs.legMinutes())
        private set

    /** [minutes]가 null이면 추정값으로 되돌림 */
    fun setLegMinutes(key: String, minutes: Int?) {
        legMinutes = if (minutes == null) legMinutes - key else legMinutes + (key to minutes)
        prefs.saveLegMinutes(legMinutes)
    }

    /** 즐겨찾기 알림을 눌러 앱이 열렸을 때 자동으로 추적을 시작할 즐겨찾기 id */
    var pendingAutoStart by mutableStateOf<Long?>(null)

    /** 주변 역 검색 결과 (역, 거리 m) */
    var nearby by mutableStateOf<List<Pair<Station, Double>>>(emptyList())

    val tracking = TrackingState.state

    init {
        from = prefs.lastFrom?.let { data.station(it) }
        to = prefs.lastTo?.let { data.station(it) }
        recomputeRoute(saveRecent = false)
    }

    /** [partial]: 경로 검색 흐름의 중간(출발역만 고른 상태)이면 기록/안내 메시지를 남기지 않음 */
    fun select(target: PickTarget, station: Station, partial: Boolean = false) {
        when (target) {
            PickTarget.FROM -> from = station
            PickTarget.TO -> to = station
        }
        recomputeRoute(saveRecent = !partial, quiet = partial)
    }

    fun applyRecent(pair: Pair<String, String>) {
        val f = data.station(pair.first)
        val t = data.station(pair.second)
        if (f == null || t == null) { message = "역 정보를 찾을 수 없어요"; return }
        from = f; to = t
        recomputeRoute(saveRecent = true)
    }

    fun favoriteForCurrent(): Favorite? =
        favorites.find {
            it.from == (from?.name ?: "") && it.to == (to?.name ?: "") &&
                ((it.bus == null && busLeg == null) || (it.bus != null && it.bus.sameAs(busLeg))) &&
                ((it.busBefore == null && busBefore == null) || (it.busBefore != null && it.busBefore.sameAs(busBefore)))
        }

    fun newFavoriteForCurrent(): Favorite? {
        if (journey == null) return null
        return Favorite(System.currentTimeMillis(), "", from?.name ?: "", to?.name ?: "", bus = busLeg, busBefore = busBefore)
    }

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
    }

    /** @return 경로를 불러왔으면 true */
    fun applyFavorite(fav: Favorite): Boolean {
        if (fav.from.isNotEmpty()) {
            applyRecent(fav.from to fav.to)
            if (route == null || from?.name != fav.from || to?.name != fav.to) return false
        } else {
            from = null; to = null
            recomputeRoute(saveRecent = false, quiet = true)
        }
        setBus(fav.bus)
        updateBusBefore(fav.busBefore)
        return journey != null
    }

    private fun setBus(leg: BusLeg?) {
        busLeg = leg
        prefs.busLeg = leg
    }

    private fun updateBusBefore(leg: BusLeg?) {
        busBefore = leg
        prefs.busBefore = leg
    }

    fun removeBusLeg() = setBus(null)
    fun removeBusBefore() = updateBusBefore(null)

    /** 버스 정류장 목록에서 '근처' 표시 기준이 되는 지하철역 (전: 출발역, 후: 도착역) */
    val busAnchor: Station? get() = if (busPickBefore) from else to

    fun clearSubway() {
        from = null; to = null
        recomputeRoute(saveRecent = false, quiet = true)
    }

    fun saveApiKeys(seoul: String, gyeonggi: String) {
        apiKey = seoul.trim(); prefs.apiKey = apiKey
        apiKeyGyeonggi = gyeonggi.trim(); prefs.apiKeyGyeonggi = apiKeyGyeonggi
    }

    // ---- 버스 검색 ----

    fun openBusSearch(before: Boolean) {
        busPickBefore = before
        busRoute = null; busStops = emptyList(); busBoardIndex = null; busError = null
        screen = Screen.Bus
    }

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
        if (busPickBefore) updateBusBefore(leg) else setBus(leg)
        screen = Screen.Main
        closeBusRoute()
    }

    fun resetBusBoard() { busBoardIndex = null; busAlightIndex = null }


    fun clearRecent() {
        prefs.clearRecent(); recent = emptyList()
    }

    fun swap() {
        if (busLeg != null || busBefore != null) {
            // 방향이 바뀌면 버스 구간은 맞지 않으므로 지웁니다.
            setBus(null); updateBusBefore(null)
            message = "방향을 바꿔서 버스 구간은 지웠어요"
        }
        val f = from
        from = to; to = f
        recomputeRoute(saveRecent = true)
    }

    private fun recomputeRoute(saveRecent: Boolean, quiet: Boolean = false) {
        prefs.lastFrom = from?.name
        prefs.lastTo = to?.name
        val f = from; val t = to
        route = if (f != null && t != null) {
            if (f.id == t.id) { if (!quiet) message = "출발역과 도착역이 같아요"; null }
            else data.findRoute(f, t).also {
                if (it == null) { if (!quiet) message = "경로를 찾을 수 없어요" }
                else if (saveRecent) recent = prefs.addRecent(f.name, t.name)
            }
        } else null
    }

    fun toggleSound() {
        soundEnabled = !soundEnabled
        prefs.soundEnabled = soundEnabled
    }

    fun setAlerts(two: Boolean, one: Boolean, transfer: Boolean, estimate: Boolean, secPerStation: Int) {
        alertTwoBefore = two; prefs.alertTwoBefore = two
        alertOneBefore = one; prefs.alertOneBefore = one
        alertTransfer = transfer; prefs.alertTransfer = transfer
        estimateWhenNoGps = estimate; prefs.estimateWhenNoGps = estimate
        secondsPerStation = secPerStation; prefs.secondsPerStation = secPerStation
    }

    fun startTracking() {
        val r = journey ?: return
        TrackingService.start(getApplication<Application>(), r)
    }

    fun stopTracking() {
        try { TrackingService.stop(getApplication<Application>()) } catch (_: Exception) {}
        AlarmPlayer.stop(getApplication<Application>())
        TrackingState.update { it.copy(active = false, arrived = false, alarmRinging = false) }
    }

    fun stopAlarm() = AlarmPlayer.stop(getApplication<Application>())
}
