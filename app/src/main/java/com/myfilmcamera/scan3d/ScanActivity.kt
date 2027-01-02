package com.myfilmcamera.scan3d

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.viewinterop.AndroidView
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Config
import com.google.ar.core.Session
import com.myfilmcamera.ui.keyFrame
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * 3D スキャンの画面（引継書「3D スキャン機能の仕様」）。ARCore にカメラを渡すので、撮影画面とは別の Activity にした。
 * 撮影画面は onPause で Camera2 を閉じ、ここから戻ると元のモードのまま開き直す。
 */
class ScanActivity : ComponentActivity() {
    private lateinit var engine: ScanEngine
    private lateinit var glView: GLSurfaceView
    private var session: Session? = null
    private var installRequested = false
    private var ui by mutableStateOf(ScanUi())
    private var error by mutableStateOf<String?>(null)
    private var levelDeg by mutableStateOf<Float?>(null)
    private var library by mutableStateOf<List<ScanLibrary.Item>?>(null)
    private var displayDeg = 90
    /** 速いシャッター（v0.73.0、ARCore の共有カメラ）。設定は scan3d の prefs、既定は入 */
    private val prefs by lazy { getSharedPreferences("scan3d", MODE_PRIVATE) }
    private var fastShutter = true
    /** 解析用にプレビューの動画（preview.mp4）も残すか。重いので既定は切（v0.100.0） */
    private var recordPreview by mutableStateOf(false)
    private var camera: ScanSharedCamera? = null
    private var shutterText by mutableStateOf<String?>(null)

    private val sensors = object : SensorEventListener {
        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        override fun onSensorChanged(e: SensorEvent) {
            when (e.sensor.type) {
                Sensor.TYPE_GYROSCOPE -> engine.onGyro(e.values[0], e.values[1], e.values[2], e.timestamp)
                Sensor.TYPE_GRAVITY -> {
                    engine.gravity = floatArrayOf(e.values[0], e.values[1], e.values[2])
                    // 撮影画面と同じ水準器（画面の座標での水平線の傾き）
                    val ax = e.values[0]; val ay = e.values[1]
                    val (r, u) = when (displayDeg) { 90 -> -ay to ax; 270 -> ay to -ax; 180 -> -ax to -ay; else -> ax to ay }
                    levelDeg = if (hypot(r, u) < 3f) null else Math.toDegrees(atan2(r, u).toDouble()).toFloat()
                }
            }
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) {}
        override fun onDisplayRemoved(id: Int) {}
        override fun onDisplayChanged(id: Int) { updateRotation() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // 処理中・保存前の仕上がりがあれば、前の画面の engine につなぎ直す（v0.63.2）
        engine = kept?.takeIf { it.keep } ?: ScanEngine(applicationContext) {}
        engine.onUi = { ui = it }
        kept = engine
        engine.checkInterrupted()
        // v0.102.0：カメラの一時的な誤りで「静止画なし」に落ちると、ずっとそのままだった（231505 は静止画 0 枚）。版が替わったら段を最初から試し直す
        val ver = packageManager.getPackageInfo(packageName, 0).longVersionCode
        if (prefs.getLong(KEY_TIER_VER, -1L) != ver) prefs.edit().putLong(KEY_TIER_VER, ver).putInt(KEY_STILL_TIER, 0).putBoolean(KEY_FAST, true).putString(KEY_FALLBACK, null).apply()
        fastShutter = prefs.getBoolean(KEY_FAST, true)
        recordPreview = prefs.getBoolean(KEY_RECORD, false); engine.recordPreview = recordPreview
        fallbackNote?.let { android.widget.Toast.makeText(this, it, android.widget.Toast.LENGTH_LONG).show(); fallbackNote = null }
        ScanWorkService.clearResult(this)
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 31)
        glView = GLSurfaceView(this).apply {
            preserveEGLContextOnPause = true
            setEGLContextClientVersion(3)
            setEGLConfigChooser(8, 8, 8, 8, 16, 0)
            setRenderer(object : GLSurfaceView.Renderer {
                override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) = engine.onSurfaceCreated()
                override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) = engine.onSurfaceChanged(w, h)
                override fun onDrawFrame(gl: GL10?) = engine.onDrawFrame()
            })
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }
        val scale = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean { engine.onScale(d.scaleFactor); return true }
        })
        var downX = 0f; var downY = 0f; var downT = 0L; var multi = false
        var lastX = 0f; var lastY = 0f
        glView.setOnTouchListener { v, e ->
            scale.onTouchEvent(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; downT = e.eventTime; multi = false; lastX = e.x; lastY = e.y }
                MotionEvent.ACTION_POINTER_DOWN -> multi = true
                MotionEvent.ACTION_MOVE -> {
                    // モデルを見ているときは 1 本指で回す
                    if (!multi && e.pointerCount == 1) engine.onDrag(e.x - lastX, e.y - lastY)
                    lastX = e.x; lastY = e.y
                }
                MotionEvent.ACTION_UP -> {
                    if (!multi && hypot(e.x - downX, e.y - downY) < 24f && e.eventTime - downT < 400) {
                        engine.onTap(e.x, e.y); v.performClick()
                    }
                }
            }
            true
        }
        setContent { Screen() }
    }

    override fun onResume() {
        super.onResume()
        engine.visible = true
        ScanWorkService.clearResult(this)
        engine.refreshUi()
        updateRotation()
        getSystemService(DisplayManager::class.java).registerDisplayListener(displayListener, null)
        resumed = true
        startCamera()
    }

    private var resumed = false
    private var sessionTries = 0
    private val uiHandler = android.os.Handler(android.os.Looper.getMainLooper())

    /** v0.76.2：カメラの誤りのすぐ後は ARCore が FatalException になることがあるので、少し待って 3 回まで開き直す */
    private fun startCamera() {
        if (!resumed) return
        if (restarting) { recreate(); return } // 作り直しを待つ間に画面を離れると、予約が消えて黒い画面のままになる
        if (session == null && !openSession()) {
            if (lastSessionFatal && sessionTries < 3) {
                sessionTries++
                error = "カメラを開き直しています…（$sessionTries/3）"
                uiHandler.postDelayed({ startCamera() }, 1500)
            }
            return
        }
        sessionTries = 0
        if (error?.startsWith("カメラを開き直しています") == true) error = null
        val s = session ?: return
        if (fastShutter) {
            // 共有カメラ：カメラを開いて流し始めてから ARCore を再開する（ScanSharedCamera.onActive）
            val c = camera ?: ScanSharedCamera(applicationContext, s, cacheDir, STILL_TIERS[prefs.getInt(KEY_STILL_TIER, 0).coerceIn(0, STILL_TIERS.size - 1)], onFail = { why -> runOnUiThread { fallBack(why) } },
                onInfo = { t -> runOnUiThread { shutterText = t } }).also { camera = it }
            val fell = prefs.getString(KEY_FALLBACK, null)
            engine.shutterInfo = { c.summary() + (fell?.let { " fallback: $it" } ?: "") }
            // v0.75.0：写真を静止画で撮る（露出は物に合わせる）
            c.onStill = engine::onStill
            val stillOn = STILL_TIERS[prefs.getInt(KEY_STILL_TIER, 0).coerceIn(0, STILL_TIERS.size - 1)] > 0
            engine.stillTaker = if (stillOn) c::takeStill else null; c.meter = engine::onMeter
            engine.stillBusy = { c.busy }
            engine.focusLock = { lock, mode -> c.afMode = mode; c.lockFocus(lock) }
            engine.lensFocalM = { c.lensFocalM }
            c.open()
            // v0.76.3：誤りが出ずにコマが来ない（静止画の流れでカメラが止まり、ファインダーが黒い）ことがあるので、5 s 見張る
            // モデルを見ている間は ARCore を進めないので、コマが来なくて当たり前
            val n0 = engine.camFrames; val v0 = engine.viewing
            uiHandler.postDelayed({
                if (resumed && fastShutter && !v0 && !engine.viewing && engine.camFrames - n0 < 10) fallBack("5 秒たってもカメラのコマが来ない")
            }, 5000)
        } else {
            try { s.resume() } catch (e: Exception) { error = "カメラを開けません：${e.message}"; return }
        }
        glView.onResume()
        getSystemService(SensorManager::class.java)?.let { sm ->
            sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let { sm.registerListener(sensors, it, SensorManager.SENSOR_DELAY_GAME) }
            sm.getDefaultSensor(Sensor.TYPE_GRAVITY)?.let { sm.registerListener(sensors, it, SensorManager.SENSOR_DELAY_UI) }
        }
    }

    override fun onPause() {
        resumed = false
        uiHandler.removeCallbacksAndMessages(null)
        engine.visible = false
        getSystemService(SensorManager::class.java)?.unregisterListener(sensors)
        getSystemService(DisplayManager::class.java).unregisterDisplayListener(displayListener)
        glView.onPause()
        if (fastShutter) camera?.close() else session?.pause()
        super.onPause()
    }

    override fun onDestroy() {
        // 処理中・保存前の仕上がりがあれば engine を残す（通知から開き直すとつながる）
        if (engine.keep) engine.onUi = {} else { engine.release(); if (kept === engine) kept = null }
        engine.stillTaker = null; engine.stillBusy = { false }; engine.focusLock = null
        camera?.onStill = null
        camera?.release(); camera = null
        session?.close()
        session = null
        super.onDestroy()
    }

    private fun updateRotation() {
        val r = display?.rotation ?: 1
        displayDeg = r * 90
        engine.setRotation(r)
    }

    /** ARCore の入れ込み・セッションの用意。続けられないときは false */
    private var lastSessionFatal = false
    private fun openSession(): Boolean {
        lastSessionFatal = false
        try {
            when (ArCoreApk.getInstance().requestInstall(this, !installRequested)) {
                ArCoreApk.InstallStatus.INSTALL_REQUESTED -> { installRequested = true; return false }
                else -> {}
            }
            val s = if (fastShutter) Session(this, java.util.EnumSet.of(Session.Feature.SHARED_CAMERA)) else Session(this)
            if (!fastShutter) { engine.shutterInfo = { "auto (ARCore)" }; engine.stillTaker = null; engine.stillBusy = { false }; engine.focusLock = null }
            chooseCameraConfig(s)
            val cfg = Config(s)
            val depthOk = s.isDepthModeSupported(Config.DepthMode.AUTOMATIC)
            cfg.depthMode = if (depthOk) Config.DepthMode.AUTOMATIC else Config.DepthMode.DISABLED
            cfg.focusMode = Config.FocusMode.AUTO
            // v0.100.0：新しいコマが来るまで待つ（約 30 fps）。以前は画面の速さ（60〜120 Hz）で同じコマを何度も処理・描画していた
            cfg.updateMode = Config.UpdateMode.BLOCKING
            cfg.planeFindingMode = Config.PlaneFindingMode.HORIZONTAL
            cfg.lightEstimationMode = Config.LightEstimationMode.DISABLED
            s.configure(cfg)
            session = s
            engine.attachSession(s)
            if (!depthOk) error = "この端末は ARCore の深度に対応していません"
            return true
        } catch (e: Exception) {
            error = "ARCore を使えません：${e.javaClass.simpleName} ${e.message ?: ""}"
            lastSessionFatal = e is com.google.ar.core.exceptions.FatalException
            return false
        }
    }

    /** 速いシャッターを使えなかったとき：自動に戻して画面を作り直す（理由は作り直した画面に出す） */
    private fun fallBack(why: String) {
        if (!fastShutter || isFinishing || restarting) return
        restarting = true
        prefs.edit().putString(KEY_FALLBACK, ((prefs.getString(KEY_FALLBACK, null)?.plus(" | ")) ?: "") + why).apply() // 理由を diag に残す
        // v0.76.2：静止画（JPEG）が大きすぎるとカメラの誤り（4 など）になる。小さくして 3 段まで試し、だめなら自動に戻す
        val tier = prefs.getInt(KEY_STILL_TIER, 0)
        if (tier + 1 < STILL_TIERS.size) {
            prefs.edit().putInt(KEY_STILL_TIER, tier + 1).apply()
            val next = STILL_TIERS[tier + 1]
            fallbackNote = if (next > 0) "静止画を横 $next 以下にして開き直しました（$why）" else "静止画なしで開き直しました（$why）"
        } else {
            prefs.edit().putBoolean(KEY_FAST, false).putInt(KEY_STILL_TIER, 0).apply()
            fallbackNote = "静止画で撮れなかったので、シャッターを自動に戻しました（$why）"
        }
        error = "カメラを開き直しています…"
        // カメラが誤りから戻るのを待ってから作り直す（すぐだと ARCore が FatalException になった）
        uiHandler.postDelayed({ if (!isFinishing) recreate() }, 1500)
    }
    private var restarting = false

    private fun toggleShutter() {
        prefs.edit().putBoolean(KEY_FAST, !fastShutter).apply()
        recreate()
    }

    /** CPU 画像の解像度がいちばん大きい設定（FHD まで）を選ぶ。一覧と結果は diag.txt に残す */
    private fun chooseCameraConfig(s: Session) {
        try {
            val filter = com.google.ar.core.CameraConfigFilter(s)
                .setFacingDirection(com.google.ar.core.CameraConfig.FacingDirection.BACK)
            val list = s.getSupportedCameraConfigs(filter)
            fun desc(c: com.google.ar.core.CameraConfig) =
                "cpu ${c.imageSize.width}x${c.imageSize.height} tex ${c.textureSize.width}x${c.textureSize.height} fps ${c.fpsRange.lower}-${c.fpsRange.upper} depth ${c.depthSensorUsage}"
            val i = ScanEngine.pickConfig(list.map { it.imageSize.width to it.imageSize.height }, list.map { it.fpsRange.upper })
            if (i >= 0) s.cameraConfig = list[i]
            engine.setCameraInfo(list.joinToString(" | ") { desc(it) }, if (i >= 0) desc(list[i]) else "default ${desc(s.cameraConfig)}")
        } catch (e: Exception) {
            engine.setCameraInfo("error ${e.javaClass.simpleName}: ${e.message}", "default")
        }
    }

    // ------------------------------------------------------------ 画面

    @androidx.compose.runtime.Composable
    private fun Screen() {
        Row(Modifier.fillMaxSize().background(Color.Black)) {
            Box(Modifier.weight(1f).fillMaxHeight()) {
                AndroidView({ glView }, Modifier.fillMaxSize())
                // 追跡が外れたら、最後の写真を半透明で重ねる（同じ眺めに戻すと ARCore が位置を取り戻しやすい）
                ui.lostThumb?.let { b ->
                    androidx.compose.foundation.Image(b.asImageBitmap(), null, Modifier.fillMaxSize(),
                        contentScale = androidx.compose.ui.layout.ContentScale.Crop, alpha = 0.45f)
                }
                Guide(Modifier.align(Alignment.TopStart).padding(8.dp))
                levelDeg?.let { Level(it) }
            }
            Panel(Modifier.width(184.dp).fillMaxHeight())
        }
    }

    @androidx.compose.runtime.Composable
    private fun Guide(m: Modifier) {
        val u = ui
        val text = error ?: u.message ?: when (u.phase) {
            ScanEngine.Phase.AIM -> if (!u.tracking) (u.lost ?: "端末をゆっくり動かして、まわりを見せてください") else "対象をタップすると、その下の机に範囲の箱を置きます"
            ScanEngine.Phase.READY -> "箱は物にぴったり（壁やカーテンを入れない）。ピンチで大きさ（${"%.2f".format(u.boxSize)} m）。ずれたらタップし直し"
            ScanEngine.Phase.SCANNING -> when (u.verdict) {
                ScanGuide.Verdict.NOT_TRACKING -> if (u.settling) "戻りました。落ち着くまで止めてください"
                    else (u.lost ?: "追跡が外れました") + "。半透明の写真と同じ眺めに戻してください"
                else -> null
            } ?: (if (u.unsharp) "ピントが合っていません（写真を撮りませんでした）。少し止まるか、模様のある所を画面に入れてください" else null)
            ?: (if (u.trouble) "箱の位置を確かめています（赤い箱）。少し前に撮った所へゆっくり戻すと、自動で直します" else u.movedMm?.let { "箱の位置を ${"%.0f".format(it)} mm 直しました" })
            ?: when (u.verdict) {
                ScanGuide.Verdict.BLUR -> "ゆっくり"
                ScanGuide.Verdict.GRAVITY -> "追跡が乱れています。止まってください"
                else -> if (u.fast) "ゆっくり（速いと追跡が切れます）" else if (u.photos >= 8) gapHint(u) ?: domeHint(u) ?: "まわりの点がすべて緑になりました。保存の前に、気になる所をもう一度（写真 ${u.photos}）"
                    else if (fastShutter) "物の真ん中の高さでほぼ水平に 1 周（各方向 4 枚）、斜め上 30° で 1 周、上 50° で 1 周（各方向 2 枚）、最後にほぼ真上から 4 枚。途中で物やまわりの物を動かさない。物から 0.3〜0.4 m、窓を背にしない（写真 ${u.photos}、80〜100 枚が目安）"
                    else "物の真ん中の高さでほぼ水平に 1 周（各方向 4 枚）、斜め上 30° で 1 周、上 50° で 1 周（各方向 2 枚）、最後にほぼ真上から 4 枚。途中で物やまわりの物を動かさない。物から 0.3〜0.4 m、ときどき止まると撮ります（写真 ${u.photos}、80〜100 枚が目安）"
            }
            ScanEngine.Phase.BUILDING -> u.message ?: "面を作っています…"
            ScanEngine.Phase.PREVIEW -> if (u.viewing) "1 本指で回す・ピンチで拡大。保存するか破棄してください" else "できました。保存するか破棄してください"
            ScanEngine.Phase.VIEW -> "保存したモデル。1 本指で回す・ピンチで拡大"
            ScanEngine.Phase.SAVING -> "保存しています…"
        }
        Text(text, color = Color.White, fontSize = 15.sp,
            modifier = m.background(Color(0x99000000), RoundedCornerShape(4.dp)).padding(horizontal = 10.dp, vertical = 6.dp))
    }

    @androidx.compose.runtime.Composable
    private fun Level(deg: Float) {
        val ok = abs(deg) < 1f
        Canvas(Modifier.fillMaxSize()) {
            val c = Offset(size.width / 2, size.height / 2)
            val len = size.width * 0.15f
            val rad = Math.toRadians(deg.toDouble())
            val dx = (kotlin.math.cos(rad) * len).toFloat(); val dy = (kotlin.math.sin(rad) * len).toFloat()
            drawLine(if (ok) Color(0xFF3CC85A) else Color(0xCCFFFFFF), Offset(c.x - dx, c.y - dy), Offset(c.x + dx, c.y + dy), if (ok) 4f else 2.5f)
        }
    }

    @androidx.compose.runtime.Composable
    private fun Panel(m: Modifier) {
        val u = ui
        // v0.76.1：情報は上でスクロール、ボタンは下に固定（診断の文字が長いとボタンが画面の外に押し出されていた）
        Column(m.background(Color(0xFF161616)).padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("3D スキャン（物体）", color = Color(0xFFF2EEE6), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Coverage(u.coverCounts, u.coverShort, Modifier.fillMaxWidth().height(60.dp))
                u.distM?.let { d ->
                    val p = engine.params
                    val ok = d >= p.bestDistMinM && d <= p.bestDistMaxM
                    val hint = if (d > p.bestDistMaxM) "近づくと細かくなる" else if (d < p.bestDistMinM) "近すぎ" else "ちょうどよい"
                    Text("距離 %.2f m（目安 %.2f〜%.2f）%s\n1 画素 約 %.1f mm".format(d, p.bestDistMinM, p.bestDistMaxM, hint, d / 117f * 1000),
                        color = if (ok) Color(0xFF3CC85A) else Color(0xFFFFB04C), fontSize = 12.sp)
                }
                Text(if (fastShutter) "シャッター：速い（静止画）" else "シャッター：自動（プレビュー）", color = Color(0xFFF2EEE6), fontSize = 12.sp)
                if (fastShutter) shutterText?.let { Text(it, color = Color(0xFFA8A398), fontSize = 12.sp) }
                if (u.phase == ScanEngine.Phase.SCANNING)
                    Text(if (u.fast) "速さ：速すぎ" else "速さ：よい", color = if (u.fast) Color(0xFFE5483B) else Color(0xFF3CC85A), fontSize = 12.sp)
                val info = buildString {
                    append("コマ ${u.keyframes}　ボクセル ${u.voxels / 1000}k")
                    if (u.full) append("\n上限に達しました")
                    u.dimsMm?.let { append("\n幅 %.0f × 奥 %.0f × 高 %.0f mm".format(it[0], it[1], it[2])) }
                    if (u.triangles > 0) append("\n三角形 ${u.triangles / 1000}k")
                }
                Text(info, color = Color(0xFFA8A398), fontSize = 12.sp)
                if (u.diag.isNotEmpty()) Text(u.diag, color = Color(0xFF777777), fontSize = 10.sp, lineHeight = 12.sp)
                val lib = library
                if (lib != null && (u.phase == ScanEngine.Phase.AIM || u.phase == ScanEngine.Phase.READY)) {
                    // 保存したスキャンの一覧（新しい順に 6 件）
                    if (lib.isEmpty()) Text("保存したスキャンはありません", color = Color(0xFFA8A398), fontSize = 12.sp)
                    for (it in lib.take(6)) Btn(it.name.removePrefix("Scan_"), true) { library = null; engine.openSaved(it.uri) }
                }
            }
            if (library != null && (u.phase == ScanEngine.Phase.AIM || u.phase == ScanEngine.Phase.READY)) {
                Btn("一覧を閉じる", true) { library = null }
                return@Column
            }
            when (u.phase) {
                ScanEngine.Phase.AIM, ScanEngine.Phase.READY -> {
                    Btn("開始", u.phase == ScanEngine.Phase.READY && error == null) { engine.start() }
                    Btn(if (fastShutter) "シャッター：速い ⇄" else "シャッター：自動 ⇄", true) { toggleShutter() }
                    Btn(if (recordPreview) "解析用の動画：入 ⇄" else "解析用の動画：切 ⇄", true) {
                        recordPreview = !recordPreview; engine.recordPreview = recordPreview
                        prefs.edit().putBoolean(KEY_RECORD, recordPreview).apply()
                    }
                    Btn("保存したものを見る", true) {
                        Thread { val l = runCatching { ScanLibrary.list(applicationContext) }.getOrDefault(emptyList()); runOnUiThread { library = l } }.start()
                    }
                }
                ScanEngine.Phase.VIEW -> Btn("閉じる", true) { engine.closeView() }
                ScanEngine.Phase.SCANNING -> {
                    // v0.76.1：誤タップで仕上げ・破棄が始まらないよう、3 秒以内にもう一度押したときだけ
                    // 壁や物陰で撮れない向きを案内から外す。外すのは、いま案内が指している升 1 つ
                    val t = ScanGuide.target(u.coverShort, u.camCell)
                    if (u.photos >= 8 && t >= 0) Btn("撮れない：" + toward(u.camCell, t).ifEmpty { "ここ" }, true) { engine.skipCell(t) }
                    if (u.skipped > 0) Btn("外した ${u.skipped} 向きを戻す", true) { engine.unskip() }
                    ConfirmBtn("停止して面を作る", ScanGuide.topMissing(u.coverShort).let { if (it > 0) "上からの写真が ${it} 方向ありません。もう一度押すと面を作る" else "もう一度押すと面を作る" }) { engine.stop() }
                    ConfirmBtn("破棄", "もう一度押すと破棄") { engine.discard() }
                }
                ScanEngine.Phase.BUILDING -> Btn(if (engine.cancelling) "中止しています…" else "中止して撮影に戻る", !engine.cancelling) { engine.cancelBuild() }
                ScanEngine.Phase.PREVIEW -> {
                    if (u.triangles > 0) Btn(if (u.viewing) "AR で重ねる" else "モデルを見る", true) { engine.toggleView() }
                    Btn(if (u.triangles > 0) "保存" else "記録だけ保存", true) { engine.save() }
                    ConfirmBtn("破棄", "もう一度押すと破棄") { engine.discard() }
                }
                else -> Btn("…", false) {}
            }
            Btn("戻る", u.phase != ScanEngine.Phase.SAVING && u.phase != ScanEngine.Phase.BUILDING) { finish() }
        }
    }

    /** 1 回目は文字を変えて待つだけ。3 秒以内の 2 回目で実行する */
    @androidx.compose.runtime.Composable
    private fun ConfirmBtn(label: String, confirm: String, onConfirm: () -> Unit) {
        var armed by androidx.compose.runtime.remember(label) { androidx.compose.runtime.mutableStateOf(false) }
        androidx.compose.runtime.LaunchedEffect(armed) { if (armed) { kotlinx.coroutines.delay(3000); armed = false } }
        Btn(if (armed) confirm else label, true) { if (armed) { armed = false; onConfirm() } else armed = true }
    }

    @androidx.compose.runtime.Composable
    private fun Btn(label: String, enabled: Boolean, onClick: () -> Unit) {
        Box(Modifier.fillMaxWidth().height(40.dp).keyFrame(false, enabled, 8.dp, onClick), contentAlignment = Alignment.Center) {
            Text(label, color = if (enabled) Color(0xFFF2EEE6) else Color(0xFF666666), fontSize = 14.sp, fontWeight = FontWeight.Bold)
        }
    }

    /** 方位 12 × 仰角 5 の升目。下が低い仰角。撮れた升は緑 */
    /**
     * 赤い点（写真のない向き、低い 3 段）への道案内（v0.62.0）。いまの位置が赤なら「止まる」、
     * そうでなければ一番近い赤い点へ「右へ／左へ ○°」「高く／低く」。赤がなければ null
     */
    /** v0.116.0：高さの段の間が空いている方位にいるとき、間の高さから撮ってもらう */
    private fun gapHint(u: ScanUi): String? { val g = u.gap ?: return null
        val d = "%.0f".format(abs(g[0])); val how = if (abs(g[0]) < 5f) "この高さで" else if (g[0] > 0) "カメラを約 ${d}° 高くして" else "カメラを約 ${d}° 低くして"
        return "上の段と下の段の写真がつながっていません（${"%.0f".format(g[1])}° の空き）。${how} 2〜3 枚撮ってください" }

    private fun domeHint(u: ScanUi): String? {
        val az = ScanParams.COVER_AZ
        val short = u.coverShort
        val miss = short.indices.filter { short[it] > 0 }
        if (miss.isEmpty()) return null
        val left = short.sum()
        val c = u.camCell
        if (c < 0) return "赤い点の方向から物を撮ってください（あと ${left} 枚、写真 ${u.photos}）"
        val t = ScanGuide.target(short, c)
        if (t == c) return "ここであと ${short[c]} 枚。止まる→少し横へずらす（5〜10 cm）をくり返す（全体であと ${left} 枚）"
        // v0.86.0：正面寄り（0〜20°）が足りないのに上から撮っているときは、まず高さを下げてもらう（凹凸の視差は正面寄りの写真で取る）
        val lowShort = (az until 2 * az).sumOf { short[it] }
        if (c / az >= 2 && lowShort > 0) return "カメラを物の真ん中の高さまで下げ、ほぼ水平に見て撮ってください（水平の段であと ${lowShort} 枚）"
        val ce = c / az
        // v0.131.0：水平と斜めがそろったら上から（くぼみの中・上の面はここからしか写らない）
        val top = ScanGuide.TOP_ROW
        if (miss.all { it / az >= top - 1 } && ce < top - 1) return "次は上から：カメラを約 50° の高さに上げ、見下ろして 1 周（あと ${left} 枚、写真 ${u.photos}）"
        if (miss.all { it / az == top } && ce < top) return "最後にほぼ真上から：約 70° の高さで 4 方向（あと ${left} 枚、写真 ${u.photos}）"
        return "赤い点へ：${toward(c, t)}、止まって撮る（あと ${left} 枚、写真 ${u.photos}）"
    }

    /** 升 c から升 t への行き方（同じ升なら空） */
    private fun toward(c: Int, t: Int): String {
        val az = ScanParams.COVER_AZ; val da = ScanGuide.azStep(c, t); val de = t / az - c / az; val deg = 360 / az
        val turn = when { da > 0 -> "右へ ${da * deg}° 回り"; da < 0 -> "左へ ${-da * deg}° 回り"; else -> "" }
        val up = when { de > 0 -> "高く"; de < 0 -> "低く"; else -> "" }
        return listOf(turn, up).filter { it.isNotEmpty() }.joinToString("、")
    }

    @androidx.compose.runtime.Composable
    private fun Coverage(counts: IntArray, short: IntArray, m: Modifier) {
        Canvas(m) {
            val cw = size.width / ScanParams.COVER_AZ; val ch = size.height / ScanParams.COVER_EL
            for (e in 0 until ScanParams.COVER_EL) for (a in 0 until ScanParams.COVER_AZ) {
                val n = counts[e * ScanParams.COVER_AZ + a]; val s = short[e * ScanParams.COVER_AZ + a]
                drawRect(when { n > 0 && s == 0 -> Color(0xFF3CC85A); n > 0 -> Color(0xFFD9B020)
                    s > 0 -> Color(0xFF7A2626); else -> Color(0xFF333333) },
                    Offset(a * cw + 1, size.height - (e + 1) * ch + 1), Size(cw - 2, ch - 2))
            }
        }
    }

    companion object {
        /** 画面を閉じても残す engine（処理中・保存前の仕上がりがあるときだけ） */
        @Volatile private var kept: ScanEngine? = null
        private const val KEY_FAST = "fast_shutter"
        private const val KEY_TIER_VER = "still_tier_version"
        private const val KEY_FALLBACK = "still_fallback"
        private const val KEY_RECORD = "record_preview"
        private const val KEY_STILL_TIER = "still_tier2" // v0.76.4：段の意味が変わったので前の値は使わない
        /** 静止画の幅の上限の段（4K 相当 → 2.5K → FHD） */
        private val STILL_TIERS = intArrayOf(4096, 1920, 0) // v0.76.4：YUV 4K 相当 → YUV FHD → 静止画なし
        /** 速いシャッターから戻したときの知らせ（作り直した画面に出す） */
        private var fallbackNote: String? = null
    }
}
