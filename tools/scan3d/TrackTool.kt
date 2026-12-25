package com.myfilmcamera.scan3d

import java.io.DataInputStream
import java.io.File

/**
 * 追従（ScanTrack）を記録で確かめる：TrackToolKt <track_feats.py の出力>
 * 各行の姿勢は raw（アプリに渡す）と ref（正しいとみなす）。補正した姿勢と ref の差を出す
 */
fun main(a: Array<String>) {
    val d = DataInputStream(File(a[0]).inputStream().buffered(1 shl 20)); val fx = d.readFloat(); val c = FloatArray(3) { d.readFloat() }; val size = d.readFloat(); val n = d.readInt()
    val tr = ScanTrack(c, size); val raw = ArrayList<Pose>(); val ref = ArrayList<Pose>(); val live = ArrayList<Pose>(); var ms = 0L; var mx = 0L; val rep = ArrayList<ScanTrack.Report>()
    for (k in 0 until n) {
        fun pose() = Pose(FloatArray(9) { d.readFloat() }, FloatArray(3) { d.readFloat() })
        val p = pose(); val q = pose(); val sus = d.readInt(); val m = d.readInt()
        val f = ScanTrack.Feat(FloatArray(2 * m) { d.readFloat() }, LongArray(4 * m) { d.readLong() })
        if (sus != 0) tr.suspect()
        val t0 = System.nanoTime(); val r = tr.step(k, f, p, fx); val dt = System.nanoTime() - t0; ms += dt; if (dt > mx) mx = dt
        raw += p; ref += q; live += tr.fix.apply(p); rep += r
        if (a.size > 1) println("$k $r")
    }
    fun gap(x: Pose, y: Pose): Double { // 箱の中心をカメラから見た位置の差 [mm]
        val u = FloatArray(3); val v = FloatArray(3); x.toCam(c[0], c[1], c[2], u); y.toCam(c[0], c[1], c[2], v)
        return 1000 * Math.sqrt((0..2).sumOf { (u[it] - v[it]).toDouble() * (u[it] - v[it]) }) }
    fun st(s: String, v: List<Double>) = v.sorted().let { println("%-10s 中央 %6.1f  90%% %6.1f  最大 %6.1f mm  20 mm 超 %d 枚".format(s, it[it.size / 2], it[it.size * 9 / 10], it.last(), it.count { x -> x > 20 })) }
    st("補正なし", (0 until n).map { gap(raw[it], ref[it]) }); st("撮影中", (0 until n).map { gap(live[it], ref[it]) }); st("写真の記録", (0 until n).map { gap(tr.fixes[it]?.apply(raw[it]) ?: raw[it], ref[it]) })
    val un = tr.unsettled(); val okErr = (0 until n).filter { it !in un }.map { gap(tr.fixes[it]?.apply(raw[it]) ?: raw[it], ref[it]) }.sorted()
    println("確認済み ${okErr.size} 枚 中央 %.1f 90%% %.1f 最大 %.1f mm うち 20 mm 超 %d 枚、未確認 %d 枚".format(okErr[okErr.size / 2], okErr[okErr.size * 9 / 10], okErr.last(), okErr.count { it > 20 }, un.size))
    System.getProperty("s3d.fixes")?.let { o -> File(o).printWriter().use { w -> for (i in 0 until n) { val x = tr.fixes[i] ?: ScanTrack.Fix.NONE; w.println("$i ${x.yaw} ${x.t[0]} ${x.t[1]} ${x.t[2]}") } } }
    println("動かした ${rep.count { it.moved }} 回  UNSURE ${rep.count { it.state == ScanTrack.State.UNSURE }}/$n 枚  地図 ${tr.mapSize} 点  1 枚 ${ms / n / 1000000} ms（最大 ${mx / 1000000}）")
}
