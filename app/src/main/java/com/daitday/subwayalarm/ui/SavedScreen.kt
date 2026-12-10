package com.daitday.subwayalarm.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.daitday.subwayalarm.data.Favorite
import com.daitday.subwayalarm.data.PlanLeg
import java.time.Instant
import java.time.ZoneId

/**
 * 저장 목록: ⭐ 즐겨찾기 / 📁 저장한 경로 / 🕘 최근 검색(지하철)
 * 눌러서 불러오기, ▶ 바로 추적, ☆ 즐겨찾기 토글, ✎ 이름·알림 편집, 🗑 삭제
 */
@Composable
fun SavedScreen(
    vm: AppViewModel,
    onBack: () -> Unit,
    onStart: (Favorite) -> Unit,
    onEdit: (Favorite) -> Unit,
) {
    var tab by rememberSaveable { mutableIntStateOf(if (vm.starredFavorites.isNotEmpty()) 0 else 1) }
    var confirmDelete by remember { mutableStateOf<Favorite?>(null) }
    var confirmClearRecent by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "뒤로") }
            Text("저장 목록", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
        TabRow(selectedTabIndex = tab, containerColor = AppColors.Background, contentColor = AppColors.TextPrimary) {
            Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("⭐ 즐겨찾기 ${vm.starredFavorites.size}") })
            Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("📁 저장 ${vm.favorites.size}") })
            Tab(selected = tab == 2, onClick = { tab = 2 }, text = { Text("🕘 최근") })
        }

        when (tab) {
            0, 1 -> {
                val list = (if (tab == 0) vm.starredFavorites else vm.favorites).sortedByDescending { it.savedAt }
                if (list.isEmpty()) {
                    EmptyText(
                        if (tab == 0) "즐겨찾기가 없어요.\n내 경로에서 ☆를 누르거나, 저장 탭에서 ☆를 눌러 추가하세요."
                        else "저장한 경로가 없어요.\n내 경로에서 💾 저장을 눌러 지금 계획을 저장하세요.",
                    )
                }
                LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 12.dp)) {
                    items(list, key = { it.id }) { fav ->
                        SavedRow(
                            fav = fav,
                            hasAlarm = vm.alarms.any { it.enabled && it.favoriteId == fav.id },
                            enabled = !vm.tracking.value.active,
                            onLoad = { vm.applyFavorite(fav); onBack() },
                            onStart = { onStart(fav) },
                            onToggleStar = { vm.toggleStar(fav) },
                            onEdit = { onEdit(fav) },
                            onReverse = { vm.requestReverse(fav, fromEditing = false) },
                            onDelete = { confirmDelete = fav },
                        )
                    }
                }
            }
            else -> {
                if (vm.recent.isEmpty()) EmptyText("최근 검색한 지하철 구간이 없어요.")
                LazyColumn(Modifier.padding(top = 8.dp)) {
                    items(vm.recent, key = { it.first + ">" + it.second }) { pair ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { vm.applyRecent(pair); onBack() }
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("🚇", fontSize = 18.sp, modifier = Modifier.width(32.dp))
                            Text("${pair.first} → ${pair.second}", fontSize = 17.sp, modifier = Modifier.weight(1f))
                            IconButton(onClick = { vm.removeRecent(pair) }) {
                                Icon(Icons.Default.Delete, "삭제", tint = AppColors.TextSecondary)
                            }
                        }
                    }
                    if (vm.recent.isNotEmpty()) item {
                        TextButton(onClick = { confirmClearRecent = true }) { Text("최근 검색 모두 지우기", color = Color(0xFFFF8A80)) }
                    }
                }
            }
        }
    }

    confirmDelete?.let { fav ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("삭제할까요?") },
            text = { Text("'${fav.title}'을(를) 목록에서 지워요. 이 경로의 매일 알림도 함께 꺼져요.") },
            confirmButton = {
                TextButton(onClick = { vm.deleteFavorite(fav.id); confirmDelete = null }) { Text("삭제", color = Color(0xFFFF8A80)) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("취소") } },
        )
    }
    if (confirmClearRecent) {
        AlertDialog(
            onDismissRequest = { confirmClearRecent = false },
            title = { Text("최근 검색을 모두 지울까요?") },
            confirmButton = { TextButton(onClick = { vm.clearRecent(); confirmClearRecent = false }) { Text("지우기", color = Color(0xFFFF8A80)) } },
            dismissButton = { TextButton(onClick = { confirmClearRecent = false }) { Text("취소") } },
        )
    }
}

@Composable
private fun EmptyText(text: String) {
    Text(text, color = AppColors.TextSecondary, fontSize = 15.sp, modifier = Modifier.padding(vertical = 32.dp, horizontal = 8.dp))
}

@Composable
private fun SavedRow(
    fav: Favorite,
    hasAlarm: Boolean,
    enabled: Boolean,
    onLoad: () -> Unit,
    onStart: () -> Unit,
    onToggleStar: () -> Unit,
    onEdit: () -> Unit,
    onReverse: () -> Unit,
    onDelete: () -> Unit,
) {
    val plan = fav.effectivePlan()
    Column(
        Modifier
            .fillMaxWidth()
            .background(AppColors.Card, RoundedCornerShape(20.dp))
            .clickable(enabled = enabled, onClick = onLoad)
            .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onToggleStar, modifier = Modifier.size(32.dp)) {
                Icon(
                    if (fav.starred) Icons.Default.Star else Icons.Default.StarBorder,
                    if (fav.starred) "즐겨찾기 해제" else "즐겨찾기",
                    tint = if (fav.starred) Color(0xFFFFC947) else AppColors.TextSecondary,
                )
            }
            Spacer(Modifier.width(6.dp))
            Column(Modifier.weight(1f)) {
                Text(fav.title, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                // 구간 아이콘 줄: 🚶 → 🚌 470 → 🚇 대림→잠실
                Text(
                    plan.legs.joinToString(" → ") {
                        when (it) {
                            is PlanLeg.Walk -> "🚶${it.minutes}분"
                            is PlanLeg.Bus -> "🚌${it.leg.routeName}"
                            is PlanLeg.Subway -> "🚇${it.from}→${it.to}"
                        }
                    },
                    fontSize = 13.sp, color = AppColors.TextSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                val meta = listOfNotNull(
                    if (hasAlarm) "⏰ 알람 있음" else null,
                    fav.targetMinute?.let { "📍 약속 %02d:%02d".format(it / 60, it % 60) },
                    "저장 " + Instant.ofEpochMilli(fav.savedAt).atZone(ZoneId.systemDefault()).toLocalDate().let { "${it.monthValue}/${it.dayOfMonth}" },
                ).joinToString(" · ")
                Text(meta, fontSize = 12.sp, color = AppColors.TextSecondary)
            }
            FilledIconButton(
                onClick = onStart, enabled = enabled,
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = AppColors.Accent),
            ) { Icon(Icons.Default.PlayArrow, "바로 추적 시작", tint = Color.White) }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onReverse) {
                Text("↩ 역순 저장", fontSize = 13.sp, color = AppColors.TextSecondary)
            }
            TextButton(onClick = onEdit) {
                Icon(Icons.Default.Edit, null, Modifier.size(16.dp), tint = AppColors.TextSecondary)
                Spacer(Modifier.width(4.dp))
                Text("이름", fontSize = 13.sp, color = AppColors.TextSecondary)
            }
            TextButton(onClick = onDelete) {
                Icon(Icons.Default.Delete, null, Modifier.size(16.dp), tint = Color(0xFFFF8A80))
                Spacer(Modifier.width(4.dp))
                Text("삭제", fontSize = 13.sp, color = Color(0xFFFF8A80))
            }
        }
    }
}
