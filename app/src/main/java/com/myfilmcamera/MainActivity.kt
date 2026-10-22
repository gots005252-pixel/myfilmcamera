package com.myfilmcamera

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraManager
import android.hardware.display.DisplayManager
import android.opengl.GLSurfaceView
import android.os.Bundle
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
import com.myfilmcamera.camera.CapabilityReport
import com.myfilmcamera.camera.Disp
import com.myfilmcamera.camera.Drive
import com.myfilmcamera.camera.ExposureMode
import com.myfilmcamera.camera.Metering
import com.myfilmcamera.camera.WhiteBalance
import com.myfilmcamera.render.PreviewRenderer
import com.myfilmcamera.tone.ToneCurve
import com.myfilmcamera.tone.ToneParams
import com.myfilmcamera.ui.CameraScreen
import com.myfilmcamera.ui.CapabilityScreen
import com.myfilmcamera.ui.FuncItem
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
    private var busy by mutableStateOf(false)
    private var countdown by mutableStateOf<Int?>(null)
    private var message by mutableStateOf<String?>(null)
    private var capabilityRows by mutableStateOf<List<Pair<String, String>>?>(null)

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) maybeOpenCamera() else showMessage("カメラの権限が必要です")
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
        glView.setRenderer(renderer)
        glView.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY

        var loaded = CameraSettings.load(this)
        if (!controller.supportsManual) loaded = loaded.copy(mode = ExposureMode.P, iso = null)
        applySettings(loaded)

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
                        settings = settings,
                        funcItems = items,
                        funcOpen = funcOpen,
                        funcIndex = funcIndex,
                        wheelLabel = wheelLabel(settings),
                        busy = busy,
                        countdown = countdown,
                        message = message,
                        onFuncItem = { i -> funcIndex = i; funcOpen = true },
                        onFunc = { funcOpen = !funcOpen },
                        onDisp = {
                            val all = Disp.entries
                            applySettings(settings.copy(disp = all[(all.indexOf(settings.disp) + 1) % all.size]))
                        },
                        onMode = { m -> setMode(m) },
                        onWheel = { d -> wheel(d) },
                        onHalfPress = { halfPress() },
                        onFullPress = { fullPress() },
                        onCancelPress = { cancelHalfPress() },
                        onTapPreview = { x, y ->
                            if (funcOpen) funcOpen = false
                            else controller.focusAt(x, y, displayDeg)
                        },
                        onLongPressPreview = { controller.clearFocusPoint() },
                        onCapabilities = {
                            capabilityRows = CapabilityReport.build(getSystemService(CameraManager::class.java))
                        },
                    )
                    capabilityRows?.let { rows ->
                        CapabilityScreen(rows, CapabilityReport.asText(rows)) { capabilityRows = null }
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

    /** 音量下キー＝シャッター（押す＝半押し、離す＝撮影）、音量上キー＝FUNCの開閉 */
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                if (event?.repeatCount == 0) halfPress()
                return true
            }
            KeyEvent.KEYCODE_VOLUME_UP -> {
                if (event?.repeatCount == 0) funcOpen = !funcOpen
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_DOWN -> { fullPress(); return true }
            KeyEvent.KEYCODE_VOLUME_UP -> return true
        }
        return super.onKeyUp(keyCode, event)
    }

    // ------------------------------------------------------------ 設定

    private fun applySettings(s: CameraSettings) {
        settings = s
        controller.settings = s
        renderer.curve = ToneCurve(s.tone)
        renderer.transfer = controller.isp.transfer
        renderer.userEv = s.userEv
        renderer.metering = s.metering
        // M は「設定した露出がそのまま写る」ので、測光でゲインを動かさない
        renderer.fixedGainEv = if (s.mode == ExposureMode.M) CameraController.HEADROOM_EV else null
        glView.requestRender()
    }

    private fun setMode(m: ExposureMode) {
        if (m != ExposureMode.P && !controller.supportsManual) {
            showMessage("この端末はマニュアル露出に対応していません")
            return
        }
        var s = settings.copy(mode = m)
        // Tv / M のシャッター速度を、選べる値に合わせる
        if (m != ExposureMode.P) s = s.copy(shutterNs = nearest(controller.shutterChoices, s.shutterNs))
        applySettings(s)
    }

    /** ホイール（＋−）：FUNC中は選択中の項目、それ以外は P＝露出補正、Tv/M＝シャッター速度 */
    private fun wheel(d: Int) {
        if (funcOpen) {
            val item = funcItems(settings).getOrNull(funcIndex) ?: return
            val next = (item.selected + d).coerceIn(0, item.options.size - 1)
            if (next != item.selected) item.onSelect(next)
            return
        }
        when (settings.mode) {
            ExposureMode.P -> applySettings(settings.copy(userEv = stepEv(settings.userEv, d)))
            ExposureMode.TV, ExposureMode.M -> {
                // ＋で明るく（遅く）する
                val list = controller.shutterChoices
                val i = list.indexOf(nearest(list, settings.shutterNs))
                val j = (i - d).coerceIn(0, list.size - 1)
                applySettings(settings.copy(shutterNs = list[j]))
            }
        }
    }

    private fun wheelLabel(s: CameraSettings): String = when {
        funcOpen -> funcItems(s).getOrNull(funcIndex)?.name ?: ""
        s.mode == ExposureMode.P -> "補正 ${CameraSettings.evLabel(s.userEv)}"
        else -> CameraSettings.shutterLabel(s.shutterNs)
    }

    private fun funcItems(s: CameraSettings): List<FuncItem> {
        val evSteps = (-9..9).map { it / 3f }
        val isoOptions = listOf<Int?>(null) + controller.isoChoices
        return listOf(
            FuncItem("トーン", s.tone.name, ToneParams.PRESETS.map { it.name },
                ToneParams.PRESETS.indexOf(s.tone)) { i -> applySettings(s.copy(tone = ToneParams.PRESETS[i])) },
            FuncItem("露出補正", CameraSettings.evLabel(s.userEv), evSteps.map { CameraSettings.evLabel(it) },
                evSteps.indexOfFirst { kotlin.math.abs(it - s.userEv) < 0.05f }.coerceAtLeast(0)) { i ->
                applySettings(s.copy(userEv = evSteps[i]))
            },
            FuncItem("ISO", s.iso?.toString() ?: "AUTO", isoOptions.map { it?.toString() ?: "AUTO" },
                isoOptions.indexOf(s.iso).coerceAtLeast(0)) { i ->
                if (isoOptions[i] != null && !controller.supportsManual) showMessage("この端末はISO固定に対応していません")
                else applySettings(s.copy(iso = isoOptions[i]))
            },
            FuncItem("WB", s.wb.label, WhiteBalance.entries.map { it.label }, s.wb.ordinal) { i ->
                applySettings(s.copy(wb = WhiteBalance.entries[i]))
            },
            FuncItem("測光", s.metering.label, Metering.entries.map { it.label }, s.metering.ordinal) { i ->
                applySettings(s.copy(metering = Metering.entries[i]))
            },
            FuncItem("ドライブ", s.drive.label, Drive.entries.map { it.label }, s.drive.ordinal) { i ->
                applySettings(s.copy(drive = Drive.entries[i]))
            },
            FuncItem("縦横比", s.aspect.label, Aspect.entries.map { it.label }, s.aspect.ordinal) { i ->
                applySettings(s.copy(aspect = Aspect.entries[i]))
            },
        )
    }

    // ------------------------------------------------------------ シャッター

    private fun halfPress() {
        if (busy || halfJob?.isActive == true) return
        funcOpen = false
        renderer.gainLocked = true
        halfJob = lifecycleScope.launch { controller.halfPress() }
    }

    private fun cancelHalfPress() {
        halfJob?.cancel()
        halfJob = null
        renderer.gainLocked = false
        controller.releaseHalfPress()
    }

    private fun fullPress() {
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
                runCatching { controller.capture(deviceOrientation, renderer.meteredGainEv) }
                    .onSuccess { r ->
                        val ms = System.currentTimeMillis() - t0
                        showMessage("保存しました（${if (r.portrait) "縦" else "横"}位置・$ms ms）")
                    }
                    .onFailure { showMessage("撮影エラー：${it.message}") }
            } finally {
                countdown = null
                halfJob = null
                renderer.gainLocked = false
                busy = false
            }
        }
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

    private fun hasCameraPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    companion object {
        private fun nearest(list: List<Long>, v: Long): Long =
            list.minByOrNull { kotlin.math.abs(kotlin.math.ln(it.toDouble() / v)) } ?: v

        private fun stepEv(ev: Float, d: Int): Float =
            (((ev * 3).roundToInt() + d).coerceIn(-9, 9)) / 3f
    }
}
