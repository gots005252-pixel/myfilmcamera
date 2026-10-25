package com.myfilmcamera

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.display.DisplayManager
import android.net.Uri
import android.provider.MediaStore
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.OrientationEventListener
import android.view.Surface
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import com.myfilmcamera.record.BleRole
import com.myfilmcamera.record.BleStatus
import com.myfilmcamera.record.BleTimecodeSync
import com.myfilmcamera.record.GyroLogger
import com.myfilmcamera.record.MicInput
import com.myfilmcamera.record.VideoContainer
import com.myfilmcamera.record.TcMode
import com.myfilmcamera.record.Timecode
import com.myfilmcamera.record.VideoCodec
import com.myfilmcamera.record.VideoConfig
import com.myfilmcamera.record.VideoRecorder
import com.myfilmcamera.render.PreviewRenderer
import com.myfilmcamera.tone.ToneCurve
import com.myfilmcamera.tone.ToneParams
import com.myfilmcamera.ui.CameraScreen
import com.myfilmcamera.ui.GalleryScreen
import com.myfilmcamera.ui.MenuEntry
import com.myfilmcamera.ui.MenuLayout
import com.myfilmcamera.ui.MenuScreen
import com.myfilmcamera.ui.Picto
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
    /** QR・バーコードの読み取り中か、読めた内容（読めたら止めて表示する） */
    private var scanOn by mutableStateOf(false)
    private var scanResult by mutableStateOf<com.myfilmcamera.scan.ScanResult?>(null)
    private var scanInfo by mutableStateOf("")
    private var nrInfo by mutableStateOf("")
    /** 録画中のノイズリダクションの記録（止めたら動画に埋め込む） */
    @Volatile private var nrMeta: com.myfilmcamera.record.NrMetaLog? = null
    private var nrMetaLastMs = 0L

    /** 記録の1行を作る（S = 使っている値、M = 測った値） */
    private fun nrMetaRow(kind: Char, profile: com.myfilmcamera.process.NoiseReduction.Profile?, strength: Float, iso: Int): com.myfilmcamera.record.NrMetaLog.Row? {
        val first = renderer.encoderFirstFrameMs.takeIf { it > 0 } ?: return null
        val l = controller.live.value
        return com.myfilmcamera.record.NrMetaLog.Row(
            kind, (System.currentTimeMillis() - first) / 1000.0, l.physicalId ?: "", l.zoomRatio ?: zoom, renderer.noiseScale,
            iso, l.exposureTimeNs ?: 0L, renderer.meteredGainEv + renderer.expCompEv, strength, controller.ispNoiseReductionOn,
            renderer.tintEstimate, renderer.tintGain, profile, renderer.blackLevel, renderer.darkDesat,
        )
    }
    /** ノイズの測定記録（プレビュー中に貯め、MENU から共有する） */
    private val noiseLog by lazy { com.myfilmcamera.record.NoiseLog(this, version) }
    private val noiseLogSentAction by lazy { "$packageName.NOISE_LOG_SENT" }
    private val noiseLogSentReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: android.content.Intent) {
            noiseLog.confirmSent()
            runOnUiThread { showMessage("ノイズ記録を渡しました（アプリ内の記録は削除）"); menuTick++ }
        }
    }
    /** レンズの校正値（QR で受け取る） */
    private val lensStore by lazy { com.myfilmcamera.lens.LensStore(this) }
    /** 校正の撮影中（保存しない一時的な状態） */
    private var calibrating by mutableStateOf(false)
    private var lastLensCode: String? = null
    private val scanner = com.myfilmcamera.scan.CodeScanner(true) { r ->
        runOnUiThread {
            if (!scanOn || scanResult != null) return@runOnUiThread
            // 校正値の QR：カードは出さずに登録する
            if (com.myfilmcamera.lens.LensProfile.isLensCode(r.text)) {
                if (r.text != lastLensCode) { lastLensCode = r.text; registerLens(r.text) }
                return@runOnUiThread
            }
            scanResult = r
            renderer.scanner = null   // 表示している間は読まない
            window.decorView.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        }
    }

    // 動画
    private var recorder: VideoRecorder? = null
    private var recording by mutableStateOf(false)
    private var recSeconds by mutableStateOf(0)
    private var recTimer: Job? = null
    /** 録画の準備中（カメラの開き直しを待っている） */
    private var recStarting by mutableStateOf(false)
    private var audioAsked = false
    @Volatile private var gyro: GyroLogger? = null
    private var recStartWallMs = 0L
    /** レックランのとき、この録画の開始タイムコード [フレーム] */
    private var recRunStart = 0L
    private var recLevel by mutableStateOf(0f)
    /** 画面に出すタイムコード（動画モードのとき） */
    private var tcText by mutableStateOf<String?>(null)
    private var tcSyncing by mutableStateOf(false)
    /** MENUの表示を作り直すためのきっかけ（同期やマイクの抜き差しのあと） */
    private var menuTick by mutableStateOf(0)

    // Bluetoothでのタイムコード同期
    private lateinit var ble: BleTimecodeSync
    private var bleStatus by mutableStateOf(BleStatus())
    private var pendingBleRole: BleRole? = null

    // プレビューの縦横比（電子手ぶれ補正の動画では 16:9）と電子水準器
    private var texAspect by mutableStateOf(4f / 3f)
    private var levelDeg by mutableStateOf<Float?>(null)
    private val levelListener = object : android.hardware.SensorEventListener {
        override fun onAccuracyChanged(sensor: android.hardware.Sensor?, accuracy: Int) {}
        override fun onSensorChanged(e: android.hardware.SensorEvent) {
            // 重力の向き（上向き）を画面の座標に直し、水平線の傾き [deg] を求める
            val ax = e.values[0]
            val ay = e.values[1]
            val (r, u) = when (displayDeg) {
                90 -> -ay to ax
                270 -> ay to -ax
                180 -> -ax to -ay
                else -> ax to ay
            }
            if (kotlin.math.hypot(r, u) < 3f) { levelDeg = null; return }   // ほぼ水平に置いている
            val deg = Math.toDegrees(kotlin.math.atan2(r, u).toDouble()).toFloat()
            levelDeg = levelDeg?.let { it * 0.8f + deg * 0.2f } ?: deg
        }
    }

    // ズーム
    private var zoom by mutableStateOf(1f)

    // 閲覧
    private var galleryOpen by mutableStateOf(false)
    private var deleteCallback: ((Boolean) -> Unit)? = null

    private val version: String by lazy {
        runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "?"
    }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) maybeOpenCamera() else showMessage("カメラの権限が必要です")
        }

    private val deleteLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
            deleteCallback?.invoke(r.resultCode == RESULT_OK)
            deleteCallback = null
        }

    private val mediaPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { galleryOpen = true }

    private val blePermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
            val role = pendingBleRole ?: return@registerForActivityResult
            if (r.values.all { it }) startBle(role) else {
                pendingBleRole = null
                showMessage("Bluetoothの権限が必要です")
                applySettings(settings.copy(bleRole = BleRole.OFF))
            }
        }

    private val bleEnableLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            val role = pendingBleRole ?: return@registerForActivityResult
            if (ble.enabled) startBle(role) else {
                pendingBleRole = null
                showMessage("Bluetoothがオフのため同期できません")
                applySettings(settings.copy(bleRole = BleRole.OFF))
            }
        }

    private val audioPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            showMessage(if (granted) "録画ボタンをもう一度押すと録画します" else "マイクの権限がないため音なしで録ります。もう一度押してください")
        }

    /** アプリが落ちたときの記録（次に起動したとき知らせ、MENU から送れる） */
    private val crashFile by lazy { java.io.File(filesDir, "last_crash.txt") }

    private fun installCrashLog() {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val sw = java.io.StringWriter()
                e.printStackTrace(java.io.PrintWriter(sw))
                crashFile.writeText("MyFilmCamera $version ${android.os.Build.MODEL} Android ${android.os.Build.VERSION.RELEASE}\n" +
                    java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date()) +
                    " thread=${t.name} recording=$recording settings=$settings\n\n$sw")
            }
            prev?.uncaughtException(t, e)
        }
    }

    private fun shareCrashLog() {
        if (!crashFile.exists()) { showMessage("停止の記録はありません"); return }
        val dir = java.io.File(cacheDir, "share").apply { mkdirs() }
        val f = java.io.File(dir, "crash_${System.currentTimeMillis()}.txt")
        crashFile.copyTo(f, overwrite = true)
        val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.files", f)
        val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(android.content.Intent.EXTRA_STREAM, uri)
            putExtra(android.content.Intent.EXTRA_TEXT, "MyFilmCamera $version の停止の記録")
            clipData = android.content.ClipData.newRawUri(f.name, uri)
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { startActivity(android.content.Intent.createChooser(send, "停止の記録を送る").addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
            .onFailure { showMessage("共有できません") }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installCrashLog()
        lifecycleScope.launch {
            delay(2000)
            if (crashFile.exists()) showMessage("前回アプリが停止しました。MENU の「停止の記録」から送れます")
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        controller = CameraController(this)
        controller.lensProfiles = lensStore.profiles
        ble = BleTimecodeSync(this)
        // 外部マイクの抜き差しで MENU の表示を更新する
        getSystemService(android.media.AudioManager::class.java)?.registerAudioDeviceCallback(object : android.media.AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out android.media.AudioDeviceInfo>?) { menuTick++ }
            override fun onAudioDevicesRemoved(removed: Array<out android.media.AudioDeviceInfo>?) { menuTick++ }
        }, null)
        lifecycleScope.launch { ble.status.collect { bleStatus = it } }

        glView = GLSurfaceView(this)
        renderer = PreviewRenderer(glView) { st ->
            surfaceTexture = st
            maybeOpenCamera()
        }
        renderer.onMeter = { mean, hi -> controller.onMeter(mean, hi) }
        controller.onSensorResult = { ts, t, iso, boost -> renderer.onSensorResult(ts, t, iso, boost) }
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
        // 前回の Bluetooth 同期を続ける（権限があり、Bluetooth がオンのとき）
        if (loaded.bleRole != BleRole.OFF && blePermissions().all { hasPermission(it) } && ble.enabled) ble.start(loaded.bleRole)

        orientationListener = object : OrientationEventListener(this) {
            override fun onOrientationChanged(orientation: Int) { deviceOrientation = orientation }
        }
        // 動画モードのタイムコード表示と、録画中の音の大きさ
        androidx.core.content.ContextCompat.registerReceiver(
            this, noiseLogSentReceiver, android.content.IntentFilter(noiseLogSentAction),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        renderer.onNoiseSample = { n ->
            noiseLog.append(noiseLine(n))
            nrMeta?.let { m -> nrMetaRow('M', n.profile, n.strength, n.iso)?.let(m::add) }
        }
        // 覚えたノイズ（カメラ・ISO・ISP の NR ごと）を読み込み、更新されたら保存する
        val learnedPrefs = getSharedPreferences("noise_learned_v2", MODE_PRIVATE)   // v2：粗い帯域を縮めて分ける方式の値
        renderer.seedLearned(learnedPrefs.all.mapNotNull { (k, v) ->
            (v as? String)?.let { com.myfilmcamera.process.NoiseReduction.decode(it) }?.let { k to it }
        }.toMap())
        renderer.onLearned = { k, p -> learnedPrefs.edit().putString(k, com.myfilmcamera.process.NoiseReduction.encode(p)).apply() }
        lifecycleScope.launch {
            while (true) {
                val s = settings
                tcText = if (s.tcMode != TcMode.OFF && !galleryOpen) Timecode.format(tcNow(s), s.videoFps) else null
                recLevel = recorder?.level()?.let { maxOf(it, recLevel * 0.85f) } ?: 0f
                // タッチAFの位置で測光する（AF枠と連動）
                renderer.meterPoint = controller.live.value.afPoint
                renderer.sensorIso = controller.live.value.iso ?: 0
                // ノイズリダクションの間隔は、要求した倍率ではなく映像に実際にかかっている倍率に合わせる
                renderer.noiseScale = com.myfilmcamera.process.NoiseReduction.noiseScale(
                    controller.live.value.zoomRatio ?: controller.zoomRatio, controller.zoomRange.lower)
                renderer.noiseSource = controller.live.value.physicalId ?: ""
                renderer.ispNr = controller.ispNoiseReductionOn
                renderer.lens = controller.previewLens
                renderer.extraGainEv = controller.residualEv
                renderer.shading = controller.shadingMap
                nrInfo = renderer.nrDebug + (if (controller.ispNoiseReductionOn) " ISP-NR" else "") +
                    String.format(java.util.Locale.US, " ／描画 %.0fms・間隔 %.0fms", renderer.frameMs, renderer.frameIntervalMs) +
                    (if (developing > 0) " ／現像中 $developing" else "") +
                    (if (calibrating) " ／校正撮影 カメラ${controller.live.value.physicalId ?: "-"}・" +
                        String.format(java.util.Locale.US, "%.2f倍", controller.live.value.zoomRatio ?: zoom) + "・本体の歪み補正 " +
                        when (controller.lastDistortionMode) { null -> "不明"; android.hardware.camera2.CameraMetadata.DISTORTION_CORRECTION_MODE_OFF -> "切"; else -> "入（切れていない）" } else if (controller.previewLens != null) " ／歪み:校正値" else "")
                if (scanOn) scanInfo = "${scanner.engine}・${scanner.attempts}"
                // 録画中：使っている値を 1/4 秒ごとに記録
                nrMeta?.let { m ->
                    val now = System.currentTimeMillis()
                    if (now - nrMetaLastMs >= 250) {
                        nrMetaLastMs = now
                        nrMetaRow('S', renderer.noiseProfile, renderer.noiseStrength, controller.live.value.iso ?: 0)?.let(m::add)
                    }
                }
                delay(40)
            }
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
                        dialTarget = volumeTarget(),
                        wheelTarget = wheelTarget(settings),
                        aeLockOn = aeLockOn,
                        busy = busy,
                        recording = recording,
                        recSeconds = recSeconds,
                        timecode = tcText,
                        texAspect = texAspect,
                        levelDeg = if (settings.disp == Disp.FULL) levelDeg else null,
                        zoom = zoom,
                        zoomMin = controller.zoomRange.lower,
                        zoomMax = controller.zoomRange.upper,
                        onPinch = { f -> applyZoom(zoom * f) },
                        recLevel = recLevel,
                        micLabel = micLabel(),
                        countdown = countdown,
                        message = message,
                        onFuncItem = { i -> funcIndex = i; funcOpen = true },
                        onFuncSet = { funcOpen = !funcOpen },
                        onDisp = {
                            val all = Disp.entries
                            applySettings(settings.copy(disp = all[(all.indexOf(settings.disp) + 1) % all.size]))
                        },
                        onMode = { m -> setMode(m) },
                        onRec = { toggleRec() },
                        onPlayback = { openGallery() },
                        onNega = {
                            applySettings(settings.copy(nega = !settings.nega))
                            showMessage(if (settings.nega) "ネガ：オン" else "ネガ：オフ")
                        },
                        onMono = {
                            applySettings(settings.copy(mono = !settings.mono))
                            showMessage(if (settings.mono) "モノクロ：オン" else "モノクロ：オフ")
                        },
                        onZoomSet = { z -> applyZoom(z) },
                        onEvSet = { ev -> if (!recording || settings.video) applySettings(settings.copy(userEv = ev)) },
                        onDialTarget = { t -> selectDialTarget(t) },
                        onWheelStep = { d -> wheel(d) },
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
                        scanOn = scanOn,
                        scanResult = scanResult,
                        scanInfo = scanInfo,
                        nrInfo = nrInfo,
                        onScan = { setScan(!scanOn) },
                        onScanAction = { onScanAction(it) },
                    )
                    if (menuOpen) {
                        key(menuTick) {
                            MenuScreen(menuLayout(settings), version) { menuOpen = false }
                        }
                    }
                    if (galleryOpen) {
                        GalleryScreen(version, requestDelete = { uri, cb -> requestDelete(uri, cb) }) { closeGallery() }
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
        getSystemService(android.hardware.SensorManager::class.java)?.let { sm ->
            (sm.getDefaultSensor(android.hardware.Sensor.TYPE_GRAVITY) ?: sm.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER))
                ?.let { sm.registerListener(levelListener, it, android.hardware.SensorManager.SENSOR_DELAY_UI) }
        }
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
        getSystemService(android.hardware.SensorManager::class.java)?.unregisterListener(levelListener)
        glView.onPause()       // EGLコンテキストとSurfaceTextureはここで失われる
        surfaceTexture = null
        settings.save(this)
        super.onPause()
    }

    // ------------------------------------------------------------ QR・バーコード

    private fun setScan(on: Boolean) {
        scanOn = on
        scanResult = null
        funcOpen = false
        renderer.scanner = if (on) scanner else null
        // ピントは画面中央の自動追従に戻す（タッチAFで固定していると近くのコードがぼける）
        if (on) controller.clearFocusPoint()
    }

    private fun onScanAction(a: com.myfilmcamera.ui.ScanAction) {
        val r = scanResult ?: return
        when (a) {
            com.myfilmcamera.ui.ScanAction.OPEN -> runCatching {
                startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(r.text.trim())))
            }.onFailure { showMessage("開けるアプリがありません") }
            com.myfilmcamera.ui.ScanAction.COPY -> {
                getSystemService(android.content.ClipboardManager::class.java)
                    ?.setPrimaryClip(android.content.ClipData.newPlainText(r.label, r.text))
                showMessage("コピーしました")
            }
            com.myfilmcamera.ui.ScanAction.SHARE -> runCatching {
                val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(android.content.Intent.EXTRA_TEXT, r.text)
                }
                startActivity(android.content.Intent.createChooser(send, null))
            }
            com.myfilmcamera.ui.ScanAction.CLOSE -> {
                // 次のコードを読めるようにする
                scanResult = null
                renderer.scanner = scanner
            }
        }
    }

    /** 記録の1行（列は NoiseLog.COLUMNS） */
    private fun noiseLine(n: com.myfilmcamera.render.PreviewRenderer.NoiseSample): String {
        val l = controller.live.value
        val p = n.profile
        fun f(v: Float) = if (v.isNaN()) "" else String.format(java.util.Locale.US, "%.3f", v)
        fun lsb(a: FloatArray?, k: Int) = a?.getOrNull(k)?.let { f(it * 255f) } ?: ""
        return buildList {
            add(System.currentTimeMillis().toString()); add(n.cam.ifEmpty { "-" })
            add(f(l.zoomRatio ?: zoom)); add(f(n.scale)); add(n.iso.toString()); add((l.exposureTimeNs ?: 0L).toString())
            add(f(n.gainEv)); add(f(n.meanEv)); add(f(n.strength)); add(f(n.tint)); add(f(p.radial))
            for (k in 0 until 6) add(lsb(p.rawLuma ?: p.luma, k))
            for (k in 0 until 6) add(lsb(p.chroma, k))
            for (k in 0 until 4) add(lsb(p.binSigma, k))
            for (k in 0 until 4) add((p.binCount?.getOrNull(k) ?: 0).toString())
            add(n.width.toString()); add(n.height.toString()); add(if (controller.ispNoiseReductionOn) "1" else "0")
        }.joinToString(",")
    }

    /** ノイズの記録を共有する。共有先が選ばれたら、送った分を消す */
    private var dualTesting by mutableStateOf(false)

    /** 2眼テスト：いつものカメラを閉じて超広角・標準を同時に流し、結果を共有する */
    private fun runDualProbe() {
        if (recording || dualTesting) return
        dualTesting = true
        menuTick++
        showMessage("2眼テスト中（数秒、プレビューが止まります）")
        openJob?.cancel()
        lifecycleScope.launch {
            controller.close()
            val r = runCatching {
                withContext(kotlinx.coroutines.Dispatchers.Default) { com.myfilmcamera.camera.DualProbe(this@MainActivity, controller.cameraId).run() }
            }
            dualTesting = false
            menuTick++
            maybeOpenCamera()
            r.onFailure { showMessage("2眼テストに失敗：${it.message}") }
            r.onSuccess { res ->
                showMessage(res.summary)
                val uris = ArrayList(res.files.map { androidx.core.content.FileProvider.getUriForFile(this@MainActivity, "$packageName.files", it) })
                val send = android.content.Intent(android.content.Intent.ACTION_SEND_MULTIPLE).apply {
                    type = "*/*"
                    putParcelableArrayListExtra(android.content.Intent.EXTRA_STREAM, uris)
                    putExtra(android.content.Intent.EXTRA_TEXT, "MyFilmCamera $version の2眼テスト（${res.summary}）")
                    clipData = android.content.ClipData.newRawUri("dual", uris.first()).also { c -> uris.drop(1).forEach { c.addItem(android.content.ClipData.Item(it)) } }
                    addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                runCatching { startActivity(android.content.Intent.createChooser(send, "2眼テストの結果を送る").addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
                    .onFailure { showMessage("共有できません") }
            }
        }
    }

    private fun shareNoiseLog() {
        lifecycleScope.launch {
            val file = withContext(kotlinx.coroutines.Dispatchers.IO) { noiseLog.prepareShare() }
            if (file == null) { showMessage("ノイズの記録がまだありません"); return@launch }
            val uri = androidx.core.content.FileProvider.getUriForFile(this@MainActivity, "$packageName.files", file)
            val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type = "text/csv"
                putExtra(android.content.Intent.EXTRA_STREAM, uri)
                putExtra(android.content.Intent.EXTRA_SUBJECT, file.name)
                putExtra(android.content.Intent.EXTRA_TEXT, "MyFilmCamera $version のノイズ測定記録（${file.name}）")
                // 共有先に読む許可を確実に渡す（ClipData にも載せる）
                clipData = android.content.ClipData.newRawUri(file.name, uri)
                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val sent = android.app.PendingIntent.getBroadcast(
                this@MainActivity, 0, android.content.Intent(noiseLogSentAction).setPackage(packageName),
                android.app.PendingIntent.FLAG_MUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val chooser = android.content.Intent.createChooser(send, "ノイズの記録を送る", sent.intentSender)
                .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            runCatching { startActivity(chooser) }
                .onFailure { showMessage("共有できません") }
        }
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(noiseLogSentReceiver) }
        scanner.close()
        ble.stop()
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
        if (galleryOpen) return super.onKeyDown(keyCode, event)   // 閲覧中は音量キーを音量に使う
        when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> { dial(+1, haptic = true); return true }
            KeyEvent.KEYCODE_VOLUME_DOWN -> { dial(-1, haptic = true); return true }
            KeyEvent.KEYCODE_CAMERA -> { if (event?.repeatCount == 0) halfPress(); return true }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (galleryOpen) return super.onKeyUp(keyCode, event)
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
        controller.lensFix = e.lensFix
        controller.appNr = e.appNr
        renderer.nrEnabled = e.appNr
        renderer.tone = e.toneApplied
        renderer.transfer = controller.isp.transfer
        renderer.userEv = e.userEv
        renderer.metering = e.metering
        // 電子手ぶれ補正・高画素は流れのサイズが変わるので、カメラを開き直す
        if (!recording && controller.needsReopen(e)) maybeOpenCamera()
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
        showAssignment()
    }

    /**
     * 音量キーの初期の割り当て（右上の露出表示をタップすると変えられる）。
     * ダイヤルはモードの主な設定（wheelTarget）を受け持つので、音量キーはもう一方を受け持つ。
     */
    private fun defaultDialTarget(m: ExposureMode) = when (m) {
        ExposureMode.P -> DialTarget.EV
        ExposureMode.TV -> DialTarget.SHUTTER   // Tv はダイヤルも音量キーもシャッター速度（露出補正はゲージのタッチで）
    }

    /** ダイヤル（コントロールホイール）の割り当て：P＝露出補正、Tv・M＝シャッター速度、動画＝露出補正 */
    private fun wheelTarget(s: CameraSettings): DialTarget = when {
        s.mode == ExposureMode.P -> DialTarget.EV
        else -> DialTarget.SHUTTER
    }

    private fun targetLabel(t: DialTarget) = when (t) {
        DialTarget.EV -> "露出補正"
        DialTarget.SHUTTER -> "シャッター速度"
        DialTarget.ISO -> "ISO"
    }

    /** 音量キーで動かす項目：P と動画は露出補正に固定、Tv・M は露出表示で選んだ項目 */
    private fun volumeTarget(): DialTarget =
        if (settings.mode == ExposureMode.P) DialTarget.EV else dialTarget

    /** いまの割り当てを知らせる */
    private fun showAssignment() {
        val vol = volumeTarget()
        showMessage("ダイヤル：${targetLabel(wheelTarget(settings))}　音量キー：${targetLabel(vol)}")
    }

    /** ダイヤルを回した：FUNC中は値、それ以外はモードの主な設定 */
    private fun wheel(d: Int) {
        if (menuOpen) return
        if (funcOpen) { dial(d, haptic = false); return }
        adjust(wheelTarget(settings), d)
    }

    private fun selectDialTarget(t: DialTarget) {
        when {
            settings.mode == ExposureMode.P && t != DialTarget.EV ->
                showMessage("P はダイヤル・音量キーとも露出補正です（ISOは FUNC で）")
            t == DialTarget.SHUTTER && settings.mode == ExposureMode.P ->
                showMessage("シャッター速度は Tv で設定します")
            else -> { dialTarget = t; showMessage("音量キー：${targetLabel(t)}") }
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
            WheelDir.UP -> { dialTarget = DialTarget.EV; showMessage("音量キー：露出補正") }
            WheelDir.RIGHT -> openAt("ホワイトバランス")
            WheelDir.DOWN -> if (!settings.video) openAt("セルフタイマー")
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
        adjust(volumeTarget(), d)
    }

    /** 露出の設定を d 目盛り動かす。＋で明るく */
    private fun adjust(target: DialTarget, d: Int) {
        when (target) {
            DialTarget.EV -> applySettings(settings.copy(userEv = stepEv(settings.userEv, d)))
            DialTarget.SHUTTER -> if (settings.mode != ExposureMode.P) {
                // 長い順。動画では1コマより長い速度は選べない
                val list = controller.shutterChoices.let { l -> if (settings.video) l.filter { it <= settings.frameNs + 1_000_000L }.ifEmpty { l } else l }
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
        val isoOptions = listOf<Int?>(null) + controller.isoChoices
        return listOfNotNull(
            FuncItem("スタイル", "", s.tone.name, ToneParams.PRESETS.map { it.name },
                ToneParams.PRESETS.indexOf(s.tone), icon = Picto.STYLE, optionIcons = ToneParams.PRESETS.map { styleIcon(it) }) { i ->
                applySettings(s.copy(tone = ToneParams.PRESETS[i]))
            },
            FuncItem("ISO感度", "ISO", s.iso?.toString() ?: "AUTO", isoOptions.map { it?.toString() ?: "AUTO" },
                isoOptions.indexOf(s.iso).coerceAtLeast(0)) { i ->
                if (isoOptions[i] != null && !controller.supportsManual) showMessage("この端末はISO固定に対応していません")
                else applySettings(s.copy(iso = isoOptions[i]))
            },
            FuncItem("ホワイトバランス", "WB", s.wb.label, WhiteBalance.entries.map { it.label }, s.wb.ordinal) { i ->
                applySettings(s.copy(wb = WhiteBalance.entries[i]))
            },
            FuncItem("測光", "", s.metering.label, Metering.entries.map { it.label }, s.metering.ordinal, icon = Picto.METER) { i ->
                applySettings(s.copy(metering = Metering.entries[i]))
            },
            if (s.video) null else FuncItem("セルフタイマー", "", s.drive.label, Drive.entries.map { it.label }, s.drive.ordinal, icon = Picto.TIMER) { i ->
                applySettings(s.copy(drive = Drive.entries[i]))
            },
            if (s.video) null else FuncItem("縦横比", "", s.aspect.label, Aspect.entries.map { it.label }, s.aspect.ordinal, icon = Picto.ASPECT) { i ->
                applySettings(s.copy(aspect = Aspect.entries[i]))
            },
        )
    }

    /**
     * MENU：動画（映像・音声）・タイムコード・写真の画素数。撮影の設定は FUNC、閲覧は再生ボタンにある。
     * 行の名前はピクトグラム、選択肢は短い文字にする。
     */
    private fun menuLayout(s: CameraSettings): MenuLayout {
        val fpsList = controller.videoFpsChoices
        val mbps = listOf(20, 40)
        val mics = VideoRecorder.externalMics(this)
        val raw = VideoRecorder.supportsRawAudio(this)
        fun set(f: (CameraSettings) -> CameraSettings) { if (!recording) applySettings(f(settings)) }
        fun item(options: List<String>, selected: Int, onSelect: (Int) -> Unit) = FuncItem("", "", "", options, selected, onSelect = onSelect)
        val synced = Timecode.syncedAt(this)
        val onOff = listOf("オン", "オフ")

        val left = buildList {
            // 動画
            add(MenuEntry.Choice(Picto.FPS, "コマ数", item(fpsList.map { "${it}p" }, fpsList.indexOf(s.videoFps).coerceAtLeast(0)) { i ->
                set { it.copy(videoFps = fpsList[i]) }
            }))
            add(MenuEntry.Choice(Picto.QUALITY, "画質", item(mbps.map { "${it}M" }, mbps.indexOf(s.videoMbps).coerceAtLeast(0)) { i ->
                set { it.copy(videoMbps = mbps[i]) }
            }))
            add(MenuEntry.Choice(Picto.CODEC, "圧縮", item(VideoCodec.entries.map { it.label }, s.videoCodec.ordinal) { i ->
                set { it.copy(videoCodec = VideoCodec.entries[i]) }
            }))
            add(MenuEntry.Choice(Picto.FILE, "形式", item(VideoContainer.entries.map { it.label }, s.container.ordinal) { i ->
                set { it.copy(container = VideoContainer.entries[i]) }
            }))
            add(MenuEntry.Choice(Picto.STAB, "手ぶれ", item(onOff, if (s.eis && controller.supportsEis) 0 else 1) { i ->
                set { it.copy(eis = i == 0) }
            }, enabled = controller.supportsEis))
            add(MenuEntry.Choice(Picto.GYRO, "ジャイロ", item(onOff, if (s.gyro) 0 else 1) { i ->
                set { it.copy(gyro = i == 0) }
            }))
            add(MenuEntry.Divider)
            // 音声：なし／自動／内蔵／外部（録音のオン・オフとマイクの選択を1行に）
            add(MenuEntry.Choice(Picto.MIC, "録音", item(listOf("なし") + MicInput.entries.map { it.label }, if (!s.audio) 0 else s.mic.ordinal + 1) { i ->
                if (i == 0) set { it.copy(audio = false) }
                else {
                    set { it.copy(audio = true, mic = MicInput.entries[i - 1]) }
                    if (!hasPermission(Manifest.permission.RECORD_AUDIO)) audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            }))
            add(MenuEntry.Choice(Picto.WAVE, "音処理", item(listOf("標準", "なし"), if (s.rawAudio && raw) 1 else 0) { i ->
                set { it.copy(rawAudio = i == 1) }
            }, enabled = s.audio && raw))
        }

        val right = buildList {
            // タイムコード
            add(MenuEntry.Choice(Picto.CLOCK, "TC", item(TcMode.entries.map { it.label }, s.tcMode.ordinal) { i ->
                set { it.copy(tcMode = TcMode.entries[i]) }
            }))
            add(MenuEntry.Choice(Picto.BT, "BT同期", item(BleRole.entries.map { it.label }, s.bleRole.ordinal) { i ->
                setBleRole(BleRole.entries[i])
            }, enabled = ble.available && !recording))
            add(MenuEntry.Buttons(Picto.NET, "時刻同期", listOf((if (tcSyncing) "同期中" else "同期") to { syncTimecode() }), enabled = !tcSyncing))
            add(MenuEntry.Buttons(Picto.RESET, "レックラン", listOf("0に戻す" to {
                Timecode.resetRecRun(this@MainActivity); menuTick++; showMessage("レックランを 00:00:00:00 に戻しました")
            }), enabled = !recording))
            add(MenuEntry.Divider)
            // 写真
            val hr = controller.highResCaptureSize
            add(MenuEntry.Choice(
                Picto.PHOTO, "画素数",
                item(listOf("標準") + listOfNotNull(hr?.let { String.format(java.util.Locale.US, "%.0fMP", it.width * it.height / 1e6) }),
                    if (s.highRes && hr != null) 1 else 0) { i -> set { it.copy(highRes = i == 1) } },
                enabled = hr != null,
            ))
            add(MenuEntry.Divider)
            // レンズの歪み：実測の校正値で直すか、本体の補正のままか。校正の撮影
            val nLens = lensStore.profiles.size
            add(MenuEntry.Choice(Picto.LENS, "歪み補正", item(listOf("校正値", "本体"), if (s.lensFix && nLens > 0) 0 else 1) { i ->
                set { it.copy(lensFix = i == 0) }
            }, enabled = nLens > 0))
            add(MenuEntry.Choice(Picto.LENS, "校正撮影", item(onOff, if (calibrating) 0 else 1) { i ->
                toggleCalibration(i == 0)
            }, enabled = !recording))
            add(MenuEntry.Buttons(Picto.SHARE, "校正写真", listOf("送る（${calibPhotoCount()}枚）" to { shareCalibPhotos() }),
                enabled = !recording))
            add(MenuEntry.Buttons(Picto.RESET, "校正値", listOf("消す（${nLens}台）" to {
                lensStore.clear(); controller.lensProfiles = emptyMap(); menuTick++; showMessage("レンズの校正値を消しました")
            }), enabled = nLens > 0))
            add(MenuEntry.Buttons(Picto.LENS, "2眼テスト", listOf((if (dualTesting) "実行中" else "実行して送る") to { runDualProbe() }),
                enabled = !recording && !dualTesting))
            add(MenuEntry.Divider)
            // ノイズの測定記録：プレビュー中に貯めたものを共有（送ったら消す）
            add(MenuEntry.Choice(Picto.QUALITY, "NR", item(listOf("アプリ＋本体", "本体のみ"), if (s.appNr) 0 else 1) { i ->
                applySettings(settings.copy(appNr = i == 0))
            }))
            add(MenuEntry.Buttons(Picto.SHARE, "ノイズ記録", listOf("送る（${noiseLog.count}件）" to { shareNoiseLog() })))
            add(MenuEntry.Buttons(Picto.SHARE, "停止の記録", listOf((if (crashFile.exists()) "送る（あり）" else "なし") to { shareCrashLog() }),
                enabled = crashFile.exists()))
        }

        // 状態（右端の列に出す）
        val status = listOf(
            "レンズ校正" to (lensStore.profiles.values.sortedBy { it.cam }.joinToString("、") { "カメラ${it.cam}（${it.summary()}）" }
                .ifEmpty { "なし（本体の補正）" } + if (calibrating) "・校正撮影中" else ""),
            "外部マイク" to (if (mics.isEmpty()) "未接続" else mics.joinToString("、") { it.productName?.toString()?.ifBlank { null } ?: "USB/有線" }),
            "BT同期" to (if (!ble.available) "非対応" else bleStatus.text.ifEmpty { "オフ" }),
            "時刻のずれ" to (if (synced == 0L) "未同期" else
                "${String.format(java.util.Locale.US, "%+.3f", Timecode.offsetMs(this@MainActivity) / 1000.0)}秒（${Timecode.syncSource(this@MainActivity)}・" +
                    java.text.SimpleDateFormat("M/d HH:mm", java.util.Locale.JAPAN).format(java.util.Date(synced)) + "）"),
        )
        return MenuLayout(left, right, status, controller.sensorInfo)
    }

    /** 校正写真（MFC_CAL_…）の元のファイルを探す */
    private fun calibPhotos(): List<Pair<String, android.net.Uri>> {
        val out = mutableListOf<Pair<String, android.net.Uri>>()
        val col = android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        runCatching {
            contentResolver.query(col, arrayOf(android.provider.MediaStore.Images.Media._ID, android.provider.MediaStore.Images.Media.DISPLAY_NAME),
                "${android.provider.MediaStore.Images.Media.DISPLAY_NAME} LIKE ?", arrayOf("MFC_CAL_%"), null)?.use { c ->
                while (c.moveToNext()) out += c.getString(1) to android.content.ContentUris.withAppendedId(col, c.getLong(0))
            }
        }
        return out.sortedBy { it.first }
    }

    private fun calibPhotoCount(): Int = calibPhotos().size

    /** 校正写真を名前・元の画素のまま zip にまとめて共有する（写真として送ると縮小され、名前も消えるため） */
    private fun shareCalibPhotos() {
        lifecycleScope.launch {
            val zip = withContext(kotlinx.coroutines.Dispatchers.IO) {
                val list = calibPhotos()
                if (list.isEmpty()) return@withContext null
                val dir = java.io.File(cacheDir, "share").apply { mkdirs() }
                val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
                val f = java.io.File(dir, "mfc_calib_${android.os.Build.MODEL.replace(' ', '-')}_$stamp.zip")
                java.util.zip.ZipOutputStream(f.outputStream().buffered()).use { z ->
                    z.setLevel(java.util.zip.Deflater.NO_COMPRESSION)
                    for ((name, uri) in list) {
                        contentResolver.openInputStream(uri)?.use { input ->
                            z.putNextEntry(java.util.zip.ZipEntry(name)); input.copyTo(z); z.closeEntry()
                        }
                    }
                    z.putNextEntry(java.util.zip.ZipEntry("info.txt"))
                    z.write(("app=$version device=${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}\n" +
                        controller.sensorInfo.joinToString("\n") { "${it.first}: ${it.second}" } + "\n").toByteArray())
                    z.closeEntry()
                }
                f
            }
            if (zip == null) { showMessage("校正写真がありません（校正撮影で撮った写真が対象）"); return@launch }
            val uri = androidx.core.content.FileProvider.getUriForFile(this@MainActivity, "$packageName.files", zip)
            val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type = "application/zip"
                putExtra(android.content.Intent.EXTRA_STREAM, uri)
                putExtra(android.content.Intent.EXTRA_TEXT, "MyFilmCamera $version の校正写真（${zip.name}）")
                clipData = android.content.ClipData.newRawUri(zip.name, uri)
                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            runCatching { startActivity(android.content.Intent.createChooser(send, "校正写真を送る").addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
                .onFailure { showMessage("共有できません") }
        }
    }

    /** 校正の撮影の入り切り。本体の歪み補正・手ぶれ補正を切り、写真はセンサーの向き・4:3 の全面で保存する */
    private fun toggleCalibration(on: Boolean) {
        calibrating = on
        controller.calibration = on
        if (on) applyZoom(zoom)   // 最も広角か 1.0倍 に合わせる
        menuTick++
        showMessage(if (on) "校正撮影：倍率は最も広角と1.0倍だけ。ズームせず近づいて、角度を変えて各15枚ほど"
            else "校正撮影を終えました")
    }

    /** QR で読んだ校正値を登録する */
    private fun registerLens(text: String) {
        val p = com.myfilmcamera.lens.LensProfile.parse(text)
        when {
            p == null -> showMessage("校正値を読めません（形が違います）")
            !lensStore.put(p) -> showMessage("別の機種（${p.device}）の校正値です")
            else -> {
                controller.lensProfiles = lensStore.profiles
                if (!settings.lensFix) applySettings(settings.copy(lensFix = true))
                window.decorView.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                showMessage("カメラ${p.cam} の校正値を登録しました（${p.summary()}）")
                menuTick++
            }
        }
    }

    private fun syncTimecode() {
        if (tcSyncing) return
        tcSyncing = true
        lifecycleScope.launch {
            runCatching { Timecode.syncWithNetwork(this@MainActivity) }
                .onSuccess { showMessage(String.format(java.util.Locale.US, "同期しました（ずれ %+.3f 秒）", it / 1000.0)) }
                .onFailure { showMessage("同期できません：ネットワークを確認してください") }
            tcSyncing = false
            menuTick++
        }
    }

    /** いまのタイムコード [フレーム] */
    private fun tcNow(s: CameraSettings): Long = when (s.tcMode) {
        TcMode.OFF -> 0L
        TcMode.TOD -> Timecode.todFrames(Timecode.nowMs(this), s.videoFps)
        TcMode.REC_RUN -> if (recording) recRunStart + (System.currentTimeMillis() - recStartWallMs) * s.videoFps / 1000
            else Timecode.recRunMs(this) * s.videoFps / 1000
    }

    /** 状態表示に出すマイク（動画で、外部マイクを使うときだけ） */
    private fun micLabel(): String? {
        val s = settings
        if (!s.audio || s.mic == MicInput.BUILTIN) return null
        return if (VideoRecorder.externalMics(this).isNotEmpty()) "外部マイク" else if (s.mic == MicInput.EXTERNAL) "外部マイクなし" else null
    }

    /** スタイルのピクトグラム */
    private fun styleIcon(t: ToneParams): Picto = com.myfilmcamera.ui.styleIconOf(t.id)

    // ------------------------------------------------------------ Bluetooth同期

    private fun blePermissions() = listOf(
        Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE,
    )

    private fun setBleRole(r: BleRole) {
        if (r == BleRole.OFF) {
            pendingBleRole = null
            ble.stop()
            applySettings(settings.copy(bleRole = BleRole.OFF))
            return
        }
        applySettings(settings.copy(bleRole = r))
        pendingBleRole = r
        val need = blePermissions().filter { !hasPermission(it) }
        if (need.isNotEmpty()) blePermissionLauncher.launch(need.toTypedArray()) else startBle(r)
    }

    private fun startBle(r: BleRole) {
        if (!ble.enabled) {
            pendingBleRole = r
            bleEnableLauncher.launch(android.content.Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE))
            return
        }
        pendingBleRole = null
        ble.start(r)
        if (r == BleRole.CLIENT && settings.tcMode != TcMode.TOD) applySettings(settings.copy(tcMode = TcMode.TOD))
    }

    // ------------------------------------------------------------ ズーム

    private fun applyZoom(z: Float) {
        // 校正撮影では、各レンズの全面が写る倍率（最も広角・1.0倍）だけにする（倍率が混ざると校正できない）
        controller.zoomRatio = if (calibrating) (if (z < 0.95f) controller.zoomRange.lower else 1f) else z
        zoom = controller.zoomRatio
    }


    // ------------------------------------------------------------ 閲覧

    private fun openGallery() {
        if (recording) { showMessage("録画中は開けません"); return }
        menuOpen = false
        funcOpen = false
        openJob?.cancel()
        controller.close()          // 見ている間はカメラを止める
        val need = listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO).filter { !hasPermission(it) }
        if (need.isEmpty()) galleryOpen = true else mediaPermissionLauncher.launch(need.toTypedArray())
    }

    private fun closeGallery() {
        galleryOpen = false
        maybeOpenCamera()
    }

    private fun requestDelete(uri: Uri, cb: (Boolean) -> Unit) {
        runCatching {
            val pi = MediaStore.createDeleteRequest(contentResolver, listOf(uri))
            deleteCallback = cb
            deleteLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
        }.onFailure { cb(false) }
    }

    // ------------------------------------------------------------ シャッター

    private fun halfPress() {
        if (recording || recStarting || menuOpen || galleryOpen) return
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

    /** 裏で現像中の写真（同時に2枚まで） */
    private val developSlots = kotlinx.coroutines.sync.Semaphore(2)
    private var developing by mutableStateOf(0)

    private fun fullPress() {
        if (menuOpen || galleryOpen) return
        if (recording || recStarting) return      // 録画中はシャッターを使わない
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
                // 現像中の写真が多いときは待つ（メモリを使いすぎないように）
                developSlots.acquire()
                val t0 = System.currentTimeMillis()
                val shot = runCatching { controller.capture(deviceOrientation, renderer.meteredGainEv, renderer.curve, renderer.tintGain,
                    renderer.blackLevel, renderer.darkDesat, renderer.shading) }
                shot.onFailure {
                    developSlots.release()
                    showMessage(if (it is OutOfMemoryError) "メモリが足りません。MENUで記録画素数を標準にしてください" else "撮影エラー：${it.message}")
                }
                // 撮れたらすぐ次を撮れるようにし、現像（ノイズリダクション・トーン・保存）は裏で行う
                shot.onSuccess { sh ->
                    developing++
                    lifecycleScope.launch {
                        try {
                            runCatching { sh.develop() }
                                .onSuccess { r ->
                                    val ms = System.currentTimeMillis() - t0
                                    showMessage("保存しました（${if (r.portrait) "縦" else "横"}位置・$ms ms：${r.timing}）")
                                }
                                .onFailure {
                                    showMessage(if (it is OutOfMemoryError) "メモリが足りません。MENUで記録画素数を標準にしてください" else "保存エラー：${it.message}")
                                }
                        } finally {
                            developing--
                            developSlots.release()
                        }
                    }
                }
            } finally {
                countdown = null
                halfJob = null
                renderer.gainLocked = aeLockOn
                busy = false
            }
        }
    }

    // ------------------------------------------------------------ 動画

    /**
     * 録画ボタン：押すたびに開始・停止。動画は撮影モードではなく、いつでも撮れる。
     * 録画の間だけ動画の設定（P・ISOオート、16:9、電子手ぶれ補正、コマ数）に切り替え、終わったら戻す。
     */
    private fun toggleRec() {
        if (menuOpen || galleryOpen) return
        if (recording) { stopRecording(); return }
        if (recStarting || busy) return
        // 初めての録画ではマイクの権限を尋ねる（断られたら音なしで録る）
        if (settings.audio && !hasPermission(Manifest.permission.RECORD_AUDIO) && !audioAsked) {
            audioAsked = true
            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        recStarting = true
        funcOpen = false
        val fps = if (settings.videoFps in controller.videoFpsChoices) settings.videoFps else controller.videoFpsChoices.last()
        applySettings(settings.copy(video = true, videoFps = fps))   // 電子手ぶれ補正ならカメラを開き直す
        lifecycleScope.launch {
            try {
                openJob?.join()
                startRecording()
            } finally {
                recStarting = false
                if (!recording) applySettings(settings.copy(video = false))
            }
        }
    }

    private fun startRecording() {
        if (recording || busy) return
        val s = settings
        val audio = s.audio && hasPermission(Manifest.permission.RECORD_AUDIO)
        val rec = VideoRecorder(this)
        val surface = try {
            rec.start(VideoConfig(
                width = VideoRecorder.WIDTH, height = VideoRecorder.HEIGHT, fps = s.videoFps,
                bitrate = s.videoMbps * 1_000_000, codec = s.videoCodec,
                audio = audio, mic = s.mic, rawAudio = s.rawAudio,
                orientationHint = videoOrientationHint(),
                container = s.container,
            ))
        } catch (e: Exception) {
            showMessage("録画を始められません：${e.message}")
            return
        }
        recorder = rec
        gyro = if (s.gyro) GyroLogger(this).takeIf { it.available }?.also { it.start() } else null
        nrMeta = com.myfilmcamera.record.NrMetaLog(version, s.videoFps)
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
        recStartWallMs = t0
        recRunStart = Timecode.recRunMs(this) * s.videoFps / 1000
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
        val s = settings
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                latch.await(1, TimeUnit.SECONDS)
                finishRecording(rec, s)
            }
            showMessage(
                if (result == null) "録画に失敗しました"
                else "動画を保存しました" + (result.timecode?.let { "（TC $it）" } ?: "")
            )
        }
        applySettings(settings.copy(video = false))   // 写真の設定に戻す
    }

    /** 録画を止めて保存し、タイムコードを書く。レックランなら続きを進める */
    private fun finishRecording(rec: VideoRecorder, s: CameraSettings): com.myfilmcamera.record.VideoResult? {
        val first = renderer.encoderFirstFrameMs.takeIf { it > 0 } ?: recStartWallMs
        val start = Timecode.startFrames(this, s.tcMode, s.videoFps, first)
        val meta = nrMeta
        nrMeta = null
        val result = rec.stop(start) { meta?.csv() }
        // ジャイロ：動画と同じ名前の .gcsv（Gyroflow 用）を Documents/MyFilmCamera に
        gyro?.let { g ->
            gyro = null
            val readoutMs = controller.rollingShutterNs?.let { it / 1e6f }
            if (result != null) g.stopAndSave(renderer.encoderFirstFrameTs, readoutMs, result.name) else g.stopAndSave(0, null, "discard")
        }
        if (s.tcMode == TcMode.REC_RUN) {
            val frames = result?.durationFrames ?: ((System.currentTimeMillis() - recStartWallMs) * s.videoFps / 1000)
            Timecode.advanceRecRun(this, frames, s.videoFps)
        }
        return result
    }

    /** 一時停止のとき：その場で止めて保存する（GLのコンテキストが消える前に描画をやめる） */
    private fun stopRecordingNow() {
        val rec = recorder ?: return
        recorder = null
        recording = false
        recTimer?.cancel()
        renderer.detachEncoder().await(1, TimeUnit.SECONDS)
        finishRecording(rec, settings)
        settings = settings.copy(video = false)
        controller.settings = settings.effective()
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
        if (!resumed || !hasCameraPermission() || galleryOpen) return
        openJob?.cancel()
        openJob = lifecycleScope.launch {
            runCatching { controller.open(st) }
                .onSuccess {
                    val ps = controller.previewSize
                    texAspect = ps.width.toFloat() / ps.height
                    renderer.textureAspect = texAspect
                    renderer.textureSize = ps.width to ps.height
                }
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
