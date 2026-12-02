package app.nlg.feature.viewfinder

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Motion of the phone from the gyroscope: mean rotation rate (HDR, docs/16 §4.2), last pan (light tracking,
 * docs/12 §9) and rest on the tripod (long exposure, docs/25). Clear motion is reported to [onMove] as a user action.
 * The gyroscope listener runs on the main thread (registered without a handler).
 */
internal class MotionTracker(private val sensors: SensorManager?, private val onMove: (nowMs: Long) -> Unit) {
    /** Mean rotation rate of the device in rad/s. */
    @Volatile var motion = 0.0
        private set

    /** Last clearly turned (pan), elapsedRealtime; the light follows only when the phone is calm again. */
    @Volatile var lastPanMs = 0L
        private set

    /** Phone rests calmly (tripod): for over 1 s hardly any rotation; then without alignment and with long times. */
    var steady by mutableStateOf(false)
        private set
    private var steadySince = 0L

    private val gyro = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            val r = kotlin.math.sqrt((e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2]).toDouble())
            motion = 0.9 * motion + 0.1 * r
            if (r > PAN_RAD_S) lastPanMs = SystemClock.elapsedRealtime()  // pan: do not track the light
            if (r > MOVE_RAD_S) onMove(SystemClock.elapsedRealtime())
        }
        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }

    /** Gyroscope on (as long as the camera runs). */
    fun start() {
        sensors?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let {
            sensors.registerListener(gyro, it, SensorManager.SENSOR_DELAY_UI)
        }
    }

    fun stop() {
        sensors?.unregisterListener(gyro)
    }

    /** Re-evaluate rest (beat of the viewfinder). */
    fun updateSteady(now: Long) {
        if (motion > STEADY_RAD_S) steadySince = 0L else if (steadySince == 0L) steadySince = now
        val s = steadySince != 0L && now - steadySince > STEADY_MS
        if (s != steady) steady = s
    }

    private companion object {
        /** Rotation rate from which a pan counts (≈ 17 °/s); the rest after it is in [LightFollow.PAN_SETTLE_MS]. */
        const val PAN_RAD_S = 0.3
        const val MOVE_RAD_S = 0.15
        const val STEADY_RAD_S = 0.02
        const val STEADY_MS = 1_000L
    }
}
