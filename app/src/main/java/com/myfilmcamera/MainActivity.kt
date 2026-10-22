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
import com.myfilmcamera.camera.CameraController
import com.myfilmcamera.camera.CapabilityReport
import com.myfilmcamera.render.PreviewRenderer
import com.myfilmcamera.tone.ToneCurve
import com.myfilmcamera.tone.ToneParams
import com.myfilmcamera.ui.CameraScreen
import com.myfilmcamera.ui.CapabilityScreen
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private lateinit var controller: CameraController
    private lateinit var glView: GLSurfaceView
    private lateinit var renderer: PreviewRenderer
    private lateinit var orientationListener: OrientationEventListener

    private var surfaceTexture: SurfaceTexture? = null
    private var resumed = false
    private var permissionAsked = false
    private var openJob: Job? = null
    private var deviceOrientation = OrientationEventListener.ORIENTATION_UNKNOWN

    // 画面の状態
    private var tone by mutableStateOf(ToneParams.STANDARD_NEGA)
    private var userEv by mutableStateOf(0f)
    private var busy by mutableStateOf(false)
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
        glView.setEGLContextClientVersion(3)
        glView.setRenderer(renderer)
        glView.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
        applyToneToPreview()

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
                // プレビュー（GLSurfaceView）は常に表示したままにし、機能確認はその上に重ねる。
                // 画面から外すとGLのサーフェスが作り直され、カメラが開き直しになるため。
                Box(Modifier.fillMaxSize()) {
                    CameraScreen(
                        glView = glView,
                        live = live,
                        tone = tone,
                        userEv = userEv,
                        busy = busy,
                        message = message,
                        onTone = { tone = it; controller.tone = it; applyToneToPreview() },
                        onEv = { userEv = it; controller.userEv = it; applyToneToPreview() },
                        onShutter = { shoot() },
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
        controller.close()
        orientationListener.disable()
        glView.onPause()       // EGLコンテキストとSurfaceTextureはここで失われる
        surfaceTexture = null
        super.onPause()
    }

    override fun onDestroy() {
        controller.release()
        super.onDestroy()
    }

    /** 音量下キー＝シャッター */
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (event?.repeatCount == 0) shoot()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun maybeOpenCamera() {
        val st = surfaceTexture ?: return
        if (!resumed || !hasCameraPermission()) return
        openJob?.cancel()
        openJob = lifecycleScope.launch {
            runCatching { controller.open(st) }
                .onFailure { showMessage(it.message ?: "カメラを開けません") }
        }
    }

    private fun shoot() {
        if (busy) return
        busy = true
        lifecycleScope.launch {
            val t0 = System.currentTimeMillis()
            runCatching { controller.capture(deviceOrientation, renderer.meteredGainEv) }
                .onSuccess { r ->
                    val ms = System.currentTimeMillis() - t0
                    showMessage("保存：${if (r.portrait) "縦" else "横"}位置（端末${r.deviceOrientation}°・回転${r.rotation}°）$ms ms")
                }
                .onFailure { showMessage("撮影エラー：${it.message}") }
            busy = false
        }
    }

    private fun applyToneToPreview() {
        renderer.curve = ToneCurve(controller.tone)
        renderer.transfer = controller.isp.transfer
        renderer.userEv = controller.userEv
        glView.requestRender()
    }

    private fun updatePreviewRotation() {
        val displayDeg = when (display?.rotation) {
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
}
