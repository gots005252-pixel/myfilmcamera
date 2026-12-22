package com.myfilmcamera.scan3d

import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.media.Image
import java.io.OutputStream

/**
 * v0.100.0：YUV_420_888 の写し。作るとき（GL・カメラのスレッド）は面ごとにまとめて写すだけで、すぐ Image を閉じられる。
 * 1 画素ずつの並べ替え（NV21）は、色が要るスレッドが初めて読むときに行う。
 */
class YuvCopy(img: Image) {
    val w = img.width; val h = img.height
    /** 先頭の w×h が輝度。その後ろ（VU）は nv21 を読むまで空 */
    val y = ByteArray(w * h * 3 / 2)
    private val ur = img.planes[1].rowStride; private val up = img.planes[1].pixelStride
    private val vr = img.planes[2].rowStride; private val vp = img.planes[2].pixelStride
    private var u: ByteArray? = bytes(img.planes[1])
    private var v: ByteArray? = bytes(img.planes[2])

    init {
        val p = img.planes[0]; val b = p.buffer
        if (p.pixelStride == 1) for (r in 0 until h) { b.position(r * p.rowStride); b.get(y, r * w, w) }
        else for (r in 0 until h) for (c in 0 until w) y[r * w + c] = b.get(r * p.rowStride + c * p.pixelStride)
    }

    private fun bytes(p: Image.Plane): ByteArray { val b = p.buffer; b.rewind(); return ByteArray(b.remaining()).also { b.get(it) } }

    val nv21: ByteArray by lazy {
        val us = u!!; val vs = v!!; var o = w * h
        for (r in 0 until h / 2) for (c in 0 until w / 2) { y[o++] = vs[r * vr + c * vp]; y[o++] = us[r * ur + c * up] }
        u = null; v = null
        y
    }

    fun jpeg(out: OutputStream) { YuvImage(nv21, ImageFormat.NV21, w, h, null).compressToJpeg(Rect(0, 0, w, h), 92, out) }
}
