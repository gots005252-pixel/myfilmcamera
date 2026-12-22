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

/** OpenCV の用意。撮影中の検出・見張りが全コアを奪って ARCore を待たせないよう、OpenCV の中の並列は切る（v0.100.0） */
internal object ScanCv {
    val ready: Boolean by lazy { try { OpenCVLoader.initLocal().also { if (it) org.opencv.core.Core.setNumThreads(1) } } catch (t: Throwable) { false } }
}

/**
 * v0.92.0：撮影中の部品の 2D 検出（notes/spec_capture_primitives.md の L1）。
 * 入力はカメラの画像そのもの（ARCore の CPU 画像の輝度）。画面に描いた箱・部品の線は入らない（描画は GL の画面だけ）。
 * 箱の写る範囲だけを横 DET_W 画素に縮めて、直線（LSD）と楕円（Canny の輪郭を角で切って fitEllipse、当てはまりと見えた範囲で選ぶ）を探す。
 * 座標はすべて元の画像の画素。コマをまたぐ積み上げは ScanLiveMap（3D）。
 */
object ScanLive {
    const val DET_W = 960
    const val MIN_LINE_PX = 16.0       // 縮めた画像で
    const val MIN_AXIS_PX = 5.0
    const val FIT_ERR_PX = 1.2
    const val MIN_COVER = 0.2           // 見えた範囲の割合（弧は約 70° 以上。v0.101.0：短い線・弧も拾う）
    const val MIN_ARC_PTS = 18
    const val MAX_LINES = 250       // 1 コマで積み上げに回す上限
    const val MAX_ELLIPSES = 40

    /** y：先頭の w×h が輝度、roi：元の画像での範囲 x0 y0 x1 y1。検出の専用スレッドから呼ぶ */
    fun detect(ts: Long, y: ByteArray, w: Int, h: Int, roi: IntArray): ScanLiveMap.Result? {
        if (!ScanCv.ready) return null
        val t0 = System.nanoTime()
        val x0 = roi[0].coerceIn(0, w - 2); val y0 = roi[1].coerceIn(0, h - 2)
        val x1 = roi[2].coerceIn(x0 + 2, w); val y1 = roi[3].coerceIn(y0 + 2, h)
        val full = Mat(h, w, CvType.CV_8UC1); full.put(0, 0, y, 0, w * h)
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
        val lines = FloatArray(min(ls.size, MAX_LINES) * 4).also { a -> for (k in 0 until a.size / 4) ls[k].copyInto(a, k * 4, 0, 4) }

        // 楕円
        val bl = Mat(); Imgproc.GaussianBlur(im, bl, Size(5.0, 5.0), 0.0)
        val ed = Mat(); Imgproc.Canny(bl, ed, 30.0, 90.0)
        val cs = ArrayList<MatOfPoint>(); val hier = Mat()
        Imgproc.findContours(ed, cs, hier, Imgproc.RETR_LIST, Imgproc.CHAIN_APPROX_NONE)
        val es = ArrayList<FloatArray>(); val ms = ArrayList<Int>()
        for (c in cs) {
            // v0.96.0：輪郭を角で切り、なめらかな部分ごとに楕円の弧を当てる（閉じていなくてよい）
            if (c.rows() >= MIN_ARC_PTS) for (part in split(c.toArray())) {
                val n = part.size
                val p2 = MatOfPoint2f(*part)
                val r = Imgproc.fitEllipse(p2); p2.release()
                val a = r.size.width / 2; val b = r.size.height / 2
                val big = max(a, b); val small = min(a, b)
                if (!(small >= MIN_AXIS_PX && small / big > 0.15 && big < DET_W / 2.0)) continue
                val th = (if (a >= b) r.angle else r.angle + 90) * PI / 180; val ct = cos(th); val st = sin(th)
                var err = 0.0; var mask = 0
                for (q in part) {
                    val dx = q.x - r.center.x; val dy = q.y - r.center.y
                    val u = (dx * ct + dy * st) / big; val v = (-dx * st + dy * ct) / small
                    err += abs(sqrt(u * u + v * v) - 1) * small
                    mask = mask or (1 shl Math.floorMod(Math.floor(kotlin.math.atan2(v, u) / (2 * PI) * ScanLiveMap.SEG).toInt(), ScanLiveMap.SEG))
                }
                err /= n
                // 短い弧ほど楕円が決まらないので、当てはまりを厳しくする
                val cov = Integer.bitCount(mask) / ScanLiveMap.SEG.toDouble()
                if (cov < MIN_COVER || err > FIT_ERR_PX * min(1.0, 0.4 + cov)) continue
                es += floatArrayOf(back(r.center.x, x0), back(r.center.y, y0), (big / s).toFloat(), (small / s).toFloat(), (th * 180 / PI).toFloat()); ms += mask
            }
            c.release()
        }
        // 縁の内外・同じ円の別の弧は 1 つに（大きい方を残し、見えた範囲を足す）
        val keep = ArrayList<Int>()
        for (i in es.indices.sortedByDescending { Integer.bitCount(ms[it]) * 1000 + es[it][2].toInt() }) {
            val e = es[i]
            val k = keep.firstOrNull { val g = es[it]; hypot((g[0] - e[0]).toDouble(), (g[1] - e[1]).toDouble()) < max(6f, 0.05f * g[2]) && abs(g[2] - e[2]) < 0.08f * g[2] }
            if (k == null) keep += i else if (abs(es[k][4] - e[4]) < 15) ms[k] = ms[k] or ms[i]
        }
        val sel = keep.take(MAX_ELLIPSES)
        val ell = FloatArray(sel.size * 5).also { a -> sel.forEachIndexed { k, i -> es[i].copyInto(a, k * 5, 0, 5) } }
        val arcs = IntArray(sel.size) { ms[sel[it]] }
        listOf(full, crop, im, lm, bl, ed, hier).forEach { it.release() }
        return ScanLiveMap.Result(ts, lines, ell, arcs, (System.nanoTime() - t0) / 1_000_000)
    }

    /** 輪郭を、曲がりの急な所（前後 7 点の向きの差 50° 超。開いた輪郭の端の折り返しも含む）で切る */
    private fun split(c: Array<org.opencv.core.Point>): List<Array<org.opencv.core.Point>> {
        val n = c.size; val k = 7
        val cut = BooleanArray(n) { i ->
            val a = c[(i - k + n) % n]; val b = c[i]; val d = c[(i + k) % n]
            val x1 = b.x - a.x; val y1 = b.y - a.y; val x2 = d.x - b.x; val y2 = d.y - b.y
            x1 * x2 + y1 * y2 < 0.64 * hypot(x1, y1) * hypot(x2, y2) || (x1 == 0.0 && y1 == 0.0)
        }
        val i0 = cut.indexOf(true)
        if (i0 < 0) return listOf(c)
        val out = ArrayList<Array<org.opencv.core.Point>>(); val run = ArrayList<org.opencv.core.Point>()
        for (j in 1..n) { val i = (i0 + j) % n; if (cut[i]) { if (run.size >= MIN_ARC_PTS) out += run.toTypedArray(); run.clear() } else run += c[i] }
        return out
    }
}
