package com.daitday.subwayalarm.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DirectionsBus
import androidx.compose.material.icons.filled.DirectionsSubway
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.daitday.subwayalarm.data.BusLeg
import com.daitday.subwayalarm.data.Favorite
import com.daitday.subwayalarm.data.Journey
import com.daitday.subwayalarm.data.arrivalClock
import com.daitday.subwayalarm.data.formatDuration
import com.daitday.subwayalarm.data.Line
import com.daitday.subwayalarm.data.Station
import com.daitday.subwayalarm.tracking.TrackingSnapshot

@Composable
fun MainScreen(
    vm: AppViewModel,
    tracking: TrackingSnapshot,
    onStartTracking: () -> Unit,
    onExit: () -> Unit,
    onShowRecent: () -> Unit,
    onShowSettings: () -> Unit,
    onShowInfo: () -> Unit,
    onEditFavorite: (Favorite?) -> Unit,
    onStartFavorite: (Favorite) -> Unit,
    onAddBus: (before: Boolean) -> Unit,
) {
    val route = vm.route
    val journey = vm.journey
    val busLeg = vm.busLeg
    val trackingThisRoute = journey != null && tracking.stationNames == journey.stops.map { it.station.name }
    val isActive = tracking.active && trackingThisRoute
    val currentIndex = if (trackingThisRoute && (tracking.active || tracking.arrived)) tracking.currentIndex else null

    Column(
        Modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Header(onShowSettings, onShowInfo)

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            PillButton("경로 검색", Icons.Default.Search, Modifier.weight(1f)) {
                vm.screen = Screen.Pick(PickTarget.FROM, thenPickTo = true)
            }
            PillButton("최근 검색", Icons.Default.History, Modifier.weight(1f), onClick = onShowRecent)
        }

        FavoritesSection(
            favorites = vm.favorites,
            enabled = !tracking.active,
            onLoad = { vm.applyFavorite(it) },
            onStart = onStartFavorite,
            onEdit = { onEditFavorite(it) },
        )

        Column(
            Modifier
                .fillMaxWidth()
                .background(AppColors.Card, RoundedCornerShape(28.dp))
                .padding(horizontal = 20.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (journey != null) {
                    Row(
                        Modifier
                            .border(BorderStroke(1.5.dp, AppColors.Outline), RoundedCornerShape(50))
                            .background(AppColors.Button.copy(alpha = 0.5f), RoundedCornerShape(50))
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(if (route != null) Icons.Default.DirectionsSubway else Icons.Default.DirectionsBus, null, Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            buildString {
                                append("환승 ${journey.transfers}회")
                                if (journey.subwayHops > 0) append(", ${journey.subwayHops}역")
                                if (journey.busHops > 0) append(" + 버스 ${journey.busHops}")
                            },
                            fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1,
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                if (journey != null) {
                    val fav = vm.favoriteForCurrent()
                    IconButton(onClick = { onEditFavorite(fav) }) {
                        Icon(
                            if (fav != null) Icons.Default.Star else Icons.Default.StarBorder,
                            contentDescription = if (fav != null) "즐겨찾기 편집" else "즐겨찾기 추가",
                            tint = if (fav != null) Color(0xFFFFC947) else AppColors.Lavender,
                            modifier = Modifier.size(28.dp),
                        )
                    }
                }
                IconButton(onClick = vm::toggleSound) {
                    Icon(
                        if (vm.soundEnabled) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff,
                        contentDescription = if (vm.soundEnabled) "소리 켜짐" else "소리 꺼짐(진동만)",
                        tint = AppColors.Lavender, modifier = Modifier.size(28.dp),
                    )
                }
                IconButton(onClick = vm::swap, enabled = !isActive) {
                    Icon(Icons.Default.SwapVert, "출발/도착 바꾸기", tint = AppColors.Lavender, modifier = Modifier.size(28.dp))
                }
            }

            // 지하철 타기 전에 탈 버스
            val busBefore = vm.busBefore
            if (busBefore != null) {
                BusLegRow(busBefore, isActive, onClick = { onAddBus(true) }, onRemove = vm::removeBusBefore)
            } else if (!isActive && route != null) {
                AddBusButton("+ 지하철 타기 전 버스") { onAddBus(true) }
            }

            val fromLine = route?.stops?.first()?.line ?: vm.from?.let { vm.data.linesOf(it).firstOrNull() }
            val toLine = route?.let { it.segmentLine(it.stops.lastIndex - 1) } ?: vm.to?.let { vm.data.linesOf(it).firstOrNull() }
            StationField(
                label = "출발",
                station = vm.from,
                line = fromLine,
                suffix = route?.let { " (${it.firstDirection().name} 방향)" },
                enabled = !isActive,
            ) { vm.screen = Screen.Pick(PickTarget.FROM) }

            if (route != null) {
                Row(Modifier.padding(start = 96.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.ArrowDownward, null, tint = AppColors.TextSecondary)
                    Spacer(Modifier.width(6.dp))
                    Text("${route.stationCount}역", color = AppColors.TextSecondary, fontSize = 17.sp)
                }
            }

            StationField(label = "종착", station = vm.to, line = toLine, suffix = null, enabled = !isActive) {
                vm.screen = Screen.Pick(PickTarget.TO)
            }

            // 지하철에서 내린 뒤 탈 버스
            if (busLeg != null) {
                BusLegRow(busLeg, isActive, onClick = { onAddBus(false) }, onRemove = vm::removeBusLeg)
            } else if (!isActive) {
                AddBusButton(if (route != null) "+ 지하철 내린 뒤 탈 버스" else "+ 버스만 타는 경로 만들기") { onAddBus(false) }
            }

            if (journey != null) {
                if (currentIndex != null) {
                    TrackingStatus(journey.stops[currentIndex].station.name, journey.stops.lastIndex - currentIndex, tracking, journey.estimateSeconds(currentIndex))
                } else {
                    val total = journey.estimateSeconds()
                    Text(
                        "⏱ 예상 소요 ${formatDuration(total)} · 지금 출발하면 ${arrivalClock(total)} 도착",
                        color = AppColors.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Medium,
                    )
                    if (journey.hasBus) {
                        Text("걷기·버스 대기 시간을 포함한 어림값이에요", color = AppColors.TextSecondary, fontSize = 13.sp)
                    }
                }
                Spacer(Modifier.height(4.dp))
                RouteDiagram(journey, currentIndex)
            } else {
                Text(
                    "‘경로 검색’에서 출발역과 종착역을 고르면\n경로와 남은 역 수를 보여드려요.",
                    color = AppColors.TextSecondary, fontSize = 15.sp, modifier = Modifier.padding(vertical = 24.dp),
                )
            }
        }

        when {
            tracking.alarmRinging -> BigButton("알람 끄기", Icons.Default.NotificationsOff, Color(0xFFD14343)) { vm.stopAlarm() }
            isActive -> BigButton("추적 중지", Icons.Default.Stop, Color(0xFF5B5868)) { vm.stopTracking() }
            else -> BigButton("추적 시작", Icons.Default.PlayArrow, AppColors.Accent, enabled = journey != null, onClick = onStartTracking)
        }

        OutlinedButton(
            onClick = onExit,
            modifier = Modifier.fillMaxWidth().height(64.dp),
            shape = RoundedCornerShape(24.dp),
            border = BorderStroke(1.5.dp, AppColors.Outline),
        ) {
            Icon(Icons.Default.Close, null, tint = AppColors.Lavender)
            Spacer(Modifier.width(10.dp))
            Text("앱 종료", fontSize = 20.sp, color = AppColors.Lavender)
        }
    }
}

@Composable
private fun Header(onShowSettings: () -> Unit, onShowInfo: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(52.dp).background(Color.White, RoundedCornerShape(4.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Default.Place, null, tint = Color(0xFF1B1B1B), modifier = Modifier.size(48.dp))
            Box(
                Modifier.offset(y = (-5).dp).size(18.dp).background(Color.White, RoundedCornerShape(50)),
                contentAlignment = Alignment.Center,
            ) {
                Text("S", color = Color(0xFF2F7DE1), fontWeight = FontWeight.Black, fontSize = 13.sp)
            }
        }
        Spacer(Modifier.width(16.dp))
        Text("지하철역 알람", fontSize = 30.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Default.Menu, "메뉴", Modifier.size(30.dp)) }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("설정 (알림·버스 인증키)") }, onClick = { menu = false; onShowSettings() })
                DropdownMenuItem(text = { Text("앱 정보 / 데이터 출처") }, onClick = { menu = false; onShowInfo() })
            }
        }
    }
}

@Composable
private fun PillButton(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector, modifier: Modifier, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = modifier.height(64.dp),
        shape = RoundedCornerShape(32.dp),
        colors = ButtonDefaults.buttonColors(containerColor = AppColors.Button, contentColor = AppColors.TextPrimary),
    ) {
        Icon(icon, null, Modifier.size(26.dp))
        Spacer(Modifier.width(10.dp))
        Text(text, fontSize = 20.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun StationField(
    label: String,
    station: Station?,
    line: Line?,
    suffix: String?,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = AppColors.TextSecondary, fontSize = 18.sp, modifier = Modifier.width(60.dp))
        Row(
            Modifier
                .weight(1f)
                .height(60.dp)
                .border(BorderStroke(1.5.dp, AppColors.Button), RoundedCornerShape(20.dp))
                .clickable(enabled = enabled, onClick = onClick)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (station == null) {
                Text("역 선택", color = AppColors.TextSecondary, fontSize = 18.sp)
            } else {
                if (line != null) LineBadge(line, 32.dp)
                Spacer(Modifier.width(12.dp))
                Text(station.name, fontSize = 21.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                if (suffix != null) {
                    Text(suffix, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun TrackingStatus(current: String, remaining: Int, t: TrackingSnapshot, remainingSec: Int) {
    val gps = when {
        t.estimated -> "GPS 신호 없음 · 시간으로 추정 중"
        t.accuracy != null -> "GPS 정확도 ±${t.accuracy.toInt()}m"
        else -> "GPS 위치 확인 중…"
    }
    Column(
        Modifier
            .fillMaxWidth()
            .background(AppColors.Button.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
            .padding(14.dp),
    ) {
        Text(
            if (remaining == 0) "도착했어요: $current" else "현재 $current · ${remaining}정거장 남음",
            fontSize = 18.sp, fontWeight = FontWeight.Bold,
        )
        if (remaining > 0) {
            Text(
                "남은 시간 ${formatDuration(remainingSec)} · ${arrivalClock(remainingSec)} 도착 예정",
                fontSize = 16.sp, color = AppColors.TextPrimary,
            )
        }
        Text(gps, color = AppColors.TextSecondary, fontSize = 14.sp)
    }
}

@Composable
private fun BigButton(
    text: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    color: Color,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().height(64.dp),
        shape = RoundedCornerShape(24.dp),
        colors = ButtonDefaults.buttonColors(containerColor = color, contentColor = Color.White),
    ) {
        Icon(icon, null, Modifier.size(28.dp))
        Spacer(Modifier.width(12.dp))
        Text(text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun AddBusButton(text: String, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Icon(Icons.Default.DirectionsBus, null)
        Spacer(Modifier.width(8.dp))
        Text(text, fontSize = 16.sp)
    }
}

@Composable
private fun BusLegRow(leg: BusLeg, isActive: Boolean, onClick: () -> Unit, onRemove: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("버스", color = AppColors.TextSecondary, fontSize = 18.sp, modifier = Modifier.width(60.dp))
        Column(
            Modifier
                .weight(1f)
                .border(BorderStroke(1.5.dp, AppColors.Button), RoundedCornerShape(20.dp))
                .clickable(enabled = !isActive, onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LineBadge(Journey.busLine(leg), 28.dp)
                Spacer(Modifier.width(8.dp))
                Text("${leg.stops.size - 1}정류장", color = AppColors.TextSecondary, fontSize = 15.sp)
                Spacer(Modifier.weight(1f))
                if (!isActive) {
                    IconButton(onClick = onRemove, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.Close, "버스 구간 삭제", tint = AppColors.TextSecondary)
                    }
                }
            }
            Text("${leg.board.name} → ${leg.alight.name}", fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 2)
        }
    }
}
