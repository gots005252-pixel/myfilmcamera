package com.myfilmcamera.scan3d

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.pow

/** 使ったコマ 1 枚の記録（scan.json）。姿勢は世界（+Y 上、m）、カメラは x 右・y 下・z 前 */
class FrameRecord(
    val timeNs: Long,
    val pose: Pose,
    val gravity: FloatArray,
    val exposureS: Float,
    val blurPx: Float,
    val gravityDeg: Float,
)

/** 保存した写真 1 枚（photos/NNNN.jpg）。姿勢はその写真自身のコマのもの */
class PhotoRecord(val index: Int, val timeNs: Long, val pose: Pose, val exposureS: Float, val blurPx: Float, val segment: Int = 0,
    /** v0.87.1：プレビューのピント位置 [D]（-1 は不明）。ブリージングの補正に使う */
    val focusD: Float = -1f)

class ScanMeta(
    val appVersion: String,
    val target: ScanTarget,
    val boxCenter: FloatArray,
    val boxSize: Float,
    val voxel: Float,
    val depthIntrinsics: Intrinsics,
    val colorIntrinsics: Intrinsics?,
    val frames: List<FrameRecord>,
    val photos: List<PhotoRecord> = emptyList(),
)

/**
 * 書き出し（Android に依らない）。座標は origin（箱の底の中心）を引いて、物が y = 0 に立つようにする。
 *  - GLB：glTF 2.0。頂点色（COLOR_0、線形）・法線つき、照明を当てない材質（KHR_materials_unlit。色に陰影が写り込んでいるため）
 *  - PLY：面上の点（位置・法線・sRGB の色・重み）。バイナリ
 *  - scan.json：作り直し用の記録
 */
object ScanExport {

    fun writeGlb(m: Mesh, origin: FloatArray, out: OutputStream, generator: String = "MyFilmCamera") {
        val nv = m.vertexCount
        val posBytes = nv * 12; val nrmBytes = nv * 12; val colBytes = nv * 12; val idxBytes = m.indices.size * 4
        val bin = ByteBuffer.allocate(posBytes + nrmBytes + colBytes + idxBytes).order(ByteOrder.LITTLE_ENDIAN)
        val mn = floatArrayOf(Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE)
        val mx = floatArrayOf(-Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
        for (v in 0 until nv) for (c in 0 until 3) {
            val x = m.positions[v * 3 + c] - origin[c]
            bin.putFloat(x); if (x < mn[c]) mn[c] = x; if (x > mx[c]) mx[c] = x
        }
        if (nv == 0) { mn.fill(0f); mx.fill(0f) }
        for (x in m.normals) bin.putFloat(x)
        for (v in 0 until nv) {
            val c = m.colors[v]
            bin.putFloat(srgbToLinear((c shr 16) and 255)); bin.putFloat(srgbToLinear((c shr 8) and 255)); bin.putFloat(srgbToLinear(c and 255))
        }
        for (i in m.indices) bin.putInt(i)

        val json = """{"asset":{"version":"2.0","generator":${q(generator)}},""" +
            """"extensionsUsed":["KHR_materials_unlit"],"scene":0,"scenes":[{"nodes":[0]}],"nodes":[{"mesh":0}],""" +
            """"materials":[{"pbrMetallicRoughness":{"baseColorFactor":[1,1,1,1],"metallicFactor":0,"roughnessFactor":1},"extensions":{"KHR_materials_unlit":{}},"doubleSided":true}],""" +
            """"meshes":[{"primitives":[{"attributes":{"POSITION":0,"NORMAL":1,"COLOR_0":2},"indices":3,"material":0,"mode":4}]}],""" +
            """"buffers":[{"byteLength":${bin.capacity()}}],""" +
            """"bufferViews":[""" +
            """{"buffer":0,"byteOffset":0,"byteLength":$posBytes,"target":34962},""" +
            """{"buffer":0,"byteOffset":$posBytes,"byteLength":$nrmBytes,"target":34962},""" +
            """{"buffer":0,"byteOffset":${posBytes + nrmBytes},"byteLength":$colBytes,"target":34962},""" +
            """{"buffer":0,"byteOffset":${posBytes + nrmBytes + colBytes},"byteLength":$idxBytes,"target":34963}],""" +
            """"accessors":[""" +
            """{"bufferView":0,"componentType":5126,"count":$nv,"type":"VEC3","min":[${f(mn[0])},${f(mn[1])},${f(mn[2])}],"max":[${f(mx[0])},${f(mx[1])},${f(mx[2])}]},""" +
            """{"bufferView":1,"componentType":5126,"count":$nv,"type":"VEC3"},""" +
            """{"bufferView":2,"componentType":5126,"count":$nv,"type":"VEC3"},""" +
            """{"bufferView":3,"componentType":5125,"count":${m.indices.size},"type":"SCALAR"}]}"""
        var jb = json.toByteArray(Charsets.UTF_8)
        val jPad = (4 - jb.size % 4) % 4
        jb = jb + ByteArray(jPad) { 0x20 }
        val bb = bin.array() // 長さは 4 の倍数（すべて 4 バイト単位）
        val total = 12 + 8 + jb.size + 8 + bb.size
        val head = ByteBuffer.allocate(12 + 8).order(ByteOrder.LITTLE_ENDIAN)
        head.putInt(0x46546C67).putInt(2).putInt(total).putInt(jb.size).putInt(0x4E4F534A)
        out.write(head.array()); out.write(jb)
        val bh = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(bb.size).putInt(0x004E4942)
        out.write(bh.array()); out.write(bb)
    }

    /**
     * テクスチャを貼った GLB（v0.67.0）。POSITION・NORMAL・TEXCOORD_0、色は PNG のテクスチャ（照明を当てない材質）。
     * アプリの中で見る用の頂点色は _COLOR（glTF の約束で他のビューアは無視する。COLOR_0 にするとテクスチャに掛け算される）
     */
    fun writeTexturedGlb(r: ScanTexture.Result, origin: FloatArray, out: OutputStream, generator: String = "MyFilmCamera") {
        val nv = r.vertexCount; val png = r.png()
        val posBytes = nv * 12; val nrmBytes = nv * 12; val colBytes = nv * 12; val uvBytes = nv * 8; val idxBytes = r.indices.size * 4
        val imgOff = posBytes + nrmBytes + colBytes + uvBytes + idxBytes
        val imgPad = (4 - png.size % 4) % 4
        // v0.108.0：透ける壁は 2 つ目のプリミティブ（半透明の材質）。先頭の並びは変えない（古い読み込みでも開ける）
        val cl = r.clear?.takeIf { it.triangleCount > 0 }; val cOff = imgOff + png.size + imgPad; val cp = (cl?.positions?.size ?: 0) * 4; val ci = (cl?.indices?.size ?: 0) * 4
        val bin = ByteBuffer.allocate(cOff + 2 * cp + ci).order(ByteOrder.LITTLE_ENDIAN)
        val mn = floatArrayOf(Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE); val mx = floatArrayOf(-Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
        for (v in 0 until nv) for (c in 0 until 3) { val x = r.positions[v * 3 + c] - origin[c]; bin.putFloat(x); if (x < mn[c]) mn[c] = x; if (x > mx[c]) mx[c] = x }
        if (nv == 0) { mn.fill(0f); mx.fill(0f) }
        for (x in r.normals) bin.putFloat(x)
        for (v in 0 until nv) { val c = r.colors[v]; bin.putFloat(srgbToLinear((c shr 16) and 255)); bin.putFloat(srgbToLinear((c shr 8) and 255)); bin.putFloat(srgbToLinear(c and 255)) }
        for (x in r.uvs) bin.putFloat(x)
        for (i in r.indices) bin.putInt(i)
        bin.put(png); repeat(imgPad) { bin.put(0) }
        val cn = floatArrayOf(Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE); val cx = floatArrayOf(-Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
        cl?.let { c -> for (i in c.positions.indices) { val x = c.positions[i] - origin[i % 3]; bin.putFloat(x); cn[i % 3] = minOf(cn[i % 3], x); cx[i % 3] = maxOf(cx[i % 3], x) }; for (x in c.normals) bin.putFloat(x); for (i in c.indices) bin.putInt(i) }
        val json = """{"asset":{"version":"2.0","generator":${q(generator)}},""" +
            """"extensionsUsed":["KHR_materials_unlit"],"scene":0,"scenes":[{"nodes":[0]}],"nodes":[{"mesh":0}],""" +
            """"materials":[{"pbrMetallicRoughness":{"baseColorTexture":{"index":0},"metallicFactor":0,"roughnessFactor":1},"extensions":{"KHR_materials_unlit":{}},${if (r.holes) "\"alphaMode\":\"MASK\",\"alphaCutoff\":0.5," else ""}"doubleSided":true}${if (cl == null) "" else """,{"name":"clear","pbrMetallicRoughness":{"baseColorFactor":[${r.clearTint.joinToString(",")}],"metallicFactor":0,"roughnessFactor":0.1},"alphaMode":"BLEND","doubleSided":true}"""}],""" +
            """"samplers":[{"magFilter":9729,"minFilter":9729,"wrapS":33071,"wrapT":33071}],"images":[{"bufferView":5,"mimeType":"image/png"}],"textures":[{"sampler":0,"source":0}],""" +
            """"meshes":[{"primitives":[{"attributes":{"POSITION":0,"NORMAL":1,"_COLOR":2,"TEXCOORD_0":3},"indices":4,"material":0,"mode":4}${if (cl == null) "" else """,{"attributes":{"POSITION":5,"NORMAL":6},"indices":7,"material":1,"mode":4}"""}]}],""" +
            """"buffers":[{"byteLength":${bin.capacity()}}],""" +
            """"bufferViews":[""" +
            """{"buffer":0,"byteOffset":0,"byteLength":$posBytes,"target":34962},""" +
            """{"buffer":0,"byteOffset":$posBytes,"byteLength":$nrmBytes,"target":34962},""" +
            """{"buffer":0,"byteOffset":${posBytes + nrmBytes},"byteLength":$colBytes,"target":34962},""" +
            """{"buffer":0,"byteOffset":${posBytes + nrmBytes + colBytes},"byteLength":$uvBytes,"target":34962},""" +
            """{"buffer":0,"byteOffset":${posBytes + nrmBytes + colBytes + uvBytes},"byteLength":$idxBytes,"target":34963},""" +
            """{"buffer":0,"byteOffset":$imgOff,"byteLength":${png.size}}${if (cl == null) "" else """,{"buffer":0,"byteOffset":$cOff,"byteLength":$cp,"target":34962},{"buffer":0,"byteOffset":${cOff + cp},"byteLength":$cp,"target":34962},{"buffer":0,"byteOffset":${cOff + 2 * cp},"byteLength":$ci,"target":34963}"""}],""" +
            """"accessors":[""" +
            """{"bufferView":0,"componentType":5126,"count":$nv,"type":"VEC3","min":[${f(mn[0])},${f(mn[1])},${f(mn[2])}],"max":[${f(mx[0])},${f(mx[1])},${f(mx[2])}]},""" +
            """{"bufferView":1,"componentType":5126,"count":$nv,"type":"VEC3"},""" +
            """{"bufferView":2,"componentType":5126,"count":$nv,"type":"VEC3"},""" +
            """{"bufferView":3,"componentType":5126,"count":$nv,"type":"VEC2"},""" +
            """{"bufferView":4,"componentType":5125,"count":${r.indices.size},"type":"SCALAR"}${if (cl == null) "" else """,{"bufferView":6,"componentType":5126,"count":${cl.vertexCount},"type":"VEC3","min":[${f(cn[0])},${f(cn[1])},${f(cn[2])}],"max":[${f(cx[0])},${f(cx[1])},${f(cx[2])}]},{"bufferView":7,"componentType":5126,"count":${cl.vertexCount},"type":"VEC3"},{"bufferView":8,"componentType":5125,"count":${cl.indices.size},"type":"SCALAR"}"""}]}"""
        var jb = json.toByteArray(Charsets.UTF_8)
        jb = jb + ByteArray((4 - jb.size % 4) % 4) { 0x20 }
        val bb = bin.array()
        val head = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
        head.putInt(0x46546C67).putInt(2).putInt(12 + 8 + jb.size + 8 + bb.size).putInt(jb.size).putInt(0x4E4F534A)
        out.write(head.array()); out.write(jb)
        out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(bb.size).putInt(0x004E4942).array()); out.write(bb)
    }

    fun writePly(m: Mesh, origin: FloatArray, out: OutputStream) {
        val nv = m.vertexCount
        val header = "ply\nformat binary_little_endian 1.0\ncomment MyFilmCamera 3D scan, meters, +Y up\n" +
            "element vertex $nv\nproperty float x\nproperty float y\nproperty float z\n" +
            "property float nx\nproperty float ny\nproperty float nz\n" +
            "property uchar red\nproperty uchar green\nproperty uchar blue\nproperty float quality\nend_header\n"
        out.write(header.toByteArray(Charsets.US_ASCII))
        val b = ByteBuffer.allocate(nv * 31).order(ByteOrder.LITTLE_ENDIAN)
        for (v in 0 until nv) {
            for (c in 0 until 3) b.putFloat(m.positions[v * 3 + c] - origin[c])
            for (c in 0 until 3) b.putFloat(m.normals[v * 3 + c])
            val col = m.colors[v]
            b.put(((col shr 16) and 255).toByte()); b.put(((col shr 8) and 255).toByte()); b.put((col and 255).toByte())
            b.putFloat(m.weights[v])
        }
        out.write(b.array())
    }

    fun metaJson(meta: ScanMeta): String {
        val s = StringBuilder()
        s.append("{\n")
        s.append("  \"format\": \"myfilmcamera-scan-1\",\n")
        s.append("  \"app\": ").append(q(meta.appVersion)).append(",\n")
        s.append("  \"target\": ").append(q(meta.target.name)).append(",\n")
        s.append("  \"units\": \"m\", \"up\": \"+Y\", \"camera\": \"x right, y down, z forward\",\n")
        s.append("  \"box\": {\"center\": ").append(arr(meta.boxCenter)).append(", \"size\": ").append(f(meta.boxSize)).append("},\n")
        s.append("  \"voxel\": ").append(f(meta.voxel)).append(",\n")
        s.append("  \"depthIntrinsics\": ").append(intr(meta.depthIntrinsics)).append(",\n")
        s.append("  \"colorIntrinsics\": ").append(meta.colorIntrinsics?.let { intr(it) } ?: "null").append(",\n")
        s.append("  \"frames\": [")
        meta.frames.forEachIndexed { i, fr ->
            if (i > 0) s.append(",")
            s.append("\n    {\"i\": ").append(i).append(", \"timeNs\": ").append(fr.timeNs)
                .append(", \"R\": ").append(arr(fr.pose.r)).append(", \"t\": ").append(arr(fr.pose.t))
                .append(", \"gravity\": ").append(arr(fr.gravity)).append(", \"exposureS\": ").append(f(fr.exposureS))
                .append(", \"blurPx\": ").append(f(fr.blurPx)).append(", \"gravityDeg\": ").append(f(fr.gravityDeg)).append("}")
        }
        s.append("\n  ],\n  \"photos\": [")
        meta.photos.forEachIndexed { i, p ->
            if (i > 0) s.append(",")
            s.append("\n    {\"file\": \"photos/%04d.jpg\", \"timeNs\": ".format(p.index)).append(p.timeNs)
                .append(", \"R\": ").append(arr(p.pose.r)).append(", \"t\": ").append(arr(p.pose.t))
                .append(", \"exposureS\": ").append(f(p.exposureS)).append(", \"blurPx\": ").append(f(p.blurPx)).append(", \"focusD\": ").append(f(p.focusD)).append(", \"segment\": ").append(p.segment).append("}")
        }
        s.append("\n  ]\n}\n")
        return s.toString()
    }

    fun glbBytes(m: Mesh, origin: FloatArray) = ByteArrayOutputStream().also { writeGlb(m, origin, it) }.toByteArray()

    private fun intr(k: Intrinsics) = "{\"fx\": ${f(k.fx)}, \"fy\": ${f(k.fy)}, \"cx\": ${f(k.cx)}, \"cy\": ${f(k.cy)}, " +
        "\"width\": ${k.width}, \"height\": ${k.height}, \"centerOffset\": ${f(k.centerOffset)}}"
    private fun arr(a: FloatArray) = a.joinToString(", ", "[", "]") { f(it) }
    private fun f(x: Float) = if (x.isFinite()) x.toString() else "null"
    private fun q(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    internal fun srgbToLinear(c: Int): Float {
        val x = c / 255f
        return if (x <= 0.04045f) x / 12.92f else ((x + 0.055f) / 1.055f).toDouble().pow(2.4).toFloat()
    }
}
