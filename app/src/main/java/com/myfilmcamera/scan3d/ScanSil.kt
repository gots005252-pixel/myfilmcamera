package com.myfilmcamera.scan3d

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt
import kotlin.math.min

/**
 * 静止画の輪郭で形を削る（v0.64.0）。
 * 1) 今の中身（ボクセル）を各写真に描いて、物のおおよその形（初めの手がかり）を作る
 * 2) 深度で確かめた面を描いた所（穴を閉じて縮めた所）を物、手がかりを広げた外を背景として色の分布を取り、
 *    その間の帯を色で物か背景かに分ける（物の側に寄せる：誤って背景にすると削りすぎるため）
 * 3) 物が全部写った写真（輪郭が写真の縁に触れない）だけで、輪郭の外に写るボクセルを削る。2 枚以上で外なら削る
 * 模様のない黒い面でも、背景との境目ははっきり写るので形が決まる。写真のない向きは削れない。
 * 作業環境での検証（74 枚中 60 枚で作り、残り 14 枚と比べる）で、輪郭のずれが平均 10.6 px → 4.9 px（よく撮れた向きで 1〜2 px）
 */
object ScanSil {
    const val ERODE = 4        // 物とみなす奥（手がかりを縮める画素数、横 720）
    const val DILATE = 12      // 背景とみなす外（手がかりを広げる画素数）
    const val FG_PRIOR = 0.5f // 物とみなす確からしさの下限（0.35・0.5・0.65 を比べ、0.35 は床の影まで物になった。偏らない 0.5）
    const val VOTES = 2        // 輪郭の外に写った写真がこの枚数以上なら削る
    const val MIN_FULL = 6     // 物が全部写った写真がこれより少なければ使わない

    @Volatile var lastLog = ""

    /** 中身（solid、x 速い順）を写真に描いた物の形（0/1） */
    fun project(solid: BooleanArray, nx: Int, ny: Int, nz: Int, lo: IntArray, voxel: Float, im: ScanImg): ByteArray {
        val m = ByteArray(im.w * im.h); val c = FloatArray(3)
        val r = max(1, Math.round(voxel * im.k.fx / 0.4f / 2f)) // ボクセルの見かけの半径（0.4 m 先として）
        // v0.126.0：表から 2 升より深い中身は、手前の升の下に隠れて印を変えないので写さない
        val sy = nx; val sz = nx * ny
        for (z in 0 until nz) for (y in 0 until ny) for (x in 0 until nx) {
            val i = (z * ny + y) * nx + x; if (!solid[i]) continue
            if (x > 1 && y > 1 && z > 1 && x < nx - 2 && y < ny - 2 && z < nz - 2 && solid[i - 1] && solid[i + 1] && solid[i - 2] && solid[i + 2] && solid[i - sy] && solid[i + sy] && solid[i - 2 * sy] && solid[i + 2 * sy] && solid[i - sz] && solid[i + sz] && solid[i - 2 * sz] && solid[i + 2 * sz]) continue
            im.pose.toCam((x + lo[0]) * voxel, (y + lo[1]) * voxel, (z + lo[2]) * voxel, c)
            if (c[2] <= 0.05f) continue
            val u = Math.round(im.k.fx * c[0] / c[2] + im.k.cx - im.k.centerOffset); val v = Math.round(im.k.fy * c[1] / c[2] + im.k.cy - im.k.centerOffset)
            for (dy in -r..r) for (dx in -r..r) {
                val xx = u + dx; val yy = v + dy
                if (xx >= 0 && yy >= 0 && xx < im.w && yy < im.h) m[yy * im.w + xx] = 1
            }
        }
        return m
    }

    /** 正方形で広げる（d > 0）・縮める（d < 0）。行と列に分けて O(画素) */
    fun morph(m: ByteArray, w: Int, h: Int, d: Int): ByteArray {
        if (d == 0) return m.copyOf()
        val grow = d > 0; val r = kotlin.math.abs(d)
        val target: Byte = if (grow) 1 else 0
        val tmp = ByteArray(m.size); val out = ByteArray(m.size)
        for (y in 0 until h) {
            var last = -1_000_000
            val row = y * w
            // 左から右、右から左で「近くに target があるか」
            val near = BooleanArray(w)
            for (x in 0 until w) { if (m[row + x] == target) last = x; if (x - last <= r) near[x] = true }
            last = 1_000_000
            for (x in w - 1 downTo 0) { if (m[row + x] == target) last = x; if (last - x <= r) near[x] = true }
            for (x in 0 until w) tmp[row + x] = if (near[x]) target else (1 - target).toByte()
        }
        for (x in 0 until w) {
            var last = -1_000_000
            val near = BooleanArray(h)
            for (y in 0 until h) { if (tmp[y * w + x] == target) last = y; if (y - last <= r) near[y] = true }
            last = 1_000_000
            for (y in h - 1 downTo 0) { if (tmp[y * w + x] == target) last = y; if (last - y <= r) near[y] = true }
            for (y in 0 until h) out[y * w + x] = if (near[y]) target else (1 - target).toByte()
        }
        return out
    }

    /** 写真から物を切り抜く（0/1）。init は手がかり */
    fun segment(im: ScanImg, init: ByteArray, seen: ByteArray): ByteArray {
        val w = im.w; val h = im.h
        // 物の奥：確かめた面を描いて穴を閉じ、少し縮めたもの（今の中身の余分な所を含めない）
        val core = morph(morph(morph(seen, w, h, 6), w, h, -6 - ERODE), w, h, 0).also { for (i in it.indices) if (init[i].toInt() == 0) it[i] = 0 }
        val outer = morph(init, w, h, DILATE)
        val hf = FloatArray(4096); val hb = FloatArray(4096); var nf = 0; var nb = 0
        fun bin(c: Int) = (((c shr 20) and 15) shl 8) or (((c shr 12) and 15) shl 4) or ((c shr 4) and 15)
        for (i in 0 until w * h) {
            if (core[i].toInt() == 1) { hf[bin(im.rgb[i])]++; nf++ } else if (outer[i].toInt() == 0) { hb[bin(im.rgb[i])]++; nb++ }
        }
        val out = ByteArray(w * h)
        if (nf < 50 || nb < 50) { System.arraycopy(init, 0, out, 0, out.size); return out }
        // 近い色の箱にもならす（3×3×3 の平均）
        fun smooth(a: FloatArray): FloatArray {
            val o = FloatArray(4096)
            for (r in 0 until 16) for (g in 0 until 16) for (b in 0 until 16) {
                var s = 0f
                for (dr in -1..1) for (dg in -1..1) for (db in -1..1) {
                    val rr = r + dr; val gg = g + dg; val bb = b + db
                    if (rr in 0..15 && gg in 0..15 && bb in 0..15) s += a[(rr shl 8) or (gg shl 4) or bb]
                }
                o[(r shl 8) or (g shl 4) or b] = s
            }
            return o
        }
        val sf = smooth(hf); val sb = smooth(hb)
        val pf = FloatArray(4096) { val a = (sf[it] + 0.1f) / nf; val b = (sb[it] + 0.1f) / nb; a / (a + b) }
        val lab = ByteArray(w * h)
        for (i in 0 until w * h) lab[i] = when {
            core[i].toInt() == 1 -> 1
            outer[i].toInt() == 0 -> 0
            else -> if (pf[bin(im.rgb[i])] >= FG_PRIOR) 1 else 0
        }
        // 5×5 の多数決でならし、物の奥とつながる塊だけ残し、穴を埋める
        val sm = ByteArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var s = 0; var n = 0
            for (dy in -2..2) for (dx in -2..2) { val xx = x + dx; val yy = y + dy; if (xx in 0 until w && yy in 0 until h) { s += lab[yy * w + xx]; n++ } }
            sm[y * w + x] = if (s * 2 > n) 1 else 0
        }
        for (i in 0 until w * h) if (core[i].toInt() == 1) sm[i] = 1
        val keep = flood(sm, w, h, core, 1)
        // 穴埋め：縁からつながる背景だけを背景に
        val bgSeed = ByteArray(w * h)
        for (x in 0 until w) { bgSeed[x] = 1; bgSeed[(h - 1) * w + x] = 1 }
        for (y in 0 until h) { bgSeed[y * w] = 1; bgSeed[y * w + w - 1] = 1 }
        val inv = ByteArray(w * h) { (1 - keep[it]).toByte() }
        val bgReach = flood(inv, w, h, bgSeed, 1)
        for (i in 0 until w * h) out[i] = if (bgReach[i].toInt() == 1) 0 else 1
        return out
    }

    /** a の value の画素のうち、seed（1）からつながるものだけ 1 */
    private fun flood(a: ByteArray, w: Int, h: Int, seed: ByteArray, value: Int): ByteArray {
        val out = ByteArray(w * h); val q = IntArray(w * h); var tail = 0
        for (i in 0 until w * h) if (seed[i].toInt() == 1 && a[i].toInt() == value) { out[i] = 1; q[tail++] = i }
        var head = 0
        while (head < tail) {
            val i = q[head++]; val x = i % w; val y = i / w
            fun visit(j: Int) { if (out[j].toInt() == 0 && a[j].toInt() == value) { out[j] = 1; q[tail++] = j } }
            if (x > 0) visit(i - 1); if (x < w - 1) visit(i + 1); if (y > 0) visit(i - w); if (y < h - 1) visit(i + w)
        }
        return out
    }

    /**
     * 輪郭による削り出し。solid（今の中身）を手がかりに切り抜き、物が全部写った写真で削る。
     * 戻り値：残すボクセル（solid の内側だけ）。使える写真が MIN_FULL 枚未満なら null（使わない）
     */
    fun carve(solid: BooleanArray, seen: BooleanArray, nx: Int, ny: Int, nz: Int, lo: IntArray, voxel: Float, imgs: List<ScanImg>, threads: Int): BooleanArray? {
        val pool = java.util.concurrent.Executors.newFixedThreadPool(max(1, threads))
        val masks = try {
            imgs.map { im -> pool.submit<ByteArray?> {
                val init = project(solid, nx, ny, nz, lo, voxel, im)
                if (init.count { it.toInt() == 1 } < 300) return@submit null
                // 物が写真の縁に触れていれば（全部は写っていない）使わない
                var border = 0
                for (x in 0 until im.w) { border += init[x] + init[(im.h - 1) * im.w + x] }
                for (y in 0 until im.h) { border += init[y * im.w] + init[y * im.w + im.w - 1] }
                if (border > 0) return@submit null
                morph(segment(im, init, project(seen, nx, ny, nz, lo, voxel, im)), im.w, im.h, 2) // 2 画素の余裕
            } }.map { it.get() }
        } finally { pool.shutdown() }
        val full = imgs.indices.filter { masks[it] != null }
        if (full.size < MIN_FULL) { lastLog = "silhouette: full views ${full.size} < $MIN_FULL, not used"; lastVotes = null; return null }
        // 格子のすべてのボクセルについて、輪郭の外に写った写真の数（確かめた面の飛び出しも消すため）
        val votes = ByteArray(solid.size); val c = FloatArray(3)
        for (k in full) {
            val im = imgs[k]; val m = masks[k]!!
            for (z in 0 until nz) for (y in 0 until ny) for (x in 0 until nx) {
                val id = (z * ny + y) * nx + x
                im.pose.toCam((x + lo[0]) * voxel, (y + lo[1]) * voxel, (z + lo[2]) * voxel, c)
                if (c[2] <= 0.05f) continue
                val u = Math.round(im.k.fx * c[0] / c[2] + im.k.cx - im.k.centerOffset); val v = Math.round(im.k.fy * c[1] / c[2] + im.k.cy - im.k.centerOffset)
                if (u < 0 || v < 0 || u >= im.w || v >= im.h) continue
                if (m[v * im.w + u].toInt() == 0 && votes[id] < 100) votes[id]++
            }
        }
        lastVotes = votes
        val keep = BooleanArray(solid.size) { solid[it] && votes[it] < VOTES }
        lastLog = "silhouette: full views ${full.size} solid ${solid.count { it }} kept ${keep.count { it }} outside ${votes.count { it >= VOTES }}"
        return keep
    }

    /** 最後の削り出しの、ボクセルごとの「輪郭の外に写った写真の数」（mergeCarve が確かめた面の飛び出しを消すのに使う） */
    @Volatile var lastVotes: ByteArray? = null

    // ------------------------------------------------------------ v0.66.0：輪郭の交わり（visual hull）を形の土台にする

    /**
     * 誤った切り抜きを外す（v0.68.0：黒い荷物の隣で物が欠けた）。まず削る条件を強めた（欠けの出ない）交わりを作り、
     * それを写真に描いた形の HULL_MIN_COVER 未満しか覆わない切り抜きを外して作り直す
     */
    const val HULL_MIN_COVER = 0.8f
    const val HULL_MAX_GAP = 90.0; const val HULL_MAX_ODD = 0.25
    /** 向き [°] を 1 周に並べたときの、いちばん広い空き */
    fun widestGap(az: List<Double>): Double { if (az.isEmpty()) return 360.0; val a = az.sorted(); return a.indices.maxOf { if (it + 1 < a.size) a[it + 1] - a[it] else a[0] + 360 - a[it] } }
    /**
     * v0.131.0：切り抜きどうしが合っていれば、どの切り抜きも交わりを写した形とほぼ重なる。はみ出しが SPILL_OK を超えたら、手がかりが物の一部しか覆わず、
     * 残りを背景と決めた写真が交わりを縮めている（無地でなめらかな物）。写った写真の RECUT_IN より多くが物とした升を「物かもしれない範囲」に足し、切り直す
     */
    const val SPILL_OK = 0.10f; const val RECUT = 4; const val RECUT_IN = 0.4f
    const val ROBUST_VOTES = 3
    const val ROBUST_FRAC = 0.15f
    const val GROW_TRIES = 6 // 確かな背景の帯を広げ直す最大の回数（1＝広げない）
    const val GROW_TOUCH_MIN = 8     // 帯に接してよい画素数
    const val GROW_TOUCH_FRAC = 0.5f // 〃 物の面積の平方根に対する割合
    @Volatile var dumpHook: ((Int, ScanImg, ByteArray, ByteArray, ByteArray?) -> Unit)? = null
    const val HULL_FG_FRAC = 0.1f // 確かな物・背景の幅＝手がかりの面積の平方根 × これ（6〜30 px、横 720）

    /** GrabCut で物を切り抜く（0/1）。init は手がかり（物のおおよその形）。手がかりが写真の縁に触れていれば null */
    fun cutMask(im: ScanImg, init: ByteArray, prior: ByteArray = init): ByteArray? {
        val w = im.w; val h = im.h
        val area = init.count { it.toInt() == 1 }
        if (area < 300) return null
        for (x in 0 until w) if (init[x].toInt() == 1 || init[(h - 1) * w + x].toInt() == 1) return null
        for (y in 0 until h) if (init[y * w].toInt() == 1 || init[y * w + w - 1].toInt() == 1) return null
        val d = (kotlin.math.sqrt(area.toFloat()) * HULL_FG_FRAC).toInt().coerceIn(6, 30)
        // v0.76.0：確かな物は手がかり（深度）の芯だけ。物かもしれない範囲は床まで伸ばした prior（黒い面は深度が出ず、手がかりの下が欠ける）
        val core = morph(init, w, h, -d)
        // v0.79.0：確かな背景の帯を、切り抜きが帯に当たらなくなるまで広げる。
        // 手がかり（深度）が物の 1 面しか覆わないと、帯が物の残りを「確かな背景」に決めてしまい、輪郭の交わりが薄い板になっていた
        // （実機 201958：黒いスピーカーで深度が 1 面だけ、模型が奥行 57 mm／実寸 114.5 mm）
        var grow = d; var tri: ByteArray; var tries = 0
        while (true) {
            val outer = morph(prior, w, h, grow)
            tri = ByteArray(w * h) { when { core[it].toInt() == 1 -> ScanCut.FGD; init[it].toInt() == 1 || prior[it].toInt() == 1 -> ScanCut.PR_FGD; outer[it].toInt() == 1 -> ScanCut.PR_BGD; else -> ScanCut.BGD }.toByte() }
            if (!ScanCut.run(im.rgb, w, h, tri)) return null
            tries++
            if (tries >= GROW_TRIES) break
            // 物になった画素が確かな背景に接する数（接していれば、帯が切り抜きを止めている）
            var touch = 0; var fgN = 0
            for (y in 1 until h - 1) for (x in 1 until w - 1) {
                val i = y * w + x; val t = tri[i].toInt()
                if (t != ScanCut.FGD && t != ScanCut.PR_FGD) continue
                fgN++
                if (tri[i - 1].toInt() == ScanCut.BGD || tri[i + 1].toInt() == ScanCut.BGD || tri[i - w].toInt() == ScanCut.BGD || tri[i + w].toInt() == ScanCut.BGD) touch++
            }
            if (touch <= max(GROW_TOUCH_MIN, (Math.sqrt(fgN.toDouble()) * GROW_TOUCH_FRAC).toInt())) break
            grow += max(d, w / 16)
        }
        val fg = ByteArray(w * h) { val t = tri[it].toInt(); if (t == ScanCut.FGD || t == ScanCut.PR_FGD) 1 else 0 }
        // 一番大きな塊だけ残し、縁からつながらない背景（穴）を埋める
        val keep = largest(fg, w, h)
        val bgSeed = ByteArray(w * h)
        for (x in 0 until w) { bgSeed[x] = 1; bgSeed[(h - 1) * w + x] = 1 }
        for (y in 0 until h) { bgSeed[y * w] = 1; bgSeed[y * w + w - 1] = 1 }
        val inv = ByteArray(w * h) { (1 - keep[it]).toByte() }
        val bgReach = flood(inv, w, h, bgSeed, 1)
        val res = ByteArray(w * h) { if (bgReach[it].toInt() == 1) 0 else 1 }
        // 広げた切り抜きが写真の縁に届いたら、物が全部は写っていない（輪郭に使わない）
        if (grow > d && touchesBorder(res, w, h)) return null
        return res
    }

    private fun largest(a: ByteArray, w: Int, h: Int): ByteArray {
        val lab = IntArray(w * h); var nl = 0; var best = 0; var bestN = 0; val q = IntArray(w * h)
        for (s in 0 until w * h) {
            if (a[s].toInt() != 1 || lab[s] != 0) continue
            nl++; var head = 0; var tail = 0; q[tail++] = s; lab[s] = nl
            while (head < tail) {
                val i = q[head++]; val x = i % w; val y = i / w
                fun v(j: Int) { if (a[j].toInt() == 1 && lab[j] == 0) { lab[j] = nl; q[tail++] = j } }
                if (x > 0) v(i - 1); if (x < w - 1) v(i + 1); if (y > 0) v(i - w); if (y < h - 1) v(i + w)
            }
            if (tail > bestN) { bestN = tail; best = nl }
        }
        return ByteArray(w * h) { if (lab[it] == best && best > 0) 1 else 0 }
    }

    /**
     * 輪郭の交わり：格子のボクセルのうち、物が全部写った写真の MIN_FULL 枚以上に写り、輪郭の外に写ったのが VOTES 枚未満のもの。
     * yMin より下（床）は含めない。使える写真が MIN_FULL 枚未満なら null
     */
    fun hull(init: BooleanArray, nx: Int, ny: Int, nz: Int, lo: IntArray, voxel: Float, imgs: List<ScanImg>, yMin: Int, threads: Int, extra: BooleanArray? = null): BooleanArray? {
        val pool = java.util.concurrent.Executors.newFixedThreadPool(max(1, threads))
        val prior = columnFill(init, nx, ny, nz, max(0, yMin)).also { pr -> extra?.let { e -> for (i in pr.indices) if (e[i]) pr[i] = true } }
        fun cut() = imgs.map { im -> pool.submit<ByteArray?> { cutMask(im, project(init, nx, ny, nz, lo, voxel, im), project(prior, nx, ny, nz, lo, voxel, im)) } }.map { it.get() }
        try {
        var masks = cut()
        // 手元の検証用（Harness が設定）：写真ごとの手がかり・範囲・切り抜き
        dumpHook?.let { hk -> for (k in imgs.indices) hk(k, imgs[k], project(init, nx, ny, nz, lo, voxel, imgs[k]), project(prior, nx, ny, nz, lo, voxel, imgs[k]), masks[k]) }
        var full = imgs.indices.filter { masks[it] != null }
        if (full.size < MIN_FULL) { lastLog = "hull: full views ${full.size} < $MIN_FULL, not used"; return null }
        fun votes(use: List<Int>): Pair<ByteArray, ByteArray> {
        val out = ByteArray(nx * ny * nz); val inImg = ByteArray(nx * ny * nz)
        java.util.stream.IntStream.range(0, nz).parallel().forEach { z -> val c = FloatArray(3); for (k in use) {   // v0.126.0：奥行きの段ごとに並列（書き込む所が重ならない）
            val im = imgs[k]; val m = masks[k]!!
            for (y in max(0, yMin) until ny) for (x in 0 until nx) {
                val id = (z * ny + y) * nx + x
                im.pose.toCam((x + lo[0]) * voxel, (y + lo[1]) * voxel, (z + lo[2]) * voxel, c)
                if (c[2] <= 0.05f) continue
                val u = Math.round(im.k.fx * c[0] / c[2] + im.k.cx - im.k.centerOffset); val v = Math.round(im.k.fy * c[1] / c[2] + im.k.cy - im.k.centerOffset)
                if (u < 0 || v < 0 || u >= im.w || v >= im.h) continue
                if (inImg[id] < 100) inImg[id]++
                if (m[v * im.w + u].toInt() == 0) out[id]++
            }
        } }
        return out to inImg
        }
        // 1) 強めた条件の交わり 2) それと合わない切り抜きを外す 3) 残りで作り直す
        fun core(v: Pair<ByteArray, ByteArray>) = BooleanArray(v.first.size) { (it / nx) % ny >= yMin && v.second[it] >= MIN_FULL && (v.first[it] < ROBUST_VOTES || v.first[it] < ROBUST_FRAC * v.second[it]) }
        /** 切り抜きのうち、交わりを写した形からはみ出す割合（写真の中央値）。切り抜きどうしが合っていれば小さい */
        fun spill(b: BooleanArray): Float = full.map { k -> val pr = project(b, nx, ny, nz, lo, voxel, imgs[k]); val m = masks[k]!!; var a = 0; var o = 0; for (i in m.indices) if (m[i].toInt() == 1) { a++; if (pr[i].toInt() == 0) o++ }; if (a == 0) 1f else o.toFloat() / a }.sorted().let { it[it.size / 2] }
        var v1 = votes(full); var robust = core(v1); var sp = spill(robust); var again = "spill %.3f".format(sp)
        for (r in 0 until RECUT) {
            if (sp <= SPILL_OK) break
            for (i in prior.indices) if ((i / nx) % ny >= yMin && v1.second[i] >= MIN_FULL && v1.first[i] < (1 - RECUT_IN) * v1.second[i]) prior[i] = true
            val m0 = masks; val f0 = full; val v0 = v1; val r0 = robust
            masks = cut(); full = imgs.indices.filter { masks[it] != null }; if (full.size < MIN_FULL) { masks = m0; full = f0; break }
            v1 = votes(full); robust = core(v1); val s1 = spill(robust); again += " -> %.3f".format(s1)
            if (s1 >= sp) { masks = m0; full = f0; v1 = v0; robust = r0; break }
            sp = s1
        }
        dumpHook?.let { hk -> if ("->" in again) for (k in imgs.indices) hk(k, imgs[k], project(init, nx, ny, nz, lo, voxel, imgs[k]), project(prior, nx, ny, nz, lo, voxel, imgs[k]), masks[k]) }
        val (o1, i1) = v1
        val good = full.filter { k ->
            val pr = project(robust, nx, ny, nz, lo, voxel, imgs[k]); val m = masks[k]!!
            var a = 0; var both = 0
            for (i in pr.indices) if (pr[i].toInt() == 1) { a++; if (m[i].toInt() == 1) both++ }
            a == 0 || both >= HULL_MIN_COVER * a
        }
        // v0.117.0：四方から囲めていない・互いに食い違う輪郭は使わない（水飲み場：7 枚・空き 115°・12 枚中 5 枚が食い違い → 実測の 2.7 倍に膨れた。ふつうの記録は 46〜70 枚・食い違い 0）
        run { val c = DoubleArray(2); var m = 0; for (i in robust.indices) if (robust[i]) { c[0] += (i % nx + lo[0]).toDouble(); c[1] += (i / (nx * ny) + lo[2]).toDouble(); m++ }
            val gap = if (m == 0) 360.0 else widestGap(good.map { k -> Math.toDegrees(Math.atan2(imgs[k].pose.t[0] - c[0] / m * voxel, imgs[k].pose.t[2] - c[1] / m * voxel)) })
            if (gap > HULL_MAX_GAP || full.size - good.size > HULL_MAX_ODD * full.size) { lastLog = "hull: full views ${full.size} good ${good.size} gap %.0f deg, not used".format(gap); return null } }
        if (good.size < MIN_FULL) { lastLog = "hull: good views ${good.size} < $MIN_FULL, not used"; return null }
        val (out, inImg) = if (good.size == full.size) o1 to i1 else votes(good)
        val keep = BooleanArray(out.size) { (it / nx) % ny >= yMin && out[it] < VOTES && inImg[it] >= MIN_FULL }
        lastLog = "hull: full views ${full.size} rejected ${full.size - good.size} init ${init.count { it }} kept ${keep.count { it }} $again"
        lastMasks = masks; lastGood = good
        return keep
        } finally { pool.shutdown() }
    }

    /**
     * v0.131.0：削り過ぎを戻す。輪郭は上限だが、切り抜きの内側の画素には必ず物があるので下限にもなる。
     * 場を before から f に削った升のうち、削ると RESTORE_VOTES 枚以上の写真で切り抜きの内側（縁 RESTORE_EDGE 画素を除く）が空になる升を before に戻す。戻した数を返す
     */
    fun restore(before: FloatArray, f: FloatArray, nn: IntArray, lo: IntArray, voxel: Float, imgs: List<ScanImg>): Int {
        val masks = lastMasks ?: return 0; val good = lastGood ?: return 0; val nx = nn[0]; val ny = nn[1]
        val cut = f.indices.filter { before[it] > 0f && f[it] <= 0f }.toIntArray(); if (cut.isEmpty() || masks.size != imgs.size) return 0
        val solid = BooleanArray(f.size) { f[it] > 0f }; val votes = java.util.concurrent.atomic.AtomicIntegerArray(cut.size)
        good.parallelStream().forEach { k -> val im = imgs[k]; val pr = project(solid, nx, ny, nn[2], lo, voxel, im); val m = morph(masks[k]!!, im.w, im.h, -RESTORE_EDGE); val c = FloatArray(3)
            for ((j, id) in cut.withIndex()) { im.pose.toCam((id % nx + lo[0]) * voxel, (id / nx % ny + lo[1]) * voxel, (id / (nx * ny) + lo[2]) * voxel, c); if (c[2] <= 0.05f) continue
                val u = Math.round(im.k.fx * c[0] / c[2] + im.k.cx - im.k.centerOffset); val v = Math.round(im.k.fy * c[1] / c[2] + im.k.cy - im.k.centerOffset)
                if (u in 0 until im.w && v in 0 until im.h && m[v * im.w + u].toInt() == 1 && pr[v * im.w + u].toInt() == 0) votes.incrementAndGet(j) } }
        // つながった塊ごとに決める：食い違う升が RESTORE_SHARE を超えれば、削った根拠（測った点）が誤りなので塊ごと戻す。少なければその升だけ
        val at = java.util.HashMap<Int, Int>(cut.size * 2); for ((j, id) in cut.withIndex()) at[id] = j
        val done = BooleanArray(cut.size); val q = IntArray(cut.size); var n = 0; val step = intArrayOf(1, -1, nx, -nx, nx * ny, -nx * ny)
        for (s in cut.indices) { if (done[s]) continue; var head = 0; var tail = 0; q[tail++] = s; done[s] = true; var bad = 0
            while (head < tail) { val j = q[head++]; if (votes[j] >= RESTORE_VOTES) bad++; for (d in step) at[cut[j] + d]?.let { if (!done[it]) { done[it] = true; q[tail++] = it } } }
            if (bad == 0) continue; val all = bad > RESTORE_SHARE * tail
            for (i in 0 until tail) if (all || votes[q[i]] >= RESTORE_VOTES) { f[cut[q[i]]] = before[cut[q[i]]]; n++ } }
        return n
    }
    const val RESTORE_VOTES = 3; const val RESTORE_EDGE = 3; const val RESTORE_SHARE = 0.1f

    @Volatile var lastMasks: List<ByteArray?>? = null
    @Volatile var lastGood: List<Int>? = null
    /** v0.77.2：field で、写真の輪郭が通る（|距離| < RIM_MM）写真の枚数をボクセルごとに数えたもの。縁（輪郭が決める場所）の目印 */
    @Volatile var lastRim: ByteArray? = null
    @Volatile var lastRimGrid: IntArray? = null // nx, ny, nz, lo0, lo1, lo2
    @Volatile var lastRimVoxel = 0f
    const val RIM_MM = 1.0f

    /** v0.77.1：連続値の交わりで、輪郭からの符号つき距離を何枚分そろえて平均するか（一番小さい 1 枚は外す） */
    const val FIELD_K = 5
    const val FIELD_SKIP = 1

    /** 1 次元の距離の 2 乗の変換（Felzenszwalb）。f：0 か大きな値 */
    private fun edt1(f: FloatArray, n: Int, d: FloatArray, v: IntArray, z: FloatArray) {
        var k = 0; v[0] = 0; z[0] = -1e20f; z[1] = 1e20f
        for (q in 1 until n) {
            var s: Float
            while (true) { s = ((f[q] + q * q) - (f[v[k]] + v[k] * v[k])) / (2f * q - 2f * v[k]); if (s <= z[k] && k > 0) k-- else break }
            if (s <= z[k]) { v[0] = q; z[0] = -1e20f; z[1] = 1e20f; k = 0; continue }
            k++; v[k] = q; z[k] = s; z[k + 1] = 1e20f
        }
        k = 0
        for (q in 0 until n) { while (z[k + 1] < q) k++; d[q] = (q - v[k]) * (q - v[k]) + f[v[k]] }
    }

    /** 値が on の画素から一番近い on でない画素までの距離（ユークリッド） */
    private fun edt(m: ByteArray, w: Int, h: Int, on: Int): FloatArray {
        val big = 1e10f; val n = max(w, h)
        val g = FloatArray(w * h) { if (m[it].toInt() == on) big else 0f }
        val f = FloatArray(n); val d = FloatArray(n); val v = IntArray(n); val z = FloatArray(n + 1)
        for (x in 0 until w) { for (y in 0 until h) f[y] = g[y * w + x]; edt1(f, h, d, v, z); for (y in 0 until h) g[y * w + x] = d[y] }
        for (y in 0 until h) { for (x in 0 until w) f[x] = g[y * w + x]; edt1(f, w, d, v, z); for (x in 0 until w) g[y * w + x] = sqrt(d[x]) }
        return g
    }

    /** 物の内が +、外が −、境目が 0 の距離（画素）。画素の中心から境目まで ±0.5 */
    fun signedDist(m: ByteArray, w: Int, h: Int): FloatArray {
        val din = edt(m, w, h, 1); val dout = edt(m, w, h, 0)
        return FloatArray(w * h) { if (m[it].toInt() == 1) din[it] - 0.5f else -(dout[it] - 0.5f) }
    }

    /**
     * v0.77.1：連続値の輪郭の交わり（hull の後に呼ぶ）。ボクセルごとに、写真ごとの輪郭からの符号つき距離を mm にし（d·Z/f）、
     * 小さい順に並べて、一番小さい 1 枚（切り抜きの誤りかもしれない）を除いた次の FIELD_K 枚の平均を値にする。
     * 最小値（＝交わりそのもの）は写真ごとの雑音で必ず小さく偏る（極値の偏り。実機 203446 で −1.6 mm）ので、接する写真の平均でならす。
     * 床の面も 1 枚の輪郭とみなし min(値, 床からの高さ) とする。+ が物の中。写真が MIN_FULL 枚未満のボクセルは −10。
     */
    fun field(hull0: BooleanArray, nx: Int, ny: Int, nz: Int, lo: IntArray, voxel: Float, imgs: List<ScanImg>, floorY: Float, threads: Int): FloatArray? {
        val masks = lastMasks ?: return null; val good = lastGood ?: return null
        val out = FloatArray(nx * ny * nz); val rim = ByteArray(nx * ny * nz)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(max(1, threads))
        try {
            // 切り抜きを、1 回目の交わりを手がかりにやり直す（深度の手がかりは黒い物で小さく、確かな背景の帯が物の縁を削っていた。
            // 実機 203446：検証写真の輪郭が −1.7 mm 細い）
            val sds = good.map { k -> pool.submit<FloatArray> {
                val pr = project(hull0, nx, ny, nz, lo, voxel, imgs[k])
                val m2 = cutMask(imgs[k], pr, pr) ?: masks[k]!!
                signedDist(m2, imgs[k].w, imgs[k].h)
            } }.map { it.get() }
            (0 until nz).map { z -> pool.submit {
                val c = FloatArray(3); val nb = FIELD_SKIP + FIELD_K; val best = FloatArray(nb)
                for (y in 0 until ny) for (x in 0 until nx) {
                    var cnt = 0; var rc = 0; best.fill(Float.MAX_VALUE)
                    val wx = (x + lo[0]) * voxel; val wy = (y + lo[1]) * voxel; val wz = (z + lo[2]) * voxel
                    for ((g, k) in good.withIndex()) {
                        val im = imgs[k]
                        im.pose.toCam(wx, wy, wz, c)
                        if (c[2] <= 0.05f) continue
                        val u = im.k.fx * c[0] / c[2] + im.k.cx - im.k.centerOffset; val v = im.k.fy * c[1] / c[2] + im.k.cy - im.k.centerOffset
                        if (u < 0f || v < 0f || u > im.w - 1.001f || v > im.h - 1.001f) continue
                        val x0 = u.toInt(); val y0 = v.toInt(); val ax = u - x0; val ay = v - y0; val sd = sds[g]; val w = im.w
                        val s = (sd[y0 * w + x0] * (1 - ax) + sd[y0 * w + x0 + 1] * ax) * (1 - ay) + (sd[(y0 + 1) * w + x0] * (1 - ax) + sd[(y0 + 1) * w + x0 + 1] * ax) * ay
                        val mm = s * c[2] / im.k.fx * 1000f
                        cnt++; if (abs(mm) < RIM_MM) rc++
                        if (mm < best[nb - 1]) { var i = nb - 1; while (i > 0 && best[i - 1] > mm) { best[i] = best[i - 1]; i-- }; best[i] = mm }
                    }
                    var r = if (cnt >= MIN_FULL) { var a = 0f; for (i in FIELD_SKIP until nb) a += best[i]; a / FIELD_K } else -10f
                    r = minOf(r, (wy - floorY) * 1000f)
                    out[(z * ny + y) * nx + x] = r; rim[(z * ny + y) * nx + x] = min(rc, 127).toByte()
                }
            } }.forEach { it.get() }
        } finally { pool.shutdown() }
        lastRim = rim; lastRimGrid = intArrayOf(nx, ny, nz, lo[0], lo[1], lo[2]); lastRimVoxel = voxel
        lastLog += "\nfield views ${good.size} k $FIELD_K skip $FIELD_SKIP"
        return out
    }

    const val PRIOR_GROW = 2 // 床まで伸ばす足跡を横に広げるボクセル数

    /**
     * 床に置いた物の「物かもしれない」範囲：手がかりの足跡（真上から見た形を PRIOR_GROW だけ広げる）の各列を、
     * 床（yMin）からその列（と近く）の一番高い手がかりまで埋める。深度の出ない黒い面の下側を補う
     */
    fun columnFill(init: BooleanArray, nx: Int, ny: Int, nz: Int, yMin: Int): BooleanArray {
        val top = IntArray(nx * nz) { -1 }
        for (z in 0 until nz) for (y in 0 until ny) for (x in 0 until nx) if (init[(z * ny + y) * nx + x] && y > top[z * nx + x]) top[z * nx + x] = y
        val g = IntArray(nx * nz) { -1 }
        for (z in 0 until nz) for (x in 0 until nx) {
            var t = -1
            for (dz in -PRIOR_GROW..PRIOR_GROW) for (dx in -PRIOR_GROW..PRIOR_GROW) {
                val xx = x + dx; val zz = z + dz
                if (xx in 0 until nx && zz in 0 until nz) t = max(t, top[zz * nx + xx])
            }
            g[z * nx + x] = t
        }
        val out = BooleanArray(init.size)
        for (z in 0 until nz) for (x in 0 until nx) { val t = g[z * nx + x]; for (y in max(0, yMin)..t) out[(z * ny + y) * nx + x] = true }
        for (i in init.indices) if (init[i]) out[i] = true
        return out
    }

    private fun touchesBorder(m: ByteArray, w: Int, h: Int): Boolean {
        for (x in 0 until w) if (m[x].toInt() == 1 || m[(h - 1) * w + x].toInt() == 1) return true
        for (y in 0 until h) if (m[y * w].toInt() == 1 || m[y * w + w - 1].toInt() == 1) return true
        return false
    }
}
