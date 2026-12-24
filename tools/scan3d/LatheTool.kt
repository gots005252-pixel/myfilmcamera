package com.myfilmcamera.scan3d
import java.io.File
/** ScanLathe だけを流す：<Scan_dir> <poses.txt（Harness -Ds3d.baonly=1 の出力）> <out.glb>。poses.txt の後に .lathe（置き直した姿勢）も書く */
fun main(a: Array<String>) {
    val js = File(a[0], "scan.json").readText(); val box = nums(Regex("\"box\":\\s*\\{[^}]*\\}").find(js)!!.value); val L = File(a[1]).readLines().map { it.split(" ") }
    val K = L.last().drop(1).map { it.toDouble() }; val ps = L.filter { it[0] != "K" }; val ba = ps.map { l -> Pose(FloatArray(9) { l[1 + it].toFloat() }, FloatArray(3) { l[10 + it].toFloat() }) }
    val ar = Regex("\\{\"file\":\\s*\"([^\"]+)\"[^}]*?\"R\":\\s*\\[([^\\]]*)\\],\\s*\"t\":\\s*\\[([^\\]]*)\\]").findAll(js).associate { it.groupValues[1] to Pose(nums(it.groupValues[2]).toFloatArray(), nums(it.groupValues[3]).toFloatArray()) }
    val s = ScanLathe.WIDTH / 1280.0; val vs = ps.map { l -> val (p, w, h) = readPx(File(a[0], l[0]), true); val s2 = w / 1280.0; val im = ScanRefine.undistortImg(p, w, h, K[0] * s2, K[1] * s2, (K[2] + .5) * s2 - .5, (K[3] + .5) * s2 - .5, K[4], K[5], w, h, ba[0]); ScanLathe.view(im.rgb, w, h, ScanLathe.WIDTH) }
    val lg = StringBuilder(); val t0 = System.nanoTime(); val floor = System.getProperty("s3d.floor")?.toFloat() ?: 0f
    val r = ScanLathe.run(vs, listOf("特徴点" to ba, "ARCore" to ps.map { ar[it[0]]!! }), doubleArrayOf(K[0] * s, K[1] * s, (K[2] + .5) * s - .5, (K[3] + .5) * s - .5), floatArrayOf(box[0], box[1], box[2]), box[3], floor, 2, lg)
    print(lg); println("%.1f s".format((System.nanoTime() - t0) / 1e9)); if (r == null) return
    File(a[2]).outputStream().use { ScanExport.writeGlb(r.mesh, floatArrayOf(0f, 0f, 0f), it) }
    if (System.getProperty("s3d.paint") == "1") { val k6 = K; fun im(i: Int, w0: Int): ScanRefine.Img { val (p, w, h) = readPx(File(a[0], ps[i][0]), w0 < 960); val q = w / 1280.0; return ScanRefine.undistortImg(p, w, h, k6[0] * q, k6[1] * q, (k6[2] + .5) * q - .5, (k6[3] + .5) * q - .5, k6[4], k6[5], w0, w0 * h / w, r.poses[i]) }
        val t = ScanBake.run(r.patches, ps.indices.map { im(it, 504) }, 1920f / 504, { im(it, 1920) }, 2); t.clear = r.clear; print(t.log); File(a[2]).outputStream().use { ScanExport.writeTexturedGlb(t, floatArrayOf(0f, 0f, 0f), it) } }
    File(a[2] + ".poses").printWriter().use { w -> ps.forEachIndexed { i, l -> w.println(l[0] + " " + r.poses[i].r.joinToString(" ") + " " + r.poses[i].t.joinToString(" ")) }; w.println(L.last().joinToString(" ")) }
}

/** 撮影中の追従（ScanFollow）を写真の列で試す：<Scan_dir> <コマごとの moved の出力> */
object FollowTool { @JvmStatic fun main(a: Array<String>) {
    val js = File(a[0], "scan.json").readText(); val box = nums(Regex("\"box\":\\s*\\{[^}]*\\}").find(js)!!.value); val k = nums(Regex("\"colorIntrinsics\":\\s*\\{[^}]*\\}").find(js)!!.value)
    val f = ScanFollow(floatArrayOf(box[0], box[1], box[2]), box[3], 0f); val s = ScanFollow.WIDTH / k[4].toDouble(); val i = doubleArrayOf(k[0] * s, k[1] * s, k[2] * s - .5, k[3] * s - .5); var ms = 0L; var n = 0
    File(a[1]).printWriter().use { w -> Regex("\\{\"file\":\\s*\"([^\"]+)\"[^}]*?\"R\":\\s*\\[([^\\]]*)\\],\\s*\"t\":\\s*\\[([^\\]]*)\\]").findAll(js).forEach { m -> val (p, pw, ph) = readPx(File(a[0], m.groupValues[1]), true); val v = ScanLathe.view(p, pw, ph, ScanFollow.WIDTH); val t = System.nanoTime()
        f.add(v, Pose(nums(m.groupValues[2]).toFloatArray(), nums(m.groupValues[3]).toFloatArray()), i); ms = maxOf(ms, (System.nanoTime() - t) / 1000000); n++; w.println(f.moved.joinToString(" ")) } }
    println("${f.log}\n最後の moved mm ${f.moved.joinToString { "%.1f".format(it * 1000) }}  1 回の最大 $ms ms")
} }
