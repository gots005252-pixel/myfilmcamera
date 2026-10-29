package com.myfilmcamera.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Range
import android.util.Size
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.Executor
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs

/**
 * RAW の連続受け取りの検証（複数コマで欠けた色を埋める「マルチフレーム超解像」を動画に使えるかの下調べ）。
 *
 * いつものカメラを閉じ、補間前の RAW（RAW_SENSOR）を動画と同じ毎秒30コマの設定で約1秒受け取る。
 * 確かめること：
 *  - RAW を何コマ／秒で受け取れるか（本体の最短の間隔と、実際の間隔）
 *  - 1コマの取り出し（中央の切り出しの写し）にかかる時間
 *  - コマ間のずれ（ジャイロ・OIS）、1コマの中のぶれ（シャッター速度 × 角速度）
 * 保存するもの（zip）：中央の切り出しの RAW（16bit・リトルエンディアン）、コマごとの撮影結果、ジャイロ、本体の色の設定
 */
class RawProbe(private val context: Context, private val cameraId: String, private val zoom: Float) {

    class Result(val zip: File?, val summary: String)

    private val sb = StringBuilder()
    private fun line(s: String) { sb.append(s).append('\n') }
    private fun f(v: Double, d: Int = 3) = String.format(Locale.US, "%.${d}f", v)

    private class Frame(val ts: Long, val data: ByteArray, val copyMs: Double)
    private val oisCsv = StringBuilder()

    @SuppressLint("MissingPermission")
    suspend fun run(): Result {
        val manager = context.getSystemService(CameraManager::class.java)
        val ch = manager.getCameraCharacteristics(cameraId)
        line("# MyFilmCamera RAWテスト device=${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} android=${android.os.Build.VERSION.RELEASE}")
        val caps = ch.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
        val logicalRaw = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW in caps
        // RAW を出せるカメラ：論理カメラが出せなければ、標準の物理カメラ
        val phys = runCatching { ch.physicalCameraIds.toList() }.getOrDefault(emptyList())
        var rawCam: String? = null
        var rawCh = ch
        if (!logicalRaw) {
            for (id in phys) {
                val c = manager.getCameraCharacteristics(id)
                if (CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW in (c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0))) {
                    // 焦点距離が長い方（標準）を選ぶ
                    val fl = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: 0f
                    val cur = if (rawCam == null) -1f else rawCh.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: 0f
                    if (fl > cur) { rawCam = id; rawCh = c }
                }
            }
        }
        line("logical_raw=$logicalRaw physical_ids=${phys.joinToString("/")} raw_camera=${rawCam ?: "logical"}")
        val map = rawCh.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val rawSizes = map?.getOutputSizes(ImageFormat.RAW_SENSOR)?.toList().orEmpty()
        if (rawSizes.isEmpty()) {
            line("→ RAW を出せません")
            return finish(emptyList(), emptyList(), "RAW を出せない端末です")
        }
        val size = rawSizes.maxBy { it.width.toLong() * it.height }
        val minDur = runCatching { map!!.getOutputMinFrameDuration(ImageFormat.RAW_SENSOR, size) }.getOrDefault(0L)
        val stall = runCatching { map!!.getOutputStallDuration(ImageFormat.RAW_SENSOR, size) }.getOrDefault(0L)
        line("raw_sizes=${rawSizes.joinToString(" ") { "${it.width}x${it.height}" }}")
        line("raw_size=${size.width}x${size.height} min_frame_ms=${f(minDur / 1e6, 2)} (=${f(if (minDur > 0) 1e9 / minDur else 0.0, 1)}fps) stall_ms=${f(stall / 1e6, 2)}")
        line("cfa=${rawCh.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT)} white=${rawCh.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL)} black=${rawCh.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN)}")
        line("active=${rawCh.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)} pixel_array=${rawCh.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)} pre_correction=${rawCh.get(CameraCharacteristics.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE)}")
        line("focal_mm=${rawCh.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.joinToString()} sensor_mm=${rawCh.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)} orientation=${rawCh.get(CameraCharacteristics.SENSOR_ORIENTATION)}")
        line("forward_matrix1=${rawCh.get(CameraCharacteristics.SENSOR_FORWARD_MATRIX1)} color_transform1=${rawCh.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM1)} illuminant1=${rawCh.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1)}")
        line("ois_modes=${rawCh.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)?.joinToString()} ois_data=${rawCh.get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_OIS_DATA_MODES)?.joinToString()}")
        line("zoom_request=${f(zoom.toDouble(), 2)}")

        // 中央の切り出し：ズームしたときに映る範囲くらい（CFA の並びを保つため偶数にそろえる）
        val cw = (minOf(size.width, (size.width / zoom.coerceAtLeast(1f)).toInt().coerceAtLeast(512)) / 2 * 2).coerceAtMost(1024)
        val chh = (cw * 3 / 4) / 2 * 2
        val x0 = ((size.width - cw) / 2) / 2 * 2
        val y0 = ((size.height - chh) / 2) / 2 * 2
        line("crop=${cw}x$chh at $x0,$y0")

        // ジャイロ（期間中すべて）
        val gyro = ArrayList<FloatArray>()
        val gyroTs = ArrayList<Long>()
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val gThread = HandlerThread("rawgyro").apply { start() }
        val gl = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) { synchronized(gyro) { gyroTs += e.timestamp; gyro += e.values.copyOf(3) } }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let { sm.registerListener(gl, it, SensorManager.SENSOR_DELAY_FASTEST, Handler(gThread.looper)) }

        val thread = HandlerThread("raw").apply { start() }
        val handler = Handler(thread.looper)
        val exec = Executor { handler.post(it) }
        val reader = ImageReader.newInstance(size.width, size.height, ImageFormat.RAW_SENSOR, 6)
        val frames = ArrayList<Frame>()
        val results = ArrayList<TotalCaptureResult>()
        val wanted = FRAMES
        val done = CompletableDeferred<Unit>()
        var received = 0
        reader.setOnImageAvailableListener({ r ->
            val img = r.acquireNextImage() ?: return@setOnImageAvailableListener
            try {
                received++
                // 最初の数コマは露出・ピントが落ち着くまで捨てる
                if (received > SKIP && frames.size < wanted) {
                    val t0 = System.nanoTime()
                    val p = img.planes[0]
                    val buf = p.buffer
                    val rs = p.rowStride
                    val out = ByteArray(cw * chh * 2)
                    for (y in 0 until chh) {
                        buf.position((y0 + y) * rs + x0 * 2)
                        buf.get(out, y * cw * 2, cw * 2)
                    }
                    frames += Frame(img.timestamp, out, (System.nanoTime() - t0) / 1e6)
                    if (frames.size >= wanted) done.complete(Unit)
                }
            } finally { img.close() }
        }, handler)

        var dev: CameraDevice? = null
        var session: CameraCaptureSession? = null
        var summary: String
        try {
            val d: CameraDevice = suspendCancellableCoroutine { cont ->
                manager.openCamera(cameraId, exec, object : CameraDevice.StateCallback() {
                    override fun onOpened(c: CameraDevice) { if (cont.isActive) cont.resume(c) else c.close() }
                    override fun onDisconnected(c: CameraDevice) { c.close() }
                    override fun onError(c: CameraDevice, e: Int) { c.close(); if (cont.isActive) cont.resumeWithException(IllegalStateException("open error $e")) }
                })
            }
            dev = d
            val oc = OutputConfiguration(reader.surface).apply { rawCam?.let { setPhysicalCameraId(it) } }
            session = withTimeoutOrNull(5000) {
                suspendCancellableCoroutine<CameraCaptureSession> { cont ->
                    d.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, listOf(oc), exec,
                        object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(s: CameraCaptureSession) { if (cont.isActive) cont.resume(s) }
                            override fun onConfigureFailed(s: CameraCaptureSession) { if (cont.isActive) cont.resumeWithException(IllegalStateException("configure failed")) }
                        }))
                }
            }
            val s = session ?: error("セッションを作れません")
            val req = d.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                addTarget(reader.surface)
                set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
                set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(30, 30))
                set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                set(CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE, CameraMetadata.STATISTICS_LENS_SHADING_MAP_MODE_ON)
                runCatching { set(CaptureRequest.STATISTICS_OIS_DATA_MODE, CameraMetadata.STATISTICS_OIS_DATA_MODE_ON) }
                if (rawCam == null) runCatching { set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom.coerceAtLeast(1f)) }
            }.build()
            s.setRepeatingRequest(req, object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(cs: CameraCaptureSession, r: CaptureRequest, result: TotalCaptureResult) {
                    synchronized(results) { results += result }
                }
            }, handler)
            val ok = withTimeoutOrNull(8000) { done.await() } != null
            runCatching { s.stopRepeating() }
            delay(150)
            summary = report(frames, synchronized(results) { results.toList() }, synchronized(gyro) { gyroTs.toList() to gyro.toList() }, ok)
        } catch (e: Exception) {
            line("error=${e.javaClass.simpleName}: ${e.message}")
            summary = "テスト中にエラー（${e.message}）"
        } finally {
            runCatching { session?.close() }
            runCatching { dev?.close() }
            sm.unregisterListener(gl)
            delay(200)
            reader.close()
            thread.quitSafely(); gThread.quitSafely()
        }
        val (gts, gv) = synchronized(gyro) { gyroTs.toList() to gyro.toList() }
        return finish(frames.map { it.ts to it.data }, gts.zip(gv), summary, cw, chh)
    }

    private fun report(frames: List<Frame>, results: List<TotalCaptureResult>, gyro: Pair<List<Long>, List<FloatArray>>, ok: Boolean): String {
        line("frames=${frames.size}/$FRAMES completed=$ok results=${results.size}")
        if (frames.size < 2) return "RAW をほとんど受け取れませんでした（${frames.size}コマ）"
        val dts = frames.zipWithNext { a, b -> (b.ts - a.ts) / 1e6 }
        val fps = 1000.0 / dts.average()
        line("interval_ms mean=${f(dts.average(), 2)} min=${f(dts.min(), 2)} max=${f(dts.max(), 2)} → ${f(fps, 1)}fps")
        line("copy_ms mean=${f(frames.map { it.copyMs }.average(), 2)} max=${f(frames.maxOf { it.copyMs }, 2)}")
        val byTs = results.associateBy { it.get(CaptureResult.SENSOR_TIMESTAMP) ?: 0L }
        val (gts, gv) = gyro
        line("# frame ts_ns exp_ms iso focus_D skew_ms wb_gains black white gyro_dps(mid) blur_px(in-frame) shift_px(from prev)")
        val focalPx = run {
            val fl = (byTs.values.firstOrNull()?.get(CaptureResult.LENS_FOCAL_LENGTH) ?: 0f).toDouble()
            fl  // 画素での焦点距離は解析側で（センサーの大きさ・画素数から）
        }
        var blurSum = 0.0; var blurN = 0
        for ((i, fr) in frames.withIndex()) {
            val r = byTs[fr.ts]
            val exp = (r?.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 0L)
            // 露出中の平均角速度
            fun rate(t0: Long, t1: Long): DoubleArray {
                val s = DoubleArray(3); var n = 0
                for (k in gts.indices) if (gts[k] in t0..t1) { for (c in 0..2) s[c] += gv[k][c].toDouble(); n++ }
                return if (n == 0) s else DoubleArray(3) { s[it] / n }
            }
            val w = rate(fr.ts, fr.ts + exp + (r?.get(CaptureResult.SENSOR_ROLLING_SHUTTER_SKEW) ?: 0L))
            val wMag = kotlin.math.sqrt(w[0] * w[0] + w[1] * w[1])
            // 1コマ中のぶれ（角度）：角速度 × 露出時間。画素への換算は解析側（焦点距離 / 画素ピッチ）
            val blurRad = wMag * exp / 1e9
            blurSum += blurRad; blurN++
            val shiftRad = if (i == 0) 0.0 else run {
                val pw = rate(frames[i - 1].ts, fr.ts); kotlin.math.sqrt(pw[0] * pw[0] + pw[1] * pw[1]) * (fr.ts - frames[i - 1].ts) / 1e9
            }
            line("frame $i ${fr.ts} ${f(exp / 1e6, 3)} ${r?.get(CaptureResult.SENSOR_SENSITIVITY)} ${r?.get(CaptureResult.LENS_FOCUS_DISTANCE)} " +
                "${f((r?.get(CaptureResult.SENSOR_ROLLING_SHUTTER_SKEW) ?: 0L) / 1e6, 2)} ${r?.get(CaptureResult.COLOR_CORRECTION_GAINS)} " +
                "${r?.get(CaptureResult.SENSOR_DYNAMIC_BLACK_LEVEL)?.joinToString("/")} ${r?.get(CaptureResult.SENSOR_DYNAMIC_WHITE_LEVEL)} " +
                "${f(Math.toDegrees(wMag), 2)} blur_mrad=${f(blurRad * 1000, 3)} shift_mrad=${f(shiftRad * 1000, 3)}")
        }
        // OIS（光学式手ぶれ補正）がレンズを動かした量。映像のずれ = ジャイロの回転 × 焦点距離 − この量 の検証用
        oisCsv.append("frame,ts_ns,x_px,y_px\n")
        for ((i, fr) in frames.withIndex()) {
            val r = byTs[fr.ts] ?: continue
            runCatching { r.get(CaptureResult.STATISTICS_OIS_SAMPLES) }.getOrNull()?.forEach { o ->
                oisCsv.append("$i,${o.timestamp},${o.xshift},${o.yshift}\n")
            }
        }
        val r0 = byTs[frames[0].ts]
        line("ccm=${r0?.get(CaptureResult.COLOR_CORRECTION_TRANSFORM)}")
        line("noise_profile=${r0?.get(CaptureResult.SENSOR_NOISE_PROFILE)?.joinToString { "(${it.first},${it.second})" }}")
        line("ois_samples_frame0=${runCatching { r0?.get(CaptureResult.STATISTICS_OIS_SAMPLES)?.size }.getOrNull()}")
        line("focal_mm_result=$focalPx")
        val okFps = fps >= 27
        return "RAW ${frames.size}コマ・${f(fps, 1)}fps（${if (okFps) "動画の速さで受け取れる" else "動画の速さに足りない"}）・取り出し${f(frames.map { it.copyMs }.average(), 1)}ms"
    }

    private fun finish(frames: List<Pair<Long, ByteArray>>, gyro: List<Pair<Long, FloatArray>>, summary: String, cw: Int = 0, chh: Int = 0): Result {
        line("summary=$summary")
        val dir = File(context.cacheDir, "share").apply { mkdirs() }
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(java.util.Date())
        val zip = File(dir, "mfc_rawtest_$stamp.zip")
        ZipOutputStream(FileOutputStream(zip).buffered()).use { z ->
            z.putNextEntry(ZipEntry("report.txt")); z.write(sb.toString().toByteArray()); z.closeEntry()
            if (oisCsv.isNotEmpty()) { z.putNextEntry(ZipEntry("ois.csv")); z.write(oisCsv.toString().toByteArray()); z.closeEntry() }
            z.putNextEntry(ZipEntry("gyro.csv"))
            z.write("ts_ns,wx,wy,wz\n".toByteArray())
            for ((t, v) in gyro) z.write("$t,${v[0]},${v[1]},${v[2]}\n".toByteArray())
            z.closeEntry()
            for ((i, fr) in frames.withIndex()) {
                z.putNextEntry(ZipEntry(String.format(Locale.US, "raw_%02d_%dx%d_%d.bin", i, cw, chh, fr.first)))
                z.write(fr.second); z.closeEntry()
            }
        }
        return Result(zip, summary)
    }

    companion object {
        const val FRAMES = 20
        const val SKIP = 10
    }
}
