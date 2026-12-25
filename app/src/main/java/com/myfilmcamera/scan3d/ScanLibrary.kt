package com.myfilmcamera.scan3d

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import com.myfilmcamera.save.MediaFiles
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.pow

/** 保存したスキャン（Documents/MyFilmCamera/Scan_<日時>/model.glb）の一覧と読み込み */
object ScanLibrary {
    class Item(val name: String, val uri: Uri)

    /** 新しい順。このアプリが保存したものだけが見える */
    fun list(context: Context, max: Int = 30): List<Item> {
        val out = ArrayList<Item>()
        val col = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val proj = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.RELATIVE_PATH)
        val sel = "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?"
        val args = arrayOf("model.glb", MediaFiles.DOC_DIR + "/Scan_%")
        context.contentResolver.query(col, proj, sel, args, "${MediaStore.MediaColumns.DATE_ADDED} DESC")?.use { c ->
            while (c.moveToNext() && out.size < max) {
                val id = c.getLong(0)
                val rel = c.getString(1) ?: ""
                out += Item(rel.trimEnd('/').substringAfterLast('/'), ContentUris.withAppendedId(col, id))
            }
        }
        return out
    }

    fun load(context: Context, uri: Uri): Pair<Mesh, ViewTex?> {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("開けません")
        return parseGlb(bytes)
    }

    /**
     * ScanExport.writeGlb が書いた形（POSITION・NORMAL・COLOR_0 が float VEC3、indices が uint32）を読む。
     * 色は線形で入っているので sRGB に戻す。
     */
    fun parseGlb(bytes: ByteArray): Pair<Mesh, ViewTex?> {
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(b.getInt(0) == 0x46546C67) { "GLB ではありません" }
        val jl = b.getInt(12)
        val json = org.json.JSONObject(String(bytes, 20, jl, Charsets.UTF_8))
        val binStart = 20 + jl + 8
        val views = json.getJSONArray("bufferViews")
        val acc = json.getJSONArray("accessors")
        val prim = json.getJSONArray("meshes").getJSONObject(0).getJSONArray("primitives").getJSONObject(0)
        val attrs = prim.getJSONObject("attributes")
        fun floats(ai: Int, comps: Int = 3): FloatArray {
            val a = acc.getJSONObject(ai); val v = views.getJSONObject(a.getInt("bufferView"))
            val n = a.getInt("count") * comps; val off = binStart + v.optInt("byteOffset", 0)
            return FloatArray(n) { b.getFloat(off + it * 4) }
        }
        val pos = floats(attrs.getInt("POSITION"))
        val nrm = if (attrs.has("NORMAL")) floats(attrs.getInt("NORMAL")) else FloatArray(pos.size)
        val nv = pos.size / 3
        val colors = IntArray(nv) { 0x808080 }
        val colKey = if (attrs.has("COLOR_0")) "COLOR_0" else "_COLOR" // v0.67.0 のテクスチャ付きは _COLOR
        if (attrs.has(colKey)) {
            val c = floats(attrs.getInt(colKey))
            fun s(x: Float) = ((if (x <= 0.0031308f) x * 12.92f else 1.055f * x.toDouble().pow(1 / 2.4).toFloat() - 0.055f) * 255 + 0.5f).toInt().coerceIn(0, 255)
            for (i in 0 until nv) colors[i] = (s(c[i * 3]) shl 16) or (s(c[i * 3 + 1]) shl 8) or s(c[i * 3 + 2])
        }
        val ia = acc.getJSONObject(prim.getInt("indices")); val iv = views.getJSONObject(ia.getInt("bufferView"))
        val ioff = binStart + iv.optInt("byteOffset", 0)
        val idx = IntArray(ia.getInt("count")) { b.getInt(ioff + it * 4) }
        // v0.70.0：写真を貼った GLB（TEXCOORD_0＋PNG）ならテクスチャも読む。読めなければ頂点色で見せる
        val tex = runCatching {
            if (!attrs.has("TEXCOORD_0") || !json.has("images")) return@runCatching null
            val uv = floats(attrs.getInt("TEXCOORD_0"), 2)
            val iv2 = views.getJSONObject(json.getJSONArray("images").getJSONObject(0).getInt("bufferView"))
            val bmp = android.graphics.BitmapFactory.decodeByteArray(bytes, binStart + iv2.optInt("byteOffset", 0), iv2.getInt("byteLength")) ?: return@runCatching null
            val px = IntArray(bmp.width * bmp.height); bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height); for (i in px.indices) if (px[i] ushr 24 < 128) px[i] = (ScanVeil.HOLE shl 24) or (px[i] and 0xFFFFFF)
            val t = ViewTex(uv, px, bmp.width, bmp.height); bmp.recycle()
            // v0.108.0：透ける壁（2 つ目のプリミティブ）
            runCatching { val ps = json.getJSONArray("meshes").getJSONObject(0).getJSONArray("primitives"); if (ps.length() > 1) { val q = ps.getJSONObject(1); val at = q.getJSONObject("attributes"); val cp = floats(at.getInt("POSITION")); val ca = acc.getJSONObject(q.getInt("indices")); val co = binStart + views.getJSONObject(ca.getInt("bufferView")).optInt("byteOffset", 0)
                runCatching { val c = json.getJSONArray("materials").getJSONObject(q.getInt("material")).getJSONObject("pbrMetallicRoughness").getJSONArray("baseColorFactor"); t.clearTint = FloatArray(4) { c.getDouble(it).toFloat() } }; t.clear = Mesh(cp, floats(at.getInt("NORMAL")), IntArray(cp.size / 3), FloatArray(cp.size / 3), IntArray(ca.getInt("count")) { b.getInt(co + it * 4) }) } }
            t
        }.getOrNull()
        return Mesh(pos, nrm, colors, FloatArray(nv), idx) to tex
    }
}
