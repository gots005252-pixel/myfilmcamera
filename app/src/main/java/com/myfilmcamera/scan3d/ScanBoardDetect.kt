package com.myfilmcamera.scan3d

import org.opencv.android.OpenCVLoader
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgcodecs.Imgcodecs
import org.opencv.objdetect.CharucoBoard
import org.opencv.objdetect.CharucoDetector
import org.opencv.objdetect.CharucoParameters
import org.opencv.objdetect.DetectorParameters
import org.opencv.objdetect.Objdetect
import org.opencv.objdetect.RefineParameters
import java.io.File

/**
 * v0.82.0：端末での ChArUco 板の検出（OpenCV の objdetect）。手元の試験（tools/scan3d/charuco_check.py）と同じ設定。
 * tryRefineMarkers：取りこぼした記号を板の並びから拾い直す（Scan_20261219_232507 で角 22→54 点、検出 120→142 枚）。
 */
object ScanBoardDetect {
    private val ready: Boolean by lazy { try { OpenCVLoader.initLocal() } catch (t: Throwable) { false } }
    private val detector = ThreadLocal<CharucoDetector?>()

    private fun det(): CharucoDetector? {
        if (!ready) return null
        detector.get()?.let { return it }
        val dict = Objdetect.getPredefinedDictionary(Objdetect.DICT_4X4_50)
        val sq = ScanBoard.squareM.toFloat()
        val board = CharucoBoard(Size(ScanBoard.COLS.toDouble(), ScanBoard.ROWS.toDouble()), sq, sq * 0.7f, dict, Mat())
        val cp = CharucoParameters().apply { set_tryRefineMarkers(true) }
        return CharucoDetector(board, cp, DetectorParameters(), RefineParameters()).also { detector.set(it) }
    }

    /** 写真（JPEG）から角を探す。取れなければ null */
    fun detect(f: File): ScanBoard.Obs? = try {
        val d = det() ?: return null
        val im = Imgcodecs.imread(f.path, Imgcodecs.IMREAD_GRAYSCALE)
        if (im.empty()) null else {
            val corners = Mat(); val ids = Mat()
            d.detectBoard(im, corners, ids)
            val n = ids.rows()
            val r = if (n < ScanBoard.MIN_CORNERS) null else {
                val id = IntArray(n); ids.get(0, 0, id)
                val uv = FloatArray(n * 2); corners.get(0, 0, uv)
                ScanBoard.Obs(id, uv, im.cols())
            }
            im.release(); corners.release(); ids.release(); r
        }
    } catch (t: Throwable) { null }
}
