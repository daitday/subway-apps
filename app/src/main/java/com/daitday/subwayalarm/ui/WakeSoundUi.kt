package com.daitday.subwayalarm.ui

import android.app.Activity
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.IntentCompat
import com.daitday.subwayalarm.tracking.WakeSound

/** 기상벨 고르기: 앱 기본 벨소리 / 휴대폰 알람음 / 내 음악 파일(mp3 등). ▶로 미리 듣기 */
@Composable
fun WakeSoundDialog(currentKey: String, currentName: String, onSave: (String, String) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var key by remember { mutableStateOf(currentKey) }
    var name by remember { mutableStateOf(currentName) }
    var playing by remember { mutableStateOf<String?>(null) }

    fun preview(k: String) {
        if (playing == k) { WakeSound.stop(); playing = null; return }
        playing = if (WakeSound.play(context, k, loop = false, rampUp = false)) k else null
    }

    DisposableEffect(Unit) { onDispose { WakeSound.stop() } }

    // 내 파일 고르기: 계속 읽을 수 있게 권한을 영구로 받아둠
    val fileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        val display = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: "내 파일"
        key = uri.toString(); name = display.substringBeforeLast('.')
        preview(key)
    }
    // 휴대폰에 들어 있는 알람음 고르기
    val ringtoneLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val uri = res.data?.let { IntentCompat.getParcelableExtra(it, RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java) }
            ?: return@rememberLauncherForActivityResult
        key = uri.toString()
        name = runCatching { RingtoneManager.getRingtone(context, uri)?.getTitle(context) }.getOrNull() ?: "휴대폰 알람음"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("⏰ 기상벨") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("앱 기본 벨소리", fontSize = 13.sp, color = AppColors.TextSecondary)
                WakeSound.builtins.forEach { b ->
                    SoundRow(b.name, selected = key == b.key, playing = playing == b.key, onSelect = { key = b.key; name = "" }, onPreview = { preview(b.key) })
                }
                val custom = WakeSound.builtins.none { it.key == key }
                if (custom) {
                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    Text("직접 고른 소리", fontSize = 13.sp, color = AppColors.TextSecondary)
                    SoundRow(
                        WakeSound.displayName(context, key, name), selected = true, playing = playing == key,
                        onSelect = {}, onPreview = { preview(key) },
                    )
                }
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                OutlinedButton(onClick = {
                    WakeSound.stop(); playing = null
                    ringtoneLauncher.launch(
                        Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
                            .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM)
                            .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
                            .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                            .putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, "기상벨로 쓸 알람음")
                    )
                }, modifier = Modifier.fillMaxWidth()) { Text("📱 휴대폰 알람음에서 고르기") }
                OutlinedButton(onClick = {
                    WakeSound.stop(); playing = null
                    fileLauncher.launch(arrayOf("audio/*"))
                }, modifier = Modifier.fillMaxWidth()) { Text("📁 내 음악 파일(mp3 등) 찾아보기") }
                Text(
                    "기상벨은 알람 음량으로, 작게 시작해 20초에 걸쳐 커져요. 파일을 옮기거나 지우면 기본 벨소리로 울려요.",
                    fontSize = 12.sp, color = AppColors.TextSecondary,
                )
            }
        },
        confirmButton = { TextButton(onClick = { WakeSound.stop(); onSave(key, name) }) { Text("확인") } },
        dismissButton = { TextButton(onClick = { WakeSound.stop(); onDismiss() }) { Text("취소") } },
    )
}

@Composable
private fun SoundRow(title: String, selected: Boolean, playing: Boolean, onSelect: () -> Unit, onPreview: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onSelect), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = onSelect)
        Text(title, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        IconButton(onClick = onPreview) {
            Icon(if (playing) Icons.Default.Stop else Icons.Default.PlayArrow, if (playing) "정지" else "미리 듣기", tint = AppColors.Lavender)
        }
    }
}
