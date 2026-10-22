package com.myfilmcamera.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.Matrix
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
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.media.MediaActionSound
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.OrientationEventListener
import android.view.Surface
import androidx.exifinterface.media.ExifInterface
import com.myfilmcamera.process.YuvToneProcessor
import com.myfilmcamera.save.PhotoSaver
import com.myfilmcamera.save.ShotMeta
import com.myfilmcamera.tone.ToneCurve
import com.myfilmcamera.tone.ToneParams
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
import kotlin.math.pow

/** 保存結果。向きの確認用に、検出した端末の向きと回転角も返す */
data class SaveResult(val uri: Uri, val portrait: Boolean, val deviceOrientation: Int, val rotation: Int)

/** プレビュー中に画面へ出す撮影情報 */
data class LiveInfo(
    val exposureTimeNs: Long? = null,
    val iso: Int? = null,
    val afLocked: Boolean = false,
)

/**
 * Camera2の制御（フェーズ1）。
 * 背面カメラ1台、プレビュー（SurfaceTexture）＋YUV最大サイズの2出力。
 */
class CameraController(private val context: Context) {

    private val manager = context.getSystemService(CameraManager::class.java)
    private val thread = HandlerThread("camera").apply { start() }
    private val handler = Handler(thread.looper)
    private val executor = Executor { handler.post(it) }
    private val sound = MediaActionSound().apply { load(MediaActionSound.SHUTTER_CLICK) }

    val cameraId: String
    val characteristics: CameraCharacteristics
    val isp: IspConfig
    val sensorOrientation: Int
    val previewSize: Size
    val captureSize: Size

    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var previewSurface: Surface? = null
    private var reader: ImageReader? = null
    private val images = Channel<Image>(capacity = 2)
    private val captureMutex = Mutex()

    @Volatile private var lastResult: TotalCaptureResult? = null
    private val _live = MutableStateFlow(LiveInfo())
    val live: StateFlow<LiveInfo> = _live

    /** ユーザーの露出補正 [EV] */
    var userEv: Float = 0f
        set(value) { field = value; updateRepeating() }

    /** ISPで暗めに撮ってアプリで戻す量 [EV]。8bitでも白点Hまでの情報を残すため */
    var headroomEv: Float = 1f
        set(value) { field = value; updateRepeating() }

    var tone: ToneParams = ToneParams.STANDARD_NEGA

    /**
     * 明るさ基準 [EV]。PixelのAEは18%グレーより暗めに露出を決める（標準カメラは後段の処理で持ち上げる）ため、
     * その分をアプリ側のゲインで補う。ISPの露出は変えないので、ハイライトのヘッドルームは減らさない。
     */
    var calibrationEv: Float = 0.7f

    /** 現在の露出の割り振りでアプリ側が掛けるゲイン（ヘッドルーム分＋明るさ基準） */
    val digitalGain: Float
        get() = isp.splitExposure(userEv, headroomEv).second * 2f.pow(calibrationEv)

    init {
        cameraId = manager.cameraIdList.first {
            manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) ==
                CameraMetadata.LENS_FACING_BACK
        }
        characteristics = manager.getCameraCharacteristics(cameraId)
        isp = IspConfig.from(characteristics)
        sensorOrientation = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!
        previewSize = map.getOutputSizes(SurfaceTexture::class.java)
            .filter { is4by3(it) && it.width <= 1920 && it.height <= 1440 }
            .maxByOrNull { it.width * it.height } ?: Size(1440, 1080)
        captureSize = map.getOutputSizes(ImageFormat.YUV_420_888)
            .filter { is4by3(it) }
            .maxByOrNull { it.width * it.height }
            ?: map.getOutputSizes(ImageFormat.YUV_420_888).maxBy { it.width * it.height }
    }

    @SuppressLint("MissingPermission")
    suspend fun open(st: SurfaceTexture) {
        close()
        st.setDefaultBufferSize(previewSize.width, previewSize.height)
        val surface = Surface(st)
        previewSurface = surface

        val r = ImageReader.newInstance(captureSize.width, captureSize.height, ImageFormat.YUV_420_888, 2)
        r.setOnImageAvailableListener({ ir ->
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
            val outputs = listOf(OutputConfiguration(surface), OutputConfiguration(r.surface))
            dev.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, outputs, executor,
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) { if (cont.isActive) cont.resume(s) }
                    override fun onConfigureFailed(s: CameraCaptureSession) {
                        if (cont.isActive) cont.resumeWithException(IllegalStateException("セッションの構成に失敗"))
                    }
                }))
        }
        updateRepeating()
    }

    fun close() {
        runCatching { session?.close() }
        runCatching { device?.close() }
        runCatching { reader?.close() }
        previewSurface?.release()
        session = null; device = null; reader = null; previewSurface = null
        while (true) { images.tryReceive().getOrNull()?.close() ?: break }
    }

    fun release() {
        close()
        sound.release()
        thread.quitSafely()
    }

    private fun applyCommon(b: CaptureRequest.Builder) {
        val (steps, _) = isp.splitExposure(userEv, headroomEv)
        b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
        b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
        b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, steps)
        b.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO)
        val afModes = characteristics.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: IntArray(0)
        b.set(CaptureRequest.CONTROL_AF_MODE,
            if (CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE in afModes) CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            else CameraMetadata.CONTROL_AF_MODE_AUTO)
        isp.applyTo(b)
    }

    private val repeatingCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(s: CameraCaptureSession, req: CaptureRequest, result: TotalCaptureResult) {
            lastResult = result
            val afState = result.get(CaptureResult.CONTROL_AF_STATE)
            _live.value = LiveInfo(
                exposureTimeNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME),
                iso = result.get(CaptureResult.SENSOR_SENSITIVITY),
                afLocked = afState == CameraMetadata.CONTROL_AF_STATE_FOCUSED_LOCKED,
            )
        }
    }

    private fun previewRequest(): CaptureRequest.Builder? {
        val dev = device ?: return null
        val surface = previewSurface ?: return null
        return dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
            addTarget(surface)
            applyCommon(this)
        }
    }

    fun updateRepeating() {
        val s = session ?: return
        val b = previewRequest() ?: return
        runCatching { s.setRepeatingRequest(b.build(), repeatingCallback, handler) }
    }

    /**
     * 撮影 → トーン処理 → 保存。
     * @param deviceOrientation OrientationEventListener の角度（端末の物理的な向き）
     */
    suspend fun capture(deviceOrientation: Int): SaveResult = captureMutex.withLock {
        val s = session ?: error("カメラが開いていません")
        val dev = device ?: error("カメラが開いていません")
        val r = reader ?: error("カメラが開いていません")
        val tone = this.tone
        val (steps, ispGain) = isp.splitExposure(userEv, headroomEv)
        val calibration = calibrationEv
        val gain = ispGain * 2f.pow(calibration)
        val userEvNow = userEv

        // 1. AF：トリガーして合焦（またはタイムアウト）を待つ
        previewRequest()?.let { b ->
            b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
            s.capture(b.build(), repeatingCallback, handler)
        }
        val deadline = System.currentTimeMillis() + 1200
        while (System.currentTimeMillis() < deadline) {
            val st = lastResult?.get(CaptureResult.CONTROL_AF_STATE)
            if (st == CameraMetadata.CONTROL_AF_STATE_FOCUSED_LOCKED ||
                st == CameraMetadata.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED) break
            delay(30)
        }

        // 2. 本撮影（YUV）
        while (true) { images.tryReceive().getOrNull()?.close() ?: break }
        val done = CompletableDeferred<TotalCaptureResult>()
        val still = dev.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
            addTarget(r.surface)
            applyCommon(this)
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
        val result = withTimeout(4000) { done.await() }
        val image = withTimeout(4000) { images.receive() }

        // 3. AFのロックを解いてプレビューへ戻す
        previewRequest()?.let { b ->
            b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
            runCatching { s.capture(b.build(), repeatingCallback, handler) }
        }

        // 4. 生データを写し取ってすぐ Image を返す（一時停止でリーダーが閉じても安全なように）
        val frame = try {
            YuvToneProcessor.YuvFrame.copyOf(image)
        } finally {
            image.close()
        }

        // トーン処理（CPU）
        val takenAt = System.currentTimeMillis()
        val bitmap = withContext(Dispatchers.Default) {
            YuvToneProcessor(ToneCurve(tone), isp.transfer, gain).process(frame, (takenAt and 0x7FFFFFFF).toInt())
        }

        // 5. 向き：画素そのものを回転し、EXIFの向きは「標準」で保存する（ビューアによる解釈の違いをなくす）
        val rotation = jpegRotation(deviceOrientation)
        val upright = if (rotation == 0) bitmap else try {
            withContext(Dispatchers.Default) {
                val m = Matrix().apply { postRotate(rotation.toFloat()) }
                Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, m, false)
            }
        } finally {
            bitmap.recycle()
        }

        // 6. 保存
        val portrait = upright.height > upright.width
        val meta = ShotMeta(
            tone = tone,
            userEv = userEvNow,
            ispEv = isp.ispEvOf(steps),
            digitalGain = gain,
            calibrationEv = calibration,
            transferLabel = isp.transfer.name,
            tonemapLabel = isp.tonemapLabel,
            exposureTimeNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME),
            iso = result.get(CaptureResult.SENSOR_SENSITIVITY),
            aperture = result.get(CaptureResult.LENS_APERTURE),
            focalLengthMm = result.get(CaptureResult.LENS_FOCAL_LENGTH),
            exifOrientation = ExifInterface.ORIENTATION_NORMAL,
            takenAtMillis = takenAt,
        )
        val uri = try {
            withContext(Dispatchers.IO) { PhotoSaver.saveJpeg(context, upright, meta) }
        } finally {
            upright.recycle()
        }
        SaveResult(uri, portrait = portrait, deviceOrientation = deviceOrientation, rotation = rotation)
    }

    /**
     * センサーの画像を、撮影時の端末の向きで正立させるための回転角（時計回り）。
     * 背面カメラ：(センサー向き + 端末の向き) mod 360
     */
    private fun jpegRotation(deviceOrientation: Int): Int {
        val dev = if (deviceOrientation == OrientationEventListener.ORIENTATION_UNKNOWN) 0
        else ((deviceOrientation + 45) / 90 * 90) % 360
        return (sensorOrientation + dev) % 360
    }

    companion object {
        private fun is4by3(s: Size) = abs(s.width * 3 - s.height * 4) <= s.width / 100
    }
}
