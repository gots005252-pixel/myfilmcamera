package com.myfilmcamera.render

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * ジャイロで前のコマを今のコマに重ねる（時間方向のノイズリダクション用）。
 *
 * 手持ちでは毎コマ少しずつ向きが変わり、前のコマと同じ位置を比べると「動いた」と判定されて
 * 前のコマと混ぜられない（ノイズが残る）。ジャイロの回転から前のコマの位置を計算し、ずらして重ねる。
 *
 * ジャイロの軸（端末の向き）と映像の軸（センサーの向き・映像の変換）の対応は機種や持ち方で変わるので、
 * 測光用の小さな画像（64×48）で 16 通りの対応を試し、いちばんよく重なるものを自動で選ぶ（選べるまでは使わない）。
 */
class GyroWarp(context: Context) : SensorEventListener {
    private val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val thread = HandlerThread("GyroWarp").apply { start() }
    private val handler = Handler(thread.looper)
    private val lock = Any()
    private val ts = LongArray(RING)
    private val w = Array(RING) { FloatArray(3) }
    private var head = 0
    private var count = 0

    val available: Boolean get() = sm?.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null

    fun start() {
        val s = sm ?: return
        val g = s.getDefaultSensor(Sensor.TYPE_GYROSCOPE) ?: return
        s.registerListener(this, g, SensorManager.SENSOR_DELAY_FASTEST, handler)
    }

    fun stop() { sm?.unregisterListener(this) }

    override fun onSensorChanged(e: SensorEvent) {
        synchronized(lock) {
            ts[head] = e.timestamp
            w[head][0] = e.values[0]; w[head][1] = e.values[1]; w[head][2] = e.values[2]
            head = (head + 1) % RING
            if (count < RING) count++
        }
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    /** 時刻 t0 → t1 [ns]（SensorEvent・カメラのタイムスタンプと同じ時計）の回転 [rad]（端末の軸）。足りなければ null */
    fun rotation(t0: Long, t1: Long): FloatArray? {
        if (t1 <= t0) return floatArrayOf(0f, 0f, 0f)
        synchronized(lock) {
            if (count < 2) return null
            val newest = ts[(head - 1 + RING) % RING]
            val oldest = ts[(head - count + RING) % RING]
            if (t0 < oldest || t1 > newest + 20_000_000L) return null
            val out = FloatArray(3)
            // 区間ごとに角速度 × 重なる時間を足す（サンプルの間は前の値のまま）
            for (k in 0 until count - 1) {
                val i = (head - count + k + RING) % RING
                val j = (i + 1) % RING
                val a = maxOf(ts[i], t0)
                val b = minOf(ts[j], t1)
                if (b <= a) continue
                val dt = (b - a) / 1e9f
                for (c in 0..2) out[c] += w[i][c] * dt
            }
            // 最新のサンプルより後ろは最新の値で
            if (t1 > newest) { val dt = (t1 - maxOf(newest, t0)) / 1e9f; for (c in 0..2) out[c] += w[(head - 1 + RING) % RING][c] * dt }
            return out
        }
    }

    fun release() { stop(); thread.quitSafely() }

    companion object {
        private const val RING = 2048

        /**
         * 端末の回転 g（x, y, z）を映像の回転（上下の傾き・左右の振り・光軸まわり）に直す。
         * map は 0〜15：bit0 = 左右と上下に x・y のどちらを使うか、bit1〜3 = それぞれの符号
         */
        fun toCamera(g: FloatArray, map: Int): FloatArray {
            val swap = map and 1 != 0
            val sp = if (map and 2 != 0) -1f else 1f
            val st = if (map and 4 != 0) -1f else 1f
            val sr = if (map and 8 != 0) -1f else 1f
            val pan = sp * (if (swap) g[1] else g[0])
            val tilt = st * (if (swap) g[0] else g[1])
            return floatArrayOf(tilt, pan, sr * g[2])
        }

        /**
         * 映像の座標（0〜1）での射影変換（3×3、列優先：GLSL の mat3 にそのまま渡せる）。今のコマの点 → 前のコマの点。
         * @param r 映像の回転（上下・左右・光軸まわり）[rad]
         * @param fu 焦点距離（映像の幅を 1 とした値）
         * @param aspect 映像の幅 ÷ 高さ
         * @param prevScale 前のコマの像の大きさ ÷ 今のコマの像の大きさ（ピントの移動で像の大きさが変わる「ブリージング」の分）
         */
        fun homography(r: FloatArray, fu: Float, aspect: Float, prevScale: Float = 1f): FloatArray {
            val fv = fu * aspect
            // ロドリゲスの回転行列
            val th = sqrt(r[0] * r[0] + r[1] * r[1] + r[2] * r[2])
            val R = FloatArray(9)
            if (th < 1e-9f) { R[0] = 1f; R[4] = 1f; R[8] = 1f } else {
                val kx = r[0] / th; val ky = r[1] / th; val kz = r[2] / th
                val c = cos(th); val s = sin(th); val v = 1 - c
                R[0] = c + kx * kx * v; R[1] = kx * ky * v - kz * s; R[2] = kx * kz * v + ky * s
                R[3] = ky * kx * v + kz * s; R[4] = c + ky * ky * v; R[5] = ky * kz * v - kx * s
                R[6] = kz * kx * v - ky * s; R[7] = kz * ky * v + kx * s; R[8] = c + kz * kz * v
            }
            // H = K R K⁻¹、K = [[fu,0,0.5],[0,fv,0.5],[0,0,1]]
            val K = floatArrayOf(fu, 0f, 0.5f, 0f, fv, 0.5f, 0f, 0f, 1f)
            val Ki = floatArrayOf(1 / fu, 0f, -0.5f / fu, 0f, 1 / fv, -0.5f / fv, 0f, 0f, 1f)
            val KR = mul(K, R)
            var H = mul(KR, Ki)
            // 前のコマの像は prevScale 倍の大きさ：中心まわりに拡大する
            if (prevScale != 1f) {
                val s = prevScale
                H = mul(floatArrayOf(s, 0f, 0.5f * (1 - s), 0f, s, 0.5f * (1 - s), 0f, 0f, 1f), H)
            }
            // 行優先 → 列優先
            return floatArrayOf(H[0], H[3], H[6], H[1], H[4], H[7], H[2], H[5], H[8])
        }

        private fun mul(a: FloatArray, b: FloatArray): FloatArray {
            val o = FloatArray(9)
            for (i in 0..2) for (j in 0..2) { var s = 0f; for (k in 0..2) s += a[i * 3 + k] * b[k * 3 + j]; o[i * 3 + j] = s }
            return o
        }

        /** 列優先の H で点 (u, v) を写す */
        fun apply(h: FloatArray, u: Float, v: Float, out: FloatArray) {
            val x = h[0] * u + h[3] * v + h[6]
            val y = h[1] * u + h[4] * v + h[7]
            val z = h[2] * u + h[5] * v + h[8]
            out[0] = x / z; out[1] = y / z
        }
    }

    /**
     * 軸の対応を自動で選ぶ。測光の小さな画像（明るさの対数）を前回と比べ、16 通りの重ね方の誤差を貯める。
     * 十分に動いた（0.5〜6°）回だけ数え、12 回以上で、いちばん重なる対応が他より明らかによければ決める。
     */
    class AxisSolver(private val w: Int, private val h: Int) {
        private val score = DoubleArray(16)
        private var votes = 0
        @Volatile var map: Int = -1
            private set
        private var prev: FloatArray? = null
        private var prevTs = 0L
        private val pt = FloatArray(2)

        fun preset(m: Int) { map = m }

        /**
         * @param img 今回の画像（NR の座標の向き：左下原点の uv で、行ごとに w 個）
         * @return 新たに決まったら true
         */
        fun feed(img: FloatArray, t: Long, gyro: (Long, Long) -> FloatArray?, fu: Float, aspect: Float): Boolean {
            val p = prev
            val pts = prevTs
            prev = img.copyOf(); prevTs = t
            if (map >= 0 || p == null) return false
            val g = gyro(pts, t) ?: return false
            val mag = sqrt(g[0] * g[0] + g[1] * g[1] + g[2] * g[2])
            if (mag < 0.009f || mag > 0.1f) return false
            val e0 = err(img, p, null)
            if (e0 < 1e-4) return false
            for (m in 0 until 16) score[m] += err(img, p, homography(toCamera(g, m), fu, aspect)) / e0
            votes++
            if (votes < 12) return false
            val order = (0 until 16).sortedBy { score[it] }
            val best = score[order[0]] / votes
            // 光軸まわりの符号だけ違う相手は、手持ちでは回転が小さく差がつきにくいので、その次と比べる
            val rival = order.drop(1).first { it != (order[0] xor 8) }
            val second = score[rival] / votes
            if (best < 0.8 && second - best > 0.05) { map = order[0]; return true }
            if (votes > 60) { score.fill(0.0); votes = 0 }   // 決まらなければやり直す
            return false
        }

        /** 今の画像と、前の画像を H で引いたものの差の平均（端を除く） */
        private fun err(cur: FloatArray, prev: FloatArray, hm: FloatArray?): Double {
            var s = 0.0; var n = 0
            for (y in 4 until h - 4) for (x in 4 until w - 4) {
                val u = (x + 0.5f) / w; val v = (y + 0.5f) / h
                val (pu, pv) = if (hm == null) u to v else { apply(hm, u, v, pt); pt[0] to pt[1] }
                val fx = pu * w - 0.5f; val fy = pv * h - 0.5f
                if (fx < 0 || fy < 0 || fx > w - 1.001f || fy > h - 1.001f) continue
                val x0 = fx.toInt(); val y0 = fy.toInt(); val ax = fx - x0; val ay = fy - y0
                val a = prev[y0 * w + x0]; val b = prev[y0 * w + x0 + 1]; val c = prev[(y0 + 1) * w + x0]; val d = prev[(y0 + 1) * w + x0 + 1]
                val q = (a + (b - a) * ax) * (1 - ay) + (c + (d - c) * ax) * ay
                s += abs(cur[y * w + x] - q); n++
            }
            return if (n < (w - 8) * (h - 8) / 2) Double.MAX_VALUE / 32 else s / n
        }
    }
}
