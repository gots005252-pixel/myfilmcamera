package com.myfilmcamera.scan3d

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * ジャイロと水準器を使う判定（Android に依らない）。
 *  - ジャイロ：コマのぶれ量 [px] ＝ 角速度 × 露出時間 × 焦点距離[px]
 *  - 水準器：ARCore の上向きと重力センサーの向きの食い違い [°]（追跡の乱れの手がかり）
 *  - 両方：対象の中心から見た方位 × 仰角の升目（撮れていない方向を示す）
 */
object ScanGuide {
    /** ぶれ量 [px]。小さな回転では像の動き ≈ 角度 × 焦点距離 */
    fun blurPx(omegaRadS: Float, exposureS: Float, focalPx: Float) = abs(omegaRadS) * exposureS * focalPx

    /**
     * 回転と移動の両方のぶれ [px]（v0.63.1）。距離 distM の物を速さ speedMps で横切ると、像は speed / dist [rad/s] で流れる。
     * v0.63.0 までは回転だけで、0.46 m 先を 0.18 m/s で動くと実際は約 11 px ぶれるのに 1.5 px と見積もっていた
     */
    fun blurPx(omegaRadS: Float, speedMps: Float, distM: Float, exposureS: Float, focalPx: Float) =
        (abs(omegaRadS) + speedMps / distM.coerceAtLeast(0.1f)) * exposureS * focalPx

    /** ぶれが maxPx に収まる角速度の上限 [rad/s] */
    fun maxOmega(maxPx: Float, exposureS: Float, focalPx: Float) = maxPx / (exposureS * focalPx)

    /** ジャイロ 3 軸の大きさ [rad/s] */
    fun omega(gx: Float, gy: Float, gz: Float) = sqrt(gx * gx + gy * gy + gz * gz)

    /**
     * 2 つの向きの角度 [°]。
     * arUp：ARCore の世界の +Y を、端末のセンサー座標（Frame.getAndroidSensorPose の逆回転）で表したもの。
     * gravity：TYPE_GRAVITY の値（端末が静止していれば上向き、大きさ約 9.81）。
     */
    fun angleDeg(arUp: FloatArray, gravity: FloatArray): Float {
        val la = len(arUp); val lb = len(gravity)
        if (la <= 0f || lb <= 0f) return 180f
        val c = (dot(arUp, gravity) / (la * lb)).coerceIn(-1f, 1f)
        return (acos(c.toDouble()) * 180.0 / PI).toFloat()
    }

    enum class Verdict { OK, NOT_TRACKING, BLUR, GRAVITY, TOO_CLOSE }

    /** 使うコマを選ぶ。accept で OK を返したコマを使い、次の比較の基準にする */
    class KeyframeSelector(private val p: ScanParams) {
        private var last: Pose? = null
        var accepted = 0; private set

        fun judge(pose: Pose, tracking: Boolean, blurPx: Float, gravityDeg: Float): Verdict {
            if (!tracking) return Verdict.NOT_TRACKING
            if (blurPx > ScanParams.BLUR_MAX_PX) return Verdict.BLUR
            if (gravityDeg > ScanParams.GRAVITY_MAX_DEG) return Verdict.GRAVITY
            val l = last ?: return Verdict.OK
            val dx = pose.t[0] - l.t[0]; val dy = pose.t[1] - l.t[1]; val dz = pose.t[2] - l.t[2]
            val move = sqrt(dx * dx + dy * dy + dz * dz)
            val rot = angleDeg(pose.forward(), l.forward())
            return if (move >= p.keyMinMoveM || rot >= ScanParams.KEY_MIN_ROT_DEG) Verdict.OK else Verdict.TOO_CLOSE
        }

        fun accept(pose: Pose, tracking: Boolean, blurPx: Float, gravityDeg: Float): Verdict {
            val v = judge(pose, tracking, blurPx, gravityDeg)
            if (v == Verdict.OK) { last = pose; accepted++ }
            return v
        }
    }

    /**
     * 撮った方向の升目。方位は 12 区分（30°）、仰角は −30〜0・0〜20・20〜40・40〜60・60〜90° の 5 区分。
     * −30° より下（下からのぞき込む向き）は数えない。
     */
    /**
     * 物の範囲（机より上の点の、軸ごとに 2〜98 %）[lo, hi]。点が少なければ null（v0.135.0）。
     * 箱は物よりずっと大きく（体積で 4〜14 倍）、置いた位置もずれるので、測光と向きの中心はこちらで決める
     */
    fun extent(p: FloatArray): Array<FloatArray>? { val n = p.size / 3; if (n < EXTENT_MIN) return null
        val a = Array(3) { k -> FloatArray(n) { p[it * 3 + k] }.also { it.sort() } }
        return arrayOf(FloatArray(3) { a[it][n / 50] }, FloatArray(3) { a[it][n - 1 - n / 50] }) }
    const val EXTENT_MIN = 200

    const val LINK_DEG = 18f; const val LINK_AZ = 20f; const val LINK_TOP = 55f

    /**
     * 仰角の段ごとに 1 升（30°）で欲しい写真の枚数（v0.135.0。ScanParams.COVER_NEED の 5・2・0 に替わるもの）。合計 88 枚のまま 4・1・2 に配り直した。
     * 60° 以内の角度から 3 枚以上写らない面：マグ 27→5 %・リンゴ 3.8→4.2・岩 6.3→6.2・スピーカー 0→0。仕上げ直しではリンゴの余分な面が 16→2 %（向きを変えた 3 回の平均。notes/guide/plan.md）
     */
    val NEED = intArrayOf(0, 4, 1, 2, 0)

    /** ほぼ真上の段（60°〜）と、そこで 1 枚は欲しい方位の幅（升 3 つ＝90°） */
    const val TOP_ROW = 4; const val TOP_SPAN = 3

    /**
     * 升目ごとの、あと何枚欲しいか。水平・斜め・上の段は NEED のとおり、60° より上は 90° ごとに 1 枚（足りない方位の真ん中の升に 1 を立てる）。
     * 35° より上の写真を抜いて仕上げ直すと、3 mm 超の面がマグ 5→45 %・リンゴ 1→11 %（箱形のスピーカーは変わらない）。0° より下の写真は抜いても変わらない。
     * skip：利用者が「撮れない」と外した升（壁・物陰）。求めない
     */
    fun shortage(counts: IntArray, skip: BooleanArray? = null): IntArray {
        val az = ScanParams.COVER_AZ
        val s = IntArray(counts.size) { (NEED[it / az] - counts[it]).coerceAtLeast(0) }
        for (a in 0 until az step TOP_SPAN) { val r = TOP_ROW * az + a; if ((r until r + TOP_SPAN).all { counts[it] == 0 }) s[r + TOP_SPAN / 2] = 1 }
        if (skip != null) for (i in s.indices) if (skip[i]) s[i] = 0
        return s
    }
    /** 上からの写真（40〜60°）が 1 枚も無い方位の数（90° ごと、0〜4）。short は shortage の戻り値 */
    fun topMissing(short: IntArray): Int { val az = ScanParams.COVER_AZ; val r = TOP_ROW - 1
        return (0 until az step TOP_SPAN).count { a -> (a until a + TOP_SPAN).all { short[r * az + it] >= NEED[r] } } }

    /**
     * 案内が次に指す升（なければ −1）。いまの升が足りなければそこ、上から撮っていて水平の段が足りなければ水平の段、ほかは近い順。
     * 画面の案内と「撮れない」ボタンが同じ升を指すように、ここだけで決める
     */
    fun target(short: IntArray, cam: Int): Int {
        if (cam < 0) return -1
        if (short[cam] > 0) return cam
        val az = ScanParams.COVER_AZ
        val low = if (cam / az >= 2) (az until 2 * az).filter { short[it] > 0 } else emptyList()
        return low.ifEmpty { short.indices.filter { short[it] > 0 } }
            .minByOrNull { val da = azStep(cam, it); val de = (it - it % az - cam + cam % az) / az; da * da + de * de } ?: -1
    }
    /** from から to への方位の升の数（右回りが +） */
    fun azStep(from: Int, to: Int): Int { val az = ScanParams.COVER_AZ; return Math.floorMod(to % az - from % az + az / 2, az) - az / 2 }

    class Coverage(val center: FloatArray) {
        val cells = BooleanArray(ScanParams.COVER_AZ * ScanParams.COVER_EL)
        /** 升目ごとの写真の枚数（v0.68.0：同じ向きばかり撮って上限に達し、回り込んだ向きが撮れなかった） */
        val counts = IntArray(ScanParams.COVER_AZ * ScanParams.COVER_EL)
        private val elEdges = floatArrayOf(-30f, 0f, 20f, 40f, 60f, 90.01f)

        /** カメラの位置を記録し、升目の番号（範囲外は −1）を返す */
        fun mark(camPos: FloatArray): Int {
            val i = cell(camPos)
            if (i >= 0) { cells[i] = true; counts[i]++ }
            dirs += dir(camPos); return i
        }

        /** 撮った写真の向き（方位 [°]・仰角 [°]） */
        private val dirs = ArrayList<FloatArray>()
        private fun dir(p: FloatArray): FloatArray { val x = p[0] - center[0]; val y = p[1] - center[1]; val z = p[2] - center[2]
            return floatArrayOf((atan2(x.toDouble(), z.toDouble()) * 180.0 / PI).toFloat(), (atan2(y.toDouble(), sqrt(x * x + z * z).toDouble()) * 180.0 / PI).toFloat()) }

        /**
         * v0.116.0：いまの方位（±LINK_AZ°）で、写真の高さの段がつながっていない所。仰角の空きが LINK_DEG を超えると、物の上の点を上下の写真が共有できず、
         * 片方の段の位置がまとめて数 mm〜1 cm 流れる（222515：約 24° 空いた低い段の 12 枚が 4〜9 mm）。
         * 戻り値：いちばん近い空きの（いまの仰角から真ん中までの差 [°、上が +]、空きの大きさ [°]）。なければ null
         */
        fun gap(camPos: FloatArray): FloatArray? { val c = dir(camPos)
            val e = dirs.filter { abs(it[0] - c[0]).let { d -> minOf(d, 360 - d) } < LINK_AZ && it[1] > -30f && it[1] < LINK_TOP }.map { it[1] }.sorted()
                .let { l -> l.filter { x -> l.count { abs(it - x) < 6f } >= 2 } }   // 1 枚だけではつながりが弱いので、段は 2 枚以上
            return e.zipWithNext().filter { it.second - it.first > LINK_DEG }.map { floatArrayOf((it.first + it.second) / 2 - c[1], it.second - it.first) }.minByOrNull { abs(it[0]) } }
        /** いまの位置で撮れば、段の空きを埋められるか */
        fun bridges(camPos: FloatArray) = gap(camPos)?.let { abs(it[0]) < it[1] / 2 - 5f } == true

        fun cell(camPos: FloatArray): Int {
            val x = camPos[0] - center[0]; val y = camPos[1] - center[1]; val z = camPos[2] - center[2]
            val h = sqrt(x * x + z * z)
            val el = (atan2(y.toDouble(), h.toDouble()) * 180.0 / PI).toFloat()
            var e = -1
            for (k in 0 until ScanParams.COVER_EL) if (el >= elEdges[k] && el < elEdges[k + 1]) { e = k; break }
            if (e < 0) return -1
            val az = atan2(x.toDouble(), z.toDouble()) // −π〜π
            val a = floor((az + PI) / (2 * PI) * ScanParams.COVER_AZ).toInt().coerceIn(0, ScanParams.COVER_AZ - 1)
            return e * ScanParams.COVER_AZ + a
        }

        fun filled() = cells.count { it }
    }

    /**
     * 仕上げに使う写真を、向きの升目が偏らないように n 枚選ぶ（v0.68.0。それまでは番号順に均等で、
     * 長く撮った向きばかり選ばれた）。升目ごとにぶれの小さい順に並べ、升目を順に 1 枚ずつ取る。戻り値は元の並びの番号（昇順）
     */
    fun selectBalanced(cells: IntArray, blur: FloatArray, n: Int): IntArray {
        if (cells.size <= n) return IntArray(cells.size) { it }
        val groups = cells.indices.groupBy { cells[it] }.mapValues { (_, v) -> v.sortedBy { blur[it] }.toMutableList() }
        val keys = groups.keys.sorted()
        val out = ArrayList<Int>()
        while (out.size < n) {
            var took = false
            for (k in keys) { val g = groups[k]!!; if (g.isNotEmpty() && out.size < n) { out += g.removeAt(0); took = true } }
            if (!took) break
        }
        return out.sorted().toIntArray()
    }
}
