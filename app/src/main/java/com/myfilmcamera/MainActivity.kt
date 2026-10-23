package com.myfilmcamera

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.display.DisplayManager
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.OrientationEventListener
import android.view.Surface
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.myfilmcamera.camera.Aspect
import com.myfilmcamera.camera.CameraController
import com.myfilmcamera.camera.CameraSettings
import com.myfilmcamera.camera.Disp
import com.myfilmcamera.camera.Drive
import com.myfilmcamera.camera.ExposureMode
import com.myfilmcamera.camera.Metering
import com.myfilmcamera.camera.WhiteBalance
import com.myfilmcamera.record.VideoRecorder
import com.myfilmcamera.render.PreviewRenderer
import com.myfilmcamera.tone.ToneCurve
import com.myfilmcamera.tone.ToneParams
import com.myfilmcamera.ui.CameraScreen
import com.myfilmcamera.ui.MenuScreen
import com.myfilmcamera.ui.DialTarget
import com.myfilmcamera.ui.WheelDir
import com.myfilmcamera.ui.FuncItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import javax.microedition.khronos.egl.EGL10
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {

    private lateinit var controller: CameraController
    private lateinit var glView: GLSurfaceView
    private lateinit var renderer: PreviewRenderer
    private lateinit var orientationListener: OrientationEventListener

    private var surfaceTexture: SurfaceTexture? = null
    private var resumed = false
    private var permissionAsked = false
    private var openJob: Job? = null
    private var halfJob: Job? = null
    private var deviceOrientation = OrientationEventListener.ORIENTATION_UNKNOWN
    private var displayDeg = 90

    // 画面の状態
    private var settings by mutableStateOf(CameraSettings())
    private var funcOpen by mutableStateOf(false)
    private var funcIndex by mutableStateOf(0)
    private var dialTarget by mutableStateOf(DialTarget.EV)
    private var aeLockOn by mutableStateOf(false)
    private val aperture: Float? by lazy {
        controller.characteristics.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)?.firstOrNull()
    }
    private var busy by mutableStateOf(false)
    private var countdown by mutableStateOf<Int?>(null)
    private var message by mutableStateOf<String?>(null)
    private var menuOpen by mutableStateOf(false)

    // 動画
    private var recorder: VideoRecorder? = null
    private var recording by mutableStateOf(false)
    private var recSeconds by mutableStateOf(0)
    private var recTimer: Job? = null

    private val version: String by lazy {
        runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "?"
    }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) maybeOpenCamera() else showMessage("カメラの権限が必要です")
        }

    private val audioPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted) showMessage("マイクの権限がないため、音なしで録画します")
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        controller = CameraController(this)

        glView = GLSurfaceView(this)
        renderer = PreviewRenderer(glView) { st ->
            surfaceTexture = st
            maybeOpenCamera()
        }
        renderer.onMeter = { controller.onMeter(it) }
        glView.setEGLContextClientVersion(3)
        // 動画の録画先にも同じコンテキストで描くため、録画できる設定（EGL_RECORDABLE_ANDROID）を選ぶ
        glView.setEGLConfigChooser { egl, display ->
            fun choose(recordable: Boolean): javax.microedition.khronos.egl.EGLConfig? {
                val attribs = mutableListOf(
                    EGL10.EGL_RED_SIZE, 8, EGL10.EGL_GREEN_SIZE, 8, EGL10.EGL_BLUE_SIZE, 8, EGL10.EGL_ALPHA_SIZE, 8,
                    EGL10.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
                )
                if (recordable) attribs += listOf(EGL_RECORDABLE_ANDROID, 1)
                attribs += EGL10.EGL_NONE
                val configs = arrayOfNulls<javax.microedition.khronos.egl.EGLConfig>(1)
                val num = IntArray(1)
                return if (egl.eglChooseConfig(display, attribs.toIntArray(), configs, 1, num) && num[0] > 0) configs[0] else null
            }
            choose(true) ?: choose(false) ?: error("EGLの設定が見つかりません")
        }
        glView.setRenderer(renderer)
        glView.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY

        var loaded = CameraSettings.load(this)
        if (!controller.supportsManual) loaded = loaded.copy(mode = ExposureMode.P, iso = null)
        applySettings(loaded)
        dialTarget = defaultDialTarget(loaded.mode)

        orientationListener = object : OrientationEventListener(this) {
            override fun onOrientationChanged(orientation: Int) { deviceOrientation = orientation }
        }
        getSystemService(DisplayManager::class.java).registerDisplayListener(object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) {}
            override fun onDisplayRemoved(displayId: Int) {}
            override fun onDisplayChanged(displayId: Int) { updatePreviewRotation() }
        }, null)

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                val live by controller.live.collectAsState()
                val meter by renderer.meterInfo.collectAsState()
                // プレビュー（GLSurfaceView）は常に表示したままにし、機能確認はその上に重ねる。
                // 画面から外すとGLのサーフェスが作り直され、カメラが開き直しになるため。
                Box(Modifier.fillMaxSize()) {
                    val items = funcItems(settings)
                    CameraScreen(
                        glView = glView,
                        live = live,
                        meter = meter,
                        settings = settings.effective(),
                        aperture = aperture,
                        funcItems = items,
                        funcOpen = funcOpen,
                        funcIndex = funcIndex,
                        dialTarget = dialTarget,
                        aeLockOn = aeLockOn,
                        busy = busy,
                        recording = recording,
                        recSeconds = recSeconds,
                        countdown = countdown,
                        message = message,
                        onFuncItem = { i -> funcIndex = i; funcOpen = true },
                        onFuncSet = { funcOpen = !funcOpen },
                        onDisp = {
                            val all = Disp.entries
                            applySettings(settings.copy(disp = all[(all.indexOf(settings.disp) + 1) % all.size]))
                        },
                        onMode = { m -> setMode(m) },
                        onVideo = { setVideo() },
                        onDialTarget = { t -> selectDialTarget(t) },
                        onWheelStep = { d -> dial(d, haptic = false) },
                        onWheelDir = { dir -> wheelDir(dir) },
                        onAeLock = { toggleAeLock() },
                        onHalfPress = { halfPress() },
                        onFullPress = { fullPress() },
                        onCancelPress = { cancelHalfPress() },
                        onTapPreview = { x, y ->
                            if (funcOpen) funcOpen = false
                            else controller.focusAt(x, y, displayDeg)
                        },
                        onLongPressPreview = { controller.clearFocusPoint() },
                        onMenu = { funcOpen = false; menuOpen = true },
                    )
                    if (menuOpen) {
                        MenuScreen(menuItems(settings), version) { menuOpen = false }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        glView.onResume()
        orientationListener.enable()
        updatePreviewRotation()
        when {
            hasCameraPermission() -> maybeOpenCamera()
            !permissionAsked -> {
                permissionAsked = true
                permissionLauncher.launch(Manifest.permission.CAMERA)
            }
        }
    }

    override fun onPause() {
        stopRecordingNow()
        resumed = false
        openJob?.cancel()
        halfJob?.cancel()
        renderer.gainLocked = false
        controller.close()
        orientationListener.disable()
        glView.onPause()       // EGLコンテキストとSurfaceTextureはここで失われる
        surfaceTexture = null
        settings.save(this)
        super.onPause()
    }

    override fun onDestroy() {
        controller.release()
        super.onDestroy()
    }

    /**
     * 音量キー＝ダイヤル。上で＋（明るく）、下で−。押し続けると連続で動く。
     * FUNC中は値の選択、それ以外は下端で選んだ項目（シャッター速度・露出補正・ISO）を動かす。
     * 電源ボタンはアプリに届かないため、シャッターには使えない。
     */
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && menuOpen) { menuOpen = false; return true }
        when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> { dial(+1, haptic = true); return true }
            KeyEvent.KEYCODE_VOLUME_DOWN -> { dial(-1, haptic = true); return true }
            KeyEvent.KEYCODE_CAMERA -> { if (event?.repeatCount == 0) halfPress(); return true }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN -> return true
            KeyEvent.KEYCODE_CAMERA -> { fullPress(); return true }
        }
        return super.onKeyUp(keyCode, event)
    }

    // ------------------------------------------------------------ 設定

    private fun applySettings(s: CameraSettings) {
        settings = s
        val e = s.effective()
        controller.settings = e
        renderer.tone = e.tone
        renderer.transfer = controller.isp.transfer
        renderer.userEv = e.userEv
        renderer.metering = e.metering
        // M は「設定した露出がそのまま写る」ので、測光でゲインを動かさない
        renderer.fixedGainEv = if (e.mode == ExposureMode.M) CameraController.HEADROOM_EV else null
        glView.requestRender()
    }

    private fun setMode(m: ExposureMode) {
        if (recording) return
        if (m != ExposureMode.P && !controller.supportsManual) {
            showMessage("この端末はマニュアル露出に対応していません")
            return
        }
        var s = settings.copy(mode = m, video = false)
        // Tv / M のシャッター速度を、選べる値に合わせる
        if (m != ExposureMode.P) s = s.copy(shutterNs = nearest(controller.shutterChoices, s.shutterNs))
        applySettings(s)
        dialTarget = defaultDialTarget(m)
    }

    /** 動画モードへ。露出は P・ISOオート、画角は 16:9 になる */
    private fun setVideo() {
        if (recording || settings.video) return
        funcOpen = false
        val fps = if (settings.videoFps in controller.videoFpsChoices) settings.videoFps else controller.videoFpsChoices.last()
        applySettings(settings.copy(video = true, videoFps = fps))
        dialTarget = DialTarget.EV
        if (settings.audio && !hasPermission(Manifest.permission.RECORD_AUDIO)) {
            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun defaultDialTarget(m: ExposureMode) = when (m) {
        ExposureMode.P -> DialTarget.EV
        ExposureMode.TV, ExposureMode.M -> DialTarget.SHUTTER
    }

    private fun selectDialTarget(t: DialTarget) {
        when {
            settings.video && t != DialTarget.EV ->
                showMessage("動画は露出補正だけを動かせます")
            t == DialTarget.SHUTTER && settings.mode == ExposureMode.P ->
                showMessage("シャッター速度は Tv か M で設定します")
            t == DialTarget.EV && settings.mode == ExposureMode.M ->
                showMessage("M では露出レベルの表示です（補正はできません）")
            else -> dialTarget = t
        }
    }

    private fun toggleAeLock() {
        aeLockOn = !aeLockOn
        controller.setAeLock(aeLockOn)
        renderer.gainLocked = aeLockOn
        showMessage(if (aeLockOn) "AEロック" else "AEロック解除")
    }

    /** ホイールの上下左右：FUNC中は項目（上下）と値（左右）、それ以外は各機能へ */
    private fun wheelDir(dir: WheelDir) {
        if (funcOpen) {
            val n = funcItems(settings).size
            when (dir) {
                WheelDir.UP -> funcIndex = (funcIndex - 1 + n) % n
                WheelDir.DOWN -> funcIndex = (funcIndex + 1) % n
                WheelDir.LEFT -> dial(-1, haptic = false)
                WheelDir.RIGHT -> dial(+1, haptic = false)
            }
            return
        }
        fun openAt(name: String) {
            funcIndex = funcItems(settings).indexOfFirst { it.name == name }.coerceAtLeast(0)
            funcOpen = true
        }
        when (dir) {
            WheelDir.UP -> if (settings.effective().mode != ExposureMode.M) { dialTarget = DialTarget.EV; showMessage("音量キー：露出補正") }
                else { dialTarget = DialTarget.ISO; showMessage("音量キー：ISO") }
            WheelDir.RIGHT -> openAt("ホワイトバランス")
            WheelDir.DOWN -> if (!settings.video) openAt("ドライブ")
            WheelDir.LEFT -> openAt("測光")
        }
    }

    /** ダイヤル（音量キー・ホイール）を d 目盛り動かす。＋で明るく */
    private fun dial(d: Int, haptic: Boolean) {
        if (menuOpen) return
        if (haptic) window.decorView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        if (funcOpen) {
            val item = funcItems(settings).getOrNull(funcIndex) ?: return
            val next = (item.selected + d).coerceIn(0, item.options.size - 1)
            if (next != item.selected) item.onSelect(next)
            return
        }
        val target = if (settings.video) DialTarget.EV else dialTarget
        when (target) {
            DialTarget.EV -> if (settings.effective().mode != ExposureMode.M) applySettings(settings.copy(userEv = stepEv(settings.userEv, d)))
            DialTarget.SHUTTER -> if (settings.mode != ExposureMode.P) {
                val list = controller.shutterChoices   // 長い順
                val i = list.indexOf(nearest(list, settings.shutterNs))
                applySettings(settings.copy(shutterNs = list[(i - d).coerceIn(0, list.size - 1)]))
            }
            DialTarget.ISO -> {
                val options = listOf<Int?>(null) + controller.isoChoices
                val i = options.indexOf(settings.iso).coerceAtLeast(0)
                val next = options[(i + d).coerceIn(0, options.size - 1)]
                if (next != null && !controller.supportsManual) showMessage("この端末はISO固定に対応していません")
                else applySettings(settings.copy(iso = next))
            }
        }
    }

    private fun funcItems(s: CameraSettings): List<FuncItem> {
        val evSteps = (-9..9).map { it / 3f }
        val isoOptions = listOf<Int?>(null) + controller.isoChoices
        return listOfNotNull(
            FuncItem("絵作り", "絵作り", s.tone.name, ToneParams.PRESETS.map { it.name },
                ToneParams.PRESETS.indexOf(s.tone)) { i -> applySettings(s.copy(tone = ToneParams.PRESETS[i])) },
            FuncItem("露出補正", "補正", CameraSettings.evLabel(s.userEv), evSteps.map { CameraSettings.evLabel(it) },
                evSteps.indexOfFirst { kotlin.math.abs(it - s.userEv) < 0.05f }.coerceAtLeast(0)) { i ->
                applySettings(s.copy(userEv = evSteps[i]))
            },
            if (s.video) null else FuncItem("ISO感度", "ISO", s.iso?.toString() ?: "AUTO", isoOptions.map { it?.toString() ?: "AUTO" },
                isoOptions.indexOf(s.iso).coerceAtLeast(0)) { i ->
                if (isoOptions[i] != null && !controller.supportsManual) showMessage("この端末はISO固定に対応していません")
                else applySettings(s.copy(iso = isoOptions[i]))
            },
            FuncItem("ホワイトバランス", "WB", s.wb.label, WhiteBalance.entries.map { it.label }, s.wb.ordinal) { i ->
                applySettings(s.copy(wb = WhiteBalance.entries[i]))
            },
            FuncItem("測光", "測光", s.metering.label, Metering.entries.map { it.label }, s.metering.ordinal) { i ->
                applySettings(s.copy(metering = Metering.entries[i]))
            },
            if (s.video) null else FuncItem("ドライブ", "ドライブ", s.drive.label, Drive.entries.map { it.label }, s.drive.ordinal) { i ->
                applySettings(s.copy(drive = Drive.entries[i]))
            },
            if (s.video) null else FuncItem("縦横比", "比率", s.aspect.label, Aspect.entries.map { it.label }, s.aspect.ordinal) { i ->
                applySettings(s.copy(aspect = Aspect.entries[i]))
            },
        )
    }

    /** MENU：撮影中にあまり変えない設定 */
    private fun menuItems(s: CameraSettings): List<FuncItem> {
        val fpsList = controller.videoFpsChoices
        return listOf(
            FuncItem("写真の縦横比", "", s.aspect.label, Aspect.entries.map { it.label }, s.aspect.ordinal) { i ->
                applySettings(settings.copy(aspect = Aspect.entries[i]))
            },
            FuncItem("動画のコマ数", "", "${s.videoFps}p", fpsList.map { "FHD ${it}p" },
                fpsList.indexOf(s.videoFps).coerceAtLeast(0)) { i ->
                if (!recording) applySettings(settings.copy(videoFps = fpsList[i]))
            },
            FuncItem("動画の音声", "", if (s.audio) "あり" else "なし", listOf("あり", "なし"), if (s.audio) 0 else 1) { i ->
                applySettings(settings.copy(audio = i == 0))
                if (i == 0 && !hasPermission(Manifest.permission.RECORD_AUDIO)) {
                    audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            },
            FuncItem("画面の表示", "", s.disp.label, Disp.entries.map { it.label }, s.disp.ordinal) { i ->
                applySettings(settings.copy(disp = Disp.entries[i]))
            },
        )
    }

    // ------------------------------------------------------------ シャッター

    private fun halfPress() {
        if (settings.video || menuOpen) return
        if (busy || halfJob?.isActive == true) return
        funcOpen = false
        renderer.gainLocked = true
        halfJob = lifecycleScope.launch { controller.halfPress() }
    }

    private fun cancelHalfPress() {
        halfJob?.cancel()
        halfJob = null
        renderer.gainLocked = aeLockOn
        controller.releaseHalfPress()
    }

    private fun fullPress() {
        if (menuOpen) return
        if (settings.video) { if (recording) stopRecording() else startRecording(); return }
        if (busy) return
        busy = true
        val pending = halfJob
        lifecycleScope.launch {
            try {
                pending?.join()
                val delaySec = settings.drive.delaySec
                for (k in delaySec downTo 1) {
                    countdown = k
                    delay(1000)
                }
                countdown = null
                val t0 = System.currentTimeMillis()
                runCatching { controller.capture(deviceOrientation, renderer.meteredGainEv, renderer.curve) }
                    .onSuccess { r ->
                        val ms = System.currentTimeMillis() - t0
                        showMessage("保存しました（${if (r.portrait) "縦" else "横"}位置・$ms ms）")
                    }
                    .onFailure { showMessage("撮影エラー：${it.message}") }
            } finally {
                countdown = null
                halfJob = null
                renderer.gainLocked = aeLockOn
                busy = false
            }
        }
    }

    // ------------------------------------------------------------ 動画

    private fun startRecording() {
        if (recording || busy) return
        val audio = settings.audio && hasPermission(Manifest.permission.RECORD_AUDIO)
        val rec = VideoRecorder(this)
        val surface = try {
            rec.start(VideoRecorder.WIDTH, VideoRecorder.HEIGHT, settings.videoFps, audio, videoOrientationHint())
        } catch (e: Exception) {
            showMessage("録画を始められません：${e.message}")
            return
        }
        recorder = rec
        recording = true
        recSeconds = 0
        controller.playRecordSound(true)
        renderer.attachEncoder(surface, VideoRecorder.WIDTH, VideoRecorder.HEIGHT) { ok ->
            if (!ok) runOnUiThread {
                showMessage("録画用の描画を準備できません")
                stopRecording()
            }
        }
        val t0 = System.currentTimeMillis()
        recTimer = lifecycleScope.launch {
            while (true) {
                recSeconds = ((System.currentTimeMillis() - t0) / 1000).toInt()
                delay(250)
            }
        }
    }

    private fun stopRecording() {
        val rec = recorder ?: return
        recorder = null
        recording = false
        recTimer?.cancel()
        controller.playRecordSound(false)
        val latch = renderer.detachEncoder()
        lifecycleScope.launch {
            val uri = withContext(Dispatchers.IO) {
                latch.await(1, TimeUnit.SECONDS)
                rec.stop()
            }
            showMessage(if (uri != null) "動画を保存しました" else "録画に失敗しました")
        }
    }

    /** 一時停止のとき：その場で止めて保存する（GLのコンテキストが消える前に描画をやめる） */
    private fun stopRecordingNow() {
        val rec = recorder ?: return
        recorder = null
        recording = false
        recTimer?.cancel()
        renderer.detachEncoder().await(1, TimeUnit.SECONDS)
        rec.stop()
    }

    /** 再生時に回す角度。画面の向きに描いた絵を、撮影時の端末の向きに合わせる */
    private fun videoOrientationHint(): Int {
        if (deviceOrientation == OrientationEventListener.ORIENTATION_UNKNOWN) return 0
        val dev = ((deviceOrientation + 45) / 90 * 90) % 360
        return (dev + displayDeg) % 360
    }

    // ------------------------------------------------------------ その他

    private fun maybeOpenCamera() {
        val st = surfaceTexture ?: return
        if (!resumed || !hasCameraPermission()) return
        openJob?.cancel()
        openJob = lifecycleScope.launch {
            runCatching { controller.open(st) }
                .onFailure { showMessage(it.message ?: "カメラを開けません") }
        }
    }

    private fun updatePreviewRotation() {
        displayDeg = when (display?.rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        // SurfaceTexture の変換行列は、センサーの向きを補正して「端末の自然な向き（縦）」で正立する映像を返す。
        // 横向きの画面では、その上で画面の回転分だけ戻せばよい（センサーの向きは使わない）。
        renderer.rotationDegrees = (360 - displayDeg) % 360
        glView.requestRender()
    }

    private fun showMessage(text: String) {
        message = text
        lifecycleScope.launch {
            delay(2500)
            if (message == text) message = null
        }
    }

    private fun hasCameraPermission() = hasPermission(Manifest.permission.CAMERA)

    private fun hasPermission(p: String) =
        ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    companion object {
        private const val EGL_OPENGL_ES3_BIT = 0x40
        private const val EGL_RECORDABLE_ANDROID = 0x3142

        private fun nearest(list: List<Long>, v: Long): Long =
            list.minByOrNull { kotlin.math.abs(kotlin.math.ln(it.toDouble() / v)) } ?: v

        private fun stepEv(ev: Float, d: Int): Float =
            (((ev * 3).roundToInt() + d).coerceIn(-9, 9)) / 3f
    }
}
