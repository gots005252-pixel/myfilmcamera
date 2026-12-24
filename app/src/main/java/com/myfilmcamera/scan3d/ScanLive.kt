package com.myfilmcamera.scan3d

import org.opencv.android.OpenCVLoader
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.Rect
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min

/** OpenCV の用意。撮影中の検出・見張りが全コアを奪って ARCore を待たせないよう、OpenCV の中の並列は切る（v0.100.0） */
internal object ScanCv {
    val ready: Boolean by lazy { try { OpenCVLoader.initLocal().also { if (it) org.opencv.core.Core.setNumThreads(1) } } catch (t: Throwable) { false } }
}

/**
 * v0.92.0：撮影中の部品の 2D 検出（notes/spec_capture_primitives.md の L1）。
 * 入力はカメラの画像そのもの（ARCore の CPU 画像の輝度）。画面に描いた箱・部品の線は入らない（描画は GL の画面だけ）。
 * 箱の写る範囲だけを横 DET_W 画素に縮めて、直線（LSD）と楕円（Canny の輪郭 → ScanArcs）を探す。
 * 座標はすべて元の画像の画素。コマをまたぐ積み上げは ScanLiveMap（3D）。
 */
object ScanLive {
    const val DET_W = 720       // v0.110.0：960 → 720（直線の検出の所要が半分。撮影中の表示だけに使う）
    const val MIN_LINE_PX = 16.0       // 縮めた画像で
    const val MAX_LINES = 250       // 1 コマで積み上げに回す上限

    /** y：先頭の w×h が輝度、roi：元の画像での範囲 x0 y0 x1 y1。検出の専用スレッドから呼ぶ */
    /** 検出の結果と、代表コマ（ScanForms）に使う輪郭・特徴点（want のときだけ） */
    class Found(val res: ScanLiveMap.Result, val edges: List<FloatArray>, val kp: FloatArray, val des: LongArray)

    fun detect(ts: Long, y: ByteArray, w: Int, h: Int, roi: IntArray, want: Boolean = false): Found? {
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
        val raw = (0 until lm.rows()).mapNotNull { i -> lm.get(i, 0) }

        // 楕円
        val bl = Mat(); Imgproc.GaussianBlur(im, bl, Size(5.0, 5.0), 0.0)
        val ed = Mat(); Imgproc.Canny(bl, ed, 30.0, 90.0)
        val cs = ArrayList<MatOfPoint>(); val hier = Mat()
        Imgproc.findContours(ed, cs, hier, Imgproc.RETR_LIST, Imgproc.CHAIN_APPROX_NONE)
        val con = cs.mapNotNull { c -> val n = c.rows(); val xy = if (n < ScanArcs.MIN_PTS) null else IntArray(n * 2).also { c.get(0, 0, it) }; c.release(); xy?.let { v -> DoubleArray(v.size) { v[it].toDouble() } } }
        val arc = ScanArcs.find(con, s)
        val ls = ScanArcs.lines(raw, arc, MIN_LINE_PX)
        val lines = FloatArray(min(ls.size, MAX_LINES) * 4) { back(ls[it / 4][it % 4], if (it % 2 == 0) x0 else y0) }
        val ell = FloatArray(arc.size * 5) { k -> val e = arc[k / 5]; when (k % 5) { 0 -> back(e.cx, x0); 1 -> back(e.cy, y0); 2 -> (e.a / s).toFloat(); 3 -> (e.b / s).toFloat(); else -> (e.th * 180 / PI).toFloat() } }
        val arcs = IntArray(arc.size) { arc[it].mask }
        val edges = if (want) con.map { c -> FloatArray(c.size) { back(c[it], if (it % 2 == 0) x0 else y0) } } else emptyList()
        val (kp, des) = if (want) features(full) else FloatArray(0) to LongArray(0)
        listOf(full, crop, im, lm, bl, ed, hier).forEach { it.release() }
        return Found(ScanLiveMap.Result(ts, lines, ell, arcs, (System.nanoTime() - t0) / 1_000_000), edges, kp, des)
    }

    /** v0.106.0：代表コマの特徴点。横 1280 で角を 1/10 画素まで求め、ORB の記述子をつける（detect2d.py の orb と同じ） */
    private fun features(full: Mat): Pair<FloatArray, LongArray> {
        val s = min(1.0, 1280.0 / max(full.cols(), full.rows())); val im = Mat(); Imgproc.resize(full, im, Size(), s, s, Imgproc.INTER_AREA)
        val c = MatOfPoint(); Imgproc.goodFeaturesToTrack(im, c, 1800, 0.002, 6.0, Mat(), 5, false, 0.04)
        if (c.empty()) { im.release(); c.release(); return FloatArray(0) to LongArray(0) }
        val p = org.opencv.core.MatOfPoint2f(*c.toArray()); c.release()
        Imgproc.cornerSubPix(im, p, Size(4.0, 4.0), Size(-1.0, -1.0), org.opencv.core.TermCriteria(3, 20, 0.03))
        // compute は向きを求めないので、まわり半径 15 の明るさの重心の向きを自分で入れる
        val w = im.cols(); val h = im.rows(); val g = ByteArray(w * h); im.get(0, 0, g)
        val kps = org.opencv.core.MatOfKeyPoint(*p.toArray().map { q -> val x = Math.round(q.x).toInt(); val y = Math.round(q.y).toInt(); var mx = 0L; var my = 0L
            for (dy in -15..15) for (dx in -15..15) if (dx * dx + dy * dy <= 225) { val a = x + dx; val b = y + dy; if (a in 0 until w && b in 0 until h) { val v = g[b * w + a].toInt() and 255; mx += dx * v; my += dy * v } }
            org.opencv.core.KeyPoint(q.x.toFloat(), q.y.toFloat(), 31f, ((Math.toDegrees(kotlin.math.atan2(my.toDouble(), mx.toDouble())) + 360) % 360).toFloat()) }.toTypedArray())
        val bl = Mat(); Imgproc.GaussianBlur(im, bl, Size(0.0, 0.0), 1.2); val d = Mat(); orb.compute(bl, kps, d)
        val k = kps.toArray(); val raw = ByteArray(k.size * 32); if (!d.empty()) d.get(0, 0, raw); val lb = java.nio.ByteBuffer.wrap(raw).asLongBuffer()
        val out = FloatArray(k.size * 2) { val v = if (it % 2 == 0) k[it / 2].pt.x else k[it / 2].pt.y; ((v + 0.5) / s - 0.5).toFloat() } to LongArray(k.size * 4) { lb.get(it) }
        listOf(im, p, kps, bl, d).forEach { it.release() }; return out
    }
    private val orb by lazy { org.opencv.features2d.ORB.create(1800) }
}
