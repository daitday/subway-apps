package com.daitday.subwayalarm.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.daitday.subwayalarm.data.Favorite
import com.daitday.subwayalarm.tracking.ReminderScheduler

/** 메인 화면의 즐겨찾기 목록 */
@Composable
fun FavoritesSection(
    favorites: List<Favorite>,
    onShowAll: () -> Unit,
    enabled: Boolean,
    onLoad: (Favorite) -> Unit,
    onStart: (Favorite) -> Unit,
    onEdit: (Favorite) -> Unit,
) {
    if (favorites.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("⭐ 즐겨찾기", color = AppColors.TextSecondary, fontSize = 15.sp, modifier = Modifier.padding(start = 4.dp).weight(1f))
            TextButton(onClick = onShowAll) { Text("모두 보기", fontSize = 13.sp) }
        }
        favorites.take(5).forEach { fav ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(AppColors.Card, RoundedCornerShape(20.dp))
                    .clickable(enabled = enabled) { onLoad(fav) }
                    .padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.Star, null, tint = Color(0xFFFFC947), modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        fav.title,
                        fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    val sub = buildString {
                        if (fav.name.isNotBlank()) append(fav.summary)
                        val sch = fav.scheduleText()
                        if (sch.isNotEmpty()) { if (isNotEmpty()) append(" · "); append("⏰ $sch") }
                    }
                    if (sub.isNotEmpty()) Text(sub, color = AppColors.TextSecondary, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                IconButton(onClick = { onEdit(fav) }, enabled = enabled) {
                    Icon(Icons.Default.Edit, "편집", tint = AppColors.TextSecondary)
                }
                FilledIconButton(
                    onClick = { onStart(fav) },
                    enabled = enabled,
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = AppColors.Accent),
                ) {
                    Icon(Icons.Default.PlayArrow, "바로 추적 시작", tint = Color.White)
                }
            }
        }
    }
}

/** 즐겨찾기 추가/편집 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FavoriteDialog(
    initial: Favorite,
    isNew: Boolean,
    onSave: (Favorite, reverseName: String?) -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var name by remember { mutableStateOf(initial.name) }
    var starred by remember { mutableStateOf(initial.starred) }
    var alsoReverse by remember { mutableStateOf(false) }
    var reverseName by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isNew) (if (initial.starred) "즐겨찾기로 저장" else "경로 저장") else "저장한 경로 편집") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(initial.summary, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                OutlinedTextField(
                    value = name, onValueChange = { name = it.take(20) },
                    label = { Text("이름 (예: 출근, 퇴근)") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Star, null, Modifier.size(20.dp), tint = if (starred) Color(0xFFFFC947) else AppColors.TextSecondary)
                    Spacer(Modifier.width(8.dp))
                    Text("즐겨찾기 (메인 화면에 표시)", Modifier.weight(1f))
                    Switch(checked = starred, onCheckedChange = { starred = it })
                }
                if (isNew) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("↩", fontSize = 18.sp, modifier = Modifier.width(28.dp))
                    Column(Modifier.weight(1f)) {
                        Text("돌아오는 길(역순)도 저장")
                        Text("반대 방향 경로를 따로 하나 더 저장해요", fontSize = 12.sp, color = AppColors.TextSecondary)
                    }
                    Switch(checked = alsoReverse, onCheckedChange = {
                        alsoReverse = it
                        if (it && reverseName.isBlank() && name.isNotBlank()) reverseName = "${name.trim()} (돌아오는 길)".take(20)
                    })
                }
                if (isNew && alsoReverse) OutlinedTextField(
                    value = reverseName, onValueChange = { reverseName = it.take(20) },
                    label = { Text("돌아오는 길 이름 (예: 퇴근)") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("⏰ 알람은 메인 화면 [⏰ 알람]에서 이 경로를 골라 만들어요. 시각은 경로의 약속 시각으로 자동 계산돼요.", fontSize = 12.sp, color = AppColors.TextSecondary)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(initial.copy(name = name.trim(), reminder = false, starred = starred), if (isNew && alsoReverse) reverseName.trim() else null)
            }) { Text("저장") }
        },
        dismissButton = {
            Row {
                if (!isNew) TextButton(onClick = onDelete) { Text("삭제", color = Color(0xFFFF8A80)) }
                TextButton(onClick = onDismiss) { Text("취소") }
            }
        },
    )
}


/**
 * ↩ 역순 경로: 저장할지 묻고, 저장하면 이름을 받아서 저장.
 * ⇅(내 경로)에서 왔으면 [저장 안 함]은 뒤집기만 하고(적용 전), 저장 목록에서 왔으면 취소.
 */
@Composable
fun ReverseSaveDialog(
    ask: AppViewModel.ReverseAsk,
    onSave: (name: String) -> Unit,
    onSkip: () -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf(ask.suggestedName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("↩ 역순 경로를 저장할까요?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    ask.plan.legs.joinToString(" → ") {
                        when (it) {
                            is com.daitday.subwayalarm.data.PlanLeg.Walk -> "🚶${it.minutes}분"
                            is com.daitday.subwayalarm.data.PlanLeg.Bus -> "🚌${it.leg.routeName} ${it.leg.board.name}→${it.leg.alight.name}"
                            is com.daitday.subwayalarm.data.PlanLeg.Subway -> "🚇${it.from}→${it.to}"
                        }
                    },
                    fontSize = 15.sp, fontWeight = FontWeight.Bold,
                )
                ask.note?.let { Text(it, fontSize = 13.sp, color = AppColors.TextSecondary) }
                OutlinedTextField(
                    value = name, onValueChange = { name = it.take(20) },
                    label = { Text("이름 (예: 퇴근, 집에 가는 길)") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    if (ask.fromEditing) "저장하면 내 경로도 이 역순 경로로 바뀌어요. 약속 시각은 저장한 뒤 정하면 돼요."
                    else "저장 목록에 새 경로로 추가돼요. 약속 시각은 불러와서 정하면 돼요.",
                    fontSize = 12.sp, color = AppColors.TextSecondary,
                )
            }
        },
        confirmButton = { TextButton(onClick = { onSave(name) }) { Text("저장") } },
        dismissButton = {
            Row {
                if (ask.fromEditing) TextButton(onClick = onSkip) { Text("뒤집기만") }
                TextButton(onClick = onDismiss) { Text("취소") }
            }
        },
    )
}


/**
 * [✓ 적용하고 저장]: 이름을 받아 저장. 불러온 저장 경로가 있으면 '덮어쓰기'와 '새 경로로 따로 저장' 중 고름.
 * ⇅로 뒤집은 경로는 기본이 '새 경로로'(기존 경로가 지워지지 않게).
 */
@Composable
fun ApplySaveDialog(
    savedTitle: String?,
    savedName: String,
    isReverse: Boolean,
    onSave: (overwrite: Boolean, name: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var overwrite by remember { mutableStateOf(savedTitle != null && !isReverse) }
    val newDefault = if (isReverse && savedName.isNotBlank()) "${savedName.trim()} (돌아오는 길)".take(20) else ""
    var name by remember { mutableStateOf(if (overwrite) savedName else newDefault) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("경로 저장") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (savedTitle != null) {
                    ChoiceRow(!overwrite, "새 경로로 따로 저장", "'$savedTitle'은 그대로 두고 하나 더 만들어요") {
                        if (overwrite) { overwrite = false; if (name == savedName) name = newDefault }
                    }
                    ChoiceRow(overwrite, "'$savedTitle'에 덮어쓰기", "저장해 둔 경로를 이 경로로 바꿔요") {
                        if (!overwrite) { overwrite = true; if (name.isBlank() || name == newDefault) name = savedName }
                    }
                }
                OutlinedTextField(
                    value = name, onValueChange = { name = it.take(20) },
                    label = { Text(if (isReverse) "이름 (예: 퇴근, 집에 가는 길)" else "이름 (예: 출근, 퇴근)") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
                Text("저장하면 내 경로에 적용하고 첫 탑승·나서야 할 시각·기상 시각과 알람을 다시 계산해요.", fontSize = 12.sp, color = AppColors.TextSecondary)
            }
        },
        confirmButton = { TextButton(onClick = { onSave(overwrite, name) }) { Text("저장") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("취소") } },
    )
}

@Composable
private fun ChoiceRow(selected: Boolean, title: String, detail: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.material3.RadioButton(selected = selected, onClick = onClick)
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Bold)
            Text(detail, fontSize = 12.sp, color = AppColors.TextSecondary)
        }
    }
}
