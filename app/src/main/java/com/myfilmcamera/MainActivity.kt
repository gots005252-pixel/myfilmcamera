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
import com.myfilmcamera.audio.AudioEngine
import com.myfilmcamera.audio.dsp.AudioParams
import com.myfilmcamera.audio.dsp.AudioProcessing
import com.myfilmcamera.audio.dsp.AudioScene
import com.myfilmcamera.audio.dsp.NoiseMode
import com.myfilmcamera.audio.dsp.WindMode
import com.myfilmcamera.ui.AudioMeterUi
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
import com.myfilmcamera.ui.Share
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
    /** シャープネスの校正中か・その表示 */
    private var sharpCalib by mutableStateOf(false)
    private var calibInfo by mutableStateOf("")
    /** 測ったシャープネスの適正値（"p|キー" = プレビュー・動画、"s|キー" = 静止画） */
    private val sharpPrefs by lazy { getSharedPreferences("sharp_calib_v1", MODE_PRIVATE) }

    private fun loadSharpBase() {
        val all = sharpPrefs.all.mapNotNull { (k, v) -> (v as? Float)?.let { k to it } }
        renderer.sharpBase = all.filter { it.first.startsWith("p|") }.associate { it.first.drop(2) to it.second }
        controller.sharpBase = all.filter { it.first.startsWith("s|") }.associate { it.first.drop(2) to it.second }
    }

    private fun toggleSharpCalib(on: Boolean) {
        sharpCalib = on
        renderer.sharpCalib = on
        controller.sharpCalib = on
        calibInfo = ""
        menuTick++
        if (on) showMessage("シャープ校正：白黒の境目（A4に黒い四角を印刷したもの等）を、枠の中で少し傾けて写し、シャッター")
    }
    /** 録画中のノイズリダクションの記録（止めたら動画に埋め込む） */
    @Volatile private var nrMeta: com.myfilmcamera.record.NrMetaLog? = null
    private var nrMetaLastMs = 0L

    /** 記録の1行を作る（S = 使っている値、M = 測った値） */
    private fun nrMetaRow(kind: Char, profile: com.myfilmcamera.process.NoiseReduction.Profile?, strength: Float, iso: Int,
        used: com.myfilmcamera.process.NoiseReduction.Profile? = null, flicker: PreviewRenderer.Snapshot? = null,
        temporalSig: Float = Float.NaN, motionSigma: Float = Float.NaN, coarseSigma: Float = Float.NaN,
        movingSkipped: Int = -1): com.myfilmcamera.record.NrMetaLog.Row? {
        val first = renderer.encoderFirstFrameMs.takeIf { it > 0 } ?: return null
        val l = controller.live.value
        return com.myfilmcamera.record.NrMetaLog.Row(
            kind, (System.currentTimeMillis() - first) / 1000.0, l.physicalId ?: "", l.zoomRatio ?: zoom, renderer.noiseScale,
            iso, l.exposureTimeNs ?: 0L, renderer.meteredGainEv + renderer.expCompEv, strength, controller.ispNoiseReductionOn,
            renderer.tintEstimate, renderer.tintGain, profile, renderer.blackLevel, renderer.darkDesat, used, flicker,
            temporalSig, motionSigma, coarseSigma, movingSkipped,
        )
    }
    private val scanner = com.myfilmcamera.scan.CodeScanner(true) { r ->
        runOnUiThread {
            if (!scanOn || scanResult != null) return@runOnUiThread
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
    /** 録音のメーター（待機中・録画中） */
    private var audioMeter by mutableStateOf<AudioMeterUi?>(null)
    /** 音を録るエンジン（待機中のメーターと録画で共通） */
    private var audioEngine: AudioEngine? = null
    private var audioEngineKey: Any? = null
    /** 録画を止めて音を書き足している最中の数（その間はエンジンを作り直さない） */
    private var audioFinishing = 0
    private var audioMenuOpen by mutableStateOf(false)
    /** 録音に使う入力の印（USB 機器の抜き差しで変わったらエンジンを作り直す） */
    private var audioRouteKey = ""
    /** イヤホンがつながっていたか（つないだ瞬間を知るため） */
    private var headphonesSeen = true
    private val audioDeviceCallback = object : android.media.AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out android.media.AudioDeviceInfo>?) = onAudioDevicesChanged()
        override fun onAudioDevicesRemoved(removed: Array<out android.media.AudioDeviceInfo>?) = onAudioDevicesChanged()
    }

    /** USB・有線の機器の抜き差し：マイクか聞く用かを判別し直し、録音の入力を切り替える（録画中は切り替えない） */
    private fun onAudioDevicesChanged() {
        val k = com.myfilmcamera.audio.AudioRoute.key(this, settings.mic)
        menuTick++
        // イヤホンの抜き差し：録画中でもその場で鳴らす・止める。つないだときに「切」なら「録る音」にする
        val hp = AudioEngine.headphones(this)
        if (hp && !headphonesSeen && settings.audio && settings.audioParams.monitor == com.myfilmcamera.audio.dsp.MonitorMode.OFF) {
            applySettings(settings.copy(audioParams = settings.audioParams.copy(monitor = com.myfilmcamera.audio.dsp.MonitorMode.RECORDED)))
        }
        if (hp && !headphonesSeen && settings.audio)
            showMessage("イヤホン：" + (if (settings.audioParams.monitor == com.myfilmcamera.audio.dsp.MonitorMode.DIRECT) "マイクの音を直接" else "録る音") + "を聞いています")
        headphonesSeen = hp
        audioEngine?.refreshMonitor()
        if (k != audioRouteKey) audioRouteKey = k
        syncAudioEngine()
    }
    private var audioTesting by mutableStateOf(false)
    private var meterHoldL = -120f; private var meterHoldR = -120f
    private var meterHoldLAt = 0L; private var meterHoldRAt = 0L
    private var meterShownL = -120f; private var meterShownR = -120f
    private var meterPan = 0f; private var meterCorr = 1f; private var meterRms = -120f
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
            if (granted) syncAudioEngine()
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
        // 送ったら消す（同じ記録を何度も知らせない。次に落ちたら新しく書く）
        crashFile.delete()
        menuTick++
        if (!Share.file(this, f, "text/plain", "停止の記録を送る", "MyFilmCamera $version の停止の記録")) showMessage("共有できません")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installCrashLog()
        lifecycleScope.launch {
            delay(2000)
            // 知らせるのは新しい記録だけ（一度知らせた記録は、起動のたびには出さない）
            val prefs = getSharedPreferences("crash", MODE_PRIVATE)
            if (crashFile.exists() && prefs.getLong("notified", 0L) != crashFile.lastModified()) {
                prefs.edit().putLong("notified", crashFile.lastModified()).apply()
                showMessage("前回アプリが停止しました。MENU の「停止の記録」から送れます")
            }
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        controller = CameraController(this)
        controller.onStillCalib = { key, g, info ->
            runOnUiThread {
                if (g != null) {
                    sharpPrefs.edit().putFloat("s|$key", g).apply()
                    loadSharpBase()
                    val p = renderer.sharpBase[key]
                    showMessage("シャープの適正値を登録（$key）：動画 ${p?.let { String.format(java.util.Locale.US, "%.2f", it) } ?: "未"}・写真 ${String.format(java.util.Locale.US, "%.2f", g)}")
                    menuTick++
                } else showMessage("写真では測れませんでした：$info")
            }
        }
        ble = BleTimecodeSync(this)
        lifecycleScope.launch { ble.status.collect { bleStatus = it } }

        glView = GLSurfaceView(this)
        renderer = PreviewRenderer(glView) { st ->
            surfaceTexture = st
            maybeOpenCamera()
        }
        renderer.onMeter = { mean, hi -> controller.onMeter(mean, hi) }
        renderer.transfer = controller.isp.transfer   // ISP のトーンは端末で決まる（設定では変わらない）
        loadSharpBase()
        controller.onSensorResult = { ts, t, iso, boost, focus -> renderer.onSensorResult(ts, t, iso, boost, focus) }
        gyroRate = com.myfilmcamera.render.GyroRate(this) { renderer.panRate = it }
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
        dialTarget = wheelTarget(loaded.mode)
        // 前回の Bluetooth 同期を続ける（権限があり、Bluetooth がオンのとき）
        if (loaded.bleRole != BleRole.OFF && blePermissions().all { hasPermission(it) } && ble.enabled) ble.start(loaded.bleRole)

        orientationListener = object : OrientationEventListener(this) {
            override fun onOrientationChanged(orientation: Int) { deviceOrientation = orientation }
        }
        // 以前の版のノイズ記録（廃止）が残っていれば消す
        java.io.File(filesDir, "noiselog").let { d -> if (d.exists()) lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) { d.deleteRecursively() } }
        // ジャイロでの重ね合わせ（廃止）の軸の判定の保存も消す
        deleteSharedPreferences("gyro_warp")
        renderer.onNoiseSample = { n ->
            nrMeta?.let { m -> nrMetaRow('M', n.profile, n.strength, n.iso)?.let(m::add) }
        }
        // 覚えたノイズ（カメラ・ISO・ISP の NR ごと）を読み込み、更新されたら保存する
        val learnedPrefs = getSharedPreferences("noise_learned_v3", MODE_PRIVATE)   // v2：粗い帯域を縮めて分ける方式の値
        renderer.seedLearned(learnedPrefs.all.mapNotNull { (k, v) ->
            (v as? String)?.let { com.myfilmcamera.process.NoiseReduction.decode(it) }?.let { k to it }
        }.toMap())
        renderer.onLearned = { k, p -> learnedPrefs.edit().putString(k, com.myfilmcamera.process.NoiseReduction.encode(p)).apply() }
        // 約 25 回/秒：タイムコードの表示、録画中の音の大きさ、撮影結果をレンダラーへ渡す
        lifecycleScope.launch {
            while (true) {
                val s = settings
                val live = controller.live.value
                tcText = if (s.tcMode != TcMode.OFF && !galleryOpen) Timecode.format(tcNow(s), s.videoFps) else null
                updateAudioMeter()
                // タッチAFの位置で測光する（AF枠と連動）
                renderer.meterPoint = live.afPoint
                renderer.meterFace = live.mainFace
                renderer.sensorIso = live.iso ?: 0
                // ノイズリダクションの間隔は、要求した倍率ではなく映像に実際にかかっている倍率に合わせる
                renderer.noiseScale = com.myfilmcamera.process.NoiseReduction.noiseScale(
                    live.zoomRatio ?: controller.zoomRatio, controller.zoomRange.lower)
                renderer.noiseSource = live.physicalId ?: ""
                renderer.focalM = controller.focalLengthM(live.physicalId)
                renderer.ispNr = controller.ispNoiseReductionOn
                renderer.extraGainEv = controller.residualEv
                renderer.shading = controller.shadingMap
                if (scanOn) scanInfo = "${scanner.engine}・${scanner.attempts}"
                if (sharpCalib) calibInfo = renderer.calibInfo
                // 録画中：使っている値を 1/4 秒ごとに記録
                nrMeta?.let { m ->
                    val now = System.currentTimeMillis()
                    if (now - nrMetaLastMs >= 250) {
                        nrMetaLastMs = now
                        nrMetaRow('S', renderer.noiseProfile, renderer.noiseStrength, live.iso ?: 0,
                            renderer.shownProfile, renderer.flicker.take(), renderer.temporalSig, renderer.motionSigma, renderer.coarseSigma, renderer.takeMovingCount())?.let(m::add)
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
                        settings = settings,
                        aperture = aperture,
                        funcItems = items,
                        funcOpen = funcOpen,
                        funcIndex = funcIndex,
                        dialTarget = volumeTarget(),
                        wheelTarget = wheelTarget(settings.mode),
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
                        audioMeter = audioMeter,
                        onAudio = { funcOpen = false; audioMenuOpen = true },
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
                        on3dScan = {
                            if (recording) showMessage("録画中は開けません")
                            else startActivity(android.content.Intent(this@MainActivity, com.myfilmcamera.scan3d.ScanActivity::class.java))
                        },
                        onNega = {
                            applySettings(settings.copy(nega = !settings.nega))
                            showMessage(if (settings.nega) "ネガ：オン" else "ネガ：オフ")
                        },
                        onMono = {
                            applySettings(settings.copy(mono = !settings.mono))
                            showMessage(if (settings.mono) "モノクロ：オン" else "モノクロ：オフ")
                        },
                        onZoomSet = { z -> applyZoom(z) },
                        onEvSet = { ev -> applySettings(settings.copy(userEv = ev)) },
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
                        onScan = { setScan(!scanOn) },
                        onScanAction = { onScanAction(it) },
                        calibInfo = if (sharpCalib) calibInfo else null,
                    )
                    if (menuOpen) {
                        key(menuTick) {
                            if (!audioMenuOpen) MenuScreen(menuLayout(settings), version) { menuOpen = false }
                        }
                    }
                    if (audioMenuOpen) {
                        key(menuTick) {
                            com.myfilmcamera.ui.AudioScreen(
                                audioUi(), version,
                                onParams = { setAudioParams(it) },
                                onScene = { sc -> setAudioParams(settings.audioParams.withScene(sc)) },
                                onMic = { setAudioMic(it) },
                                onUsbRole = { setUsbRole(it) },
                                onTest = { runAudioTest() },
                                onClose = { audioMenuOpen = false },
                            )
                        }
                    }
                    if (galleryOpen) {
                        GalleryScreen(version, requestDelete = { uris, cb -> requestDelete(uris, cb) }) { closeGallery() }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        audioRouteKey = com.myfilmcamera.audio.AudioRoute.key(this, settings.mic)
        getSystemService(android.media.AudioManager::class.java).registerAudioDeviceCallback(audioDeviceCallback, null)
        gyroRate?.start()
        resumed = true
        glView.onResume()
        orientationListener.enable()
        updatePreviewRotation()
        getSystemService(android.hardware.SensorManager::class.java)?.let { sm ->
            (sm.getDefaultSensor(android.hardware.Sensor.TYPE_GRAVITY) ?: sm.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER))
                ?.let { sm.registerListener(levelListener, it, android.hardware.SensorManager.SENSOR_DELAY_UI) }
        }
        syncAudioEngine()
        when {
            hasCameraPermission() -> maybeOpenCamera()
            !permissionAsked -> {
                permissionAsked = true
                permissionLauncher.launch(Manifest.permission.CAMERA)
            }
        }
    }

    override fun onPause() {
        gyroRate?.stop()
        stopRecordingNow()
        resumed = false
        stopAudioEngine()
        runCatching { getSystemService(android.media.AudioManager::class.java).unregisterAudioDeviceCallback(audioDeviceCallback) }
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
            com.myfilmcamera.ui.ScanAction.SHARE -> Share.text(this, r.text)
            com.myfilmcamera.ui.ScanAction.CLOSE -> {
                // 次のコードを読めるようにする
                scanResult = null
                renderer.scanner = scanner
            }
        }
    }

    private var rawTesting by mutableStateOf(false)

    /** RAWテスト：いつものカメラを閉じて RAW を約1秒受け取り、結果（zip）を共有する */
    private fun runRawProbe() {
        if (recording || rawTesting) return
        rawTesting = true
        menuTick++
        showMessage("RAWテスト中（数秒、プレビューが止まります。カメラを向けたまま手持ちで）")
        openJob?.cancel()
        val z = zoom
        lifecycleScope.launch {
            controller.close()
            val r = runCatching {
                withContext(kotlinx.coroutines.Dispatchers.Default) { com.myfilmcamera.camera.RawProbe(this@MainActivity, controller.cameraId, z).run() }
            }
            rawTesting = false
            menuTick++
            maybeOpenCamera()
            r.onFailure { showMessage("RAWテストに失敗：${it.message}") }
            r.onSuccess { res ->
                showMessage(res.summary)
                val zip = res.zip ?: return@onSuccess
                if (!Share.file(this@MainActivity, zip, "application/zip", "RAWテストの結果を送る", "MyFilmCamera $version のRAWテスト（${res.summary}）"))
                    showMessage("共有できません")
            }
        }
    }

    /** 振りの速さ（時間方向の NR 用） */
    private var gyroRate: com.myfilmcamera.render.GyroRate? = null

    override fun onDestroy() {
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
    /** 画面に触れた・離した時刻を録音に知らせる（タッチの音を抑える） */
    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        val a = ev.actionMasked
        if (a == android.view.MotionEvent.ACTION_DOWN || a == android.view.MotionEvent.ACTION_UP ||
            a == android.view.MotionEvent.ACTION_POINTER_DOWN || a == android.view.MotionEvent.ACTION_POINTER_UP)
            audioEngine?.addEventNs(ev.eventTime * 1_000_000L)
        return super.dispatchTouchEvent(ev)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && audioMenuOpen) { audioMenuOpen = false; return true }
        if (keyCode == KeyEvent.KEYCODE_BACK && menuOpen) { menuOpen = false; return true }
        // 操作音の抑制：キーを押した時刻を録音に知らせる
        event?.let { audioEngine?.addEventNs(it.eventTime * 1_000_000L) }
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
        event?.let { audioEngine?.addEventNs(it.eventTime * 1_000_000L) }
        when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN -> return true
            KeyEvent.KEYCODE_CAMERA -> { fullPress(); return true }
        }
        return super.onKeyUp(keyCode, event)
    }

    // ------------------------------------------------------------ 設定

    private fun applySettings(s: CameraSettings) {
        settings = s
        controller.settings = s   // 静止画の NR・シャープネスも、ここから撮影のときに読む
        renderer.nrEnabled = s.appNr
        renderer.sharpness = s.sharpness
        renderer.tone = s.toneApplied
        renderer.userEv = s.userEv
        renderer.metering = s.metering
        renderer.ispOnly = controller.heavyVideo(s)
        // 電子手ぶれ補正・高画素は流れのサイズが変わるので、カメラを開き直す
        if (!recording && controller.needsReopen(s)) maybeOpenCamera()
        glView.requestRender()
        syncAudioEngine()
    }

    private fun setMode(m: ExposureMode) {
        if (recording) return
        if (m != ExposureMode.P && !controller.supportsManual) {
            showMessage("この端末はマニュアル露出に対応していません")
            return
        }
        var s = settings.copy(mode = m, video = false)
        // Tv のシャッター速度を、選べる値に合わせる
        if (m == ExposureMode.TV) s = s.copy(shutterNs = nearest(controller.shutterChoices, s.shutterNs))
        applySettings(s)
        dialTarget = wheelTarget(m)
        showAssignment()
    }

    /**
     * ダイヤル（コントロールホイール）の割り当て：AUTO・P＝露出補正、Tv＝シャッター速度。
     * 音量キーも初めはこれと同じ（Tv では下の帯の項目をタップすると変えられる。露出補正はゲージのタッチで）
     */
    private fun wheelTarget(m: ExposureMode): DialTarget = when (m) {
        ExposureMode.AUTO, ExposureMode.P -> DialTarget.EV
        ExposureMode.TV -> DialTarget.SHUTTER
    }

    private fun targetLabel(t: DialTarget) = when (t) {
        DialTarget.EV -> "露出補正"
        DialTarget.SHUTTER -> "シャッター速度"
        DialTarget.ISO -> "ISO"
    }

    /** 音量キーで動かす項目：AUTO・P は露出補正に固定、Tv は露出表示で選んだ項目 */
    private fun volumeTarget(): DialTarget =
        if (settings.mode != ExposureMode.TV) DialTarget.EV else dialTarget

    /** いまの割り当てを知らせる */
    private fun showAssignment() {
        val vol = volumeTarget()
        showMessage("ダイヤル：${targetLabel(wheelTarget(settings.mode))}　音量キー：${targetLabel(vol)}")
    }

    /** ダイヤルを回した：FUNC中は値、それ以外はモードの主な設定 */
    private fun wheel(d: Int) {
        if (menuOpen) return
        if (funcOpen) { dial(d, haptic = false); return }
        adjust(wheelTarget(settings.mode), d)
    }

    private fun selectDialTarget(t: DialTarget) {
        when {
            // P では Tv の項目は押せない（下の帯で無効）ので、ここに来るのは ISO
            settings.mode != ExposureMode.TV && t != DialTarget.EV ->
                showMessage("${settings.mode.label} はダイヤル・音量キーとも露出補正です（ISOは FUNC で。AUTO では固定した ISO が上限）")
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
            WheelDir.UP -> selectDialTarget(DialTarget.EV)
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
            DialTarget.SHUTTER -> if (settings.mode == ExposureMode.TV) {
                // 長い順。動画では1コマより長い速度は選べない
                val list = controller.shutterChoices.let { l -> if (settings.video) l.filter { it <= settings.frameNs + 1_000_000L }.ifEmpty { l } else l }
                val i = list.indexOf(nearest(list, settings.shutterNs))
                applySettings(settings.copy(shutterNs = list[(i - d).coerceIn(0, list.size - 1)]))
            }
            DialTarget.ISO -> {
                val i = isoOptions.indexOf(settings.iso).coerceAtLeast(0)
                setIso(isoOptions[(i + d).coerceIn(0, isoOptions.size - 1)])
            }
        }
    }

    /** ISO の選択肢（null = AUTO） */
    private val isoOptions: List<Int?> by lazy { listOf<Int?>(null) + controller.isoChoices }

    private fun setIso(iso: Int?) {
        if (iso != null && !controller.supportsManual) showMessage("この端末はISO固定に対応していません")
        else applySettings(settings.copy(iso = iso))
    }

    private fun funcItems(s: CameraSettings): List<FuncItem> {
        return listOfNotNull(
            FuncItem("スタイル", "", s.tone.name, ToneParams.PRESETS.map { it.name },
                ToneParams.PRESETS.indexOf(s.tone), icon = Picto.STYLE, optionIcons = ToneParams.PRESETS.map { com.myfilmcamera.ui.styleIconOf(it.id) }) { i ->
                applySettings(s.copy(tone = ToneParams.PRESETS[i]))
            },
            FuncItem("ISO感度", "ISO", s.iso?.toString() ?: "AUTO", isoOptions.map { it?.toString() ?: "AUTO" },
                isoOptions.indexOf(s.iso).coerceAtLeast(0)) { i -> setIso(isoOptions[i]) },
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
        fun set(f: (CameraSettings) -> CameraSettings) { if (!recording) applySettings(f(settings)) }
        fun item(options: List<String>, selected: Int, onSelect: (Int) -> Unit) = FuncItem("", "", "", options, selected, onSelect = onSelect)
        val synced = Timecode.syncedAt(this)
        val onOff = listOf("オン", "オフ")

        val left = buildList {
            // 動画
            add(MenuEntry.Choice(Picto.VIDEO, "大きさ", item(listOf("FHD", "4K"), if (s.video4k) 1 else 0) { i ->
                // 4K で流せないコマ数なら、流せる中でいちばん多いものにする
                set { c -> c.copy(video4k = i == 1, videoFps = if (i == 0 || controller.supports4k(c.videoFps)) c.videoFps
                    else fpsList.filter { controller.supports4k(it) }.maxOrNull() ?: c.videoFps) }
            }, enabled = fpsList.any { controller.supports4k(it) }))
            add(MenuEntry.Choice(Picto.FPS, "コマ数", item(fpsList.map { "${it}p" }, fpsList.indexOf(s.videoFps).coerceAtLeast(0)) { i ->
                if (s.video4k && !controller.supports4k(fpsList[i])) showMessage("4K では ${fpsList[i]}p を使えません")
                else set { it.copy(videoFps = fpsList[i]) }
            }))
            add(MenuEntry.Choice(Picto.QUALITY, "画質", item(mbps.map { "${s.effectiveMbps(it)}M" }, mbps.indexOf(s.videoMbps).coerceAtLeast(0)) { i ->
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
            // 音声：録音・音処理・シーン・指向性・風・雑音などは「音声」の画面にまとめる
            val a = s.audioParams
            add(MenuEntry.Buttons(Picto.MIC, "音声", listOf(
                (if (!s.audio) "なし" else if (a.processing == AudioProcessing.APP) "アプリ・${a.scene.label}" else a.processing.label) to { audioMenuOpen = true },
            )))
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
            add(MenuEntry.Choice(Picto.PORTRAIT, "顔優先", item(onOff, if (s.facePriority && controller.supportsFace) 0 else 1) { i ->
                set { it.copy(facePriority = i == 0) }
            }, enabled = controller.supportsFace))
            add(MenuEntry.Divider)
            add(MenuEntry.Divider)
            // 絵作りの確認：シャープネス（強さ・校正）、RAW テスト、ノイズ処理の比べ、停止の記録
            add(MenuEntry.Choice(Picto.QUALITY, "シャープ", item(listOf("切", "弱", "中", "強"), s.sharpness.coerceIn(0, 3)) { i ->
                applySettings(settings.copy(sharpness = i))
            }))
            // 適正値（「中」の強さ）を、斜めの白黒の境目から測る
            add(MenuEntry.Choice(Picto.QUALITY, "シャープ校正", item(onOff, if (sharpCalib) 0 else 1) { i ->
                toggleSharpCalib(i == 0)
            }, enabled = !recording))
            val nSharp = sharpPrefs.all.size
            add(MenuEntry.Buttons(Picto.RESET, "校正値", listOf("消す（${nSharp}件）" to {
                sharpPrefs.edit().clear().apply(); loadSharpBase(); menuTick++; showMessage("シャープの適正値を消しました（測る前の値に戻ります）")
            }), enabled = nSharp > 0))
            add(MenuEntry.Buttons(Picto.SHARE, "RAWテスト", listOf((if (rawTesting) "実行中" else "実行して送る") to { runRawProbe() }),
                enabled = !recording && !rawTesting))
            // ノイズ処理：アプリの処理を切って本体の処理だけと比べられる
            add(MenuEntry.Choice(Picto.QUALITY, "NR", item(listOf("アプリ＋本体", "本体のみ"), if (s.appNr) 0 else 1) { i ->
                applySettings(settings.copy(appNr = i == 0))
            }))
            add(MenuEntry.Buttons(Picto.SHARE, "停止の記録", listOf((if (crashFile.exists()) "送る（あり）" else "なし") to { shareCrashLog() }),
                enabled = crashFile.exists()))
        }

        // 状態（右端の列に出す）
        val status = listOf(
            "シャープ適正値" to (sharpPrefs.all.entries.sortedBy { it.key }.joinToString("、") { (k, v) ->
                (if (k.startsWith("p|")) "動画" else "写真") + " カメラ" + k.drop(2) + " " + String.format(java.util.Locale.US, "%.2f", v as? Float ?: 0f)
            }.ifEmpty { "未測定（${com.myfilmcamera.process.Sharpen.DEFAULT_BASE}）" }),
            "BT同期" to (if (!ble.available) "非対応" else bleStatus.text.ifEmpty { "オフ" }),
            "時刻のずれ" to (if (synced == 0L) "未同期" else
                "${String.format(java.util.Locale.US, "%+.3f", Timecode.offsetMs(this@MainActivity) / 1000.0)}秒（${Timecode.syncSource(this@MainActivity)}・" +
                    java.text.SimpleDateFormat("M/d HH:mm", java.util.Locale.JAPAN).format(java.util.Date(synced)) + "）"),
        )
        return MenuLayout(left, right, status, controller.sensorInfo)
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
        val ext = com.myfilmcamera.audio.AudioRoute.externals(this)
        return when {
            ext.any { it.role == com.myfilmcamera.audio.AudioRoute.Role.MIC } -> "外部マイク"
            s.mic == MicInput.EXTERNAL && ext.isNotEmpty() -> "外部（聞く用の機器）"
            s.mic == MicInput.EXTERNAL -> "外部マイクなし"
            ext.isNotEmpty() -> "内蔵マイク"   // 聞く用の USB 機器がつながっている
            else -> null
        }
    }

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
        controller.zoomRatio = z
        zoom = controller.zoomRatio
    }


    // ------------------------------------------------------------ 閲覧

    private fun openGallery() {
        if (recording) { showMessage("録画中は開けません"); return }
        menuOpen = false
        funcOpen = false
        openJob?.cancel()
        controller.close()          // 見ている間はカメラを止める
        stopAudioEngine()
        val need = listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO).filter { !hasPermission(it) }
        // 閲覧・編集は縦持ちでも使える（カメラは横向きのまま）
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        if (need.isEmpty()) galleryOpen = true else mediaPermissionLauncher.launch(need.toTypedArray())
    }

    private fun closeGallery() {
        galleryOpen = false
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        maybeOpenCamera()
        syncAudioEngine()
    }

    /** 削除（まとめて1回の確認で消す） */
    private fun requestDelete(uris: List<Uri>, cb: (Boolean) -> Unit) {
        runCatching {
            val pi = MediaStore.createDeleteRequest(contentResolver, uris)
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
                // シャープ校正：プレビュー（動画）の適正値をこの時点の測定で登録する（静止画は現像のときに測る）
                if (sharpCalib) {
                    val g = renderer.calibGain
                    if (g != null) {
                        sharpPrefs.edit().putFloat("p|${renderer.sharpKey}", g).apply()
                        loadSharpBase()
                    } else showMessage("プレビューの測定がまだできていません（表示が「測定中」でなくなってから）")
                }
                val shot = runCatching { controller.capture(deviceOrientation, renderer.meteredGainEv, renderer.curve, renderer.tintGain,
                    renderer.blackLevel, renderer.darkDesat, renderer.shading) }
                shot.onFailure {
                    developSlots.release()
                    showMessage(if (it is OutOfMemoryError) OOM_MESSAGE else "撮影エラー：${it.message}")
                }
                // 撮れたらすぐ次を撮れるようにし、現像（ノイズリダクション・トーン・保存）は裏で行う
                shot.onSuccess { sh ->
                    lifecycleScope.launch {
                        try {
                            runCatching { sh.develop() }
                                .onSuccess { r ->
                                    val ms = System.currentTimeMillis() - t0
                                    showMessage("保存しました（${if (r.portrait) "縦" else "横"}位置・$ms ms：${r.timing}）")
                                }
                                .onFailure {
                                    showMessage(if (it is OutOfMemoryError) OOM_MESSAGE else "保存エラー：${it.message}")
                                }
                        } finally {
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
     * 録画の間だけ動画の設定（16:9、電子手ぶれ補正、コマ数）に切り替え、終わったら戻す。露出のモード（P・Tv・ISO）はそのまま効く
     */
    private fun toggleRec() {
        if (menuOpen || galleryOpen) return
        if (recording) { stopRecording(); return }
        if (recStarting || busy) return
        // 前の録画を保存している間は始めない（音の録音・ジャイロ・記録を共用していて、新しい録画の分を前の動画が持っていく）
        if (audioFinishing > 0) { showMessage("前の動画を保存中です"); return }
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
        // カメラを開くのを待つ間に画面を離れたら始めない（裏で録り続けてしまう）
        if (recording || !resumed) return
        val s = settings
        val audio = s.audio && hasPermission(Manifest.permission.RECORD_AUDIO)
        // 音：待機中のエンジンをそのまま使う（雑音の床・校正がそろっている）。なければここで動かす
        val eng = if (audio) audioEngine ?: startAudioEngine() else null
        if (audio && eng == null) showMessage("マイクを開けません。音なしで録ります")
        val rec = VideoRecorder(this)
        val size = controller.videoSize(s)
        rec.onFull = { runOnUiThread { if (recorder === rec) { showMessage("ファイルの大きさの上限なので止めます"); stopRecording() } } }
        val surface = try {
            rec.start(VideoConfig(
                width = size.width, height = size.height, fps = s.videoFps,
                bitrate = s.effectiveMbps() * 1_000_000, codec = s.videoCodec,
                orientationHint = videoOrientationHint(),
                container = s.container,
                audioOrientation = audioOrientation(),
            ), eng)
        } catch (e: Exception) {
            showMessage("録画を始められません：${e.message}")
            return
        }
        recorder = rec
        gyro = if (s.gyro) GyroLogger(this).takeIf { it.available }?.also { it.start() } else null
        nrMeta = com.myfilmcamera.record.NrMetaLog(version, s.videoFps)
        renderer.flicker.take()   // 録画の前の分は数えない
        recording = true
        recSeconds = 0
        recordCue(true)
        renderer.attachEncoder(surface, size.width, size.height) { ok ->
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

    /** 録画の状態を終わりにして、録画先への描画をやめる（止めて保存するのは呼び出し側） */
    private fun endRecording(): Pair<VideoRecorder, java.util.concurrent.CountDownLatch>? {
        val rec = recorder ?: return null
        recorder = null
        recording = false
        recTimer?.cancel()
        return rec to renderer.detachEncoder()
    }

    private fun stopRecording() {
        val (rec, latch) = endRecording() ?: return
        recordCue(false)
        val s = settings
        audioFinishing++
        if (s.audio) showMessage("保存中（音を書き込んでいます）")
        lifecycleScope.launch {
            var dropped = 0
            val result = withContext(Dispatchers.IO) {
                latch.await(1, TimeUnit.SECONDS)
                dropped = renderer.droppedFrames(s.videoFps)
                finishRecording(rec, s)
            }
            audioFinishing--
            syncAudioEngine()
            showMessage(
                if (result == null) "録画に失敗しました"
                else "動画を保存しました" + (result.timecode?.let { "（TC $it）" } ?: "") + (if (dropped > 0) "・コマ落ち $dropped" else "") +
                    (if (rec.audioLog.startsWith("error")) "・音は書き込めませんでした" else "")
            )
        }
        applySettings(settings.copy(video = false))   // 写真の設定に戻す
    }

    /** 録画を止めて保存し、タイムコードを書く。レックランなら続きを進める */
    private fun finishRecording(rec: VideoRecorder, s: CameraSettings): com.myfilmcamera.record.VideoResult? {
        val first = renderer.encoderFirstFrameMs.takeIf { it > 0 } ?: recStartWallMs
        val start = Timecode.startFrames(this, s.tcMode, s.videoFps, first)
        val meta = nrMeta
        drainAudioMeta(meta)
        nrMeta = null
        val result = rec.stop(start, renderer.encoderFirstPtsNs) {
            drainAudioMeta(meta)
            if (rec.audioLog.isNotEmpty()) meta?.addLine("# audio: " + rec.audioLog.replace('\n', ' '))
            meta?.csv()
        }
        // ジャイロ：動画と同じ名前の .gcsv（Gyroflow 用）を Documents/MyFilmCamera に
        gyro?.let { g ->
            gyro = null
            val readoutMs = controller.rollingShutterNs?.let { it / 1e6f }
            if (result != null) g.stopAndSave(renderer.encoderFirstFrameTs, readoutMs, result.name) else g.stopAndSave(0, null, null)
        }
        if (s.tcMode == TcMode.REC_RUN) {
            val frames = result?.durationFrames ?: ((System.currentTimeMillis() - recStartWallMs) * s.videoFps / 1000)
            Timecode.advanceRecRun(this, frames, s.videoFps)
        }
        return result
    }

    /** 一時停止のとき：その場で止めて保存する（GLのコンテキストが消える前に描画をやめる） */
    private fun stopRecordingNow() {
        val (rec, latch) = endRecording() ?: return
        latch.await(1, TimeUnit.SECONDS)
        finishRecording(rec, settings)
        // カメラはこのあと閉じるので、開き直さずに写真の設定へ戻す
        settings = settings.copy(video = false)
        controller.settings = settings
    }

    // ------------------------------------------------------------ 音声（v0.47.0）

    /**
     * 録画の始め・終わりの合図。音を録っているときは鳴らさずに振動だけにし、その時刻を操作音の抑制に渡す
     * （v0.50 までは 1.2 kHz の開始音が頭に入り、自動の音量で持ち上げられていた）
     */
    private fun recordCue(start: Boolean) {
        if (settings.audio && audioEngine != null) {
            window.decorView.performHapticFeedback(if (start) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.REJECT)
            audioEngine?.addEventNs(System.nanoTime())
        } else controller.playRecordSound(start)
    }

    /** 録音のエンジンを、設定と状態に合わせて動かす・止める・作り直す（待機中のメーター） */
    private fun syncAudioEngine() {
        val s = settings
        // その場で変えられる設定（広がり・絞り・風・雑音・音量など）は、録画中でも止めずに渡す
        audioEngine?.let { e -> if (e.params != s.audioParams && e.params.restartKey() == s.audioParams.restartKey()) e.update(s.audioParams) }
        if (recording || recStarting || audioFinishing > 0) return
        // 待機メーターを切っていても、イヤホンで聞くなら開いておく
        val monitorWanted = s.audioParams.monitor != com.myfilmcamera.audio.dsp.MonitorMode.OFF && AudioEngine.headphones(this)
        val want = resumed && !galleryOpen && !audioTesting && s.audio && (s.audioParams.standbyMeter || monitorWanted) &&
            hasPermission(Manifest.permission.RECORD_AUDIO)
        val key = Triple(s.audioParams.restartKey(), s.mic, audioRouteKey)
        if (!want || key != audioEngineKey) stopAudioEngine()
        if (want && audioEngine == null) startAudioEngine()
    }

    private fun startAudioEngine(): AudioEngine? {
        val s = settings
        val e = AudioEngine(this, s.audioParams, s.mic, loadMicCalib(s))
        if (!runCatching { e.start() }.getOrDefault(false)) { runCatching { e.stop() }; return null }
        audioEngine = e
        audioEngineKey = Triple(s.audioParams.restartKey(), s.mic, audioRouteKey)
        return e
    }

    private fun stopAudioEngine() {
        val e = audioEngine ?: return
        audioEngine = null
        audioEngineKey = null
        audioMeter = null
        runCatching { e.stop() }
        saveMicCalib(e)
    }

    /** 内蔵の 2 本のマイクの差（学習した校正）。アプリの処理のときだけ使う（端末まかせでは校正しない） */
    private val micCalibPrefs by lazy { getSharedPreferences("mic_calib_v1", MODE_PRIVATE) }
    private val micCalibKey = AudioProcessing.APP.name

    private fun loadMicCalib(s: CameraSettings): FloatArray? = if (s.audioParams.processing != AudioProcessing.APP) null else
        micCalibPrefs.getString(micCalibKey, null)?.split(',')?.mapNotNull { it.toFloatOrNull() }?.toFloatArray()?.takeIf { it.isNotEmpty() }

    private fun saveMicCalib(e: AudioEngine) {
        if (e.external || e.calibSeconds < 5f || e.params.processing != AudioProcessing.APP) return
        micCalibPrefs.edit().putString(micCalibKey, e.calibration.joinToString(",") { String.format(java.util.Locale.US, "%.2f", it) }).apply()
    }

    /** 録音の左右の割り当てに使う端末の向き（0・90・180・270） */
    private fun audioOrientation(): Int {
        if (deviceOrientation == OrientationEventListener.ORIENTATION_UNKNOWN) return if (displayDeg == 90) 270 else 90
        return CameraController.snapOrientation(deviceOrientation)
    }

    /** メーターの表示（約 25 回/秒）：落ちる速さ 30 dB/秒、ピークは 1.5 秒保持。ズームも渡す */
    private fun updateAudioMeter() {
        val e = audioEngine
        if (e == null) { audioMeter = null; return }
        e.zoom01 = (kotlin.math.ln(maxOf(1f, zoom)) / kotlin.math.ln(5f)).coerceIn(0f, 1f)
        e.standbyOrientation(audioOrientation())
        val m = e.takeMeter()
        val now = System.currentTimeMillis()
        meterShownL = maxOf(m.dbL, meterShownL - 1.2f); meterShownR = maxOf(m.dbR, meterShownR - 1.2f)
        if (m.dbL >= meterHoldL || now - meterHoldLAt > 1500) { meterHoldL = m.dbL; meterHoldLAt = now }
        if (m.dbR >= meterHoldR || now - meterHoldRAt > 1500) { meterHoldR = m.dbR; meterHoldRAt = now }
        val flags = buildList {
            if (m.wind > 0) add("風" + "·".repeat(m.wind))
            if (m.limiting) add("LIM")
            if (m.occluded != 0) add(if (m.occluded == 1) "左マイク塞がり" else "右マイク塞がり")
            if (m.silenced) add("他のアプリがマイク使用中")
            if (m.gaps > 0) add("抜け${m.gaps}")
            if (m.degraded > 0) add("処理軽減${m.degraded}")
            if (m.externalLost) add("外部マイク外れ")
            if (m.mono) add("モノ")
            if (m.msRaw) add("MS（左=M 右=S）")
            if (e.monitorOn) add("🎧" + (if (settings.audioParams.monitor == com.myfilmcamera.audio.dsp.MonitorMode.DIRECT) "直接" else ""))
        }.joinToString(" ")
        val warn = m.occluded != 0 || m.silenced || m.gaps > 0 || m.externalLost || m.clip
        // 重心はなめらかに動かす（大きい音ほど速く追う）。静かなときは真ん中へ戻す
        val k = if (m.rmsDb > -60f) 0.35f else 0.05f
        meterPan += ((if (m.rmsDb > -70f) m.pan else 0f) - meterPan) * k
        meterCorr += (m.corr - meterCorr) * k
        meterRms = maxOf(m.rmsDb, meterRms - 1.2f)
        audioMeter = AudioMeterUi(meterShownL, meterShownR, meterHoldL, meterHoldR, m.clip, flags, warn, meterPan, meterCorr, meterRms)
        nrMeta?.let { drainAudioMeta(it) }
    }

    /** 音の 1 秒ごとの記録（A 行）を NR の記録へ移す。t は映像の最初のコマからの秒 */
    private fun drainAudioMeta(meta: com.myfilmcamera.record.NrMetaLog?) {
        val e = audioEngine ?: return
        val v0 = renderer.encoderFirstPtsNs
        while (true) {
            val (ns, row) = e.metaRows.poll() ?: break
            if (meta == null || v0 <= 0) continue
            meta.addLine(row.replaceFirst("A,,", String.format(java.util.Locale.US, "A,%.3f,", (ns - v0) / 1e9)))
        }
    }

    /** 機器の情報（メーターで毎秒 25 回描き直すので、抜き差し・設定の変更のときだけ取り直す） */
    private class DevInfo(val ext: List<com.myfilmcamera.audio.AudioRoute.Ext>, val chosen: android.media.AudioDeviceInfo?, val headphones: String?)
    private var devInfo: DevInfo? = null
    private var devInfoKey: Any? = null

    /** 音声の画面に出す状態 */
    private fun audioUi(): com.myfilmcamera.ui.AudioUi {
        val s = settings
        val a = s.audioParams
        val e = audioEngine
        val dk = Triple(menuTick, s.mic, audioRouteKey)
        val dev = devInfo?.takeIf { devInfoKey == dk } ?: DevInfo(
            com.myfilmcamera.audio.AudioRoute.externals(this), com.myfilmcamera.audio.AudioRoute.chooseInput(this, s.mic), AudioEngine.headphoneName(this),
        ).also { devInfo = it; devInfoKey = dk }
        val ext = dev.ext
        val status = listOf(
            "音源" to (e?.let { "${it.sourceLabel}・${it.formatLabel}" + (if (it.monoSkipped.isEmpty()) "" else "（左右が同じため飛ばした：${it.monoSkipped.joinToString("・")}）") }
                ?: if (!s.audio) "録音なし" else "待機メーター切（録画時に開く）"),
            "録音に使うマイク" to (dev.chosen?.let {
                if (it.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_MIC) "内蔵" else "外部：${it.productName}"
            } ?: "なし"),
            "USB・有線の機器" to (if (ext.isEmpty()) "未接続" else ext.joinToString("、") { "${it.name}：${it.role.label}（${it.reason}）" }),
            "イヤホン" to (dev.headphones ?: "なし"),
            "モニター" to (e?.monitorState ?: "録音のエンジンが止まっている"),
            "2本の差の学習" to (e?.let { String.format(java.util.Locale.US, "%.0f 秒", it.calibSeconds) } ?: (if (micCalibPrefs.contains(micCalibKey)) "保存済み" else "未学習")),
        )
        return com.myfilmcamera.ui.AudioUi(
            params = a, micIndex = if (!s.audio) 0 else s.mic.ordinal + 1,
            usbRole = ext.firstOrNull()?.role?.ordinal, recording = recording, headphones = dev.headphones,
            monitorOn = e?.monitorOn == true, monitorLatencyMs = e?.monitorLatencyMs ?: 0, monitorState = e?.monitorState ?: "録音のエンジンが止まっている",
            testing = audioTesting, meter = audioMeter,
            zoom01 = (kotlin.math.ln(maxOf(1f, zoom)) / kotlin.math.ln(5f)).coerceIn(0f, 1f), status = status,
            gainNowDb = audioEngine?.gainNowDb,
        )
    }

    /** 音声の画面からの変更。録画中は、録画中も変えられる設定（recordingLockKey が同じもの）だけを受け付ける */
    private fun setAudioParams(p: AudioParams) {
        val cur = settings.audioParams
        if (recording && p.recordingLockKey() != cur.recordingLockKey()) { showMessage("録画中は変えられません（止めてから）"); return }
        applySettings(settings.copy(audioParams = p.normalizedScene()))
    }

    private fun setAudioMic(i: Int) {
        if (recording) return
        if (i == 0) applySettings(settings.copy(audio = false))
        else {
            applySettings(settings.copy(audio = true, mic = MicInput.entries[i - 1]))
            if (!hasPermission(Manifest.permission.RECORD_AUDIO)) audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun setUsbRole(i: Int) {
        if (recording) return
        val ext = com.myfilmcamera.audio.AudioRoute.externals(this).firstOrNull() ?: return
        com.myfilmcamera.audio.AudioRoute.setRole(this, ext.name, com.myfilmcamera.audio.AudioRoute.Role.entries[i])
        onAudioDevicesChanged()
    }

    /** 音のテスト：音源ごとに 8 秒ずつ録り、結果（zip）を共有する */
    private fun runAudioTest() {
        if (recording || audioTesting) return
        if (!hasPermission(Manifest.permission.RECORD_AUDIO)) { audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO); return }
        audioTesting = true
        menuTick++
        stopAudioEngine()
        lifecycleScope.launch {
            val r = runCatching {
                withContext(Dispatchers.Default) {
                    com.myfilmcamera.audio.AudioDiag.run(this@MainActivity, version) { msg -> runOnUiThread { showMessage(msg) } }
                }
            }
            audioTesting = false
            menuTick++
            syncAudioEngine()
            r.onFailure { showMessage("音のテストに失敗：${it.message}") }
            r.onSuccess { res ->
                showMessage("音のテストが終わりました")
                if (!Share.file(this@MainActivity, res.zip, "application/zip", "音のテストの結果を送る", "MyFilmCamera $version の音のテスト\n${res.summary}"))
                    showMessage("共有できません")
            }
        }
    }

    /** 再生時に回す角度。画面の向きに描いた絵を、撮影時の端末の向きに合わせる */
    private fun videoOrientationHint(): Int {
        if (deviceOrientation == OrientationEventListener.ORIENTATION_UNKNOWN) return 0
        return (CameraController.snapOrientation(deviceOrientation) + displayDeg) % 360
    }

    // ------------------------------------------------------------ その他

    private fun maybeOpenCamera() {
        val st = surfaceTexture ?: return
        if (!resumed || !hasCameraPermission() || galleryOpen) return
        openJob?.cancel()
        openJob = lifecycleScope.launch {
            runCatching { controller.open(st) }
                .recoverCatching { e ->
                    // 4K・60p の流れを作れないとき：FHD・30p に下げて開き直す
                    if (e is kotlinx.coroutines.CancellationException || !controller.heavyVideo(settings)) throw e
                    showMessage("この大きさ・コマ数では撮れません。FHD 30p で撮ります")
                    applySettings(settings.copy(video4k = false, videoFps = 30))
                    controller.open(st)
                }
                .onSuccess {
                    val ps = controller.previewSize
                    texAspect = ps.width.toFloat() / ps.height
                    renderer.textureAspect = texAspect
                    renderer.textureSize = ps.width to ps.height
                }
                // 開き直しで取り消した分は知らせない
                .onFailure { if (it !is kotlinx.coroutines.CancellationException) showMessage(it.message ?: "カメラを開けません") }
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
        controller.displayDeg = displayDeg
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
        private const val OOM_MESSAGE = "メモリが足りません。MENUで記録画素数を標準にしてください"

        private fun nearest(list: List<Long>, v: Long): Long =
            list.minByOrNull { kotlin.math.abs(kotlin.math.ln(it.toDouble() / v)) } ?: v

        private fun stepEv(ev: Float, d: Int): Float =
            (((ev * 3).roundToInt() + d).coerceIn(-9, 9)) / 3f
    }
}
