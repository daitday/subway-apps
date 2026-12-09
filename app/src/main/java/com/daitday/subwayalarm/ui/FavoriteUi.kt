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
    onSave: (Favorite) -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var name by remember { mutableStateOf(initial.name) }
    var starred by remember { mutableStateOf(initial.starred) }
    var reminder by remember { mutableStateOf(initial.reminder) }
    var days by remember { mutableIntStateOf(initial.days) }
    var hour by remember { mutableIntStateOf(initial.hour) }
    var minute by remember { mutableIntStateOf(initial.minute) }
    var pickingTime by remember { mutableStateOf(false) }

    if (pickingTime) {
        val state = rememberTimePickerState(initialHour = hour, initialMinute = minute, is24Hour = false)
        AlertDialog(
            onDismissRequest = { pickingTime = false },
            title = { Text("알림 시각") },
            text = { TimePicker(state = state) },
            confirmButton = {
                TextButton(onClick = { hour = state.hour; minute = state.minute; pickingTime = false }) { Text("확인") }
            },
            dismissButton = { TextButton(onClick = { pickingTime = false }) { Text("취소") } },
        )
        return
    }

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
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Alarm, null, Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("매일 같은 시간에 알림", Modifier.weight(1f))
                    Switch(checked = reminder, onCheckedChange = { reminder = it })
                }
                if (reminder) {
                    OutlinedButton(onClick = { pickingTime = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            (if (hour < 12) "오전 " else "오후 ") + "%d:%02d".format(if (hour % 12 == 0) 12 else hour % 12, minute),
                            fontSize = 20.sp,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        Favorite.DAY_LABELS.forEachIndexed { i, label ->
                            val bit = 1 shl i
                            FilterChip(
                                selected = days and bit != 0,
                                onClick = { days = days xor bit },
                                label = { Text(label, fontSize = 13.sp) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    Text(
                        "알림을 누르면 앱이 열리면서 바로 추적을 시작해요.",
                        color = AppColors.TextSecondary, fontSize = 13.sp,
                    )
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !ReminderScheduler.canExact(context)) {
                        TextButton(onClick = {
                            context.startActivity(
                                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}"))
                            )
                        }) { Text("정확한 시각에 알리려면 '알람 및 리마인더' 허용하기") }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(initial.copy(name = name.trim(), reminder = reminder && days != 0, hour = hour, minute = minute, days = days, starred = starred))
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
