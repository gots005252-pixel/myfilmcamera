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
    const val DET_W = 960
    const val MIN_LINE_PX = 16.0       // 縮めた画像で
    const val MAX_LINES = 250       // 1 コマで積み上げに回す上限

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
        val raw = (0 until lm.rows()).mapNotNull { i -> lm.get(i, 0) }

        // 楕円
        val bl = Mat(); Imgproc.GaussianBlur(im, bl, Size(5.0, 5.0), 0.0)
        val ed = Mat(); Imgproc.Canny(bl, ed, 30.0, 90.0)
        val cs = ArrayList<MatOfPoint>(); val hier = Mat()
        Imgproc.findContours(ed, cs, hier, Imgproc.RETR_LIST, Imgproc.CHAIN_APPROX_NONE)
        val arc = ScanArcs.find(cs.mapNotNull { c -> val n = c.rows(); val xy = if (n < ScanArcs.MIN_PTS) null else IntArray(n * 2).also { c.get(0, 0, it) }; c.release(); xy?.let { v -> DoubleArray(v.size) { v[it].toDouble() } } }, s)
        val ls = ScanArcs.lines(raw, arc, MIN_LINE_PX)
        val lines = FloatArray(min(ls.size, MAX_LINES) * 4) { back(ls[it / 4][it % 4], if (it % 2 == 0) x0 else y0) }
        val ell = FloatArray(arc.size * 5) { k -> val e = arc[k / 5]; when (k % 5) { 0 -> back(e.cx, x0); 1 -> back(e.cy, y0); 2 -> (e.a / s).toFloat(); 3 -> (e.b / s).toFloat(); else -> (e.th * 180 / PI).toFloat() } }
        val arcs = IntArray(arc.size) { arc[it].mask }
        listOf(full, crop, im, lm, bl, ed, hier).forEach { it.release() }
        return ScanLiveMap.Result(ts, lines, ell, arcs, (System.nanoTime() - t0) / 1_000_000)
    }
}
