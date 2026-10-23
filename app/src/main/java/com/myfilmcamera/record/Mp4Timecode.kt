package com.myfilmcamera.record

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/**
 * MP4 にタイムコードトラック（QuickTime 互換の tmcd）を書き足す・読み出す。
 * MediaRecorder / MediaMuxer はタイムコードを書けないため、録画を閉じたあとでファイルを直接直す。
 *
 * 書き方（ffmpeg の -timecode と同じ構成）：
 *  - 開始フレーム番号（4バイト）を新しい mdat に置く
 *  - moov に tmcd トラックを足し、映像トラックに tref(tmcd) を足す
 *  - moov がファイルの末尾にあれば、その場所から書き直す（既存の mdat の位置は変わらない）。
 *    先頭にあれば、古い moov を free に変えて、末尾に新しい mdat と moov を足す。
 * どちらの場合も既存の映像・音声のデータは動かさないので、各トラックのオフセットはそのまま使える。
 */
object Mp4Timecode {

    /** ファイルを位置指定で読み書きする口（端末では FileDescriptor、テストでは RandomAccessFile） */
    interface Io {
        fun size(): Long
        fun read(pos: Long, n: Int): ByteArray
        fun write(pos: Long, data: ByteArray)
        fun truncate(length: Long)
    }

    /**
     * タイムコードを書き足す。
     * @param startFrames 開始タイムコード（00:00:00:00 からのフレーム数）
     * @param fps 1秒あたりのフレーム数（整数。ノンドロップ）
     * @return 動画の長さ [フレーム]。書けなかったら null
     */
    fun write(io: Io, startFrames: Long, fps: Int): Long? {
        val top = topLevel(io)
        val moovIdx = top.indexOfFirst { it.type == "moov" }
        if (moovIdx < 0) return null
        val moov = top[moovIdx]
        if (moov.size > MAX_MOOV) return null
        val moovBytes = io.read(moov.start, moov.size.toInt())
        val kids = children(moovBytes, moov.header, moovBytes.size)

        if (kids.any { it.type == "trak" && handler(moovBytes, it) == "tmcd" }) return null
        val mvhd = kids.firstOrNull { it.type == "mvhd" } ?: return null
        val video = kids.firstOrNull { it.type == "trak" && handler(moovBytes, it) == "vide" } ?: return null

        // mvhd：時間の単位・長さ・次のトラック番号
        val mv = ByteBuffer.wrap(moovBytes)
        val body = mvhd.start + mvhd.header
        val version = moovBytes[body].toInt()
        val timescale: Long
        val duration: Long
        val nextIdPos: Int
        if (version == 1) {
            timescale = mv.getInt(body + 20).toUInt().toLong()
            duration = mv.getLong(body + 24)
            nextIdPos = body + 108
        } else {
            timescale = mv.getInt(body + 12).toUInt().toLong()
            duration = mv.getInt(body + 16).toUInt().toLong()
            nextIdPos = body + 96
        }
        if (timescale <= 0) return null
        val trackId = mv.getInt(nextIdPos)
        val durFrames = maxOf(1L, Math.round(duration.toDouble() / timescale * fps))

        // 置き場所：moov の後ろに free / skip しかなければ moov の位置から書き直す
        val tailIsMoov = top.drop(moovIdx + 1).all { it.type == "free" || it.type == "skip" }
        val writePos = if (tailIsMoov) moov.start else io.size()
        val sampleOffset = writePos + 8

        val tmcdTrak = tmcdTrak(trackId, duration, fps, durFrames, sampleOffset)

        // 新しい moov を組み立てる
        val out = ByteArrayOutputStream()
        for (k in kids) {
            when {
                k === mvhd -> {
                    val copy = moovBytes.copyOfRange(k.start, k.end)
                    ByteBuffer.wrap(copy).putInt(nextIdPos - k.start, trackId + 1)
                    out.write(copy)
                }
                k === video -> out.write(withTref(moovBytes, k, trackId))
                else -> out.write(moovBytes, k.start, k.end - k.start)
            }
            // 最後のトラックの直後に tmcd トラックを入れる
            if (k === kids.last { it.type == "trak" }) out.write(tmcdTrak)
        }
        val newMoov = box("moov", out.toByteArray())

        val mdat = ByteBuffer.allocate(12).putInt(12).put("mdat".toByteArray()).putInt(startFrames.toInt()).array()
        if (!tailIsMoov) io.write(moov.start + 4, "free".toByteArray())
        io.write(writePos, mdat + newMoov)
        if (tailIsMoov) io.truncate(writePos + mdat.size + newMoov.size)
        return durFrames
    }

    /**
     * MOV（QuickTime）として扱われるよう、ftyp の印を 'qt  ' に書き換える（大きさは変えない）。
     * 箱の並びは MP4 と QuickTime で共通なので、中身はそのまま読める。
     */
    fun markQuickTime(io: Io): Boolean {
        val ftyp = topLevel(io).firstOrNull { it.type == "ftyp" } ?: return false
        val body = ftyp.start + ftyp.header
        val n = ((ftyp.size - ftyp.header - 8) / 4).toInt()
        val b = ByteBuffer.allocate(8 + 4 * n)
        b.put("qt  ".toByteArray()); b.putInt(0x20050300)
        repeat(n) { b.put("qt  ".toByteArray()) }
        io.write(body, b.array())
        return true
    }

    /** 書いてあるタイムコードを読む：(開始フレーム, fps)。なければ null */
    fun read(io: Io): Pair<Long, Int>? {
        val moov = topLevel(io).firstOrNull { it.type == "moov" } ?: return null
        if (moov.size > MAX_MOOV) return null
        val b = io.read(moov.start, moov.size.toInt())
        val trak = children(b, moov.header, b.size).firstOrNull { it.type == "trak" && handler(b, it) == "tmcd" } ?: return null
        val stbl = path(b, trak, "mdia", "minf", "stbl") ?: return null
        val kids = children(b, stbl.start + stbl.header, stbl.end)
        val stsd = kids.firstOrNull { it.type == "stsd" } ?: return null
        // stsd：fullbox(4) + 個数(4) + 項目（大きさ4・種類4・予約6・参照2・予約4・フラグ4・時間単位4・1コマ4・コマ数1）
        val entry = stsd.start + stsd.header + 8
        val bb = ByteBuffer.wrap(b)
        val fps = (b[entry + 32].toInt() and 0xFF).takeIf { it > 0 } ?: return null
        val offset = kids.firstOrNull { it.type == "stco" }?.let { bb.getInt(it.start + it.header + 8).toUInt().toLong() }
            ?: kids.firstOrNull { it.type == "co64" }?.let { bb.getLong(it.start + it.header + 8) }
            ?: return null
        val start = ByteBuffer.wrap(io.read(offset, 4)).getInt().toUInt().toLong()
        return start to fps
    }

    // ------------------------------------------------------------ 組み立て

    private fun tmcdTrak(trackId: Int, movieDuration: Long, fps: Int, durFrames: Long, sampleOffset: Long): ByteArray {
        val tkhd = fullBox("tkhd", 0, 0x2, Buf().apply {
            u32(0); u32(0); u32(trackId.toLong()); u32(0); u32(movieDuration.coerceAtMost(0xFFFFFFFFL))
            u32(0); u32(0); u16(0); u16(0); u16(0); u16(0)
            matrix(); u32(0); u32(0)
        }.bytes())
        val mdhd = fullBox("mdhd", 0, 0, Buf().apply {
            u32(0); u32(0); u32(fps.toLong()); u32(durFrames.coerceAtMost(0xFFFFFFFFL)); u16(0x55C4); u16(0)
        }.bytes())
        val hdlr = fullBox("hdlr", 0, 0, Buf().apply {
            u32(0); raw("tmcd"); u32(0); u32(0); u32(0); raw("TimeCodeHandler"); u8(0)
        }.bytes())
        val nmhd = fullBox("nmhd", 0, 0, ByteArray(0))
        val dinf = box("dinf", fullBox("dref", 0, 0, Buf().apply { u32(1) }.bytes() + fullBox("url ", 0, 1, ByteArray(0))))
        val entry = box("tmcd", Buf().apply {
            repeat(6) { u8(0) }; u16(1)          // 予約・データ参照
            u32(0)                               // 予約
            u32(0)                               // フラグ（ノンドロップ）
            u32(fps.toLong()); u32(1); u8(fps); u8(0)
            u16(0)
        }.bytes())
        val stsd = fullBox("stsd", 0, 0, Buf().apply { u32(1) }.bytes() + entry)
        val stts = fullBox("stts", 0, 0, Buf().apply { u32(1); u32(1); u32(durFrames.coerceAtMost(0xFFFFFFFFL)) }.bytes())
        val stsc = fullBox("stsc", 0, 0, Buf().apply { u32(1); u32(1); u32(1); u32(1) }.bytes())
        val stsz = fullBox("stsz", 0, 0, Buf().apply { u32(4); u32(1) }.bytes())
        val chunk = if (sampleOffset > 0xFFFFFFFFL) fullBox("co64", 0, 0, Buf().apply { u32(1); u64(sampleOffset) }.bytes())
            else fullBox("stco", 0, 0, Buf().apply { u32(1); u32(sampleOffset) }.bytes())
        val stbl = box("stbl", stsd + stts + stsc + stsz + chunk)
        val minf = box("minf", nmhd + dinf + stbl)
        val mdia = box("mdia", mdhd + hdlr + minf)
        return box("trak", tkhd + mdia)
    }

    /** 映像トラックに tref(tmcd → trackId) を足す（tkhd の直後） */
    private fun withTref(b: ByteArray, trak: Node, trackId: Int): ByteArray {
        val kids = children(b, trak.start + trak.header, trak.end)
        val out = ByteArrayOutputStream()
        for (k in kids) {
            if (k.type == "tref") continue
            out.write(b, k.start, k.end - k.start)
            if (k.type == "tkhd") out.write(box("tref", box("tmcd", Buf().apply { u32(trackId.toLong()) }.bytes())))
        }
        return box("trak", out.toByteArray())
    }

    // ------------------------------------------------------------ 箱の読み取り

    private class Top(val type: String, val start: Long, val header: Int, val size: Long)
    private class Node(val type: String, val start: Int, val header: Int, val end: Int)

    private fun topLevel(io: Io): List<Top> {
        val list = ArrayList<Top>()
        val total = io.size()
        var pos = 0L
        while (pos + 8 <= total) {
            val h = ByteBuffer.wrap(io.read(pos, 8))
            var size = h.getInt(0).toUInt().toLong()
            val type = String(io.read(pos + 4, 4), Charsets.ISO_8859_1)
            var header = 8
            if (size == 1L) { size = ByteBuffer.wrap(io.read(pos + 8, 8)).getLong(); header = 16 }
            if (size == 0L) size = total - pos
            if (size < header || pos + size > total) break
            list += Top(type, pos, header, size)
            pos += size
        }
        return list
    }

    private fun children(b: ByteArray, from: Int, to: Int): List<Node> {
        val list = ArrayList<Node>()
        val bb = ByteBuffer.wrap(b)
        var p = from
        while (p + 8 <= to) {
            var size = bb.getInt(p).toUInt().toLong()
            val type = String(b, p + 4, 4, Charsets.ISO_8859_1)
            var header = 8
            if (size == 1L) { size = bb.getLong(p + 8); header = 16 }
            if (size == 0L) size = (to - p).toLong()
            if (size < header || p + size > to) break
            list += Node(type, p, header, (p + size).toInt())
            p += size.toInt()
        }
        return list
    }

    private fun path(b: ByteArray, from: Node, vararg types: String): Node? {
        var cur = from
        for (t in types) cur = children(b, cur.start + cur.header, cur.end).firstOrNull { it.type == t } ?: return null
        return cur
    }

    /** トラックの種類（hdlr の handler_type）：vide / soun / tmcd など */
    private fun handler(b: ByteArray, trak: Node): String? {
        val hdlr = path(b, trak, "mdia", "hdlr") ?: return null
        val p = hdlr.start + hdlr.header + 8
        return if (p + 4 <= hdlr.end) String(b, p, 4, Charsets.ISO_8859_1) else null
    }

    // ------------------------------------------------------------ 書き出し

    private class Buf {
        private val o = ByteArrayOutputStream()
        fun u8(v: Int) = o.write(v and 0xFF)
        fun u16(v: Int) { u8(v shr 8); u8(v) }
        fun u32(v: Long) { u16((v shr 16).toInt()); u16(v.toInt()) }
        fun u64(v: Long) { u32(v ushr 32); u32(v and 0xFFFFFFFFL) }
        fun raw(s: String) = o.write(s.toByteArray(Charsets.ISO_8859_1))
        fun matrix() { u32(0x10000); u32(0); u32(0); u32(0); u32(0x10000); u32(0); u32(0); u32(0); u32(0x40000000) }
        fun bytes(): ByteArray = o.toByteArray()
    }

    private fun box(type: String, body: ByteArray): ByteArray =
        Buf().apply { u32((8 + body.size).toLong()); raw(type) }.bytes() + body

    private fun fullBox(type: String, version: Int, flags: Int, body: ByteArray): ByteArray =
        box(type, Buf().apply { u8(version); u8(flags shr 16); u16(flags) }.bytes() + body)

    private const val MAX_MOOV = 64L * 1024 * 1024
}
