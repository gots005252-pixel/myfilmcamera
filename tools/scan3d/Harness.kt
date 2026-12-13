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
    // 実機と同じく、一番大きな区切りの写真だけ
    val bigSeg = ph.groupingBy { it.third }.eachCount().maxByOrNull { it.value }?.key ?: 0
    val keepIdx = ph.indices.filter { ph[it].third == bigSeg }
    val all = keepIdx.map { ph[it] }
    val N = ScanEngineConst.MAX
    val blurs = Regex("\"blurPx\":\\s*([-0-9.eE]+)").findAll(js.substring(js.indexOf("\"photos\""))).map { it.groupValues[1].toFloat() }.toList().let { b -> keepIdx.map { b.getOrElse(it) { 0f } } }
    val cov = ScanGuide.Coverage(center)
    val recs = if (args.getOrNull(4) != "balanced") (if (all.size <= N) all else List(N) { all[Math.round(it * (all.size - 1).toDouble() / (N - 1)).toInt()] })
        else ScanGuide.selectBalanced(IntArray(all.size) { cov.cell(all[it].second.t) }, FloatArray(all.size) { blurs.getOrElse(it) { 0f } }, N).map { all[it] }
    val threads = 2
    val t0 = System.nanoTime()
    val feats = recs.map { val (px, w, h) = readPx(File(dir, it.first), false); ScanMatch.extract(px, w, h) }
    val rot0 = recs.map { it.second.r }; val pos0 = recs.map { it.second.t }
    val sc = ScanMatch.WORK_WIDTH.toDouble() / ck.width
    val k0 = doubleArrayOf(ck.fx * sc, ck.fy * sc, (ck.cx - ck.centerOffset + 0.5) * sc - 0.5, (ck.cy - ck.centerOffset + 0.5) * sc - 0.5)
    val zr = recs.map { ScanMatch.zRange(it.second.r, it.second.t, center, size) }
    val pairs = ScanMatch.match(feats, ScanBA.selectPairs(rot0), rot0, pos0, k0, zr, threads) { _, _ -> }
    val tFree = System.nanoTime()
    val free = if (args.getOrNull(6) == "nofree") emptyList() else ScanMatch.matchFree(feats, ScanBA.selectPairs(rot0), threads)
    System.err.println("free match %.1f s pairs %d".format((System.nanoTime() - tFree) / 1e9, free.size))
    val ba = ScanBA.run(feats.map { it.kp }, pairs + free, rot0, pos0, k0)
    print(ba.log); System.err.println("BA done %.0f s".format((System.nanoTime() - t0) / 1e9))
    File(out, "ba.bin").outputStream().use { o -> val bb = java.nio.ByteBuffer.allocate(ba.xyz.size * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN); ba.xyz.forEach { bb.putFloat(it) }; o.write(bb.array()) }
    File(out, "poses.txt").printWriter().use { w -> recs.indices.forEach { i -> w.println(recs[i].first + " " + ba.rot[i].joinToString(" ") + " " + ba.pos[i].joinToString(" ")) }
        w.println("K ${ba.fx} ${ba.fy} ${ba.cx} ${ba.cy} ${ba.k1} ${ba.k2}") }
    var floorY = 0f
    if (useFloor) {
        val fl = ScanFloor.estimate(ba.xyz, center, size, 0f)
        print(fl?.log ?: "floor not found\n")
        if (fl != null) { floorY = fl.y; val (c2, s2) = ScanFloor.grownBox(center, size, floorY, 0.006f); center = c2; size = s2; println("box center ${c2.toList()} size $s2") }
    }
    if (args.getOrNull(3) == "baonly") return
    val cols = ArrayList<FloatArray>()
    val imgs0 = recs.indices.map { i ->
        val (px, w, h) = readPx(File(dir, recs[i].first), true)
        val s2 = w.toDouble() / ScanMatch.WORK_WIDTH
        cols += ScanPhoto.sample(px, w, h, feats[i].kp, ScanMatch.WORK_WIDTH)
        ScanRefine.undistortImg(px, w, h, ba.fx * s2, ba.fy * s2, (ba.cx + 0.5) * s2 - 0.5, (ba.cy + 0.5) * s2 - 0.5,
            ba.k1, ba.k2, 720, Math.round(720f * h / w), Pose(ba.rot[i], ba.pos[i]))
    }
    val gains = ScanPhoto.gains(imgs0.size, pairs, cols); print(ScanPhoto.log(gains))
    val imgs = if (args.getOrNull(5) == "nogain") imgs0 else imgs0.indices.map { ScanPhoto.apply(imgs0[it], gains, it) }
    val hiW = if (args.getOrNull(7) == "lowtex") 0 else 1920
    val hi: ((Int) -> ScanRefine.Img?)? = if (hiW == 0) null else { i ->
        val (px, w, h) = readPx(File(dir, recs[i].first), false)
        val s2 = w.toDouble() / ScanMatch.WORK_WIDTH
        val im = ScanRefine.undistortImg(px, w, h, ba.fx * s2, ba.fy * s2, (ba.cx + 0.5) * s2 - 0.5, (ba.cy + 0.5) * s2 - 0.5,
            ba.k1, ba.k2, hiW, Math.round(hiW.toFloat() * h / w), Pose(ba.rot[i], ba.pos[i]))
        if (args.getOrNull(5) == "nogain") im else ScanPhoto.apply(im, gains, i)
    }
    val r = ScanRefine.run(imgs, center, size, floorY, ScanRefine.Options(threads = threads), hiW / 720f, hi)
    print(r.log)
    File(out, "model.glb").outputStream().use { ScanExport.writeGlb(r.mesh, floatArrayOf(0f, 0f, 0f), it) }
    File(out, "model.ply").outputStream().use { ScanExport.writePly(r.mesh, floatArrayOf(0f, 0f, 0f), it) }
    r.textured?.let { tx -> File(out, "textured.glb").outputStream().use { ScanExport.writeTexturedGlb(tx, floatArrayOf(0f, 0f, 0f), it) }; File(out, "atlas.png").writeBytes(tx.png()) }
    System.err.println("total %.0f s".format((System.nanoTime() - t0) / 1e9))
}
object ScanEngineConst { const val MAX = 60 }
