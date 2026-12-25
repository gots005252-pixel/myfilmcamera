package com.myfilmcamera.scan3d

import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfKeyPoint
import org.opencv.core.Size
import org.opencv.features2d.ORB
import org.opencv.imgproc.Imgproc

/** v0.111.0：追従（ScanTrack）に渡す特徴点。幅 ScanTrack.WIDTH に縮めて ORB 1500 点（tools/scan3d/track_feats.py と同じ） */
class ScanOrb {
    private val orb by lazy { ORB.create(1500) }

    /** 輝度（w×h）と、その画像の fx, fy, cx, cy から。特徴点と、縮めた画像の焦点距離を返す */
    fun extract(luma: ByteArray, w: Int, h: Int, fx: Float, fy: Float, cx: Float, cy: Float): Pair<ScanTrack.Feat, Float>? {
        if (!ScanCv.ready) return null
        val s = ScanTrack.WIDTH.toFloat() / w
        val y = Mat(h, w, CvType.CV_8UC1); val g = Mat(); val kp = MatOfKeyPoint(); val des = Mat(); val none = Mat()
        try {
            y.put(0, 0, luma, 0, w * h)
            Imgproc.resize(y, g, Size(ScanTrack.WIDTH.toDouble(), Math.round(h * s).toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
            orb.detectAndCompute(g, none, kp, des)
            val k = kp.toArray(); val xy = FloatArray(2 * k.size); val d = LongArray(4 * k.size)
            for (i in k.indices) { xy[2 * i] = ((k[i].pt.x - (cx * s - 0.5)) / (fx * s)).toFloat(); xy[2 * i + 1] = ((k[i].pt.y - (cy * s - 0.5)) / (fy * s)).toFloat() }
            if (k.isNotEmpty()) { val b = ByteArray(32 * k.size); des.get(0, 0, b); java.nio.ByteBuffer.wrap(b).asLongBuffer().get(d) }
            return ScanTrack.Feat(xy, d) to fx * s
        } finally { y.release(); g.release(); kp.release(); des.release(); none.release() }
    }
}
