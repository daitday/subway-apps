package com.daitday.subwayalarm.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.daitday.subwayalarm.data.PlanLeg
import com.daitday.subwayalarm.tracking.RideAsk

/**
 * 🚇 탈 때 물어보기: 알림을 누르면 뜨는 화면. 내릴 역 하나만 고르면 끝.
 * (출발역은 위치로 잡은 역, 틀리면 [다른 역이에요]로 바꿈)
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RideAskScreen(vm: AppViewModel, detectedFrom: String, onClose: () -> Unit) {
    var from by remember(detectedFrom) { mutableStateOf(detectedFrom) }
    var pickingFrom by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val results = remember(query) { vm.data.search(query) }
    // 자주 내리는 역: 저장 경로의 지하철 도착역들
    val frequent = remember(vm.favorites) {
        vm.favorites.flatMap { f -> f.effectivePlan().legs.filterIsInstance<PlanLeg.Subway>().map { it.to } }
            .groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key }.take(6)
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text("🔔 어디서 내리세요?", fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Text(
            "내릴 역을 고르면 2정거장 전부터 알리고, 도착하면 끌 때까지 울려요. 이번 한 번만 쓰고 저장하지 않아요.",
            fontSize = 14.sp, color = AppColors.TextSecondary, modifier = Modifier.padding(top = 4.dp),
        )
        Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (pickingFrom) "🚇 탄 역을 고르세요" else "🚇 탄 역: $from", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { pickingFrom = !pickingFrom; query = "" }) {
                Text(if (pickingFrom) "취소" else "다른 역이에요", color = AppColors.Accent)
            }
        }
        if (!pickingFrom && frequent.isNotEmpty()) {
            Text("자주 내리는 역", fontSize = 13.sp, color = AppColors.TextSecondary, modifier = Modifier.padding(top = 4.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                frequent.filter { it != from }.forEach { name ->
                    AssistChip(onClick = { vm.startRideAsk(from, name) }, label = { Text(name) })
                }
            }
        }
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            placeholder = { Text(if (pickingFrom) "탄 역 이름 (예: 강남, ㄱㄴ)" else "내릴 역 이름 (예: 강남, ㄱㄴ)") },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Default.Clear, "지우기") } },
        )
        LazyColumn(Modifier.weight(1f).padding(top = 8.dp)) {
            items(results.filterNot { it.isBus }, key = { it.id }) { st ->
                Column {
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            if (pickingFrom) { from = st.name; pickingFrom = false; query = "" }
                            else vm.startRideAsk(from, st.name)
                        }.padding(vertical = 12.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(st.name, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                        vm.data.linesOf(st).forEach { LineBadge(it, 24.dp) }
                    }
                    HorizontalDivider(color = AppColors.Passed)
                }
            }
        }
        TextButton(onClick = { RideAsk.dismiss(vm.getApplication<android.app.Application>()); onClose() }, modifier = Modifier.fillMaxWidth()) {
            Text("괜찮아요 (알람 안 할게요)", color = AppColors.TextSecondary)
        }
    }
}

/** 경로 생성 및 관리 화면의 작은 설정 카드: 켜기 + 시간대 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RideAskCard(vm: AppViewModel, onNeedPermissions: () -> Unit) {
    var editing by remember { mutableStateOf<Int?>(null) } // 0 = 시작, 1 = 끝
    val (f, t) = vm.rideAskWindow
    Column(Modifier.fillMaxWidth().padding(start = 6.dp, top = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("🚇 탈 때 물어보기", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text(
                    if (vm.rideAskOn) "${RideAsk.hm(f)}~${RideAsk.hm(t)} 지하철역에서 타면 내릴 역을 물어봐요 (일회성)"
                    else "정한 시간대에 지하철을 타면 내릴 역을 물어보고 하차 알람을 맞춰 줘요",
                    fontSize = 12.sp, color = AppColors.TextSecondary,
                )
            }
            Switch(checked = vm.rideAskOn, onCheckedChange = { on -> vm.setRideAsk(on); if (on) onNeedPermissions() })
        }
        if (vm.rideAskOn) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AssistChip(onClick = { editing = 0 }, label = { Text("시작 ${RideAsk.hm(f)}") })
            AssistChip(onClick = { editing = 1 }, label = { Text("끝 ${RideAsk.hm(t)}") })
        }
    }
    editing?.let { which ->
        val init = if (which == 0) f else t
        val state = rememberTimePickerState(initialHour = init / 60, initialMinute = init % 60, is24Hour = false)
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(if (which == 0) "물어보기 시작 시각" else "물어보기 끝 시각") },
            text = { TimePicker(state = state) },
            confirmButton = {
                TextButton(onClick = {
                    val m = state.hour * 60 + state.minute
                    if (which == 0) vm.setRideAsk(true, from = m) else vm.setRideAsk(true, to = m)
                    editing = null
                }) { Text("확인") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("취소") } },
        )
    }
}
