package com.myfilmcamera.record

import java.nio.ByteBuffer

/**
 * 動画にノイズリダクションの記録（CSV）を埋め込む・読み出す。
 * ファイルの末尾に独自の uuid 箱（最上位）を足すだけなので、既存の映像・音声・moov の位置は動かさず、
 * 再生ソフトは知らない箱として読み飛ばす。動画1本を送れば記録も一緒に届く。
 *
 * 箱：大きさ(4) 'uuid' 識別子(16) 本文（UTF-8 の CSV）
 */
object Mp4NrMeta {
    /** 識別子（"MyFilmCamNRmeta1" の16バイト） */
    private val ID = "MyFilmCamNRmeta1".toByteArray(Charsets.US_ASCII)

    /** 末尾に記録を足す。タイムコードなど moov を書き直す処理の後に呼ぶ */
    fun append(io: Mp4Timecode.Io, csv: String) {
        val body = csv.toByteArray(Charsets.UTF_8)
        val size = 8 + ID.size + body.size
        val head = ByteBuffer.allocate(8).putInt(size).put("uuid".toByteArray(Charsets.US_ASCII)).array()
        io.write(io.size(), head + ID + body)
    }

    /** 埋め込んである記録を読む。なければ null */
    fun read(io: Mp4Timecode.Io): String? {
        val total = io.size()
        var pos = 0L
        while (pos + 8 <= total) {
            val h = ByteBuffer.wrap(io.read(pos, 8))
            var size = h.getInt(0).toUInt().toLong()
            val type = String(io.read(pos + 4, 4), Charsets.US_ASCII)
            var header = 8
            if (size == 1L) { size = ByteBuffer.wrap(io.read(pos + 8, 8)).getLong(); header = 16 }
            if (size == 0L) size = total - pos
            if (size < header || pos + size > total) return null
            if (type == "uuid" && size >= header + ID.size && size < MAX_BYTES) {
                if (io.read(pos + header, ID.size).contentEquals(ID)) {
                    val n = (size - header - ID.size).toInt()
                    return String(io.read(pos + header + ID.size, n), Charsets.UTF_8)
                }
            }
            pos += size
        }
        return null
    }

    /**
     * 切り出し用：[startS, endS] の行だけ残し、時刻を startS 起点に直す。
     * 時刻は各行の 2 列目（1 列目は行の種類）。# の行と見出しはそのまま
     */
    fun slice(csv: String, startS: Double, endS: Double): String = buildString {
        for (line in csv.lineSequence()) {
            if (line.isEmpty()) continue
            if (line.startsWith("#") || line.startsWith("kind")) { append(line).append('\n'); continue }
            val cols = line.split(',')
            val t = cols.getOrNull(1)?.toDoubleOrNull() ?: continue
            if (t < startS - 0.5 || t > endS + 0.5) continue
            append(cols[0]).append(',').append(String.format(java.util.Locale.US, "%.3f", t - startS))
            for (i in 2 until cols.size) append(',').append(cols[i])
            append('\n')
        }
    }

    private const val MAX_BYTES = 16L * 1024 * 1024
}
