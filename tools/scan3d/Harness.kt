package com.myfilmcamera.scan3d

import java.io.File
import javax.imageio.ImageIO
import kotlin.math.min

fun nums(s: String) = Regex("-?[0-9.]+(?:[eE]-?[0-9]+)?").findAll(s).map { it.value.toFloat() }.toList()

fun readPx(f: File, half: Boolean): Triple<IntArray, Int, Int> {
    val b = ImageIO.read(f); val w = b.width; val h = b.height
    val px = b.getRGB(0, 0, w, h, null, 0, w)
    if (!half) return Triple(px, w, h)
    val w2 = w / 2; val h2 = h / 2; val o = IntArray(w2 * h2)
    for (y in 0 until h2) for (x in 0 until w2) {
        var r = 0; var g = 0; var bb = 0
        for (dy in 0..1) for (dx in 0..1) { val c = px[(2 * y + dy) * w + 2 * x + dx]; r += (c shr 16) and 255; g += (c shr 8) and 255; bb += c and 255 }
        o[y * w2 + x] = (0xff shl 24) or ((r / 4) shl 16) or ((g / 4) shl 8) or (bb / 4)
    }
    return Triple(o, w2, h2)
}

val RW = System.getProperty("s3d.width")?.toIntOrNull() ?: 720

fun main(args: Array<String>) {
    val dir = File(args[0]); val out = File(args[1]); val useFloor = args.getOrNull(2) != "nofloor"
    val js = File(dir, "scan.json").readText()
    val box = nums(Regex("\"box\":\\s*\\{[^}]*\\}").find(js)!!.value)
    var center = floatArrayOf(box[0], box[1], box[2]); var size = box[3]
    val ckS = nums(Regex("\"colorIntrinsics\":\\s*\\{[^}]*\\}").find(js)!!.value)
    val ck = Intrinsics(ckS[0], ckS[1], ckS[2], ckS[3], ckS[4].toInt(), ckS[5].toInt(), ckS[6])
    val ph = Regex("\\{\"file\":\\s*\"([^\"]+)\"[^}]*?\"R\":\\s*\\[([^\\]]*)\\],\\s*\"t\":\\s*\\[([^\\]]*)\\][^}]*?\"segment\":\\s*(\\d+)\\}").findAll(js).map {
        Triple(it.groupValues[1], Pose(nums(it.groupValues[2]).toFloatArray(), nums(it.groupValues[3]).toFloatArray()), it.groupValues[4].toInt())
    }.toList()
    // v0.78.0：実機と同じく全区切りの写真を使う（-Ds3d.seg=big で旧方式：一番大きな区切りだけ）。区切りが複数なら上限 90
    val segN = ph.map { it.third }.distinct().size
    val bigSeg = ph.groupingBy { it.third }.eachCount().maxByOrNull { it.value }?.key ?: 0
    val keepIdx = if (System.getProperty("s3d.seg") == "big") ph.indices.filter { ph[it].third == bigSeg } else ph.indices.toList()
    val all = keepIdx.map { ph[it] }
    val N = System.getProperty("s3d.max")?.toIntOrNull() ?: if (segN > 1 && System.getProperty("s3d.seg") != "big") 90 else ScanEngineConst.MAX
    val blurs = Regex("\"blurPx\":\\s*([-0-9.eE]+)").findAll(js.substring(js.indexOf("\"photos\""))).map { it.groupValues[1].toFloat() }.toList().let { b -> keepIdx.map { b.getOrElse(it) { 0f } } }
    val cov = ScanGuide.Coverage(center)
    val recs = if (args.getOrNull(4) != "balanced") (if (all.size <= N) all else List(N) { all[Math.round(it * (all.size - 1).toDouble() / (N - 1)).toInt()] })
        else ScanGuide.selectBalanced(IntArray(all.size) { cov.cell(all[it].second.t) }, FloatArray(all.size) { blurs.getOrElse(it) { 0f } }, N).map { all[it] }
    val threads = System.getProperty("s3d.threads")?.toIntOrNull() ?: 2
    val t0 = System.nanoTime()
    val feats = recs.map { val (px, w, h) = readPx(File(dir, it.first), false); ScanMatch.extract(px, w, h) }
    val rot0 = recs.map { it.second.r }; val pos0 = recs.map { it.second.t }
    val sc = ScanMatch.WORK_WIDTH.toDouble() / ck.width
    val k0 = doubleArrayOf(ck.fx * sc, ck.fy * sc, (ck.cx - ck.centerOffset + 0.5) * sc - 0.5, (ck.cy - ck.centerOffset + 0.5) * sc - 0.5)
    val zr = recs.map { ScanMatch.zRange(it.second.r, it.second.t, center, size * 1.3f) }
    val pairs = ScanMatch.match(feats, ScanBA.selectPairs(rot0), rot0, pos0, k0, zr, threads) { _, _ -> }
    val tFree = System.nanoTime()
    val free = if (args.getOrNull(6) == "nofree") emptyList() else ScanMatch.matchFree(feats, ScanBA.selectPairs(rot0), threads)
    System.err.println("free match %.1f s pairs %d".format((System.nanoTime() - tFree) / 1e9, free.size))
    // v0.78.2：実機と同じく、照合の後は組になった点の記述子だけ残す（-Ds3d.keepdes=all で全部残す）
    val ba0 = ScanBA.run(feats.map { it.kp }, pairs + free, rot0, pos0, k0)
    if (System.getProperty("s3d.joint") == "0") print(ba0.log); System.err.println("BA done %.0f s".format((System.nanoTime() - t0) / 1e9))
    // v0.80.0：同時の調整（全部の組の照合＋LM）。-Ds3d.joint=0 で旧方式
    val ba = if (System.getProperty("s3d.joint") == "0") ba0 else ScanJointBA.run(feats, ba0, threads, free).also { print(it.log); System.err.println("joint BA done %.0f s".format((System.nanoTime() - t0) / 1e9)) }
    if (System.getProperty("s3d.keepdes") != "all") ScanMatch.keepMatched(feats, pairs + free + (if (ba !== ba0) ScanJointBA.lastPairs else emptyList())) { true }
    File(out, "ba.bin").outputStream().use { o -> val bb = java.nio.ByteBuffer.allocate(ba.xyz.size * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN); ba.xyz.forEach { bb.putFloat(it) }; o.write(bb.array()) }
    // v0.77.1：評価用に、写真ごとの 3D 点つき特徴点（写真の番号, u, v［作業の幅］, x, y, z）
    File(out, "obs.txt").printWriter().use { w -> ba.obs3d.forEachIndexed { i, a -> var j = 0
        while (j < a.size) { val f = a[j].toInt(); w.println("$i ${feats[i].kp[f * 2]} ${feats[i].kp[f * 2 + 1]} ${a[j + 1]} ${a[j + 2]} ${a[j + 3]}"); j += 4 } } }
    File(out, "intr.txt").writeText("${ba.fx} ${ba.fy} ${ba.cx} ${ba.cy} ${ba.k1} ${ba.k2} ${ScanMatch.WORK_WIDTH}\n")
    File(out, "poses.txt").printWriter().use { w -> recs.indices.forEach { i -> w.println(recs[i].first + " " + ba.rot[i].joinToString(" ") + " " + ba.pos[i].joinToString(" ")) }
        w.println("K ${ba.fx} ${ba.fy} ${ba.cx} ${ba.cy} ${ba.k1} ${ba.k2}") }
    var floorY = 0f
    if (useFloor) {
        val fl = ScanFloor.estimate(ba.xyz, center, size, 0f)
        print(fl?.log ?: "floor not found\n")
        if (fl != null) { floorY = fl.y; val (c2, s2) = ScanFloor.grownBox(center, size, floorY, 0.006f); center = c2; size = s2; println("box center ${c2.toList()} size $s2") }
    }
    System.getProperty("s3d.dump")?.let { dd -> File(dd).mkdirs(); ScanSil.dumpHook = { k, im, a, b, m -> if (k % 6 == 0) {
        val bi = java.awt.image.BufferedImage(im.w, im.h, java.awt.image.BufferedImage.TYPE_INT_RGB)
        for (i in 0 until im.w * im.h) { val c = im.rgb[i]; val r0 = (c shr 16) and 255; val g0 = (c shr 8) and 255; val b0 = c and 255
            val r = if (m != null && m[i].toInt() == 1) 255 else r0; val g = if (a[i].toInt() == 1) 255 else g0; val bb = if (b[i].toInt() == 1) 255 else b0
            bi.setRGB(i % im.w, i / im.w, ((r * 3 + r0) / 4 shl 16) or ((g * 3 + g0) / 4 shl 8) or ((bb * 3 + b0) / 4)) }
        javax.imageio.ImageIO.write(bi, "png", File(dd, "m%03d%s.png".format(k, if (m == null) "_x" else ""))) } } }
    val shape = if (System.getProperty("s3d.prior") == "0") null else ScanPrior.fit(ba.xyz, center, size, floorY)
    if (shape != null) { print(shape.log); val (c3, s3) = shape.grow(center, size); center = c3; size = s3; println("box center ${c3.toList()} size $s3") }
    if (args.getOrNull(3) == "baonly") return
    // v0.77.0：-Ds3d.still=transfer（実機 v0.76.8 と同じ：ARCore の差で姿勢を移す）| fix（ScanStillFix で直す）| 無し（プレビューだけ）
    val stillMode = System.getProperty("s3d.still") ?: ""
    val stillMap = HashMap<Int, kotlin.Pair<String, Pose>>()
    File(dir, "stills.json").takeIf { stillMode.isNotEmpty() && it.exists() }?.readText()?.let { sj ->
        Regex("\\{\"file\":\\s*\"([^\"]+)\",\\s*\"photo\":\\s*(\\d+)[^}]*?\"R\":\\s*\\[([^\\]]*)\\],\\s*\"t\":\\s*\\[([^\\]]*)\\]").findAll(sj).forEach {
            stillMap[it.groupValues[2].toInt()] = it.groupValues[1] to Pose(nums(it.groupValues[3]).toFloatArray(), nums(it.groupValues[4]).toFloatArray()) }
    }
    fun photoNo(i: Int) = Regex("(\\d+)\\.jpg").find(recs[i].first)!!.groupValues[1].toInt()
    val fixes = ArrayList<ScanStillFix.Fix>()
    val kBa = doubleArrayOf(ba.fx, ba.fy, ba.cx, ba.cy, ba.k1, ba.k2)
    // 写真ごと：使う画像のファイル、姿勢、色の表
    val src = recs.indices.map { i ->
        val st = stillMap[photoNo(i)]; val baP = Pose(ba.rot[i], ba.pos[i])
        when {
            st == null -> Triple(recs[i].first, baP, null as Array<IntArray>?)
            stillMode == "transfer" -> Triple(st.first, ScanStill.transfer(baP, recs[i].second, st.second), null)
            else -> {
                val (pp, pw, ph) = readPx(File(dir, recs[i].first), false)
                val (sp, sw, sh) = readPx(File(dir, st.first), true)
                val f = ScanStillFix.fix(feats[i], ba.obs3d[i], pp, pw, ph, sp, sw, sh, kBa, listOf(baP, ScanStill.transfer(baP, recs[i].second, st.second)), i.toLong())
                fixes += f
                if (f.pose != null) Triple(st.first, f.pose, f.lut) else Triple(recs[i].first, baP, null)
            }
        }
    }
    if (fixes.isNotEmpty()) print(ScanStillFix.log(fixes))
    File(out, "srcposes.txt").printWriter().use { w -> src.forEach { w.println(it.first + " " + it.second.r.joinToString(" ") + " " + it.second.t.joinToString(" ")) } }
    if (System.getProperty("s3d.stopafterstill") != null) return
    fun load(i: Int, half: Boolean): Triple<IntArray, Int, Int> {
        val big = src[i].first.startsWith("stills")
        val r = readPx(File(dir, src[i].first), if (big) true else half)
        val r2 = if (big && half) { val (p, w, h) = r; val w2 = w / 2; val h2 = h / 2; Triple(IntArray(w2 * h2) { val y = it / w2; val x = it % w2; p[2 * y * w + 2 * x] }, w2, h2) } else r
        src[i].third?.let { ScanStillFix.applyLut(r2.first, it) }
        return r2
    }
    val cols = ArrayList<FloatArray>()
    val imgs0 = recs.indices.map { i ->
        val (pp, pw, ph) = readPx(File(dir, recs[i].first), true)
        cols += ScanPhoto.sample(pp, pw, ph, feats[i].kp, ScanMatch.WORK_WIDTH)
        // v0.77.1：形はプレビュー（-Ds3d.shape=still で静止画）
        val shapeStill = System.getProperty("s3d.shape") == "still"
        val (px, w, h) = if (shapeStill) load(i, true) else Triple(pp, pw, ph)
        val s2 = w.toDouble() / ScanMatch.WORK_WIDTH
        ScanRefine.undistortImg(px, w, h, ba.fx * s2, ba.fy * s2, (ba.cx + 0.5) * s2 - 0.5, (ba.cy + 0.5) * s2 - 0.5,
            ba.k1, ba.k2, RW, Math.round(RW.toFloat() * h / w), if (shapeStill) src[i].second else Pose(ba.rot[i], ba.pos[i]))
    }
    val gains = ScanPhoto.gains(imgs0.size, pairs, cols); print(ScanPhoto.log(gains))
    val imgs = if (args.getOrNull(5) == "nogain") imgs0 else imgs0.indices.map { ScanPhoto.apply(imgs0[it], gains, it) }
    val hiW = if (args.getOrNull(7) == "lowtex") 0 else 1920
    val hi: ((Int) -> ScanRefine.Img?)? = if (hiW == 0) null else { i ->
        val (px, w, h) = load(i, false)
        val s2 = w.toDouble() / ScanMatch.WORK_WIDTH
        val im = ScanRefine.undistortImg(px, w, h, ba.fx * s2, ba.fy * s2, (ba.cx + 0.5) * s2 - 0.5, (ba.cy + 0.5) * s2 - 0.5,
            ba.k1, ba.k2, w, h, src[i].second)
        if (args.getOrNull(5) == "nogain") im else ScanPhoto.apply(im, gains, i)
    }
    val ctrl = if (System.getProperty("s3d.krig") == "0") emptyList() else ScanKrig.controlPoints(ba.obs3d, ba.pos, ba.fx)
    val r = ScanRefine.run(imgs, center, size, floorY, ScanRefine.Options(prior = shape, threads = minOf(threads, 4), capPoints = ScanCap.baPoints(ba.obs3d, ba.pos)), hiW / RW.toFloat(), hi, ctrl)
    print(r.log)
    File(out, "used.txt").writeText(src.joinToString("\n") { it.first } + "\n")
    File(out, "model.glb").outputStream().use { ScanExport.writeGlb(r.mesh, floatArrayOf(0f, 0f, 0f), it) }
    File(out, "model.ply").outputStream().use { ScanExport.writePly(r.mesh, floatArrayOf(0f, 0f, 0f), it) }
    r.textured?.let { tx -> File(out, "textured.glb").outputStream().use { ScanExport.writeTexturedGlb(tx, floatArrayOf(0f, 0f, 0f), it) }; File(out, "atlas.png").writeBytes(tx.png()) }
    System.err.println("total %.0f s".format((System.nanoTime() - t0) / 1e9))
}
object ScanEngineConst { const val MAX = 90 }
