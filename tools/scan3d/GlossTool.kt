package com.myfilmcamera.scan3d
import java.io.File
/** 円柱の断面の検査（ScanGloss.section）を、わかっている軸で試す：<写真と式のフォルダ> （cams.txt：1 行に 写真 R9 t3 fx fy cx cy、bars.txt：名前 o3 d3 r lo hi） */
object GlossTool { @JvmStatic fun main(a: Array<String>) {
    val cs = File(a[0], "cams.txt").readLines().map { it.trim().split(" ") }
    val im = cs.map { l -> val (p, w, h) = readPx(File(a[0], l[0]), false); val v = l.drop(1).map { it.toFloat() }; ScanRefine.Img(w, h, FloatArray(w * h), p, Intrinsics(v[12], v[13], v[14], v[15], w, h), Pose(FloatArray(9) { v[it] }, FloatArray(3) { v[9 + it] })) }
    for (l in File(a[0], "bars.txt").readLines()) { val q = l.trim().split(" "); val v = q.drop(1).map { it.toDouble() }; val c = ScanCylinder.Cyl(v.subList(0, 3).toDoubleArray(), v.subList(3, 6).toDoubleArray(), v[6], v[7], v[8], 20, 200.0, 2.0, 0, .8, .2, .8, false, true); val t = System.nanoTime()
        val r = ScanGloss.rays(c, im.size, { im[it] }); val s = r?.let { ScanGloss.section(c, it) }; println("${q[0]} $s ${r?.n} %.1f s".format((System.nanoTime() - t) / 1e9)) } } }
