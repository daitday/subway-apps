package com.daitday.subwayalarm.tracking

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class TrackingSnapshot(
    val active: Boolean = false,
    /** 추적 중인 경로 이름 (저장 경로면 그 이름) */
    val routeName: String = "",
    /** 저장 경로 id (-1 = 저장 안 한 경로) */
    val favId: Long = -1,
    /** 🛰 자동 추적으로 시작됐는지 */
    val auto: Boolean = false,
    /** 추적 중인 경로의 역 이름 목록(화면의 경로와 같은지 확인용) */
    val stationNames: List<String> = emptyList(),
    val currentIndex: Int = 0,
    val estimated: Boolean = false,
    val accuracy: Float? = null,
    val arrived: Boolean = false,
    val alarmRinging: Boolean = false,
    val hasFix: Boolean = false,
    /** 아직 GPS가 경로 위 지점을 확인하지 못함 → '탔어요' 버튼 표시 */
    val awaitingFirstFix: Boolean = false,
    /** 남은 시간(초): 시간 계획 × 오늘 실제 속도 */
    val remainingSec: Int = 0,
    /** 실제 ÷ 계획 (1.2 = 20% 느림), 아직 모르면 null */
    val paceRatio: Double? = null,
    /** 지하철 정차 판단 (관리자 화면용) */
    val trainStops: Int = 0,
    /** 남은 시간 구성 (예: '🚇 지하철 7분 · 🚶 목적지까지 걷기 10분') */
    val remainParts: String = "",
    val stopNote: String = "",
    /** 계획 대비 차이(초): +면 늦음, -면 빠름. 아직 판단 전이면 null */
    val scheduleDeltaSec: Int? = null,
    /** 약속 시각까지 남는 여유(초): -면 약속에 늦을 수 있음. 약속 시각을 모르면 null */
    val slackSec: Int? = null,
    /** 예상 도착 시각(벽시계 ms) */
    val etaWallMs: Long? = null,
    /** 고정된 계획 도착 시각(벽시계 ms) */
    val plannedArrivalMs: Long? = null,
    /** 🏢 퇴근형: 나설 수 있는 시각에 나서도 🎯 목표보다 늦는 분 (0 = 목표 안에 도착 가능) */
    val fixedLateMin: Int = 0,
    /** 🏢 퇴근형: 나설 수 있는 시각 (벽시계 ms) */
    val fixedReadyMs: Long? = null,
    /** 원한 여유(약속 − 분) / 실제로 둘 수 있는 여유 */
    val bufferWantMin: Int = 0,
    val bufferGotMin: Int = 0,
)

/** 서비스와 화면이 함께 보는 추적 상태 */
object TrackingState {
    private val _state = MutableStateFlow(TrackingSnapshot())
    val state: StateFlow<TrackingSnapshot> = _state.asStateFlow()

    fun update(transform: (TrackingSnapshot) -> TrackingSnapshot) {
        _state.value = transform(_state.value)
    }
}
