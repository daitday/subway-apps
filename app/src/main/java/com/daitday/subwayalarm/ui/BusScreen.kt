package com.daitday.subwayalarm.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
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
private fun StopPicker(vm: AppViewModel, route: BusRouteInfo) {
    val board = vm.busBoardIndex
    val stops = vm.busStops
    // 지하철 하차역 근처 정류장을 표시하고 그 위치로 스크롤
    val anchor = vm.busAnchor
    val nearIndex = remember(stops, anchor) {
        if (anchor == null) -1
        else stops.indices.minByOrNull { SubwayData.distanceMeters(anchor.lat, anchor.lon, stops[it].lat, stops[it].lon) }
            ?.takeIf { SubwayData.distanceMeters(anchor.lat, anchor.lon, stops[it].lat, stops[it].lon) < 500 } ?: -1
    }
    val listState = rememberLazyListState()
    LaunchedEffect(nearIndex) { if (nearIndex > 2) listState.scrollToItem(nearIndex - 2) }

    Row(
        Modifier.fillMaxWidth().background(AppColors.Card, RoundedCornerShape(16.dp)).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LineBadge(busBadge(route), 28.dp)
        Spacer(Modifier.width(10.dp))
        Text(
            if (board == null) "① 탈 정류장을 누르세요" + if (!vm.busPickBefore && anchor != null) " (🚇 표시 근처)" else ""
            else "② 내릴 정류장을 누르세요" + (if (vm.busPickBefore && anchor != null) " (🚇 표시 근처)" else "") + "\n승차: ${stops[board].name}",
            fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f),
        )
        if (board != null) TextButton(onClick = vm::resetBusBoard) { Text("다시") }
    }
    LoadingOrError(vm)
    LazyColumn(Modifier.fillMaxSize().padding(top = 8.dp), state = listState) {
        itemsIndexed(stops, key = { i, _ -> i }) { i, st ->
            if (st.turn) {
                Text(
                    "──── 회차 (반대 방향) ────",
                    color = AppColors.TextSecondary, fontSize = 13.sp,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                )
            }
            val disabled = board != null && i < board
            val selected = board == i
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(if (selected) Color(route.color).copy(alpha = 0.25f) else Color.Transparent, RoundedCornerShape(12.dp))
                    .clickable(enabled = !disabled) { vm.pickBusStop(i) }
                    .padding(vertical = 12.dp, horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(12.dp).background(if (disabled) AppColors.Passed else Color(route.color), RoundedCornerShape(50)),
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        st.name, fontSize = 17.sp,
                        color = if (disabled) AppColors.Passed else AppColors.TextPrimary,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                    )
                    val sub = listOfNotNull(
                        st.no?.let { "정류장 번호 $it" },
                        if (i == nearIndex) "🚇 ${anchor?.name}역 근처" else null,
                        if (selected) "승차" else null,
                    ).joinToString(" · ")
                    if (sub.isNotEmpty()) Text(sub, color = AppColors.TextSecondary, fontSize = 13.sp)
                }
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
