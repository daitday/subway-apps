package com.daitday.subwayalarm.ui

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.daitday.subwayalarm.tracking.AlarmPlayer
import com.daitday.subwayalarm.tracking.DepartureAlarm
import com.daitday.subwayalarm.tracking.TrackingState
import kotlinx.coroutines.delay
import java.time.LocalTime

/** 잠금 화면 위에 뜨는 전체 화면 알람 */
class AlarmRingActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val alarmId = intent.getLongExtra(EXTRA_ALARM_ID, -1)
        val stage = intent.getIntExtra(EXTRA_STAGE, DepartureAlarm.STAGE_WAKE)
        val leaveAt = intent.getLongExtra(EXTRA_LEAVE_AT, 0)
        val title = intent.getStringExtra(EXTRA_TITLE) ?: "알람"
        val text = intent.getStringExtra(EXTRA_TEXT) ?: ""
        val isWake = stage == DepartureAlarm.STAGE_WAKE
        val snoozeCount = intent.getIntExtra(DepartureAlarm.EXTRA_SNOOZE, 0)

        // 뒤로 가기로 닫아도 '다시 알림' (끄려면 [일어났어요])
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isWake) DepartureAlarm.snooze(this@AlarmRingActivity, alarmId, leaveAt, snoozeCount) else AlarmPlayer.stop(this@AlarmRingActivity)
                finish()
            }
        })
        setContent {
            SubwayTheme {
                val tracking by TrackingState.state.collectAsStateWithLifecycle()
                // 다른 곳(알림 버튼 등)에서 알람을 끄면 이 화면도 닫힘
                var started by remember { mutableStateOf(false) }
                LaunchedEffect(tracking.alarmRinging) {
                    if (tracking.alarmRinging) started = true
                    else if (started) finish()
                }
                var now by remember { mutableStateOf(LocalTime.now()) }
                LaunchedEffect(Unit) { while (true) { now = LocalTime.now(); delay(1_000) } }

                Surface(Modifier.fillMaxSize(), color = AppColors.Background, contentColor = AppColors.TextPrimary) {
                    Column(
                        Modifier.fillMaxSize().safeDrawingPadding().padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text("%02d:%02d".format(now.hour, now.minute), fontSize = 84.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(12.dp))
                        Text(title, fontSize = 28.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                        Spacer(Modifier.height(8.dp))
                        Text(text, fontSize = 17.sp, color = AppColors.TextSecondary, textAlign = TextAlign.Center)
                        Spacer(Modifier.height(48.dp))
                        if (isWake) {
                            BigAction("☀️ 일어났어요", AppColors.Accent) {
                                // 완전히 끄기: 다시 알림 취소 + 일어난 시각 기록(아침 준비 학습)
                                DepartureAlarm.woke(this@AlarmRingActivity, alarmId); finish()
                            }
                            Spacer(Modifier.height(14.dp))
                            // 다시 알림: 소리 멈춤 → 비서가 상황 설명 → 정한 간격 뒤 같은 벨로 다시
                            val alarm = remember { com.daitday.subwayalarm.data.Prefs(this@AlarmRingActivity).alarms.firstOrNull { it.id == alarmId } }
                            val gap = alarm?.snoozeMin ?: DepartureAlarm.SNOOZE_MIN
                            val max = alarm?.snoozeMax ?: 1
                            val canSnooze = alarmId == DepartureAlarm.TEST_ALARM_ID ||
                                (snoozeCount < max && System.currentTimeMillis() + gap * 60_000L < leaveAt)
                            if (canSnooze) {
                                OutlinedAction("😴 ${gap}분 뒤 다시" + if (alarmId != DepartureAlarm.TEST_ALARM_ID) " (남은 ${max - snoozeCount}번)" else "") {
                                    DepartureAlarm.snooze(this@AlarmRingActivity, alarmId, leaveAt, snoozeCount); finish()
                                }
                                val later = remember(now.minute) { com.daitday.subwayalarm.tracking.Oversleep.forAlarm(this@AlarmRingActivity, alarmId, leaveAt, gap) }
                                later?.let {
                                    Spacer(Modifier.height(10.dp))
                                    Text("${gap}분 더 자면: ${if (it.ok) "아직 계획대로 준비할 수 있어요" else it.text}", fontSize = 14.sp,
                                        color = if (it.ok) AppColors.TextSecondary else Color(0xFFFFB74D), textAlign = TextAlign.Center)
                                }
                            } else {
                                Text(if (snoozeCount >= max) "다시 알림을 다 썼어요. 지금 일어나세요!" else "더 자면 늦어요. 지금 일어나세요!",
                                    fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Color(0xFFFF8A80))
                            }
                        } else {
                                Text("더 자면 늦어요. 지금 일어나세요!", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Color(0xFFFF8A80))
                            }
                        } else {
                            BigAction("🚶 지금 나서요 (추적 시작)", AppColors.Accent) {
                                AlarmPlayer.stop(this@AlarmRingActivity)
                                if (alarmId == DepartureAlarm.TEST_ALARM_ID) { finish(); return@BigAction }
                                startActivity(
                                    Intent(this@AlarmRingActivity, MainActivity::class.java)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                        .putExtra(DepartureAlarm.EXTRA_START_PLAN, true)
                                        .putExtra(DepartureAlarm.EXTRA_ALARM_ID, alarmId)
                                )
                                finish()
                            }
                            Spacer(Modifier.height(14.dp))
                            OutlinedAction("오늘은 안 나서요") { AlarmPlayer.stop(this@AlarmRingActivity); finish() }
                        }
                    }
                }
            }
        }
    }

    @androidx.compose.runtime.Composable
    private fun BigAction(text: String, color: Color, onClick: () -> Unit) {
        Button(
            onClick = onClick, modifier = Modifier.fillMaxWidth().height(76.dp), shape = RoundedCornerShape(26.dp),
            colors = ButtonDefaults.buttonColors(containerColor = color, contentColor = Color.White),
        ) { Text(text, fontSize = 24.sp, fontWeight = FontWeight.Bold) }
    }

    @androidx.compose.runtime.Composable
    private fun OutlinedAction(text: String, onClick: () -> Unit) {
        OutlinedButton(onClick = onClick, modifier = Modifier.fillMaxWidth().height(64.dp), shape = RoundedCornerShape(22.dp)) {
            Text(text, fontSize = 20.sp, color = AppColors.TextPrimary)
        }
    }

    companion object {
        private const val EXTRA_ALARM_ID = "alarmId"
        private const val EXTRA_STAGE = "stage"
        private const val EXTRA_LEAVE_AT = "leaveAt"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_TEXT = "text"

        fun intent(context: Context, alarmId: Long, stage: Int, leaveAt: Long, title: String, text: String, snoozeCount: Int = 0): Intent =
            Intent(context, AlarmRingActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
                .putExtra(EXTRA_ALARM_ID, alarmId).putExtra(EXTRA_STAGE, stage).putExtra(EXTRA_LEAVE_AT, leaveAt)
                .putExtra(EXTRA_TITLE, title).putExtra(EXTRA_TEXT, text)
                .putExtra(DepartureAlarm.EXTRA_SNOOZE, snoozeCount)
    }
}
