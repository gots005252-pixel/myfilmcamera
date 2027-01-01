package com.myfilmcamera.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.media.MediaActionSound
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.util.Range
import android.util.Size
import android.view.OrientationEventListener
import android.view.Surface
import androidx.exifinterface.media.ExifInterface
import com.myfilmcamera.process.NoiseReduction
import com.myfilmcamera.process.YuvToneProcessor
import com.myfilmcamera.save.PhotoSaver
import com.myfilmcamera.save.ShotMeta
import com.myfilmcamera.tone.ToneCurve
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt

/** 保存結果。向きの確認用に、検出した端末の向きと回転角も返す。timing は各段階の時間（表示・調査用） */
data class SaveResult(val uri: Uri, val portrait: Boolean, val deviceOrientation: Int, val rotation: Int, val timing: String = "")

/**
 * 撮った直後の1枚。カメラはもうプレビューに戻っていて、次の撮影ができる。
 * 現像（ノイズリダクション・トーン・保存）は develop() で、裏で行う
 */
class Shot(val captureTiming: String, private val job: suspend () -> SaveResult) {
    suspend fun develop(): SaveResult = job()
}

/** プレビュー中に画面へ出す撮影情報 */
data class LiveInfo(
    val exposureTimeNs: Long? = null,
    val iso: Int? = null,
    val afLocked: Boolean = false,
    val aeLocked: Boolean = false,
    /** タッチAFの位置（プレビュー上の 0〜1）。null = 中央・コンティニュアス */
    val afPoint: Pair<Float, Float>? = null,
    /** そのコマに実際にかかっていたズーム倍率（要求してから数コマ遅れて反映される） */
    val zoomRatio: Float? = null,
    /** そのコマを撮っている物理カメラ（広角・超広角の切り替え）。単一のカメラなら null */
    val physicalId: String? = null,
    /** 見つけた顔（映像全体に対する 0〜1）。ないときは空 */
    val faces: List<FaceBox> = emptyList(),
    /** 露出とピントを合わせている顔 */
    val mainFace: FaceBox? = null,
    /** 電子手ぶれ補正が実際に働いているか（頼んでも、サイズやコマ数によって本体が切ることがある） */
    val eisActive: Boolean = false,
)

/**
 * Camera2の制御。背面カメラ1台、プレビュー（SurfaceTexture）＋YUV最大サイズの2出力。
 *
 * 露出の決め方：
 *  - P・ISOオート：ISPのAE（露出補正はヘッドルーム分を引いて渡す）に、測光から決めるゆっくりした補正を足す
 *  - Tv：ISPのAEを止め、アプリ側の測光値（onMeter）で ISO を決める（固定した ISO は上限）
 *  - P・ISO固定：同じくシャッター速度を決める
 * どのモードでも、ISPの出力は「素の明るさが −ヘッドルーム」付近を狙い、アプリ側でヘッドルーム分のゲインを戻す。
 */
class CameraController(private val context: Context) {

    private val manager = context.getSystemService(CameraManager::class.java)
    private val thread = HandlerThread("camera").apply { start() }
    private val handler = Handler(thread.looper)
    private val executor = Executor { handler.post(it) }
    private val sound = MediaActionSound().apply {
        load(MediaActionSound.SHUTTER_CLICK)
        load(MediaActionSound.START_VIDEO_RECORDING)
        load(MediaActionSound.STOP_VIDEO_RECORDING)
    }

    val cameraId: String
    val characteristics: CameraCharacteristics
    val isp: IspConfig
    val sensorOrientation: Int
    /** いま使っているプレビュー・撮影のサイズ（設定によって open のたびに選び直す） */
    var previewSize: Size
        private set
    var captureSize: Size
        private set
    private val photoPreviewSize: Size
    /** 電子手ぶれ補正（動画）で使う 16:9 のプレビュー。補正は 1080p 以下で効く */
    private val eisPreviewSize: Size?
    /** 4K の動画で使うプレビュー（3840×2160）。端末が出していなければ null */
    private val uhdPreviewSize: Size?
    private val standardCaptureSize: Size
    /** 標準より大きい静止画のサイズ（高画素出力。端末が出していれば） */
    val highResCaptureSize: Size?
    /** 光学手ぶれ補正（レンズ）があるか */
    val hasOis: Boolean
    /** 電子手ぶれ補正（プレビューの流れに効く PREVIEW_STABILIZATION）が使えるか */
    val supportsEis: Boolean
    /** センサーと記録サイズの情報（MENUに出す） */
    val sensorInfo: List<Pair<String, String>>
    val supportsManual: Boolean
    val isoRange: Range<Int>
    val exposureRange: Range<Long>
    val shutterChoices: List<Long>
    val isoChoices: List<Int>
    private val activeArray: Rect
    private val awbModes: IntArray
    private val afModes: IntArray
    private val maxAfRegions: Int
    private val fpsRanges: Array<Range<Int>>
    /** ズーム倍率の範囲（広角側が 1 未満のこともある） */
    val zoomRange: Range<Float>

    /** ズーム倍率。変えるとプレビューの要求に反映する */
    @Volatile var zoomRatio: Float = 1f
        set(value) {
            val v = value.coerceIn(zoomRange.lower, zoomRange.upper)
            if (v == field) return
            field = v
            handler.post { updateRepeating() }
        }
    /** サイズごとの、いちばん短いコマの間隔 [ns]（0 = 不明） */
    private val minFrameNs: (Size) -> Long
    /** 動画で選べるフレームレート（AEの目標範囲として固定できるもの） */
    val videoFpsChoices: List<Int>
    /** 顔検出の方式（端末の機能）。FULL は目の位置も出る。OFF = 使えない */
    private val faceMode: Int
    val supportsFace: Boolean get() = faceMode != CameraMetadata.STATISTICS_FACE_DETECT_MODE_OFF
    private val faceTracker = FaceTracker()
    /** AF の範囲に使っている顔（センサーの座標） */
    @Volatile private var afFace: FaceBox? = null
    /** 画面の回転角 [度]（顔の位置を画面の座標に直すのに使う） */
    @Volatile var displayDeg: Int = 90
    /** 4K・60p で開いている（静止画の出力は付けない） */
    private var openedHeavy = false

    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var previewSurface: Surface? = null
    private var reader: ImageReader? = null
    private val images = Channel<Image>(capacity = 2)
    private val captureMutex = Mutex()

    @Volatile private var lastResult: TotalCaptureResult? = null

    // ------------------------------------------------------------ 周辺減光の補正の倍率（偽色の対策）
    private val supportsShadingMap: Boolean by lazy {
        CameraMetadata.STATISTICS_LENS_SHADING_MAP_MODE_ON in
            (characteristics.get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_LENS_SHADING_MAP_MODES) ?: IntArray(0))
    }
    /** 超広角の物理カメラ（焦点距離がいちばん短い）。全面が写る倍率がズームの下限になる */
    private val ultraWideId: String? by lazy {
        val ids = runCatching { characteristics.physicalCameraIds }.getOrNull().orEmpty()
        if (ids.size < 2) null else ids.minByOrNull { id ->
            charsOf(id)?.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: Float.MAX_VALUE
        }
    }
    /** 本体が場所ごとに掛けている倍率（約1秒ごとに更新）。null = 取れない */
    @Volatile var shadingMap: com.myfilmcamera.process.ShadingMap? = null
        private set
    private var shadingFrame = 0

    private fun updateShading(result: CaptureResult) {
        if (!supportsShadingMap || shadingFrame++ % 30 != 0) return
        val m = runCatching { result.get(CaptureResult.STATISTICS_LENS_SHADING_CORRECTION_MAP) }.getOrNull() ?: return
        val cols = m.columnCount
        val rows = m.rowCount
        if (cols < 2 || rows < 2) return
        val g = FloatArray(cols * rows * 3)
        for (r in 0 until rows) for (c in 0 until cols) {
            val i = (r * cols + c) * 3
            g[i] = m.getGainFactor(android.hardware.camera2.params.RggbChannelVector.RED, c, r)
            g[i + 1] = (m.getGainFactor(android.hardware.camera2.params.RggbChannelVector.GREEN_EVEN, c, r) +
                m.getGainFactor(android.hardware.camera2.params.RggbChannelVector.GREEN_ODD, c, r)) / 2f
            g[i + 2] = m.getGainFactor(android.hardware.camera2.params.RggbChannelVector.BLUE, c, r)
        }
        val cam = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)
        val z = result.get(CaptureResult.CONTROL_ZOOM_RATIO) ?: zoomRatio
        val base = if (cam != null && cam == ultraWideId) zoomRange.lower else 1f
        shadingMap = com.myfilmcamera.process.ShadingMap(cols, rows, g, (z / base).coerceAtLeast(1f))
    }

    /** 写真に書く、歪みの扱い（本体の補正が入っていたか） */
    private fun lensLabel(result: CaptureResult): String {
        val mode = result.get(CaptureResult.DISTORTION_CORRECTION_MODE)
        return if (mode == null || mode == CameraMetadata.DISTORTION_CORRECTION_MODE_OFF) "off" else "isp"
    }
    private val _live = MutableStateFlow(LiveInfo())
    val live: StateFlow<LiveInfo> = _live

    /** 撮影設定。変えるとプレビューの要求に反映する */
    @Volatile var settings: CameraSettings = CameraSettings()
        set(value) {
            val before = field
            field = value
            if (!value.facePriority) handler.post { faceTracker.reset(); afFace = null }
            // 本体の自動露出からアプリの露出に切り替えたとき：いま本体が使っている露出から始める（明るさが跳ばない）
            if (!before.manualSensor && value.manualSensor) _live.value.let { l ->
                val t = l.exposureTimeNs; val iso = l.iso
                if (t != null && iso != null && t > 0 && iso > 0) { autoExposureNs = t; autoIso = iso }
            }
            // AUTO に入ったとき：いまセンサーが使っている露出量（Tv・P のどちらから来ても）を、プログラム線図に振り分け直す
            if (value.mode == ExposureMode.AUTO && before.mode != ExposureMode.AUTO) {
                val l = _live.value
                val e = if (l.exposureTimeNs != null && l.iso != null) l.exposureTimeNs.toDouble() * l.iso else autoExposureNs.toDouble() * autoIso
                handler.post { val r = programLine(e, value); autoExposureNs = r.first; autoIso = r.second }
            }
            // 録画の始め・終わりで、使えるシャッター速度の上限（1 コマの長さ）が変わる。切り詰められる分を ISO に移す
            // （以前は測光が追いつくまで、暗い所の録画の頭が最大 2 EV 暗くなり、1 秒あまりかけて戻っていた）
            if (value.manualSensor && before.manualSensor && value.mode == before.mode && (before.video != value.video || before.videoFps != value.videoFps)) {
                handler.post {
                    if (value.mode == ExposureMode.AUTO) {
                        val r = programLine(autoExposureNs.toDouble() * autoIso, value); autoExposureNs = r.first; autoIso = r.second
                    } else if (value.mode == ExposureMode.TV) {
                        fun real(s: CameraSettings) = if (s.video) minOf(s.shutterNs, s.frameNs) else s.shutterNs
                        autoIso = (autoIso.toDouble() * real(before) / real(value)).roundToInt().coerceIn(isoRange.lower, isoCap(value))
                    }
                }
            }
            handler.post { updateRepeating() }
        }

    /** アプリ側AEが決めている現在の露出（マニュアル系のモードで使う） */
    @Volatile private var autoExposureNs: Long = 1_000_000_000L / 60
    @Volatile private var autoIso: Int = 200
    /** 露出が端に張り付いて合わせきれない分 [EV]。レンダラーがゲインで補う（+ で明るく） */
    @Volatile var residualEv: Float = 0f
        private set
    /**
     * 物理カメラ（null = 論理カメラ）の特性。プレビュー中に何度も引くので覚えておく
     * （getCameraCharacteristics は毎回システムに問い合わせる）
     */
    private val physicalChars = java.util.concurrent.ConcurrentHashMap<String, CameraCharacteristics>()

    private fun charsOf(physicalId: String?): CameraCharacteristics? =
        if (physicalId == null) characteristics
        else physicalChars[physicalId] ?: runCatching { manager.getCameraCharacteristics(physicalId) }.getOrNull()?.also { physicalChars[physicalId] = it }

    /** 焦点距離 [mm]。分からなければ 0 */
    private fun focalMm(physicalId: String?): Float =
        charsOf(physicalId)?.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: 0f

    /** いま映しているカメラの焦点距離 [m]（ブリージングの見積もり用）。分からなければ 0 */
    fun focalLengthM(physicalId: String?): Float = focalMm(physicalId) / 1000f

    /** 静止画の適正値（Sharpen.key ごと） */
    @Volatile var sharpBase: Map<String, Float> = emptyMap()
    /** シャープネスの校正中：静止画はシャープネスを切り、中央の斜めの境目から適正値を測って onStillCalib に返す */
    @Volatile var sharpCalib: Boolean = false
    @Volatile var onStillCalib: ((key: String, gain: Float?, info: String) -> Unit)? = null

    /** ISPのAEのずれを打ち消すための露出補正 [EV]（P・ISOオートのとき、測光から少しずつ決める） */
    @Volatile private var aeBiasEv = 0f

    @Volatile private var aeLocked = false
    /** AEロックボタン（✱）による固定。撮影しても解除しない */
    @Volatile private var aeLockUser = false
    @Volatile private var afHeld = false
    @Volatile private var afRegion: MeteringRectangle? = null
    @Volatile private var afPointView: Pair<Float, Float>? = null

    init {
        cameraId = manager.cameraIdList.first {
            manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) ==
                CameraMetadata.LENS_FACING_BACK
        }
        characteristics = manager.getCameraCharacteristics(cameraId)
        isp = IspConfig.from(characteristics)
        sensorOrientation = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!
        val previewSizes = map.getOutputSizes(SurfaceTexture::class.java)
        photoPreviewSize = previewSizes
            .filter { is4by3(it) && it.width <= 1920 && it.height <= 1440 }
            .maxByOrNull { it.width * it.height } ?: Size(1440, 1080)
        eisPreviewSize = previewSizes
            .filter { is16by9(it) && it.width <= 1920 && it.height <= 1080 }
            .maxByOrNull { it.width * it.height }
        uhdPreviewSize = previewSizes.firstOrNull { it.width == 3840 && it.height == 2160 }
        standardCaptureSize = map.getOutputSizes(ImageFormat.YUV_420_888)
            .filter { is4by3(it) }
            .maxByOrNull { it.width * it.height }
            ?: map.getOutputSizes(ImageFormat.YUV_420_888).maxBy { it.width * it.height }
        // 高画素出力：連写の速さは保証されないが、普通のセッションで使える大きいサイズ
        highResCaptureSize = (map.getHighResolutionOutputSizes(ImageFormat.YUV_420_888) ?: emptyArray())
            .filter { is4by3(it) && it.width * it.height > standardCaptureSize.width * standardCaptureSize.height }
            .maxByOrNull { it.width * it.height }
        previewSize = photoPreviewSize
        captureSize = standardCaptureSize

        val ois = characteristics.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION) ?: IntArray(0)
        hasOis = CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON in ois
        val vs = characteristics.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES) ?: IntArray(0)
        supportsEis = CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION in vs && eisPreviewSize != null

        val caps = characteristics.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
        supportsManual = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in caps
        isoRange = characteristics.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE) ?: Range(100, 3200)
        exposureRange = characteristics.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
            ?: Range(100_000L, 1_000_000_000L)
        shutterChoices = CameraSettings.shutterChoices(exposureRange.lower, exposureRange.upper)
        isoChoices = CameraSettings.isoChoices(isoRange.lower, isoRange.upper)
        activeArray = characteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            ?: Rect(0, 0, captureSize.width, captureSize.height)
        awbModes = characteristics.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES) ?: IntArray(0)
        afModes = characteristics.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: IntArray(0)
        maxAfRegions = characteristics.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0
        fpsRanges = characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES) ?: emptyArray()
        zoomRange = characteristics.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
            ?: Range(1f, characteristics.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f)
        minFrameNs = { s -> runCatching { map.getOutputMinFrameDuration(SurfaceTexture::class.java, s) }.getOrDefault(0L) }
        videoFpsChoices = listOf(24, 30, 60).filter { f -> fpsRanges.any { it.upper == f } && (f <= 30 || fits(eisPreviewSize, f)) }.ifEmpty { listOf(30) }
        val fm = characteristics.get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES) ?: IntArray(0)
        faceMode = when {
            CameraMetadata.STATISTICS_FACE_DETECT_MODE_FULL in fm -> CameraMetadata.STATISTICS_FACE_DETECT_MODE_FULL
            CameraMetadata.STATISTICS_FACE_DETECT_MODE_SIMPLE in fm -> CameraMetadata.STATISTICS_FACE_DETECT_MODE_SIMPLE
            else -> CameraMetadata.STATISTICS_FACE_DETECT_MODE_OFF
        }

        fun mp(sz: Size) = String.format(java.util.Locale.US, "%d×%d・%.1fMP", sz.width, sz.height, sz.width * sz.height / 1e6)
        val pixelArray = characteristics.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
        val maxRes = characteristics.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE_MAXIMUM_RESOLUTION)
        val ultra = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_ULTRA_HIGH_RESOLUTION_SENSOR in caps
        sensorInfo = listOf(
            "センサー" to (pixelArray?.let { mp(it) } ?: "-"),
            "センサー（最大）" to (if (ultra && maxRes != null) mp(maxRes) + "（別モード）" else if (maxRes != null) mp(maxRes) + "（値のみ・切替不可）" else "公開なし"),
            "写真の記録（全面）" to mp(standardCaptureSize),
            "高画素出力" to (highResCaptureSize?.let { mp(it) } ?: "なし"),
            "光学手ぶれ補正" to (if (hasOis) "あり・常にオン" else "なし"),
            "電子手ぶれ補正" to (if (supportsEis) "動画のみ・画角が少し狭まる" else "なし"),
            "顔検出" to when (faceMode) {
                CameraMetadata.STATISTICS_FACE_DETECT_MODE_FULL -> "顔と瞳"
                CameraMetadata.STATISTICS_FACE_DETECT_MODE_SIMPLE -> "顔だけ"
                else -> "なし"
            },
            "4K 動画" to listOf(24, 30, 60).filter { supports4k(it) }.joinToString("・") { "${it}p" }.ifEmpty { "なし" },
        ) + physicalSensorInfo() + capabilityInfo(caps)
    }

    /**
     * 物理カメラ（標準・超広角）ごとのセンサーの情報。アプリに見えるのは論理カメラ（2台をまとめたもの）なので、
     * 全画素（ビニングしない最大の解像度）を公開しているかは物理カメラの側も調べる
     */
    private fun physicalSensorInfo(): List<Pair<String, String>> {
        val ids = runCatching { characteristics.physicalCameraIds }.getOrNull().orEmpty()
        return ids.sorted().mapNotNull { id ->
            val ch = charsOf(id) ?: return@mapNotNull null
            fun mp(sz: Size) = String.format(java.util.Locale.US, "%.1fMP", sz.width * sz.height / 1e6)
            val focal = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
            val px = ch.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
            val max = ch.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE_MAXIMUM_RESOLUTION)
            val caps = ch.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
            val ultra = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_ULTRA_HIGH_RESOLUTION_SENSOR in caps
            val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            fun sizes(a: Array<Size>?): List<Size> = a?.toList() ?: emptyList()
            fun largest(l: List<Size>): Size? = l.maxByOrNull { it.width.toLong() * it.height }
            val big = largest(sizes(map?.getHighResolutionOutputSizes(ImageFormat.YUV_420_888)) +
                sizes(map?.getHighResolutionOutputSizes(ImageFormat.JPEG)))
            val maxMap = runCatching { ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION) }.getOrNull()
            val maxOut = if (maxMap == null) null else largest(sizes(runCatching { maxMap.getOutputSizes(ImageFormat.YUV_420_888) }.getOrNull()) +
                sizes(runCatching { maxMap.getOutputSizes(ImageFormat.RAW_SENSOR) }.getOrNull()))
            val sensor = ch.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
            val text = buildString {
                focal?.let { append(String.format(java.util.Locale.US, "%.2fmm ", it)) }
                sensor?.let { append(String.format(java.util.Locale.US, "%.1f×%.1fmm ", it.width, it.height)) }
                append("通常 ").append(px?.let { mp(it) } ?: "-")
                append("・全画素 ").append(when {
                    max != null && ultra -> mp(max) + "（使える）"
                    max != null -> mp(max) + "（値のみ・切替不可）"
                    else -> "公開なし"
                })
                maxOut?.let { append("・全画素の出力 ").append(mp(it)) }
                big?.let { append("・高画素出力 ").append(mp(it)) }
            }
            "センサー（カメラ$id）" to text
        }
    }

    /** 露出を変えた連写合成（HDR）や10bit・RAWに使える機能があるか（実機での確認用） */
    private fun capabilityInfo(caps: IntArray): List<Pair<String, String>> {
        fun yn(b: Boolean) = if (b) "あり" else "なし"
        val level = when (characteristics.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)) {
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> "EXTERNAL"
            else -> "LEGACY"
        }
        val tenBit = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_DYNAMIC_RANGE_TEN_BIT in caps
        val profiles = runCatching {
            characteristics.get(CameraCharacteristics.REQUEST_AVAILABLE_DYNAMIC_RANGE_PROFILES)?.supportedProfiles
        }.getOrNull().orEmpty()
        val hlg = android.hardware.camera2.params.DynamicRangeProfiles.HLG10 in profiles
        val ext = runCatching { manager.getCameraExtensionCharacteristics(cameraId).supportedExtensions }.getOrNull().orEmpty()
        val extNames = ext.mapNotNull {
            when (it) {
                android.hardware.camera2.CameraExtensionCharacteristics.EXTENSION_HDR -> "HDR"
                android.hardware.camera2.CameraExtensionCharacteristics.EXTENSION_NIGHT -> "夜景"
                android.hardware.camera2.CameraExtensionCharacteristics.EXTENSION_BOKEH -> "ボケ"
                android.hardware.camera2.CameraExtensionCharacteristics.EXTENSION_AUTOMATIC -> "自動"
                android.hardware.camera2.CameraExtensionCharacteristics.EXTENSION_FACE_RETOUCH -> "美肌"
                else -> null
            }
        }
        val fps60 = fpsRanges.any { it.upper >= 60 }
        return listOf(
            "ハードウェア" to level,
            "露出の手動切替（連写合成）" to yn(supportsManual),
            "高速連写" to yn(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BURST_CAPTURE in caps),
            "60fps" to yn(fps60),
            "RAW" to yn(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW in caps),
            "10bit出力" to (if (tenBit) (if (hlg) "あり（HLG10）" else "あり") else "なし"),
            "端末の拡張機能" to (extNames.joinToString("・").ifEmpty { "なし" }),
        )
    }

    /** 設定に合うプレビュー・撮影のサイズ */
    private fun sizesFor(s: CameraSettings): Pair<Size, Size> {
        val preview = when {
            s.video && s.video4k && supports4k(s.videoFps) -> uhdPreviewSize!!
            s.video && s.videoFps > 30 && eisPreviewSize != null -> eisPreviewSize
            s.video && s.eis && supportsEis -> eisPreviewSize!!
            else -> photoPreviewSize
        }
        val capture = if (!s.video && s.highRes && highResCaptureSize != null) highResCaptureSize else standardCaptureSize
        return preview to capture
    }

    /** そのサイズをそのコマ数で流せるか */
    private fun fits(size: Size?, fps: Int): Boolean = size != null && minFrameNs(size) <= 1_000_000_000L / fps + 100_000L

    fun supports4k(fps: Int): Boolean = fits(uhdPreviewSize, fps) && fpsRanges.any { it.upper == fps }

    /** 録画の大きさ */
    fun videoSize(s: CameraSettings): Size = if (s.video4k && supports4k(s.videoFps)) uhdPreviewSize!! else Size(1920, 1080)

    /**
     * 画素数×コマ数が、これまで動いている量（1920×1440・30p）を超える録画か。アプリのノイズ処理・シャープネスは
     * 映像と同じ大きさの浮動小数の画像を何枚も使い、4K では時間も記憶も足りないので、本体の処理に任せる
     */
    fun heavyVideo(s: CameraSettings): Boolean = s.video && (videoSize(s).width > 1920 || s.videoFps > 30)

    /** 設定を変えたらカメラを開き直す必要があるか（サイズ・出力の数が変わるとき） */
    fun needsReopen(s: CameraSettings): Boolean =
        session != null && (sizesFor(s) != (previewSize to captureSize) || heavyVideo(s) != openedHeavy)

    /** 動画のフレームレート f に合うAEの目標範囲（下限が高いほどコマ落ちしにくい） */
    private fun videoFpsRange(f: Int): Range<Int>? = fpsRanges.filter { it.upper == f }.maxByOrNull { it.lower }

    fun playRecordSound(start: Boolean) {
        sound.play(if (start) MediaActionSound.START_VIDEO_RECORDING else MediaActionSound.STOP_VIDEO_RECORDING)
    }

    // ---------------------------------------------------------------- 開閉

    @SuppressLint("MissingPermission")
    suspend fun open(st: SurfaceTexture) {
        close()
        val set = settings
        val (ps, cs) = sizesFor(set)
        openedHeavy = heavyVideo(set)
        previewSize = ps
        captureSize = cs
        st.setDefaultBufferSize(previewSize.width, previewSize.height)
        val surface = Surface(st)
        previewSurface = surface

        // 4K・60p は映像の出力だけにする（全画素の静止画の出力と一緒に流せる保証がない。録画中は写真を撮らない）
        val r = if (openedHeavy) null else ImageReader.newInstance(captureSize.width, captureSize.height, ImageFormat.YUV_420_888, 2)
        r?.setOnImageAvailableListener({ ir ->
            val img = ir.acquireNextImage() ?: return@setOnImageAvailableListener
            if (!images.trySend(img).isSuccess) img.close()
        }, handler)
        reader = r

        val dev = suspendCancellableCoroutine<CameraDevice> { cont ->
            manager.openCamera(cameraId, executor, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) { if (cont.isActive) cont.resume(camera) else camera.close() }
                override fun onDisconnected(camera: CameraDevice) { camera.close() }
                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    if (cont.isActive) cont.resumeWithException(IllegalStateException("カメラを開けません（エラー $error）"))
                }
            })
        }
        device = dev

        session = suspendCancellableCoroutine<CameraCaptureSession> { cont ->
            val outputs = listOfNotNull(surface, r?.surface).map { OutputConfiguration(it) }
            val config = SessionConfiguration(SessionConfiguration.SESSION_REGULAR, outputs, executor,
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) { if (cont.isActive) cont.resume(s) }
                    override fun onConfigureFailed(s: CameraCaptureSession) {
                        if (cont.isActive) cont.resumeWithException(IllegalStateException("セッションの構成に失敗"))
                    }
                })
            // 動画：手ぶれ補正とコマ数を始めから伝える（後から変えると、本体が流れを作り直して頭のコマが抜けることがある）
            if (set.video) runCatching { config.sessionParameters = dev.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply { applyCommon(this) }.build() }
            dev.createCaptureSession(config)
        }
        updateRepeating()
    }

    fun close() {
        runCatching { session?.close() }
        runCatching { device?.close() }
        runCatching { reader?.close() }
        previewSurface?.release()
        session = null; device = null; reader = null; previewSurface = null
        aeLocked = false; afHeld = false
        handler.post { faceTracker.reset(); afFace = null }
        while (true) { images.tryReceive().getOrNull()?.close() ?: break }
    }

    fun release() {
        close()
        sound.release()
        thread.quitSafely()
    }

    // ---------------------------------------------------------------- 露出

    /** 自動で動かす ISO の上限（AUTO・Tv で ISO を固定したときはその値） */
    private fun isoCap(s: CameraSettings): Int =
        if (s.mode != ExposureMode.P && s.iso != null) s.iso.coerceIn(isoRange.lower, isoRange.upper) else isoRange.upper

    /** 自動で決めるシャッター速度の上限（写真は手ぶれの限界、動画は 1 コマ） */
    private fun maxAutoShutterNs(s: CameraSettings): Long =
        minOf(exposureRange.upper, MAX_AUTO_SHUTTER_NS, if (s.video) s.frameNs else Long.MAX_VALUE)

    /**
     * AUTO のプログラム線図：露出量 E（露出時間 [ns] × ISO）を、ISO とシャッター速度に振り分ける。戻り値の 3 つ目は
     * 合わせきれずに端に張り付いたか（−1 = 明るすぎ、+1 = 暗すぎ、0 = 合っている）。
     *  1. 明るい所：ISO は最低のまま、シャッター速度を速くする（ノイズが一番少ない）
     *  2. 暗くなると、ぶれない速さ tSafe から、ISO（〜AUTO_ISO_SOFT）とシャッター速度（〜tSafe の 2 倍）を
     *     同じ割合（段数の比）で一緒に動かす。どちらか一方だけを使い切らない
     *  3. まだ足りなければ ISO を上限まで
     *  4. 最後にシャッター速度を上限（写真 1/8 秒・動画 1 コマ）まで
     * tSafe は、写真 1/60 秒をズームの倍率で速くしたもの（望遠ほどぶれやすい）、動画は 1/(2×コマ数)（180° シャッター。
     * 動きが自然に流れる）
     */
    private fun programLine(e: Double, s: CameraSettings): Triple<Long, Int, Int> {
        val isoMin = isoRange.lower.toDouble()
        val isoMax = isoCap(s).toDouble().coerceAtLeast(isoMin)
        val isoSoft = AUTO_ISO_SOFT.toDouble().coerceIn(isoMin, isoMax)
        val tMin = exposureRange.lower.toDouble()
        val tMax = maxAutoShutterNs(s).toDouble().coerceAtLeast(tMin)
        val tSafe = (if (s.video) 1e9 / (2.0 * s.videoFps) else 1e9 / (AUTO_HAND_HZ * zoomRatio.coerceAtLeast(1f))).coerceIn(tMin, tMax)
        val tBal = (tSafe * 2).coerceAtMost(tMax)
        fun out(t: Double, iso: Double, lim: Int) = Triple(t.toLong(), iso.roundToInt(), lim)
        // 1. ISO 最低
        if (e <= isoMin * tSafe) {
            val t = e / isoMin
            return if (t < tMin) out(tMin, isoMin, -1) else out(t, isoMin, 0)
        }
        // 2. ISO とシャッター速度を一緒に
        val a = log2(isoSoft / isoMin); val b = log2(tBal / tSafe)
        val x = log2(e / (isoMin * tSafe))
        if (x <= a + b && a + b > 0) {
            return out(tSafe * 2.0.pow(x * b / (a + b)), isoMin * 2.0.pow(x * a / (a + b)), 0)
        }
        // 3. ISO を上限まで
        if (e <= isoMax * tBal) return out(tBal, e / tBal, 0)
        // 4. シャッター速度を上限まで
        val t = e / isoMax
        return if (t > tMax) out(tMax, isoMax, 1) else out(t, isoMax, 0)
    }

    /** 現在のモードでセンサーに渡す露出時間とISO。null = ISPのAEに任せる */
    private fun manualExposure(s: CameraSettings): Pair<Long, Int>? {
        if (!s.manualSensor || !supportsManual) return null
        var t = when (s.mode) {
            ExposureMode.TV -> s.shutterNs
            ExposureMode.P, ExposureMode.AUTO -> autoExposureNs
        }
        // 動画：1コマより長い露出はできない
        if (s.video) t = minOf(t, s.frameNs)
        // AUTO・Tv：ISO は自動（固定した値は上限）。P：固定した ISO はそのまま
        val iso = if (s.mode != ExposureMode.P) autoIso.coerceAtMost(isoCap(s)) else s.iso ?: autoIso
        return t.coerceIn(exposureRange.lower, exposureRange.upper) to iso.coerceIn(isoRange.lower, isoRange.upper)
    }

    /** プレビューの撮影結果ごと（コマの時刻・露出時間・ISO・本体のデジタルゲイン・ピント位置）。露出の段を描画で打ち消すのに使う */
    @Volatile var onSensorResult: ((Long, Long, Int, Int, Float) -> Unit)? = null

    /**
     * レンダラーの測光結果（素の輝度の対数平均 [EV]、明るい側の色成分 [EV]）。GLスレッドから呼ばれる。
     * P・ISOオートは ISP の AE への補正を、それ以外は固定されていない方（ISO か シャッター速度）を動かす。
     */
    fun onMeter(meanRawEv: Float, hiRawEv: Float = Float.NaN) {
        handler.post {
            val s = settings
            if (aeLocked || aeLockUser) return@post
            val err = exposureError(s.userEv - HEADROOM_EV, meanRawEv, hiRawEv)
            if (!s.manualSensor) {
                residualEv = 0f
                // P・ISOオート（ISPのAE）：AEが暗め・明るめに決めた分を露出補正で戻し、
                // アプリ側のゲインがヘッドルーム分（1EV）だけになるようにする。
                // 8bitのデータを後から大きく持ち上げると、なだらかな明暗に段（バンディング）が出るため
                if (abs(err) < AE_DEADBAND_EV) return@post
                // 暗くする向き（白飛びを防ぐ）は速く、明るくする向きはゆっくり
                val k = if (err < 0f) AE_FEEDBACK_DOWN else AE_FEEDBACK
                // ISPの補正範囲の外へは積み上げない（端で張り付いたまま、戻るのが遅れるのを防ぐ）
                val r = isp.aeCompRangeEv
                val base = s.userEv - HEADROOM_EV
                val next = (aeBiasEv + err * k).coerceIn(-3f, 2f).coerceIn(r.start - base, r.endInclusive - base)
                val before = isp.aeCompSteps(s.userEv + aeBiasEv, HEADROOM_EV)
                aeBiasEv = next
                if (isp.aeCompSteps(s.userEv + next, HEADROOM_EV) != before) updateRepeating()
                return@post
            }
            if (!supportsManual) return@post
            if (s.mode == ExposureMode.AUTO) {
                // AUTO：露出量を動かし、プログラム線図で ISO とシャッター速度に振り分ける
                val delta = err.coerceIn(-2f, 2f)
                val e0 = autoExposureNs.toDouble() * autoIso
                val factor = 2.0.pow((delta * 0.5f).coerceIn(-MAX_STEP_DOWN_EV, MAX_STEP_UP_EV).toDouble())
                val (t, iso, lim) = programLine(if (abs(delta) < 0.1f) e0 else e0 * factor, s)
                val atLimit = (lim < 0 && err < 0f) || (lim > 0 && err > 0f)
                residualEv = if (atLimit) residualEv + (err.coerceIn(RESIDUAL_MIN_EV, RESIDUAL_MAX_EV) - residualEv) * 0.4f
                    else residualEv * 0.7f
                // ズームで tSafe が変わったときも振り分け直す。丸めの揺れ（1% 未満）では送り直さない
                if (abs(t - autoExposureNs) > autoExposureNs / 100 || abs(iso - autoIso) > autoIso / 100) {
                    autoExposureNs = t; autoIso = iso; updateRepeating()
                }
                return@post
            }
            val shutterFixed = s.mode != ExposureMode.P
            // Tv では ISO を固定しても自動で動かす（固定した値は上限）。キヤノン機の Tv は絞りで合わせるが、スマホには絞りがない
            val isoFixed = s.mode == ExposureMode.P && s.iso != null
            val cap = isoCap(s)
            if (shutterFixed && isoFixed) { residualEv = 0f; return@post }

            // 動かせる側（シャッター速度か ISO）が端に張り付いて、それ以上合わせられない分は、
            // アプリのゲインで補う（露出補正が効かない・明るさが追従しないのを防ぐ）
            val maxT = maxAutoShutterNs(s)
            val atLimit = if (isoFixed) {
                (err < 0f && autoExposureNs <= exposureRange.lower) || (err > 0f && autoExposureNs >= maxT)
            } else {
                (err < 0f && autoIso <= isoRange.lower) || (err > 0f && autoIso >= cap)
            }
            residualEv = if (atLimit) residualEv + (err.coerceIn(RESIDUAL_MIN_EV, RESIDUAL_MAX_EV) - residualEv) * 0.4f
                else residualEv * 0.7f

            val delta = err.coerceIn(-2f, 2f)
            if (abs(delta) < 0.1f) return@post
            // 1回に動かすのは明るくは最大 1/4 EV・暗くは 1/2 EV（段は描画側で打ち消してなめらかにするが、大きな段は打ち消しきれないコマが出る）
            val factor = 2.0.pow((delta * 0.5f).coerceIn(-MAX_STEP_DOWN_EV, MAX_STEP_UP_EV).toDouble())

            val t0 = if (shutterFixed) s.shutterNs else autoExposureNs
            val iso0 = if (isoFixed) s.iso!! else autoIso
            val e = t0.toDouble() * iso0 * factor
            if (!isoFixed) {
                autoIso = (e / t0).roundToInt().coerceIn(isoRange.lower, cap)
            } else {
                autoExposureNs = (e / iso0).toLong().coerceIn(exposureRange.lower, maxT)
            }
            updateRepeating()
        }
    }

    /**
     * 露出をどれだけ動かすか [EV]（＋で明るく）。
     * 平均を target に合わせるのが基本だが、評価測光では明るい部分（上位2%の色成分）が
     * ISPで飽和しない位置（HI_LIMIT_EV）を超えないよう明るさを抑える。
     * 黒い服などが画面を占めて平均が下がっても、明るい部分が白飛びしないようにするため。
     * 抑えるのは平均が target から MAX_PROTECT_EV 暗くなるまで（窓の光などで全体が暗くなりすぎないように）。
     */
    private fun exposureError(target: Float, mean: Float, hi: Float): Float {
        val byMean = target - mean
        if (hi.isNaN()) return byMean
        val byHighlight = HI_LIMIT_EV - hi
        return maxOf(minOf(byMean, byHighlight), byMean - MAX_PROTECT_EV)
    }

    /** ISP のノイズリダクションを使っているか（直近の撮影結果の ISO から、ヒステリシス付きで決める） */
    @Volatile private var ispNrOn = false
    /** ISP のノイズリダクションを使っているか（表示・記録用） */
    val ispNoiseReductionOn: Boolean get() = ispNrOn

    private fun applyCommon(b: CaptureRequest.Builder, still: Boolean = false) {
        val s = settings
        b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)

        val manual = manualExposure(s)
        if (manual != null) {
            b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
            b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, manual.first)
            b.set(CaptureRequest.SENSOR_SENSITIVITY, manual.second)
            // 動画はコマ数どおりの間隔にする（露出がそれより短くてもコマを詰めない）
            b.set(CaptureRequest.SENSOR_FRAME_DURATION, if (s.video) s.frameNs else maxOf(manual.first, 33_333_333L))
        } else {
            val steps = isp.aeCompSteps(s.userEv + aeBiasEv, HEADROOM_EV)
            b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
            b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, steps)
            b.set(CaptureRequest.CONTROL_AE_LOCK, aeLocked || aeLockUser)
            if (s.video) videoFpsRange(s.videoFps)?.let { b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
        }

        b.set(CaptureRequest.CONTROL_AWB_MODE,
            if (s.wb.awbMode in awbModes) s.wb.awbMode else CameraMetadata.CONTROL_AWB_MODE_AUTO)

        if (supportsFace) b.set(CaptureRequest.STATISTICS_FACE_DETECT_MODE,
            if (s.facePriority) faceMode else CameraMetadata.STATISTICS_FACE_DETECT_MODE_OFF)

        val region = afRegion
        val face = afFace
        if (region != null && maxAfRegions > 0) {
            b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO)
            b.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(region))
        } else {
            val continuous = if (s.video) CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                else CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            b.set(CaptureRequest.CONTROL_AF_MODE,
                if (continuous in afModes) continuous else CameraMetadata.CONTROL_AF_MODE_AUTO)
            // ズームで拡大しているときは、ピントを測る範囲を見えている所の中央に絞る。
            // 指定しないと画角の外（切り取られて見えない所）の被写体にも合わせにいき、迷う
            if (maxAfRegions > 0 && face != null) b.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(faceRegion(face)))
            else if (maxAfRegions > 0 && zoomRatio >= AF_CENTER_ZOOM) {
                val rw = (activeArray.width() * AF_CENTER_FRAC).toInt()
                val rh = (activeArray.height() * AF_CENTER_FRAC).toInt()
                b.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(MeteringRectangle(
                    activeArray.centerX() - rw / 2, activeArray.centerY() - rh / 2, rw, rh, MeteringRectangle.METERING_WEIGHT_MAX)))
            }
        }
        b.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoomRatio)
        // 手ぶれ補正：レンズ（光学）は常にオン。動画では電子補正も重ねる
        if (hasOis) b.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON)
        b.set(
            CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
            if (s.video && s.eis && supportsEis) CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION
            else CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF,
        )
        // 周辺減光の補正の倍率を結果に載せてもらう（暗部の偽色を、場所ごとに直すのに使う）
        if (supportsShadingMap) b.set(CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE, CameraMetadata.STATISTICS_LENS_SHADING_MAP_MODE_ON)
        isp.applyTo(b, ispNrOn || heavyVideo(s), still)
        // アプリのシャープネスを使わない 4K・60p は、本体の輪郭の処理に任せる
        if (heavyVideo(s)) b.set(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_FAST)
    }

    /** 顔に合わせる AF の範囲：目が分かれば両目の所、なければ顔の中央 */
    private fun faceRegion(f: FaceBox): MeteringRectangle {
        val eyes = f.eyes
        val cx = if (eyes.isEmpty()) f.cx else eyes.map { it.first }.average().toFloat()
        val cy = if (eyes.isEmpty()) f.cy else eyes.map { it.second }.average().toFloat()
        // センサーの座標では横持ち・縦持ちで目の並ぶ向きが変わるので、正方形にする
        val side = maxOf(0.6f * minOf(f.w * activeArray.width(), f.h * activeArray.height()), 0.03f * activeArray.width()).toInt()
        val left = (activeArray.left + cx * activeArray.width() - side / 2).toInt().coerceIn(activeArray.left, activeArray.right - side)
        val top = (activeArray.top + cy * activeArray.height() - side / 2).toInt().coerceIn(activeArray.top, activeArray.bottom - side)
        return MeteringRectangle(left, top, side, side, MeteringRectangle.METERING_WEIGHT_MAX)
    }

    /** 顔検出の結果から主な顔を決め、動いていれば AF の範囲を送り直す（カメラのスレッド） */
    private fun updateFaces(result: CaptureResult) {
        if (!supportsFace || !settings.facePriority) return
        // ズーム（CONTROL_ZOOM_RATIO）後の画角に対する座標で届く。AF の範囲と同じ
        val aw = activeArray.width().toFloat(); val ah = activeArray.height().toFloat()
        fun nx(x: Int) = (x - activeArray.left) / aw
        fun ny(y: Int) = (y - activeArray.top) / ah
        val found = result.get(CaptureResult.STATISTICS_FACES).orEmpty().filter { it.score >= FACE_SCORE_MIN && it.bounds.width() > 0 && it.bounds.height() > 0 }.map { f ->
            FaceBox(nx(f.bounds.centerX()), ny(f.bounds.centerY()), f.bounds.width() / aw, f.bounds.height() / ah,
                listOfNotNull(f.leftEyePosition, f.rightEyePosition).map { nx(it.x) to ny(it.y) })
        }
        faceTracker.update(found, android.os.SystemClock.elapsedRealtime())
        // 半押し・撮影で止めている間と、タッチ AF の間は動かさない
        if (afHeld || aeLocked || afRegion != null) return
        val m = faceTracker.main
        if (FaceTracker.moved(afFace, m)) { afFace = m; updateRepeating() }
    }

    /** 1コマを読み出す時間（ローリングシャッター）[ns]。ジャイロの記録に書く */
    @Volatile var rollingShutterNs: Long? = null
        private set

    private val repeatingCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(s: CameraCaptureSession, req: CaptureRequest, result: TotalCaptureResult) {
            lastResult = result
            val exposure = result.get(CaptureResult.SENSOR_EXPOSURE_TIME)
            val iso = result.get(CaptureResult.SENSOR_SENSITIVITY)
            onSensorResult?.let { cb ->
                val ts = result.get(CaptureResult.SENSOR_TIMESTAMP)
                if (ts != null && exposure != null && iso != null) cb(ts, exposure, iso, result.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST) ?: 100,
                    result.get(CaptureResult.LENS_FOCUS_DISTANCE) ?: 0f)
            }
            if (iso != null) {
                // ISO 400 以上で ISP のノイズリダクションを入れ、280 以下で切る（境目で行ったり来たりしないように）。
                // 切っている間は、高めの感度で黒の基準のずれが残り暗部がマゼンタに寄る（ISO 450〜1600 で目立った）。
                // そのうえ入れた瞬間に 2〜3 コマで色が段になって変わったので、切る範囲を低感度だけにした（v0.46.1）
                val want = if (ispNrOn) iso > ISP_NR_OFF_ISO else iso >= ISP_NR_ON_ISO
                if (want != ispNrOn) { ispNrOn = want; handler.post { updateRepeating() } }
            }
            result.get(CaptureResult.SENSOR_ROLLING_SHUTTER_SKEW)?.let { rollingShutterNs = it }
            updateShading(result)
            updateFaces(result)
            val rel = (sensorOrientation - displayDeg + 360) % 360
            val k = (activeArray.width().toFloat() / activeArray.height()) / (previewSize.width.toFloat() / previewSize.height)
            val afState = result.get(CaptureResult.CONTROL_AF_STATE)
            _live.value = LiveInfo(
                exposureTimeNs = exposure,
                iso = iso,
                afLocked = afState == CameraMetadata.CONTROL_AF_STATE_FOCUSED_LOCKED,
                aeLocked = aeLocked || aeLockUser,
                afPoint = afPointView,
                zoomRatio = result.get(CaptureResult.CONTROL_ZOOM_RATIO),
                physicalId = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID),
                faces = faceTracker.faces.map { FaceTracker.toView(it, rel, k) },
                mainFace = faceTracker.main?.let { FaceTracker.toView(it, rel, k) },
                eisActive = (result.get(CaptureResult.CONTROL_VIDEO_STABILIZATION_MODE) ?: 0) != CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF,
            )
        }
    }

    private fun previewRequest(): CaptureRequest.Builder? {
        val dev = device ?: return null
        val surface = previewSurface ?: return null
        // カメラを開き直している途中（閉じた直後）に、先に予約した更新が走ることがある。そのときは何もしない
        return runCatching {
            dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(surface)
                applyCommon(this)
            }
        }.getOrNull()
    }

    fun updateRepeating() {
        val s = session ?: return
        val b = previewRequest() ?: return
        runCatching { s.setRepeatingRequest(b.build(), repeatingCallback, handler) }
    }

    // ---------------------------------------------------------------- AF・ロック

    /** AF の開始・取り消しを1回だけ送る（いつものプレビューの要求に載せる） */
    private fun sendAfTrigger(trigger: Int) {
        val s = session ?: return
        previewRequest()?.let { b ->
            b.set(CaptureRequest.CONTROL_AF_TRIGGER, trigger)
            runCatching { s.capture(b.build(), repeatingCallback, handler) }
        }
    }

    private suspend fun triggerAfAndWait(): Boolean {
        if (session == null) return false
        sendAfTrigger(CameraMetadata.CONTROL_AF_TRIGGER_START)
        val deadline = System.currentTimeMillis() + 1200
        while (System.currentTimeMillis() < deadline) {
            val st = lastResult?.get(CaptureResult.CONTROL_AF_STATE)
            if (st == CameraMetadata.CONTROL_AF_STATE_FOCUSED_LOCKED) return true
            if (st == CameraMetadata.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED) return false
            delay(30)
        }
        return false
    }

    private fun cancelAf() = sendAfTrigger(CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)

    /** 半押し・撮影で掛けた AF・AE のロックを解いて、プレビューの要求を戻す */
    private fun unlockAfAe() {
        afHeld = false
        aeLocked = false
        cancelAf()
        updateRepeating()
    }

    /** シャッター半押し：AEをロックしてAFを合わせる。合焦したら true */
    suspend fun halfPress(): Boolean {
        aeLocked = true
        updateRepeating()
        val ok = triggerAfAndWait()
        afHeld = true
        return ok
    }

    /** 半押しを離した（撮影せずに） */
    fun releaseHalfPress() {
        if (afHeld || aeLocked) unlockAfAe()
    }

    /** AEロックボタン（✱）。もう一度押すまで露出を固定する */
    fun setAeLock(on: Boolean) {
        aeLockUser = on
        handler.post { updateRepeating() }
    }

    /**
     * タッチAF。プレビュー上の位置（0〜1、左上原点）を指定する。
     * @param displayDeg 画面の回転角（Surface.ROTATION_* を度にしたもの）
     */
    fun focusAt(vx: Float, vy: Float, displayDeg: Int) {
        if (maxAfRegions <= 0) return
        // センサー画像を (センサー向き − 画面回転) だけ時計回りに回すと画面の向きになる。その逆変換
        val rel = (sensorOrientation - displayDeg + 360) % 360
        // プレビューが 16:9（電子手ぶれ補正）のときは、センサー（4:3）の上下が切れている
        val sensorAspect = activeArray.width().toFloat() / activeArray.height()
        val texAspect = previewSize.width.toFloat() / previewSize.height
        val vyS = 0.5f + (vy - 0.5f) * (sensorAspect / texAspect)
        // CONTROL_ZOOM_RATIO を使うとき、3Aの領域はズーム後の画角に対する座標なので、そのまま使う
        val (sx, sy) = when (rel) {
            90 -> vyS to 1f - vx
            180 -> 1f - vx to 1f - vyS
            270 -> 1f - vyS to vx
            else -> vx to vyS
        }
        val half = (activeArray.width() * 0.06f).toInt()
        val cx = activeArray.left + (sx * activeArray.width()).toInt()
        val cy = activeArray.top + (sy * activeArray.height()).toInt()
        val left = (cx - half).coerceIn(activeArray.left, activeArray.right - 2 * half)
        val top = (cy - half).coerceIn(activeArray.top, activeArray.bottom - 2 * half)
        afRegion = MeteringRectangle(left, top, 2 * half, 2 * half, MeteringRectangle.METERING_WEIGHT_MAX)
        afPointView = vx to vy
        handler.post {
            updateRepeating()
            sendAfTrigger(CameraMetadata.CONTROL_AF_TRIGGER_START)
        }
    }

    /** タッチAFを解除して中央・コンティニュアスAFに戻す */
    fun clearFocusPoint() {
        afRegion = null
        afPointView = null
        handler.post { cancelAf(); updateRepeating() }
    }

    // ---------------------------------------------------------------- 撮影

    /**
     * 撮影 → トーン処理 → 向き・縦横比 → 保存。
     * @param deviceOrientation OrientationEventListener の角度（端末の物理的な向き）
     * @param appGainEv アプリ側で掛けるデジタルゲイン [EV]。プレビューの測光で決めた値（見たままに写る）
     * @param curve プレビューで使っているトーンカーブ（場面に合わせた白点・黒点を含む）
     */
    suspend fun capture(deviceOrientation: Int, appGainEv: Float, curve: ToneCurve, tintG: Float = 1f,
        black: FloatArray = FloatArray(3), darkDesat: Float = 0f, shading: com.myfilmcamera.process.ShadingMap? = null): Shot = captureMutex.withLock {
        val s = session ?: error("カメラが開いていません")
        val dev = device ?: error("カメラが開いていません")
        val r = reader ?: error("カメラが開いていません")
        val set = settings
        val gain = 2f.pow(appGainEv)
        val manual = manualExposure(set)
        val steps = isp.aeCompSteps(set.userEv + aeBiasEv, HEADROOM_EV)

        val t0 = System.currentTimeMillis()
        try {
            // 1. AF（半押し済みならそのまま）
            if (!afHeld) triggerAfAndWait()
            val tAf = System.currentTimeMillis()

            // 2. 本撮影（YUV）
            while (true) { images.tryReceive().getOrNull()?.close() ?: break }
            val done = CompletableDeferred<TotalCaptureResult>()
            val still = dev.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(r.surface)
                applyCommon(this, still = true)
            }
            sound.play(MediaActionSound.SHUTTER_CLICK)
            s.capture(still.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(s: CameraCaptureSession, req: CaptureRequest, result: TotalCaptureResult) {
                    done.complete(result)
                }
                override fun onCaptureFailed(s: CameraCaptureSession, req: CaptureRequest, failure: CaptureFailure) {
                    done.completeExceptionally(IllegalStateException("撮影に失敗（${failure.reason}）"))
                }
            }, handler)
            val exposureTimeout = 4000L + (manual?.first ?: 0L) / 1_000_000L
            val result = withTimeout(exposureTimeout) { done.await() }
            val image = withTimeout(exposureTimeout) { images.receive() }

            // 3. 生データを写し取ってすぐ Image を返す（一時停止でリーダーが閉じても安全なように）
            val frame = try {
                YuvToneProcessor.YuvFrame.copyOf(image)
            } finally {
                image.close()
            }

            val tShot = System.currentTimeMillis()

            // 4. AF・AEのロックとタッチAFの位置を解いてプレビューへ戻す
            afRegion = null
            afPointView = null
            unlockAfAe()

            val captureTiming = "AF ${tAf - t0}・撮影 ${tShot - tAf}"
            val zoomNow = zoomRatio
            val calibNow = sharpCalib
            Shot(captureTiming) {
            // 5. ノイズリダクション → トーン処理（CPU）。強さは実効 ISO、量はこの写真から測る（プレビューと同じ指標）
            val takenAt = System.currentTimeMillis()
            val td0 = takenAt
            val isoEff = effectiveIso(result.get(CaptureResult.SENSOR_SENSITIVITY) ?: 0, appGainEv)
            var nrSigma = 0f
            var tNr = td0
            val toned = withContext(Dispatchers.Default) {
                val scale = NoiseReduction.noiseScale(zoomNow, zoomRange.lower)
                val cam = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID) ?: ""
                val key = com.myfilmcamera.process.Sharpen.key(cam, scale)
                if (calibNow) runCatching { measureStillEdge(frame, scale, key) }
                val (src, prof) = NoiseReduction.reduce(frame, NoiseReduction.strength(isoEff), scale, nrOn = set.appNr,
                    sharpness = if (calibNow) 0 else set.sharpness, sharpBase = sharpBase[key] ?: com.myfilmcamera.process.Sharpen.DEFAULT_BASE)
                nrSigma = (prof?.luma?.firstOrNull() ?: 0f) / 255f
                tNr = System.currentTimeMillis()
                YuvToneProcessor(curve, isp.transfer, gain, tintG, black, darkDesat, shading).process(src, (takenAt and 0x7FFFFFFF).toInt())
            }
            val tTone = System.currentTimeMillis()

            // 6. 向きと縦横比：画素そのものを回転・切り出し、EXIFの向きは「標準」で保存する
            val rotation = jpegRotation(deviceOrientation)
            val finalBitmap = withContext(Dispatchers.Default) { orientAndCrop(toned, rotation, set.aspect) }

            // 7. 保存
            val portrait = finalBitmap.height > finalBitmap.width
            val meta = ShotMeta(
                tone = curve.params,
                userEv = set.userEv,
                ispEv = if (manual == null) isp.ispEvOf(steps) else 0f,
                digitalGain = gain,
                meteredGainEv = appGainEv,
                transferLabel = isp.transfer.name,
                tonemapLabel = isp.tonemapLabel,
                exposureTimeNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME),
                iso = result.get(CaptureResult.SENSOR_SENSITIVITY),
                aperture = result.get(CaptureResult.LENS_APERTURE),
                focalLengthMm = result.get(CaptureResult.LENS_FOCAL_LENGTH),
                exifOrientation = ExifInterface.ORIENTATION_NORMAL,
                takenAtMillis = takenAt,
                mode = set.mode.label,
                whiteBalance = set.wb.name,
                metering = set.metering.name,
                noiseSigma = nrSigma,
                lens = lensLabel(result),
            )
            val uri = try {
                withContext(Dispatchers.IO) { PhotoSaver.saveJpeg(context, finalBitmap, meta) }
            } finally {
                finalBitmap.recycle()
            }
            val tSave = System.currentTimeMillis()
            SaveResult(uri, portrait = portrait, deviceOrientation = deviceOrientation, rotation = rotation,
                timing = "$captureTiming・NR ${tNr - td0}・トーン ${tTone - tNr}・保存 ${tSave - tTone} ms")
            }
        } finally {
            if (afHeld || aeLocked) unlockAfAe()
        }
    }

    /** 校正：写真の中央（ズームの倍率の間隔で間引く。プレビューの測り方と同じ）から適正値を測る */
    private fun measureStillEdge(f: YuvToneProcessor.YuvFrame, scale: Float, key: String) {
        val b = kotlin.math.round(scale).toInt().coerceAtLeast(1)
        val n = minOf(192, minOf(f.width, f.height) / b / 2)
        val cx = f.width / 2; val cy = f.height / 2
        val img = FloatArray(n * n) {
            val x = (cx + (it % n - n / 2) * b).coerceIn(0, f.width - 1)
            val y = (cy + (it / n - n / 2) * b).coerceIn(0, f.height - 1)
            (f.y[y * f.yRowStride + x * f.yPixelStride].toInt() and 0xFF).toFloat()
        }
        when (val r = com.myfilmcamera.process.EdgeMtf.analyze(img, n, n)) {
            is com.myfilmcamera.process.EdgeMtf.Failure -> onStillCalib?.invoke(key, null, r.reason)
            is com.myfilmcamera.process.EdgeMtf.Result -> {
                val g = com.myfilmcamera.process.EdgeMtf.fitGain(r)
                onStillCalib?.invoke(key, g, String.format(java.util.Locale.US, "MTF50 %.2f・適正 %.2f", r.mtf50, g))
            }
        }
    }

    /** 回転してから、長辺:短辺 が指定の比になるよう中央を切り出す。元のBitmapは解放する */
    private fun orientAndCrop(src: Bitmap, rotation: Int, aspect: Aspect): Bitmap {
        val w = src.width
        val h = src.height
        val landscapeSrc = w >= h
        // 回転前の座標で、切り出す範囲（回転後の長辺/短辺の比を保つ）を決める
        val long = if (landscapeSrc) w else h
        val short = if (landscapeSrc) h else w
        var cl = long
        var cs = (long.toLong() * aspect.short / aspect.long).toInt()
        if (cs > short) {
            cs = short
            cl = (short.toLong() * aspect.long / aspect.short).toInt()
        }
        val cw = if (landscapeSrc) cl else cs
        val ch = if (landscapeSrc) cs else cl
        val x = (w - cw) / 2
        val y = (h - ch) / 2
        if (rotation == 0 && cw == w && ch == h) return src
        val m = Matrix().apply { if (rotation != 0) postRotate(rotation.toFloat()) }
        val out = Bitmap.createBitmap(src, x, y, cw, ch, m, false)
        if (out != src) src.recycle()
        return out
    }

    /**
     * センサーの画像を、撮影時の端末の向きで正立させるための回転角（時計回り）。
     * 背面カメラ：(センサー向き + 端末の向き) mod 360
     */
    private fun jpegRotation(deviceOrientation: Int): Int {
        val dev = if (deviceOrientation == OrientationEventListener.ORIENTATION_UNKNOWN) 0 else snapOrientation(deviceOrientation)
        return (sensorOrientation + dev) % 360
    }

    companion object {
        /** ISPで暗めに撮ってアプリで戻す量 [EV]。8bitでも白点Hまでの情報を残すため */
        const val HEADROOM_EV = 1f

        /**
         * 実効 ISO：センサーの ISO × アプリのゲインのうちヘッドルームを超えた分（ハイライト優先の持ち上げ・張り付いた分の補い）。
         * NR の強さを決める。プレビュー・動画（PreviewRenderer）と静止画で同じ定義
         */
        fun effectiveIso(iso: Int, appGainEv: Float): Float = iso * 2f.pow(appGainEv - HEADROOM_EV)
        private const val ISP_NR_ON_ISO = 400
        /** これより自信のない顔は使わない（1〜100） */
        private const val FACE_SCORE_MIN = 50
        private const val ISP_NR_OFF_ISO = 280
        /** AEの補正：これより小さいずれは動かさない [EV]、1回に戻す割合 */
        private const val AE_DEADBAND_EV = 0.3f
        private const val AE_FEEDBACK = 0.15f   // ゆっくり（約1.5秒）。速い変化はISPのAEに任せる
        private const val AE_FEEDBACK_DOWN = 0.4f
        /** 明るい色成分をここ（18%グレー基準、ISPの飽和 ≈ +2.47EV の少し下）までに収める */
        const val HI_LIMIT_EV = 2.0f
        /** 白飛びを防ぐために暗くする上限 [EV] */
        const val MAX_PROTECT_EV = 1.5f
        /** 張り付いた分をゲインで補う範囲 [EV]（明るくする側はノイズが増えるので控えめ） */
        private const val RESIDUAL_MIN_EV = -4f
        /** これ以上のズームで、連続 AF の範囲を中央に絞る */
        private const val AF_CENTER_ZOOM = 1.8f
        private const val AF_CENTER_FRAC = 0.35f
        private const val MAX_STEP_UP_EV = 0.25f
        private const val MAX_STEP_DOWN_EV = 0.5f
        private const val RESIDUAL_MAX_EV = 2f
        /** P・ISO固定・AUTO でシャッター速度を自動で決めるときの上限（手ぶれ対策） */
        private const val MAX_AUTO_SHUTTER_NS = 1_000_000_000L / 8
        /** AUTO：写真でぶれない速さ（1× で 1/60 秒、ズームの倍率だけ速くする） */
        private const val AUTO_HAND_HZ = 60.0
        /** AUTO：シャッター速度と一緒に上げる ISO の上限（これより上は、シャッター速度を遅くしきれないときだけ） */
        private const val AUTO_ISO_SOFT = 1600

        /** 端末の向き（OrientationEventListener の角度）を 0・90・180・270 に丸める */
        fun snapOrientation(deg: Int): Int = ((deg + 45) / 90 * 90) % 360

        private fun is4by3(s: Size) = abs(s.width * 3 - s.height * 4) <= s.width / 100
        private fun is16by9(s: Size) = abs(s.width * 9 - s.height * 16) <= s.width / 100
    }
}
