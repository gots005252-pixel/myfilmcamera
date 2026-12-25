package com.myfilmcamera.scan3d

/** 歪み取り（undistortImg）の式と、定義どおりの計算（2×2 点×双線形）との差・所要を比べる：WarpTestKt <jpg> */
fun main(a: Array<String>) {
    val (p, w, h) = readPx(java.io.File(a[0]), false); val f = 930.0 * w / 1280; val cx = w / 2 + 3.3; val cy = h / 2 - 5.2; val k1 = 0.063; val k2 = -0.127
    for (ow in intArrayOf(w, 960, 552)) { val oh = Math.round(ow.toFloat() * h / w)
        var im: ScanRefine.Img? = null; var ms = 0L; repeat(4) { val t = System.nanoTime(); im = ScanRefine.undistortImg(p, w, h, f, f, cx, cy, k1, k2, ow, oh, Pose(floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f), FloatArray(3))); ms = (System.nanoTime() - t) / 1000000 }
        val s = ow.toDouble() / w; var n = 0; var mx = 0; var ne = 0
        for (y in 20 until oh - 20 step 3) for (x in 20 until ow - 20 step 3) { val xn = (x - ((cx + 0.5) * s - 0.5)) / (f * s); val yn = (y - ((cy + 0.5) * s - 0.5)) / (f * s); val r2 = xn * xn + yn * yn; val d = 1 + k1 * r2 + k2 * r2 * r2; var g = 0.0
            for (oy in 0..1) for (ox in 0..1) { val u = f * xn * d + cx + (ox - 0.5) * 0.5 / s; val v = f * yn * d + cy + (oy - 0.5) * 0.5 / s; val i = Math.floor(u).toInt(); val j = Math.floor(v).toInt(); val fu = u - i; val fv = v - j; fun c(q: Int): Double { return ((p[q] shr 8) and 255).toDouble() }; val o = j * w + i
                g += ((c(o) * (1 - fu) + c(o + 1) * fu) * (1 - fv) + (c(o + w) * (1 - fu) + c(o + w + 1) * fu) * fv) / 4 }
            val e = Math.abs(g.toInt() - ((im!!.rgb[y * ow + x] shr 8) and 255)); n++; mx = maxOf(mx, e); if (e > 0) ne++ }
        println("幅 $w → $ow：$ms ms、差の最大 $mx（256 段階）、差のある画素 %.4f %%".format(100.0 * ne / n)) }
}
