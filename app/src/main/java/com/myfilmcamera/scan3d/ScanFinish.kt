package com.myfilmcamera.scan3d

import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.math.min

/**
 * 仕上げの全体（v0.81.0）。実機（ScanEngine）と手元の再現（tools/scan3d/Harness.kt）が同じこの関数を通る。
 * 旧：同じ手順を ScanEngine.refine と Harness が別々に持ち、読み込み・床・照合の組・静止画の解像度がずれて、
 * 実機だけで起きる失敗（v0.78.2 の記述子、v0.78.3 のメモリ）を再現できなかった。
 *
 * 手順：特徴点 → 照合（姿勢の線の近く＋記述子）→ ScanBA → 同時の調整（ScanJointBA）→ 歪み取り・静止画の補正 →
 * 明るさ合わせ → 床・物のおおよその形 → ScanRefine.run（輪郭の交わり→合わせ直し→実測で削る→面→減らし→貼り付け）
 *
 * 画像の読み込みだけが端末（Bitmap）と JVM（ImageIO）で違うので Source で渡す。
 */
object ScanFinish {
    /** 仕上げに使う写真の上限（撮った順に等間隔で間引く。v0.76.8 のバックテストで升目で選ぶより良かった） */
    const val MAX_PHOTOS = 90
    const val MIN_PHOTOS = 12
    /** 仕上げの画像の幅（ヒープの残りから決める。1 画素あたり約 21 バイト×枚数） */
    const val WIDTH_MAX = 720
    const val WIDTH_MIN = 480
    const val BYTES_PER_PX = 21
    const val RESERVE_BYTES = 150L shl 20
    /** 床より下に広げる箱の余白（v0.65.0） */
    const val FLOOR_MARGIN_M = 0.006f
    /** 深度の一致がこれ未満なら使わない（ARCore の姿勢のままだと 0.08、照合で詰めると 0.27〜0.33） */
    const val MIN_KEPT = 0.15f
    const val MAX_AGAINST = 0.1; const val MIN_LEFT_CM3 = 1.0; const val MIN_LEFT = 0.002
    /** 写真 1 枚にこれだけ 3D の点があれば、特徴点の姿勢を信用する */
    const val FIRM_POINTS = 100
    /** 弱い特徴点も拾う範囲：指定された箱のこの倍 */
    const val ROI_GROW = 1.1f
    /** 静止画を色に使うのは、写真の 8 割以上（かつ 8 枚以上）に静止画があるとき */
    const val STILL_SHARE = 0.8f
    /** 静止画の補正は静止画の特徴点でヒープを使うのでスレッドを絞る */
    const val STILL_THREADS = 3

    /** 写真 1 枚：ARCore の姿勢、追跡の区切り、静止画（あれば撮った瞬間の ARCore の姿勢） */
    /** focusD・stillFocusD：プレビュー・静止画のピント位置 [D]（-1 は不明、ブリージングの補正に使う） */
    class Photo(val pose: Pose, val segment: Int, val stillPose: Pose?, val focusD: Float = -1f, val stillFocusD: Float = -1f)

    /** 画像の読み込み（sample は縮小の倍率。読めなければ null） */
    interface Source {
        fun preview(i: Int, sample: Int): Triple<IntArray, Int, Int>?
        fun still(i: Int, sample: Int): Triple<IntArray, Int, Int>?
        /** 静止画の全解像度の幅（静止画がなければ 0） */
        fun stillWidth(i: Int): Int
        /** ChArUco 板の検出（写真 i、全解像度の画素）。板を使わない・写っていなければ null */
        fun board(i: Int): ScanBoard.Obs? = null
    }

    class Input(
        val photos: List<Photo>, val source: Source, val ck: Intrinsics,
        val boxCenter: FloatArray, val boxSize: Float, val tableY: Float,
        val threads: Int,
        /** 仕上げの画像の幅（null ならヒープから決める） */
        val width: Int? = null,
        /** 静止画を使うかを外から決める（Harness：zip には仕上げに使った写真の静止画しか入らないので、そろい具合を数えられない） */
        val useStill: Boolean? = null,
        /** 中止の例外か（同時の調整の失敗と区別する） */
        val isCancel: (Throwable) -> Boolean = { false },
        /** レンズの焦点距離 [m]（ブリージングの補正、0 なら補正しない） */
        val lensFocalM: Float = 0f,
        /** 使う写真の上限（メモリ不足でやり直すときに減らす） */
        val maxPhotos: Int = MAX_PHOTOS,
    )

    class Output(
        val result: ScanRefine.Result,
        /** 使った写真（Input.photos の番号） */
        val used: List<Int>,
        val ba: ScanBA.Result,
        val floorY: Float, val floorFound: Boolean,
        /** 写真ごとに形・貼り付けに使った姿勢と、静止画を使ったか */
        val texPoses: List<Pose>, val texStill: List<Boolean>,
        val useStill: Boolean,
        /** 写真ごとの特徴点（作業の幅、評価用） */
        val kp: List<FloatArray>,
        val log: String,
    ) {
        /** v0.124.0：深度の一致が少なくても、撮影位置が写真とよく合っていれば使う（つやのある机と模様の少ないリンゴでは 0.13 で、できた形を捨てていた） */
        val ok get() = result.kept >= MIN_KEPT || result.kept >= MIN_KEPT_FIRM && ba.points >= FIRM_TOTAL && ba.reproj < FIRM_PX }
    const val MIN_KEPT_FIRM = 0.05f; const val FIRM_TOTAL = 3000; const val FIRM_PX = 0.8

    fun selectPhotos(n: Int, cap: Int = MAX_PHOTOS): List<Int> =
        if (n <= cap) List(n) { it } else List(cap) { Math.round(it * (n - 1).toDouble() / (cap - 1)).toInt() }

    /**
     * v0.88.0：見る向き（物の中心からの方位 AZ_BINS・高さの帯 EL_EDGES）の升ごとに順番に選ぶ。番号順に等間隔だと
     * 低い所から撮った写真が 16 枚中 6 枚しか残らず、背面の下が崩れた（175309）。升の中では静止画のある写真、次に番号の離れた写真
     */
    fun selectByView(photos: List<Photo>, center: FloatArray, cap: Int = MAX_PHOTOS): List<Int> {
        if (photos.size <= cap) return photos.indices.toList()
        val cells = HashMap<Int, ArrayList<Int>>()
        for ((i, ph) in photos.withIndex()) {
            val x = ph.pose.t[0] - center[0]; val y = ph.pose.t[1] - center[1]; val z = ph.pose.t[2] - center[2]
            val el = Math.toDegrees(Math.atan2(y.toDouble(), Math.hypot(x.toDouble(), z.toDouble())))
            val az = (Math.toDegrees(Math.atan2(x.toDouble(), z.toDouble())) + 360.0) % 360.0
            val key = (az / (360.0 / AZ_BINS)).toInt().coerceIn(0, AZ_BINS - 1) * 10 + EL_EDGES.count { el >= it }
            cells.getOrPut(key) { ArrayList() } += i
        }
        val picked = ArrayList<Int>(); val left = cells.values.map { ArrayList(it) }
        val mine = left.map { ArrayList<Int>() }
        while (picked.size < cap && left.any { it.isNotEmpty() }) for ((c, l) in left.withIndex()) {
            if (picked.size >= cap || l.isEmpty()) continue
            // 静止画のある写真を先に。その中で、この升で選んだ写真から番号が一番離れたもの（同じ瞬間の重複を避ける）
            val pool = l.filter { photos[it].stillPose != null }.ifEmpty { l }
            val best = pool.maxByOrNull { i -> mine[c].minOfOrNull { kotlin.math.abs(it - i) } ?: Int.MAX_VALUE }!!
            l.remove(best); mine[c] += best; picked += best
        }
        // v0.116.0：選んだ写真の高さの段が空いていて、間の高さの写真が残っていれば、いちばん重複した写真と入れ替える（段がつながらないと位置が流れる：ScanGuide.Coverage.gap）
        val rest = (photos.indices - picked.toSet()).toMutableList()
        fun unit(i: Int): FloatArray { val p = photos[i].pose.t; val x = p[0] - center[0]; val y = p[1] - center[1]; val z = p[2] - center[2]; val l = kotlin.math.sqrt(x * x + y * y + z * z); return floatArrayOf(x / l, y / l, z / l) }
        val u = photos.indices.map { unit(it) }; fun cos(a: Int, b: Int) = u[a][0] * u[b][0] + u[a][1] * u[b][1] + u[a][2] * u[b][2]
        repeat(cap / 4) {
            val cov = ScanGuide.Coverage(center); for (i in picked) cov.mark(photos[i].pose.t)
            val add = rest.firstOrNull { cov.bridges(photos[it].pose.t) } ?: return picked.sorted()
            val out = picked.maxByOrNull { a -> picked.maxOf { b -> if (a == b) -1f else cos(a, b) } }!!
            rest -= add; picked -= out; picked += add
        }
        return picked.sorted()
    }
    const val AZ_BINS = 12
    val EL_EDGES = doubleArrayOf(5.0, 25.0, 50.0)

    fun widthFor(count: Int): Int {
        val rt = Runtime.getRuntime(); System.gc()
        val free = rt.maxMemory() - (rt.totalMemory() - rt.freeMemory()) - RESERVE_BYTES
        val wFit = Math.sqrt(max(0L, free).toDouble() / (count * BYTES_PER_PX * 9.0 / 16.0)).toInt() / 8 * 8
        return wFit.coerceIn(WIDTH_MIN, WIDTH_MAX)
    }

    /** 試験用：特徴点と ARCore の姿勢を受け取る（tools/scan3d/PairTool）。アプリでは使わない */
    var featHook: ((List<Int>, List<ScanMatch.Features>, List<FloatArray>, List<FloatArray>, DoubleArray) -> Unit)? = null
    /** 試験用（-Ds3d.baonly=1）：同時の調整の結果だけを返すための例外。アプリでは使わない */
    class BaOnly(val used: List<Int>, val ba: ScanBA.Result, val info: String = "") : RuntimeException()

    private fun camOf(b: ScanBA.Result, i: Int) = DoubleArray(12) { if (it < 9) b.rot[i][it].toDouble() else b.pos[i][it - 9].toDouble() }
    /** 箱とのずれがこれより大きく、輪郭の一致が GAIN より上がる写真だけを直す */
    const val FIX_MOVE_M = 0.002; const val FIX_GAIN = 0.1; const val FIX_MAX = 0.4

    /**
     * v0.115.0：物の点を他の写真と共有していない写真は、残差が小さいまま位置が流れる（222515：正面の低い位置の 12 枚が 4〜9 mm、網・ホーンの絵がずれる原因）。
     * 多数の写真で決めた箱に、ずれた写真を輪郭だけで合わせ、その位置を固定して照合・外れの除去 → 全部を自由にして仕上げる。
     * 最後にまだずれている写真は、輪郭で合わせた姿勢をそのまま使い、その写真の観測は捨てる。直す写真がなければ null
     */
    private fun relocate(inp: Input, feats: List<ScanMatch.Features>, b1: ScanBA.Result, free: List<ScanBA.Pair>, board: List<ScanBoard.Obs?>?, seen: List<ScanRound.Seen>, threads: Int, log: StringBuilder): ScanBA.Result? {
        fun box(b: ScanBA.Result, sn: List<ScanRound.Seen>) = ScanOuter.find(b.xyz, inp.boxCenter, inp.boxSize, ScanFloor.estimate(b.xyz, inp.boxCenter, inp.boxSize, inp.tableY, b.sigma)?.y ?: inp.tableY, sn, log)
        fun off(o: ScanOuter.Box, sn: List<ScanRound.Seen>): Map<Int, ScanOuter.Moved> { val r = HashMap<Int, ScanOuter.Moved>(); for ((i, q) in sn.withIndex()) ScanOuter.align(o, q)?.let { if (it.move > FIX_MOVE_M && it.after > it.before + FIX_GAIN) r[i] = it }
            log.append("箱への合わせ：ずれた写真 ${r.size}/${sn.size} " + r.entries.sortedBy { it.key }.joinToString(" ") { "${it.key}:%.1f".format(it.value.move * 1000) } + " mm\n"); return r }
        fun put(b: ScanBA.Result, m: Map<Int, ScanOuter.Moved>, drop: Boolean) = ScanBA.Result(b.rot.mapIndexed { i, v -> m[i]?.let { q -> FloatArray(9) { q.p[it].toFloat() } } ?: v }, b.pos.mapIndexed { i, v -> m[i]?.let { q -> FloatArray(3) { q.p[9 + it].toFloat() } } ?: v },
            b.fx, b.fy, b.cx, b.cy, b.k1, b.k2, b.reproj, b.points, b.log, b.xyz, if (drop) b.obs3d.mapIndexed { i, o -> if (i in m) FloatArray(0) else o } else b.obs3d, b.sigma)
        val o1 = box(b1, seen) ?: return null; val m1 = off(o1, seen); if (m1.isEmpty() || m1.size > FIX_MAX * seen.size) return null
        val b2 = ScanJointBA.run(feats, put(b1, m1, false), threads, free.filter { it.a !in m1 && it.b !in m1 }, board, tight = m1.keys)
        val s2 = seen.mapIndexed { i, q -> ScanRound.Seen(q.v, q.c.with(camOf(b2, i))) }; val m2 = off(box(b2, s2) ?: return b2, s2)
        return if (m2.isEmpty()) b2 else put(b2, m2, true)
    }

    /** 板の検出を作業の幅（ScanMatch.WORK_WIDTH）の座標に直す。1 枚も無ければ null（板なしの撮影） */
    fun boardObs(src: Source, used: List<Int>): List<ScanBoard.Obs?>? {
        if (System.getProperty("s3d.board") == "0") return null
        val l = used.map { k -> src.board(k)?.takeIf { it.ids.size >= ScanBoard.MIN_CORNERS }?.let { o ->
            val sc = ScanMatch.WORK_WIDTH.toDouble() / o.width
            ScanBoard.Obs(o.ids, FloatArray(o.uv.size) { ((o.uv[it] + 0.5) * sc - 0.5).toFloat() }, ScanMatch.WORK_WIDTH) } }
        return if (l.count { it != null } >= 3) l else null
    }

    fun run(inp: Input, progress: (String, Int, Int) -> Unit = { _, _, _ -> }): Output {
        val t0 = System.nanoTime()
        fun sec(a: Long, b: Long) = "%.1f".format((b - a) / 1e9)
        val ck = inp.ck; val threads = inp.threads
        val cap = System.getProperty("s3d.max")?.toIntOrNull() ?: inp.maxPhotos
        val used = if (System.getProperty("s3d.select") == "index") selectPhotos(inp.photos.size, cap) else selectByView(inp.photos, inp.boxCenter, cap)
        var recs = used.map { inp.photos[it] }
        // v0.87.1：ブリージングの補正（画像ごとに基準のピントの画角へ拡大・縮小）。Source の番号は used の番号
        val breathF = System.getProperty("s3d.breath")?.toDoubleOrNull() ?: inp.lensFocalM.toDouble()
        val dRef = ScanBreath.reference(recs.map { it.focusD })
        val zp = DoubleArray(inp.photos.size) { 1.0 }; val zs = DoubleArray(inp.photos.size) { 1.0 }
        ScanBreath.zooms(breathF, inp.photos.map { it.focusD }, dRef).copyInto(zp)
        ScanBreath.zooms(breathF, inp.photos.map { it.stillFocusD }, dRef).copyInto(zs)
        val ncx = (ck.cx - ck.centerOffset + 0.5) / ck.width; val ncy = (ck.cy - ck.centerOffset + 0.5) / ck.height
        // v0.113.0：歪みを取る所は元の写真（raw）から、拡大率を合成した 1 回の読み出しで作る。拡大した写真（src）は特徴点と静止画の補正だけ
        val raw = inp.source
        fun zoomP(k: Int) = ScanBreath.Zoom(zp[used[k]], ncx, ncy)
        fun zoomS(k: Int) = ScanBreath.Zoom(zs[used[k]], ncx, ncy)
        val src = if (breathF > 0.0 && (zp.any { it != 1.0 } || zs.any { it != 1.0 }))
            ScanBreath.wrap(inp.source, zp, zs, ncx, ncy) else inp.source
        val breathLog = "breath f %.2f mm dRef %.2f D zoom preview %.4f..%.4f still %.4f..%.4f\n".format(breathF * 1000, dRef,
            used.minOf { zp[it] }, used.maxOf { zp[it] }, used.minOf { zs[it] }, used.maxOf { zs[it] })
        val withStill = inp.photos.count { it.stillPose != null }
        val useStill = inp.useStill ?: (withStill >= max(8, (inp.photos.size * STILL_SHARE).toInt()))
        val refW = inp.width ?: widthFor(recs.size)
        val previewSample = max(1, ck.width / 1000)

        fun <T> parallel(n: Int, nThreads: Int, task: (Int) -> T): List<T> {
            val pool = Executors.newFixedThreadPool(max(1, nThreads))
            try {
                return (0 until n).map { i -> pool.submit<T> { task(i) } }.map { f ->
                    try { f.get() } catch (e: ExecutionException) { throw e.cause ?: e }
                }
            } finally { pool.shutdownNow() }
        }
        fun readPreview(i: Int) = src.preview(used[i], previewSample) ?: src.preview(used[i], 2 * previewSample)
            ?: error("写真を読めません ${used[i]}")

        // 1) 特徴点
        fun roi(p: Pose): FloatArray? { val q = FloatArray(3); val r = floatArrayOf(1e9f, 1e9f, -1e9f, -1e9f); val s2 = ScanMatch.WORK_WIDTH.toFloat() / ck.width; val h = inp.boxSize * ROI_GROW / 2
            for (m in 0..7) { p.toCam(inp.boxCenter[0] + (if (m and 1 == 0) -h else h), inp.boxCenter[1] + (if (m and 2 == 0) -h else h), inp.boxCenter[2] + (if (m and 4 == 0) -h else h), q); if (q[2] < 0.05f) return null
                val u = (ck.fx * q[0] / q[2] + ck.cx) * s2; val v = (ck.fy * q[1] / q[2] + ck.cy) * s2; r[0] = min(r[0], u); r[1] = min(r[1], v); r[2] = max(r[2], u); r[3] = max(r[3], v) }
            return r }
        val done = AtomicInteger(0)
        val feats = parallel(recs.size, threads) { i ->
            val (px, w, h) = readPreview(i)
            ScanMatch.extract(px, w, h, roi = if (System.getProperty("s3d.roi") == "0") null else roi(recs[i].pose)).also { progress("特徴点", done.incrementAndGet(), recs.size) }
        }
        val tF = System.nanoTime()
        // 2) 照合（ARCore の姿勢と箱の奥行きから線の近く＋姿勢に頼らない記述子の照合）
        var rot0 = recs.map { it.pose.r }; var pos0 = recs.map { it.pose.t }
        val sc = ScanMatch.WORK_WIDTH.toDouble() / ck.width
        val k0 = doubleArrayOf(ck.fx * sc, ck.fy * sc, (ck.cx - ck.centerOffset + 0.5) * sc - 0.5, (ck.cy - ck.centerOffset + 0.5) * sc - 0.5)
        featHook?.invoke(used, feats, rot0, pos0, k0)
        val sel = ScanBA.selectPairs(rot0)
        val free = ScanMatch.matchFree(feats, sel, threads) { i, n -> progress("照合（記述子）", i, n) }
        // v0.116.0：撮影位置と特徴点を 1 つの網とみて、追跡の見失い（位置の跳び）を照合の前に直す。直した位置で、探す範囲も決まる
        val netLog = StringBuilder(); if (System.getProperty("s3d.cut") != "0") ScanNet.fix(feats.map { it.kp }, free, rot0, pos0, k0, netLog)?.let { rot0 = it.rot; pos0 = it.pos }
        // v0.117.0：続けて網平均（写真の角度と ARCore の移動量を、それぞれの確かさで同時に）
        if (System.getProperty("s3d.adj") != "0") ScanNet.adjust(feats.map { it.kp }, free, recs.map { it.pose.r }, recs.map { it.pose.t }, rot0, pos0, k0, netLog)?.let { rot0 = it.rot; pos0 = it.pos }
        val zr = recs.indices.map { ScanMatch.zRange(rot0[it], pos0[it], inp.boxCenter, inp.boxSize * 1.3f) }
        // v0.123.0：記述子だけでつながった組は、もう線の近くまで探し終えているので省く
        val linked = free.map { it.a to it.b }.toSet()
        val guided = ScanMatch.match(feats, sel.filter { it !in linked }, rot0, pos0, k0, zr, threads) { i, n -> progress("照合", i, n) }
        val pairs = guided + free
        val tM = System.nanoTime()
        // 3) 調整 → 同時の調整（失敗したら ScanBA の結果）
        val ba0 = ScanBA.run(feats.map { it.kp }, pairs, rot0, pos0, k0) { i, n -> progress("姿勢の調整", i, n) }
        var ba1 = if (System.getProperty("s3d.joint") == "0") ba0 else try {
            ScanJointBA.run(feats, ba0, threads, free, boardObs(src, used)) { i, n -> progress("同時の調整（照合）", i, n) }
        } catch (e: OutOfMemoryError) { System.gc(); ba0 } catch (e: InterruptedException) { throw e } catch (e: Exception) {
            if (inp.isCancel(e) || (e.cause?.let(inp.isCancel) == true)) throw e
            ba0
        }
        if (System.getProperty("s3d.baonly") == "1") throw BaOnly(used, ba1, "features ${feats.sumOf { it.count } / feats.size}/img ${sec(t0, tF)} s match ${sec(tF, tM)} s BA ${sec(tM, System.nanoTime())} s")
        val shapeLog = StringBuilder(netLog); val latheLog = StringBuilder(); val tS = System.nanoTime()
        // v0.124.0：机の面が傾いていれば、撮影位置と点をまとめて回し、水平にする
        if (ba1 !== ba0 && System.getProperty("s3d.level") != "0") ba1.let { b -> val p = ScanGrade.upper(b.xyz, b.sigma, inp.boxSize)
            ScanGround.level(p, inp.boxCenter, inp.boxSize, ScanFloor.estimate(b.xyz, inp.boxCenter, inp.boxSize, inp.tableY, b.sigma)?.y ?: inp.tableY, shapeLog)?.let { (R, c) ->
                val q = b.rot.indices.map { ScanGround.turn(R, c, Pose(b.rot[it], b.pos[it])) }
                ba1 = ScanBA.Result(q.map { it.r }, q.map { it.t }, b.fx, b.fy, b.cx, b.cy, b.k1, b.k2, b.reproj, b.points, b.log, ScanGround.turn(R, c, b.xyz), b.obs3d.map { ScanGround.turn(R, c, it, 1, 4) }, b.sigma)
                recs = recs.map { Photo(ScanGround.turn(R, c, it.pose), it.segment, it.stillPose?.let { s -> ScanGround.turn(R, c, s) }, it.focusD, it.stillFocusD) } } }
        fun outline(ba: ScanBA.Result): List<ScanRound.Seen>? = try {
            System.gc(); val rt = Runtime.getRuntime(); val lw = if (rt.maxMemory() - (rt.totalMemory() - rt.freeMemory()) > 220L shl 20) ScanLathe.WIDTH else 640
            val doneL = AtomicInteger(0)
            parallel(recs.size, min(threads, 4)) { i -> val (pp, pw, ph) = raw.preview(used[i], max(1, ck.width / ScanLathe.WIDTH)) ?: raw.preview(used[i], previewSample)!!; val s = pw.toDouble() / ScanMatch.WORK_WIDTH
                val w = min(pw, lw); val u = ScanRefine.undistortImg(pp, pw, ph, ba.fx * s, ba.fy * s, (ba.cx + 0.5) * s - 0.5, (ba.cy + 0.5) * s - 0.5, ba.k1, ba.k2, pw, ph, recs[i].pose, zoomP(i))
                progress("輪郭", doneL.incrementAndGet(), recs.size); val v = ScanLathe.view(u.rgb, pw, ph, w); val s1 = w / ScanMatch.WORK_WIDTH.toDouble()
                ScanRound.Seen(v, ScanLathe.Cam(DoubleArray(12) { if (it < 9) ba.rot[i][it].toDouble() else ba.pos[i][it - 9].toDouble() }, ba.fx * s1, ba.fy * s1, (ba.cx + 0.5) * s1 - 0.5, (ba.cy + 0.5) * s1 - 0.5)) }
        } catch (e: OutOfMemoryError) { System.gc(); latheLog.append("輪郭：メモリ不足\n"); null }
        var seen = outline(ba1)
        // 3.1) 逆計算による位置の補正（v0.115.0）：先に箱を当てはめ、箱の輪郭と合わない写真だけを直して照合し直す（[relocate]）
        val ba = if (seen == null || ba1 === ba0 || System.getProperty("s3d.fix") == "0") ba1 else try {
            relocate(inp, feats, ba1, free, boardObs(src, used), seen, threads, shapeLog)?.also { b -> seen = seen!!.mapIndexed { i, q -> ScanRound.Seen(q.v, q.c.with(camOf(b, i))) } } ?: ba1
        } catch (e: OutOfMemoryError) { System.gc(); ba1 }
        shapeLog.append("位置の補正まで %.1f s\n".format((System.nanoTime() - tS) / 1e9))
        // 3.2) 弱い点を、決まった姿勢で足す（姿勢は動かさない）。床・外形・削りの手がかりに使う
        val more = if (ba === ba0) null else try { ScanJointBA.extend(feats, ba, threads, shapeLog) } catch (e: OutOfMemoryError) { System.gc(); null }
        for (f in feats) f.weak = null
        var xyz = if (more == null) ba.xyz else ba.xyz + more.first; val sigma = if (more == null) ba.sigma else ba.sigma + more.third
        var obs3d = if (more == null) ba.obs3d else recs.indices.map { ba.obs3d[it] + more.second[it] }
        // 記述子は照合の後に捨てる（静止画の補正に使う写真は、組になった点の分だけ残す）
        ScanMatch.keepMatched(feats, pairs + (if (ba !== ba0) ScanJointBA.lastPairs else emptyList())) { i -> useStill && recs[i].stillPose != null }
        val tB = System.nanoTime()

        // 3.4) 床と、写真の輪郭（960 幅。空きが少なければ 640）。外形・部品・回転体の検出で同じ物を使い回す
        val fl = ScanFloor.estimate(xyz, inp.boxCenter, inp.boxSize, inp.tableY, sigma)
        var floorY = fl?.y ?: inp.tableY
        shapeLog.append("点の等級：1 級 ${sigma.count { it <= ScanGrade.G1_M }} 2 級 ${sigma.count { it > ScanGrade.G1_M && it <= ScanGrade.G2_M }} 3 級 ${sigma.count { it > ScanGrade.G2_M }}\n")
        // 3.5) 親を先に：外形が直方体なら式で決める（v0.114.0）。深度・積み上げ・輪郭の交わりと、静止画の補正は要らなくなる
        val outer = if (seen == null || System.getProperty("s3d.outer") == "0") null else try { ScanOuter.find(xyz, inp.boxCenter, inp.boxSize, floorY, seen, shapeLog)?.let { ScanBox.of(it) } } catch (e: OutOfMemoryError) { System.gc(); null }
        shapeLog.append("外形まで %.1f s\n".format((System.nanoTime() - tB) / 1e9))

        // 3.6) 回転体（器・びん・ミルなど）なら、輪郭から軸と側面を求め、写真の位置もその物を基準に直す（v0.107.0）
        fun findLathe(sn: List<ScanRound.Seen>): ScanLathe.Result? = try {
            val views = sn.map { it.v }; val s = views[0].w / ScanMatch.WORK_WIDTH.toDouble()
            latheLog.append("輪郭の幅 ${views[0].w}\n")
            // 特徴点が写真ごとに十分あれば姿勢は確か（220745 は 1 枚 400〜500 点、残り 0.4 画素）。模様のない所（ミル 091942）では足りない
            val firm = ba.obs3d.count { it.size / 4 >= FIRM_POINTS } >= 0.8 * recs.size
            // firm なら、大きく動かして合わせる候補（ARCore）は最後に必ず却下されるので、初めから試さない（v0.113.0）
            ScanLathe.run(views, listOf("特徴点" to recs.indices.map { Pose(ba.rot[it], ba.pos[it]) }, "ARCore" to recs.map { it.pose }).let { if (firm) it.take(1) else it },
                doubleArrayOf(ba.fx * s, ba.fy * s, (ba.cx + 0.5) * s - 0.5, (ba.cy + 0.5) * s - 0.5), inp.boxCenter, inp.boxSize, floorY, threads, latheLog, firm) { i, n -> progress("回転体を探しています", i, n) }
        } catch (e: OutOfMemoryError) { System.gc(); latheLog.append("回転体：メモリ不足\n"); null }
        var lathe = if (outer != null || seen == null || System.getProperty("s3d.lathe") == "0") null else findLathe(seen!!)
        // 回転体で撮影位置を直したら、点を交会し直し、床も求め直す（v0.121.0：前は直す前の点のままだった）
        val asIs = Triple(xyz, obs3d, floorY)
        lathe?.let { l -> val f0 = floorY; ScanGrade.move(xyz, obs3d, recs.indices.map { Pose(ba.rot[it], ba.pos[it]) }, l.poses).let { xyz = it.first; obs3d = it.second }
            floorY = ScanFloor.estimate(xyz, inp.boxCenter, inp.boxSize, inp.tableY, sigma)?.y ?: f0; latheLog.append("点の交会し直し：床 %+.1f mm\n".format((floorY - f0) * 1000)) }
        fun posed(i: Int) = lathe?.poses?.get(i) ?: Pose(ba.rot[i], ba.pos[i])
        // v0.120.0：地面の証拠を 1 回だけ作り、回転体の検査とすき間の処理の両方に使う（別々に決めると、片方が空けた所をもう片方が埋める）
        var ground = if (outer != null || System.getProperty("s3d.ground") == "0") null else try { progress("地面の見える所", 0, 1)
            ScanGround.Seen.of(recs.size, { i -> raw.preview(used[i], 2)?.let { (px, w, h) -> val s2 = w.toDouble() / ScanMatch.WORK_WIDTH; ScanRefine.undistortImg(px, w, h, ba.fx * s2, ba.fy * s2, (ba.cx + 0.5) * s2 - 0.5, (ba.cy + 0.5) * s2 - 0.5, ba.k1, ba.k2, w, h, posed(i), zoomP(i), 1) } },
                ScanGround.plane(ScanGrade.upper(xyz, sigma, inp.boxSize), inp.boxCenter, floorY), inp.boxCenter, min(threads, 4)).also { latheLog.append(it.log) } } catch (e: OutOfMemoryError) { System.gc(); latheLog.append("地面：メモリ不足\n"); null }
        // 回転体の検査：1) 中を通る視線に地面が見える部品は誤り 2) 回転体で説明できない物が残っていれば、ふつうの仕上げと合わせる（mixed）
        var mixed = false
        lathe?.let { l0 -> val g = ground ?: return@let; val body = l0.solids.maxOf { g.against(ScanLathe.core(it)) }; val bars = l0.bars.map { g.against(ScanLathe.core(it)) }
            val left = with(ScanLathe) { val l = l0; g.leftover(inp.boxCenter, inp.boxSize, floorY) { l.gap(it) < SKIN } }; val vol = l0.solids.sumOf { s -> (1 until s.h.size).sumOf { Math.PI * s.r[it] * s.r[it] * (s.h[it] - s.h[it - 1]) } } * 1e6
            latheLog.append("回転体の検査：地面の見える割合 本体 %.3f 棒 %s　説明できない塊 %.1f cm3（本体 %.0f cm3）\n".format(java.util.Locale.US, body, bars.joinToString { "%.3f".format(java.util.Locale.US, it) }, left, vol))
            if (body > MAX_AGAINST) { latheLog.append("回転体と認めない：中を通して地面が見える\n"); lathe = null; xyz = asIs.first; obs3d = asIs.second; floorY = asIs.third; return@let }
            if (bars.any { it > MAX_AGAINST } && l0.clear == null) lathe = ScanLathe.only(l0, l0.bars.filterIndexed { i, _ -> bars[i] <= MAX_AGAINST })
            mixed = l0.clear == null && left > max(MIN_LEFT_CM3, MIN_LEFT * vol); if (mixed) latheLog.append("回転体とほかの形を合わせる\n") }
        // 3.7) 箱でも回転体でもなければ、軸線を見いだして円柱（手すり・管など）を部品にする（v0.116.0）
        val cyls = if (outer != null || lathe != null || seen == null || System.getProperty("s3d.cyl") == "0") emptyList() else try { progress("軸線を探しています", 0, 1)
            ScanCylinder.find(seen!!, DoubleArray(3) { inp.boxCenter[it].toDouble() }, inp.boxSize.toDouble(), floorY.toDouble(), threads, latheLog).filter { it.ok }
                // v0.124.0：机の木目を棒と見誤ったもの：中を通して地面が見える
                .filter { c -> val a = ground?.against((1..19).map { c.at(c.lo + (c.hi - c.lo) * it / 20) }) ?: 0.0; latheLog.append("円柱の検査：地面の見える割合 %.3f%s\n".format(a, if (a > MAX_AGAINST) " → 除く" else "")); a <= MAX_AGAINST } } catch (e: OutOfMemoryError) { System.gc(); latheLog.append("軸線：メモリ不足\n"); emptyList() }
        if (outer == null) seen = null   // 輪郭の画像（約 90 MB）を抱えたままにしない

        // 4) 歪み取り・静止画の補正（写真ごとに独立なので並列）。形はプレビュー（調整の姿勢）、直した静止画は貼り付けだけ
        val kBa = doubleArrayOf(ba.fx, ba.fy, ba.cx, ba.cy, ba.k1, ba.k2)
        val fixes = arrayOfNulls<ScanStillFix.Fix>(recs.size)
        val doneU = AtomicInteger(0)
        val pairsU = parallel(recs.size, min(threads, STILL_THREADS)) { i ->
            val rec = recs[i]
            val (pp, pw, ph) = (if (outer != null) src.preview(used[i], 2 * previewSample) else null) ?: readPreview(i)
            val col = ScanPhoto.sample(pp, pw, ph, feats[i].kp, ScanMatch.WORK_WIDTH)
            val stP = if (useStill && outer == null) rec.stillPose else null   // 静止画は輪郭の合わせ直しだけに使うので、外形が決まっていれば読まない
            if (stP != null) src.still(used[i], max(1, src.stillWidth(used[i]) / 1000))?.let { (sp, sw, sh) ->
                val baP = Pose(ba.rot[i], ba.pos[i])
                fixes[i] = ScanStillFix.fix(feats[i], ba.obs3d[i], pp, pw, ph, sp, sw, sh, kBa,
                    listOf(baP, ScanStill.transfer(baP, rec.pose, stP)), i.toLong())
            }
            val s2 = pw.toDouble() / ScanMatch.WORK_WIDTH
            val img = ScanRefine.undistortImg(pp, pw, ph, ba.fx * s2, ba.fy * s2, (ba.cx + 0.5) * s2 - 0.5, (ba.cy + 0.5) * s2 - 0.5,
                ba.k1, ba.k2, refW, Math.round(refW.toFloat() * ph / pw), posed(i))
            progress("歪み取り・静止画の補正", doneU.incrementAndGet(), recs.size)
            img to col
        }
        val undistortLog = "undistort+stillfix %.1f s (threads %d)\n".format((System.nanoTime() - tB) / 1e9, min(threads, STILL_THREADS))
        val fixLog = if (useStill) ScanStillFix.log(fixes.filterNotNull()) else ""
        fun stillOk(i: Int) = useStill && fixes[i]?.pose != null
        fun poseOf(i: Int): Pose = if (stillOk(i)) fixes[i]!!.pose!! else Pose(ba.rot[i], ba.pos[i])
        // 写真ごとの明るさ・色をそろえる（v0.68.0）
        val gains = ScanPhoto.gains(recs.size, pairs, pairsU.map { it.second })
        val imgs = pairsU.indices.map { ScanPhoto.apply(pairsU[it].first, gains, it) }

        // 5) 床（調整の点から。ARCore の平面は黒い物のまわりで数 cm 浮く）と物のおおよその形（箱を物が入る大きさに）
        val (bc0, bs0) = ScanFloor.grownBox(inp.boxCenter, inp.boxSize, floorY, FLOOR_MARGIN_M)
        val shape = if (System.getProperty("s3d.prior") == "0") null else ScanPrior.fit(xyz, bc0, bs0, floorY)   // 物かもしれない範囲なので、3 級の点も使う（絞るとマグの取っ手が削れた：0.86→0.81）
        val (bc, bs) = shape?.grow(bc0, bs0) ?: (bc0 to bs0)

        // 6) 形と貼り付け。貼り付けは元の大きさの写真（静止画は直した姿勢と色の表）
        // v0.113.0：静止画（3840 幅）は読むときに半分にする。使う側（輪郭の合わせ直し・凹凸・部品）はどれも 1920 幅以下に縮めてから使っていた
        fun stillSample(k: Int) = if (src.stillWidth(used[k]) > 2 * ScanEdgeHull.SD_MAX_W - 100) 2 else 1
        val hiW = recs.indices.firstOrNull { stillOk(it) }?.let { src.stillWidth(used[it]) / stillSample(it) } ?: ck.width
        /** 写真 i を 1/sample で読み、歪みと明るさを直す */
        fun load(i: Int, still: Boolean, sample: Int): ScanRefine.Img? = (if (still) raw.still(used[i], sample) else raw.preview(used[i], sample))?.let { (px, w, h) ->
            if (still) ScanStillFix.applyLut(px, fixes[i]!!.lut!!)
            val s2 = w.toDouble() / ScanMatch.WORK_WIDTH
            ScanPhoto.apply(ScanRefine.undistortImg(px, w, h, ba.fx * s2, ba.fy * s2, (ba.cx + 0.5) * s2 - 0.5, (ba.cy + 0.5) * s2 - 0.5,
                ba.k1, ba.k2, w, h, if (still) poseOf(i) else posed(i), if (still) zoomS(i) else zoomP(i), threads), gains, i)
        }
        val texHi: (Int) -> ScanRefine.Img? = { i -> if (stillOk(i)) load(i, true, stillSample(i)) else load(i, false, 1) }
        // v0.85.0：貼り付けはプレビューを元の大きさ（静止画と同じ 1920×1080）で、同時の調整の姿勢で。
        //  静止画は補正した姿勢・色の表がわずかにずれ、シールの裂け・ドームの筋が出た（091358）。静止画は輪郭の合わせ直しだけに使う
        val texPaint: (Int) -> ScanRefine.Img? = { i -> load(i, false, 1) }
        val r = if (outer != null) ScanRefine.runBox(outer, seen!!, imgs, bc, bs, ck.width.toFloat() / refW, texPaint, { i -> load(i, false, 2) }, min(threads, 4), progress)
            else if (lathe != null && !mixed) ScanRefine.paint(lathe!!.mesh, lathe!!.patches, lathe!!.clear, imgs, inp.boxCenter, inp.boxSize, ck.width.toFloat() / refW, texPaint, min(threads, 4), progress) else ScanRefine.run(imgs, bc, bs, floorY,
            ScanRefine.Options(prior = shape, threads = min(threads, 4), capPoints = ScanGrade.upper(xyz, sigma, inp.boxSize), surePoints = ScanGrade.sure(xyz, sigma), viewPoints = obs3d.map { o -> FloatArray(o.size / 4 * 3) { o[it / 3 * 4 + 1 + it % 3] } }, focus = inp.boxCenter, focusSize = inp.boxSize),
            hiW.toFloat() / refW, texHi, ScanKrig.controlPoints(obs3d, ba.pos, ba.fx), progress, texPaint,
            { i -> if (stillOk(i)) load(i, true, 2 * stillSample(i)) else load(i, false, 2) }, { i -> load(i, false, 2) }, cyls, ground, lathe)
        val segCounts = inp.photos.groupingBy { it.segment }.eachCount().toSortedMap()
        val log = "segments $segCounts imgs ${recs.size}/${inp.photos.size} width $refW features ${feats.sumOf { it.count } / max(1, feats.size)}/img " +
            "pairs ${pairs.size} (free ${free.size}) threads $threads features ${sec(t0, tF)} s match ${sec(tF, tM)} s BA ${sec(tM, tB)} s total ${sec(t0, System.nanoTime())} s\n" +
            "heap after refine %d/%d MB\n".format(Runtime.getRuntime().let { (it.totalMemory() - it.freeMemory()) shr 20 }, Runtime.getRuntime().maxMemory() shr 20) +
            breathLog + ba.log + "# 外形\n" + shapeLog + "# 回転体\n" + latheLog + undistortLog + fixLog + ScanPhoto.log(gains) +
            (fl?.log ?: "floor not found (ARCore %.4f)\n".format(inp.tableY)) + (shape?.log ?: "prior none\n") +
            "box size %.3f (tapped %.3f)\n".format(bs, inp.boxSize) + r.log + "kept %.2f (use if >= %.2f)\n".format(r.kept, MIN_KEPT)
        return Output(r, used, ba, lathe?.solids?.get(0)?.let { (it.o[1] + it.h[0] * it.d[1]).toFloat() } ?: floorY, fl != null || lathe != null, recs.indices.map { if (lathe != null) posed(it) else poseOf(it) }, recs.indices.map { stillOk(it) }, useStill, feats.map { it.kp }, log)
    }
}
