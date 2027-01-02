package com.myfilmcamera.scan3d
import java.io.*
import javax.imageio.ImageIO
fun main(a: Array<String>) {
  val out = File(a[0]); out.mkdirs(); val files = a.drop(1)
  val px = files.map { ImageIO.read(File(it)).let { b -> Triple(b.getRGB(0,0,b.width,b.height,null,0,b.width), b.width, b.height) } }
  fun gray(p: Triple<IntArray,Int,Int>): Triple<FloatArray,Int,Int> { val w=1280; val h=Math.round(w.toDouble()*p.third/p.second).toInt(); val g=FloatArray(w*h); val sx=p.second.toDouble()/w; val sy=p.third.toDouble()/h
    for (oy in 0 until h) { val y0=(oy*sy).toInt(); val y1=maxOf(y0+1,minOf(p.third,Math.ceil((oy+1)*sy).toInt())); for (ox in 0 until w) { val x0=(ox*sx).toInt(); val x1=maxOf(x0+1,minOf(p.second,Math.ceil((ox+1)*sx).toInt())); var s=0; var n=0
      for (y in y0 until y1) for (x in x0 until x1) { val c=p.first[y*p.second+x]; s+=(((c shr 16) and 255)*77+((c shr 8) and 255)*150+(c and 255)*29) shr 8; n++ }; g[oy*w+ox]=s/(255f*n) } }; return Triple(g,w,h) }
  val gs = px.map { gray(it) }
  repeat(3) { for (g in gs.take(4)) ScanSift.detect(g.first,g.second,g.third,5000,0.02) }
  for ((i,g) in gs.withIndex()) {
    val t=System.nanoTime(); val f=ScanSift.detect(g.first,g.second,g.third,5000,0.02); val ms=(System.nanoTime()-t)/1e6
    val tb=System.nanoTime(); ScanSift.blur(g.first,g.second,g.third,1.6); val mb=(System.nanoTime()-tb)/1e6
    println("K $i ${g.second}x${g.third} n ${f.count} ms %.1f blur1.6 %.2f".format(ms,mb))
    fun wr(n:String, v:FloatArray)=DataOutputStream(BufferedOutputStream(FileOutputStream(File(out,n)))).use{o->v.forEach{o.writeFloat(it)}}
    wr("$i.gray",g.first); wr("$i.kp",f.kp); wr("$i.des",f.des); File(out,"$i.wh").writeText("${g.second} ${g.third}") }
  for (i in 0 until gs.size-1) { val (g,h)=listOf(i,i+1).map { ScanMatch.Features(rd(out,"$it.kp"),rd(out,"$it.des"),1280,gs[it].third) }; val t=System.nanoTime(); val m=ScanMatch.mutual(g,h); val t1=System.nanoTime(); val r=if (m.size<16) m else ScanMatch.ransacF(g.kp,h.kp,m,1); println("M $i mutual ${m.size/2} ms %.1f ransac ${r.size/2} ms %.1f".format((t1-t)/1e6,(System.nanoTime()-t1)/1e6))
    DataOutputStream(FileOutputStream(File(out,"$i.m"))).use{o->m.forEach{o.writeInt(it)}} }
}
fun rd(o:File,n:String):FloatArray { val b=java.nio.ByteBuffer.wrap(File(o,n).readBytes()).asFloatBuffer(); return FloatArray(b.remaining()){b.get()} }
