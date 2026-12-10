package com.myfilmcamera.scan3d

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.core.MatOfDMatch
import org.opencv.core.MatOfKeyPoint
import org.opencv.core.Size
import org.opencv.features2d.FlannBasedMatcher
import org.opencv.features2d.SIFT
import org.opencv.imgproc.Imgproc
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.sqrt

/**
 * 写真の特徴点の抽出と照合（OpenCV。v0.60.0）。調整そのものは ScanBA（Kotlin）。
 * 作業環境で確かめた手順と同じ：横 1280 に縮めた灰色で SIFT（最大 5000 点）、RootSIFT、FLANN の 2 近傍で比率 0.85。
 */
object ScanMatch {
    const val WORK_WIDTH = 1280
    const val FEATURES = 5000
    const val RATIO = 0.85f

    fun init(): Boolean = OpenCVLoader.initLocal()

    /** 特徴点（x0, y0, …、作業の幅の画素）と記述子（RootSIFT、ネイティブのメモリ）。release を忘れない */
    class Features(val kp: FloatArray, val des: Mat, val width: Int, val height: Int)

    fun extract(path: String): Features? {
        val bmp = BitmapFactory.decodeFile(path) ?: return null
        val rgba = Mat(); Utils.bitmapToMat(bmp, rgba); bmp.recycle()
        val gray = Mat(); Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY); rgba.release()
        val h = Math.round(WORK_WIDTH.toDouble() * gray.rows() / gray.cols()).toInt()
        val small = Mat(); Imgproc.resize(gray, small, Size(WORK_WIDTH.toDouble(), h.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA); gray.release()
        val kps = MatOfKeyPoint(); val des = Mat()
        SIFT.create(FEATURES).detectAndCompute(small, Mat(), kps, des)
        small.release()
        val arr = kps.toArray(); kps.release()
        val kp = FloatArray(arr.size * 2); for (i in arr.indices) { kp[i * 2] = arr[i].pt.x.toFloat(); kp[i * 2 + 1] = arr[i].pt.y.toFloat() }
        // RootSIFT：L1 で正規化して平方根
        if (des.rows() > 0) {
            val buf = FloatArray(des.rows() * 128); des.get(0, 0, buf)
            for (r in 0 until des.rows()) {
                var s = 0f; for (c in 0 until 128) s += buf[r * 128 + c]
                val inv = 1f / (s + 1e-7f); for (c in 0 until 128) buf[r * 128 + c] = sqrt(buf[r * 128 + c] * inv)
            }
            des.put(0, 0, buf)
        }
        return Features(kp, des, WORK_WIDTH, h)
    }

    /** 組ごとに照合（並列）。比率検査に通った番号の組を返す */
    fun match(f: List<Features>, pairs: List<kotlin.Pair<Int, Int>>, threads: Int, progress: (Int, Int) -> Unit): List<ScanBA.Pair> {
        val pool = Executors.newFixedThreadPool(threads)
        val done = AtomicInteger(0)
        val futs = pairs.map { (a, b) ->
            pool.submit<ScanBA.Pair?> {
                if (f[a].des.rows() < 2 || f[b].des.rows() < 2) return@submit null
                val m = ArrayList<MatOfDMatch>()
                FlannBasedMatcher.create().knnMatch(f[a].des, f[b].des, m, 2)
                val out = ArrayList<Int>()
                for (mm in m) {
                    val d = mm.toArray(); mm.release()
                    if (d.size == 2 && d[0].distance < RATIO * d[1].distance) { out += d[0].queryIdx; out += d[0].trainIdx }
                }
                progress(done.incrementAndGet(), pairs.size)
                if (out.size >= 30) ScanBA.Pair(a, b, out.toIntArray()) else null
            }
        }
        val res = futs.mapNotNull { it.get() }
        pool.shutdown()
        return res
    }
}
