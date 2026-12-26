package com.myfilmcamera.scan3d

import java.io.File
import javax.imageio.ImageIO

fun nums(s: String) = Regex("-?[0-9.]+(?:[eE]-?[0-9]+)?").findAll(s).map { it.value.toFloat() }.toList()

fun readPx(f: File, half: Boolean): Triple<IntArray, Int, Int> {
    val b = ImageIO.read(f); val w = b.width; val h = b.height
    val px = b.getRGB(0, 0, w, h, null, 0, w)
    return if (half) halve(px, w, h) else Triple(px, w, h)
}

/**
 * 実機の zip（Scan_<日時>/：scan.json、photos/、stills.json、stills/）から、実機と同じ ScanFinish.run を流す。
 *   java -Xmx5g [-Ds3d.width=576] -cp ... com.myfilmcamera.scan3d.HarnessKt <Scan_dir> <out_dir>
 * 幅は実機の diag の segments 行の width に合わせる（既定はヒープから決める＝JVM では 720）。
 * 出力：model.glb（減らす前の面、世界の座標）、textured.glb・atlas.png、ba.bin・obs.txt・intr.txt・poses.txt・srcposes.txt・used.txt
 */
fun main(args: Array<String>) {
    val dir = File(args[0]); val out = File(args[1]); out.mkdirs()
    val js = File(dir, "scan.json").readText()
    val box = nums(Regex("\"box\":\\s*\\{[^}]*\\}").find(js)!!.value)
    val ckS = nums(Regex("\"colorIntrinsics\":\\s*\\{[^}]*\\}").find(js)!!.value)
    val ck = Intrinsics(ckS[0], ckS[1], ckS[2], ckS[3], ckS[4].toInt(), ckS[5].toInt(), ckS[6])
    // v0.87.1：ピント位置（photos の focusD・stills の focusDiopter）とレンズの焦点距離（shutter の lensMm）
    val focusOf = Regex("\\{\"file\":\\s*\"([^\"]+)\"[^}]*?\"focusD\":\\s*(-?[0-9.]+)").findAll(js).associate { it.groupValues[1] to it.groupValues[2].toFloat() }
    val lensM = (Regex("lensMm ([0-9.]+)").find(js + (File(dir, "diag.txt").takeIf { it.exists() }?.readText() ?: ""))?.groupValues?.get(1)?.toFloat() ?: 0f) / 1000f
    val ph = Regex("\\{\"file\":\\s*\"([^\"]+)\"[^}]*?\"R\":\\s*\\[([^\\]]*)\\],\\s*\"t\":\\s*\\[([^\\]]*)\\][^}]*?\"segment\":\\s*(\\d+)\\}").findAll(js).map {
        Triple(it.groupValues[1], Pose(nums(it.groupValues[2]).toFloatArray(), nums(it.groupValues[3]).toFloatArray()), it.groupValues[4].toInt())
    }.toList().let { all -> System.getProperty("s3d.until")?.toInt()?.let { u -> all.filter { Regex("(\\d+)\\.jpg").find(it.first)!!.groupValues[1].toInt() <= u } } ?: all }
    // 静止画（stills.json の photo＝写真の番号）
    val stillMap = HashMap<Int, kotlin.Pair<String, Pose>>()
    val stillFocus = HashMap<Int, Float>()
    File(dir, "stills.json").takeIf { it.exists() && System.getProperty("s3d.still") != "0" }?.readText()?.let { sj ->
        Regex("\\{\"file\":\\s*\"([^\"]+)\",\\s*\"photo\":\\s*(\\d+)[^}]*?\"R\":\\s*\\[([^\\]]*)\\],\\s*\"t\":\\s*\\[([^\\]]*)\\]").findAll(sj).forEach {
            if (File(dir, it.groupValues[1]).exists()) stillMap[it.groupValues[2].toInt()] =it.groupValues[1] to Pose(nums(it.groupValues[3]).toFloatArray(), nums(it.groupValues[4]).toFloatArray()) }
        Regex("\\{\"file\":\\s*\"[^\"]+\",\\s*\"photo\":\\s*(\\d+)[^}]*?\"focusDiopter\":\\s*(-?[0-9.]+)").findAll(sj).forEach { stillFocus[it.groupValues[1].toInt()] = it.groupValues[2].toFloat() }
    }
    fun photoNo(f: String) = Regex("(\\d+)\\.jpg").find(f)!!.groupValues[1].toInt()
    val stillOf = ph.map { stillMap[photoNo(it.first)] }
    val photos = ph.indices.map { ScanFinish.Photo(ph[it].second, ph[it].third, stillOf[it]?.second, focusOf[ph[it].first] ?: -1f,
        if (stillOf[it] != null) stillFocus[photoNo(ph[it].first)] ?: -1f else -1f) }
    fun read(f: File, sample: Int): Triple<IntArray, Int, Int> {
        // Android の inSampleSize と同じく 2 のべき乗に丸める
        var s = 1; while (s * 2 <= sample) s *= 2
        var r = readPx(f, false)
        while (s > 1) { val (p, w, h) = r; r = halve(p, w, h); s /= 2 }
        return r
    }
    val stillW = HashMap<Int, Int>()
    // 板の検出（charuco_check.py --export=board.txt：1 行に「写真 幅 番号 u v 番号 u v …」）。-Ds3d.boardsplit=1 で偶数の写真だけ使う（奇数で検査）
    System.getProperty("s3d.sq")?.let { ScanBoard.squareM = it.toDouble() }
    System.getProperty("s3d.boardw")?.let { ScanBoard.weight = it.toDouble() }
    val boardOf = HashMap<String, ScanBoard.Obs>()
    System.getProperty("s3d.boardtxt")?.let { bf -> File(bf).forEachLine { l -> val p = l.trim().split(Regex("\\s+")); if (p.size < 5) return@forEachLine
        val m = (p.size - 2) / 3
        if (System.getProperty("s3d.boardsplit") == "1" && photoNo(p[0]) % 2 == 1) return@forEachLine
        boardOf[p[0]] = ScanBoard.Obs(IntArray(m) { p[2 + it * 3].toInt() }, FloatArray(m * 2) { p[3 + (it / 2) * 3 + it % 2].toFloat() }, p[1].toInt()) } }
    val source = object : ScanFinish.Source {
        override fun board(i: Int) = boardOf[ph[i].first]
        override fun preview(i: Int, sample: Int) = read(File(dir, ph[i].first), sample)
        override fun still(i: Int, sample: Int) = stillOf[i]?.let { read(File(dir, it.first), sample) }
        override fun stillWidth(i: Int) = stillOf[i]?.let { st -> stillW.getOrPut(i) { javax.imageio.ImageIO.createImageInputStream(File(dir, st.first)).use { s ->
            val rd = javax.imageio.ImageIO.getImageReaders(s).next(); rd.input = s; rd.getWidth(0) } } } ?: 0
    }
    System.getProperty("s3d.dump")?.let { dd -> File(dd).mkdirs(); ScanSil.dumpHook = { k, im, a, b, m -> if (k % 6 == 0) {
        val bi = java.awt.image.BufferedImage(im.w, im.h, java.awt.image.BufferedImage.TYPE_INT_RGB)
        for (i in 0 until im.w * im.h) { val c = im.rgb[i]; val r0 = (c shr 16) and 255; val g0 = (c shr 8) and 255; val b0 = c and 255
            val r = if (m != null && m[i].toInt() == 1) 255 else r0; val g = if (a[i].toInt() == 1) 255 else g0; val bb = if (b[i].toInt() == 1) 255 else b0
            bi.setRGB(i % im.w, i / im.w, ((r * 3 + r0) / 4 shl 16) or ((g * 3 + g0) / 4 shl 8) or ((bb * 3 + b0) / 4)) }
        ImageIO.write(bi, "png", File(dd, "m%03d%s.png".format(k, if (m == null) "_x" else ""))) } } }
    val threads = System.getProperty("s3d.threads")?.toIntOrNull() ?: 2
    val t0 = System.nanoTime()
    val o = try { ScanFinish.run(ScanFinish.Input(photos, source, ck, floatArrayOf(box[0], box[1], box[2]), (System.getProperty("s3d.tapped")?.toFloat() ?: box[3]), 0f, threads,
        System.getProperty("s3d.width")?.toIntOrNull(), useStill = stillMap.isNotEmpty(), lensFocalM = lensM))
    } catch (b: ScanFinish.BaOnly) {  // -Ds3d.baonly=1：同時の調整までで止め、姿勢だけ書く（撮影中に裏で回す試験用）
        File(out, "poses.txt").printWriter().use { w -> b.used.forEachIndexed { i, k -> w.println(ph[k].first + " " + b.ba.rot[i].joinToString(" ") + " " + b.ba.pos[i].joinToString(" ")) }
            w.println("K ${b.ba.fx} ${b.ba.fy} ${b.ba.cx} ${b.ba.cy} ${b.ba.k1} ${b.ba.k2}") }
        val ba = b.ba; File(out, "ba.bin").outputStream().use { w -> val bb = java.nio.ByteBuffer.allocate(ba.xyz.size * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN); ba.xyz.forEach { bb.putFloat(it) }; w.write(bb.array()) }
        File(out, "obs.txt").printWriter().use { w -> ba.obs3d.forEachIndexed { i, c -> var j = 0; while (j < c.size) { w.println("$i 0 0 ${c[j + 1]} ${c[j + 2]} ${c[j + 3]}"); j += 4 } } }
        File(out, "intr.txt").writeText("${ba.fx} ${ba.fy}"); File(out, "floor.txt").writeText("${ScanFloor.estimate(ba.xyz, floatArrayOf(box[0], box[1], box[2]), box[3], 0f)?.y ?: 0f}")
        print(b.ba.log.lines().filter { it.startsWith("joint") }.joinToString("\n", postfix = "\n"))
        println(b.info); println("baonly imgs ${b.used.size}/${ph.size} ${"%.1f".format((System.nanoTime() - t0) / 1e9)} s"); return
    }
    print(o.log)
    val ba = o.ba
    File(out, "ba.bin").outputStream().use { w -> val bb = java.nio.ByteBuffer.allocate(ba.xyz.size * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN); ba.xyz.forEach { bb.putFloat(it) }; w.write(bb.array()) }
    // 評価用（eval_mm.py）：写真ごとの 3D 点つき特徴点（写真の番号, u, v［作業の幅］, x, y, z）
    File(out, "obs.txt").printWriter().use { w -> ba.obs3d.forEachIndexed { i, a -> var j = 0
        while (j < a.size) { val f = a[j].toInt(); w.println("$i ${o.kp[i][f * 2]} ${o.kp[i][f * 2 + 1]} ${a[j + 1]} ${a[j + 2]} ${a[j + 3]}"); j += 4 } } }
    File(out, "intr.txt").writeText("${ba.fx} ${ba.fy} ${ba.cx} ${ba.cy} ${ba.k1} ${ba.k2} ${ScanMatch.WORK_WIDTH}\n")
    File(out, "poses.txt").printWriter().use { w -> o.used.forEachIndexed { i, k -> w.println(ph[k].first + " " + ba.rot[i].joinToString(" ") + " " + ba.pos[i].joinToString(" ")) }
        w.println("K ${ba.fx} ${ba.fy} ${ba.cx} ${ba.cy} ${ba.k1} ${ba.k2}") }
    File(out, "srcposes.txt").printWriter().use { w -> o.used.forEachIndexed { i, k ->
        w.println((if (o.texStill[i]) stillOf[k]!!.first else ph[k].first) + " " + o.texPoses[i].r.joinToString(" ") + " " + o.texPoses[i].t.joinToString(" ")) } }
    File(out, "used.txt").writeText(o.used.joinToString("\n") { ph[it].first } + "\n")
    File(out, "floor.txt").writeText("${o.floorY}\n")
    val r = o.result
    File(out, "model.glb").outputStream().use { ScanExport.writeGlb(r.mesh, floatArrayOf(0f, 0f, 0f), it) }
    r.textured?.let { tx -> File(out, "textured.glb").outputStream().use { ScanExport.writeTexturedGlb(tx, floatArrayOf(0f, 0f, 0f), it) }; File(out, "atlas.png").writeBytes(tx.png()) }
    System.err.println("total %.0f s".format((System.nanoTime() - t0) / 1e9))
}

fun halve(px: IntArray, w: Int, h: Int): Triple<IntArray, Int, Int> {
    val w2 = w / 2; val h2 = h / 2; val o = IntArray(w2 * h2)
    for (y in 0 until h2) for (x in 0 until w2) {
        var r = 0; var g = 0; var bb = 0
        for (dy in 0..1) for (dx in 0..1) { val c = px[(2 * y + dy) * w + 2 * x + dx]; r += (c shr 16) and 255; g += (c shr 8) and 255; bb += c and 255 }
        o[y * w2 + x] = (0xff shl 24) or ((r / 4) shl 16) or ((g / 4) shl 8) or (bb / 4)
    }
    return Triple(o, w2, h2)
}
