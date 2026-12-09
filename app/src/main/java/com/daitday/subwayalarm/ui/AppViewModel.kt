package com.daitday.subwayalarm.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import com.daitday.subwayalarm.data.Favorite
import com.daitday.subwayalarm.data.Prefs
import com.daitday.subwayalarm.data.Route
import com.daitday.subwayalarm.data.Station
import com.daitday.subwayalarm.data.SubwayData
import com.daitday.subwayalarm.tracking.AlarmPlayer
import com.daitday.subwayalarm.tracking.ReminderScheduler
import com.daitday.subwayalarm.tracking.TrackingService
import com.daitday.subwayalarm.tracking.TrackingState

enum class PickTarget { FROM, TO }

sealed interface Screen {
    data object Main : Screen
    /** [thenPickTo]: 출발역 선택 후 바로 도착역 선택으로 이어짐(경로 검색 흐름) */
    data class Pick(val target: PickTarget, val thenPickTo: Boolean = false) : Screen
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
        favorites.find { it.from == from?.name && it.to == to?.name }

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
        applyRecent(fav.from to fav.to)
        return route != null && from?.name == fav.from && to?.name == fav.to
    }

    fun clearRecent() {
        prefs.clearRecent(); recent = emptyList()
    }

    fun swap() {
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
        val r = route ?: return
        TrackingService.start(getApplication<Application>(), r)
    }

    fun stopTracking() {
        try { TrackingService.stop(getApplication<Application>()) } catch (_: Exception) {}
        AlarmPlayer.stop(getApplication<Application>())
        TrackingState.update { it.copy(active = false, arrived = false, alarmRinging = false) }
    }

    fun stopAlarm() = AlarmPlayer.stop(getApplication<Application>())
}
