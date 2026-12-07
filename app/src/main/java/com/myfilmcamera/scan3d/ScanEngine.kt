package com.myfilmcamera.scan3d

import android.content.ContentValues
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.media.Image
import android.opengl.GLES20
import android.opengl.Matrix
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import com.google.ar.core.Camera
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame
import com.google.ar.core.ImageMetadata
import com.google.ar.core.Session
import com.google.ar.core.TrackingState
import com.myfilmcamera.save.MediaFiles
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.math.min

/** 画面に出す状態（主スレッドへ渡す写し） */
data class ScanUi(
    val phase: ScanEngine.Phase = ScanEngine.Phase.AIM,
    val boxSize: Float = ScanParams.OBJECT.boxDefaultM,
    val tracking: Boolean = false,
    val verdict: ScanGuide.Verdict? = null,
    val keyframes: Int = 0,
    val coverage: BooleanArray = BooleanArray(ScanParams.COVER_AZ * ScanParams.COVER_EL),
    val voxels: Int = 0,
    val full: Boolean = false,
    /** 机より上の大きさ [mm]：幅・奥行き・高さ */
    val dimsMm: FloatArray? = null,
    val triangles: Int = 0,
    val message: String? = null,
)

/**
 * 3D スキャンの本体。GL スレッドで ARCore のコマを受け、使うコマを選び、積み上げは専用のスレッド 1 本で行う。
 * 積み上げ・面の取り出し・保存・コマの記録はすべて同じスレッド（worker）で行うので、Tsdf に鍵は要らない。
 */
class ScanEngine(private val context: Context, private val onUi: (ScanUi) -> Unit) {
    enum class Phase { AIM, READY, SCANNING, BUILDING, PREVIEW, SAVING }

    val params = ScanParams.OBJECT
    private val version: String =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"
    var session: Session? = null
    private val gl = ScanGl()
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "scan3d").apply { priority = Thread.NORM_PRIORITY - 1 } }
    private val pending = AtomicInteger(0)

    @Volatile var phase = Phase.AIM; private set
    @Volatile var boxSize = params.boxDefaultM; private set
    @Volatile private var boxBottom: FloatArray? = null // 箱の底の中心（机の面より少し下）
    private var tableY = 0f

    // センサー（主スレッドから書く）
    @Volatile var omega = 0f
    @Volatile var gravity: FloatArray? = null

    // 画面
    @Volatile private var displayRotation = 0
    fun setRotation(r: Int) { displayRotation = r; geometryDirty = true }
    private var viewW = 1; private var viewH = 1
    @Volatile private var geometryDirty = true
    @Volatile private var tap: FloatArray? = null

    // 撮影中（worker が持つ）
    @Volatile private var tsdf: Tsdf? = null
    private var selector = ScanGuide.KeyframeSelector(params)
    private var coverage = ScanGuide.Coverage(floatArrayOf(0f, 0f, 0f))
    private val frames = ArrayList<FrameRecord>()
    private val jpegs = ArrayList<File>()
    private var depthK: Intrinsics? = null
    private var colorK: Intrinsics? = null
    private var mesh: Mesh? = null
    private var lastPreviewMs = 0L
    private var dirty = false

    @Volatile private var newPoints: FloatArray? = null
    @Volatile private var pointsChanged = false
    private var verdict: ScanGuide.Verdict? = null
    private var tracking = false
    private var lastUiMs = 0L
    @Volatile private var dims: FloatArray? = null
    @Volatile private var triangles = 0
    @Volatile private var message: String? = null

    private val proj = FloatArray(16); private val view = FloatArray(16); private val mvp = FloatArray(16)
    private val camM = FloatArray(16)

    // ------------------------------------------------------------ 主スレッドからの操作

    fun onTap(x: Float, y: Float) { if (phase == Phase.AIM || phase == Phase.READY) tap = floatArrayOf(x, y) }

    fun onScale(f: Float) {
        if (phase != Phase.AIM && phase != Phase.READY) return
        boxSize = params.clampBox(boxSize * f)
        boxBottom?.let { boxBottom = floatArrayOf(it[0], tableY - margin(), it[2]) }
        push(true)
    }

    fun start() {
        val b = boxBottom ?: run { say("対象を置いた面をタップして、範囲の箱を置いてください"); return }
        if (phase != Phase.READY) return
        val size = boxSize
        val center = floatArrayOf(b[0], b[1] + size / 2, b[2])
        phase = Phase.SCANNING
        message = null
        worker.execute {
            tsdf = Tsdf(params, center, size)
            selector = ScanGuide.KeyframeSelector(params)
            coverage = ScanGuide.Coverage(center)
            frames.clear(); clearJpegs(); mesh = null; dirty = false
            dims = null; triangles = 0
        }
        newPoints = null; pointsChanged = true
        push(true)
    }

    fun stop() {
        if (phase != Phase.SCANNING) return
        phase = Phase.BUILDING
        push(true)
        worker.execute {
            val t = tsdf ?: return@execute
            val m = SurfaceNets.extract(t)
            mesh = m
            publishPoints(m)
            measure(m, t)
            phase = Phase.PREVIEW
            message = if (m.triangleCount == 0) "面ができませんでした。もう少しゆっくり、近くから一周してください" else null
            push(true)
        }
    }

    fun save() {
        if (phase != Phase.PREVIEW) return
        phase = Phase.SAVING
        push(true)
        worker.execute {
            val msg = try { "保存しました：" + store() } catch (e: Exception) { "保存できませんでした：${e.message}" }
            resetOnWorker()
            phase = Phase.READY
            message = msg
            push(true)
        }
    }

    fun discard() {
        if (phase != Phase.PREVIEW && phase != Phase.SCANNING) return
        worker.execute { resetOnWorker(); phase = Phase.READY; message = "破棄しました"; push(true) }
    }

    fun release() {
        worker.execute { clearJpegs() }
        worker.shutdown()
    }

    private fun resetOnWorker() {
        tsdf = null; mesh = null; frames.clear(); clearJpegs(); dims = null; triangles = 0
        newPoints = null; pointsChanged = true
    }

    private fun clearJpegs() { jpegs.forEach { it.delete() }; jpegs.clear() }

    private fun say(s: String) { message = s; push(true) }

    // ------------------------------------------------------------ GL スレッド

    fun onSurfaceCreated() {
        gl.init()
        session?.setCameraTextureName(gl.cameraTexture)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
    }

    fun onSurfaceChanged(w: Int, h: Int) {
        viewW = w; viewH = h; geometryDirty = true
        GLES20.glViewport(0, 0, w, h)
    }

    fun onDrawFrame() {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        val s = session ?: return
        if (geometryDirty) { s.setDisplayGeometry(displayRotation, viewW, viewH); geometryDirty = false }
        s.setCameraTextureName(gl.cameraTexture)
        val frame = try { s.update() } catch (e: Exception) { return }
        if (frame.hasDisplayGeometryChanged())
            frame.transformCoordinates2d(Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES, gl.quadNdc,
                Coordinates2d.TEXTURE_NORMALIZED, gl.quadUv)
        if (frame.timestamp == 0L) return
        gl.drawBackground()

        val cam = frame.camera
        tracking = cam.trackingState == TrackingState.TRACKING
        tap?.let { t -> tap = null; if (tracking) placeBox(frame, t[0], t[1]) }

        if (pointsChanged) { pointsChanged = false; gl.setPoints(newPoints) }
        if (tracking) {
            cam.getProjectionMatrix(proj, 0, 0.05f, 20f)
            cam.getViewMatrix(view, 0)
            Matrix.multiplyMM(mvp, 0, proj, 0, view, 0)
            gl.drawPoints(mvp, 4f)
            boxBottom?.let {
                val scanning = phase == Phase.SCANNING
                gl.drawBox(mvp, it, boxSize, if (scanning) 1f else 0.3f, if (scanning) 0.3f else 0.9f, 0.3f)
            }
            if (phase == Phase.SCANNING) processFrame(frame, cam)
        } else if (phase == Phase.SCANNING) {
            verdict = ScanGuide.Verdict.NOT_TRACKING
        }
        push(false)
    }

    private fun margin() = 2 * params.voxelFor(boxSize)

    private fun placeBox(frame: Frame, x: Float, y: Float) {
        val hit = frame.hitTest(x, y).firstOrNull() ?: run { say("面が見つかりません。端末を少し動かしてからタップしてください"); return }
        val p = hit.hitPose
        tableY = p.ty()
        // 机の面も箱に入れる（底を 2 ボクセル下げる）。大きさは机より上で測る
        boxBottom = floatArrayOf(p.tx(), tableY - margin(), p.tz())
        phase = Phase.READY
        message = null
        push(true)
    }

    private fun processFrame(frame: Frame, cam: Camera) {
        val t = tsdf ?: return
        val raw = try { frame.acquireRawDepthImage16Bits() } catch (e: Exception) { return }
        try {
            if (raw.timestamp != frame.timestamp) return // 新しい深度がない
            val exposureS = try { frame.imageMetadata.getLong(ImageMetadata.SENSOR_EXPOSURE_TIME) / 1e9f } catch (e: Exception) { 1f / 30 }
            val ki = cam.imageIntrinsics
            val fl = ki.focalLength; val pp = ki.principalPoint; val dim = ki.imageDimensions
            val imgK = Intrinsics(fl[0], fl[1], pp[0], pp[1], dim[0], dim[1])
            val blur = ScanGuide.blurPx(omega, exposureS, fl[0])
            val g = gravity
            val gDeg = if (g == null) 0f else ScanGuide.angleDeg(frame.androidSensorPose.inverse().rotateVector(floatArrayOf(0f, 1f, 0f)), g)
            cam.pose.toMatrix(camM, 0)
            val rGl = floatArrayOf(camM[0], camM[4], camM[8], camM[1], camM[5], camM[9], camM[2], camM[6], camM[10])
            val pose = Pose.fromGl(rGl, floatArrayOf(camM[12], camM[13], camM[14]))
            val v = selector.judge(pose, true, blur, gDeg)
            verdict = v
            if (v != ScanGuide.Verdict.OK) return
            if (pending.get() >= 2) return // 積み上げが追いつかない間は使わない
            selector.accept(pose, true, blur, gDeg)

            val dw = raw.width; val dh = raw.height
            val depth = depthMeters(raw)
            val conf = try { frame.acquireRawDepthConfidenceImage().use { confidence(it, dw, dh) } } catch (e: Exception) { null }
            val yuv = try { frame.acquireCameraImage().use { nv21(it) } } catch (e: Exception) { null }
            val rec = FrameRecord(frame.timestamp, pose, g?.copyOf() ?: FloatArray(3), exposureS, blur, gDeg)
            val dK = imgK.scaled(dw, dh)
            pending.incrementAndGet()
            worker.execute {
                try { integrate(t, depth, conf, dK, pose, yuv, imgK, rec) } finally { pending.decrementAndGet() }
            }
        } finally { raw.close() }
    }

    // ------------------------------------------------------------ worker

    private fun integrate(t: Tsdf, depth: FloatArray, conf: FloatArray?, dK: Intrinsics, pose: Pose,
                          yuv: Triple<ByteArray, Int, Int>?, imgK: Intrinsics, rec: FrameRecord) {
        if (tsdf !== t || phase != Phase.SCANNING) return
        depthK = dK; colorK = imgK
        if (yuv != null) {
            val (nv, w, h) = yuv
            val rgb = nv21ToRgb(nv, w, h, 2)
            t.integrate(depth, conf, dK, pose, rgb, w / 2, h / 2)
            if (jpegs.size < MAX_FRAMES) {
                val f = File(context.cacheDir, "scan_%04d.jpg".format(frames.size))
                runCatching { FileOutputStream(f).use { YuvImage(nv, ImageFormat.NV21, w, h, null).compressToJpeg(Rect(0, 0, w, h), 90, it) } }
                jpegs += f
            }
        } else t.integrate(depth, conf, dK, pose)
        frames += rec
        coverage.mark(pose.t)
        dirty = true
        val now = System.currentTimeMillis()
        if (now - lastPreviewMs > PREVIEW_MS) {
            lastPreviewMs = now
            publishPoints(SurfaceNets.extract(t, removeSmallParts = false))
            dirty = false
        }
    }

    private fun publishPoints(m: Mesh) {
        val n = m.vertexCount
        val step = max(1, n / MAX_POINTS)
        val out = FloatArray(((n + step - 1) / step) * 6)
        var o = 0
        var i = 0
        while (i < n) {
            out[o++] = m.positions[i * 3]; out[o++] = m.positions[i * 3 + 1]; out[o++] = m.positions[i * 3 + 2]
            val c = m.colors[i]
            out[o++] = ((c shr 16) and 255) / 255f; out[o++] = ((c shr 8) and 255) / 255f; out[o++] = (c and 255) / 255f
            i += step
        }
        newPoints = out.copyOf(o); pointsChanged = true
    }

    /** 机より 3 ボクセル上の頂点で幅・奥行きを、机からの高さを測る [mm] */
    private fun measure(m: Mesh, t: Tsdf) {
        val floor = tableY + 3 * t.voxel
        var x0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var z0 = Float.MAX_VALUE; var z1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
        var n = 0
        for (v in 0 until m.vertexCount) {
            val y = m.positions[v * 3 + 1]
            if (y < floor) continue
            val x = m.positions[v * 3]; val z = m.positions[v * 3 + 2]
            x0 = min(x0, x); x1 = max(x1, x); z0 = min(z0, z); z1 = max(z1, z); y1 = max(y1, y); n++
        }
        dims = if (n == 0) null else floatArrayOf((x1 - x0) * 1000, (z1 - z0) * 1000, (y1 - tableY) * 1000)
        triangles = m.triangleCount
    }

    /** Documents/MyFilmCamera/Scan_<日時>/ に書く。戻り値は保存先 */
    private fun store(): String {
        val m = mesh ?: error("メッシュがありません")
        val t = tsdf ?: error("データがありません")
        val dir = MediaFiles.DOC_DIR + "/Scan_" + MediaFiles.stamp() + "/"
        val origin = t.origin()
        write(dir, "model.glb", "model/gltf-binary") { ScanExport.writeGlb(m, origin, it, "MyFilmCamera $version") }
        write(dir, "points.ply", "application/octet-stream") { ScanExport.writePly(m, origin, it) }
        val meta = ScanMeta(version, params.target, t.boxCenter, t.boxSize, t.voxel,
            depthK ?: Intrinsics(1f, 1f, 0f, 0f, 1, 1), colorK, frames.toList())
        write(dir, "scan.json", "application/json") { it.write(ScanExport.metaJson(meta).toByteArray(Charsets.UTF_8)) }
        for ((i, f) in jpegs.withIndex()) if (f.exists())
            write(dir + "frames/", "%04d.jpg".format(i), "image/jpeg") { out -> f.inputStream().use { it.copyTo(out) } }
        return dir
    }

    private fun write(dir: String, name: String, mime: String, body: (java.io.OutputStream) -> Unit) {
        val r = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, dir)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = r.insert(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values) ?: error("$name を登録できません")
        try {
            r.openOutputStream(uri)?.use { body(it) } ?: error("$name を開けません")
            r.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) { r.delete(uri, null, null); throw e }
    }

    // ------------------------------------------------------------ 状態を画面へ

    private fun push(force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastUiMs < 250) return
        lastUiMs = now
        val ui = ScanUi(phase, boxSize, tracking, verdict, selector.accepted, coverage.cells.copyOf(),
            tsdf?.voxelCount ?: 0, tsdf?.full ?: false, dims, triangles, message)
        main.post { onUi(ui) }
    }

    companion object {
        const val MAX_FRAMES = 400
        const val MAX_POINTS = 120_000
        const val PREVIEW_MS = 1500L

        /** 16 bit の深度 [mm] → [m]（0 は無効） */
        internal fun depthMeters(img: Image): FloatArray {
            val w = img.width; val h = img.height
            val p = img.planes[0]
            val b = p.buffer.order(ByteOrder.LITTLE_ENDIAN)
            val rs = p.rowStride; val ps = p.pixelStride
            val out = FloatArray(w * h)
            for (v in 0 until h) for (u in 0 until w) out[v * w + u] = (b.getShort(v * rs + u * ps).toInt() and 0xFFFF) / 1000f
            return out
        }

        /** 確からしさ（8 bit）→ 0〜1 */
        internal fun confidence(img: Image, w: Int, h: Int): FloatArray? {
            if (img.width != w || img.height != h) return null
            val p = img.planes[0]
            val b = p.buffer
            val rs = p.rowStride; val ps = p.pixelStride
            val out = FloatArray(w * h)
            for (v in 0 until h) for (u in 0 until w) out[v * w + u] = (b.get(v * rs + u * ps).toInt() and 0xFF) / 255f
            return out
        }

        /** YUV_420_888 → NV21（幅・高さと一緒に） */
        internal fun nv21(img: Image): Triple<ByteArray, Int, Int> {
            val w = img.width; val h = img.height
            val out = ByteArray(w * h * 3 / 2)
            val y = img.planes[0]; val u = img.planes[1]; val v = img.planes[2]
            val yb = y.buffer; val ub = u.buffer; val vb = v.buffer
            var o = 0
            for (r in 0 until h) {
                val base = r * y.rowStride
                if (y.pixelStride == 1) { yb.position(base); yb.get(out, o, w); o += w }
                else for (c in 0 until w) out[o++] = yb.get(base + c * y.pixelStride)
            }
            for (r in 0 until h / 2) for (c in 0 until w / 2) {
                out[o++] = vb.get(r * v.rowStride + c * v.pixelStride)
                out[o++] = ub.get(r * u.rowStride + c * u.pixelStride)
            }
            return Triple(out, w, h)
        }

        /** NV21 → sRGB（0xRRGGBB）、step 画素ごとに間引く */
        internal fun nv21ToRgb(nv: ByteArray, w: Int, h: Int, step: Int): IntArray {
            val ow = w / step; val oh = h / step
            val out = IntArray(ow * oh)
            for (oy in 0 until oh) for (ox in 0 until ow) {
                val x = ox * step; val y = oy * step
                val yy = (nv[y * w + x].toInt() and 0xFF) - 16
                val ci = w * h + (y / 2) * w + (x / 2) * 2
                val vv = (nv[ci].toInt() and 0xFF) - 128; val uu = (nv[ci + 1].toInt() and 0xFF) - 128
                val c = 1.164f * max(0, yy)
                val r = (c + 1.596f * vv).toInt().coerceIn(0, 255)
                val g = (c - 0.392f * uu - 0.813f * vv).toInt().coerceIn(0, 255)
                val b = (c + 2.017f * uu).toInt().coerceIn(0, 255)
                out[oy * ow + ox] = (r shl 16) or (g shl 8) or b
            }
            return out
        }
    }
}
