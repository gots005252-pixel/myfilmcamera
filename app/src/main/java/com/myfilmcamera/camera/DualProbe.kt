package com.myfilmcamera.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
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
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlin.math.log2

/**
 * 2眼テスト：超広角と標準を同時に流し、別々の露出で撮れるか（ハイライトとシャドウの合成に使えるか）を実機で確かめる。
 *  1. 静的な情報：物理カメラ、同期の種類、カメラごとに設定できる項目、同時に流せる組み合わせ
 *  2. 自動露出で同時に流す（両方のコマの時刻差・明るさ）
 *  3. 露出を別々に（標準 = 自動のまま、超広角 = −2EV）。要求どおりの露出になったか
 * 結果は文章と、各段のコマ（JPEG）を cache/share/ に書く。共有して送ってもらう
 * カメラは呼ぶ側で閉じておくこと（このクラスが開いて閉じる）
 */
class DualProbe(private val context: Context, private val cameraId: String) {
    private val manager = context.getSystemService(CameraManager::class.java)
    private val ch = manager.getCameraCharacteristics(cameraId)
    private val sb = StringBuilder()
    private fun line(s: String) { sb.append(s).append('\n') }
    private fun f(v: Double, d: Int = 3) = String.format(Locale.US, "%.${d}f", v)

    class Result(val dir: File, val files: List<File>, val summary: String)

    @SuppressLint("MissingPermission")
    suspend fun run(): Result {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val dir = File(context.cacheDir, "share/dual_$stamp").apply { mkdirs() }
        val files = mutableListOf<File>()
        line("# MyFilmCamera 2眼テスト $stamp  device=${Build.MANUFACTURER} ${Build.MODEL} android=${Build.VERSION.RELEASE}")

        // ---------------------------------------------------------- 1. 静的な情報
        val caps = ch.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
        val logical = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA in caps
        val ids = runCatching { ch.physicalCameraIds.toList() }.getOrNull().orEmpty()
        line("logical_multi_camera=$logical physical_ids=${ids.joinToString("/")}")
        line("camera_id_list=${manager.cameraIdList.joinToString("/")}")
        line("concurrent_sets=${runCatching { manager.concurrentCameraIds.joinToString(" ") { it.joinToString("+") } }.getOrElse { "err" }}")
        val sync = when (ch.get(CameraCharacteristics.LOGICAL_MULTI_CAMERA_SENSOR_SYNC_TYPE)) {
            CameraMetadata.LOGICAL_MULTI_CAMERA_SENSOR_SYNC_TYPE_APPROXIMATE -> "APPROXIMATE（同期なし）"
            CameraMetadata.LOGICAL_MULTI_CAMERA_SENSOR_SYNC_TYPE_CALIBRATED -> "CALIBRATED（ハードウェア同期）"
            null -> "null"
            else -> "?"
        }
        line("sensor_sync=$sync")
        val physKeys = ch.availablePhysicalCameraRequestKeys.orEmpty().map { it.name }
        line("physical_request_keys(${physKeys.size})=${physKeys.joinToString(" ")}")
        val canExp = CaptureRequest.SENSOR_EXPOSURE_TIME.name in physKeys
        val canIso = CaptureRequest.SENSOR_SENSITIVITY.name in physKeys
        line("per_camera_exposure=$canExp per_camera_iso=$canIso")
        if (ids.size < 2) {
            line("→ 物理カメラが2台見えないため、ここで終了")
            return finish(dir, files, "物理カメラが見えません（${ids.size}台）")
        }

        // 焦点距離で超広角・標準を分ける
        val info = ids.map { id ->
            val c = manager.getCameraCharacteristics(id)
            val fl = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: 0f
            val ap = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)?.firstOrNull() ?: 0f
            val px = c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
            val phys = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
            val iso = c.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
            val exp = c.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
            val pose = c.get(CameraCharacteristics.LENS_POSE_TRANSLATION)
            line("cam $id: focal=${fl}mm f/$ap pixels=$px sensor=${phys}mm iso=$iso exp_ns=$exp pose_t=${pose?.joinToString(",") { f(it.toDouble(), 4) }}")
            Triple(id, fl, c)
        }.sortedBy { it.second }
        val uw = info.first()
        val main = info.last()
        line("ultrawide=${uw.first} main=${main.first}")
        // 2台の距離（基線）：視差の目安
        val pu = uw.third.get(CameraCharacteristics.LENS_POSE_TRANSLATION)
        val pm = main.third.get(CameraCharacteristics.LENS_POSE_TRANSLATION)
        if (pu != null && pm != null && pu.size >= 3 && pm.size >= 3) {
            val b = kotlin.math.sqrt(((pu[0] - pm[0]) * (pu[0] - pm[0]) + (pu[1] - pm[1]) * (pu[1] - pm[1]) + (pu[2] - pm[2]) * (pu[2] - pm[2])).toDouble())
            line("baseline_m=${f(b, 4)}")
        }

        // 両方が出せる YUV のサイズ（4:3、小さめ）
        fun sizes(c: CameraCharacteristics) = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getOutputSizes(ImageFormat.YUV_420_888)?.toSet().orEmpty()
        val common = (sizes(uw.third) intersect sizes(main.third)).ifEmpty { sizes(ch) }
        val size = listOf(Size(1600, 1200), Size(1440, 1080), Size(1280, 960), Size(1024, 768), Size(640, 480))
            .firstOrNull { it in common } ?: common.filter { abs(it.width * 3 - it.height * 4) < 8 && it.width <= 2000 }
                .maxByOrNull { it.width * it.height } ?: Size(640, 480)
        line("test_size=$size")

        // ---------------------------------------------------------- 2・3. 実際に流す
        val thread = HandlerThread("dual").apply { start() }
        val handler = Handler(thread.looper)
        val exec = Executor { handler.post(it) }
        val rU = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 4)
        val rM = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 4)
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
            val oU = OutputConfiguration(rU.surface).apply { setPhysicalCameraId(uw.first) }
            val oM = OutputConfiguration(rM.surface).apply { setPhysicalCameraId(main.first) }
            val cfg = SessionConfiguration(SessionConfiguration.SESSION_REGULAR, listOf(oU, oM), exec,
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) {}
                    override fun onConfigureFailed(s: CameraCaptureSession) {}
                })
            val supported = runCatching { d.isSessionConfigurationSupported(cfg) }
            line("query_two_physical_yuv=${supported.getOrElse { "例外 ${it.javaClass.simpleName}" }}")
            session = runCatching {
                withTimeoutOrNull(5000) {
                    suspendCancellableCoroutine<CameraCaptureSession> { cont ->
                        d.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, listOf(oU, oM), exec,
                            object : CameraCaptureSession.StateCallback() {
                                override fun onConfigured(s: CameraCaptureSession) { if (cont.isActive) cont.resume(s) }
                                override fun onConfigureFailed(s: CameraCaptureSession) {
                                    if (cont.isActive) cont.resumeWithException(IllegalStateException("configure failed"))
                                }
                            }))
                    }
                }
            }.onFailure { line("session=失敗 ${it.message}") }.getOrNull()
            if (session == null) {
                line("→ 2台を同時に流すセッションが作れない")
                return finish(dir, files, "2台を同時に流せません（端末が許していない）")
            }
            line("session=作成できた")

            // 自動露出で同時に流す
            val a = stream(session, d, rU, rM, uw.first, main.first, handler, frames = 30, manual = null)
            report("auto", a, uw.first, main.first)
            a.lastPair?.let { (u, m) ->
                files += save(dir, "A_auto_uw", u, size); files += save(dir, "A_auto_main", m, size)
            }

            // 露出を別々に：標準は自動の値のまま、超広角を −2EV
            val ua = a.last(uw.first)
            val ma = a.last(main.first)
            summary = if (ua == null || ma == null) {
                line("→ 物理カメラごとの結果が返らない（同時に流れていない）")
                "同時に流れません（物理カメラの結果なし）"
            } else {
                val want = mapOf(uw.first to (ua.exp / 4 to ua.iso), main.first to (ma.exp to ma.iso))
                line("request: uw exp=${want[uw.first]!!.first} iso=${want[uw.first]!!.second}  main exp=${ma.exp} iso=${ma.iso}")
                val b = stream(session, d, rU, rM, uw.first, main.first, handler, frames = 20, manual = want)
                report("split", b, uw.first, main.first)
                b.lastPair?.let { (u, m) ->
                    files += save(dir, "B_split_uw_m2ev", u, size); files += save(dir, "B_split_main", m, size)
                }
                val ub = b.last(uw.first)
                val mb = b.last(main.first)
                val honored = ub != null && mb != null && abs(ub.exp.toDouble() / want[uw.first]!!.first - 1) < 0.1 &&
                    abs(mb.exp.toDouble() / ma.exp - 1) < 0.1
                val dEvA = evDiff(a)
                val dEv = evDiff(b)
                line("split_honored=$honored brightness_diff_ev(main-uw): auto=${f(dEvA, 2)} split=${f(dEv, 2)}")

                // 自動露出のまま、超広角だけ露出補正を −2EV（カメラごとの露出補正）
                val step = ch.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toDouble() ?: (1.0 / 3)
                val range = ch.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
                val uwSteps = (-2.0 / step).toInt().coerceAtLeast(range?.lower ?: -6)
                line("request_comp: uw=$uwSteps steps (${f(uwSteps * step, 2)}EV) main=0")
                val c = stream(session, d, rU, rM, uw.first, main.first, handler, frames = 45, manual = null,
                    comp = mapOf(uw.first to uwSteps, main.first to 0))
                report("comp", c, uw.first, main.first)
                c.lastPair?.let { (u, m) ->
                    files += save(dir, "C_comp_uw_m2ev", u, size); files += save(dir, "C_comp_main", m, size)
                }
                val dEvC = evDiff(c)
                val compOk = !dEvC.isNaN() && !dEvA.isNaN() && dEvC - dEvA > 1.2
                line("comp_honored=$compOk brightness_diff_ev(main-uw)=${f(dEvC, 2)} (auto ${f(dEvA, 2)})")
                when {
                    !canExp -> "同時には流せるが、露出をカメラごとに変える項目がない"
                    honored && compOk -> "同時に流せて、別々の露出（手動・自動補正とも）が効いた"
                    honored -> "同時に流せて、手動の別露出が効いた（明るさの差 ${f(dEv - dEvA, 2)}EV）"
                    compOk -> "同時に流せて、自動露出のままの別補正が効いた（${f(dEvC - dEvA, 2)}EV）"
                    else -> "同時に流せるが、別々の露出が効かなかった"
                }
            }
        } catch (e: Exception) {
            line("error=${e.javaClass.simpleName}: ${e.message}")
            summary = "テスト中にエラー（${e.message}）"
        } finally {
            runCatching { session?.close() }
            runCatching { dev?.close() }
            delay(200)
            rU.close(); rM.close()
            thread.quitSafely()
        }
        return finish(dir, files, summary)
    }

    private fun finish(dir: File, files: MutableList<File>, summary: String): Result {
        line("summary=$summary")
        val txt = File(dir, "dual_report.txt").apply { writeText(sb.toString()) }
        return Result(dir, listOf(txt) + files, summary)
    }

    // ------------------------------------------------------------------ 流す

    /** 明るさの差 [EV]（標準 − 超広角、ISP 出力の符号値の平均から。目安） */
    private fun evDiff(r: Run): Double =
        if (r.meanU > 0 && r.meanM > 0) log2(decode(r.meanM) / decode(r.meanU)) else Double.NaN

    /** sRGB の符号値 → 線形（平均値に掛けるので目安） */
    private fun decode(v: Double): Double { val x = v / 255; return if (x <= 0.04045) x / 12.92 else Math.pow((x + 0.055) / 1.055, 2.4) }

    class Frame(val cam: String, val ts: Long, val exp: Long, val iso: Int, val frameDur: Long, val meanY: Double)

    inner class Run {
        val frames = mutableListOf<Frame>()
        var lastPair: Pair<Image?, Image?>? = null
        val pairDiffs = mutableListOf<Long>()
        var physicalResults = 0
        var completed = 0
        @Volatile var meanU = Double.NaN
        @Volatile var meanM = Double.NaN
        fun last(cam: String) = frames.lastOrNull { it.cam == cam }
    }

    private suspend fun stream(
        s: CameraCaptureSession, dev: CameraDevice, rU: ImageReader, rM: ImageReader, uwId: String, mainId: String,
        handler: Handler, frames: Int, manual: Map<String, Pair<Long, Int>>?, comp: Map<String, Int>? = null,
    ): Run {
        val run = Run()
        val meanByTs = ConcurrentHashMap<Long, Double>()
        val keepU = CompletableDeferred<Unit>()
        var latestU: Image? = null
        var latestM: Image? = null
        val lock = Any()
        fun listen(r: ImageReader, isU: Boolean) = r.setOnImageAvailableListener({ ir ->
            val img = ir.acquireLatestImage() ?: return@setOnImageAvailableListener
            val my = meanY(img)
            meanByTs[img.timestamp] = my
            if (isU) run.meanU = my else run.meanM = my
            synchronized(lock) {
                if (isU) { latestU?.close(); latestU = img } else { latestM?.close(); latestM = img }
            }
        }, handler)
        listen(rU, true); listen(rM, false)

        // カメラごとの値は、物理カメラの組を渡して作った要求にしか設定できない
        val b = dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW, setOf(uwId, mainId)).apply {
            addTarget(rU.surface); addTarget(rM.surface)
            set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
            if (manual != null) {
                val m = manual.getValue(mainId)
                set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
                set(CaptureRequest.SENSOR_EXPOSURE_TIME, m.first)
                set(CaptureRequest.SENSOR_SENSITIVITY, m.second)
                set(CaptureRequest.SENSOR_FRAME_DURATION, maxOf(33_333_333L, manual.values.maxOf { it.first }))
                for ((id, v) in manual) {
                    runCatching { setPhysicalCameraKey(CaptureRequest.SENSOR_EXPOSURE_TIME, v.first, id) }
                        .onFailure { line("set exp cam $id failed: ${it.javaClass.simpleName} ${it.message}") }
                    runCatching { setPhysicalCameraKey(CaptureRequest.SENSOR_SENSITIVITY, v.second, id) }
                        .onFailure { line("set iso cam $id failed: ${it.javaClass.simpleName} ${it.message}") }
                }
            }
            if (comp != null) for ((id, v) in comp) {
                runCatching { setPhysicalCameraKey(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, v, id) }
                    .onFailure { line("set comp cam $id failed: ${it.javaClass.simpleName} ${it.message}") }
            }
        }
        var count = 0
        val done = CompletableDeferred<Unit>()
        s.setRepeatingRequest(b.build(), object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(cs: CameraCaptureSession, req: CaptureRequest, result: TotalCaptureResult) {
                run.completed++
                val phys = runCatching { result.physicalCameraTotalResults }.getOrNull().orEmpty()
                if (phys.isNotEmpty()) run.physicalResults++
                val ts = mutableMapOf<String, Long>()
                for ((id, r) in phys) {
                    val t = r.get(CaptureResult.SENSOR_TIMESTAMP) ?: continue
                    ts[id] = t
                    run.frames += Frame(id, t, r.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 0, r.get(CaptureResult.SENSOR_SENSITIVITY) ?: 0,
                        r.get(CaptureResult.SENSOR_FRAME_DURATION) ?: 0, Double.NaN)
                }
                if (ts.size == 0) {
                    // 物理カメラの結果がないとき：論理の結果だけ記録
                    val t = result.get(CaptureResult.SENSOR_TIMESTAMP) ?: 0
                    run.frames += Frame("logical", t, result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 0,
                        result.get(CaptureResult.SENSOR_SENSITIVITY) ?: 0, result.get(CaptureResult.SENSOR_FRAME_DURATION) ?: 0, Double.NaN)
                }
                if (ts[uwId] != null && ts[mainId] != null) run.pairDiffs += ts[uwId]!! - ts[mainId]!!
                if (++count >= frames && done.isActive) done.complete(Unit)
            }
        }, handler)
        withTimeoutOrNull(6000) { done.await() }
        runCatching { s.stopRepeating() }
        delay(300)
        rU.setOnImageAvailableListener(null, null); rM.setOnImageAvailableListener(null, null)
        // 明るさをコマの時刻で結果に結びつける
        val withMean = run.frames.map { fr -> Frame(fr.cam, fr.ts, fr.exp, fr.iso, fr.frameDur, meanByTs[fr.ts] ?: Double.NaN) }
        run.frames.clear(); run.frames += withMean
        synchronized(lock) { run.lastPair = latestU to latestM; latestU = null; latestM = null }
        keepU.complete(Unit)
        return run
    }

    private fun report(tag: String, r: Run, uwId: String, mainId: String) {
        line("[$tag] completed=${r.completed} with_physical_results=${r.physicalResults} images: uw=${r.lastPair?.first != null} main=${r.lastPair?.second != null}")
        for (cam in listOf(uwId, mainId, "logical")) {
            val fs = r.frames.filter { it.cam == cam }.takeLast(10)
            if (fs.isEmpty()) continue
            val fps = if (fs.size >= 2) (fs.size - 1) * 1e9 / (fs.last().ts - fs.first().ts) else Double.NaN
            val my = when (cam) { uwId -> r.meanU; mainId -> r.meanM; else -> Double.NaN }
            line("[$tag] cam $cam: n=${fs.size} exp_ns=${fs.map { it.exp }.distinct().take(4)} iso=${fs.map { it.iso }.distinct().take(4)} " +
                "fps=${f(fps, 1)} meanY=${f(my, 1)}")
        }
        if (r.pairDiffs.isNotEmpty()) {
            val d = r.pairDiffs.takeLast(10).map { it / 1e6 }
            line("[$tag] start_of_exposure uw-main ms: mean=${f(d.average(), 3)} min=${f(d.min(), 3)} max=${f(d.max(), 3)}")
        }
    }

    private fun meanY(img: Image): Double {
        val p = img.planes[0]
        val buf = p.buffer
        var sum = 0L
        var n = 0
        val step = 16
        for (y in 0 until img.height step step) for (x in 0 until img.width step step) {
            sum += buf.get(y * p.rowStride + x * p.pixelStride).toInt() and 0xFF; n++
        }
        return if (n == 0) 0.0 else sum.toDouble() / n
    }

    /** YUV → JPEG（トーン処理なし、ISP の出力そのまま）。Image は閉じる */
    private fun save(dir: File, name: String, img: Image?, size: Size): List<File> {
        img ?: return emptyList()
        return try {
            val w = img.width
            val h = img.height
            val nv21 = ByteArray(w * h * 3 / 2)
            val yp = img.planes[0]; val up = img.planes[1]; val vp = img.planes[2]
            for (y in 0 until h) for (x in 0 until w) nv21[y * w + x] = yp.buffer.get(y * yp.rowStride + x * yp.pixelStride)
            var o = w * h
            for (y in 0 until h / 2) for (x in 0 until w / 2) {
                nv21[o++] = vp.buffer.get(y * vp.rowStride + x * vp.pixelStride)
                nv21[o++] = up.buffer.get(y * up.rowStride + x * up.pixelStride)
            }
            val file = File(dir, "$name.jpg")
            file.outputStream().use { YuvImage(nv21, ImageFormat.NV21, w, h, null).compressToJpeg(Rect(0, 0, w, h), 92, it) }
            listOf(file)
        } catch (e: Exception) {
            line("save $name failed: ${e.message}"); emptyList()
        } finally {
            img.close()
        }
    }
}
