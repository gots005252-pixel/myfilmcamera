package com.myfilmcamera.scan3d

import java.io.DataInputStream
import java.io.File
import kotlin.math.sqrt

/**
 * 面の品質の確認（v0.81.0）。Harness の -Ds3d.dumpfield=<file> で書いた最終の場から面を作り直し、
 * 取り出し→床で切る→なめらかに→減らし の各段で、つながりの壊れ（縁・3 枚以上が共有する辺）と向きの食い違いを数える。
 *   java -cp ... com.myfilmcamera.scan3d.MeshToolKt <field.bin> [out.glb]
 */
fun meshStats(m: Mesh): String {
    val cnt = HashMap<Long, Int>(); val dir = HashMap<Long, Int>()
    for (t in 0 until m.triangleCount) for (k in 0..2) {
        val a = m.indices[t * 3 + k]; val b = m.indices[t * 3 + (k + 1) % 3]
        val key = if (a < b) (a.toLong() shl 32) or b.toLong() else (b.toLong() shl 32) or a.toLong()
        cnt.merge(key, 1, Int::plus); dir.merge(key, if (a < b) 1 else -1, Int::plus)
    }
    val boundary = cnt.values.count { it == 1 }; val nonMan = cnt.values.count { it > 2 }
    val bad = cnt.keys.count { cnt[it] == 2 && dir[it] != 0 }
    var area = 0.0
    val p = m.positions
    for (t in 0 until m.triangleCount) {
        val a = m.indices[t * 3]; val b = m.indices[t * 3 + 1]; val c = m.indices[t * 3 + 2]
        val ux = p[b * 3] - p[a * 3]; val uy = p[b * 3 + 1] - p[a * 3 + 1]; val uz = p[b * 3 + 2] - p[a * 3 + 2]
        val vx = p[c * 3] - p[a * 3]; val vy = p[c * 3 + 1] - p[a * 3 + 1]; val vz = p[c * 3 + 2] - p[a * 3 + 2]
        val nx = uy * vz - uz * vy; val ny = uz * vx - ux * vz; val nz = ux * vy - uy * vx
        area += sqrt((nx * nx + ny * ny + nz * nz).toDouble()) / 2
    }
    return "V %d F %d boundary %d nonManifold %d misoriented %d area %.4f".format(m.vertexCount, m.triangleCount, boundary, nonMan, bad, area)
}

fun sphereTest() {
    // 半径 30 mm の球と、中に 10 mm の空洞（向きは空洞の側では内向きが正しい）
    val vox = 0.0015f; val n = intArrayOf(60, 60, 60); val lo = intArrayOf(-30, -30, -30)
    val fe = FloatArray(60 * 60 * 60) { val x = (it % 60 + lo[0]) * vox; val y = (it / 60 % 60 + lo[1]) * vox; val z = (it / 3600 + lo[2]) * vox
        val r = sqrt(x * x + y * y + z * z); minOf(30f - r * 1000f, r * 1000f - 10f) } // mm、+ が中
    val t = Tsdf(ScanParams.OBJECT.copy(voxelMinM = vox, voxelMaxM = vox, depthMaxM = 3f, maxVoxels = 8_000_000), floatArrayOf(0f, 0f, 0f), 0.3f)
    ScanRefine.writeField(t, fe, lo, n, 0f)
    val m = SurfaceNets.extract(t, removeSmallParts = false)
    var outN = 0; var inN = 0
    for (tr in 0 until m.triangleCount) {
        val p = m.positions; val a = m.indices[tr * 3]; val b = m.indices[tr * 3 + 1]; val c = m.indices[tr * 3 + 2]
        val ux = p[b * 3] - p[a * 3]; val uy = p[b * 3 + 1] - p[a * 3 + 1]; val uz = p[b * 3 + 2] - p[a * 3 + 2]
        val vx = p[c * 3] - p[a * 3]; val vy = p[c * 3 + 1] - p[a * 3 + 1]; val vz = p[c * 3 + 2] - p[a * 3 + 2]
        val nx = uy * vz - uz * vy; val ny = uz * vx - ux * vz; val nz = ux * vy - uy * vx
        val cx = p[a * 3]; val cy = p[a * 3 + 1]; val cz = p[a * 3 + 2]; val r = sqrt(cx * cx + cy * cy + cz * cz)
        val radial = nx * cx + ny * cy + nz * cz; val outer = r > 0.02f
        if ((radial > 0) == outer) outN++ else inN++
    }
    println("sphere ${meshStats(m)} correctFacing $outN wrong $inN")
}

fun main(args: Array<String>) {
    if (args[0] == "sphere") return sphereTest()
    val inp = DataInputStream(File(args[0]).inputStream().buffered())
    val voxel = inp.readFloat(); val floorY = inp.readFloat()
    val lo = IntArray(3) { inp.readInt() }; val n = IntArray(3) { inp.readInt() }
    val fe = FloatArray(n[0] * n[1] * n[2]) { inp.readFloat() }
    val t = Tsdf(ScanParams.OBJECT.copy(voxelMinM = voxel, voxelMaxM = voxel, depthMaxM = 3f, maxVoxels = 8_000_000), floatArrayOf(0f, 0f, 0f), 0.3f)
    require(kotlin.math.abs(t.voxel - voxel) < 1e-7f) { "voxel ${t.voxel} != $voxel" }
    ScanRefine.writeField(t, fe, lo, n, System.getProperty("s3d.fsig")?.toFloat() ?: ScanRefine.FIELD_SIGMA_VOX)
    var t0 = System.nanoTime()
    fun lap() = "%.1f s".format((System.nanoTime() - t0) / 1e9).also { t0 = System.nanoTime() }
    val m0 = SurfaceNets.extract(t, minWeight = ScanParams.EXTRACT_MIN_WEIGHT); println("extract  ${meshStats(m0)} ${lap()}")
    val m = ScanFloor.cut(m0, floorY - 0.001f); println("floorcut ${meshStats(m)} ${lap()}")
    ScanRefine.smoothMesh(m); println("smooth   ${meshStats(m)} ${lap()}")
    val s = ScanSimplify.run(m); println("simplify ${meshStats(s)} ${lap()}")
    args.getOrNull(1)?.let { fn -> File(fn).outputStream().use { ScanExport.writeGlb(s, floatArrayOf(0f, 0f, 0f), it) }
        File(fn.replace(".glb", "_full.glb")).outputStream().use { ScanExport.writeGlb(m, floatArrayOf(0f, 0f, 0f), it) } }
}
