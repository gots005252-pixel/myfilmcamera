package com.myfilmcamera.render

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * 端末の向きが変わる速さ [rad/s]（ジャイロ、約 80 ms でならす）。意図して振っているかを見分けるのに使う。
 * 振りの間は時間方向の NR の平均を減らす（TemporalWeight.minA）。手の揺れ（毎秒 1〜2° 程度）は光学式手ぶれ補正で
 * 像に残らないので、それより十分速い回転だけを振りとみなす。光軸まわりの回転は画面の端で効く分を半分とみなす
 */
class GyroRate(context: Context, private val onRate: (Float) -> Unit) : SensorEventListener {
    private val sm = context.getSystemService(SensorManager::class.java)
    private var lastTs = 0L
    private var smooth = 0f

    fun start() {
        val g = sm?.getDefaultSensor(Sensor.TYPE_GYROSCOPE) ?: return
        sm.registerListener(this, g, SensorManager.SENSOR_DELAY_GAME)
    }

    fun stop() {
        sm?.unregisterListener(this)
        lastTs = 0L
        smooth = 0f
        onRate(0f)
    }

    override fun onSensorChanged(e: SensorEvent) {
        val w = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + 0.25f * e.values[2] * e.values[2])
        if (lastTs == 0L) smooth = w
        else {
            val dt = ((e.timestamp - lastTs) / 1e9f).coerceIn(0f, 0.1f)
            smooth += (w - smooth) * (1f - exp(-dt / TAU_S))
        }
        lastTs = e.timestamp
        onRate(smooth)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    companion object {
        private const val TAU_S = 0.08f
    }
}
