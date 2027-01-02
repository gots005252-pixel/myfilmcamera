package com.myfilmcamera.scan3d

import android.content.ContentValues
import android.content.Context
import android.media.Image
import android.opengl.GLES20
import android.opengl.Matrix
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import com.google.ar.core.Anchor
import com.google.ar.core.Camera
import com.google.ar.core.DepthPoint
import com.google.ar.core.Plane
import com.google.ar.core.Point
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame
import com.google.ar.core.ImageMetadata
import com.google.ar.core.RecordingConfig
import com.google.ar.core.RecordingStatus
import com.google.ar.core.Session
import com.google.ar.core.Track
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
    /** 升目ごとに残っている写真の枚数（v0.86.0：欲しい枚数 ScanGuide.NEED と比べる） */
    val coverCounts: IntArray = IntArray(ScanParams.COVER_AZ * ScanParams.COVER_EL),
    /** 升目ごとの、あと何枚欲しいか（ScanGuide.shortage。「撮れない」と外した升は 0） */
    val coverShort: IntArray = IntArray(ScanParams.COVER_AZ * ScanParams.COVER_EL),
    /** 「撮れない」と外した升の数 */
    val skipped: Int = 0,
    /** 戻って、落ち着くのを待っている */
    val settling: Boolean = false,
    /** v0.111.0：位置が違うおそれがある（確かめている途中） */
    val trouble: Boolean = false,
    /** 位置を直した直後だけ、動かした量 [mm] */
    val movedMm: Float? = null,
    /** v0.116.0：いまの方位で、写真の高さの段が空いている所（いまの仰角からの差 [°]、空き [°]）。なければ null */
    val gap: FloatArray? = null,
    /** v0.90.0：ぼけていて写真を撮らなかった（少しの間だけ true） */
    val unsharp: Boolean = false,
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
        // 箱はアンカーと組。アンカーを捨てるなら箱も捨てる（残すと「開始」できるのに何も撮れない）
        if (session !== s) { anchor = null; boxBottom = null; if (phase == Phase.READY) phase = Phase.AIM; session = s }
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
    // v0.111.0：外れて戻ったら、ScanTrack が地図と照合して確かめる（旧：ジャイロの回転と比べて「区切り」を分けていたが、位置は確かめられず、区切りは仕上げで使っていなかった）
    @Volatile private var lostSinceNs = 0L
    @Volatile private var resumeAtNs = 0L
    @Volatile private var lastThumb: android.graphics.Bitmap? = null

    // v0.111.0：位置の追従と確認（ScanTrack）。写真ごと（位置が怪しい間は TRACK_MS おきのコマでも）、専用のスレッド
    // 写真・静止画・seen の姿勢は ARCore のまま持ち、補正は使うときに掛ける（二重に掛けない）
    @Volatile private var track: ScanTrack? = null
    private val orb = ScanOrb()
    private val trackExec = Executors.newSingleThreadExecutor { r -> Thread(r, "scan3d-track").apply { priority = Thread.NORM_PRIORITY - 1 } }
    private val trackPending = AtomicInteger(0)
    private var trackLastNs = 0L
    private var fixNow = ScanTrack.Fix.NONE // このコマで使う補正（GL スレッド）
    @Volatile private var movedMm = 0f; @Volatile private var movedUntilMs = 0L

    // v0.90.0：ピントの補助とぼけた写真の除外。実機 203355：無地の黒い側面で AF が迷い（0〜5.5 D）、像がぼけて ARCore の位置もずれた。
    // 目安は「直前の鮮明な写真の AF の位置＋物までの距離の変化 [D]」。v0.100.0：外れた回数を数えるだけ（レンズは送らない。
    // 送り直しは ARCore の流れを乱し、2 s ごとに AF と入れ替わって迷いを増やしえた）
    private val sharpHist = ArrayDeque<Float>()
    @Volatile private var focus = ScanFocus()
    @Volatile private var focusPts: FloatArray? = null // 物の面の点（間引き）
    private var focusDist: Float? = null; private var focusDistMs = 0L; private var focusLast = -1f
    /** (止める, AF のモード) */
    @Volatile var focusLock: ((Boolean, Int) -> Unit)? = null
    @Volatile private var unsharpUntilMs = 0L

    /** ジャイロの生の値（主スレッドから） */
    fun onGyro(x: Float, y: Float, z: Float, tsNs: Long) { omega = ScanGuide.omega(x, y, z) }

    /** 走査中、追跡できているコマで呼ぶ。true なら、このコマは使ってよい */
    private fun watchTracking(): Boolean {
        val now = System.nanoTime()
        if (lostSinceNs != 0L) {
            val gapMs = (now - lostSinceNs) / 1_000_000; diag.recovered(gapMs)
            if (gapMs > ScanParams.SUSPECT_MS) track?.suspect() // ごく短い途切れは、写真ごとの確認に任せる
            lostSinceNs = 0L; lastPhoto = null
            resumeAtNs = now + ScanParams.QUARANTINE_MS * 1_000_000
        }
        return now >= resumeAtNs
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
    @Volatile private var coverage = ScanGuide.Coverage(floatArrayOf(0f, 0f, 0f))
    private val frames = ArrayList<FrameRecord>()
    // 保存する写真（コマの番号と一時ファイル）。間隔を空けて選ぶ（多視点ステレオ・色を貼る用）
    private val jpegs = ArrayList<Pair<Int, File>>()
    private val photos = ArrayList<PhotoRecord>()
    // 写真の判定は GL スレッドで（撮った枚数・最後の写真の姿勢）
    private var lastPhoto: Pose? = null
    /** 静止画で撮るときのプレビューのぶれの緩め（v0.75.0） */
    private val STILL_BLUR_RELAX = 1.6f
    private val STILL_BLUR_MAX_FHD = 1.5f
    private val photoCount = AtomicInteger(0)
    // v0.69.0：升目（−1〜59 を 0〜60 に）ごとの、残している写真の枚数と一番大きなぶれ。写真は worker で入れ替える
    private val photoCell = HashMap<Int, Int>()
    // v0.116.0：後ろの COVER_AZ 個は、高さの段をつなぐ写真（方位ごと）。普通の升目が一杯でも撮り、入れ替えでも消さない
    private val cellCount = IntArray(ScanParams.COVER_AZ * (ScanParams.COVER_EL + 1) + 1)
    private val cellWorst = FloatArray(ScanParams.COVER_AZ * (ScanParams.COVER_EL + 1) + 1)
    @Volatile private var camGap: FloatArray? = null
    /** 利用者が「撮れない」と外した升（壁・物陰）。差し替えるだけで中は書き換えない */
    @Volatile private var skip = BooleanArray(ScanParams.COVER_AZ * ScanParams.COVER_EL)
    fun skipCell(i: Int) { if (phase == Phase.SCANNING && i in skip.indices) { skip = skip.copyOf().also { it[i] = true }; diag.skipped = skip.count { it }; push(true) } }
    fun unskip() { skip = BooleanArray(skip.size); diag.skipped = 0; push(true) }
    private fun coverCounts() = IntArray(coverage.cells.size) { cellCount[it + 1] }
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

    @Volatile private var viewClear: FloatArray? = null   // 透ける壁の三角形（位置・色）
    private fun showModel(m: Mesh?, tex: ViewTex? = null) {
        viewMesh = m; viewTex = tex; meshChanged = true
        viewClear = tex?.clear?.let { c -> FloatArray(c.indices.size * 6) { i -> if (i % 6 < 3) c.positions[c.indices[i / 6] * 3 + i % 6] else 1f } }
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
        if ((phase != Phase.AIM && phase != Phase.READY) || starting) return
        starting = true // 読み込みの途中で「開始」すると、撮影中に表示の画面へ切り替わる
        worker.execute {
            try {
                val (m, tex) = ScanLibrary.load(context, uri)
                showModel(m, tex); viewing = true; phase = Phase.VIEW
                dims = null; triangles = m.triangleCount; message = null
            } catch (e: Throwable) { message = "開けませんでした：${e.message}" }
            starting = false
            push(true)
        }
    }

    fun closeView() {
        if (phase != Phase.VIEW) return
        viewing = false; showModel(null); triangles = 0
        phase = idle()
        push(true)
    }

    fun onScale(f: Float) {
        if (viewing) { zoom = (zoom * f).coerceIn(0.3f, 6f); return }
        if (phase != Phase.AIM && phase != Phase.READY) return
        boxSize = params.clampBox(boxSize * f)
        boxBottom?.let { boxBottom = floatArrayOf(it[0], -margin(), it[2]) } // 机はアンカーの高さ（tableY は前の仕上げの値が残る）
        push(true)
    }

    @Volatile private var starting = false
    private fun idle() = if (boxBottom != null) Phase.READY else Phase.AIM
    fun start() {
        val b = boxBottom ?: run { say("対象を置いた面をタップして、範囲の箱を置いてください"); return }
        if (phase != Phase.READY || starting) return
        val size = boxSize
        val center = floatArrayOf(b[0], b[1] + size / 2, b[2])
        message = null
        tableY = 0f // 前の仕上げで見つけた床を次の撮影へ持ち越さない
        // v0.79.1：先に全部を初期化し、最後に SCANNING にする（旧：先に SCANNING にしたため、GL スレッドが古い selector・coverage や
        // 消している途中の seen を使い、diag も書き込み中に 0 に戻していた）
        skip = BooleanArray(skip.size)
        diag.reset(); seen.clear(); lastDepthTs = 0L; lastPhoto = null; photoCount.set(0); shutterAtStop = null
        lostSinceNs = 0L; resumeAtNs = 0L; lastThumb = null
        track = ScanTrack(center, size); trackLastNs = 0L; movedUntilMs = 0L
        sharpHist.clear(); exposure = ScanExposure(); extent = null; metered.clear(); focus = ScanFocus(); focusPts = null; focusDist = null; unsharpUntilMs = 0L
        newPoints = null; pointsChanged = true
        startRec()
        liveView = null; live = null; liveExec.execute { liveMap.reset() }
        surfDraw = null; surfText = ""; surfExec.execute { surf.reset(); surfHist.clear(); surfHistAt = 0 }
        forms.reset(); formShow = null; formRound++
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
        stopRec()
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
                phase = Phase.SCANNING
                message = if (anchor != null) "仕上げを中止しました。続けて撮れます" else "仕上げを中止しました。画面を開き直したので撮り足せません（停止して作り直すか、破棄）"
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
                var saved = true
                val msg = try { "裏で仕上げたので自動で保存しました：" + store() } catch (e: Throwable) { saved = false; diag.error(e); "自動の保存に失敗しました：${e.message}" }
                // 保存できなかったら写真と形は捨てない（PREVIEW に残して、もう一度保存できる）
                if (saved) { resetOnWorker(); viewing = false; showModel(null) }
                phase = if (saved) idle() else Phase.PREVIEW; message = msg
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
            var saved = true
            val msg = try { "保存しました：" + store() } catch (e: Throwable) { saved = false; diag.error(e); "保存できませんでした（もう一度保存できます）：${e.message}" }
            ScanWorkService.finish(context, msg, !saved && !visible)
            if (saved) { resetOnWorker(); viewing = false; showModel(null) }
            phase = if (saved) idle() else Phase.PREVIEW
            message = msg
            push(true)
        }
    }

    fun discard() {
        if (phase != Phase.PREVIEW && phase != Phase.SCANNING) return
        stopRec()
        worker.execute { resetOnWorker(); viewing = false; showModel(null); phase = idle(); message = "破棄しました"; push(true) }
    }

    /**
     * v0.75.0：写真を静止画でも撮る（共有カメラのとき）。stillTaker(番号, 露出量) が false なら撮れない（前の 1 枚が届く前など）。
     * 届いた静止画は onStill で受け、GL のスレッドでその時刻の姿勢を前後のコマから補間して持つ
     */
    @Volatile var stillTaker: ((Int, Float) -> Boolean)? = null
    /** レンズの焦点距離 [m]（0 は不明）。仕上げのブリージング補正に使う */
    @Volatile var lensFocalM: () -> Float = { 0f }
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
    /** v0.135.0：静止画の露出。測る範囲は物の範囲（まだ無ければ箱）。撮る前に番号ごとの範囲と見積もりを控え、写った絵で測り直す */
    @Volatile private var exposure = ScanExposure()
    @Volatile private var extent: Array<FloatArray>? = null
    private val metered = java.util.concurrent.ConcurrentHashMap<Int, Pair<FloatArray, Float>>()
    fun onMeter(idx: Int, y: ByteArray, w: Int, h: Int, e: Float) { val (r, want) = metered.remove(idx) ?: return
        exposure.seen(want, ScanStill.want(y, w, h, r, e)); diag.stillLuma(ScanStill.luma(y, w, h, r, 0.5f, 0.5f)) }
    private fun meterBox(t: Tsdf): Array<FloatArray> = extent ?: arrayOf(FloatArray(3) { t.boxCenter[it] - t.boxSize / 2 }, FloatArray(3) { t.boxCenter[it] + t.boxSize / 2 })

    /** worker で呼ぶ。向きの中心を箱の中心から物の中心へ移し、撮った写真の升目を数え直す（ずれが距離の RECENTER_SHARE を超えたときだけ） */
    private fun recenter(e: Array<FloatArray>) {
        val c = FloatArray(3) { (e[0][it] + e[1][it]) / 2 }; val o = coverage.center; val dx = c[0] - o[0]; val dy = c[1] - o[1]; val dz = c[2] - o[2]
        val move = kotlin.math.sqrt(dx * dx + dy * dy + dz * dz); if (move < RECENTER_SHARE * (distM ?: 0.45f)) return
        val n = ScanGuide.Coverage(c); val az = ScanParams.COVER_AZ; val cnt = IntArray(cellCount.size); val worst = FloatArray(cellCount.size)
        for (p in photos.sortedBy { it.index }) { val t = fixed(p.index, p.pose).t; val cell = n.cell(t); val bridge = cell >= 0 && n.bridges(t); n.mark(t)
            val slot = if (bridge) n.cells.size + 1 + cell % az else cell + 1; photoCell[p.index] = slot; cnt[slot]++; worst[slot] = max(worst[slot], p.blurPx) }
        for (i in cnt.indices) { cellCount[i] = cnt[i]; cellWorst[i] = worst[i] }
        coverage = n; diag.recentered++; diag.centerMm = move * 1000
    }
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
        worker.shutdown(); trackExec.shutdown(); liveExec.shutdown(); surfExec.shutdown(); formExec.shutdown()
    }

    // v0.91.0：プレビューの流れを ARCore の Recording API で mp4 に記録（解析用。重いので画面の「解析用の動画」が入のときだけ）。
    // 撮影中に部品を見いだす処理を手元で再生して確かめるため（notes/spec_capture_primitives.md の Gate 1）。
    // 共有カメラでも記録はできる（再生は ARCore でなく ffmpeg で読む）。各コマの姿勢（アンカー基準）とピントは自前の track と rec_poses.txt に
    // （v0.100.0：rec_poses.txt は軽いので、動画を切っていても残す）
    @Volatile var recordPreview = false
    private val recTrackId = java.util.UUID.fromString("5c3d0a91-1e2b-4c7a-9f10-3a5b7c9d0e21")
    private val recFile get() = File(context.cacheDir, "preview_rec.mp4")
    private val recLines = ArrayList<String>()

    private fun startRec() {
        synchronized(recLines) { recLines.clear() }
        recFile.delete()
        val s = session ?: return
        if (!recordPreview) return
        try {
            if (s.recordingStatus == RecordingStatus.OK) s.stopRecording()
            s.startRecording(RecordingConfig(s).setMp4DatasetUri(android.net.Uri.fromFile(recFile)).setAutoStopOnPause(true)
                .addTrack(Track(s).setId(recTrackId)))
        } catch (e: Exception) { diag.error(e) }
    }

    private fun stopRec() {
        val s = session ?: return
        try { if (s.recordingStatus == RecordingStatus.OK) s.stopRecording() } catch (e: Exception) { diag.error(e) }
    }

    /** 1 行：時刻 [ns]、位置 t(3)、向き q(xyzw)、ピント [D]。最初の行の前に内部の値（fx fy cx cy w h） */
    private fun recFrame(frame: Frame, cam: Camera, p: com.google.ar.core.Pose) {
        val f = meta(frame).focus
        val q = p.rotationQuaternion
        val line = "%d %.6f %.6f %.6f %.7f %.7f %.7f %.7f %.3f".format(java.util.Locale.US, frame.timestamp, p.tx(), p.ty(), p.tz(), q[0], q[1], q[2], q[3], f)
        synchronized(recLines) {
            if (recLines.isEmpty()) cam.imageIntrinsics.let { k ->
                recLines += "# intr %.3f %.3f %.3f %.3f %d %d".format(java.util.Locale.US, k.focalLength[0], k.focalLength[1], k.principalPoint[0], k.principalPoint[1], k.imageDimensions[0], k.imageDimensions[1])
            }
            recLines += line
        }
        if (session?.recordingStatus == RecordingStatus.OK) try { frame.recordTrackData(recTrackId, java.nio.ByteBuffer.wrap(line.toByteArray(Charsets.US_ASCII))) } catch (x: Exception) {}
    }

    // v0.92.0：撮影中の部品の 2D 検出（ScanLive）。カメラの画像（CPU 画像の輝度）だけを使い、画面の描画は使わない
    private val liveExec = Executors.newSingleThreadExecutor { r -> Thread(r, "scan3d-live").apply { priority = Thread.NORM_PRIORITY - 1 } }
    @Volatile private var liveBusy = false
    @Volatile private var live: ScanLiveMap.Shown? = null
    private val liveMap = ScanLiveMap()
    private var liveLastNs = 0L
    @Volatile private var liveView: ScanLiveMap.View? = null   // 隠れの判断に使う直近の深度と姿勢
    @Volatile private var liveMs = 0L
    // v0.96.0：積み上がった面への曲面の当てはめ（ScanSurf）。積み上げを待たせないよう別のスレッドで、空いているときだけ
    private val surfExec = Executors.newSingleThreadExecutor { r -> Thread(r, "scan3d-surf").apply { priority = Thread.MIN_PRIORITY } }
    private val surfBusy = java.util.concurrent.atomic.AtomicBoolean(false)
    private val surf = ScanSurf()
    private class SurfDraw(val seg: FloatArray, val curved: BooleanArray)
    @Volatile private var surfDraw: SurfDraw? = null
    @Volatile private var surfText = ""
    private val surfHist = ArrayList<String>(); private var surfHistAt = 0   // surfExec だけが触る

    /** 撮影中に見いだした面・形の記録（live.json）。曲面を持つ surfExec で作る。何も無ければ null */
    private fun liveJson(): String? = try {
        surfExec.submit(java.util.concurrent.Callable { ScanLiveDump.json(surf.surfs, surf.confirmed(), surf.spines, live, formShow?.forms, surfHist, tableY) }).get()
    } catch (e: Exception) { diag.error(e); null }

    private fun fitSurfaces(m: Mesh, t: Tsdf) {
        if (!surfBusy.compareAndSet(false, true)) return
        surfExec.execute {
            try {
                if (tsdf !== t || phase != Phase.SCANNING) return@execute
                val t0 = System.nanoTime()
                val lv = live
                surf.update(m, t.origin()[1] + 2 * t.voxel, t.voxel, lv?.faces ?: emptyList(), lv?.axes ?: emptyList()) // 机は箱の底より 2 ボクセル上
                val good = surf.confirmed().filterNot { it.face }.sortedByDescending { it.n }.take(12)
                val seg = FloatArray(good.sumOf { it.grid.size }); val cv = BooleanArray(seg.size / 9); var o = 0
                for (g in good) { g.grid.copyInto(seg, o); cv.fill(g.type != ScanSurf.Type.PLANE, o / 9, (o + g.grid.size) / 9); o += g.grid.size }
                if (phase == Phase.SCANNING) surfDraw = SurfDraw(seg, cv)
                // 途中の様子（写真 HIST_STEP 枚ごと）。次の向きを決める案を手元で試すため
                val n = photoCount.get()
                if (n >= surfHistAt && surfHist.size < HIST_MAX) { surfHistAt = n + HIST_STEP; surfHist += ScanLiveDump.snapshot(n, surf.confirmed(), lv, formShow?.forms) }
                val took = (System.nanoTime() - t0) / 1_000_000; diag.surf(took)
                surfText = "# surf 所要 $took ms（種類 点数 回数 残り[mm] 原点 軸 係数）\n" + surf.surfs.joinToString("\n") { g ->
                    "surf ${g.type}${if (g.face) "*" else ""} ${g.n} ${g.hits} %.2f ".format(java.util.Locale.US, g.rms * 1000) + (g.o + g.ez + g.c).joinToString(" ") { "%.5f".format(java.util.Locale.US, it) } }
            } catch (e: Throwable) { diag.error(e) } finally { surfBusy.set(false) }
        }
    }

    // v0.106.0：代表コマの姿勢を調整し、角丸の輪郭・曲線・回転面・曲がった棒を見いだす（ScanForms）。数秒かかるので別のスレッドで、代表コマが増えたときだけ。かかった時間の 1.5 倍は休む
    private val formExec = Executors.newSingleThreadExecutor { r -> Thread { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); r.run() }.apply { name = "scan3d-form" } }
    private val formBusy = java.util.concurrent.atomic.AtomicBoolean(false)
    private val forms = ScanForms()
    private class FormShow(val forms: ScanForms.Forms, val curves: FloatArray, val bent: BooleanArray, val wires: FloatArray)
    @Volatile private var formShow: FormShow? = null
    @Volatile private var formRound = 0
    @Volatile private var formNext = 0L; @Volatile private var formSeen = 0
    private fun findForms(box: FloatArray, size: Float) {
        val n = forms.count; if (n < 8 || n - formSeen < 4 && n >= formSeen || System.nanoTime() < formNext || !formBusy.compareAndSet(false, true)) return
        formSeen = n; val round = formRound
        formExec.execute {
            val t0 = System.nanoTime()
            try {
                val f = forms.run(box, size); val cl = FloatList(); val b = ArrayList<Boolean>(); val wl = FloatList()
                for (c in f.curves) for (k in 0 until (if (c.closed) c.pts.size else c.pts.size - 1)) { for (p in arrayOf(c.pts[k], c.pts[(k + 1) % c.pts.size])) cl.add(p[0].toFloat(), p[1].toFloat(), p[2].toFloat()); b += c.bent[k] }
                for (g in f.bodies.map { ScanForms.wire(it) } + f.bars.map { ScanForms.wire(it) }) for ((p, q) in g) { wl.add(p[0].toFloat(), p[1].toFloat(), p[2].toFloat()); wl.add(q[0].toFloat(), q[1].toFloat(), q[2].toFloat()) }
                if (round == formRound && phase == Phase.SCANNING) formShow = FormShow(f, cl.toArray(), b.toBooleanArray(), wl.toArray())
            } catch (e: Throwable) { diag.error(e) } finally { formNext = System.nanoTime() + (System.nanoTime() - t0) * 3 / 2; formBusy.set(false) }
        }
    }

    /** LIVE_MS 以上おき（検出と積み上げの所要の 3 倍は空ける。表示だけに使う計算なので ARCore に CPU を譲る）に箱の写る範囲の輝度を写し取って検出に回す */
    private fun liveFrame(frame: Frame, bottom: FloatArray, rel: com.google.ar.core.Pose) {
        if (liveBusy || frame.timestamp - liveLastNs < max(LIVE_MS, 3 * liveMs) * 1_000_000L) return
        // v0.95.0：検出を 3D にするための、このコマの深度・姿勢・内部の値
        // 深度が取れないコマも使う（位置は多視点の交会で決まり、深度は新しい候補の仮の位置だけ）
        var depth = FloatArray(0); var dw = 0; var dh = 0
        try { frame.acquireDepthImage16Bits().use { dw = it.width; dh = it.height; depth = depthMeters(it) } } catch (x: Exception) { depth = FloatArray(0) }
        val ki = frame.camera.imageIntrinsics
        val intr = Intrinsics(ki.focalLength[0], ki.focalLength[1], ki.principalPoint[0], ki.principalPoint[1], ki.imageDimensions[0], ki.imageDimensions[1])
        val corner = floatArrayOf(0f, 0f, intr.width.toFloat(), 0f, 0f, intr.height.toFloat()); val tc = FloatArray(6)
        try { frame.transformCoordinates2d(Coordinates2d.IMAGE_PIXELS, corner, Coordinates2d.TEXTURE_NORMALIZED, tc) } catch (x: Exception) { return }
        val uv = floatArrayOf(tc[0], tc[1], tc[2] - tc[0], tc[3] - tc[1], tc[4] - tc[0], tc[5] - tc[1])
        val view = ScanLiveMap.View(toPose(rel), intr, depth, dw, dh, uv)
        liveView = view
        val box = bottom.copyOf(); val size = boxSize
        val img = grab(frame) ?: return
        val w = img.w; val h = img.h
        // 箱の 8 角を画面の座標へ → 画像の画素へ（後ろに回った角があれば画像全体）
        val hs = boxSize / 2; val ndc = FloatArray(16); var behind = false
        var k = 0
        for (dy in 0..1) for (dx in 0..1) for (dz in 0..1) {
            val v = floatArrayOf(bottom[0] + (dx * 2 - 1) * hs, bottom[1] + dy * boxSize, bottom[2] + (dz * 2 - 1) * hs, 1f)
            val o = FloatArray(4); Matrix.multiplyMV(o, 0, mvp, 0, v, 0)
            if (o[3] <= 0.01f) behind = true else { ndc[k++] = o[0] / o[3]; ndc[k++] = o[1] / o[3] }
        }
        val roi = if (behind) intArrayOf(0, 0, w, h) else {
            val px = FloatArray(16)
            try { frame.transformCoordinates2d(Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES, ndc, Coordinates2d.IMAGE_PIXELS, px) } catch (x: Exception) { return }
            var a = Float.MAX_VALUE; var b = Float.MAX_VALUE; var c = -Float.MAX_VALUE; var d = -Float.MAX_VALUE
            for (i in 0 until 8) { a = min(a, px[i * 2]); c = max(c, px[i * 2]); b = min(b, px[i * 2 + 1]); d = max(d, px[i * 2 + 1]) }
            val m = 0.1f * max(c - a, d - b)
            intArrayOf((a - m).toInt(), (b - m).toInt(), (c + m).toInt(), (d + m).toInt())
        }
        liveLastNs = frame.timestamp; liveBusy = true
        val ts = frame.timestamp
        liveExec.execute {
            val t0 = System.nanoTime()
            try {
                val want = phase == Phase.SCANNING && forms.wants(view.pose)
                ScanLive.detect(ts, img.y, w, h, roi, want)?.let { found ->
                    val res = found.res
                    liveMap.add(res, view, box, size)
                    if (want) { forms.add(ScanForms.Shot(res, view, found.edges, found.kp, found.des)); findForms(box, size) } else if (phase == Phase.SCANNING) forms.addRest(res, view)
                    if (phase == Phase.SCANNING) live = liveMap.shown(view, box, size).let { s -> formShow?.forms?.let { ScanForms.tidy(s, it) } ?: s }
                    // 時刻 ms 検出（直線 楕円）積み上げ（直線 候補 確定、楕円 候補 確定）深度なし 箱の外
                    synchronized(recLines) { if (recLines.isNotEmpty()) recLines += "# live ${res.ts} ${res.ms} ${res.lines.size / 4} ${res.ellipses.size / 5} ${liveMap.stats(box, size)}" }
                }
            } catch (t: Throwable) { diag.error(t) } finally { liveMs = (System.nanoTime() - t0) / 1_000_000; diag.live(liveMs); liveBusy = false }
        }
    }

    /** 積み上がった部品を 3D の位置に描く：曲面＝黄、平面＝青（細線）、直線で囲まれた平面＝半透明の青の塗り（v0.101.0）、立体の軸＝紫の一点鎖線（v0.102.0、いつも見える）、直線＝緑、円弧＝赤。物陰と裏側は点線 */
    private fun drawLive(cam: com.google.ar.core.Pose) {
        val v = liveView
        surfDraw?.let { sd ->
            val g = sd.seg; val out = FloatList()
            for (i in sd.curved.indices) {
                val o = i * 9
                val back = (cam.tx() - g[o]) * g[o + 6] + (cam.ty() - g[o + 1]) * g[o + 7] + (cam.tz() - g[o + 2]) * g[o + 8] <= 0f
                if (sd.curved[i]) addSeg(out, v, g, o, o + 3, back, 1f, 1f, 0f) else addSeg(out, v, g, o, o + 3, back, 0f, 0.35f, 1f)
            }
            val d = out.toArray(); gl.drawLines(d, d.size / 6, mvp, 1.5f)
        }
        formShow?.let { f -> val out = FloatList()
            for (i in f.bent.indices) if (f.bent[i]) addSeg(out, v, f.curves, i * 6, i * 6 + 3, false, 1f, 0f, 0f) else addSeg(out, v, f.curves, i * 6, i * 6 + 3, false, 0f, 1f, 0f)
            val c = out.toArray(); gl.drawLines(c, c.size / 6, mvp, 2f)
            val wire = FloatList(); for (o in 0 until f.wires.size step 6) addSeg(wire, v, f.wires, o, o + 3, false, 1f, 1f, 0f); val d = wire.toArray(); gl.drawLines(d, d.size / 6, mvp, 1.5f) }
        val res = live ?: return
        val fill = FloatList()
        for (f in res.faces) {
            if (v != null && ScanLiveMap.occluded(v, f.o[0].toFloat(), f.o[1].toFloat(), f.o[2].toFloat(), occTmp)) continue // 裏・物陰の面は塗らない
            for (i in 1 until f.pts.size - 1) for (p in arrayOf(f.pts[0], f.pts[i], f.pts[i + 1])) { fill.add(p[0].toFloat(), p[1].toFloat(), p[2].toFloat()); fill.add(0f, 0.35f, 1f) }
        }
        val fd = fill.toArray(); gl.drawFill(fd, fd.size / 6, mvp)
        // 軸は物の中を通るので、隠れの判断はしない。長い線・短い線を交互に
        val ax = FloatList()
        // v0.104.0：曲がった軸（弧の縁から・立体の面から）も、折れ線として同じ描き方で
        for (path in res.axes.map { listOf(it.at(it.lo - AXIS_OUT), it.at(it.hi + AXIS_OUT)) } + (res.bends + surf.spines).map { it.path }) {
            var k = 0; var left = 0.012 // いまの線（偶数）・切れ目（奇数）の残り。長い線・切れ目・短い線・切れ目の順
            for (i in 1 until path.size) { val a = path[i - 1]; val b = path[i]; val l = kotlin.math.sqrt((0..2).sumOf { (b[it] - a[it]) * (b[it] - a[it]) }); var t = 0.0
                while (t < l - 1e-9) { val e = min(l, t + left)
                    if (k % 2 == 0) for (s in doubleArrayOf(t, e)) { ax.add((a[0] + s / l * (b[0] - a[0])).toFloat(), (a[1] + s / l * (b[1] - a[1])).toFloat(), (a[2] + s / l * (b[2] - a[2])).toFloat()); ax.add(1f, 0f, 1f) }
                    left -= e - t; t = e; if (left < 1e-9) { k++; left = if (k % 4 == 0) 0.012 else 0.003 } } }
        }
        val ad = ax.toArray(); gl.drawLines(ad, ad.size / 6, mvp, 4f)
        val out = FloatList()
        for (o in 0 until res.lines.size step 6) addSeg(out, v, res.lines, o, o + 3, false, 0f, 1f, 0f)
        for (o in 0 until res.arcs.size step 6) addSeg(out, v, res.arcs, o, o + 3, false, 1f, 0f, 0f)
        val d = out.toArray(); gl.drawLines(d, d.size / 6, mvp, 2f)
    }

    private val occTmp = FloatArray(3)

    /** 線分 src[a..]→src[b..] を短いこまに分けて足す。隠れているこまは 1 つおき（点線） */
    private fun addSeg(out: FloatList, v: ScanLiveMap.View?, src: FloatArray, a: Int, b: Int, back: Boolean, r: Float, g: Float, bl: Float) {
        val dx = src[b] - src[a]; val dy = src[b + 1] - src[a + 1]; val dz = src[b + 2] - src[a + 2]
        val n = max(1, kotlin.math.ceil(kotlin.math.sqrt(dx * dx + dy * dy + dz * dz) / (2 * ScanLiveMap.DASH)).toInt()) * 2
        for (i in 0 until n) {
            val m = (i + 0.5f) / n
            val hidden = back || (v != null && ScanLiveMap.occluded(v, src[a] + m * dx, src[a + 1] + m * dy, src[a + 2] + m * dz, occTmp))
            if (hidden && i % 2 == 1) continue
            for (e in 0..1) {
                val t = (i + e).toFloat() / n
                out.add(src[a] + t * dx, src[a + 1] + t * dy, src[a + 2] + t * dz); out.add(r, g, bl)
            }
        }
    }

    private fun resetOnWorker() {
        recFile.delete()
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

    // v0.100.0：同じコマの画像の写しと撮影情報は 1 回だけ取り、部品の検出・積み上げの色・写真で使い回す（以前はそれぞれが取り直していた）
    private class Meta(val exposureS: Float, val iso: Int, val focus: Float, val afMode: Int = -1, val afState: Int = -1)
    private var metaTs = 0L; private var metaLast = Meta(1f / 30, -1, -1f)
    private fun meta(frame: Frame): Meta {
        if (metaTs != frame.timestamp) {
            val m = try { frame.imageMetadata } catch (e: Exception) { null }
            fun <T> get(def: T, f: (ImageMetadata) -> T): T = try { if (m == null) def else f(m) } catch (e: Exception) { def }
            metaLast = Meta(get(1f / 30) { it.getLong(ImageMetadata.SENSOR_EXPOSURE_TIME) / 1e9f }, get(-1) { it.getInt(ImageMetadata.SENSOR_SENSITIVITY) },
                get(-1f) { it.getFloat(ImageMetadata.LENS_FOCUS_DISTANCE) }, get(-1) { it.getByte(ImageMetadata.CONTROL_AF_MODE).toInt() }, get(-1) { it.getByte(ImageMetadata.CONTROL_AF_STATE).toInt() })
            metaTs = frame.timestamp
        }
        return metaLast
    }
    private var grabTs = 0L; private var grabLast: YuvCopy? = null
    private fun grab(frame: Frame): YuvCopy? {
        if (grabTs != frame.timestamp || grabLast == null) {
            grabLast = try { frame.acquireCameraImage().use { YuvCopy(it) } } catch (x: Exception) { null }
            grabTs = frame.timestamp
        }
        return grabLast
    }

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
        val t0 = System.nanoTime()
        val fresh = frame.timestamp != camTsSeen // 待ち時間切れで前と同じコマが返ることがある。そのときは描くだけ
        if (fresh) {
            if (phase == Phase.SCANNING && camTsSeen != 0L) diag.camGap((frame.timestamp - camTsSeen) / 1e6)
            camTsSeen = frame.timestamp; camFrames++
        }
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
            fixNow = if (phase == Phase.SCANNING || phase == Phase.BUILDING) track?.fix ?: ScanTrack.Fix.NONE else ScanTrack.Fix.NONE
            val toObj = com.google.ar.core.Pose(FloatArray(3) { fixNow.t[it].toFloat() }, floatArrayOf(0f, kotlin.math.sin(fixNow.yaw / 2).toFloat(), 0f, kotlin.math.cos(fixNow.yaw / 2).toFloat()))
            a.pose.compose(toObj.inverse()).toMatrix(anchorM, 0)
            Matrix.multiplyMM(vm, 0, view, 0, anchorM, 0)
            val raw = a.pose.inverse().compose(cam.pose); val rel = toObj.compose(raw) // カメラの姿勢（アンカー基準。地図の補正があってもアンカーと一緒に動く）
            updateMotion(frame, rel)
            Matrix.multiplyMM(mvp, 0, proj, 0, vm, 0)
            gl.drawPoints(mvp, 4f) // v0.93.0：特徴点は半透明の灰色（部品の線を目立たせる）
            boxBottom?.let {
                val scanning = phase == Phase.SCANNING
                // 箱の色：緑＝位置を確かめた、黄＝新しい向きでまだ確かめられない、赤＝位置が違うおそれ
                val tr = if (scanning) track else null
                gl.drawBox(mvp, it, boxSize, if (tr == null || tr.state == ScanTrack.State.OK) 0.3f else 1f, if (tr?.trouble == true) 0.2f else 0.9f, if (tr?.trouble == true) 0.2f else 0.3f)
                if (scanning) {
                    if (fresh) { recFrame(frame, cam, raw); liveFrame(frame, it, rel) }
                    drawLive(rel)
                    camCell = coverage.cell(floatArrayOf(rel.tx(), rel.ty(), rel.tz())); camGap = coverage.gap(floatArrayOf(rel.tx(), rel.ty(), rel.tz()))
                    val counts = coverCounts()
                    gl.drawDome(mvp, coverage.center, boxSize * 1.1f, counts, ScanGuide.shortage(counts, skip), camCell, 22f)
                }
            }
            if (fresh && phase == Phase.SCANNING && watchTracking()) try { processFrame(frame, cam, rel, raw) } catch (e: Throwable) { diag.error(e) }
        } else if (phase == Phase.SCANNING) {
            if (lostSinceNs == 0L) lostSinceNs = System.nanoTime(); freeFocus(frame.timestamp / 1_000_000)
            verdict = ScanGuide.Verdict.NOT_TRACKING
            if (fresh) diag.verdict(ScanGuide.Verdict.NOT_TRACKING)
            if (fresh && tracking) diag.lost("ANCHOR_" + (a?.trackingState?.name ?: "NONE")) // カメラは追えているのに箱が追えないコマ
        }
        if (phase == Phase.SCANNING) diag.gl((System.nanoTime() - t0) / 1e6) else freeFocus(frame.timestamp / 1_000_000)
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
        viewClear?.let { gl.drawFill(it, it.size / 6, mvp, viewTex?.clearTint ?: ScanGl.CLEAR_TINT) }
    }

    private fun margin() = 2 * params.voxelFor(boxSize)

    private fun placeBox(frame: Frame, x: Float, y: Float) {
        val hits = frame.hitTest(x, y)
        // 物そのものをタップしても、箱の底は机の平面にそろえる（水平な平面の当たりを優先）
        val hit = hits.firstOrNull { h -> (h.trackable as? Plane)?.let { it.type == Plane.Type.HORIZONTAL_UPWARD_FACING && it.isPoseInPolygon(h.hitPose) } == true }
            ?: hits.firstOrNull() ?: run { say("面が見つかりません。端末を少し動かしてからタップしてください"); return }
        val p = hit.hitPose
        val s = session ?: return
        val onPlane = hit.trackable is Plane
        // 物をタップすると、視線の先の机の点は物の裏になる（背が高く、浅い角度ほど遠い）。手前の面より TAP_BEHIND_M を超えて奥には置かない
        var x0 = p.tx(); var z0 = p.tz(); diag.tapPulledMm = 0f
        val near = hits[0]
        if (onPlane && (near.trackable is DepthPoint || near.trackable is Point) && near.hitPose.ty() - p.ty() > TAP_ABOVE_M) {
            val dx = x0 - near.hitPose.tx(); val dz = z0 - near.hitPose.tz(); val d = kotlin.math.sqrt(dx * dx + dz * dz)
            if (d > TAP_BEHIND_M) { x0 = near.hitPose.tx() + dx * TAP_BEHIND_M / d; z0 = near.hitPose.tz() + dz * TAP_BEHIND_M / d; diag.tapPulledMm = (d - TAP_BEHIND_M) * 1000 }
        }
        anchor?.detach()
        // 向きは世界の軸のまま（+Y＝重力の逆）。位置だけアンカーに結びつける
        anchor = s.createAnchor(com.google.ar.core.Pose.makeTranslation(x0, p.ty(), z0))
        tableY = 0f
        // 机の面も箱に入れる（底を 2 ボクセル下げる）。大きさは机より上で測る
        boxBottom = floatArrayOf(0f, -margin(), 0f)
        phase = Phase.READY
        message = if (onPlane) null else "机の面をまだ確かめられません。端末を少し動かして、タップし直すと確実です"
        push(true)
    }

    // 距離と速さ（箱を置いたあと）
    @Volatile private var distM: Float? = null
    @Volatile private var speedMps = 0f
    @Volatile private var fast = false
    private var lastPos: FloatArray? = null
    private var lastPosTs = 0L
    private var fastUntil = 0L

    private fun updateMotion(frame: Frame, rel: com.google.ar.core.Pose) {
        val b = boxBottom ?: return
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

    private fun processFrame(frame: Frame, cam: Camera, rel: com.google.ar.core.Pose, raw: com.google.ar.core.Pose) {
        diag.tracking++
        val t = tsdf ?: return
        // 1) 映像のコマごとに、姿勢・ぶれ・重力の食い違いを覚えておく
        val mt = meta(frame); val exposureS = mt.exposureS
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
        if (mt.iso >= 0) diag.iso(mt.iso)
        diag.motion((kotlin.math.abs(omega) + speedMps / (distM ?: 0.45f).coerceAtLeast(0.1f)) * fl[0] * 1920f / dim[0])
        val pose = toPose(rel)
        run {
            val rawPose = toPose(raw)
            seen.addLast(Seen(frame.timestamp, raw, rawPose, blur, gDeg, exposureS, g?.copyOf() ?: FloatArray(3), frame.androidCameraTimestamp))
            // v0.76.7：静止画は JPEG にしてから届くので数秒遅れる。60 コマ（2 秒）では前のコマが消えていた → 20 秒分持つ
            while (seen.size > 600) seen.removeFirst()
            resolveStills(frame.androidCameraTimestamp)
            watchFocus(frame, pose)
            maybePhoto(frame, pose, rawPose, exposureS, fl[0])
            // 位置が怪しい間は、写真を待たずに確かめる
            if (track?.trouble == true && trackPending.get() == 0 && frame.timestamp - trackLastNs > TRACK_MS * 1_000_000 && blur <= ScanParams.PHOTO_BLUR_MAX_PX) grab(frame)?.let { follow(frame, it, rawPose, -1) }
        }

        // 2) 新しい深度が来ていれば、その深度を作ったコマの姿勢で使う
        val depthRaw = try { frame.acquireRawDepthImage16Bits() } catch (e: Exception) { diag.noDepth++; return }
        try {
            if (depthRaw.timestamp == lastDepthTs) { diag.sameDepth++; return }
            lastDepthTs = depthRaw.timestamp
            diag.depth++
            diag.depthLag((frame.timestamp - depthRaw.timestamp) / 1_000_000)
            // 深度の時刻と映像の時刻は 1 ns 単位では一致しない（v0.56.1 の実機で 247 回すべて不一致）。
            // 一番近いコマを選び、映像の間隔（約 33 ms）の半分より近ければ使う
            // v0.58.1：前後のコマの姿勢から深度の時刻の姿勢を補間する（いちばん近いコマでは最大 12 ms ずれていた）
            val e = poseAt(depthRaw.timestamp) ?: run { diag.noPose++; return }
            val ePose = fixNow.apply(e.pose)
            val v = selector.judge(ePose, true, e.blur, e.gDeg)
            verdict = v
            diag.verdict(v)
            if (v != ScanGuide.Verdict.OK || track?.trouble == true) return // 位置が怪しい間は積み上げない
            if (pending.get() >= 2) { diag.busy++; return } // 積み上げが追いつかない間は使わない
            selector.accept(ePose, true, e.blur, e.gDeg)

            val dw = depthRaw.width; val dh = depthRaw.height
            val depth = depthMeters(depthRaw)
            val conf = try { frame.acquireRawDepthConfidenceImage().use { confidence(it, dw, dh) } } catch (x: Exception) { null }
            // 色は今のコマの画像。深度より新しいので、今のコマの姿勢で投影する（v0.58.0 までは深度の姿勢で、色がずれていた）
            val yuv = grab(frame)
            val colorPose = pose
            val rec = FrameRecord(e.ts, ePose, e.gravity, e.exposureS, e.blur, e.gDeg)
            // 深度は縦横比が同じ画像の内部パラメータを縮めて使う。v0.56.3 の実機では深度 160×90（16:9）に
            // CPU 画像 640×480（4:3）のものを縦横別々に縮めていて、縦が 1.33 倍に伸び、点が違う所に出ていた
            val dK = depthIntrinsics(dw, dh, texK, imgK)
            diag.depthBase = "${dw}x${dh} from " + (if (dK.second) "texture ${texK.width}x${texK.height}" else "cpu ${imgK.width}x${imgK.height}")
            pending.incrementAndGet()
            worker.execute {
                try { integrate(t, depth, conf, dK.first, ePose, yuv, imgK, rec, colorPose) }
                catch (x: Throwable) { diag.error(x) }
                finally { pending.decrementAndGet() }
            }
        } finally { depthRaw.close() }
    }

    // ------------------------------------------------------------ worker

    /**
     * 仕上げ（ScanFinish：手元の Harness と同じ関数）。写真の照合で姿勢・内部パラメータ・歪みを詰め、輪郭の交わり・実測で形を作り、写真を貼る。
     * 深度の一致が ScanFinish.MIN_KEPT 未満なら使わない（ARCore の深度の面のまま）。
     */
    private fun refine(t: Tsdf): ScanRefine.Result? {
        // v0.107.0：水道の記録（箱 0.9 m、写真 420 枚）でメモリ不足になり、仕上げが丸ごと無くなっていた。落ちたら写真と幅を減らしてやり直す
        try { trackExec.submit {}.get() } catch (x: Exception) { diag.error(x) } // 最後の写真の位置の確認を待つ
        forms.reset()   // 代表コマの輪郭・深度を手放す（見いだした形 formShow は残る）
        // 2 回目は枚数を保って幅だけ減らす（モミは 90 枚・幅 520 で落ち、幅 448 なら通る）
        for ((cap, width) in listOf(ScanFinish.MAX_PHOTOS to null, ScanFinish.MAX_PHOTOS to 448, 60 to 448, 45 to 400)) { val r = refine(t, cap, width); if (r != null || !refineOom) return r; System.gc() }
        return null
    }
    private var refineOom = false
    private fun refine(t: Tsdf, cap: Int, width: Int?): ScanRefine.Result? {
        refineOom = false
        val ck = colorK ?: return null
        return try {
            val files = jpegs.toMap()
            // 追跡の区切りも捨てずに全部（v0.78.0）。静止画のない写真も形に使う（v0.79.1）
            val got = photos.sortedBy { it.index }.filter { files[it.index] != null }
            val withStill = got.count { stills[it.index] != null }
            fun decode(f: File, sample: Int): Triple<IntArray, Int, Int>? {
                val b = try { android.graphics.BitmapFactory.decodeFile(f.path, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }) } catch (x: OutOfMemoryError) { null } ?: return null
                val w = b.width; val h = b.height; val px = IntArray(w * h); b.getPixels(px, 0, w, 0, 0, w, h); b.recycle()
                return Triple(px, w, h)
            }
            val source = object : ScanFinish.Source {
                override fun preview(i: Int, sample: Int) = decode(files[got[i].index]!!, sample)
                override fun still(i: Int, sample: Int) = stills[got[i].index]?.let { decode(it.s.file, sample) }
                override fun stillWidth(i: Int) = stills[got[i].index]?.s?.w ?: 0
                override fun board(i: Int) = ScanBoardDetect.detect(files[got[i].index]!!)
            }
            val threads = (Runtime.getRuntime().availableProcessors() - 2).coerceIn(2, 6)
            val o = ScanFinish.run(ScanFinish.Input(got.map { ScanFinish.Photo(fixed(it.index, it.pose), 0, stills[it.index]?.let { s -> fixed(it.index, s.pose) }, it.focusD, stills[it.index]?.s?.focusDiopter ?: -1f) }, source, ck,
                t.boxCenter, t.boxSize, tableY, threads, isCancel = { it is BuildCancelled }, lensFocalM = lensFocalM(), width = width, maxPhotos = cap)) { s, i, n ->
                message = if (n > 1) "仕上げ：$s $i/$n" else "仕上げ：$s"; push(false); checkCancel()
            }
            usedIdx = o.used.map { got[it].index }
            if (o.floorFound) tableY = o.floorY
            val inRefine = o.used.count { stills[got[it].index] != null }
            diag.refineLog = "photos kept ${photos.size} taken ${photoCount.get()} replaced $replaced\n" +
                "stills ${if (o.useStill) "used" else "not used"} available $withStill/${got.size} in refine $inRefine/${o.used.size} noPose $stillsNoPose $stillTsNote ${shutterAtStop ?: ""}\n" +
                o.log
            message = null
            if (!o.ok) { message = "仕上げの照合が足りず、ARCore の面のままにしました（深度の一致 %.0f%%）".format(o.result.kept * 100); null } else o.result
        } catch (e: Throwable) {
            if (cancelBuild || e is BuildCancelled || e.cause is BuildCancelled) throw BuildCancelled()
            refineOom = generateSequence(e) { it.cause }.any { it is OutOfMemoryError }   // 別スレッドで落ちると ExecutionException に包まれる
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
    private fun maybePhoto(frame: Frame, pose: Pose, raw: Pose, exposureS: Float, focalPx: Float) {
        if (photos.size >= MAX_PHOTOS || photoPending.get() > 0) return
        val taker = stillTaker
        if (taker != null && stillBusy()) return
        val blur = ScanGuide.blurPx(omega, speedMps, distM ?: 0.45f, exposureS, focalPx)
        // 静止画で撮るときは、色と輪郭は静止画（1/250 s）から取るので、プレビューのぶれは特徴点に効く分だけ緩める
        if (blur > ScanParams.PHOTO_BLUR_MAX_PX * (if (taker != null) STILL_BLUR_RELAX else 1f)) return
        // v0.87.0：静止画（1/250 s）のぶれも見積もり、横 1920 で STILL_BLUR_MAX_FHD を超えそうなら撮らない
        if (taker != null) {
            val w = try { frame.camera.imageIntrinsics.imageDimensions[0] } catch (x: Exception) { 0 }
            if (w > 0 && ScanGuide.blurPx(omega, speedMps, distM ?: 0.45f, ScanShutter.TARGET_S, focalPx * 1920f / w) > STILL_BLUR_MAX_FHD) return
        }
        // v0.69.0：同じ向き（升目）に PHOTO_PER_CELL 枚そろっていたら、一番ぶれた写真より十分鮮明なときだけ撮って入れ替える
        val cell = coverage.cell(pose.t)
        val slot = if (cell >= 0 && coverage.bridges(pose.t)) coverage.cells.size + 1 + cell % ScanParams.COVER_AZ else cell + 1
        if (cellCount[slot] >= PHOTO_PER_CELL && blur >= cellWorst[slot] * REPLACE_RATIO) return
        val lp = lastPhoto
        if (lp != null) {
            val dx = pose.t[0] - lp.t[0]; val dy = pose.t[1] - lp.t[1]; val dz = pose.t[2] - lp.t[2]
            if (kotlin.math.sqrt(dx * dx + dy * dy + dz * dz) < PHOTO_MOVE_M && ScanGuide.angleDeg(pose.forward(), lp.forward()) < PHOTO_ROT_DEG) return
        }
        val yuv = grab(frame) ?: return
        // v0.90.0：ぼけた写真は撮らない（直近の写真の鮮明さの中央値の SHARP_MIN_RATIO 未満）
        val sharp = sharpness(yuv.y, yuv.w, yuv.h)
        val med = if (sharpHist.size >= SHARP_MIN_PHOTOS) sharpHist.sorted()[sharpHist.size / 2] else -1f
        if (med > 0f && sharp < SHARP_MIN_RATIO * med) { diag.unsharp++; focus.unsharp(); unsharpUntilMs = System.currentTimeMillis() + 1500; return }
        sharpHist.addLast(sharp); while (sharpHist.size > SHARP_HIST) sharpHist.removeFirst()
        val fNow = meta(frame).focus
        if (med > 0f && sharp >= SHARP_REF_RATIO * med) focus.sharp(fNow, focusDist)
        lastPhoto = pose
        coverage.mark(pose.t) // v0.61.0：升目は写真の向き（仕上げに効くのは写真なので）
        val idx = photoCount.getAndIncrement()
        val rec = PhotoRecord(idx, frame.timestamp, raw, exposureS, blur, focusD = fNow)
        follow(frame, yuv, raw, idx)
        if (taker != null) {
            // 静止画の露出：物（箱の写る範囲の中央）の明るさを目標に、プレビューの露出量から決める（逆光・明暗差の対策）
            val iso = meta(frame).iso.let { if (it >= 0) it else 100 }
            val t = tsdf
            val ii = frame.camera.imageIntrinsics
            val f = ii.focalLength; val pp = ii.principalPoint; val dims = ii.imageDimensions
            val nv = yuv.y; val w = yuv.w; val h = yuv.h
            val sx = w.toFloat() / dims[0]
            val eNow = exposureS * iso
            val r = t?.let { val (lo, hi) = meterBox(it); ScanStill.rect(w, h, pose, f[0] * sx, f[1] * sx, pp[0] * sx, pp[1] * sx, lo, hi) }
            val want = r?.let { ScanStill.want(nv, w, h, it, eNow) } ?: -1f
            if (r != null && want > 0f) metered[idx] = r to want
            if (!taker(idx, if (want > 0f) exposure.next(want) else eNow)) metered.remove(idx)
            diag.exposureMoves = exposure.moved
        }
        photoPending.incrementAndGet()
        worker.execute {
            try {
                val t1 = System.nanoTime()
                val f = File(context.cacheDir, "photo_%04d.jpg".format(idx))
                FileOutputStream(f).use { yuv.jpeg(it) }
                jpegs += idx to f; photos += rec; photoCell[idx] = slot
                prune(slot)
                lastThumb = android.graphics.BitmapFactory.decodeFile(f.path, android.graphics.BitmapFactory.Options().apply { inSampleSize = 4 })
                diag.photo((System.nanoTime() - t1) / 1_000_000, yuv.w, yuv.h)
            } catch (x: Throwable) { diag.error(x) } finally { photoPending.decrementAndGet() }
        }
    }

    /** 鮮明さ：輝度を 2 画素おきに取った 4 近傍のラプラシアンの分散（大きさによらない比で使う） */
    private fun sharpness(nv: ByteArray, w: Int, h: Int): Float {
        var s = 0.0; var s2 = 0.0; var n = 0
        var y = 2
        while (y < h - 2) {
            var x = 2; val r = y * w
            while (x < w - 2) {
                val c = nv[r + x].toInt() and 255
                val l = 4 * c - (nv[r + x - 2].toInt() and 255) - (nv[r + x + 2].toInt() and 255) - (nv[r - 2 * w + x].toInt() and 255) - (nv[r + 2 * w + x].toInt() and 255)
                s += l; s2 += l.toDouble() * l; n++
                x += 2
            }
            y += 2
        }
        if (n == 0) return 0f
        val m = s / n
        return (s2 / n - m * m).toFloat()
    }

    /** 画面の中央に写っている物の面までの距離 [m]（作っている立体の点から。床は除く）。写っていなければ null */
    private fun surfaceDist(pose: Pose): Float? {
        val p = focusPts ?: return null; val R = pose.r; val t = pose.t; val z = FloatArray(p.size / 3); var n = 0
        for (i in z.indices) {
            val x = p[i * 3] - t[0]; val y = p[i * 3 + 1] - t[1]; val w = p[i * 3 + 2] - t[2]; val d = x * R[2] + y * R[5] + w * R[8]
            if (d > 0.05f && x * x + y * y + w * w - d * d < FOCUS_CONE * FOCUS_CONE * d * d) z[n++] = d
        }
        if (n < 20) return null
        java.util.Arrays.sort(z, 0, n); return z[n / 10] // 手前の面（裏側の点も入っているので中央値にしない）
    }

    /** v0.103.0：観測した距離から AF の合うべき位置を決め、迷わないように止める・外す（ScanFocus） */
    private fun watchFocus(frame: Frame, pose: Pose) {
        val act = focusLock ?: return; val now = frame.timestamp / 1_000_000; val m = meta(frame)
        if (now - focusDistMs >= 100) { focusDistMs = now; focusDist = surfaceDist(pose) }
        val want = focus.want(focusDist)
        if (want != null && m.focus >= 0f) { diag.focusN++; if (abs(m.focus - want) > FOCUS_OFF_D) diag.focusOff++ }
        if (m.afMode >= 0 && m.afMode != 3 && m.afMode != 4) return // 連続 AF でなければ合図の意味が違う
        val still = abs(m.focus - focusLast) < 0.02f; focusLast = m.focus
        when (focus.step(now, m.focus, focusDist, if (m.afState >= 0) m.afState == 4 || m.afState == 5 else still)) {
            ScanFocus.Act.LOCK -> act(true, if (m.afMode == 4) 4 else 3)
            ScanFocus.Act.FREE -> act(false, if (m.afMode == 4) 4 else 3)
            ScanFocus.Act.NONE -> {}
        }
        diag.focusInfo = "$focus afMode ${m.afMode} state ${m.afState}"
    }

    /** 追跡が外れた・撮り終えたときは AF を自由に戻す */
    private fun freeFocus(ms: Long) { if (focus.release(ms) == ScanFocus.Act.FREE) focusLock?.invoke(false, if (metaLast.afMode == 4) 4 else 3) }

    /** 位置を地図と照合する。idx は写真の番号（確かめるだけのコマは -1） */
    private fun follow(frame: Frame, yuv: YuvCopy, raw: Pose, idx: Int) {
        val tr = track ?: return
        val ii = frame.camera.imageIntrinsics; val ts = frame.timestamp
        val f = ii.focalLength; val pp = ii.principalPoint; val sx = yuv.w.toFloat() / ii.imageDimensions[0]
        trackLastNs = ts; trackPending.incrementAndGet()
        trackExec.execute {
            try {
                val t0 = System.nanoTime()
                val (ft, fx) = orb.extract(yuv.y, yuv.w, yuv.h, f[0] * sx, f[1] * sx, pp[0] * sx, pp[1] * sx) ?: return@execute
                val r = tr.step(idx, ft, raw, fx); val ms = (System.nanoTime() - t0) / 1_000_000
                diag.track(idx, r, ms)
                if (r.moved) { movedMm = r.gapMm; movedUntilMs = System.currentTimeMillis() + 3000 }
                val x = tr.fix
                synchronized(recLines) { if (recLines.isNotEmpty()) recLines += "# track $ts $idx $r ms $ms fix %.5f %.5f %.5f %.5f".format(java.util.Locale.US, x.yaw, x.t[0], x.t[1], x.t[2]) }
            } catch (x: Throwable) { diag.error(x) } finally { trackPending.decrementAndGet() }
        }
    }

    /** 写真 idx の姿勢（ARCore のまま）に、その写真の補正を掛ける */
    private fun fixed(idx: Int, p: Pose) = track?.fixes?.get(idx)?.apply(p) ?: p

    private fun integrate(t: Tsdf, depth: FloatArray, conf: FloatArray?, dK: Intrinsics, pose: Pose,
                          yuv: YuvCopy?, imgK: Intrinsics, rec: FrameRecord, colorPose: Pose) {
        if (tsdf !== t || phase != Phase.SCANNING) return
        val t0 = System.nanoTime()
        depthK = dK; colorK = imgK
        if (yuv != null) {
            val w = yuv.w; val h = yuv.h
            val step = colorStep(w)
            val rgb = nv21ToRgb(yuv.nv21, w, h, step)
            t.integrate(depth, conf, dK, pose, rgb, imgK.scaled(w / step, h / step), colorPose)
        } else t.integrate(depth, conf, dK, pose)
        frames += rec
        diag.integrated(frames.size, (System.nanoTime() - t0) / 1_000_000)
        val now = System.currentTimeMillis()
        // 取り出しが重くなったら間引く（積み上げを止めないよう、取り出しの 6 倍は空ける）
        if (now - lastPreviewMs > max(PREVIEW_MS, diag.previewMs * 6)) {
            lastPreviewMs = now
            val t1 = System.nanoTime()
            val m = SurfaceNets.extract(t, removeSmallParts = false, minWeight = ScanParams.EXTRACT_MIN_WEIGHT)
            publishPoints(m); fitSurfaces(m, t)
            diag.previewMs = (System.nanoTime() - t1) / 1_000_000
            lastPreviewMs = System.currentTimeMillis() // 取り出しにかかった時間のあとから数える
        }
    }

    private fun publishPoints(m: Mesh) {
        val n = m.vertexCount
        val step = max(1, n / MAX_POINTS)
        val out = FloatArray(((n + step - 1) / step) * 3)
        var o = 0
        var i = 0
        while (i < n) {
            out[o++] = m.positions[i * 3]; out[o++] = m.positions[i * 3 + 1]; out[o++] = m.positions[i * 3 + 2]
            i += step
        }
        newPoints = out.copyOf(o); pointsChanged = true
        val obj = FloatList(); val fl = tableY + 3 * (tsdf?.voxel ?: 0.003f); val st = max(1, n / 3000)
        for (v in 0 until n step st) if (m.positions[v * 3 + 1] > fl) obj.add(m.positions[v * 3], m.positions[v * 3 + 1], m.positions[v * 3 + 2])
        focusPts = obj.toArray().also { ScanGuide.extent(it)?.let { e -> extent = e; recenter(e) } }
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
        // v0.91.0：プレビューの流れ（試験用）。rec_poses.txt は同じ行を mp4 の自前の track にも入れてある
        if (recFile.length() > 0) write(dir, "preview.mp4", "video/mp4") { out -> recFile.inputStream().use { it.copyTo(out) } }
        val rec = synchronized(recLines) { recLines.joinToString("\n", postfix = "\n") }
        if (rec.length > 1) write(dir, "rec_poses.txt", "text/plain") { it.write(rec.toByteArray(Charsets.UTF_8)) }
        val parts = surfText + (formShow?.forms?.let { f -> "\n# 形 ${forms.times}\n閉じた輪 ${f.curves.count { it.closed }} 曲線 ${f.curves.count { !it.closed }}\n" + (f.bodies + f.bars).joinToString("") { "$it\n" } } ?: "") + (live?.let { l -> "\n# 面 ${l.faces.size}（面積 cm2・向き・角 mm）\n" + l.faces.joinToString("\n") { f -> "face %.0f %s ".format(java.util.Locale.US, f.area * 1e4, f.n.joinToString(",") { "%.3f".format(java.util.Locale.US, it) }) + f.pts.joinToString(" / ") { p -> p.joinToString(",") { "%.0f".format(it * 1000) } } } +
            "\n# 軸 ${l.axes.size}\n" + l.axes.joinToString("\n") { "axis $it" } + "\n" + (l.bends.map { "bend $it" } + surf.spines.map { "spine $it" }).joinToString("") { "$it\n" } } ?: "")
        if (parts.isNotEmpty()) write(dir, "surfaces.txt", "text/plain") { it.write(parts.toByteArray(Charsets.UTF_8)) } // v0.96.0：撮影中に見いだした曲面
        liveJson()?.let { js -> write(dir, "live.json", "application/json") { it.write(js.toByteArray(Charsets.UTF_8)) } }
        if (t == null) return dir
        // 床の高さを y = 0 にする（v0.65.0。以前は箱の底＝床より 2 ボクセル下）
        val origin = t.origin().also { it[1] = tableY }
        if (m != null && m.triangleCount > 0) {
            val tx = textured
            write(dir, "model.glb", "model/gltf-binary") { if (tx != null) ScanExport.writeTexturedGlb(tx, origin, it, "MyFilmCamera $version") else ScanExport.writeGlb(m, origin, it, "MyFilmCamera $version") }
            write(dir, "points.ply", "application/octet-stream") { ScanExport.writePly(m, origin, it) }
        }
        val meta = ScanMeta(version, params.target, t.boxCenter, t.boxSize, t.voxel,
            depthK ?: Intrinsics(1f, 1f, 0f, 0f, 1, 1), colorK, frames.toList(), photos.sortedBy { it.index }.map { PhotoRecord(it.index, it.timeNs, fixed(it.index, it.pose), it.exposureS, it.blurPx, focusD = it.focusD) })
        write(dir, "scan.json", "application/json") { it.write(ScanExport.metaJson(meta).toByteArray(Charsets.UTF_8)) }
        // 名前の番号は scan.json の photos の file と同じ
        for ((i, f) in jpegs) if (f.exists())
            write(dir + "photos/", "%04d.jpg".format(i), "image/jpeg") { out -> f.inputStream().use { it.copyTo(out) } }
        // v0.75.0：仕上げで使った静止画と、その姿勢（ARCore、アンカー基準）。番号は photos と同じ
        val used = usedIdx.mapNotNull { stills[it] }.filter { it.s.file.exists() }
        if (used.isNotEmpty()) {
            fun arr(a: FloatArray) = a.joinToString(", ", "[", "]") { "%.6f".format(java.util.Locale.US, it) }
            val js = StringBuilder("{\n  \"stills\": [")
            used.forEachIndexed { n, st -> val x = st.s; val stp = fixed(x.index, st.pose)
                js.append(if (n == 0) "\n" else ",\n").append("    {\"file\": \"stills/%04d.jpg\", \"photo\": %d, \"timeNs\": %d, \"w\": %d, \"h\": %d, \"exposureS\": %.6f, \"iso\": %d, \"focusDiopter\": %.3f, \"R\": %s, \"t\": %s}"
                    .format(java.util.Locale.US, x.index, x.index, x.ts, x.w, x.h, x.exposureS, x.iso, x.focusDiopter, arr(stp.r), arr(stp.t)))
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
        val counts = coverCounts(); val skip = skip
        val ui = ScanUi(phase, boxSize, tracking, verdict, selector.accepted, coverage.cells.copyOf(),
            tsdf?.voxelCount ?: 0, tsdf?.full ?: false, dims, triangles, message, lost,
            if (boxBottom != null && (phase == Phase.READY || phase == Phase.SCANNING)) distM else null, fast, viewing, photos.size, diag.line(), camCell = if (phase == Phase.SCANNING) camCell else -1,
            lostThumb = if (phase == Phase.SCANNING && lostSinceNs != 0L) lastThumb else null,
            settling = phase == Phase.SCANNING && lostSinceNs == 0L && System.nanoTime() < resumeAtNs,
            coverCounts = counts, coverShort = ScanGuide.shortage(counts, skip), skipped = skip.count { it },
            trouble = phase == Phase.SCANNING && track?.trouble == true, movedMm = if (phase == Phase.SCANNING && now < movedUntilMs) movedMm else null,
            unsharp = phase == Phase.SCANNING && now < unsharpUntilMs, gap = if (phase == Phase.SCANNING) camGap else null)
        main.post { onUi(ui) }
    }

    companion object {
        const val AXIS_OUT = 0.015 // 軸の線を立体の外へ延ばす長さ [m]
        /** 箱を置くとき：手前の当たりが机よりこれだけ高ければ物、その面からこれより奥には置かない [m]（最小の箱 0.2 m で直径 18 cm まで入る） */
        const val TAP_ABOVE_M = 0.02f
        const val TAP_BEHIND_M = 0.08f
        /** v0.76.7：静止画の姿勢の補間で許す前後のコマの間（撮る間プレビューが抜ける）と、片側だけのときに許すずれ */
        const val STILL_MAX_GAP_NS = 1_500_000_000L
        const val STILL_EDGE_NS = 60_000_000L
        const val MAX_PHOTOS = 400 // 残す枚数の安全上限（升目 61 × 6 = 366 なので通常は届かない。1 枚約 0.3 MB）
        /** 向きの升目（12×5、−30° より下を 1 つ）ごとに残す写真（v0.69.0：上限で止めず、ぶれの小さい写真と入れ替える） */
        const val PHOTO_PER_CELL = 6
        const val RECENTER_SHARE = 0.08f // 距離に対する中心のずれ。0.08 ≒ 4.6°（升は 20〜30°）
        /** v0.90.0：鮮明さの判定（203355：ぼけた 8 枚が 0.35 未満、鮮明な写真は外れない） */
        const val SHARP_MIN_RATIO = 0.35f
        const val SHARP_REF_RATIO = 0.8f
        const val SHARP_MIN_PHOTOS = 5
        const val SHARP_HIST = 15
        /** AF の外れの見張り：目安との差 [D]・続く時間（数えるだけ） */
        const val FOCUS_OFF_D = 1.0f
        const val FOCUS_CONE = 0.12f // 画面の中央とみなす広がり（tan）
        /** 入れ替えるのは、新しい写真のぶれが升目で一番ぶれた写真のこれ倍未満のとき */
        const val REPLACE_RATIO = 0.8f
        /** 仕上げを行う写真の最少枚数（上限・幅は ScanFinish） */
        const val MIN_REFINE_PHOTOS = ScanFinish.MIN_PHOTOS
        /** v0.60.0：写真を増やす（v0.59.0 は 38 枚で、まわりを埋めきれなかった） */
        const val PHOTO_MOVE_M = 0.03f
        const val PHOTO_ROT_DEG = 5f
        const val MAX_POINTS = 120_000
        const val PREVIEW_MS = 800L
        /** 積み上げの色は CPU 画像を横 480 画素前後に間引いて使う（640 → 1 画素おき、1920 → 4 画素おき） */
        /** 撮影中の部品の検出の間隔の下限 [ms] */
        private const val LIVE_MS = 600L
        /** 面の途中の記録：写真この枚数ごと、最大この回数 */
        private const val HIST_STEP = 8
        private const val HIST_MAX = 30
        /** 位置が怪しい間に確かめる間隔 [ms] */
        private const val TRACK_MS = 400L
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
