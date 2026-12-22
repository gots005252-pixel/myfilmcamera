package com.myfilmcamera.scan3d

import org.opencv.android.OpenCVLoader
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Rect
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * v0.92.0：撮影中の部品の 2D 検出（notes/spec_capture_primitives.md の L1）。
 * 入力はカメラの画像そのもの（ARCore の CPU 画像の輝度）。画面に描いた箱・部品の線は入らない（描画は GL の画面だけ）。
 * 箱の写る範囲だけを横 DET_W 画素に縮めて、直線（LSD）と楕円（Canny の輪郭に fitEllipse、当てはまりと周の長さで選ぶ）を探す。
 * 座標はすべて元の画像の画素。前回の検出と近い楕円は続いた回数を数える（画面の色分けに使う）。
 */
object ScanLive {
    const val DET_W = 960
    const val MIN_LINE_PX = 60.0       // 縮めた画像で
    const val MIN_AXIS_PX = 8.0
    const val FIT_ERR_PX = 1.0
    const val MIN_COVER = 0.75          // 輪郭の長さ ÷ 楕円の周
    const val MAX_LINES = 30        // 表示する本数の上限
    const val MAX_ELLIPSES = 10
    const val TRACK_PX = 60f            // 前回の部品と同じとみなす中心の距離（元の画像で。手持ちで 0.15 s の間に動く分）
    const val STEADY = 4                // この回数続けて見つかったものだけ表示する

    class Result(val ts: Long, val lines: FloatArray, val ellipses: FloatArray, val ms: Long)
    // ellipses：1 個 6 値（cx, cy, 長半径, 短半径, 角度°, 続いた回数）

    private val ready: Boolean by lazy { try { OpenCVLoader.initLocal() } catch (t: Throwable) { false } }
    private var prev = FloatArray(0)
    private var prevL = emptyList<FloatArray>()   // x0 y0 x1 y1 続いた回数

    /** y：輝度（w×h）、roi：元の画像での範囲 x0 y0 x1 y1。検出の専用スレッドから呼ぶ */
    fun detect(ts: Long, y: ByteArray, w: Int, h: Int, roi: IntArray): Result? {
        if (!ready) return null
        val t0 = System.nanoTime()
        val x0 = roi[0].coerceIn(0, w - 2); val y0 = roi[1].coerceIn(0, h - 2)
        val x1 = roi[2].coerceIn(x0 + 2, w); val y1 = roi[3].coerceIn(y0 + 2, h)
        val full = Mat(h, w, CvType.CV_8UC1); full.put(0, 0, y)
        val crop = full.submat(Rect(x0, y0, x1 - x0, y1 - y0))
        val s = min(1.0, DET_W.toDouble() / max(x1 - x0, y1 - y0))
        val im = Mat(); Imgproc.resize(crop, im, Size(), s, s, Imgproc.INTER_AREA)
        val back = { v: Double, o: Int -> (v / s + o).toFloat() }

        // 直線
        val lsd = Imgproc.createLineSegmentDetector()
        val lm = Mat(); lsd.detect(im, lm)
        val ls = ArrayList<FloatArray>()
        for (i in 0 until lm.rows()) {
            val v = lm.get(i, 0) ?: continue
            if (hypot(v[2] - v[0], v[3] - v[1]) < MIN_LINE_PX) continue
            ls += floatArrayOf(back(v[0], x0), back(v[1], y0), back(v[2], x0), back(v[3], y0), 1f)
        }
        ls.sortByDescending { hypot((it[2] - it[0]).toDouble(), (it[3] - it[1]).toDouble()) }
        // 前回と同じ直線（中点が近く、向きの差 5° 以内、長さの差 3 割以内）なら続いた回数を足す。表示は続いたものだけ
        for (l in ls) {
            val dx = l[2] - l[0]; val dy = l[3] - l[1]; val len = hypot(dx, dy)
            var bd = TRACK_PX
            for (q in prevL) {
                val qx = q[2] - q[0]; val qy = q[3] - q[1]; val ql = hypot(qx, qy)
                val d = hypot((l[0] + l[2] - q[0] - q[2]) / 2, (l[1] + l[3] - q[1] - q[3]) / 2)
                if (d < bd && abs(dx * qy - dy * qx) < 0.087f * len * ql && abs(len - ql) < 0.3f * len) { bd = d; l[4] = q[4] + 1 }
            }
        }
        prevL = ls
        val shown = ls.filter { it[4] >= STEADY }.take(MAX_LINES)
        val lines = FloatArray(shown.size * 4).also { a -> shown.forEachIndexed { i, l -> l.copyInto(a, i * 4, 0, 4) } }

        // 楕円
        val bl = Mat(); Imgproc.GaussianBlur(im, bl, Size(5.0, 5.0), 0.0)
        val ed = Mat(); Imgproc.Canny(bl, ed, 30.0, 90.0)
        val cs = ArrayList<MatOfPoint>(); val hier = Mat()
        Imgproc.findContours(ed, cs, hier, Imgproc.RETR_LIST, Imgproc.CHAIN_APPROX_NONE)
        val es = ArrayList<FloatArray>()
        for (c in cs) {
            val n = c.rows()
            if (n < 40) { c.release(); continue }
            val p2 = MatOfPoint2f(*c.toArray())
            val r = Imgproc.fitEllipse(p2)
            val a = r.size.width / 2; val b = r.size.height / 2
            val big = max(a, b); val small = min(a, b)
            if (small >= MIN_AXIS_PX && small / big > 0.15 && big < DET_W / 2.0) {
                val th = r.angle * PI / 180; val ct = cos(th); val st = sin(th)
                var err = 0.0
                for (q in p2.toArray()) {
                    val dx = q.x - r.center.x; val dy = q.y - r.center.y
                    val u = (dx * ct + dy * st) / a; val v = (-dx * st + dy * ct) / b
                    err += abs(sqrt(u * u + v * v) - 1) * small
                }
                err /= n
                val per = PI * (3 * (a + b) - sqrt((3 * a + b) * (a + 3 * b)))
                if (err < FIT_ERR_PX && n >= MIN_COVER * per)
                    es += floatArrayOf(back(r.center.x, x0), back(r.center.y, y0), (big / s).toFloat(), (small / s).toFloat(),
                        (if (a >= b) r.angle else r.angle + 90).toFloat(), 1f)
            }
            p2.release(); c.release()
        }
        // 縁の内外で二重に出た楕円は 1 つに（大きい方を残す）
        es.sortByDescending { it[2] }
        val keep = ArrayList<FloatArray>()
        for (e in es) if (keep.none { k -> hypot((k[0] - e[0]).toDouble(), (k[1] - e[1]).toDouble()) < 6 && abs(k[2] - e[2]) < 0.08f * k[2] }) keep += e
        // 前回と同じ楕円なら続いた回数を足す
        for (e in keep) {
            var best = -1; var bd = TRACK_PX
            for (j in 0 until prev.size / 6) {
                val d = hypot((prev[j * 6] - e[0]).toDouble(), (prev[j * 6 + 1] - e[1]).toDouble()).toFloat()
                if (d < bd && abs(prev[j * 6 + 2] - e[2]) < 0.15f * e[2]) { bd = d; best = j }
            }
            if (best >= 0) e[5] = prev[best * 6 + 5] + 1
        }
        prev = FloatArray(keep.size * 6).also { a -> keep.forEachIndexed { i, e -> e.copyInto(a, i * 6) } }
        val good = keep.filter { it[5] >= STEADY }.take(MAX_ELLIPSES)
        val ell = FloatArray(good.size * 6).also { a -> good.forEachIndexed { i, e -> e.copyInto(a, i * 6) } }
        listOf(full, crop, im, lm, bl, ed, hier).forEach { it.release() }
        return Result(ts, lines, ell, (System.nanoTime() - t0) / 1_000_000)
    }

    fun reset() { prev = FloatArray(0); prevL = emptyList() }
}
