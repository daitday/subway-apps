package com.daitday.subwayalarm.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.daitday.subwayalarm.data.Station

@Composable
fun SearchScreen(
    vm: AppViewModel,
    target: PickTarget,
    onBack: () -> Unit,
    onPicked: (Station) -> Unit,
    onFindNearby: () -> Unit,
    findingNearby: Boolean,
) {
    var query by remember(target) { mutableStateOf("") }
    val results = remember(query) { vm.data.search(query) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(target) { runCatching { focus.requestFocus() } }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "뒤로") }
            Text(
                if (target == PickTarget.FROM) "지하철 탈 역 선택" else "${vm.pendingFrom?.name ?: ""} → 내릴 역 선택",
                fontSize = 22.sp, fontWeight = FontWeight.Bold,
            )
        }
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth().focusRequester(focus),
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            placeholder = { Text("역 이름 또는 초성 (예: 강남, ㄱㄴ)") },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            trailingIcon = {
                if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Default.Clear, "지우기") }
            },
        )
        Spacer(Modifier.padding(4.dp))
        FilledTonalButton(onClick = onFindNearby, enabled = !findingNearby, modifier = Modifier.fillMaxWidth()) {
            if (findingNearby) CircularProgressIndicator(Modifier.padding(end = 8.dp).size(18.dp), strokeWidth = 2.dp)
            else Icon(Icons.Default.MyLocation, null, Modifier.padding(end = 8.dp))
            Text("GPS로 내 주변 역 찾기")
        }

        LazyColumn(Modifier.fillMaxSize().padding(top = 8.dp)) {
            if (query.isBlank() && vm.nearby.isNotEmpty()) {
                item { SectionTitle("내 주변 역") }
                items(vm.nearby, key = { "near-" + it.first.id }) { (st, d) ->
                    StationRow(vm, st, distance = d, onClick = { onPicked(st) })
                }
            }
            if (query.isNotBlank()) {
                if (results.isEmpty()) item { Text("검색 결과가 없어요", Modifier.padding(16.dp)) }
                items(results, key = { it.id }) { st -> StationRow(vm, st, null) { onPicked(st) } }
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, Modifier.padding(vertical = 8.dp), color = AppColors.TextSecondary, fontSize = 14.sp)
}

@Composable
private fun StationRow(vm: AppViewModel, st: Station, distance: Double?, onClick: () -> Unit) {
    Column {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp, horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(st.name, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(end = 4.dp))
            vm.data.linesOf(st).forEach { LineBadge(it, 24.dp) }
            Spacer(Modifier.weight(1f))
            if (distance != null) {
                Text(
                    if (distance < 1000) "${distance.toInt()}m" else String.format("%.1fkm", distance / 1000),
                    color = AppColors.TextSecondary, fontSize = 14.sp,
                )
            }
        }
        HorizontalDivider(color = AppColors.Card)
    }
}
