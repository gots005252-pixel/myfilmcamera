package com.myfilmcamera.scan3d

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Rect
import org.opencv.imgproc.Imgproc
import kotlin.math.max
import kotlin.math.min

/**
 * 写真から物を切り抜く GrabCut（v0.66.0。OpenCV の grabCut。自前の移植から置き換え）。
 * 色の分布を物・背景それぞれ 5 つの正規分布の混合で表し、隣どうしの色の差を境目の重みにしたグラフを最小カットで分ける。
 * 作業環境の試作（OpenCV、横 960）で、輪郭の交わりの天面のはみ出しが消え、辺がまっすぐになった。
 *
 * mask：0 = 背景、1 = 物、2 = たぶん背景、3 = たぶん物（OpenCV の GC_BGD・GC_FGD・GC_PR_BGD・GC_PR_FGD）。
 * 2・3 の画素だけが書き換わる。計算は 2・3 を囲む四角（＋ROI_MARGIN）の中だけ。
 */
object ScanCut {
    const val BGD = 0; const val FGD = 1; const val PR_BGD = 2; const val PR_FGD = 3
    const val ROI_MARGIN = 24

    /** mask を書き換える。rgb は 0xRRGGBB。物・背景の画素が少なすぎれば何もしない（false） */
    fun run(rgb: IntArray, w: Int, h: Int, mask: ByteArray, iters: Int = 4): Boolean {
        if (!ScanCv.ready) return false
        // 計算する四角
        var x0 = w; var y0 = h; var x1 = -1; var y1 = -1
        for (i in 0 until w * h) if (mask[i] >= PR_BGD) { val x = i % w; val y = i / w; x0 = min(x0, x); x1 = max(x1, x); y0 = min(y0, y); y1 = max(y1, y) }
        if (x1 < 0) return false
        x0 = max(0, x0 - ROI_MARGIN); y0 = max(0, y0 - ROI_MARGIN); x1 = min(w - 1, x1 + ROI_MARGIN); y1 = min(h - 1, y1 + ROI_MARGIN)
        val rw = x1 - x0 + 1; val rh = y1 - y0 + 1; val n = rw * rh
        val px = ByteArray(n * 3); val m = ByteArray(n); var nf = 0
        for (y in 0 until rh) for (x in 0 until rw) {
            val i = y * rw + x; val c = rgb[(y + y0) * w + x + x0]
            px[i * 3] = (c shr 16).toByte(); px[i * 3 + 1] = (c shr 8).toByte(); px[i * 3 + 2] = c.toByte(); m[i] = mask[(y + y0) * w + x + x0]
            if (m[i].toInt() == FGD || m[i].toInt() == PR_FGD) nf++
        }
        if (nf < 50 || n - nf < 50) return false
        val img = Mat(rh, rw, CvType.CV_8UC3); val mk = ScanCv.mat(m, rw, rh); val bg = Mat(); val fg = Mat()
        try {
            img.put(0, 0, px)
            Core.setRNGSeed(1) // 色の分布の初め（k 平均）を毎回同じに。乱数はスレッドごとなので直前に
            Imgproc.grabCut(img, mk, Rect(), bg, fg, iters, Imgproc.GC_INIT_WITH_MASK)
            val out = ScanCv.bytes(mk)
            for (y in 0 until rh) System.arraycopy(out, y * rw, mask, (y + y0) * w + x0, rw)
        } finally { img.release(); mk.release(); bg.release(); fg.release() }
        return true
    }
}
