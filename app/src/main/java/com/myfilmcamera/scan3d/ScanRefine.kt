package com.myfilmcamera.scan3d

import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * 仕上げ（v0.59.0）：撮り終えたあと、保存した写真から細かい形を作り直す。Android に依らない。
 *
 * 2026-12-10 に v0.58.0 の実機データ（黒いスピーカー、FHD 写真 168 枚）で作業環境で試した方式をそのまま移した：
 *  1. 深度：写真ごとに近い写真（視線の角度 4〜30°、12° に近い順に 4 枚）と見比べる。逆数で等間隔の面を掃き、
 *     7×7 の ZNCC の上位 2 枚の平均が最大の面（放物線で補間）。ZNCC 0.5 未満・模様のない所は捨てる
 *  2. 一致検査：その点を近い写真の深度に投影し、1% 以内で一致するのが 2 枚以上なら残す（実験では 27% が残った）
 *  3. 積み上げ：Tsdf（ボクセル＝箱 ÷ 160、2 mm 以上）。確からしさ＝ZNCC
 *  4. 穴埋め：一致した深度の視線が通った所を「空き」、どの視線も通らず 1/3 以上のカメラから見える所を「中身」とし、
 *     床に接した一番大きな塊だけ残す（スペースカービング）。ならした場を、積み上げで見えていない所だけに補う。
 *     模様のない面（黒いスピーカーの側面）の穴が埋まる
 * 実験の結果：作業環境の C で 1 枚 11 秒（960×540・128 面）。アプリでは 640×360・64 面・並列で数十秒の見込み。
 */
object ScanRefine {

    const val TOP_CAP_M = 0.004f        // 調整の点の天面（97 パーセンタイル）に足す余裕
    const val TOP_CAP_RANGE_M = 0.04f   // これより高い頂点は天面ではなく別の物とみなして触らない
    const val TOP_CAP_MIN_POINTS = 150  // 天面の見積もりに使う調整の点の最少数

    class Options(
        /** v0.79.0：調整の点から求めた物のおおよその形（切り抜きの「物かもしれない範囲」に足す） */
        val prior: ScanPrior.Shape? = null,
        /** v0.80.0：調整の 3D 点（2 枚以上・交会角 5° 以上、x, y, z）。ScanCap.pointCap に使う */
        val capPoints: FloatArray? = null,
        /** v0.122.0：1 級の点（[ScanGrade]）。平面に合わせてよいかの検査に使う */
        val surePoints: FloatArray = FloatArray(0),
        /** v0.125.0：写真ごとの、見えている特徴点（x, y, z の並び）。奥行きを探す範囲に使う（[ScanDepth]） */
        val viewPoints: List<FloatArray>? = null,
        /** v0.125.0：利用者が囲った箱の中心と一辺。この真ん中の物だけを残す（[ScanObject]） */
        val focus: FloatArray? = null, val focusSize: Float = 0f, /** 床のでこぼこ・敷物の高さ（これより下は物の根元だけ残す）。0 なら点から決める */ val rise: Float = 0f,
        val planes: Int = 64,
        val radius: Int = 3,
        val neighbors: Int = 4,
        val nccMin: Float = 0.5f,
        val consistRel: Float = 0.01f,
        val consistMin: Int = 2,
        val voxelMinM: Float = 0.0015f,
        val gridDiv: Int = 160,
        val threads: Int = 4,
    )

    class Result(val tsdf: Tsdf, val mesh: Mesh, val log: String, val kept: Float, val textured: ScanTexture.Result? = null)

    /**
     * 全体：写真から深度 → 一致検査 → 積み上げ → 穴埋め → 面。
     * center・size は範囲の箱（アンカー基準）、floorY は机の面の高さ。progress は（段階、何枚目、全部）
     */
    internal fun run(imgs: List<ScanImg>, center: FloatArray, size: Float, floorY: Float, o: Options = Options(),
            texHiScale: Float = 1f, texHi: ((Int) -> ScanImg?)? = null,
            ctrl: List<FloatArray> = emptyList(),
            progress: (String, Int, Int) -> Unit = { _, _, _ -> }, texPaint: ((Int) -> ScanImg?)? = null,
            /** 縮めた写真（960 幅前後）：texHi の半分・texPaint の半分。輪郭・凹凸・札を探す所で使う（v0.113.0） */
            midHi: ((Int) -> ScanImg?)? = null, midPaint: ((Int) -> ScanImg?)? = null, /** v0.116.0：見つけた円柱（ScanCylinder） */ cyls: List<ScanCylinder.Cyl> = emptyList(), /** v0.120.0：地面の証拠と、見いだした回転体 */ ground: ScanGround.Seen? = null, lathe: ScanLathe.Result? = null): Result {
        val log = StringBuilder()
        var t0 = System.nanoTime()
        fun lap(s: String) { val t1 = System.nanoTime(); log.append(s).append(" %.1f s\n".format((t1 - t0) / 1e9)); t0 = t1 }
        val pool = Executors.newFixedThreadPool(max(1, o.threads))
        // v0.125.0：深度は、物の上の 1 画素の大きさをそろえて切り抜いた写真 dimg で求める（ScanDepth）。元の写真が無ければ従来どおり imgs で
        val fine = texPaint != null && System.getProperty("s3d.fine") != "0"
        val dimg = if (!fine) imgs else { val two = Executors.newFixedThreadPool(min(2, max(1, o.threads))); val cut = java.util.concurrent.atomic.AtomicInteger(0)   // 元の大きさの写真を開くので同時に 2 枚まで
            try { imgs.indices.map { k -> two.submit<ScanImg> { (texPaint!!(k)?.let { ScanDepth.crop(it, center, size) } ?: ScanDepth.empty(imgs[k].pose)).also { progress("切り抜き", cut.incrementAndGet(), imgs.size) } } }.map { it.get() }.toMutableList() } finally { two.shutdownNow() } }
        if (fine) lap("crop %.1f 万画素/枚".format(dimg.sumOf { it.w * it.h } / 1e4 / dimg.size))
        val dhalf = if (fine && ScanDepth.BEHIND) dimg.map { ScanDepth.half(it) }.toMutableList() else mutableListOf()
        val nbrs = if (fine) ScanDepth.neighbors(dimg, center) else ScanStereo.neighbors(imgs, o.neighbors)
        val done = java.util.concurrent.atomic.AtomicInteger(0)
        // 確からしさは 0〜1 を 1 バイトに（メモリを減らす）
        val futs: MutableList<Future<Pair<FloatArray, ByteArray>>> = imgs.indices.mapTo(ArrayList()) { k ->
            pool.submit<Pair<FloatArray, ByteArray>> {
                val nb = nbrs[k]
                val res = if (nb.size < 2) FloatArray(dimg[k].w * dimg[k].h) to FloatArray(dimg[k].w * dimg[k].h)
                else if (fine) { val (zn, zf) = ScanDepth.range(dimg[k], o.viewPoints?.getOrNull(k), center, size); ScanDepth.sweep(dimg[k], nb.map { dimg[it] }, zn, zf, o.viewPoints?.getOrNull(k)).let { d -> if (ScanDepth.BEHIND) ScanDepth.behind(d, dimg[k].w, dhalf[k], nb.map { dhalf[it] }, zf) else d } }
                else { val (zl, zh) = ScanStereo.depthRange(imgs[k], center, size); ScanStereo.depthMap(imgs[k], nb.map { imgs[it] }, zl, zh, o, center, size) }
                progress("深度", done.incrementAndGet(), imgs.size)
                res.first to ByteArray(res.second.size) { (res.second[it].coerceIn(0f, 1f) * 255).toInt().toByte() }
            }
        }
        // v0.79.1：中止・例外のとき残りの仕事を捨てる（旧：shutdown のみで、深度 90 枚が走り切るまで中止が効かなかった）
        val raw = try { futs.map { it.get() }.toMutableList() } finally { pool.shutdownNow() }; dhalf.clear()
        lap("depth ${imgs.size} imgs" + if (fine) "" else " ${imgs[0].w}x${imgs[0].h} planes ${o.planes}")
        progress("一致検査", 0, 1)
        val (depths, keptRatio) = ScanStereo.consistency(dimg, raw.map { it.first }, nbrs, o)
        lap("consistency kept %.2f".format(keptRatio))
        // 掃除と補完（並列）
        progress("掃除と補完", 0, 1)
        val pool2 = Executors.newFixedThreadPool(max(1, o.threads))
        val removed = java.util.concurrent.atomic.AtomicLong(0)
        val fills = imgs.indices.map { k ->
            pool2.submit<BooleanArray> {
                removed.addAndGet(ScanStereo.cleanDepth(depths[k], dimg[k].w, dimg[k].h).toLong())
                val f = ScanStereo.fillDepth(dimg[k], nbrs[k].map { dimg[it] }, depths[k], raw[k].first)
                progress("掃除と補完", done.incrementAndGet() - imgs.size, imgs.size); f
            }
        }.let { fs -> try { fs.map { it.get() } } finally { pool2.shutdownNow() } }
        val tot = dimg.sumOf { it.w * it.h }.toFloat()
        val validRatio = depths.sumOf { d -> d.count { it > 0f } } / tot
        lap("clean removed %.3f filled %.3f valid %.2f".format(removed.get() / tot, fills.sumOf { f -> f.count { it } } / tot, validRatio))

        val p = ScanParams.OBJECT.copy(voxelMinM = max(o.voxelMinM, size / o.gridDiv), voxelMaxM = max(o.voxelMinM, size / o.gridDiv) * 4,
            depthMaxM = 3f, maxVoxels = 8_000_000)
        val t = Tsdf(p, center, size)
        for ((k, im) in dimg.withIndex()) {
            progress("積み上げ", k + 1, imgs.size)
            val conf = FloatArray(raw[k].second.size) { if (fills[k][it]) 0.35f else (raw[k].second[it].toInt() and 255) / 255f }
            t.integrate(depths[k], conf, im.k, im.pose, im.rgb, im.k)
        }
        System.getProperty("s3d.dumpfuse")?.let { f -> java.io.File(f).outputStream().use { ScanExport.writeGlb(SurfaceNets.extract(t, minWeight = ScanParams.EXTRACT_MIN_WEIGHT), floatArrayOf(0f, 0f, 0f), it) } }
        lap("integrate voxel ${t.voxel} voxels ${t.voxelCount} full ${t.full}")
        progress("穴埋め", 0, 1)
        val n = IntArray(3) { t.hi[it] - t.lo[it] + 1 }
        // v0.125.0：囲った箱の真ん中の物だけを残す。まわりの砂利・看板は、ここで面・中身・「物かもしれない範囲」から外す
        val only = if (o.focus == null || System.getProperty("s3d.object") == "0") null else ScanObject.mask(t, t.lo, n, o.focus, o.focusSize, floorY, if (o.rise > 0) o.rise else ScanObject.rough(o.capPoints, floorY), log)
        val others = only?.others(t, t.lo, n)
        only?.let { k -> for (i in k.surf.indices) if (!k.surf[i]) { val x = i % n[0] + t.lo[0]; val y = i / n[0] % n[1] + t.lo[1]; val z = i / (n[0] * n[1]) + t.lo[2]; t.find(x, y, z)?.let { b -> b.weight[t.local(x, y, z)] = 0f } } }
        val seenSurface = ScanField.measured(t, t.lo, n)
        val occ = ScanField.carve(dimg, depths, raw.map { it.first }, t.voxel, t.lo, n, floorY).also { c -> only?.let { k -> for (i in c.indices) if (!k.body[i]) c[i] = 0 } }
        val keep: ((DoubleArray) -> Boolean)? = lathe?.let { l -> { p -> with(ScanLathe) { l.gap(p) < 0 } } }
        ground?.let { it.clear(occ, t.lo, n, t.voxel, cyls, keep, log); lap("ground") }
        val filled = ScanField.mergeCarve(t, occ, t.lo, n, imgs, depths, floorY, o.threads, o.prior, dimg, only?.body)
        lap("carve occupied ${occ.count { it.toInt() != 0 }} filled $filled\n${ScanSil.lastLog}")
        // v0.120.0：輪郭の交わりで作った形にも、空いている所を反映する（深度の「中身」だけを削っても、輪郭の側が取っ手の穴や縁のまわりを埋め直していた）
        val open = if (ground == null || !ScanField.lastHull) null else ScanField.lastField?.let { f -> ground.clear(ByteArray(f.size) { if (f[it] > 0f) 1 else 0 }, ScanField.lastFieldLo, ScanField.lastFieldN, t.voxel, cyls, keep, log) }
        fun clearField(f: FloatArray) { open?.forEach { f[it] = min(f[it], -0.7f * t.voxel * 1000f) } }
        if (open != null && open.isNotEmpty()) { clearField(ScanField.lastField!!); ScanField.writeField(t, ScanField.lastField!!, ScanField.lastFieldLo, ScanField.lastFieldN); lap("ground hull ${open.size}") }
        if (!ScanField.lastHull && System.getProperty("s3d.hue") != "0") ground?.let { it.clear(t, cyls, keep, log); lap("ground surface") }
        progress("面", 0, 1)
        var m0 = SurfaceNets.extract(t, minWeight = ScanParams.EXTRACT_MIN_WEIGHT)
        // v0.80.0：高い解像度の輪郭で交わりを作り直し、輪郭で決まらない面を実測で削る
        var edgeOk = false; var fused = false
        val fl0 = ScanField.lastField
        if (ScanField.EDGE_HULL && ScanField.lastHull && fl0 != null && texHi != null && m0.vertexCount > 0) {
            try {
                val lo = ScanField.lastFieldLo; val nn = ScanField.lastFieldN
                val fe = ScanEdgeHull.refine(m0, fl0, lo, nn, t.voxel, floorY, imgs.size, texHi, o.threads) { i, k -> progress("輪郭", i, k) }
                lap(ScanEdgeHull.lastLog)
                if (fe != null) {
                    ScanField.writeField(t, fe, lo, nn); val mE = SurfaceNets.extract(t, minWeight = ScanParams.EXTRACT_MIN_WEIGHT)
                    ScanCap.lastLog = ""
                    val st = ScanCap.stereo(mE, imgs, floorY, o.threads, t.voxel) { i, k -> progress("ステレオ", i, k) }
                    lap("stereo samples ${st.size} good ${(0 until st.size).count { st.good(it) }}")
                    System.getProperty("s3d.dumpst")?.let { fn -> java.io.File(fn).printWriter().use { w -> for (i in 0 until st.size) w.println("${st.v[i * 3]} ${st.v[i * 3 + 1]} ${st.v[i * 3 + 2]} ${st.nrm[i * 3]} ${st.nrm[i * 3 + 1]} ${st.nrm[i * 3 + 2]} ${st.d[i]} ${st.score[i]} ${st.second[i]} ${st.agree[i]} ${st.tex[i]}") } }
                    ScanCap.heightCap(fe, lo, nn, t.voxel, mE, st, floorY, imgs)
                    ScanField.writeField(t, fe, lo, nn); val mH = SurfaceNets.extract(t, minWeight = ScanParams.EXTRACT_MIN_WEIGHT)
                    o.capPoints?.let { ScanCap.pointCap(fe, lo, nn, t.voxel, mH, it, st, floorY, imgs) }
                    fused = System.getProperty("s3d.fuse") != "0" && ScanField.fuse(fe, seenSurface, lo, nn, t.voxel, floorY, log)
                    clearField(fe)
                    // 実測で足した面にも、床の見える所を反映する（枝の間の膜は測った奥行きのにじみで戻ってくる）
                    if (fused && ground != null && System.getProperty("s3d.hue") != "0") { ground.clear(ByteArray(fe.size) { if (fe[it] > 0f) 1 else 0 }, lo, nn, t.voxel, cyls, keep, log).forEach { fe[it] = min(fe[it], -0.7f * t.voxel * 1000f) }; lap("ground fused") }
                    ScanField.writeField(t, fe, lo, nn)
                    // v0.129.0：測れていない面のうち、写真どうしで色がそろわない所（葉・枝の間の膜）を外す
                    if (fused && System.getProperty("s3d.peel") != "0" && ScanPeel.run(fe, lo, nn, t.voxel, floorY, imgs, o.threads, { seenSurface.w[it] >= 15 && seenSurface.dist[it] < 100 }, others, if (!fine || System.getProperty("s3d.thru") == "0") null else ScanPeel.Through(dimg, depths, floorY, center)) { ScanField.writeField(t, fe, lo, nn); SurfaceNets.extract(t, minWeight = ScanParams.EXTRACT_MIN_WEIGHT) } > 0) ScanField.writeField(t, fe, lo, nn)
                    if (fused) lap(ScanPeel.lastLog)
                    m0 = SurfaceNets.extract(t, minWeight = ScanParams.EXTRACT_MIN_WEIGHT)
                    System.getProperty("s3d.dumpfield")?.let { fn -> java.io.DataOutputStream(java.io.BufferedOutputStream(java.io.FileOutputStream(fn))).use { w ->
                        w.writeFloat(t.voxel); w.writeFloat(floorY); for (q in lo) w.writeInt(q); for (q in nn) w.writeInt(q); for (x in fe) w.writeFloat(x) } }
                    ScanField.lastField = fe
                    edgeOk = true
                    lap(ScanCap.lastLog.trimEnd())
                }
            } catch (e: OutOfMemoryError) { log.append("edge hull failed: out of memory\n") }
        }
        // v0.138.0：深度の写真・奥行きはここまで。貼り付けのためにメモリを空ける（岩を 512 MB で流すと、貼り付けで足りなくなった）
        raw.clear(); futs.clear(); if (fine) { (dimg as MutableList).clear(); (depths as MutableList).clear() }
        // 床の平面で切る（v0.65.0：箱を床の下まで広げたので、床の切れ端が入る）
        var m = ScanFloor.cut(m0, floorY + if (ScanField.lastHull) -0.001f else ScanFloor.CUT_ABOVE_M) // 輪郭の交わりは床より上だけなので底を残す
        lap("mesh verts ${m.vertexCount} tris ${m.triangleCount} (before floor cut ${m0.triangleCount})")
        progress("なめらかに・色", 0, 1)
        ScanField.smoothMesh(m)
        // v0.122.0：深度の刻みと格子では 3 cm より細かい起伏が半分しか残らないので、写真で高さを測り直す
        // 同じ写真を札探しでも読むので、四角形もここで拾っておく（v0.128.0）
        var quads: List<ScanCard.Quads>? = null; val card = texPaint != null && System.getProperty("s3d.card") != "0"
        if (midPaint != null && System.getProperty("s3d.detail") != "0") try { val vs = ArrayList<ScanDetail.View>(); val low = ArrayList<ScanImg>(); val qs = ArrayList<ScanCard.Quads>(); val two = Executors.newFixedThreadPool(max(1, o.threads))
            try { imgs.indices.map { k -> two.submit<Pair<ScanDetail.View, ScanCard.Quads?>?> { midPaint(k)?.let { ScanDetail.view(it) to if (card) ScanCard.quads(it) else null } } }.forEachIndexed { k, f -> f.get()?.let { (v, q) -> vs += v; low += imgs[k]; if (q != null) qs += q } } } finally { two.shutdownNow() }
            if (card) quads = qs; lap("detail photos")
            m = ScanDetail.run(m, vs, low, t.voxel, o.threads, log) { i, n2 -> progress("細部を測っています", i, n2) }; lap("detail") } catch (e: Throwable) { if (generateSequence(e) { it.cause }.none { it is OutOfMemoryError }) throw e; System.gc(); log.append("detail failed: out of memory\n") }   // 並列の仕事の中の不足は包まれて届く
        // v0.80.0：実測で削った後はクリギング・天面の切り揃えは使わない（二重に直さない）
        if (ctrl.isNotEmpty() && ScanField.lastHull && !edgeOk) log.append(ScanKrig.apply(m, ctrl, floorY, ScanField.rimLookup()))
        // v0.79.3：輪郭の交わりは真上に近い写真が足りないと天面が屋根形に尖る（実機 233852：天面 206 mm、実寸 189 mm）。
        // 調整の点が天面に十分あるとき（prior.count >= TOP_CAP_MIN_POINTS）、その高さ＋TOP_CAP_M を超える頂点を同じ高さに揃える
        val topPrior = o.prior
        if (ScanField.lastHull && !edgeOk && topPrior != null && topPrior.count >= TOP_CAP_MIN_POINTS) {
            val cap = topPrior.top + TOP_CAP_M; var nCap = 0; var maxOver = 0f
            for (v in 0 until m.vertexCount) {
                val y = m.positions[v * 3 + 1]
                if (y > cap && y < cap + TOP_CAP_RANGE_M) { maxOver = max(maxOver, y - cap); m.positions[v * 3 + 1] = cap; nCap++ }
            }
            log.append("top cap %.1f mm above floor, flattened %d verts (max %.1f mm)\n".format((cap - floorY) * 1000, nCap, maxOver * 1000))
        }
        val rc = ScanPaint.recolor(m, imgs, o.threads)
        lap("smooth + recolor %d/%d".format(rc, m.vertexCount))
        // v0.67.0：三角形を減らして写真を貼る（1990 年代の CG 程度）。失敗しても細かい面は残す
        progress("写真を貼る", 0, 1)
        val tex = try {
            // v0.116.0：格子の 1/3 を超えてつぶさない（多くても 3 万枚）
            val cy = if (System.getProperty("s3d.section") == "0") cyls else ScanCylinder.round(cyls, imgs, m, log).also { if (cyls.isNotEmpty()) lap("section") }   // v0.126.0：角柱を円柱に置き換えない
            val s = ScanSimplify.run((if (cy.isEmpty()) m else ScanCylinder.strip(m, cy)).let { q -> if (lathe == null) q else ScanLathe.strip(q, lathe) }, if (fused) 9000 else ScanSimplify.TARGET_TRIS, t.voxel / 3.0, 30000)
            lap("simplify tris ${s.triangleCount}")
            val (tx, l) = shapeAndPaint(s, imgs, texHiScale, texHi, texPaint, if (!card) null else { lg -> progress("貼り紙・板を探しています", 0, 1); quads?.let { ScanCard.find(it, center, size, floorY, lg) } ?: ScanCard.search(imgs.size, midPaint ?: texPaint!!, center, size, floorY, lg) }, midHi, cyls = cy, lathe = lathe, sure = o.surePoints, others = others) { lap(it) }
            log.append(l); log.append(tx.log); lap("texture"); tx
        } catch (e: Throwable) { log.append("texture failed ${e.javaClass.simpleName}: ${e.message}\n"); null }
        return Result(t, m, log.toString(), keptRatio, tex)
    }

    /** v0.114.0：外形の直方体が先に決まっているとき。深度・積み上げ・輪郭の交わりは通らず、面の上の部品 → 貼り付けだけ */
    internal fun runBox(b: ScanBox.Fit, seen: List<ScanRound.Seen>, imgs: List<ScanImg>, center: FloatArray, size: Float, hiScale: Float, hi: (Int) -> ScanImg?, mid: (Int) -> ScanImg?, threads: Int, progress: (String, Int, Int) -> Unit): Result {
        val log = StringBuilder(); var t0 = System.nanoTime(); fun lap(s: String) { val t1 = System.nanoTime(); log.append(s).append(" %.1f s\n".format((t1 - t0) / 1e9)); t0 = t1 }
        progress("部品を探しています", 0, 1); ScanPaint.recolor(b.mesh, imgs, threads)
        val vox = max(0.0015f, size / 160); val t = Tsdf(ScanParams.OBJECT.copy(voxelMinM = vox, voxelMaxM = vox * 4, depthMaxM = 3f), center, size)
        val tex = try { val (tx, l) = shapeAndPaint(b.mesh, imgs, hiScale, hi, hi, if (System.getProperty("s3d.card") == "0") null else { lg -> progress("貼り紙・板を探しています", 0, 1); ScanCard.search(imgs.size, mid, center, size, b.mesh.positions.filterIndexed { i, _ -> i % 3 == 1 }.min(), lg) }, mid, b, seen) { lap(it) }
            log.append(l); log.append(tx.log); lap("texture"); tx } catch (e: Exception) { log.append("texture failed ${e.javaClass.simpleName}: ${e.message}\n"); null }
        return Result(t, b.mesh, log.toString(), 1f, tex)
    }

    /** 部品から作った面 m に写真を貼るだけ（v0.107.0、ScanLathe）。深度は使わないので一致は 1 とする */
    fun paint(m: Mesh, patches: List<ScanBake.Patch>, clear: Mesh?, imgs: List<ScanImg>, center: FloatArray, size: Float, hiScale: Float, hi: (Int) -> ScanImg?, threads: Int, progress: (String, Int, Int) -> Unit): Result {
        progress("写真を貼る", 0, 1)
        // 頂点の色は点群用。写真を貼る方が主なので、メモリが足りなければ半分の写真で
        try { ScanPaint.recolor(m, imgs, threads) } catch (e: Throwable) { if (generateSequence(e) { it.cause }.none { it is OutOfMemoryError }) throw e; System.gc(); ScanPaint.recolor(m, imgs.filterIndexed { i, _ -> i % 3 == 0 }, 1) }
        val vox = max(0.0015f, size / 160); val t = Tsdf(ScanParams.OBJECT.copy(voxelMinM = vox, voxelMaxM = vox * 4, depthMaxM = 3f), center, size)
        val l = StringBuilder(); val tx = try { if (patches.isEmpty()) ScanTexture.run(m, imgs, hiScale, hi) else ScanBake.run(patches, imgs, hiScale, hi, threads) } catch (e: Exception) { l.append("texture failed ${e.javaClass.simpleName}: ${e.message}\n"); null }
        tx?.clear = clear
        return Result(t, m, l.toString() + (tx?.log ?: ""), 1f, tx)
    }

    /** 減らした面 s から：平面に合わせる → 直方体なら置き換える → 凹凸 → 写真を貼る。戻り値は結果と記録（手元の FinishTool と共有） */
    internal fun shapeAndPaint(s: Mesh, imgs: List<ScanImg>, hiScale: Float, texHi: ((Int) -> ScanImg?)?, texPaint: ((Int) -> ScanImg?)?, findCards: ((StringBuilder) -> List<ScanCard.Card>)? = null, midHi: ((Int) -> ScanImg?)? = null, fixed: ScanBox.Fit? = null, given: List<ScanRound.Seen>? = null, cyls: List<ScanCylinder.Cyl> = emptyList(), lathe: ScanLathe.Result? = null, sure: FloatArray = FloatArray(0), /** まわりの物の面（隠れの判定だけ） */ others: Mesh? = null, lap: (String) -> Unit): Pair<ScanTexture.Result, String> {
        val log = StringBuilder()
        // v0.85.0：平らな所を平面に合わせ、平面ごとに 1 枚の写真で貼る
        val sp = if (fixed != null || System.getProperty("s3d.planes") == "0") null else ScanPlanes.run(s, sure)
        sp?.let { log.append(it.log) }
        // v0.102.0：直方体とみなせるなら、軸と寸法から作り直す
        // v0.113.0：写真の輪郭（960 幅）は、直方体の寸法・部品の検出で同じ物を使い回す（旧：面ごとに読み直していた）
        val mid = midHi ?: texHi; val seenMap = java.util.concurrent.ConcurrentHashMap<Int, ScanRound.Seen>()
        given?.forEachIndexed { k, v -> seenMap[k] = v }
        fun seen(k: Int): ScanRound.Seen? = seenMap[k] ?: try { mid?.invoke(k)?.let { im -> val w = min(im.w, ScanLathe.WIDTH); val s1 = w.toDouble() / im.w; val c = im.k.centerOffset
            ScanRound.Seen(ScanLathe.view(im.rgb, im.w, im.h, w), ScanLathe.Cam(DoubleArray(12) { if (it < 9) im.pose.r[it].toDouble() else im.pose.t[it - 9].toDouble() }, im.k.fx * s1, im.k.fy * s1, (im.k.cx - c + 0.5) * s1 - 0.5, (im.k.cy - c + 0.5) * s1 - 0.5)).also { seenMap[k] = it } } } catch (e: OutOfMemoryError) { null }
        val bx = fixed ?: if (sp == null || lathe != null || System.getProperty("s3d.box") == "0") null else (if (mid == null) ScanBox.fit(sp.mesh, sp.plane, sp.planes, s) else if (!ScanBox.maybe(sp.mesh, sp.plane, sp.planes)) null else ScanBox.fit(sp.mesh, sp.plane, sp.planes, s, imgs.indices.let { java.util.stream.IntStream.range(0, imgs.size).parallel().forEach { k -> seen(k) }; it.mapNotNull { k -> seenMap[k] } })).also { log.append(ScanBox.lastLog) }
        val mesh = bx?.mesh ?: sp?.mesh ?: s; val plane = bx?.plane ?: sp?.plane; val planes = bx?.planes ?: sp?.planes
        // v0.86.0：大きな平面の凹凸を写真の平面掃引で測り、平面の三角形を凹凸のある所だけ細かくして法線の向きに動かす
        var front: ScanFront.Out? = null
        val rp = if (plane == null || planes == null || texHi == null || System.getProperty("s3d.relief") == "0") null else try {
            val maps = ScanRelief.measure(mesh, plane, planes, s, imgs.map { it.pose }, bx != null) { k -> mid!!(k) }
            log.append(ScanRelief.lastLog)
            // v0.109.0：箱の面の部品（ユニット・ホーン・奥まった板）は式で決まる形にする。見つかった面は凹凸の地図で動かさない
            if (bx != null && System.getProperty("s3d.front") != "0") try { front = ScanFront.run(mesh, plane, planes, maps, imgs.map { it.pose }, { k -> seen(k) }, 4, log); lap("front ${front?.handled}") } catch (e: OutOfMemoryError) { log.append("front failed: out of memory\n") }
            val rest = maps.filter { it.plane !in (front?.handled ?: emptySet()) }
            if (rest.isEmpty()) null else ScanRelief.displace(front?.mesh ?: mesh, front?.plane ?: plane, rest, if (bx != null) 0.8f else ScanRelief.TOL_MM).also { log.append(ScanRelief.lastLog); lap("relief") }
        } catch (e: OutOfMemoryError) { log.append("relief failed: out of memory\n"); null }
        // v0.108.0：薄い板（貼り紙・札）は形に残らないので、四隅から作って足す
        val cards = try { findCards?.invoke(log) ?: emptyList() } catch (e: OutOfMemoryError) { log.append("cards failed: out of memory\n"); emptyList() }; if (findCards != null) lap("cards ${cards.size}")
        seenMap.clear(); var m0 = rp?.first ?: front?.mesh ?: mesh; var p0 = rp?.second ?: front?.plane ?: plane
        if (bx == null && cyls.isNotEmpty()) ScanCylinder.put(m0, p0, cyls, log).let { m0 = it.first; p0 = it.second }
        // v0.112.0：網のすき間から見える奥を、別の面に分ける（箱の各面）
        val veil = if ((texPaint ?: texHi) == null || bx == null || planes == null || System.getProperty("s3d.veil") == "0") null else try { ScanVeil.run(m0, p0, ScanVeil.frames(m0, planes).let { fr -> val rm = front?.rims ?: emptyList()
            // v0.114.0：網は面の上の部品（輪）に張ってあるので、輪が見つかっていればその面だけを調べる（ほかの面は毎回「証拠なし」で 8 割の時間を使っていた）
            fr.filter { f -> rm.isEmpty() || rm.any { r -> (0..2).sumOf { r[3 + it] * f.n[it] } > 0.97 } } }, imgs.map { it.pose }, { k -> (texPaint ?: texHi)!!(k) }, 4, log, front?.rims ?: emptyList()).also { lap("veil ${it?.layers?.size ?: 0}") } } catch (e: OutOfMemoryError) { log.append("veil failed: out of memory\n"); null }
        veil?.let { m0 = it.mesh; p0 = it.plane }
        val (fm, fp) = if (cards.isEmpty()) Pair(m0, p0) else ScanCard.attach(m0, p0, cards, log)
        val ph = texPaint ?: texHi; val signs = if (cards.isEmpty() || ph == null) emptyList() else try { ScanSign.compose(cards, fm, imgs, (imgs[0].w * hiScale + 0.5f).toInt(), ph, 4, log).also { lap("signs ${it.size}") } } catch (e: OutOfMemoryError) { log.append("signs failed: out of memory\n"); emptyList() }
        // v0.113.0：式で決まる曲面（ホーン）は、三角形ごとに 1 枚の写真を選ぶと継ぎはぎになるので、正面寄りの写真を重ねて貼る
        val baked = front?.bake?.takeIf { it.isNotEmpty() && ph != null }?.let { b -> try { ScanPaint.bakeParts(b.map { it.second }, imgs, hiScale, ph!!).let { b.map { x -> x.first }.toSet() to it }.also { lap("bake parts ${b.size}") } } catch (e: OutOfMemoryError) { log.append("bake failed: out of memory\n"); null } }
        // v0.120.0：回転体は、式の形のまま写真を重ねて貼った絵を継ぎ足す
        val round = lathe?.patches?.takeIf { it.isNotEmpty() && ph != null }?.let { ps -> try { ScanPaint.layer(ScanBake.run(ps, imgs, hiScale, ph!!, 4)).also { lap("lathe ${ps.size}") } } catch (e: OutOfMemoryError) { log.append("lathe bake failed: out of memory\n"); null } }
        return ScanTexture.run(fm, imgs + signs.map { it.lo }, hiScale, ph?.let { p -> { k -> if (k < imgs.size) p(k) else signs[k - imgs.size].hi() } }, fp, if (cards.isEmpty()) Int.MAX_VALUE else m0.triangleCount, signs, baked?.first ?: emptySet(), others).let { r -> veil?.layers?.let { r.plus(it) } ?: r }.let { r -> baked?.let { r.plus(listOf(it.second)) } ?: r }.let { r -> round?.let { r.plus(listOf(it)) } ?: r }.also { r -> if (veil == null) front?.clear?.let { r.clear = it; r.clearTint = floatArrayOf(0.09f, 0.09f, 0.1f, 0.35f) } } to log.toString()
    }
}
