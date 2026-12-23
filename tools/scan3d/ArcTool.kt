package com.myfilmcamera.scan3d
import java.io.*
/** detect2d.py が書き出した輪郭と線分に ScanArcs をかけ、結果を返す（Python 版との突き合わせ・速さの確認）：<in> <out> */
fun main(a: Array<String>) {
    val s = DataInputStream(BufferedInputStream(FileInputStream(a[0]))); val n = s.readInt(); var ns = 0L
    File(a[1]).printWriter().use { w -> for (i in 0 until n) {
        val sc = s.readDouble(); val c = List(s.readInt()) { DoubleArray(s.readInt()) { s.readDouble() } }; val l = List(s.readInt()) { DoubleArray(4) { s.readDouble() } }
        val t = System.nanoTime(); val e = ScanArcs.find(c, sc); val r = ScanArcs.lines(l, e, ScanLive_MIN); ns += System.nanoTime() - t
        w.println("コマ $i ${e.size} ${r.size}"); for (x in e) w.println("%.2f %.2f %.2f %.2f %.2f %d".format(x.cx, x.cy, x.a, x.b, Math.toDegrees(x.th), Integer.bitCount(x.mask))) } }
    println("平均 ${ns / n / 1000} µs")
}
private const val ScanLive_MIN = 16.0
