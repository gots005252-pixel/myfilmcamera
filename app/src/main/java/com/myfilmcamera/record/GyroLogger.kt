package com.myfilmcamera.record

import android.content.ContentValues
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.provider.MediaStore
import java.io.BufferedWriter
import java.io.File
import java.util.Locale

/**
 * 録画中のジャイロ（角速度）と加速度を記録し、Gyroflow の .gcsv（Gyroflow IMU log 1.3）として保存する。
 * Gyroflow で動画と一緒に読み込むと、手ぶれ補正（後処理）に使える。
 *
 *  - 時刻は「動画の最初のコマ」を 0 にしたマイクロ秒（tscale 0.000001）。センサーとカメラは同じ時計（起動からの時間）
 *  - ジャイロ [rad/s]、加速度 [m/s²]（ascale で g に直す）。軸は Android の端末の軸のまま（orientation XYZ）
 *  - 保存先は Documents/MyFilmCamera（MediaStore の決まりで、動画以外は Movies に置けない）。名前は動画と同じ
 */
class GyroLogger(private val context: Context) : SensorEventListener {

    private val sm = context.getSystemService(SensorManager::class.java)
    private val thread = HandlerThread("gyro").apply { start() }
    private val tmp = File(context.cacheDir, "gyro_${System.nanoTime()}.tmp")
    private var writer: BufferedWriter? = null
    private val accel = FloatArray(3)
    private var hasAccel = false
    @Volatile private var count = 0

    /** ジャイロがある端末か */
    val available: Boolean get() = sm?.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null

    fun start() {
        val s = sm ?: return
        val gyro = s.getDefaultSensor(Sensor.TYPE_GYROSCOPE) ?: return
        writer = tmp.bufferedWriter()
        val h = Handler(thread.looper)
        // できるだけ速く（端末の上限まで）。加速度は水平の基準用
        s.registerListener(this, gyro, SensorManager.SENSOR_DELAY_FASTEST, h)
        s.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { s.registerListener(this, it, SensorManager.SENSOR_DELAY_FASTEST, h) }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onSensorChanged(e: SensorEvent) {
        when (e.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> { accel[0] = e.values[0]; accel[1] = e.values[1]; accel[2] = e.values[2]; hasAccel = true }
            Sensor.TYPE_GYROSCOPE -> {
                val w = writer ?: return
                // 時刻はいったん生の値（ns）で書き、保存のときに動画の最初のコマを 0 に直す
                w.write(e.timestamp.toString()); w.write(",")
                w.write(f(e.values[0])); w.write(","); w.write(f(e.values[1])); w.write(","); w.write(f(e.values[2]))
                w.write(","); w.write(f(accel[0])); w.write(","); w.write(f(accel[1])); w.write(","); w.write(f(accel[2]))
                w.write("\n")
                count++
            }
        }
    }

    /**
     * 記録を止め、.gcsv を保存する。
     * @param firstFrameNs 動画の最初のコマの時刻（カメラのタイムスタンプ [ns]）。0 ならセンサーの最初の値を 0 にする
     * @param readoutMs 1コマを読み出す時間（ローリングシャッター）[ms]。不明なら null
     * @param videoName 対になる動画のファイル名（例 MFC_20261023_123456.mp4）。null = 録画に失敗したので保存しない
     */
    fun stopAndSave(firstFrameNs: Long, readoutMs: Float?, videoName: String?): Uri? {
        runCatching { sm?.unregisterListener(this) }
        thread.quitSafely()
        runCatching { thread.join(500) }
        val w = writer ?: return null
        writer = null
        runCatching { w.close() }
        if (count == 0 || videoName == null) { tmp.delete(); return null }
        val base = videoName.substringBeforeLast('.')
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "$base.gcsv")
            put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
            put(MediaStore.MediaColumns.RELATIVE_PATH, com.myfilmcamera.save.MediaFiles.DOC_DIR)
        }
        return try {
            val uri = resolver.insert(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values) ?: return null
            resolver.openOutputStream(uri)?.bufferedWriter()?.use { out ->
                out.write("GYROFLOW IMU LOG\n")
                out.write("version,1.3\n")
                out.write("id,myfilmcamera\n")
                out.write("orientation,XYZ\n")
                out.write("note,Android device axes (x right, y up, z out of screen)\n")
                out.write("vendor,MyFilmCamera\n")
                out.write("timestamp,${System.currentTimeMillis() / 1000}\n")
                out.write("videofilename,$videoName\n")
                out.write("lens_info,${Build.MODEL}\n")
                readoutMs?.let { out.write(String.format(Locale.US, "frame_readout_time,%.3f\n", it)) }
                out.write("frame_readout_direction,0\n")
                out.write("tscale,0.000001\n")
                out.write("gscale,1\n")
                out.write("ascale,${1.0 / SensorManager.GRAVITY_EARTH}\n")
                out.write("t,gx,gy,gz,ax,ay,az\n")
                var t0 = firstFrameNs
                tmp.bufferedReader().useLines { lines ->
                    for (line in lines) {
                        val i = line.indexOf(',')
                        if (i <= 0) continue
                        val ts = line.substring(0, i).toLongOrNull() ?: continue
                        if (t0 == 0L) t0 = ts
                        val us = (ts - t0) / 1000
                        out.write(us.toString()); out.write(line, i, line.length - i); out.write("\n")
                    }
                }
            }
            uri
        } catch (e: Exception) {
            null
        } finally {
            tmp.delete()
        }
    }

    private fun f(v: Float) = String.format(Locale.US, "%.6f", v)
}
