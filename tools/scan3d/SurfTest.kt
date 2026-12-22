package com.myfilmcamera.scan3d
import kotlin.math.*
fun main() // 模擬の確かめ（実行は README の Harness と同じ、クラス名だけ替える）
 {
    val rnd = java.util.Random(3)
    // 場面：箱(12x16x10cm)＋前面に浅い円錐のくぼみ＋上に半球＋横に円柱・円錐・樽・鞍
    fun box(p: DoubleArray, c: DoubleArray, h: DoubleArray): Double { val d = DoubleArray(3) { abs(p[it]-c[it])-h[it] }; return sqrt(d.sumOf { max(it,0.0).pow(2) }) + min(0.0, d.max()) }
    fun cylY(p: DoubleArray, x: Double, z: Double, y0: Double, y1: Double, rf: (Double)->Double): Double { val r = hypot(p[0]-x,p[2]-z); return max((r-rf(p[1]))*0.8, max(y0-p[1], p[1]-y1)) }
    fun sdf(p: DoubleArray): Double {
        var d = p[1] // 机
        d = min(d, box(p, doubleArrayOf(-0.07,0.08,0.0), doubleArrayOf(0.06,0.08,0.05)))
        val rr = hypot(p[0]+0.07, p[1]-0.08); d = max(d, -max((rr-(0.045 - 1.2*(0.05-p[2])))*0.6, 0.02-p[2]))
        d = min(d, sqrt((p[0]+0.07).pow(2)+(p[1]-0.16).pow(2)+p[2].pow(2))-0.04)
        d = min(d, cylY(p, 0.06, 0.07, 0.0, 0.12) { 0.03 })
        d = min(d, cylY(p, 0.12, -0.02, 0.0, 0.10) { 0.045-0.3*it })
        d = min(d, cylY(p, 0.03, -0.09, 0.0, 0.13) { 0.025+0.02*(1-((it-0.065)/0.065).pow(2)) })
        return d
    }
    val prm = ScanParams.OBJECT; val b = floatArrayOf(0f, 0f, 0f); val size = 0.4f
    val t = Tsdf(prm, floatArrayOf(0f, size/2, 0f), size); val W=160; val H=90; val K = Intrinsics(117f,117f,80f,45f,W,H)
    println("voxel ${t.voxel}")
    val sf = ScanSurf()
    for (f in 0 until 150) {
        val az = f*2*PI/75; val el = Math.toRadians(if (f<75) 20.0 else 45.0); val R=0.45
        val pose = Pose.lookAt(floatArrayOf((R*cos(el)*sin(az)).toFloat(), (0.08+R*sin(el)).toFloat(), (R*cos(el)*cos(az)).toFloat()), floatArrayOf(0f,0.08f,0f))
        val bias = rnd.nextGaussian()*0.003; val low = Array(12){DoubleArray(20){rnd.nextGaussian()*0.004}}
        val dep = FloatArray(W*H); val w = FloatArray(3)
        for (v in 0 until H) for (u in 0 until W) {
            var z = 0.1; var hit=false; val x=(u+0.5-80)/117; val y=(v+0.5-45)/117; val l=sqrt(1+x*x+y*y)
            for (k in 0 until 90) { pose.toWorld((x*z).toFloat(),(y*z).toFloat(),z.toFloat(),w); val d=sdf(doubleArrayOf(w[0].toDouble(),w[1].toDouble(),w[2].toDouble())); if (d<0.0004){hit=true;break}; z+=d/l; if(z>1.5) break }
            if (hit) dep[v*W+u]=(z+bias+low[v/8][u/8]+rnd.nextGaussian()*0.002).toFloat()
        }
        // 後半は姿勢が 9 mm ずれる（追跡のずれで面が二重になる場面）
        val est = if (f < 75) pose else Pose(pose.r, floatArrayOf(pose.t[0] + 0.007f, pose.t[1], pose.t[2] + 0.006f))
        t.integrate(dep, null, K, est)
        if (f%10==9) { val m = SurfaceNets.extract(t, false, 1.5f); val t0=System.nanoTime(); sf.update(m, 0f, t.voxel); val ms=(System.nanoTime()-t0)/1000000
            println("f$f v=${m.vertexCount} ${ms}ms n=${sf.surfs.size} conf=${sf.confirmed().size} seg=${sf.confirmed().sumOf{it.grid.size/9}}") }
    }
    fun count(tag: String) {
        val c = sf.confirmed()
        var dup = 0
        for (i in c.indices) for (j in i + 1 until c.size) if (maxOf(sf.overlap(c[i], c[j], 0.012).second, sf.overlap(c[j], c[i], 0.012).second) > 0.5) dup++
        println("$tag：表示 ${c.size}、重なった組 $dup")
    }
    count("通常")
    // 二重の面（追跡のずれ）：同じ面が 7 mm ずれてもう 1 枚ある
    val m = SurfaceNets.extract(t, false, 1.5f); val nv = m.vertexCount
    fun moved(d: Float) = FloatArray(nv * 3) { m.positions[it] + if (it % 3 != 1) d else 0f }
    val two = Mesh(m.positions + moved(0.005f), m.normals + m.normals, m.colors + m.colors, m.weights + m.weights, m.indices)
    for (k in 0 until 6) { sf.update(two, 0f, t.voxel); count("二重の面 $k") }
    // 面が動く（姿勢の直し）：前の像が残らないか
    val mv = Mesh(moved(0.007f), m.normals, m.colors, m.weights, m.indices)
    for (k in 0 until 6) { sf.update(mv, 0f, t.voxel); count("面の移動 $k") }
    val c = sf.confirmed().sortedByDescending { it.n }
    var dup = 0
    for (i in c.indices) for (j in i + 1 until c.size) if (sf.overlap(c[i], c[j], 0.012).second > 0.5) dup++
    println("重なった組 $dup / 表示 ${c.size}")
    for (s in sf.confirmed().sortedByDescending{it.n}) println("%-10s n=%4d hits=%d rms=%.1fmm o=(%.0f %.0f %.0f) ax=(%.2f %.2f %.2f) c=%s".format(s.type,s.n,s.hits,s.rms*1000,s.o[0]*1000,s.o[1]*1000,s.o[2]*1000,s.ez[0],s.ez[1],s.ez[2],s.c.joinToString{"%.3f".format(it)}))
}
