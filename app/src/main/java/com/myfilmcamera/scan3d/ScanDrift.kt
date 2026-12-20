package com.myfilmcamera.scan3d

import org.opencv.android.OpenCVLoader
import org.opencv.calib3d.Calib3d
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfDMatch
import org.opencv.core.MatOfKeyPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.features2d.BFMatcher
import org.opencv.features2d.ORB
import org.opencv.imgproc.Imgproc
import kotlin.math.sqrt

/**
 * v0.89.0：撮影中の「箱のずれ」の見張り。ARCore が追跡中のまま位置を間違えると、箱が物からずれても知らせがなかった。
 * 写真を撮るたびに前の写真と特徴点（ORB）を照合し、ARCore の 2 つの姿勢から作った基礎行列に対する Sampson 距離の中央値を測る。
 * 実機 Scan_20261220_203355 の照合（幅 960）：ふだんは 0.3〜2.9 px、ずれた区間（88〜93 枚目）は 4.9〜8.8 px（組 59〜86）。
 * 組が少ない（< MIN_PAIRS）ときは判定しない（取り違えで 40〜170 px が出る）。
 */
class ScanDrift {
    class Result(val pairs: Int, val medPx: Float) { val drift get() = pairs >= MIN_PAIRS && medPx > LIMIT_PX }

    private val ready: Boolean by lazy { try { OpenCVLoader.initLocal() } catch (t: Throwable) { false } }
    private val orb by lazy { ORB.create(3000) }
    private val matcher by lazy { BFMatcher.create(Core.NORM_HAMMING, true) }
    private var prevKp: MatOfKeyPoint? = null
    private var prevDes: Mat? = null
    private var prevPose: Pose? = null

    fun reset() { prevDes?.release(); prevKp?.release(); prevKp = null; prevDes = null; prevPose = null }

    /** nv21 の輝度（w×h）、写真の姿勢（カメラ→アンカー、CV の約束）、その画像の fx, fy, cx, cy。前の写真がなければ null */
    fun check(nv: ByteArray, w: Int, h: Int, pose: Pose, fx: Float, fy: Float, cx: Float, cy: Float): Result? {
        if (!ready) return null
        val y = Mat(h, w, CvType.CV_8UC1); y.put(0, 0, nv, 0, w * h)
        val s = WIDTH.toDouble() / w
        val g = Mat(); Imgproc.resize(y, g, Size(WIDTH.toDouble(), Math.round(h * s).toDouble()), 0.0, 0.0, Imgproc.INTER_AREA); y.release()
        val kp = MatOfKeyPoint(); val des = Mat()
        orb.detectAndCompute(g, Mat(), kp, des); g.release()
        val pk = prevKp; val pd = prevDes; val pp = prevPose
        val r = try {
            if (pk != null && pd != null && pp != null && !pd.empty() && !des.empty())
                measure(pk, pd, pp, kp, des, pose, doubleArrayOf(fx * s, fy * s, cx * s, cy * s)) else null
        } finally { pk?.release(); pd?.release() }
        prevKp = kp; prevDes = des; prevPose = pose
        return r
    }

    private fun measure(ka: MatOfKeyPoint, da: Mat, pa: Pose, kb: MatOfKeyPoint, db: Mat, pb: Pose, k: DoubleArray): Result? {
        // b ← a の相対：X_b = Rbᵀ(Ra X_a + ta − tb)
        val Rab = DoubleArray(9); val tab = DoubleArray(3)
        for (i in 0 until 3) {
            for (j in 0 until 3) { var v = 0.0; for (m in 0 until 3) v += pb.r[m * 3 + i] * pa.r[m * 3 + j]; Rab[i * 3 + j] = v }
            var v = 0.0; for (m in 0 until 3) v += pb.r[m * 3 + i] * (pa.t[m] - pb.t[m]); tab[i] = v
        }
        if (sqrt(tab[0] * tab[0] + tab[1] * tab[1] + tab[2] * tab[2]) < MIN_BASE_M) return null
        val mm = MatOfDMatch(); matcher.match(da, db, mm)
        val m = mm.toArray(); mm.release()
        if (m.size < MIN_PAIRS) return Result(m.size, 0f)
        val a = ka.toArray(); val b = kb.toArray()
        val pa2 = MatOfPoint2f(*Array(m.size) { a[m[it].queryIdx].pt }); val pb2 = MatOfPoint2f(*Array(m.size) { b[m[it].trainIdx].pt })
        val inl = Mat()
        val f0 = Calib3d.findFundamentalMat(pa2, pb2, Calib3d.FM_RANSAC, 1.0, 0.999, inl)
        val xa = pa2.toArray(); val xb = pb2.toArray(); pa2.release(); pb2.release()
        if (f0.empty() || inl.rows() != m.size) { f0.release(); inl.release(); return null }
        f0.release()
        // ARCore の姿勢の基礎行列 F = K⁻ᵀ [t]× R K⁻¹
        val E = DoubleArray(9)
        val tx = doubleArrayOf(0.0, -tab[2], tab[1], tab[2], 0.0, -tab[0], -tab[1], tab[0], 0.0)
        for (i in 0 until 3) for (j in 0 until 3) { var v = 0.0; for (q in 0 until 3) v += tx[i * 3 + q] * Rab[q * 3 + j]; E[i * 3 + j] = v }
        val ki = doubleArrayOf(1 / k[0], 0.0, -k[2] / k[0], 0.0, 1 / k[1], -k[3] / k[1], 0.0, 0.0, 1.0)
        val t1 = DoubleArray(9); val F = DoubleArray(9)
        for (i in 0 until 3) for (j in 0 until 3) { var v = 0.0; for (q in 0 until 3) v += E[i * 3 + q] * ki[q * 3 + j]; t1[i * 3 + j] = v }
        for (i in 0 until 3) for (j in 0 until 3) { var v = 0.0; for (q in 0 until 3) v += ki[q * 3 + i] * t1[q * 3 + j]; F[i * 3 + j] = v }
        val errs = ArrayList<Double>()
        val flag = ByteArray(1)
        for (q in m.indices) {
            inl.get(q, 0, flag); if (flag[0].toInt() == 0) continue
            val p: Point = xa[q]; val o: Point = xb[q]
            val a0 = F[0] * p.x + F[1] * p.y + F[2]; val a1 = F[3] * p.x + F[4] * p.y + F[5]; val a2 = F[6] * p.x + F[7] * p.y + F[8]
            val b0 = F[0] * o.x + F[3] * o.y + F[6]; val b1 = F[1] * o.x + F[4] * o.y + F[7]
            val e = o.x * a0 + o.y * a1 + a2
            errs += sqrt(e * e / maxOf(1e-18, a0 * a0 + a1 * a1 + b0 * b0 + b1 * b1))
        }
        inl.release()
        if (errs.isEmpty()) return Result(0, 0f)
        errs.sort()
        return Result(errs.size, errs[errs.size / 2].toFloat())
    }

    companion object {
        const val WIDTH = 960
        const val MIN_PAIRS = 40
        const val LIMIT_PX = 3.5f
        const val MIN_BASE_M = 0.01
        /** 知らせを出し続ける時間（次の写真の判定まで） */
        const val HOLD_MS = 4000L
    }
}
