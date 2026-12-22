package com.myfilmcamera.scan3d
import kotlin.math.*
fun main() // 模擬の確かめ（実行は README の Harness と同じ、クラス名だけ替える）
 {
    val rnd = java.util.Random(5); val K = Intrinsics(1400f,1400f,960f,540f,1920,1080,0f); val bot = floatArrayOf(0f,0f,0f); val size=0.3f
    val m = ScanLiveMap()
    // 前面 z=+0.05 の円 2 つ（同心 40・30 mm、下の円は弧だけ見える）と箱の稜線
    class C(val c: DoubleArray, val r: Double, val a0: Int, val a1: Int)
    val cs = listOf(C(doubleArrayOf(0.0,0.1,0.05),0.040,0,32), C(doubleArrayOf(0.0,0.1,0.05),0.030,0,32), C(doubleArrayOf(0.0,0.035,0.05),0.02,0,14))
    val B = doubleArrayOf(0.065,0.18,0.05); val ls = listOf(doubleArrayOf(-B[0],0.0,B[2],-B[0],B[1],B[2]), doubleArrayOf(B[0],0.0,B[2],B[0],B[1],B[2]), doubleArrayOf(-B[0],B[1],B[2],B[0],B[1],B[2]), doubleArrayOf(-B[0],B[1],-B[2],B[0],B[1],-B[2]))
    val o = FloatArray(3); var ns=0L; var msum=0L
    fun pr(p: Pose, x: DoubleArray): DoubleArray { p.toCam(x[0].toFloat(),x[1].toFloat(),x[2].toFloat(),o); return doubleArrayOf(o[0]/o[2]*1400.0+960,o[1]/o[2]*1400.0+540) }
    fun frame(az: Double, look: FloatArray, drift: Double, noDep: Boolean) {
        ns += 150_000_000L; val R=0.4; val eye=floatArrayOf((R*sin(az)).toFloat(),0.2f,(R*cos(az)).toFloat())
        val tru = Pose.lookAt(eye, look); val est = Pose(tru.r, FloatArray(3){(tru.t[it]+drift+rnd.nextGaussian()*0.001).toFloat()})
        val bias = rnd.nextGaussian()*0.025; val W=160;val H=90; val dep=FloatArray(if(noDep)0 else W*H){(0.36+bias+rnd.nextGaussian()*0.004).toFloat()}
        val E=ArrayList<Float>(); val M=ArrayList<Int>()
        for (c in cs) { if (rnd.nextDouble()<0.4) continue
            val q=(0 until 64).map{ val g=it*PI/32; pr(tru, doubleArrayOf(c.c[0]+c.r*cos(g),c.c[1]+c.r*sin(g),c.c[2])) }
            if (q.any{it[0]<0||it[0]>1919||it[1]<0||it[1]>1079}) continue
            val mx=q.sumOf{it[0]}/64; val my=q.sumOf{it[1]}/64; var a=0.0;var b=0.0;var d=0.0; for(z in q){a+=(z[0]-mx).pow(2);b+=(z[0]-mx)*(z[1]-my);d+=(z[1]-my).pow(2)}
            a/=32;b/=32;d/=32; val th=0.5*atan2(2*b,a-d); val s=sqrt(((a-d)/2).pow(2)+b*b); val A=sqrt((a+d)/2+s); val Bq=sqrt((a+d)/2-s)
            var mask=0; for(j in c.a0 until c.a1){ val z=q[j*2]; val dx=z[0]-mx;val dy=z[1]-my; mask=mask or (1 shl Math.floorMod(floor(atan2((-dx*sin(th)+dy*cos(th))/Bq,(dx*cos(th)+dy*sin(th))/A)/(2*PI)*32).toInt(),32)) }
            E += listOf(mx+rnd.nextGaussian(),my+rnd.nextGaussian(),A+rnd.nextGaussian(),Bq+rnd.nextGaussian(),Math.toDegrees(th)).map{it.toFloat()}; M+=mask }
        val L=ArrayList<Float>()
        for (l in ls){ if(rnd.nextDouble()<0.4) continue; val f0=rnd.nextDouble()*0.4; val f1=0.6+rnd.nextDouble()*0.4
            fun at(f:Double)=pr(tru, DoubleArray(3){l[it]+f*(l[3+it]-l[it])})
            val p=at(f0); val q=at(f1)
            if(listOf(p,q).any{it[0]<0||it[0]>1919||it[1]<0||it[1]>1079}) continue
            L+=listOf(p[0],p[1],q[0],q[1]).map{(it+rnd.nextGaussian()).toFloat()} }
        repeat(4){ val x=rnd.nextFloat()*1500; val y=rnd.nextFloat()*900; L+=listOf(x,y,x+100*rnd.nextFloat()+80,y+100*rnd.nextFloat()) } // 偽の線
        val v=ScanLiveMap.View(est,K,dep,W,H,floatArrayOf(0f,0f,1f,0f,0f,1f)); val t0=System.nanoTime()
        m.add(ScanLiveMap.Result(ns,L.toFloatArray(),E.toFloatArray(),M.toIntArray(),0),v,bot,size); m.shown(v,bot,size); msum+=System.nanoTime()-t0
    }
    val c=floatArrayOf(0f,0.09f,0f)
    for (i in 0 until 40) frame(-0.5+i/40.0, c, 0.0, i%3==0); println("前半 40 コマ：${m.stats(bot,size)}")
    val h=m.circles(bot,size).map{it[4].toInt()}
    for (i in 0 until 200) frame(0.5, floatArrayOf(3f,0.2f,0f), 0.0, false); println("30 秒 画角の外：${m.stats(bot,size)} 回数 $h → ${m.circles(bot,size).map{it[4].toInt()}}")
    for (i in 0 until 40) frame(0.5-i/40.0, c, 0.004, i%3==0); println("戻って 40 コマ：${m.stats(bot,size)}  平均 ${msum/280/1000} µs")
    for (z in m.circles(bot,size)) println("円 "+z.joinToString{"%.3f".format(it)}); for (z in m.segments(bot,size)) println("線 "+z.joinToString{"%.3f".format(it)})
}
