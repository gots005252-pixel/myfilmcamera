package com.myfilmcamera.scan3d

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.TotalCaptureResult
import android.os.Handler
import android.os.HandlerThread
import com.google.ar.core.Session
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * ARCore の共有カメラ（v0.73.0）。カメラを Camera2 で開いて ARCore に渡し、露出をアプリが決める（ScanShutter）。
 *
 * 流れ：開く → ARCore の面に流す（はじめ AUTO_MS は自動露出）→ 自動露出の露出量・ISO・明るさを覚える →
 * 手動の露出（シャッター 1/250 s を目標）に切り替え、明るさ（onLuma）を見て露出量を少しずつ合わせ続ける。
 * 手ぶれ補正（光学・電子）は切る（動くとレンズや画像が動き、姿勢の式が合わなくなる）。
 */
class ScanSharedCamera(
    context: Context,
    private val session: Session,
    private val onFail: (String) -> Unit,
    private val onInfo: (String) -> Unit,
) {
    private val cm = context.getSystemService(CameraManager::class.java)
    private val thread = HandlerThread("scan3d-cam").apply { start() }
    private val handler = Handler(thread.looper)
    private val shared = session.sharedCamera
    private val cameraId = session.cameraConfig.cameraId

    private var device: CameraDevice? = null
    private var capture: CameraCaptureSession? = null
    private var builder: CaptureRequest.Builder? = null
    @Volatile private var arActive = false
    @Volatile private var closing = false
    private var closed: CountDownLatch? = null

    // 端末の範囲
    private var isoMin = 50; private var isoMax = 3200
    private var tMinDev = ScanShutter.MIN_S; private var tMaxDev = ScanShutter.MAX_S

    // 露出の状態（handler のスレッドだけで触る）
    private var startMs = 0L
    private var manual = false
    private val autoE = ArrayList<Float>()
    private val autoIso = ArrayList<Float>()
    private var e = 0f
    private var cap = 0f
    private var target = 128f
    private var plan: ScanShutter.Plan? = null
    private var adjusts = 0
    @Volatile private var luma = -1f
    @Volatile private var lumaAtMs = 0L
    private var lastAdjustMs = 0L
    private var lastInfoMs = 0L
    @Volatile private var shotT = 0f
    @Volatile private var shotIso = 0

    /** 画面の平均の明るさ（8 bit の Y）。engine が数コマごとに送る */
    fun onLuma(y: Float) { luma = y; lumaAtMs = System.currentTimeMillis() }

    /** diag.txt に書く要約 */
    fun summary(): String {
        val p = plan
        return if (!manual || p == null) "fast (auto exposure yet) startup"
        else "fast target 1/${(1f / ScanShutter.TARGET_S).toInt()} s, now 1/%.0f s ISO %d (cap %.0f, auto E %.2f ms·ISO/100, luma target %.0f, adjusts %d)"
            .format(1f / p.timeS, p.iso, cap, e * 1000f / 100f, target, adjusts)
    }

    @SuppressLint("MissingPermission")
    fun open() {
        closing = false
        try {
            val ch = cm.getCameraCharacteristics(cameraId)
            ch.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)?.let { isoMin = it.lower; isoMax = it.upper }
            ch.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)?.let {
                tMinDev = it.lower / 1e9f; tMaxDev = it.upper / 1e9f
            }
            val latch = CountDownLatch(1); closed = latch
            val cb = shared.createARDeviceStateCallback(object : CameraDevice.StateCallback() {
                override fun onOpened(d: CameraDevice) { device = d; if (closing) d.close() else createSession(d) }
                override fun onDisconnected(d: CameraDevice) { d.close(); device = null }
                override fun onError(d: CameraDevice, err: Int) {
                    d.close(); device = null
                    if (!closing) onFail("カメラの誤り $err")
                }
                override fun onClosed(d: CameraDevice) { latch.countDown() }
            }, handler)
            cm.openCamera(cameraId, cb, handler)
        } catch (x: Exception) {
            closed?.countDown()
            onFail("${x.javaClass.simpleName} ${x.message ?: ""}")
        }
    }

    private fun createSession(d: CameraDevice) {
        try {
            val surfaces = ArrayList(shared.arCoreSurfaces)
            val b = d.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
            for (s in surfaces) b.addTarget(s)
            b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
            b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
            b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
            b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
            b.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF)
            builder = b
            manual = false; autoE.clear(); autoIso.clear(); plan = null
            @Suppress("DEPRECATION")
            d.createCaptureSession(surfaces, shared.createARSessionStateCallback(object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    capture = s
                    startMs = System.currentTimeMillis()
                    repeat()
                }
                override fun onConfigureFailed(s: CameraCaptureSession) { if (!closing) onFail("カメラの設定に失敗") }
                override fun onActive(s: CameraCaptureSession) {
                    if (arActive || closing) return
                    try {
                        session.resume()
                        arActive = true
                        shared.setCaptureCallback(captured, handler)
                    } catch (x: Exception) { onFail("ARCore を再開できません：${x.javaClass.simpleName} ${x.message ?: ""}") }
                }
            }, handler), handler)
        } catch (x: Exception) {
            if (!closing) onFail("${x.javaClass.simpleName} ${x.message ?: ""}")
        }
    }

    private fun repeat() {
        val s = capture ?: return; val b = builder ?: return
        try { s.setRepeatingRequest(b.build(), captured, handler) } catch (x: Exception) { if (!closing) onFail("露出を送れません：${x.message}") }
    }

    private val captured = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(s: CameraCaptureSession, req: CaptureRequest, r: TotalCaptureResult) {
            val tNs = r.get(android.hardware.camera2.CaptureResult.SENSOR_EXPOSURE_TIME) ?: return
            val iso = r.get(android.hardware.camera2.CaptureResult.SENSOR_SENSITIVITY) ?: return
            shotT = tNs / 1e9f; shotIso = iso
            control(tNs / 1e9f, iso)
        }
    }

    private fun control(tS: Float, iso: Int) {
        val now = System.currentTimeMillis()
        if (!manual) {
            if (now - startMs < AUTO_SKIP_MS) return
            autoE += tS * iso; autoIso += iso.toFloat()
            val lumaFresh = luma > 0 && now - lumaAtMs < 500
            val ready = now - startMs >= AUTO_MS && autoE.size >= 10
            // 明るさが来なければ、長めに待ってから目標 128 で切り替える
            if (!(ready && lumaFresh) && !(ready && now - startMs > AUTO_MS * 4)) return
            e = median(autoE); cap = ScanShutter.isoCap(median(autoIso), isoMax)
            target = if (lumaFresh) ScanShutter.lumaTarget(luma) else 128f
            manual = true
            apply(ScanShutter.split(e, isoMin, isoMax, cap, tMinDev, tMaxDev))
            return
        }
        // 手動：明るさを見て合わせる（新しい明るさが来て、前に変えてから 250 ms 以上）
        if (now - lastAdjustMs < 250 || luma <= 0 || lumaAtMs <= lastAdjustMs) return
        val eMin = isoMin * tMinDev.coerceAtLeast(ScanShutter.MIN_S)
        val eMax = isoMax * tMaxDev.coerceAtMost(ScanShutter.MAX_S)
        val ne = ScanShutter.next(e, luma, target, eMin, eMax)
        lastAdjustMs = now
        if (ne != e) { e = ne; adjusts++; apply(ScanShutter.split(e, isoMin, isoMax, cap, tMinDev, tMaxDev)) }
        else if (now - lastInfoMs > 500) info()
    }

    private fun apply(p: ScanShutter.Plan) {
        val b = builder ?: return
        b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
        b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, (p.timeS * 1e9).toLong())
        b.set(CaptureRequest.SENSOR_SENSITIVITY, p.iso)
        b.set(CaptureRequest.SENSOR_FRAME_DURATION, 33_333_333L)
        plan = p
        repeat()
        info()
    }

    private fun info() {
        lastInfoMs = System.currentTimeMillis()
        val t = shotT
        onInfo(if (t > 0f) "シャッター 1/%.0f s  ISO %d".format(1f / t, shotIso) else "シャッター 調整中")
    }

    /** ARCore を止めてからカメラを閉じる（閉じ終わるまで最大 1.5 s 待つ） */
    fun close() {
        closing = true
        if (arActive) { try { session.pause() } catch (x: Exception) {} ; arActive = false }
        handler.post {
            try { capture?.close() } catch (x: Exception) {}
            capture = null
            try { device?.close() } catch (x: Exception) {}
            device = null
        }
        closed?.await(1500, TimeUnit.MILLISECONDS)
    }

    fun release() { thread.quitSafely() }

    private fun median(a: List<Float>): Float = a.sorted()[a.size / 2]

    companion object {
        /** 開いた直後は自動露出が落ち着かないので使わない */
        const val AUTO_SKIP_MS = 600L
        /** 自動露出で測る時間 */
        const val AUTO_MS = 1500L
    }
}
