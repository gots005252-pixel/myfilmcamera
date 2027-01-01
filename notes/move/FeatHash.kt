package com.myfilmcamera.scan3d
import java.security.MessageDigest
fun main(a: Array<String>) { class Stop : RuntimeException(); val t0 = System.nanoTime()
    ScanFinish.featHook = { _, fs, _, _, _ -> val t = (System.nanoTime() - t0) / 1e9; val m = MessageDigest.getInstance("SHA-256"); var n = 0; var w = 0
        for (f in fs) { n += f.count; w += f.weak?.count ?: 0; for (v in listOf(f.kp, f.des, f.weak?.kp ?: FloatArray(0), f.weak?.des ?: FloatArray(0))) { val b = java.nio.ByteBuffer.allocate(v.size * 4); b.asFloatBuffer().put(v); m.update(b.array()) } }
        println("FH photos=${fs.size} n=$n weak=$w sha=${m.digest().take(10).joinToString("") { "%02x".format(it) }} t=%.1f".format(t)); throw Stop() }
    try { Class.forName("com.myfilmcamera.scan3d.HarnessKt").getMethod("main", Array<String>::class.java).invoke(null, a) } catch (e: java.lang.reflect.InvocationTargetException) { if (e.targetException !is Stop) throw e.targetException } }
