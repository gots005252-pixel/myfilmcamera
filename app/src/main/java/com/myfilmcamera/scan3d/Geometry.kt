package com.myfilmcamera.scan3d

import kotlin.math.sqrt

/**
 * カメラの内部パラメータ（画素単位）。
 * 画素 u は [u, u+1) を覆い、その中心は u + centerOffset。ARCore の主点の約束（画素の中心が整数か半整数か）は
 * 実機で確かめる（0.5 画素のずれは 160 px 幅の深度で 1 m 先 約 4 mm になる）。
 */
class Intrinsics(
    val fx: Float, val fy: Float, val cx: Float, val cy: Float,
    val width: Int, val height: Int,
    val centerOffset: Float = 0.5f,
) {
    /** 別の解像度（同じ縦横比）の画像に合わせる */
    fun scaled(w: Int, h: Int): Intrinsics {
        val sx = w.toFloat() / width; val sy = h.toFloat() / height
        return Intrinsics(fx * sx, fy * sy, cx * sx, cy * sy, w, h, centerOffset)
    }
}

/**
 * カメラから世界への姿勢。カメラの座標はコンピュータビジョンの約束（x 右・y 下・z 前）。
 * ARCore のカメラ（x 右・y 上・z 後ろ、OpenGL の約束）からは R_cv = R_gl · diag(1, −1, −1)。
 * 世界は ARCore の世界（+Y が重力の逆＝上、単位 m）。
 * r は行優先の 3×3。列がカメラの x・y・z 軸の世界での向き。
 */
class Pose(val r: FloatArray, val t: FloatArray) {
    init { require(r.size == 9 && t.size == 3) }

    fun toWorld(x: Float, y: Float, z: Float, out: FloatArray) {
        out[0] = r[0] * x + r[1] * y + r[2] * z + t[0]
        out[1] = r[3] * x + r[4] * y + r[5] * z + t[1]
        out[2] = r[6] * x + r[7] * y + r[8] * z + t[2]
    }

    fun toCam(x: Float, y: Float, z: Float, out: FloatArray) {
        val px = x - t[0]; val py = y - t[1]; val pz = z - t[2]
        out[0] = r[0] * px + r[3] * py + r[6] * pz
        out[1] = r[1] * px + r[4] * py + r[7] * pz
        out[2] = r[2] * px + r[5] * py + r[8] * pz
    }

    /** カメラの向き（世界での z 軸） */
    fun forward() = floatArrayOf(r[2], r[5], r[8])

    companion object {
        /** ARCore の Pose（OpenGL の約束、回転は行優先 3×3）から作る */
        fun fromGl(rGl: FloatArray, t: FloatArray): Pose = Pose(floatArrayOf(
            rGl[0], -rGl[1], -rGl[2],
            rGl[3], -rGl[4], -rGl[5],
            rGl[6], -rGl[7], -rGl[8]), t.copyOf())

        /** eye から target を見る姿勢（画面の上＝世界の +Y 寄り） */
        fun lookAt(eye: FloatArray, target: FloatArray): Pose {
            val z = norm(floatArrayOf(target[0] - eye[0], target[1] - eye[1], target[2] - eye[2]))
            val up = floatArrayOf(0f, 1f, 0f)
            val d = dot(up, z)
            val y = norm(floatArrayOf(-(up[0] - d * z[0]), -(up[1] - d * z[1]), -(up[2] - d * z[2])))
            val x = cross(y, z)
            return Pose(floatArrayOf(x[0], y[0], z[0], x[1], y[1], z[1], x[2], y[2], z[2]), eye.copyOf())
        }
    }
}

internal fun dot(a: FloatArray, b: FloatArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
internal fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
internal fun sub(a: DoubleArray, b: DoubleArray) = doubleArrayOf(a[0] - b[0], a[1] - b[1], a[2] - b[2])
internal fun cross(a: FloatArray, b: FloatArray) =
    floatArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])
internal fun len(a: FloatArray) = sqrt(dot(a, a))
internal fun len(a: DoubleArray) = sqrt(dot(a, a))
internal fun norm(a: FloatArray): FloatArray {
    val l = len(a); return if (l > 0f) floatArrayOf(a[0] / l, a[1] / l, a[2] / l) else a.copyOf()
}
internal fun cross(a: DoubleArray, b: DoubleArray) = doubleArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])
internal fun unit(a: DoubleArray): DoubleArray { val l = sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2]); return if (l > 0) DoubleArray(3) { a[it] / l } else a }
internal fun dist(a: DoubleArray, b: DoubleArray) = sqrt((0..2).sumOf { (a[it] - b[it]) * (a[it] - b[it]) })

/** 2 次元の点の凸包（反時計回り、Andrew の方法） */
internal fun convexHull(p: List<DoubleArray>): List<DoubleArray> { val q = p.sortedWith(compareBy({ it[0] }, { it[1] })); if (q.isEmpty()) return q; val o = ArrayList<DoubleArray>()
    for (pass in 0..1) { val b = o.size; for (x in (if (pass == 0) q else q.asReversed())) { while (o.size >= b + 2 && (o[o.size - 1][0] - o[o.size - 2][0]) * (x[1] - o[o.size - 2][1]) - (o[o.size - 1][1] - o[o.size - 2][1]) * (x[0] - o[o.size - 2][0]) <= 0) o.removeAt(o.size - 1); o += x }; o.removeAt(o.size - 1) }; return o }

/** 画像 a（w×h）の (x, y) の値（まわり 4 画素の補間。外は縁の値） */
internal fun bil(a: FloatArray, w: Int, h: Int, x: Float, y: Float): Float {
    val xx = x.coerceIn(0f, w - 1.001f); val yy = y.coerceIn(0f, h - 1.001f)
    val x0 = xx.toInt(); val y0 = yy.toInt(); val fx = xx - x0; val fy = yy - y0; val i = y0 * w + x0
    return (a[i] * (1 - fx) + a[i + 1] * fx) * (1 - fy) + (a[i + w] * (1 - fx) + a[i + w + 1] * fx) * fy
}
