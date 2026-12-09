package com.daitday.subwayalarm.tracking

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionRequest
import com.google.android.gms.location.ActivityTransitionResult
import com.google.android.gms.location.DetectedActivity
import kotlin.math.sqrt

/** 센서가 알아낸 일 */
interface MotionListener {
    /** 걷기 → 차량: 탈 것에 탔다 */
    fun onVehicleEnter()
    /** 지하철이 달리다 멈췄다 (역 정차로 보임) */
    fun onTrainStop()
    /** 기압이 올라감: 지하(역)로 내려갔다 */
    fun onDescend()
}

/** 활동 인식 결과를 서비스로 넘겨주는 통로 (같은 앱 프로세스 안) */
object MotionBus {
    @Volatile var listener: MotionListener? = null
}

/**
 * 버튼 없이 탑승·진행을 알아내는 센서 모음.
 * ① 활동 인식(Google): 걷기/정지 → 차량 전환 = 탑승
 * ② 가속도(시험 기능): 달림 → 정차 패턴 = 역 정차 1회
 * ③ 기압: 몇 분 사이 기압이 0.6hPa 이상 오르면(약 5m 이상 내려감) = 지하 역 진입
 */
class MotionSensors(private val context: Context, private val listener: MotionListener) : SensorEventListener {

    private val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private var transitionPi: PendingIntent? = null
    private var accelOn = false

    fun start() {
        MotionBus.listener = listener
        startActivityTransitions()
        sm.getDefaultSensor(Sensor.TYPE_PRESSURE)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
    }

    fun stop() {
        MotionBus.listener = null
        stopActivityTransitions()
        sm.unregisterListener(this)
        accelOn = false
    }

    /** 가속도 정차 세기는 지하철 탑승 중 GPS가 끊겼을 때만 켬 (배터리 절약) */
    fun setTrainStopDetection(on: Boolean) {
        if (on == accelOn) return
        accelOn = on
        val sensor = sm.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION) ?: sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (on && sensor != null) {
            resetTrainState()
            sm.registerListener(this, sensor, SensorManager.SENSOR_DELAY_UI)
        } else if (sensor != null) {
            sm.unregisterListener(this, sensor)
        }
    }

    // ---------------- ① 활동 인식 ----------------

    private fun hasActivityPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    private fun startActivityTransitions() {
        if (!hasActivityPermission()) return
        val transitions = listOf(
            DetectedActivity.IN_VEHICLE to ActivityTransition.ACTIVITY_TRANSITION_ENTER,
            DetectedActivity.IN_VEHICLE to ActivityTransition.ACTIVITY_TRANSITION_EXIT,
            DetectedActivity.WALKING to ActivityTransition.ACTIVITY_TRANSITION_ENTER,
            DetectedActivity.STILL to ActivityTransition.ACTIVITY_TRANSITION_ENTER,
        ).map { (type, t) -> ActivityTransition.Builder().setActivityType(type).setActivityTransition(t).build() }
        // 시스템이 결과를 채워 넣어야 해서 MUTABLE 이어야 함
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
        val pi = PendingIntent.getBroadcast(context, 8100, Intent(context, ActivityTransitionReceiver::class.java), flags)
        transitionPi = pi
        try {
            ActivityRecognition.getClient(context).requestActivityTransitionUpdates(ActivityTransitionRequest(transitions), pi)
        } catch (_: SecurityException) {
        } catch (_: Exception) {
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopActivityTransitions() {
        val pi = transitionPi ?: return
        try { ActivityRecognition.getClient(context).removeActivityTransitionUpdates(pi) } catch (_: Exception) {}
        pi.cancel()
        transitionPi = null
    }

    // ---------------- ② 가속도: 정차 세기 ----------------

    private var gravity = FloatArray(3)
    private var rms = 0.0           // 흔들림 세기(이동 평균)
    private var moving = false
    private var movingSince = 0L
    private var quietSince = 0L
    private var lastStopAt = 0L

    private fun resetTrainState() {
        rms = 0.0; moving = false; movingSince = 0L; quietSince = 0L
    }

    private fun onAccel(e: SensorEvent) {
        val now = SystemClock.elapsedRealtime()
        val (x, y, z) = if (e.sensor.type == Sensor.TYPE_LINEAR_ACCELERATION) {
            Triple(e.values[0], e.values[1], e.values[2])
        } else {
            // 중력 성분을 걸러 선형 가속도만 남김
            for (i in 0..2) gravity[i] = 0.9f * gravity[i] + 0.1f * e.values[i]
            Triple(e.values[0] - gravity[0], e.values[1] - gravity[1], e.values[2] - gravity[2])
        }
        val mag = sqrt((x * x + y * y + z * z).toDouble())
        rms = 0.97 * rms + 0.03 * mag   // 약 2초 이동 평균
        if (!moving) {
            if (rms > MOVE_THRESHOLD) {
                if (movingSince == 0L) movingSince = now
                if (now - movingSince > MOVE_CONFIRM_MS) { moving = true; quietSince = 0L }
            } else movingSince = 0L
        } else {
            if (rms < STOP_THRESHOLD) {
                if (quietSince == 0L) quietSince = now
                // 충분히 달린 뒤(역 사이 최소 시간) 조용해지면 정차 1회
                if (now - quietSince > STOP_CONFIRM_MS && now - movingSince > MIN_RUN_MS && now - lastStopAt > MIN_RUN_MS) {
                    moving = false; movingSince = 0L; lastStopAt = now
                    listener.onTrainStop()
                }
            } else quietSince = 0L
        }
    }

    // ---------------- ③ 기압: 지하 진입 ----------------

    private val pressures = ArrayDeque<Pair<Long, Float>>()
    private var pressureEma = 0f
    private var lastDescendAt = 0L

    private fun onPressure(e: SensorEvent) {
        val now = SystemClock.elapsedRealtime()
        val p = e.values[0]
        pressureEma = if (pressureEma == 0f) p else 0.8f * pressureEma + 0.2f * p
        pressures.addLast(now to pressureEma)
        while (pressures.isNotEmpty() && now - pressures.first().first > PRESSURE_WINDOW_MS) pressures.removeFirst()
        val min = pressures.minOf { it.second }
        if (pressureEma - min >= DESCEND_HPA && now - lastDescendAt > DESCEND_DEBOUNCE_MS) {
            lastDescendAt = now
            pressures.clear()
            listener.onDescend()
        }
    }

    override fun onSensorChanged(e: SensorEvent) {
        when (e.sensor.type) {
            Sensor.TYPE_PRESSURE -> onPressure(e)
            Sensor.TYPE_LINEAR_ACCELERATION, Sensor.TYPE_ACCELEROMETER -> if (accelOn) onAccel(e)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    companion object {
        // 가속도(시험값, 실제 탑승으로 조정 필요)
        const val MOVE_THRESHOLD = 0.18
        const val STOP_THRESHOLD = 0.07
        const val MOVE_CONFIRM_MS = 15_000L
        const val STOP_CONFIRM_MS = 8_000L
        const val MIN_RUN_MS = 50_000L
        // 기압
        const val DESCEND_HPA = 0.6f
        const val PRESSURE_WINDOW_MS = 180_000L
        const val DESCEND_DEBOUNCE_MS = 300_000L
    }
}

/** 활동 인식 결과 수신 */
class ActivityTransitionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!ActivityTransitionResult.hasResult(intent)) return
        val result = ActivityTransitionResult.extractResult(intent) ?: return
        for (ev in result.transitionEvents) {
            if (ev.activityType == DetectedActivity.IN_VEHICLE && ev.transitionType == ActivityTransition.ACTIVITY_TRANSITION_ENTER) {
                MotionBus.listener?.onVehicleEnter()
            }
        }
    }
}
