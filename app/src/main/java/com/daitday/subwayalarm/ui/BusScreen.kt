package com.daitday.subwayalarm.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DirectionsBus
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.daitday.subwayalarm.data.BusRouteInfo
import com.daitday.subwayalarm.data.Line
import com.daitday.subwayalarm.data.SubwayData
import com.daitday.subwayalarm.data.formatDuration

@Composable
fun BusScreen(vm: AppViewModel, onBack: () -> Unit) {
    val route = vm.busRoute
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { if (route != null) vm.closeBusRoute() else onBack() }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "뒤로")
            }
            Text(
                if (route == null) (if (vm.busPickBefore) "지하철 전에 탈 버스" else "버스 노선 검색") else "${route.name}번 정류장 선택",
                fontSize = 22.sp, fontWeight = FontWeight.Bold,
            )
        }
        if (route == null) RouteSearch(vm) else StopPicker(vm, route)
    }
}

@Composable
private fun RouteSearch(vm: AppViewModel) {
    OutlinedTextField(
        value = vm.busQuery,
        onValueChange = { vm.busQuery = it },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        shape = RoundedCornerShape(16.dp),
        placeholder = { Text("버스 번호 (예: 470, 7770, M4101)") },
        leadingIcon = { Icon(Icons.Default.DirectionsBus, null) },
        trailingIcon = { IconButton(onClick = vm::searchBus) { Icon(Icons.Default.Search, "검색") } },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { vm.searchBus() }),
    )
    Text(
        "서울·경기 버스를 함께 검색해요",
        color = AppColors.TextSecondary, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp, start = 4.dp),
    )
    LoadingOrError(vm)
    LazyColumn(Modifier.fillMaxSize().padding(top = 8.dp)) {
        itemsIndexed(vm.busResults, key = { _, r -> r.region + r.routeId }) { _, r ->
            Column(
                Modifier.fillMaxWidth().clickable { vm.openBusRoute(r) }.padding(vertical = 12.dp, horizontal = 4.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LineBadge(busBadge(r), 28.dp)
                    Text(r.typeName, color = AppColors.TextSecondary, fontSize = 14.sp)
                    Spacer(Modifier.weight(1f))
                    Text(r.regionLabel, color = AppColors.TextSecondary, fontSize = 14.sp)
                }
                if (r.description.isNotEmpty()) {
                    Text(r.description, fontSize = 15.sp, modifier = Modifier.padding(top = 4.dp))
                }
            }
            HorizontalDivider(color = AppColors.Card)
        }
    }
}

@Composable
private fun ColumnScope.StopPicker(vm: AppViewModel, route: BusRouteInfo) {
    val board = vm.busBoardIndex
    val alight = vm.busAlightIndex
    val stops = vm.busStops
    var stopQuery by remember(route) { mutableStateOf("") }
    // 각 정류장의 진행 방향(회차 전: 회차 지점 방면, 회차 후: 종점 방면)
    val directions = remember(stops) {
        val turn = stops.indexOfFirst { it.turn }
        stops.indices.map { i ->
            when {
                stops.isEmpty() -> ""
                turn > 0 && i < turn -> "${stops[turn - 1].name} 방면"
                else -> "${stops.last().name} 방면"
            }
        }
    }
    // 기준 지하철역(전: 출발역, 후: 도착역) 근처 정류장을 모두 표시합니다. 도로 양쪽(양방향) 정류장이 다 나와요.
    val anchor = vm.busAnchor
    val nearSet = remember(stops, anchor) {
        if (anchor == null) emptySet()
        else stops.indices.filter { SubwayData.distanceMeters(anchor.lat, anchor.lon, stops[it].lat, stops[it].lon) < 500 }.toSet()
    }
    val listState = rememberLazyListState()
    // 승차를 고르기 전/후에 맞춰 다음 '근처' 정류장으로 스크롤
    LaunchedEffect(nearSet, board) {
        if (stopQuery.isNotEmpty()) return@LaunchedEffect
        val target = if (board == null) {
            if (vm.busPickBefore) null else nearSet.minOrNull()
        } else nearSet.filter { it > board }.minOrNull()
        if (target != null && target > 2) listState.animateScrollToItem(target - 2)
    }

    Row(
        Modifier.fillMaxWidth().background(AppColors.Card, RoundedCornerShape(16.dp)).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LineBadge(busBadge(route), 28.dp)
        Spacer(Modifier.width(10.dp))
        Text(
            when {
                board == null -> "① 탈 정류장을 누르세요\n가려는 방향(○○ 방면)을 확인하세요"
                alight == null -> "② 내릴 정류장을 누르세요" + (if (vm.busPickBefore && anchor != null) "\n승차 아래쪽의 🚇 표시 정류장" else "")
                else -> "③ 아래 [적용]을 누르세요\n다른 정류장을 누르면 하차가 바뀌어요"
            },
            fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f),
        )
        if (board != null) TextButton(onClick = vm::resetBusBoard) { Text("다시") }
    }
    OutlinedTextField(
        value = stopQuery, onValueChange = { stopQuery = it },
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        singleLine = true, shape = RoundedCornerShape(14.dp),
        placeholder = { Text("정류장 이름으로 찾기") },
        leadingIcon = { Icon(Icons.Default.Search, null) },
    )
    LoadingOrError(vm)
    val visible = remember(stops, stopQuery) {
        val q = stopQuery.replace(" ", "")
        stops.indices.filter { q.isEmpty() || stops[it].name.replace(" ", "").contains(q) }
    }
    LazyColumn(Modifier.fillMaxWidth().weight(1f).padding(top = 8.dp), state = listState) {
        items(visible, key = { it }) { i ->
            val st = stops[i]
            if (st.turn && stopQuery.isEmpty()) {
                Text(
                    "──── 회차 (반대 방향) ────",
                    color = AppColors.TextSecondary, fontSize = 13.sp,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                )
            }
            // 탈 정류장보다 위쪽은 '종점 지나서'로 고를 수 있게 흐리게만 표시
            val beforeBoard = board != null && i < board
            val disabled = false
            val selected = board == i
            val isAlight = alight == i
            // 승차~하차 사이 정류장은 옅게 칠해서 구간을 보여줍니다.
            val inRange = board != null && alight != null && alight > board && i in board..alight
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(
                        when {
                            selected || isAlight -> Color(route.color).copy(alpha = 0.35f)
                            inRange -> Color(route.color).copy(alpha = 0.10f)
                            else -> Color.Transparent
                        },
                        RoundedCornerShape(12.dp),
                    )
                    .clickable(enabled = !disabled) { vm.pickBusStop(i) }
                    .padding(vertical = 12.dp, horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(12.dp).background(if (beforeBoard) AppColors.Passed else Color(route.color), RoundedCornerShape(50)),
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        st.name, fontSize = 17.sp,
                        color = if (beforeBoard) AppColors.TextSecondary else AppColors.TextPrimary,
                        fontWeight = if (selected || isAlight) FontWeight.Bold else FontWeight.Normal,
                    )
                    val sub = listOfNotNull(
                        if (selected) "🟢 승차" else null,
                        if (isAlight) "🔴 하차" else null,
                        directions.getOrNull(i),
                        if (i in nearSet) "🚇 ${anchor?.name}역 근처" else null,
                        if (beforeBoard) "종점 지나서" else null,
                        st.no?.let { "#$it" },
                    ).joinToString(" · ")
                    if (sub.isNotEmpty()) Text(sub, color = AppColors.TextSecondary, fontSize = 13.sp)
                }
            }
        }
    }
    // 승차·하차를 고르면 아래에 확인 + [적용]
    val selection = vm.selectedBusStops()
    if (selection != null) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(vertical = 10.dp)
                .background(AppColors.Card, RoundedCornerShape(18.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("🟢 ${selection.first().name}", fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            Text("🔴 ${selection.last().name}", fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            val busSec = remember(selection) {
                (0 until selection.lastIndex).sumOf { j ->
                    val a = selection[j]; val b = selection[j + 1]
                    SubwayData.distanceMeters(a.lat, a.lon, b.lat, b.lon) / 5.0 + 30
                }.toInt()
            }
            Text("${selection.size - 1}정류장 · 버스 ${formatDuration(busSec)}", color = AppColors.TextSecondary, fontSize = 14.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = vm::resetBusBoard, modifier = Modifier.weight(1f)) { Text("다시 선택") }
                Button(
                    onClick = vm::confirmBusLeg,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = AppColors.Accent, contentColor = Color.White),
                ) { Text("적용", fontWeight = FontWeight.Bold) }
            }
        }
    }
}

@Composable
private fun LoadingOrError(vm: AppViewModel) {
    if (vm.busLoading) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(10.dp))
            Text("불러오는 중…")
        }
    }
    vm.busError?.let {
        Text(it, color = Color(0xFFFF8A80), fontSize = 15.sp, modifier = Modifier.padding(12.dp))
    }
}

fun busBadge(r: BusRouteInfo) = Line("bus:${r.routeId}", "${r.name}번", r.name, r.color)

/** 인증키가 없을 때 안내 */
@Composable
fun ApiKeyMissing(onOpenSettings: () -> Unit) {
    Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("버스 정보를 쓰려면 공공데이터포털 인증키가 필요해요.", fontSize = 16.sp)
        Button(onClick = onOpenSettings) { Text("인증키 입력하기") }
    }
}
