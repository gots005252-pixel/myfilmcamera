package com.myfilmcamera.scan3d

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import com.google.ar.core.Session
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * ARCore の共有カメラ（v0.75.0：写真だけ静止画で撮る）。
 *
 * プレビュー（ARCore の流れ）は自動露出のまま追跡に使う。ARCore が動いている間は setRepeatingRequest を
 * 呼んではいけない（v0.73〜0.74 は露出を送り直して ARCore に上書きされ、効いていなかった）。写真は capture() の 1 枚撮りで、
 * 自前の ImageReader（JPEG、16:9 でいちばん大きい）へ。露出は物（箱の写る範囲）に合わせて engine が決め、シャッターは
 * 1/250 s を目標にする。手ぶれ補正（光学・電子）は切る。
 *
 * v0.87.1：ピント。091358 は静止画のピント位置が 0.26〜0.60 m と迷っていた（画面全体を見る CONTINUOUS_PICTURE）。
 *  プレビュー：画面の中央（物の写るところ）だけを見る連続 AF（CONTINUOUS_VIDEO：迷いにくく、急に動かない。ソニーの AF-C と同じ考え）。
 *  静止画：ARCore で分かる物までの距離からピント位置を先に決め（Pixel のレーザー補助 AF と同じ考え）、レンズを送る 1 枚を先に撮って
 *  止まってから本番を撮る（captureBurst の 2 枚、1 枚目は捨てる）。ピントで変わる画角（ブリージング）は仕上げで画像ごとに直す（ScanBreath）。
 * v0.88.0：プレビューの露出を ARCore の前に固定する試み（v0.87.x）は効かなかった（175309 で 8〜30 ms、ARCore が自動露出に戻す）ので外した。
 */
class ScanSharedCamera(
    context: Context,
    private val session: Session,
    private val dir: File,
    /** 静止画の幅の上限。0 なら静止画を撮らない（v0.74.1 と同じく ARCore の流れだけ） */
    private val maxStillW: Int,
    private val onFail: (String) -> Unit,
    private val onInfo: (String) -> Unit,
) {
    /** 届いた静止画（ts はセンサーの時刻＝ARCore のコマの時刻と同じ物差し） */
    class Still(val index: Int, val ts: Long, val file: File, val w: Int, val h: Int, val exposureS: Float, val iso: Int, val focusDiopter: Float)

    @Volatile var onStill: ((Still) -> Unit)? = null

    private val cm = context.getSystemService(CameraManager::class.java)
    private val thread = HandlerThread("scan3d-cam").apply { start() }
    private val handler = Handler(thread.looper)
    private val shared = session.sharedCamera
    private val cameraId = session.cameraConfig.cameraId

    private var device: CameraDevice? = null
    private var capture: CameraCaptureSession? = null
    private var arSurfaces: List<android.view.Surface> = emptyList()
    private var reader: ImageReader? = null
    @Volatile private var arActive = false
    @Volatile private var closing = false
    private var closed: CountDownLatch? = null

    private var isoMin = 50; private var isoMax = 3200
    private var tMinDev = ScanShutter.MIN_S; private var tMaxDev = ScanShutter.MAX_S
    @Volatile var stillSize: Size? = null; private set
    /** ピントの最短距離 [D]（0 なら固定焦点の端末）、レンズの焦点距離 [m]（ブリージングの補正に使う） */
    private var minFocusD = 0f
    @Volatile var lensFocalM = 0f; private set
    private var focusCalib = "?"
    private var activeW = 0; private var activeH = 0
    @Volatile var stillsLensMoving = 0; private set

    // 撮った静止画：Image と結果はどちらが先に届くか決まっていないので、センサーの時刻で組にする
    private class Meta(val index: Int, val exposureS: Float, val iso: Int, val focus: Float)
    private val metaByTs = ConcurrentHashMap<Long, Meta>()
    private val imageByTs = ConcurrentHashMap<Long, ByteArray>()
    @Volatile var stillsTaken = 0; private set
    @Volatile var stillsSaved = 0; private set
    @Volatile var stillsFailed = 0; private set
    @Volatile private var lastPlan: ScanShutter.Plan? = null
    @Volatile private var busySinceMs = 0L
    /** 撮った 1 枚のセンサー時刻（onCaptureStarted で分かる）。-1 なら待っていない */
    @Volatile private var wantTs = -1L

    fun summary(): String {
        val s = stillSize; val p = lastPlan
        if (reader == null && maxStillW == 0) return "still none (shared camera, ARCore AE)"
        val head = "af video+center, still predictive (min %.1f D, %s, lensMm %.3f, moving %d)".format(minFocusD, focusCalib, lensFocalM * 1000f, stillsLensMoving) +
            "; "
        return head + "still yuv ${s?.width}x${s?.height} taken $stillsTaken saved $stillsSaved failed $stillsFailed" +
            (if (p != null) " last 1/%.0f s ISO %d".format(1f / p.timeS, p.iso) else "") + " iso $isoMin-$isoMax"
    }

    @SuppressLint("MissingPermission")
    fun open() {
        closing = false
        try {
            val ch = cm.getCameraCharacteristics(cameraId)
            ch.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)?.let { isoMin = it.lower; isoMax = it.upper }
            ch.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)?.let { tMinDev = it.lower / 1e9f; tMaxDev = it.upper / 1e9f }
            // 最短の距離 [D] が 0 なら固定焦点の端末（ピントは動かせない）
            val minD = ch.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
            minFocusD = minD
            lensFocalM = (ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: 0f) / 1000f
            ch.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)?.let { activeW = it.width(); activeH = it.height() }
            focusCalib = when (ch.get(CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION)) {
                CameraMetadata.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_CALIBRATED -> "calibrated"
                CameraMetadata.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_APPROXIMATE -> "approximate"
                else -> "uncalibrated"
            }
            // v0.76.4：JPEG を足すと Pixel 9a はカメラの誤り 4（大きさによらない）。ARCore の見本と同じ YUV で受け、アプリで JPEG にする
            if (maxStillW > 0) {
                val sizes = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)?.getOutputSizes(ImageFormat.YUV_420_888) ?: emptyArray()
                val size = sizes.filter { abs(it.width.toFloat() / it.height - 16f / 9f) < 0.01f && it.width <= maxStillW }
                    .maxByOrNull { it.width.toLong() * it.height } ?: Size(1920, 1080)
                stillSize = size
                if (reader == null) {
                    reader = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 2).apply {
                        setOnImageAvailableListener({ r ->
                            val img = try { r.acquireNextImage() } catch (x: Exception) { null }
                            // v0.76.5：ARCore はこの面にも毎コマ（30 fps）流す。撮った 1 枚（時刻が一致）だけ JPEG にし、他はすぐ捨てる
                            // （v0.76.4 は全部を JPEG にして溜め、メモリが尽きて落ちた）
                            if (img != null) try {
                                if (img.timestamp == wantTs) { wantTs = -1L; imageByTs[img.timestamp] = toJpeg(img); pair(img.timestamp) }
                            } catch (x: Exception) { stillsFailed++; busySinceMs = 0L } finally { img.close() }
                        }, handler)
                    }
                }
                shared.setAppSurfaces(cameraId, listOf(reader!!.surface))
            }
            val latch = CountDownLatch(1); closed = latch
            val cb = shared.createARDeviceStateCallback(object : CameraDevice.StateCallback() {
                override fun onOpened(d: CameraDevice) { device = d; if (closing) d.close() else createSession(d) }
                override fun onDisconnected(d: CameraDevice) { d.close(); device = null }
                override fun onError(d: CameraDevice, err: Int) { d.close(); device = null; if (!closing) onFail("カメラの誤り $err") }
                override fun onClosed(d: CameraDevice) { latch.countDown() }
            }, handler)
            cm.openCamera(cameraId, cb, handler)
        } catch (x: Exception) {
            closed?.countDown()
            onFail("${x.javaClass.simpleName} ${x.message ?: ""}")
        }
    }

    private fun createSession(d: CameraDevice) {
        try {
            val ar = ArrayList(shared.arCoreSurfaces)
            arSurfaces = ar
            val b = d.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
            for (s in ar) b.addTarget(s)
            common(b)
            b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
            val all = ArrayList(ar); reader?.let { all += it.surface }
            @Suppress("DEPRECATION")
            d.createCaptureSession(all, shared.createARSessionStateCallback(object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    capture = s
                    try { s.setRepeatingRequest(b.build(), null, handler) } catch (x: Exception) { if (!closing) onFail("プレビューを始められません：${x.message}") }
                }
                override fun onConfigureFailed(s: CameraCaptureSession) { if (!closing) onFail("カメラの設定に失敗") }
                override fun onActive(s: CameraCaptureSession) {
                    if (arActive || closing) return
                    try { session.resume(); arActive = true; onInfo(if (reader != null) "写真：静止画（YUV）${stillSize?.width}×${stillSize?.height}" else "写真：静止画なし（ARCore の露出）") }
                    catch (x: Exception) { onFail("ARCore を再開できません：${x.javaClass.simpleName} ${x.message ?: ""}") }
                }
            }, handler), handler)
        } catch (x: Exception) {
            if (!closing) onFail("${x.javaClass.simpleName} ${x.message ?: ""}")
        }
    }

    /** プレビューと静止画で同じにする設定：中央を見る連続 AF、手ぶれ補正は切る */
    private fun common(b: CaptureRequest.Builder) {
        b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
        b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
        if (activeW > 0) {
            // 物は案内で画面の中央に来る（0.43 m で幅 136 mm の物は画面の約 1/4）。中央 AF_REGION_SHARE だけを見る
            val rw = (activeW * AF_REGION_SHARE).toInt(); val rh = (activeH * AF_REGION_SHARE).toInt()
            b.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(android.hardware.camera2.params.MeteringRectangle(
                (activeW - rw) / 2, (activeH - rh) / 2, rw, rh, android.hardware.camera2.params.MeteringRectangle.METERING_WEIGHT_MAX)))
        }
        b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
        b.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF)
    }

    /**
     * v0.90.0：プレビューのピントの補助。targetD [D] にレンズを送る（手動）、null で中央の連続 AF に戻す。
     * プレビューの要求を送り直すので、ARCore の面だけに流す（作るときと同じ設定）
     */
    fun assistFocus(targetD: Float?) {
        if (minFocusD <= 0f) return
        handler.post {
            val d = device ?: return@post; val s = capture ?: return@post
            if (!arActive || closing) return@post
            try {
                val b = d.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
                for (x in arSurfaces) b.addTarget(x)
                common(b)
                b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
                if (targetD != null) {
                    b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
                    b.set(CaptureRequest.LENS_FOCUS_DISTANCE, targetD.coerceIn(0f, minFocusD))
                }
                s.setRepeatingRequest(b.build(), null, handler)
            } catch (x: Exception) { }
        }
    }

    /** 前の 1 枚がまだ届いていない（2 s を過ぎたら諦める） */
    val busy: Boolean get() = busySinceMs != 0L && System.currentTimeMillis() - busySinceMs < 2000

    /**
     * 静止画を 1 枚撮る。exposure は欲しい露出量（露出時間 [s] × ISO）。ARCore が動いていて、前の 1 枚が届いていれば撮る
     * （戻り値 false なら撮っていない）
     */
    fun takeStill(index: Int, exposure: Float, focusD: Float): Boolean {
        val d = device ?: return false; val s = capture ?: return false; val r = reader ?: return false // 静止画なしの段では撮らない
        if (!arActive || closing || busy) return false
        val cap = kotlin.math.min(STILL_ISO_MAX, isoMax).toFloat()
        val p = ScanShutter.split(exposure, isoMin, isoMax, cap, tMinDev, tMaxDev)
        busySinceMs = System.currentTimeMillis()
        handler.post {
            try {
                val b = d.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
                b.addTarget(r.surface)
                common(b)
                // 距離から決めたピント（手動）。分からないとき・固定焦点の端末はプレビューの AF のまま
                val manual = focusD > 0f && minFocusD > 0f
                if (manual) {
                    b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
                    b.set(CaptureRequest.LENS_FOCUS_DISTANCE, focusD.coerceIn(0f, minFocusD))
                }
                b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
                b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, (p.timeS * 1e9).toLong())
                b.set(CaptureRequest.SENSOR_SENSITIVITY, p.iso)
                b.set(CaptureRequest.SENSOR_FRAME_DURATION, kotlin.math.max(33_333_333L, (p.timeS * 1e9).toLong()))
                // v0.79.1：写真（IspConfig）は輪郭強調を切って自前で仕上げる。スキャンは貼り付けの色・縁の位置が要るので輪郭強調は切る
                // （縁の白い縁取りが輪郭・模様をずらす）。ノイズ除去は自前の処理が無いので ISP に任せたまま（写真とは用途が違う）
                b.set(CaptureRequest.NOISE_REDUCTION_MODE, CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY)
                b.set(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_OFF)
                lastPlan = p
                wantTs = -1L
                // レンズを送る 1 枚（捨てる）→ 本番。手動のピントでないときは本番だけ
                b.setTag(REAL)
                val real = b.build()
                // v0.88.0：送る 1 枚では足りず 254 枚中 228 枚がレンズの動いている間だった（175309）→ LEAD_FRAMES 枚（約 0.1 s）待つ
                val lead = b.apply { setTag(LEAD) }.build()
                val reqs = if (manual) List(LEAD_FRAMES) { lead } + real else listOf(real)
                s.captureBurst(reqs, object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureStarted(cs: CameraCaptureSession, req: CaptureRequest, timestamp: Long, frameNumber: Long) {
                        if (req.tag == REAL) wantTs = timestamp
                    }
                    override fun onCaptureCompleted(cs: CameraCaptureSession, req: CaptureRequest, res: TotalCaptureResult) {
                        if (req.tag != REAL) return
                        if (res.get(CaptureResult.LENS_STATE) == CameraMetadata.LENS_STATE_MOVING) stillsLensMoving++
                        val ts = res.get(CaptureResult.SENSOR_TIMESTAMP) ?: return
                        val t = (res.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: (p.timeS * 1e9).toLong()) / 1e9f
                        val iso = res.get(CaptureResult.SENSOR_SENSITIVITY) ?: p.iso
                        val focus = res.get(CaptureResult.LENS_FOCUS_DISTANCE) ?: -1f
                        metaByTs[ts] = Meta(index, t, iso, focus); pair(ts)
                    }
                    override fun onCaptureFailed(cs: CameraCaptureSession, req: CaptureRequest, f: android.hardware.camera2.CaptureFailure) {
                        if (req.tag != REAL) return
                        stillsFailed++; busySinceMs = 0L
                    }
                }, handler)
                stillsTaken++
            } catch (x: Exception) { stillsFailed++; busySinceMs = 0L }
        }
        return true
    }

    /** YUV_420_888 → NV21 → JPEG（品質 92）。行の幅・画素の間隔は機種ごとに違うので 1 画素ずつ読む */
    private fun toJpeg(img: android.media.Image): ByteArray {
        val w = img.width; val h = img.height
        val nv = ByteArray(w * h * 3 / 2)
        val y = img.planes[0]; val yb = y.buffer; val yr = y.rowStride; val yp = y.pixelStride
        var o = 0
        for (r in 0 until h) { val base = r * yr; if (yp == 1) { yb.position(base); yb.get(nv, o, w); o += w } else for (c in 0 until w) nv[o++] = yb.get(base + c * yp) }
        val u = img.planes[1]; val v = img.planes[2]; val ub = u.buffer; val vb = v.buffer
        val ur = u.rowStride; val up = u.pixelStride; val vr = v.rowStride; val vp = v.pixelStride
        for (r in 0 until h / 2) for (c in 0 until w / 2) { nv[o++] = vb.get(r * vr + c * vp); nv[o++] = ub.get(r * ur + c * up) }
        val out = java.io.ByteArrayOutputStream(w * h / 4)
        android.graphics.YuvImage(nv, ImageFormat.NV21, w, h, null).compressToJpeg(android.graphics.Rect(0, 0, w, h), 92, out)
        return out.toByteArray()
    }

    /** 画像と結果がそろったら保存する（handler のスレッド） */
    private fun pair(ts: Long) {
        // 組にならなかった古いものは捨てる（溜めない）
        while (metaByTs.size > 4) metaByTs.keys.minOrNull()?.let { metaByTs.remove(it) }
        while (imageByTs.size > 2) imageByTs.keys.minOrNull()?.let { imageByTs.remove(it) }
        val m = metaByTs[ts] ?: return; val b = imageByTs[ts] ?: return
        metaByTs.remove(ts); imageByTs.remove(ts)
        busySinceMs = 0L
        try {
            val f = File(dir, "still_%04d.jpg".format(m.index))
            f.writeBytes(b)
            stillsSaved++
            val sz = stillSize ?: Size(0, 0)
            onStill?.invoke(Still(m.index, ts, f, sz.width, sz.height, m.exposureS, m.iso, m.focus))
            onInfo("写真：静止画 1/%.0f s ISO %d".format(1f / m.exposureS, m.iso))
        } catch (x: Exception) { stillsFailed++ }
    }

    /** ARCore を止めてからカメラを閉じる（閉じ終わるまで最大 1.5 s 待つ） */
    fun close() {
        closing = true
        if (arActive) { try { session.pause() } catch (x: Exception) {}; arActive = false }
        handler.post {
            try { capture?.close() } catch (x: Exception) {}
            capture = null
            try { device?.close() } catch (x: Exception) {}
            device = null
        }
        closed?.await(1500, TimeUnit.MILLISECONDS)
        busySinceMs = 0L
    }

    fun release() { try { reader?.close() } catch (x: Exception) {}; reader = null; thread.quitSafely() }

    companion object {
        /** 静止画の幅の上限（4080×2296 なら約 940 万画素） */
        const val MAX_STILL_W = 4096
        /** 静止画の ISO の上限（これを超える暗さではシャッターを遅くする） */
        const val STILL_ISO_MAX = 3200
        /** AF で見る画面中央の割合（縦横とも） */
        const val AF_REGION_SHARE = 0.3f
        const val LEAD_FRAMES = 3
        private const val LEAD = "lead"
        private const val REAL = "real"
    }
}
