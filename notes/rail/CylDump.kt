package com.myfilmcamera.scan3d
fun main(a: Array<String>) { java.io.DataInputStream(java.io.BufferedInputStream(java.io.FileInputStream(a[0]), 1 shl 20)).use { d -> val n = d.readInt(); val g = DoubleArray(5) { d.readDouble() }
    val seen = List(n) { val w = d.readInt(); val h = d.readInt(); val x = ByteArray(w * h); val y = ByteArray(w * h); d.readFully(x); d.readFully(y); val p = DoubleArray(12) { d.readDouble() }; ScanRound.Seen(ScanLathe.View(w, h, x, y), ScanLathe.Cam(p, d.readDouble(), d.readDouble(), d.readDouble(), d.readDouble())) }
    val st = System.getProperty("st")?.toInt(); val use = if (st == null) seen else seen.filterIndexed { i, _ -> i % 5 != st }
    ScanCylinder.SHOW = a.getOrNull(1)?.toInt() ?: 6; val log = StringBuilder(); ScanCylinder.find(use, g.copyOf(3), g[3], g[4], 2, log); println("view ${seen[0].v.w} n $n"); print(log) } }
