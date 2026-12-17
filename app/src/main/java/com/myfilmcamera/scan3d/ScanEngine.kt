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
import com.google.ar.core.Anchor
import com.google.ar.core.Camera
import com.google.ar.core.Plane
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
import kotlin.math.abs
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
    /** 追跡が外れている理由（外れていなければ null） */
    val lost: String? = null,
    /** 箱の中心までの距離 [m]（分からなければ null） */
    val distM: Float? = null,
    /** 動きが速い（追跡が切れやすい） */
    val fast: Boolean = false,
    /** モデルを見ている（AR の映像ではなく） */
    val viewing: Boolean = false,
    /** 撮った写真の枚数 */
    val photos: Int = 0,
    /** 診断の 1 行（コマがどこで捨てられたか） */
    val diag: String = "",
    /** いまの端末の位置の升目（升目の外は −1） */
    val camCell: Int = -1,
    /** 追跡が外れている（または戻って落ち着くのを待っている）ときの、最後の写真（戻る目印） */
    val lostThumb: android.graphics.Bitmap? = null,
    /** 外れてから回った角度 [°]（ジャイロ） */
    val turnDeg: Float = 0f,
    /** 戻って、落ち着くのを待っている */
    val settling: Boolean = false,
)

/**
 * 3D スキャンの本体。GL スレッドで ARCore のコマを受け、使うコマを選び、積み上げは専用のスレッド 1 本で行う。
 * 積み上げ・面の取り出し・保存・コマの記録はすべて同じスレッド（worker）で行うので、Tsdf に鍵は要らない。
 */
class ScanEngine(private val context: Context, @Volatile var onUi: (ScanUi) -> Unit) {
    enum class Phase { AIM, READY, SCANNING, BUILDING, PREVIEW, SAVING, VIEW }

    // ------------------------------------------------------------ 画面を閉じても処理を続ける（v0.63.2）
    /** 撮影後の処理中（仕上げ・保存）。この間は画面が閉じられても engine を捨てない */
    val busy get() = phase == Phase.BUILDING || phase == Phase.SAVING
    /** 捨てると困る結果がある（処理中か、保存前の仕上がり） */
    val keep get() = busy || phase == Phase.PREVIEW
    /** 画面が前に出ているか（終わったときに通知を残すかどうか） */
    @Volatile var visible = true

    /** 画面を作り直したとき：新しい ARCore のセッションにつなぎ直す。古いアンカーは使えないので捨てる（モデルを見るのには要らない） */
    /** 画面に今の状態を送り直す（つなぎ直したとき） */
    fun refreshUi() = push(true)

    fun attachSession(s: Session) {
        if (session !== s) { anchor = null; session = s }
    }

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
    // 箱はアンカーに結びつける。ARCore が地図を補正すると世界の座標はずれるが、アンカーは物についてくる。
    // 箱・積み上げ・書き出しの座標はすべてアンカー基準（原点＝タップした机の点、+Y 上、単位 m）
    @Volatile private var anchor: Anchor? = null
    @Volatile private var camCell = -1
    @Volatile private var boxBottom: FloatArray? = null // 箱の底の中心（アンカー基準。机の面より少し下）
    private var tableY = 0f

    // センサー（主スレッドから書く）
    @Volatile var omega = 0f

    // ------------------------------------------------------------ 追跡が外れたとき（v0.63.0）
    // 外れている間はジャイロで回転を積分し、戻ったら ARCore の姿勢の回転と比べる。角度は座標の向きによらないので
    // 端末とカメラの軸の対応を考えずに比べられる。合わなければ「区切り」を増やし、仕上げは一番大きな区切りだけを使う
    @Volatile private var lostSinceNs = 0L
    @Volatile private var resumeAtNs = 0L
    @Volatile private var segment = 0
    @Volatile private var turnDeg = 0f
    private var lastGoodRel: com.google.ar.core.Pose? = null
    private val gq = doubleArrayOf(1.0, 0.0, 0.0, 0.0)
    private var gyroTs = 0L
    @Volatile private var lastThumb: android.graphics.Bitmap? = null

    /** ジャイロの生の値（主スレッドから） */
    fun onGyro(x: Float, y: Float, z: Float, tsNs: Long) {
        omega = ScanGuide.omega(x, y, z)
        val dt = if (gyroTs == 0L) 0.0 else (tsNs - gyroTs) / 1e9
        gyroTs = tsNs
        // v0.80.0：間の空いた標本も捨てずに 0.1 s までで積む（捨てると回転を小さく見積もり、区切りの誤判定になっていた：実機 213327 ジャイロ 73° / 姿勢 176°）
        if (lostSinceNs == 0L || dt <= 0.0) return
        val dtc = min(dt, 0.1)
        val wn = kotlin.math.sqrt((x * x + y * y + z * z).toDouble()); if (wn < 1e-9) return
        val h = wn * dtc / 2; val sn = kotlin.math.sin(h) / wn
        val b0 = kotlin.math.cos(h); val b1 = x * sn; val b2 = y * sn; val b3 = z * sn
        synchronized(gq) {
            val a0 = gq[0]; val a1 = gq[1]; val a2 = gq[2]; val a3 = gq[3]
            gq[0] = a0 * b0 - a1 * b1 - a2 * b2 - a3 * b3
            gq[1] = a0 * b1 + a1 * b0 + a2 * b3 - a3 * b2
            gq[2] = a0 * b2 - a1 * b3 + a2 * b0 + a3 * b1
            gq[3] = a0 * b3 + a1 * b2 - a2 * b1 + a3 * b0
            turnDeg = Math.toDegrees(2 * kotlin.math.acos(abs(gq[0]).coerceAtMost(1.0))).toFloat()
        }
    }

    /** 走査中の追跡の見張り。true なら、このコマは使ってよい */
    private fun watchTracking(cam: Camera, a: Anchor): Boolean {
        val now = System.nanoTime()
        if (!tracking) {
            if (lostSinceNs == 0L) { synchronized(gq) { gq[0] = 1.0; gq[1] = 0.0; gq[2] = 0.0; gq[3] = 0.0 }; turnDeg = 0f; lostSinceNs = now }
            return false
        }
        val rel = a.pose.inverse().compose(cam.pose)
        if (lostSinceNs != 0L) {
            val gapMs = (now - lostSinceNs) / 1_000_000
            val lg = lastGoodRel
            var newSeg = gapMs > ScanParams.SEG_GAP_MS
            var poseDeg = 0f; var moveMm = 0f
            if (lg != null) {
                val q1 = lg.rotationQuaternion; val q2 = rel.rotationQuaternion
                val dot = abs(q1[0] * q2[0] + q1[1] * q2[1] + q1[2] * q2[2] + q1[3] * q2[3]).coerceAtMost(1f)
                poseDeg = Math.toDegrees(2 * kotlin.math.acos(dot.toDouble())).toFloat()
                val dx = rel.tx() - lg.tx(); val dy = rel.ty() - lg.ty(); val dz = rel.tz() - lg.tz()
                val move = kotlin.math.sqrt(dx * dx + dy * dy + dz * dz); moveMm = move * 1000
                if (abs(poseDeg - turnDeg) > ScanParams.SEG_ROT_DEG) newSeg = true
                if (gapMs < 1500 && move > ScanParams.SEG_MOVE_M) newSeg = true
            }
            if (newSeg && photoCount.get() > 0) segment++
            diag.recovered(gapMs, poseDeg, turnDeg, moveMm, newSeg)
            lostSinceNs = 0L; lastPhoto = null
            resumeAtNs = now + ScanParams.QUARANTINE_MS * 1_000_000
        }
        if (now < resumeAtNs) return false
        lastGoodRel = rel
        return true
    }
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
    // 保存する写真（コマの番号と一時ファイル）。間隔を空けて選ぶ（多視点ステレオ・色を貼る用）
    private val jpegs = ArrayList<Pair<Int, File>>()
    private val photos = ArrayList<PhotoRecord>()
    // 写真の判定は GL スレッドで（撮った枚数・最後の写真の姿勢）
    private var lastPhoto: Pose? = null
    /** 静止画で撮るときのプレビューのぶれの緩め（v0.75.0） */
    private val STILL_BLUR_RELAX = 1.6f
    @Volatile private var lastObjLuma = -1f
    private val photoCount = AtomicInteger(0)
    // v0.69.0：升目（−1〜59 を 0〜60 に）ごとの、残している写真の枚数と一番大きなぶれ。写真は worker で入れ替える
    private val photoCell = HashMap<Int, Int>()
    private val cellCount = IntArray(ScanParams.COVER_AZ * ScanParams.COVER_EL + 1)
    private val cellWorst = FloatArray(ScanParams.COVER_AZ * ScanParams.COVER_EL + 1)
    @Volatile private var replaced = 0

    /** worker で呼ぶ。升目の写真が PHOTO_PER_CELL 枚を超えたら、一番ぶれた 1 枚を消す */
    private fun prune(slot: Int) {
        val inCell = photos.filter { photoCell[it.index] == slot }
        if (inCell.size > PHOTO_PER_CELL) {
            val worst = inCell.maxByOrNull { it.blurPx }!!
            photos.remove(worst); photoCell.remove(worst.index)
            jpegs.firstOrNull { it.first == worst.index }?.let { it.second.delete(); jpegs.remove(it) }
            stills.remove(worst.index)?.s?.file?.delete()
            replaced++
        }
        val rest = photos.filter { photoCell[it.index] == slot }
        cellCount[slot] = rest.size; cellWorst[slot] = rest.maxOfOrNull { it.blurPx } ?: 0f
    }
    private val photoPending = AtomicInteger(0)
    private var lastFrameTs = 0L
    private var depthK: Intrinsics? = null
    private var colorK: Intrinsics? = null
    private var mesh: Mesh? = null
    @Volatile private var textured: ScanTexture.Result? = null // v0.67.0：保存する GLB（減らした面＋写真）
    private var lastPreviewMs = 0L

    @Volatile private var newPoints: FloatArray? = null
    @Volatile private var pointsChanged = false
    private var verdict: ScanGuide.Verdict? = null
    private var tracking = false
    @Volatile private var lost: String? = null
    private var lastUiMs = 0L
    @Volatile private var dims: FloatArray? = null
    @Volatile private var triangles = 0
    @Volatile private var message: String? = null
    private val diag = ScanDiag()

    // 直近のコマの記録（深度は映像より遅れて届くので、深度の時刻でこれを引く）
    /** camTs：カメラ（camera2）の時刻。静止画は camera2 の時刻で届き、ARCore の frame.timestamp とは基準が違う（v0.76.6） */
    private class Seen(val ts: Long, val ar: com.google.ar.core.Pose, val pose: Pose, val blur: Float, val gDeg: Float, val exposureS: Float, val gravity: FloatArray, val camTs: Long = ts)
    private val seen = ArrayDeque<Seen>()
    private var lastDepthTs = 0L

    private val proj = FloatArray(16); private val view = FloatArray(16); private val mvp = FloatArray(16)
    private val camM = FloatArray(16)
    private val anchorM = FloatArray(16); private val vm = FloatArray(16)

    // ------------------------------------------------------------ 主スレッドからの操作

    fun onTap(x: Float, y: Float) { if (phase == Phase.AIM || phase == Phase.READY) tap = floatArrayOf(x, y) }

    // ------------------------------------------------------------ モデルを見る（PREVIEW・VIEW）
    @Volatile var viewing = false; private set
    @Volatile private var viewMesh: Mesh? = null
    @Volatile private var viewTex: ViewTex? = null
    @Volatile private var meshChanged = false
    @Volatile private var yaw = 30f
    @Volatile private var pitch = 25f
    @Volatile private var zoom = 1f
    private var viewCenter = floatArrayOf(0f, 0f, 0f)
    private var viewRadius = 0.1f

    private fun showModel(m: Mesh?, tex: ViewTex? = null) {
        viewMesh = m; viewTex = tex; meshChanged = true
        if (m != null && m.vertexCount > 0) {
            val mn = FloatArray(3) { Float.MAX_VALUE }; val mx = FloatArray(3) { -Float.MAX_VALUE }
            for (i in 0 until m.vertexCount) for (c in 0 until 3) { val v = m.positions[i * 3 + c]; if (v < mn[c]) mn[c] = v; if (v > mx[c]) mx[c] = v }
            viewCenter = FloatArray(3) { (mn[it] + mx[it]) / 2 }
            viewRadius = max(0.02f, kotlin.math.sqrt((mx[0] - mn[0]) * (mx[0] - mn[0]) + (mx[1] - mn[1]) * (mx[1] - mn[1]) + (mx[2] - mn[2]) * (mx[2] - mn[2])) / 2)
            yaw = 30f; pitch = 25f; zoom = 1f
        }
    }

    /** モデルと AR の映像を切り替える（PREVIEW のとき） */
    fun toggleView() { if (phase == Phase.PREVIEW) { viewing = !viewing; push(true) } }

    fun onDrag(dx: Float, dy: Float) {
        if (!viewing) return
        yaw -= dx * 0.4f
        pitch = (pitch + dy * 0.4f).coerceIn(-85f, 85f)
    }

    /** 保存したスキャンを開いて見る */
    fun openSaved(uri: android.net.Uri) {
        if (phase != Phase.AIM && phase != Phase.READY) return
        worker.execute {
            try {
                val (m, tex) = ScanLibrary.load(context, uri)
                showModel(m, tex); viewing = true; phase = Phase.VIEW
                dims = null; triangles = m.triangleCount; message = null
            } catch (e: Throwable) { message = "開けませんでした：${e.message}" }
            push(true)
        }
    }

    fun closeView() {
        if (phase != Phase.VIEW) return
        viewing = false; showModel(null); triangles = 0
        phase = if (boxBottom != null) Phase.READY else Phase.AIM
        push(true)
    }

    fun onScale(f: Float) {
        if (viewing) { zoom = (zoom * f).coerceIn(0.3f, 6f); return }
        if (phase != Phase.AIM && phase != Phase.READY) return
        boxSize = params.clampBox(boxSize * f)
        boxBottom?.let { boxBottom = floatArrayOf(it[0], tableY - margin(), it[2]) }
        push(true)
    }

    @Volatile private var starting = false
    fun start() {
        val b = boxBottom ?: run { say("対象を置いた面をタップして、範囲の箱を置いてください"); return }
        if (phase != Phase.READY || starting) return
        val size = boxSize
        val center = floatArrayOf(b[0], b[1] + size / 2, b[2])
        message = null
        // v0.79.1：先に全部を初期化し、最後に SCANNING にする（旧：先に SCANNING にしたため、GL スレッドが古い selector・coverage や
        // 消している途中の seen を使い、diag も書き込み中に 0 に戻していた）
        diag.reset(); seen.clear(); lastDepthTs = 0L; lastPhoto = null; photoCount.set(0); shutterAtStop = null
        segment = 0; lostSinceNs = 0L; resumeAtNs = 0L; lastGoodRel = null; lastThumb = null
        newPoints = null; pointsChanged = true
        starting = true
        worker.execute {
            selector = ScanGuide.KeyframeSelector(params)
            coverage = ScanGuide.Coverage(center)
            frames.clear(); clearJpegs(); mesh = null
            dims = null; triangles = 0
            tsdf = Tsdf(params, center, size)
            phase = Phase.SCANNING; starting = false
            push(true)
        }
        push(true)
    }

    /** v0.76.1：仕上げの中止。次の区切り（進み具合を出すところ）で止め、撮影に戻る */
    class BuildCancelled : RuntimeException("cancelled")
    @Volatile private var cancelBuild = false
    val cancelling get() = cancelBuild && phase == Phase.BUILDING
    fun cancelBuild() { if (phase == Phase.BUILDING) { cancelBuild = true; message = "中止しています…"; push(true) } }
    private fun checkCancel() { if (cancelBuild) throw BuildCancelled() }

    fun stop() {
        if (phase != Phase.SCANNING) return
        cancelBuild = false
        // v0.79.1：静止画の数は撮影を止めた時点で写し取る（保存時に読むと、作り直された画面の新しいカメラの 0 が出ていた）
        shutterAtStop = runCatching { shutterInfo() }.getOrDefault("?")
        phase = Phase.BUILDING
        push(true)
        if (!ScanWorkService.start(context, "3D モデルを仕上げています")) diag.error(IllegalStateException("前面サービスを始められません"))
        try { marker().writeText(java.text.SimpleDateFormat("HH:mm", java.util.Locale.JAPAN).format(java.util.Date())) } catch (e: Exception) {}
        worker.execute {
            try {
                val t = tsdf
                if (t != null) {
                    val t0 = System.nanoTime()
                    var m = SurfaceNets.extract(t, minWeight = ScanParams.EXTRACT_MIN_WEIGHT)
                    diag.buildMs = (System.nanoTime() - t0) / 1_000_000
                    mesh = m
                    publishPoints(m)
                    // 仕上げ：写真から細かい形を作り直す（失敗したら ARCore の深度の面のまま）
                    var tm: Tsdf = t
                    checkCancel()
                    if (photos.size >= MIN_REFINE_PHOTOS) refine(t)?.let { r ->
                        if (r.mesh.triangleCount >= 1000) { m = r.mesh; tm = r.tsdf; tsdf = r.tsdf; mesh = m; textured = r.textured; publishPoints(m) }
                    }
                    measure(m, tm)
                    // v0.70.0：写真を貼った面があれば、それを見せる（保存する model.glb と同じ）
                    val tx = textured
                    if (tx != null && tx.triangleCount > 0) showModel(tx.viewMesh(), tx.viewTex()) else showModel(m)
                    viewing = m.triangleCount > 0
                }
                message = if ((mesh?.triangleCount ?: 0) == 0) "面ができませんでした（使ったコマ ${frames.size}）。保存すると記録だけ残せます" else null
            } catch (e: BuildCancelled) {
                // 撮影に戻る。TSDF と写真は仕上げで置き換わる前のまま（置き換えは仕上げが成功したときだけ）
                cancelBuild = false
                viewing = false; showModel(null); textured = null
                phase = Phase.SCANNING; message = "仕上げを中止しました。続けて撮れます"
                push(true)
                ScanWorkService.finish(context, "", false)
                marker().delete()
                return@execute
            } catch (e: Throwable) {
                diag.error(e); message = "面を作れませんでした：${e.javaClass.simpleName}"
            }
            cancelBuild = false // 仕上げ後に押された中止は無視（形はもう置き換わっている）
            if (!visible) {
                // 裏で仕上がったときは自動で保存する（v0.63.3）。保存前の仕上がりをメモリに置いたままだと、アプリが終了されたときに失われる
                val msg = try { "裏で仕上げたので自動で保存しました：" + store() } catch (e: Throwable) { diag.error(e); "自動の保存に失敗しました：${e.message}" }
                resetOnWorker(); viewing = false; showModel(null)
                phase = Phase.READY; message = msg
                push(true)
                ScanWorkService.finish(context, msg + "（「保存したものを見る」で開けます）", true)
            } else {
                phase = Phase.PREVIEW
                push(true)
                ScanWorkService.finish(context, "", false)
            }
            marker().delete()
        }
    }

    /** 仕上げの途中であることの印（アプリが途中で終了されたかを、次に開いたときに知るため） */
    private fun marker() = java.io.File(context.filesDir, "scan_building.txt")

    /** 前回の仕上げが途中で終わっていたら、その知らせ（印は消す） */
    fun checkInterrupted() {
        val f = marker()
        if (!f.exists() || busy) return
        val at = try { f.readText() } catch (e: Exception) { "" }
        f.delete()
        message = "前回の仕上げ（$at に開始）は途中で終わりました。アプリが終了されたためです。撮り直してください"
        push(true)
    }

    fun save() {
        if (phase != Phase.PREVIEW) return
        phase = Phase.SAVING
        push(true)
        ScanWorkService.start(context, "3D モデルを保存しています")
        ScanWorkService.clearResult(context)
        worker.execute {
            val msg = try { "保存しました：" + store() } catch (e: Throwable) { diag.error(e); "保存できませんでした：${e.message}" }
            ScanWorkService.finish(context, msg, false)
            resetOnWorker()
            viewing = false; showModel(null)
            phase = Phase.READY
            message = msg
            push(true)
        }
    }

    fun discard() {
        if (phase != Phase.PREVIEW && phase != Phase.SCANNING) return
        worker.execute { resetOnWorker(); viewing = false; showModel(null); phase = Phase.READY; message = "破棄しました"; push(true) }
    }

    /**
     * v0.75.0：写真を静止画でも撮る（共有カメラのとき）。stillTaker(番号, 露出量) が false なら撮れない（前の 1 枚が届く前など）。
     * 届いた静止画は onStill で受け、GL のスレッドでその時刻の姿勢を前後のコマから補間して持つ
     */
    @Volatile var stillTaker: ((Int, Float) -> Boolean)? = null
    @Volatile var stillBusy: () -> Boolean = { false }
    private class StillRec(val s: ScanSharedCamera.Still, val pose: Pose)
    private val stills = java.util.concurrent.ConcurrentHashMap<Int, StillRec>()
    private val stillQueue = java.util.concurrent.ConcurrentLinkedQueue<ScanSharedCamera.Still>()
    private var stillsNoPose = 0
    private var stillsOld = 0
    private var stillsGap = 0
    private var stillGapN = 0
    private var stillGapSum = 0.0
    private var stillGapMax = 0.0
    private var stillNearSum = 0.0
    private var stillDelayN = 0
    private var stillDelaySum = 0.0
    private var stillDelayMax = 0.0
    @Volatile private var stillTsNote = ""
    /** 仕上げで使った写真の番号（静止画の書き出し用） */
    @Volatile private var usedIdx: List<Int> = emptyList()
    fun onStill(s: ScanSharedCamera.Still) { stillQueue.add(s) }
    private fun resolveStills(newest: Long) {
        while (true) {
            val s = stillQueue.peek() ?: return
            if (s.ts > newest) return // 後ろのコマがまだ
            stillQueue.poll()
            seen.lastOrNull()?.let { val d = (it.camTs - s.ts) / 1e6; stillDelayN++; stillDelaySum += d; stillDelayMax = max(stillDelayMax, d) }
            // 理由を数える（v0.76.7）：古すぎ（前のコマが消えた）・新しすぎ・前後の間が広い
            val first = seen.firstOrNull()?.camTs
            if (first == null || s.ts < first) { stillsOld++ }
            // v0.76.8：v0.76.7 実機で gap 173/173。撮る間プレビューが止まる（センサーの切り替え）とみて、前後の間と一番近いコマまでの距離を測る
            var gb = Long.MIN_VALUE; var ga = Long.MAX_VALUE
            for (q in seen) { if (q.camTs <= s.ts && q.camTs > gb) gb = q.camTs; if (q.camTs >= s.ts && q.camTs < ga) ga = q.camTs }
            if (gb != Long.MIN_VALUE && ga != Long.MAX_VALUE) { val g = (ga - gb) / 1e6; stillGapN++; stillGapSum += g; stillGapMax = max(stillGapMax, g); stillNearSum += min(s.ts - gb, ga - s.ts) / 1e6 }
            val p = poseAt(s.ts, cam = true, maxGapNs = STILL_MAX_GAP_NS, edgeNs = STILL_EDGE_NS)
            if (p != null) stills[s.index] = StillRec(s, p.pose)
            else { stillsNoPose++; if (first != null && s.ts >= first) stillsGap++; s.file.delete() }
            stillTsNote = "(old $stillsOld gap $stillsGap) frameGap avg %.0f max %.0f near avg %.0f ms".format(stillGapSum / max(1, stillGapN), stillGapMax, stillNearSum / max(1, stillGapN)) + " delay avg %.0f max %.0f ms, camTs-arTs %.0f ms".format(stillDelaySum / max(1, stillDelayN), stillDelayMax, seen.lastOrNull()?.let { (it.camTs - it.ts) / 1e6 } ?: 0.0)
        }
    }
    @Volatile var shutterInfo: () -> String = { "auto (ARCore)" }
    @Volatile private var shutterAtStop: String? = null

    /** カメラの設定の一覧と選んだもの（diag.txt に書く） */
    fun setCameraInfo(all: String, chosen: String) { diag.cameraConfigs = all; diag.cameraChosen = chosen }

    fun release() {
        anchor?.detach(); anchor = null
        worker.execute { clearJpegs() }
        worker.shutdown()
    }

    private fun resetOnWorker() {
        tsdf = null; mesh = null; textured = null; frames.clear(); clearJpegs(); dims = null; triangles = 0
        newPoints = null; pointsChanged = true
    }

    private fun clearJpegs() { stills.values.forEach { it.s.file.delete() }; stills.clear(); stillQueue.clear(); stillsNoPose = 0; stillsOld = 0; stillsGap = 0; stillGapN = 0; stillGapSum = 0.0; stillGapMax = 0.0; stillNearSum = 0.0; stillDelayN = 0; stillDelaySum = 0.0; stillDelayMax = 0.0; usedIdx = emptyList()
        context.cacheDir.listFiles { f -> f.name.startsWith("still_") }?.forEach { it.delete() }
        jpegs.forEach { it.second.delete() }; jpegs.clear(); photos.clear(); photoCell.clear(); cellCount.fill(0); cellWorst.fill(0f); replaced = 0 }

    private fun say(s: String) { message = s; push(true) }

    // ------------------------------------------------------------ GL スレッド

    fun onSurfaceCreated() {
        gl.init()
        meshChanged = true; pointsChanged = true // 画面を作り直したときに、作ったモデルと点を載せ直す
        session?.setCameraTextureName(gl.cameraTexture)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
    }

    fun onSurfaceChanged(w: Int, h: Int) {
        viewW = w; viewH = h; geometryDirty = true
        GLES20.glViewport(0, 0, w, h)
    }

    /** v0.76.3：カメラのコマが届いた数（共有カメラでコマが来ない＝ファインダーが黒いのを見張る） */
    @Volatile var camFrames = 0L
    private var camTsSeen = 0L

    fun onDrawFrame() {
        if (meshChanged) { meshChanged = false; gl.setMesh(viewMesh, viewTex) }
        if (viewing) { drawModel(); push(false); return }
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        val s = session ?: return
        if (geometryDirty) { s.setDisplayGeometry(displayRotation, viewW, viewH); geometryDirty = false }
        s.setCameraTextureName(gl.cameraTexture)
        val frame = try { s.update() } catch (e: Exception) { return }
        if (frame.hasDisplayGeometryChanged())
            frame.transformCoordinates2d(Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES, gl.quadNdc,
                Coordinates2d.TEXTURE_NORMALIZED, gl.quadUv)
        if (frame.timestamp == 0L) return
        if (frame.timestamp != camTsSeen) { camTsSeen = frame.timestamp; camFrames++ }
        gl.drawBackground()

        val cam = frame.camera
        tracking = cam.trackingState == TrackingState.TRACKING
        lost = if (tracking) null else when (cam.trackingFailureReason) {
            com.google.ar.core.TrackingFailureReason.INSUFFICIENT_FEATURES -> "模様が足りません（新聞など模様のある紙を敷く）"
            com.google.ar.core.TrackingFailureReason.EXCESSIVE_MOTION -> "動きが速すぎます"
            com.google.ar.core.TrackingFailureReason.INSUFFICIENT_LIGHT -> "暗すぎます"
            com.google.ar.core.TrackingFailureReason.CAMERA_UNAVAILABLE -> "カメラを使えません"
            else -> "追跡が外れています"
        }
        if (phase == Phase.SCANNING && !tracking) diag.lost(cam.trackingFailureReason.name)
        if (phase == Phase.SCANNING) diag.glFrames++
        tap?.let { t -> tap = null; if (tracking) placeBox(frame, t[0], t[1]) }

        if (pointsChanged) { pointsChanged = false; gl.setPoints(newPoints) }
        val a = anchor
        if (tracking && a != null && a.trackingState == TrackingState.TRACKING) {
            cam.getProjectionMatrix(proj, 0, 0.05f, 20f)
            cam.getViewMatrix(view, 0)
            a.pose.toMatrix(anchorM, 0)
            Matrix.multiplyMM(vm, 0, view, 0, anchorM, 0)
            updateMotion(frame, cam, a)
            Matrix.multiplyMM(mvp, 0, proj, 0, vm, 0)
            gl.drawPoints(mvp, 4f)
            boxBottom?.let {
                val scanning = phase == Phase.SCANNING
                gl.drawBox(mvp, it, boxSize, if (scanning) 1f else 0.3f, if (scanning) 0.3f else 0.9f, 0.3f)
                if (scanning) {
                    val cp = a.pose.inverse().compose(cam.pose)
                    camCell = coverage.cell(floatArrayOf(cp.tx(), cp.ty(), cp.tz()))
                    gl.drawDome(mvp, coverage.center, boxSize * 1.1f, coverage.cells, camCell, 22f)
                }
            }
            if (phase == Phase.SCANNING && watchTracking(cam, a)) try { processFrame(frame, cam, a) } catch (e: Throwable) { diag.error(e) }
        } else if (phase == Phase.SCANNING) {
            if (lostSinceNs == 0L) { synchronized(gq) { gq[0] = 1.0; gq[1] = 0.0; gq[2] = 0.0; gq[3] = 0.0 }; turnDeg = 0f; lostSinceNs = System.nanoTime() }
            verdict = ScanGuide.Verdict.NOT_TRACKING
            diag.verdict(ScanGuide.Verdict.NOT_TRACKING)
        }
        push(false)
    }

    private val mModel = FloatArray(16).also { Matrix.setIdentityM(it, 0) }

    /** 指で回せるモデルの表示（視点は箱の中心のまわりを回る。光は視点から） */
    private fun drawModel() {
        GLES20.glClearColor(0.12f, 0.12f, 0.13f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        val c = viewCenter
        val d = viewRadius * 2.8f / zoom
        val yr = Math.toRadians(yaw.toDouble()); val pr = Math.toRadians(pitch.toDouble())
        val ex = (kotlin.math.cos(pr) * kotlin.math.sin(yr)).toFloat(); val ey = kotlin.math.sin(pr).toFloat(); val ez = (kotlin.math.cos(pr) * kotlin.math.cos(yr)).toFloat()
        Matrix.perspectiveM(proj, 0, 40f, viewW.toFloat() / max(1, viewH), d * 0.05f, d * 10f)
        Matrix.setLookAtM(view, 0, c[0] + ex * d, c[1] + ey * d, c[2] + ez * d, c[0], c[1], c[2], 0f, 1f, 0f)
        Matrix.multiplyMM(mvp, 0, proj, 0, view, 0)
        gl.drawMesh(mvp, mModel, floatArrayOf(ex, ey, ez))
    }

    private fun margin() = 2 * params.voxelFor(boxSize)

    private fun placeBox(frame: Frame, x: Float, y: Float) {
        val hits = frame.hitTest(x, y)
        // 物そのものをタップしても、箱の底は机の平面にそろえる（水平な平面の当たりを優先）
        val hit = hits.firstOrNull { h -> (h.trackable as? Plane)?.let { it.type == Plane.Type.HORIZONTAL_UPWARD_FACING && it.isPoseInPolygon(h.hitPose) } == true }
            ?: hits.firstOrNull() ?: run { say("面が見つかりません。端末を少し動かしてからタップしてください"); return }
        val p = hit.hitPose
        val s = session ?: return
        anchor?.detach()
        // 向きは世界の軸のまま（+Y＝重力の逆）。位置だけアンカーに結びつける
        anchor = s.createAnchor(com.google.ar.core.Pose.makeTranslation(p.tx(), p.ty(), p.tz()))
        tableY = 0f
        // 机の面も箱に入れる（底を 2 ボクセル下げる）。大きさは机より上で測る
        boxBottom = floatArrayOf(0f, -margin(), 0f)
        phase = Phase.READY
        message = null
        push(true)
    }

    // 距離と速さ（箱を置いたあと）
    @Volatile private var distM: Float? = null
    @Volatile private var speedMps = 0f
    @Volatile private var fast = false
    private var lastPos: FloatArray? = null
    private var lastPosTs = 0L
    private var fastUntil = 0L

    private fun updateMotion(frame: Frame, cam: Camera, a: Anchor) {
        val b = boxBottom ?: return
        val rel = a.pose.inverse().compose(cam.pose)
        val cx = rel.tx(); val cy = rel.ty() - (b[1] + boxSize / 2); val cz = rel.tz()
        distM = kotlin.math.sqrt(cx * cx + cy * cy + cz * cz)
        val p = floatArrayOf(rel.tx(), rel.ty(), rel.tz())
        val lp = lastPos
        val dt = (frame.timestamp - lastPosTs) / 1e9f
        if (lp != null && dt > 0.01f && dt < 0.5f) {
            val v = kotlin.math.sqrt((p[0] - lp[0]) * (p[0] - lp[0]) + (p[1] - lp[1]) * (p[1] - lp[1]) + (p[2] - lp[2]) * (p[2] - lp[2])) / dt
            speedMps = 0.6f * speedMps + 0.4f * v
            val now = System.currentTimeMillis()
            if (v > ScanParams.FAST_SPEED || omega > ScanParams.FAST_OMEGA) fastUntil = now + 600
            fast = now < fastUntil
        }
        lastPos = p; lastPosTs = frame.timestamp
    }

    private fun processFrame(frame: Frame, cam: Camera, a: Anchor) {
        // v0.79.1：描画は 60 Hz、カメラは 30 Hz。同じコマを 2 回数え・2 回処理していた（統計の n が倍、深度の取得も倍）
        if (frame.timestamp == lastFrameTs) return
        diag.tracking++
        val t = tsdf ?: return
        // 1) 映像のコマごとに、姿勢・ぶれ・重力の食い違いを覚えておく
        val exposureS = try { frame.imageMetadata.getLong(ImageMetadata.SENSOR_EXPOSURE_TIME) / 1e9f } catch (e: Exception) { 1f / 30 }
        val ki = cam.imageIntrinsics
        val fl = ki.focalLength; val pp = ki.principalPoint; val dim = ki.imageDimensions
        val imgK = Intrinsics(fl[0], fl[1], pp[0], pp[1], dim[0], dim[1])
        val kt = cam.textureIntrinsics
        val tfl = kt.focalLength; val tpp = kt.principalPoint; val tdim = kt.imageDimensions
        val texK = Intrinsics(tfl[0], tfl[1], tpp[0], tpp[1], tdim[0], tdim[1])
        // ぶれは積み上げに使う解像度で測る（色は CPU 画像を 2 画素ごと、深度はさらに粗い）
        val blur = ScanGuide.blurPx(omega, exposureS, fl[0] / colorStep(dim[0]))
        val g = gravity
        val gRaw = if (g == null) 0f else ScanGuide.angleDeg(frame.androidSensorPose.inverse().rotateVector(floatArrayOf(0f, 1f, 0f)), g)
        // 重力センサーの符号の約束が逆（下向き）でも同じ判定になるようにする。生の値は記録に残す
        val gDeg = if (gRaw > 90f) 180f - gRaw else gRaw
        diag.gravity(gRaw); diag.blur(blur); diag.exposure(exposureS)
        // 評価用（v0.63.1）：感度と、像の流れる速さ [px/s、横 1920]（シャッター速度を決めるため）
        try { diag.iso(frame.imageMetadata.getInt(ImageMetadata.SENSOR_SENSITIVITY)) } catch (e: Exception) {}
        diag.motion((kotlin.math.abs(omega) + speedMps / (distM ?: 0.45f).coerceAtLeast(0.1f)) * fl[0] * 1920f / dim[0])
        // カメラの姿勢をアンカー基準に直す（地図の補正があってもアンカーと一緒に動く）
        val rel = a.pose.inverse().compose(cam.pose)
        val pose = toPose(rel)
        lastFrameTs = frame.timestamp
        run {
            seen.addLast(Seen(frame.timestamp, rel, pose, blur, gDeg, exposureS, g?.copyOf() ?: FloatArray(3), frame.androidCameraTimestamp))
            // v0.76.7：静止画は JPEG にしてから届くので数秒遅れる。60 コマ（2 秒）では前のコマが消えていた → 20 秒分持つ
            while (seen.size > 600) seen.removeFirst()
            resolveStills(frame.androidCameraTimestamp)
            maybePhoto(frame, pose, exposureS, fl[0])
        }

        // 2) 新しい深度が来ていれば、その深度を作ったコマの姿勢で使う
        val raw = try { frame.acquireRawDepthImage16Bits() } catch (e: Exception) { diag.noDepth++; return }
        try {
            if (raw.timestamp == lastDepthTs) { diag.sameDepth++; return }
            lastDepthTs = raw.timestamp
            diag.depth++
            diag.depthLag((frame.timestamp - raw.timestamp) / 1_000_000)
            // 深度の時刻と映像の時刻は 1 ns 単位では一致しない（v0.56.1 の実機で 247 回すべて不一致）。
            // 一番近いコマを選び、映像の間隔（約 33 ms）の半分より近ければ使う
            // v0.58.1：前後のコマの姿勢から深度の時刻の姿勢を補間する（いちばん近いコマでは最大 12 ms ずれていた）
            val e = poseAt(raw.timestamp) ?: run { diag.noPose++; return }
            val v = selector.judge(e.pose, true, e.blur, e.gDeg)
            verdict = v
            diag.verdict(v)
            if (v != ScanGuide.Verdict.OK) return
            if (pending.get() >= 2) { diag.busy++; return } // 積み上げが追いつかない間は使わない
            selector.accept(e.pose, true, e.blur, e.gDeg)

            val dw = raw.width; val dh = raw.height
            val depth = depthMeters(raw)
            val conf = try { frame.acquireRawDepthConfidenceImage().use { confidence(it, dw, dh) } } catch (x: Exception) { null }
            // 色は今のコマの画像。深度より新しいので、今のコマの姿勢で投影する（v0.58.0 までは深度の姿勢で、色がずれていた）
            val yuv = try { frame.acquireCameraImage().use { nv21(it) } } catch (x: Exception) { null }
            val colorPose = pose
            val rec = FrameRecord(e.ts, e.pose, e.gravity, e.exposureS, e.blur, e.gDeg)
            // 深度は縦横比が同じ画像の内部パラメータを縮めて使う。v0.56.3 の実機では深度 160×90（16:9）に
            // CPU 画像 640×480（4:3）のものを縦横別々に縮めていて、縦が 1.33 倍に伸び、点が違う所に出ていた
            val dK = depthIntrinsics(dw, dh, texK, imgK)
            diag.depthBase = "${dw}x${dh} from " + (if (dK.second) "texture ${texK.width}x${texK.height}" else "cpu ${imgK.width}x${imgK.height}")
            pending.incrementAndGet()
            worker.execute {
                try { integrate(t, depth, conf, dK.first, e.pose, yuv, imgK, rec, colorPose) }
                catch (x: Throwable) { diag.error(x) }
                finally { pending.decrementAndGet() }
            }
        } finally { raw.close() }
    }

    // ------------------------------------------------------------ worker

    /**
     * 仕上げ（v0.60.0）：写真の照合で姿勢・内部パラメータ・歪みを詰めてから（v0.61.0：ScanSift＋線の近くの照合＋ScanBA、OpenCV なし）、
     * 歪みを取った写真で多視点ステレオ・積み上げ・穴埋め（ScanRefine）。最大 60 枚。
     * 深度の一致が REFINE_MIN_KEPT 未満なら使わない（ARCore の深度の面のまま）。
     */
    private fun refine(t: Tsdf): ScanRefine.Result? {
        val ck = colorK ?: return null
        return try {
            val t0 = System.nanoTime()
            val files = jpegs.toMap()
            val got = photos.sortedBy { it.index }.filter { files[it.index] != null }
            // v0.78.0：追跡が戻ったときの区切りも捨てずに全部使う。区切りの飛びは数 mm・0.2° 程度で、調整（BA）と記述子の照合で吸収できる。
            // 実機 203429：最大の区切り（87/160 枚）だけでは輪郭の交わりが横に膨らみ、幅 +25・奥行 +12 mm。全部で幅 +4〜7 mm、検証写真の輪郭 2.85 → 1.76 mm
            val segCounts = got.groupingBy { it.segment }.eachCount()
            val multiSeg = segCounts.size > 1
            // v0.75.0：静止画がそろっていれば（最大の区切りの 8 割以上）、静止画のある写真を使い、色は静止画から取る。
            // ほかの区切りで静止画のない写真はプレビューのまま足す
            // v0.78.2：静止画のそろい具合は区切りに関係なく全部の写真で数える（区切りごとに数えると、区切りの片方だけ静止画なし→
            // 別の区切りの写真はプレビュー、と扱いがばらばらになっていた）
            val withStill = got.filter { stills[it.index] != null }
            // v0.79.1：画面（Activity）が作り直されると stillTaker は null になるので、撮れた静止画そのものだけで決める
            val useStill = withStill.size >= max(8, (got.size * 0.8f).toInt())
            // v0.79.1：静止画のない写真も捨てずに使う（形・調整はプレビュー、色は stillOk の写真だけ静止画）。
            // 旧：useStill なら静止画のある写真だけ＝残り最大 2 割（区切りごと抜けることもある）を形から外していた
            val all = got
            val all0 = got
            // 上限を超えたら均等に間引く（v0.60 は半分しか使っていなかった）
            // 向きの升目が偏らないように選ぶ（v0.68.0）
            // v0.76.8：バックテスト（取り置きの写真に模型を重ねて測る、tools/scan3d/backtest.py）で、撮った順に等間隔で選ぶ方が
            // 升目で偏りなく選ぶより良かった（2 つのスキャンで色の差 −0.8/−5.5、模様の相関 +0.07/+0.30、輪郭 +0.4/−2.6 px）
            val byIdx = all.sortedBy { it.index }
            // v0.78.0：区切りが複数なら上限を広げる（60 枚を全区間に散らすと 1 区間の密度が落ちて悪化した：幅 +9 mm）
            val cap = if (multiSeg) MAX_REFINE_PHOTOS_MULTI else MAX_REFINE_PHOTOS
            val recs = if (byIdx.size <= cap) byIdx
                else List(cap) { byIdx[Math.round(it * (byIdx.size - 1).toDouble() / (cap - 1)).toInt()] }
            val threads = (Runtime.getRuntime().availableProcessors() - 2).coerceIn(2, 6)
            // v0.78.3：仕上げの画像の幅をヒープの残りから決める（実機 072220：90 枚×720 幅で深度の途中に OutOfMemoryError。
            // 1 画素あたり約 21 バイト＝灰色・色・白飛び・深度・確からしさ・一致後の深度・補完印。Harness 231841 で 560 幅でも断面は ±0.5 mm）
            val refW = run {
                val rt = Runtime.getRuntime(); System.gc()
                val free = rt.maxMemory() - (rt.totalMemory() - rt.freeMemory()) - REFINE_RESERVE_BYTES
                val aspect = 9.0 / 16.0
                val wFit = Math.sqrt(max(0L, free).toDouble() / (recs.size * REFINE_BYTES_PER_PX * aspect)).toInt() / 8 * 8
                wFit.coerceIn(REFINE_WIDTH_MIN, REFINE_WIDTH)
            }
            // 1) 特徴点（並列。写真は 1 枚ずつ読んで捨てる）
            val done = java.util.concurrent.atomic.AtomicInteger(0)
            val pool = java.util.concurrent.Executors.newFixedThreadPool(threads)
            val feats = try {
                recs.map { rec ->
                    pool.submit<ScanMatch.Features> {
                        val b = android.graphics.BitmapFactory.decodeFile(files[rec.index]!!.path) ?: error("写真を読めません")
                        val w = b.width; val h = b.height
                        val px = IntArray(w * h); b.getPixels(px, 0, w, 0, 0, w, h); b.recycle()
                        val f = ScanMatch.extract(px, w, h)
                        message = "仕上げ：特徴点 ${done.incrementAndGet()}/${recs.size}"; push(false); checkCancel()
                        f
                    }
                }.map { it.get() }
            } finally { pool.shutdown() }
            val tF = System.nanoTime()
            // 2) 照合（ARCore の姿勢と箱の奥行きから、線の近くだけを探す）
            val rot0 = recs.map { it.pose.r }; val pos0 = recs.map { it.pose.t }
            val sc = ScanMatch.WORK_WIDTH.toDouble() / ck.width
            val k0 = doubleArrayOf(ck.fx * sc, ck.fy * sc, (ck.cx - ck.centerOffset + 0.5) * sc - 0.5, (ck.cy - ck.centerOffset + 0.5) * sc - 0.5)
            val zr = recs.map { ScanMatch.zRange(it.pose.r, it.pose.t, t.boxCenter, t.boxSize * 1.3f) } // v0.79.0：物が箱から少しはみ出しても照合できるように
            val sel = ScanBA.selectPairs(rot0)
            val guided = ScanMatch.match(feats, sel, rot0, pos0, k0, zr, threads) { i, n -> message = "仕上げ：照合 $i/$n"; push(false); checkCancel() }
            // v0.72.0：ARCore の姿勢に頼らない照合も足す（撮影中に姿勢が飛んだり、物が動いたりした写真どうしをつなぐ）
            val free = ScanMatch.matchFree(feats, sel, threads) { i, n -> message = "仕上げ：照合（記述子）$i/$n"; push(false); checkCancel() }
            val pairs = guided + free
            // v0.78.1：記述子は照合にしか使わないので、ここで捨てる（実機 224842：90 枚で歪み取りの途中に OutOfMemoryError）
            // v0.78.2：静止画の補正（ScanStillFix）も記述子で照合するので、静止画のある写真は「組になった点」の分だけ残す
            // （v0.78.1 は全部捨てて ArrayIndexOutOfBoundsException length=0 で仕上げが失敗していた。実機 231841）
            val tM = System.nanoTime()
            // 3) 調整（作業の幅＝1280。内部パラメータは OpenCV の約束）
            message = "仕上げ：姿勢の調整"; push(false); checkCancel()
            val ba0 = ScanBA.run(feats.map { it.kp }, pairs, rot0, pos0, k0) { i, n -> message = "仕上げ：姿勢の調整 $i/$n"; push(false); checkCancel() }
            // v0.80.0：同時の調整（全部の組を狭い帯で照合し、カメラ・点・内部パラメータを LM で同時に解く）。
            // 追跡の区切り（ARCore の位置の飛び）ごとの 1〜3 mm のずれを消す。失敗したら ScanBA の結果を使う
            val ba = try {
                ScanJointBA.run(feats, ba0, threads, free) { i, n -> message = "仕上げ：同時の調整（照合）$i/$n"; push(false); checkCancel() }
            } catch (e: OutOfMemoryError) { System.gc(); ba0 } catch (e: InterruptedException) { throw e } catch (e: Exception) {
                if (e is BuildCancelled || e.cause is BuildCancelled) throw BuildCancelled()
                ba0
            }
            // v0.78.1/v0.80.0：記述子は照合の後に捨てる（静止画のある写真は組になった点の分だけ残す。同時の調整の組も含める）
            ScanMatch.keepMatched(feats, pairs + (if (ba !== ba0) ScanJointBA.lastPairs else emptyList())) { i -> useStill && stills[recs[i].index] != null }
            val tB = System.nanoTime()
            // 4) 歪みを取って 640 幅に（写真は 960 幅で読み、内部パラメータもその幅に直す）
            val imgs = ArrayList<ScanRefine.Img>()
            val cols = ArrayList<FloatArray>()
            usedIdx = recs.map { it.index }
            // v0.77.0：静止画は 1 枚ずつ姿勢と色を直す（ScanStillFix）。直せない静止画は捨てずに同じ写真のプレビュー（調整済みの姿勢）に置き換える
            val kBa = doubleArrayOf(ba.fx, ba.fy, ba.cx, ba.cy, ba.k1, ba.k2)
            val fixes = arrayOfNulls<ScanStillFix.Fix>(recs.size)
            fun stillOk(i: Int) = useStill && fixes[i]?.pose != null
            fun poseOf(i: Int): Pose = if (stillOk(i)) fixes[i]!!.pose!! else Pose(ba.rot[i], ba.pos[i])
            fun fileOf(i: Int): File = if (stillOk(i)) stills[recs[i].index]!!.s.file else files[recs[i].index]!!
            fun readPx(f: File, sample: Int): Triple<IntArray, Int, Int>? {
                val b = try { android.graphics.BitmapFactory.decodeFile(f.path, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }) } catch (x: OutOfMemoryError) { null } ?: return null
                val w = b.width; val h = b.height; val px = IntArray(w * h); b.getPixels(px, 0, w, 0, 0, w, h); b.recycle()
                return Triple(px, w, h)
            }
            // v0.79.1：写真ごとに独立なので並列に（直列で約 227 s かかり、時間も記録されていなかった）。
            // 静止画の特徴点はヒープを使うので、スレッドは 3 まで。結果は番号の位置に入れる（順序を崩さない）
            val tU = System.nanoTime()
            val imgA = arrayOfNulls<ScanRefine.Img>(recs.size); val colA = arrayOfNulls<FloatArray>(recs.size)
            val doneU = java.util.concurrent.atomic.AtomicInteger(0)
            val poolU = java.util.concurrent.Executors.newFixedThreadPool(min(threads, 3))
            try {
                recs.indices.map { i -> poolU.submit {
                    checkCancel()
                    val rec = recs[i]
                    // v0.78.2：読めなかった写真を飛ばすと imgs・cols と recs・ba の番号がずれるので、半分の大きさで読み直し、だめなら止める
                    val (pp, pw, ph) = readPx(files[rec.index]!!, max(1, ck.width / 1000)) ?: readPx(files[rec.index]!!, 2 * max(1, ck.width / 1000))
                        ?: error("写真を読めません ${rec.index}")
                    colA[i] = ScanPhoto.sample(pp, pw, ph, feats[i].kp, ScanMatch.WORK_WIDTH)
                    val st = if (useStill) stills[rec.index] else null
                    if (st != null) {
                        val sp = readPx(st.s.file, max(1, st.s.w / 1000))
                        if (sp != null) {
                            // v0.77.1：形はプレビュー（同時調整の姿勢）で作り、直した静止画は写真を貼るときだけ使う（texHi）
                            fixes[i] = ScanStillFix.fix(feats[i], ba.obs3d[i], pp, pw, ph, sp.first, sp.second, sp.third, kBa,
                                listOf(Pose(ba.rot[i], ba.pos[i]), ScanStill.transfer(Pose(ba.rot[i], ba.pos[i]), rec.pose, st.pose)), i.toLong())
                        }
                    }
                    val s2 = pw.toDouble() / ScanMatch.WORK_WIDTH
                    imgA[i] = ScanRefine.undistortImg(pp, pw, ph, ba.fx * s2, ba.fy * s2, (ba.cx + 0.5) * s2 - 0.5, (ba.cy + 0.5) * s2 - 0.5,
                        ba.k1, ba.k2, refW, Math.round(refW.toFloat() * ph / pw), Pose(ba.rot[i], ba.pos[i]))
                    message = "仕上げ：歪み取り・静止画の補正 ${doneU.incrementAndGet()}/${recs.size}"; push(false)
                } }.forEach { f -> try { f.get() } catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e } }
            } finally { poolU.shutdownNow() }
            for (i in recs.indices) { imgs += imgA[i]!!; cols += colA[i]!! }
            val undistortLog = "undistort+stillfix %.1f s (threads %d)\n".format((System.nanoTime() - tU) / 1e9, min(threads, 3))
            val fixLog = if (useStill) ScanStillFix.log(fixes.filterNotNull()) else ""
            // 写真ごとの明るさ・色をそろえる（v0.68.0：自動露出が変わっても色の取り直しと貼り付けがずれない）
            val gains = ScanPhoto.gains(imgs.size, pairs, cols)
            for (i in imgs.indices) imgs[i] = ScanPhoto.apply(imgs[i], gains, i)
            // 5) 床の高さを調整の点から求め、箱の底を床より下まで広げる（v0.65.0：ARCore の平面は黒い物のまわりで数 cm 浮く）
            val fl = ScanFloor.estimate(ba.xyz, t.boxCenter, t.boxSize, tableY)
            val floorY = fl?.y ?: tableY
            val (bc0, bs0) = ScanFloor.grownBox(t.boxCenter, t.boxSize, floorY, FLOOR_MARGIN_M)
            // v0.79.0：調整の点から物のおおよその形を求め、箱を物が入る大きさまで広げる。
            // 実機 201958：箱 0.2 m（最小）で床が ARCore の平面より 13 mm 上、高さ 189 mm の物の上が箱の外に出て、深度の手がかりが 1 面だけ→模型が厚さ 55 mm の板
            val shape = ScanPrior.fit(ba.xyz, bc0, bs0, floorY)
            val (bc, bs) = shape?.grow(bc0, bs0) ?: (bc0 to bs0)
            if (fl != null) tableY = floorY
            // 6) 多視点ステレオ・積み上げ・穴埋め
            // v0.72.0：写真を貼るときは元の大きさの写真から（1 枚ずつ読んで歪みを取り、明るさをそろえる）。ラベルの文字が読めるくらいに
            val hiW = recs.indices.firstOrNull { stillOk(it) }?.let { stills[recs[it].index]!!.s.w } ?: ck.width
            val texHi: (Int) -> ScanRefine.Img? = { i ->
                // 静止画（約 940 万画素）は 1 枚で 110 MB ほど使うので、ヒープの空きが足りなければ半分の大きさで読む
                val rt = Runtime.getRuntime(); val free = rt.maxMemory() - (rt.totalMemory() - rt.freeMemory())
                val r0 = readPx(fileOf(i), if (stillOk(i) && free < 240L shl 20) 2 else 1)
                if (r0 == null) null else {
                    val (px, w, h) = r0
                    if (stillOk(i)) ScanStillFix.applyLut(px, fixes[i]!!.lut!!)
                    val s2 = w.toDouble() / ScanMatch.WORK_WIDTH
                    ScanPhoto.apply(ScanRefine.undistortImg(px, w, h, ba.fx * s2, ba.fy * s2, (ba.cx + 0.5) * s2 - 0.5, (ba.cy + 0.5) * s2 - 0.5,
                        ba.k1, ba.k2, w, h, poseOf(i)), gains, i)
                }
            }
            val r = ScanRefine.run(imgs, bc, bs, floorY, ScanRefine.Options(prior = shape, threads = min(threads, 4), capPoints = ScanCap.baPoints(ba.obs3d, ba.pos)), hiW.toFloat() / refW, texHi, ScanKrig.controlPoints(ba.obs3d, ba.pos, ba.fx)) { s, i, n ->
                message = if (n > 1) "仕上げ：$s $i/$n" else "仕上げ：$s"; push(false); checkCancel()
            }
            fun sec(a: Long, b: Long) = "%.1f".format((b - a) / 1e9)
            diag.refineLog = "photos kept ${photos.size} taken ${photoCount.get()} replaced $replaced\n" +
                "stills ${if (useStill) "used" else "not used"} available ${withStill.size}/${all0.size} in refine ${recs.count { stills[it.index] != null }}/${recs.size} noPose $stillsNoPose $stillTsNote ${shutterAtStop ?: ""}\n" + "segments ${segCounts.toSortedMap()} imgs ${recs.size}/${all.size} width $refW features ${feats.sumOf { it.count } / max(1, feats.size)}/img pairs ${pairs.size} threads $threads features ${sec(t0, tF)} s match ${sec(tF, tM)} s BA ${sec(tM, tB)} s total ${sec(t0, System.nanoTime())} s\n" +
                "heap after refine %d/%d MB\n".format(Runtime.getRuntime().let { (it.totalMemory() - it.freeMemory()) shr 20 }, Runtime.getRuntime().maxMemory() shr 20) +
                ba.log + undistortLog + fixLog + ScanPhoto.log(gains) + (fl?.log ?: "floor not found (ARCore %.4f)\n".format(tableY)) + (shape?.log ?: "prior none\n") + "box size %.3f (tapped %.3f)\n".format(bs, t.boxSize) + r.log + "kept %.2f (use if >= %.2f)\n".format(r.kept, REFINE_MIN_KEPT)
            message = null
            if (r.kept < REFINE_MIN_KEPT) { message = "仕上げの照合が足りず、ARCore の面のままにしました（深度の一致 %.0f%%）".format(r.kept * 100); null } else r
        } catch (e: Throwable) {
            if (cancelBuild || e is BuildCancelled || e.cause is BuildCancelled) throw BuildCancelled()
            diag.error(e); diag.refineLog = "failed ${e.javaClass.simpleName}: ${e.message}" + e.stackTrace.take(4).joinToString("") { " @${it.fileName}:${it.lineNumber}" }; message = null; null
        }
    }

    private fun toPose(p: com.google.ar.core.Pose): Pose {
        val m = FloatArray(16); p.toMatrix(m, 0)
        return Pose.fromGl(floatArrayOf(m[0], m[4], m[8], m[1], m[5], m[9], m[2], m[6], m[10]), floatArrayOf(m[12], m[13], m[14]))
    }

    /** ts の姿勢：前後のコマ（間が 100 ms 以内）から補間する。外れていれば null */
    private fun poseAt(ts: Long, cam: Boolean = false, maxGapNs: Long = 100_000_000L, edgeNs: Long = 0L): Seen? {
        fun t(s: Seen) = if (cam) s.camTs else s.ts
        var before: Seen? = null; var after: Seen? = null
        for (s in seen) {
            if (t(s) <= ts && (before == null || t(s) > t(before))) before = s
            if (t(s) >= ts && (after == null || t(s) < t(after))) after = s
        }
        val b = before; val a = after
        if (b != null && t(b) == ts) { diag.match(0f); return b }
        // 片側しかなくても、すぐ近く（edgeNs 以内）ならそのコマを使う（静止画を撮る間はプレビューのコマが抜けることがある）
        if (b == null || a == null) {
            val n = b ?: a ?: return null
            return if (kotlin.math.abs(t(n) - ts) <= edgeNs) { diag.match(kotlin.math.abs(t(n) - ts) / 1e6f); n } else null
        }
        if (t(a) - t(b) > maxGapNs) return null
        val f = (ts - t(b)).toFloat() / (t(a) - t(b))
        val ar = com.google.ar.core.Pose.makeInterpolated(b.ar, a.ar, f)
        diag.match(min(ts - t(b), t(a) - ts) / 1e6f)
        val n = if (f < 0.5f) b else a
        return Seen(ts, ar, toPose(ar), n.blur, n.gDeg, n.exposureS, n.gravity)
    }

    /** 端末がほぼ止まった瞬間（FHD でぶれ 1.5 px 以下）に、前の写真から 5 cm か 8° 離れていれば写真を撮る */
    private fun maybePhoto(frame: Frame, pose: Pose, exposureS: Float, focalPx: Float) {
        if (photos.size >= MAX_PHOTOS || photoPending.get() > 0) return
        val taker = stillTaker
        if (taker != null && stillBusy()) return
        val blur = ScanGuide.blurPx(omega, speedMps, distM ?: 0.45f, exposureS, focalPx)
        // 静止画で撮るときは、色と輪郭は静止画（1/250 s）から取るので、プレビューのぶれは特徴点に効く分だけ緩める
        if (blur > ScanParams.PHOTO_BLUR_MAX_PX * (if (taker != null) STILL_BLUR_RELAX else 1f)) return
        // v0.69.0：同じ向き（升目）に PHOTO_PER_CELL 枚そろっていたら、一番ぶれた写真より十分鮮明なときだけ撮って入れ替える
        val slot = coverage.cell(pose.t) + 1
        if (cellCount[slot] >= PHOTO_PER_CELL && blur >= cellWorst[slot] * REPLACE_RATIO) return
        val lp = lastPhoto
        if (lp != null) {
            val dx = pose.t[0] - lp.t[0]; val dy = pose.t[1] - lp.t[1]; val dz = pose.t[2] - lp.t[2]
            if (kotlin.math.sqrt(dx * dx + dy * dy + dz * dz) < PHOTO_MOVE_M && ScanGuide.angleDeg(pose.forward(), lp.forward()) < PHOTO_ROT_DEG) return
        }
        val yuv = try { frame.acquireCameraImage().use { nv21(it) } } catch (x: Exception) { return }
        lastPhoto = pose
        coverage.mark(pose.t) // v0.61.0：升目は写真の向き（仕上げに効くのは写真なので）
        val idx = photoCount.getAndIncrement()
        val rec = PhotoRecord(idx, frame.timestamp, pose, exposureS, blur, segment)
        if (taker != null) {
            // 静止画の露出：物（箱の写る範囲の中央）の明るさを目標に、プレビューの露出量から決める（逆光・明暗差の対策）
            val iso = try { frame.imageMetadata.getInt(ImageMetadata.SENSOR_SENSITIVITY) } catch (x: Exception) { 100 }
            val t = tsdf
            val ii = frame.camera.imageIntrinsics
            val f = ii.focalLength; val pp = ii.principalPoint; val dims = ii.imageDimensions
            val (nv, w, h) = yuv
            val sx = w.toFloat() / dims[0]
            val yObj = if (t != null) ScanStill.objectLuma(nv, w, h, pose, f[0] * sx, f[1] * sx, pp[0] * sx, pp[1] * sx, t.boxCenter, t.boxSize) else -1f
            val yHi = if (t != null) ScanStill.boxHighLuma(nv, w, h, pose, f[0] * sx, f[1] * sx, pp[0] * sx, pp[1] * sx, t.boxCenter, t.boxSize) else -1f
            val e = if (yObj > 0) ScanStill.exposure(exposureS * iso, yObj, yHi) else exposureS * iso
            lastObjLuma = yObj
            taker(idx, e)
        }
        photoPending.incrementAndGet()
        worker.execute {
            try {
                val (nv, w, h) = yuv
                val t1 = System.nanoTime()
                val f = File(context.cacheDir, "photo_%04d.jpg".format(idx))
                FileOutputStream(f).use { YuvImage(nv, ImageFormat.NV21, w, h, null).compressToJpeg(Rect(0, 0, w, h), 92, it) }
                jpegs += idx to f; photos += rec; photoCell[idx] = slot
                prune(slot)
                lastThumb = android.graphics.BitmapFactory.decodeFile(f.path, android.graphics.BitmapFactory.Options().apply { inSampleSize = 4 })
                diag.photo((System.nanoTime() - t1) / 1_000_000, w, h)
            } catch (x: Throwable) { diag.error(x) } finally { photoPending.decrementAndGet() }
        }
    }

    private fun integrate(t: Tsdf, depth: FloatArray, conf: FloatArray?, dK: Intrinsics, pose: Pose,
                          yuv: Triple<ByteArray, Int, Int>?, imgK: Intrinsics, rec: FrameRecord, colorPose: Pose) {
        if (tsdf !== t || phase != Phase.SCANNING) return
        val t0 = System.nanoTime()
        depthK = dK; colorK = imgK
        if (yuv != null) {
            val (nv, w, h) = yuv
            val step = colorStep(w)
            val rgb = nv21ToRgb(nv, w, h, step)
            t.integrate(depth, conf, dK, pose, rgb, imgK.scaled(w / step, h / step), colorPose)
        } else t.integrate(depth, conf, dK, pose)
        frames += rec
        diag.integrated(frames.size, (System.nanoTime() - t0) / 1_000_000)
        val now = System.currentTimeMillis()
        // 取り出しが重くなったら間引く（積み上げを止めないよう、取り出しの 6 倍は空ける）
        if (now - lastPreviewMs > max(PREVIEW_MS, diag.previewMs * 6)) {
            lastPreviewMs = now
            val t1 = System.nanoTime()
            publishPoints(SurfaceNets.extract(t, removeSmallParts = false, minWeight = ScanParams.EXTRACT_MIN_WEIGHT))
            diag.previewMs = (System.nanoTime() - t1) / 1_000_000
            lastPreviewMs = System.currentTimeMillis() // 取り出しにかかった時間のあとから数える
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
            // v0.78.3：点の色は写真の色ではなく「測れた回数（TSDF の重み）」の階級で塗る。紫＝まだ少ない、青、水色、黄＝十分（向きの点の赤・緑と混ざらない色）
            val c = POINT_CLASS_COLORS[pointClass(m.weights[i])]
            out[o++] = c[0]; out[o++] = c[1]; out[o++] = c[2]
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
        val m = mesh
        val t = tsdf
        val dir = MediaFiles.DOC_DIR + "/Scan_" + MediaFiles.stamp() + "/"
        diag.shutter = shutterAtStop ?: runCatching { shutterInfo() }.getOrDefault("?")
        write(dir, "diag.txt", "text/plain") { it.write(diag.report(version, t, m, frames.size).toByteArray(Charsets.UTF_8)) }
        if (t == null) return dir
        // 床の高さを y = 0 にする（v0.65.0。以前は箱の底＝床より 2 ボクセル下）
        val origin = t.origin().also { it[1] = tableY }
        if (m != null && m.triangleCount > 0) {
            val tx = textured
            write(dir, "model.glb", "model/gltf-binary") { if (tx != null) ScanExport.writeTexturedGlb(tx, origin, it, "MyFilmCamera $version") else ScanExport.writeGlb(m, origin, it, "MyFilmCamera $version") }
            write(dir, "points.ply", "application/octet-stream") { ScanExport.writePly(m, origin, it) }
        }
        val meta = ScanMeta(version, params.target, t.boxCenter, t.boxSize, t.voxel,
            depthK ?: Intrinsics(1f, 1f, 0f, 0f, 1, 1), colorK, frames.toList(), photos.sortedBy { it.index })
        write(dir, "scan.json", "application/json") { it.write(ScanExport.metaJson(meta).toByteArray(Charsets.UTF_8)) }
        // 名前の番号は scan.json の photos の file と同じ
        for ((i, f) in jpegs) if (f.exists())
            write(dir + "photos/", "%04d.jpg".format(i), "image/jpeg") { out -> f.inputStream().use { it.copyTo(out) } }
        // v0.75.0：仕上げで使った静止画と、その姿勢（ARCore、アンカー基準）。番号は photos と同じ
        val used = usedIdx.mapNotNull { stills[it] }.filter { it.s.file.exists() }
        if (used.isNotEmpty()) {
            fun arr(a: FloatArray) = a.joinToString(", ", "[", "]") { "%.6f".format(java.util.Locale.US, it) }
            val js = StringBuilder("{\n  \"stills\": [")
            used.forEachIndexed { n, st -> val x = st.s
                js.append(if (n == 0) "\n" else ",\n").append("    {\"file\": \"stills/%04d.jpg\", \"photo\": %d, \"timeNs\": %d, \"w\": %d, \"h\": %d, \"exposureS\": %.6f, \"iso\": %d, \"focusDiopter\": %.3f, \"R\": %s, \"t\": %s}"
                    .format(java.util.Locale.US, x.index, x.index, x.ts, x.w, x.h, x.exposureS, x.iso, x.focusDiopter, arr(st.pose.r), arr(st.pose.t)))
            }
            js.append("\n  ]\n}\n")
            write(dir, "stills.json", "application/json") { it.write(js.toString().toByteArray(Charsets.UTF_8)) }
            for (st in used) write(dir + "stills/", "%04d.jpg".format(st.s.index), "image/jpeg") { out -> st.s.file.inputStream().use { it.copyTo(out) } }
        }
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
        if (phase == Phase.BUILDING) message?.let { ScanWorkService.progress(context, it) }
        lastUiMs = now
        val ui = ScanUi(phase, boxSize, tracking, verdict, selector.accepted, coverage.cells.copyOf(),
            tsdf?.voxelCount ?: 0, tsdf?.full ?: false, dims, triangles, message, lost,
            if (boxBottom != null && (phase == Phase.READY || phase == Phase.SCANNING)) distM else null, fast, viewing, photos.size, diag.line(), camCell = if (phase == Phase.SCANNING) camCell else -1,
            lostThumb = if (phase == Phase.SCANNING && lostSinceNs != 0L) lastThumb else null, turnDeg = turnDeg,
            settling = phase == Phase.SCANNING && lostSinceNs == 0L && System.nanoTime() < resumeAtNs)
        main.post { onUi(ui) }
    }

    companion object {
        /** v0.76.7：静止画の姿勢の補間で許す前後のコマの間（撮る間プレビューが抜ける）と、片側だけのときに許すずれ */
        const val STILL_MAX_GAP_NS = 1_500_000_000L
        const val STILL_EDGE_NS = 60_000_000L
        const val MAX_PHOTOS = 400 // 残す枚数の安全上限（升目 61 × 6 = 366 なので通常は届かない。1 枚約 0.3 MB）
        /** 向きの升目（12×5、−30° より下を 1 つ）ごとに残す写真（v0.69.0：上限で止めず、ぶれの小さい写真と入れ替える） */
        const val PHOTO_PER_CELL = 6
        /** 入れ替えるのは、新しい写真のぶれが升目で一番ぶれた写真のこれ倍未満のとき */
        const val REPLACE_RATIO = 0.8f
        /** 仕上げに使う写真：12 枚以上あれば行い、最大 60 枚を均等に、横 720 画素に（v0.62.0：640 から。メモリ：写真と深度で 1 枚 約 4 MB、深度の計算 1 本 約 27 MB） */
        const val MIN_REFINE_PHOTOS = 12
        const val MAX_REFINE_PHOTOS = 90
        const val MAX_REFINE_PHOTOS_MULTI = 90
        const val REFINE_WIDTH = 720
        /** 撮影中の点の階級の境目（TSDF の重み。上限 ScanParams.WEIGHT_MAX＝64） */
        val POINT_CLASS_LIMITS = floatArrayOf(4f, 12f, 32f)
        val POINT_CLASS_COLORS = arrayOf(
            floatArrayOf(0.75f, 0.3f, 1f), floatArrayOf(0.2f, 0.45f, 1f), floatArrayOf(0.2f, 0.9f, 0.95f), floatArrayOf(1f, 0.9f, 0.15f))
        fun pointClass(w: Float): Int { var k = 0; while (k < POINT_CLASS_LIMITS.size && w >= POINT_CLASS_LIMITS[k]) k++; return k }
        const val REFINE_WIDTH_MIN = 480
        const val REFINE_BYTES_PER_PX = 21
        const val REFINE_RESERVE_BYTES = 150L shl 20
        /** 床より下に広げる箱の余白（v0.65.0） */
        const val FLOOR_MARGIN_M = 0.006f
        /** 仕上げの深度の一致がこれ未満なら使わない（ARCore の姿勢のままだと 0.08、照合で詰めると 0.27〜0.33） */
        const val REFINE_MIN_KEPT = 0.15f
        /** v0.60.0：写真を増やす（v0.59.0 は 38 枚で、まわりを埋めきれなかった） */
        const val PHOTO_MOVE_M = 0.03f
        const val PHOTO_ROT_DEG = 5f
        const val MAX_POINTS = 120_000
        const val PREVIEW_MS = 800L
        /** 積み上げの色は CPU 画像を横 480 画素前後に間引いて使う（640 → 1 画素おき、1920 → 4 画素おき） */
        fun colorStep(width: Int) = max(1, width / 480)

        /**
         * ARCore のカメラの設定を選ぶ：CPU 画像が 1920×1080 以下でいちばん大きいもの（FHD があれば FHD）。
         * 同じ大きさなら 30 fps を優先。戻り値は選んだ番号（無ければ −1）
         */
        fun pickConfig(sizes: List<Pair<Int, Int>>, fps: List<Int>): Int {
            var best = -1
            for (i in sizes.indices) {
                val (w, h) = sizes[i]
                if (w > 1920 || h > 1080) continue
                if (best < 0) { best = i; continue }
                val (bw, bh) = sizes[best]
                if (w * h > bw * bh || (w * h == bw * bh && fps[i] == 30 && fps[best] != 30)) best = i
            }
            return best
        }

        /** 深度画像と縦横比が同じ方の内部パラメータを深度の大きさに縮める（second＝テクスチャのものを使った） */
        internal fun depthIntrinsics(dw: Int, dh: Int, tex: Intrinsics, cpu: Intrinsics): Pair<Intrinsics, Boolean> {
            val a = dw.toFloat() / dh
            fun near(k: Intrinsics) = kotlin.math.abs(k.width.toFloat() / k.height - a) < 0.02f * a
            return when {
                near(tex) -> tex.scaled(dw, dh) to true
                near(cpu) -> cpu.scaled(dw, dh) to false
                else -> tex.scaled(dw, dh) to true
            }
        }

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
