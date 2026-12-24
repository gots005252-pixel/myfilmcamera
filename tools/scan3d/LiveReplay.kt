package com.myfilmcamera.scan3d
import java.io.*
/** 写真からの 2D 検出（live/live_dets.py の出力）を ScanLiveMap に流し、確定した部品を書き出す：<dets.bin> <out.txt> */
fun main(a: Array<String>) {
    val s = DataInputStream(BufferedInputStream(FileInputStream(a[0]))); fun fs(n: Int) = FloatArray(n) { s.readFloat() }
    val n = s.readInt(); val b = fs(4); val bot = floatArrayOf(b[0], b[1], b[2]); val size = b[3]
    val kk = fs(6); val K = Intrinsics(kk[0], kk[1], kk[2], kk[3], kk[4].toInt(), kk[5].toInt()); val m = ScanLiveMap(); var last: ScanLiveMap.View? = null; var ns = 0L; var nf = 0; var nx = 0
    val ef = File(a[0] + ".edge").takeIf { it.exists() }?.let { DataInputStream(BufferedInputStream(FileInputStream(it))) }; val forms = ScanForms()
    val moves = System.getProperty("s3d.moves")?.let { File(it).readLines().map { l -> nums(l).toFloatArray() } }   // LatheTool follow の出力（コマごとの moved）
    for (i in 0 until n) {
        val eg = ef?.let { d -> List(d.readInt()) { FloatArray(d.readInt()) { d.readFloat() } } }; val nk = ef?.readInt() ?: 0; val kp = FloatArray(nk * 2) { ef!!.readFloat() }; val ds = LongArray(nk * 4) { ef!!.readLong() }
        val ts = s.readLong(); val mv = moves?.get(i) ?: FloatArray(3); val p = Pose(fs(9), fs(3)).let { q -> Pose(q.r, FloatArray(3) { q.t[it] - mv[it] }) }; val nl = s.readInt(); val ne = s.readInt(); val l = fs(nl * 4); val e = FloatArray(ne * 5); val mk = IntArray(ne)
        for (k in 0 until ne) { fs(5).copyInto(e, k * 5); mk[k] = s.readInt() }
        val v = ScanLiveMap.View(p, K, fs(14400), 160, 90, floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f)); last = v; val res = ScanLiveMap.Result(ts, l, e, mk, 0); if (eg != null) { if (forms.wants(p)) forms.add(ScanForms.Shot(res, v, eg, kp, ds)) else forms.addRest(res, v) }; val t0 = System.nanoTime()
        m.add(res, v, bot, size); val sn = m.shown(v, bot, size); System.getProperty("s3d.trace")?.let { println("T $i ${mv.joinToString(" ")} ; " + m.circles(bot, size).joinToString(" ; ") { c -> c.take(4).joinToString(" ") }) }; nf += sn.faces.size; nx += sn.axes.size; ns += System.nanoTime() - t0
        if (i % 10 == 9) println("$i ${m.stats(bot, size)} 面 ${m.shown(v, bot, size).faces.size}")
    }
    println("線の高さ mm " + m.segments(bot, size).map { (it[1] * 1000).toInt() to (it[4] * 1000).toInt() }.filter { Math.abs(it.first - it.second) < 8 && it.first < 80 }.groupBy { it.first / 5 * 5 }.toSortedMap().map { "${it.key}:${it.value.size}" })
    val sh = m.shown(last!!, bot, size)
    val tf = System.nanoTime(); val fo = forms.run(bot, size); println("形 ${(System.nanoTime() - tf) / 1000000} ms 閉じた輪 ${fo.curves.count { it.closed }} 開いた曲線 ${fo.curves.count { !it.closed }} 取っ手の一致 %.2f".format(forms.last) + " " + forms.times); for (b in fo.bodies) println(b); for (b in fo.bars) println(b)
    val len = (0 until sh.lines.size / 6).map { k -> Math.sqrt((0..2).sumOf { ((sh.lines[k * 6 + it] - sh.lines[k * 6 + 3 + it]) * 1000.0).let { x -> x * x } }).toInt() }.sorted()
    println("平均 面 %.1f 軸 %.1f ".format(nf / n.toDouble(), nx / n.toDouble()) + "${ns / n / 1000} µs 表示の線 ${len.size} 長さ mm $len 円弧の線分 ${sh.arcs.size / 6} 円 ${m.circles(bot, size).size}")
    println(m.debug(bot, size))
    for (f in sh.faces) println("面 %.0f cm2 辺 ${f.segs.size} 向き %.2f %.2f %.2f 角 ".format(f.area * 1e4, f.n[0], f.n[1], f.n[2]) + f.pts.joinToString(" / ") { p -> p.joinToString(",") { "%.0f".format(it * 1000) } })
    for (x in sh.axes) println("軸 $x")
    for (c in m.circles(bot, size)) println("円 " + c.joinToString(" ") { "%.3f".format(it) })
    if (a.size > 2) File(a[2]).printWriter().use { w -> for (g in m.segments(bot, size)) w.println("L " + g.take(9).joinToString(" ")) }   // 確定した線すべて
    File(a[1]).printWriter().use { w -> for (k in 0 until sh.lines.size / 6) w.println("L " + (0..5).joinToString(" ") { sh.lines[k * 6 + it].toString() }); for (k in 0 until sh.arcs.size / 6) w.println("A " + (0..5).joinToString(" ") { sh.arcs[k * 6 + it].toString() }); for (x in sh.axes) w.println("X " + (x.at(x.lo - 0.02) + x.at(x.hi + 0.02)).joinToString(" ")); for (f in sh.faces) w.println("F " + f.pts.joinToString(" ") { it.joinToString(" ") })
        for (c in fo.curves) for (k in 0 until (if (c.closed) c.pts.size else c.pts.size - 1)) w.println((if (c.bent[k]) "C " else "S ") + (c.pts[k] + c.pts[(k + 1) % c.pts.size]).joinToString(" "))
        for (g in fo.bodies.map { ScanForms.wire(it) } + fo.bars.map { ScanForms.wire(it) }) for (q in g) w.println("Y " + (q.first + q.second).joinToString(" ")) }
}
