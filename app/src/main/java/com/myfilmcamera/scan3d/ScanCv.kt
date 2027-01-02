package com.myfilmcamera.scan3d

import org.opencv.core.CvType
import org.opencv.core.Mat

// 担当：1 統括。OpenCV の入口（撮影中も仕上げも、端末も手元の試験も同じ）
/** OpenCV の用意と配列の受け渡し。撮影中の検出・見張りが全コアを奪って ARCore を待たせないよう、OpenCV の中の並列は切る（v0.100.0） */
internal object ScanCv {
    /** 端末は APK の libopencv_java4.so。手元の試験は -Djava.library.path で同じ名前の物を渡す（tools/scan3d/build.sh） */
    val ready: Boolean by lazy { try { System.loadLibrary("opencv_java4"); org.opencv.core.Core.setNumThreads(1); true } catch (t: Throwable) { false } }

    fun mat(a: FloatArray, w: Int, h: Int) = Mat(h, w, CvType.CV_32F).also { it.put(0, 0, a) }
    fun mat(a: ByteArray, w: Int, h: Int) = Mat(h, w, CvType.CV_8U).also { it.put(0, 0, a) }
    fun floats(m: Mat) = FloatArray(m.rows() * m.cols() * m.channels()).also { m.get(0, 0, it) }
    fun bytes(m: Mat) = ByteArray(m.rows() * m.cols() * m.channels()).also { m.get(0, 0, it) }
}
