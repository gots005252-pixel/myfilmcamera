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

    /** moov を書き直す途中で失敗したら（空き容量不足など）元に戻す。戻さないと動画全体が再生できなくなる */
    private inline fun <T> keepingMoov(io: Io, block: () -> T): T {
        val top = topLevel(io)
        val i = top.indexOfFirst { it.type == "moov" }
        val moov = top.getOrNull(i)?.takeIf { it.size <= MAX_MOOV } ?: return block()
        val bytes = io.read(moov.start, moov.size.toInt())
        val atEnd = top.drop(i + 1).all { it.type == "free" || it.type == "skip" }
        val size = io.size()
        try {
            return block()
        } catch (e: Throwable) {
            runCatching {
                // 末尾の moov は上書きされているので書き戻す。前にある moov は印を戻し、足した分を切る
                if (atEnd) { io.truncate(moov.start); io.write(moov.start, bytes) }
                else { io.truncate(size); io.write(moov.start + 4, "moov".toByteArray()) }
            }
            throw e
        }
    }

    /**
     * タイムコードを書き足す。
     * @param startFrames 開始タイムコード（00:00:00:00 からのフレーム数）
     * @param fps 1秒あたりのフレーム数（整数。ノンドロップ）
     * @return 動画の長さ [フレーム]。書けなかったら null
     */
    fun write(io: Io, startFrames: Long, fps: Int): Long? = keepingMoov(io) { writeTimecode(io, startFrames, fps) }

    private fun writeTimecode(io: Io, startFrames: Long, fps: Int): Long? {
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


    // ------------------------------------------------------------ 無圧縮の音声（MOV）

    /** 書き足した無圧縮の音声トラックの中身の並び（読み出し・切り出し用） */
    class Lpcm(val rate: Int, val channels: Int, val bytesPerFrame: Int, val frames: Long,
               /** チャンク（ファイル上の位置, フレーム数）。並び順 */
               val chunks: List<Pair<Long, Int>>,
               /** 32bit 浮動小数点（false = 24bit 整数） */
               val float: Boolean = false)

    /**
     * 無圧縮の音声トラック（24bit・リトルエンディアン、QuickTime の lpcm v2）を書き足す。
     * 業務用カメラの MOV と同じ形なので、Premiere Pro・DaVinci Resolve・Final Cut Pro でそのまま扱える。
     * 長さは動画（mvhd）より長ければ動画の長さで切る。
     * @param totalFrames 書きたいフレーム数
     * @param source (先頭からのフレーム位置, フレーム数) → その分のバイト列（フレーム数 × チャンネル数 × 3）
     * @return 書いたフレーム数。書けなければ null
     */
    fun appendLpcm(io: Io, rate: Int, channels: Int, totalFrames: Long, enabled: Boolean = true, float32: Boolean = false,
                   source: (Long, Int) -> ByteArray): Long? =
        keepingMoov(io) { addLpcm(io, rate, channels, totalFrames, enabled, float32, source) }

    private fun addLpcm(io: Io, rate: Int, channels: Int, totalFrames: Long, enabled: Boolean, float32: Boolean,
                        source: (Long, Int) -> ByteArray): Long? {
        val top = topLevel(io)
        val moovIdx = top.indexOfFirst { it.type == "moov" }
        if (moovIdx < 0) return null
        val moov = top[moovIdx]
        if (moov.size > MAX_MOOV) return null
        val moovBytes = io.read(moov.start, moov.size.toInt())
        val kids = children(moovBytes, moov.header, moovBytes.size)
        val mvhd = kids.firstOrNull { it.type == "mvhd" } ?: return null
        val mv = ByteBuffer.wrap(moovBytes)
        val body = mvhd.start + mvhd.header
        val v1 = moovBytes[body].toInt() == 1
        val timescale = (if (v1) mv.getInt(body + 20) else mv.getInt(body + 12)).toUInt().toLong()
        val duration = if (v1) mv.getLong(body + 24) else mv.getInt(body + 16).toUInt().toLong()
        val nextIdPos = if (v1) body + 108 else body + 96
        if (timescale <= 0) return null
        val trackId = mv.getInt(nextIdPos)
        val movieFrames = if (duration > 0) duration * rate / timescale else Long.MAX_VALUE
        val frames = minOf(totalFrames, movieFrames)
        if (frames <= 0) return null
        val bpf = channels * (if (float32) 4 else 3)

        val tailIsMoov = top.drop(moovIdx + 1).all { it.type == "free" || it.type == "skip" }
        val writePos = if (tailIsMoov) moov.start else io.size()
        if (!tailIsMoov) io.write(moov.start + 4, "free".toByteArray())
        // 新しい mdat（大きくなるので 64bit の大きさで書く）
        val dataStart = writePos + 16
        io.write(writePos, Buf().apply { u32(1); raw("mdat"); u64(16 + frames * bpf) }.bytes())
        var f = 0L
        while (f < frames) {
            val n = minOf(COPY_FRAMES.toLong(), frames - f).toInt()
            val b = source(f, n)
            require(b.size == n * bpf) { "音声の長さが合いません" }
            io.write(dataStart + f * bpf, b)
            f += n
        }
        val nChunks = ((frames + CHUNK_FRAMES - 1) / CHUNK_FRAMES).toInt()
        val offsets = LongArray(nChunks) { dataStart + it.toLong() * CHUNK_FRAMES * bpf }
        val lastFrames = (frames - (nChunks - 1).toLong() * CHUNK_FRAMES).toInt()
        val trak = lpcmTrak(trackId, frames * timescale / rate, rate, channels, frames, offsets, lastFrames, enabled, float32)

        val out = ByteArrayOutputStream()
        val lastTrak = kids.lastOrNull { it.type == "trak" }
        for (k in kids) {
            if (k === mvhd) {
                val copy = moovBytes.copyOfRange(k.start, k.end)
                ByteBuffer.wrap(copy).putInt(nextIdPos - k.start, trackId + 1)
                out.write(copy)
            } else out.write(moovBytes, k.start, k.end - k.start)
            if (k === lastTrak) out.write(trak)
        }
        if (lastTrak == null) out.write(trak)
        val newMoov = box("moov", out.toByteArray())
        val moovPos = dataStart + frames * bpf
        io.write(moovPos, newMoov)
        io.truncate(moovPos + newMoov.size)
        return frames
    }

    /** 無圧縮の音声トラック（lpcm）があれば、最初の（再生される）トラックの並びを返す */
    fun readLpcm(io: Io): Lpcm? = readLpcmAll(io).firstOrNull()

    /** 無圧縮の音声トラック（lpcm）をすべて、ファイルの並び順で返す（主＝処理後、副＝処理前） */
    fun readLpcmAll(io: Io): List<Lpcm> {
        val list = ArrayList<Lpcm>()
        val moov = topLevel(io).firstOrNull { it.type == "moov" } ?: return list
        if (moov.size > MAX_MOOV) return list
        val b = io.read(moov.start, moov.size.toInt())
        val bb = ByteBuffer.wrap(b)
        for (trak in children(b, moov.header, b.size).filter { it.type == "trak" && handler(b, it) == "soun" }) {
            val stbl = path(b, trak, "mdia", "minf", "stbl") ?: continue
            val kids = children(b, stbl.start + stbl.header, stbl.end)
            val stsd = kids.firstOrNull { it.type == "stsd" } ?: continue
            val e = stsd.start + stsd.header + 8
            if (e + 72 > stsd.end || String(b, e + 4, 4, Charsets.ISO_8859_1) != "lpcm") continue
            if (bb.getShort(e + 16).toInt() != 2) continue
            val rate = java.lang.Double.longBitsToDouble(bb.getLong(e + 40)).toInt()
            val channels = bb.getInt(e + 48)
            val bits = bb.getInt(e + 56)
            val bpf = bb.getInt(e + 64)
            val flags = bb.getInt(e + 60)
            val isFloat = (flags and 1) != 0
            if (rate <= 0 || channels <= 0) continue
            if (!(bits == 24 && !isFloat && bpf == channels * 3) && !(bits == 32 && isFloat && bpf == channels * 4)) continue
            val offsets: LongArray = kids.firstOrNull { it.type == "co64" }?.let { c ->
                val n = bb.getInt(c.start + c.header + 4)
                LongArray(n) { bb.getLong(c.start + c.header + 8 + it * 8) }
            } ?: kids.firstOrNull { it.type == "stco" }?.let { c ->
                val n = bb.getInt(c.start + c.header + 4)
                LongArray(n) { bb.getInt(c.start + c.header + 8 + it * 4).toUInt().toLong() }
            } ?: continue
            val stsc = kids.firstOrNull { it.type == "stsc" } ?: continue
            val nE = bb.getInt(stsc.start + stsc.header + 4)
            val firsts = IntArray(nE) { bb.getInt(stsc.start + stsc.header + 8 + it * 12) }
            val per = IntArray(nE) { bb.getInt(stsc.start + stsc.header + 12 + it * 12) }
            val chunks = ArrayList<Pair<Long, Int>>(offsets.size)
            var total = 0L
            for (i in offsets.indices) {
                val k = (nE - 1 downTo 0).firstOrNull { firsts[it] <= i + 1 } ?: 0
                chunks += offsets[i] to per[k]
                total += per[k]
            }
            list += Lpcm(rate, channels, bpf, total, chunks, isFloat)
        }
        return list
    }

    /** readLpcm の並びから、(フレーム位置, フレーム数) のバイト列を読む口を作る */
    fun lpcmReader(io: Io, l: Lpcm): (Long, Int) -> ByteArray {
        val starts = LongArray(l.chunks.size)
        var acc = 0L
        for (i in l.chunks.indices) { starts[i] = acc; acc += l.chunks[i].second }
        return { from, n ->
            val out = ByteArray(n * l.bytesPerFrame)
            var done = 0
            var i = starts.indexOfLast { it <= from }.coerceAtLeast(0)
            while (done < n && i < l.chunks.size) {
                val (off, cf) = l.chunks[i]
                val inChunk = (from + done - starts[i]).coerceAtLeast(0L)
                val take = minOf((cf - inChunk).toInt(), n - done)
                if (take > 0) {
                    val bytes = io.read(off + inChunk * l.bytesPerFrame, take * l.bytesPerFrame)
                    System.arraycopy(bytes, 0, out, done * l.bytesPerFrame, bytes.size)
                    done += take
                }
                i++
            }
            out
        }
    }

    private fun lpcmTrak(trackId: Int, movieDuration: Long, rate: Int, channels: Int, frames: Long, offsets: LongArray, lastFrames: Int,
                         enabled: Boolean, float32: Boolean = false): ByteArray {
        val bpf = channels * (if (float32) 4 else 3)
        val tkhd = soundTkhd(trackId, movieDuration, enabled)
        val mdhd = fullBox("mdhd", 0, 0, Buf().apply {
            u32(0); u32(0); u32(rate.toLong()); u32(frames.coerceAtMost(0xFFFFFFFFL)); u16(0x55C4); u16(0)
        }.bytes())
        val hdlr = fullBox("hdlr", 0, 0, Buf().apply {
            u32(0); raw("soun"); u32(0); u32(0); u32(0); raw("SoundHandler"); u8(0)
        }.bytes())
        val smhd = fullBox("smhd", 0, 0, Buf().apply { u16(0); u16(0) }.bytes())
        val dinf = box("dinf", fullBox("dref", 0, 0, Buf().apply { u32(1) }.bytes() + fullBox("url ", 0, 1, ByteArray(0))))
        // QuickTime のサウンド記述 v2（Apple の仕様どおり。72バイト）
        val entry = box("lpcm", Buf().apply {
            repeat(6) { u8(0) }; u16(1)                   // 予約・データ参照
            u16(2); u16(0); u32(0)                        // 版 2・改訂・ベンダー
            u16(3); u16(16); u16(0xFFFE); u16(0); u32(0x10000)
            u32(72)                                       // この記述の大きさ
            u64(java.lang.Double.doubleToRawLongBits(rate.toDouble()))
            u32(channels.toLong())
            u32(0x7F000000)
            u32(if (float32) 32 else 24)                  // 1サンプルのビット数
            u32(if (float32) 0x09 else 0x0C)              // 浮動小数点・詰めて／符号付き整数・詰めて（リトルエンディアン）
            u32(bpf.toLong())                             // 1フレームのバイト数
            u32(1)                                        // 1パケット = 1フレーム
        }.bytes())
        val stsd = fullBox("stsd", 0, 0, Buf().apply { u32(1) }.bytes() + entry)
        val stts = fullBox("stts", 0, 0, Buf().apply { u32(1); u32(frames.coerceAtMost(0xFFFFFFFFL)); u32(1) }.bytes())
        val stsc = fullBox("stsc", 0, 0, Buf().apply {
            if (lastFrames == CHUNK_FRAMES || offsets.size == 1) {
                u32(1); u32(1); u32(if (offsets.size == 1) lastFrames.toLong() else CHUNK_FRAMES.toLong()); u32(1)
            } else {
                u32(2); u32(1); u32(CHUNK_FRAMES.toLong()); u32(1); u32(offsets.size.toLong()); u32(lastFrames.toLong()); u32(1)
            }
        }.bytes())
        val stsz = fullBox("stsz", 0, 0, Buf().apply { u32(bpf.toLong()); u32(frames.coerceAtMost(0xFFFFFFFFL)) }.bytes())
        val co64 = fullBox("co64", 0, 0, Buf().apply { u32(offsets.size.toLong()); offsets.forEach { u64(it) } }.bytes())
        val stbl = box("stbl", stsd + stts + stsc + stsz + co64)
        val minf = box("minf", smhd + dinf + stbl)
        val mdia = box("mdia", mdhd + hdlr + minf)
        return box("trak", tkhd + mdia)
    }

    private fun soundTkhd(trackId: Int, movieDuration: Long, enabled: Boolean): ByteArray =
        // flags：1 = 再生する、2 = 動画に含む、4 = プレビューに含む。代替グループ 1（主と副のどちらか一方を鳴らす）
        fullBox("tkhd", 0, if (enabled) 0x7 else 0x6, Buf().apply {
            u32(0); u32(0); u32(trackId.toLong()); u32(0); u32(movieDuration.coerceAtMost(0xFFFFFFFFL))
            u32(0); u32(0); u16(0); u16(1); u16(0x0100); u16(0)
            matrix(); u32(0); u32(0)
        }.bytes())

    // ------------------------------------------------------------ AAC の音声（MP4）

    /**
     * AAC-LC のトラックを書き足す（MediaRecorder は映像だけを書き、音はアプリで処理して後から足す）。
     * @param asc AudioSpecificConfig（エンコーダーの csd-0）
     * @param sizes 各アクセスユニット（1024 フレーム）のバイト数
     * @param data (先頭からのバイト位置, バイト数) → そのバイト列（アクセスユニットを詰めて並べたもの）
     * @param enabled false なら再生されない副のトラックにする
     * @return 書いたアクセスユニットの数。書けなければ null
     */
    fun appendAac(io: Io, rate: Int, channels: Int, asc: ByteArray, sizes: IntArray, bitrate: Int, enabled: Boolean,
                  data: (Long, Int) -> ByteArray): Int? =
        keepingMoov(io) { addAac(io, rate, channels, asc, sizes, bitrate, enabled, data) }

    private fun addAac(io: Io, rate: Int, channels: Int, asc: ByteArray, sizes: IntArray, bitrate: Int, enabled: Boolean,
                       data: (Long, Int) -> ByteArray): Int? {
        val top = topLevel(io)
        val moovIdx = top.indexOfFirst { it.type == "moov" }
        if (moovIdx < 0) return null
        val moov = top[moovIdx]
        if (moov.size > MAX_MOOV) return null
        val moovBytes = io.read(moov.start, moov.size.toInt())
        val kids = children(moovBytes, moov.header, moovBytes.size)
        val mvhd = kids.firstOrNull { it.type == "mvhd" } ?: return null
        val mv = ByteBuffer.wrap(moovBytes)
        val body = mvhd.start + mvhd.header
        val v1 = moovBytes[body].toInt() == 1
        val timescale = (if (v1) mv.getInt(body + 20) else mv.getInt(body + 12)).toUInt().toLong()
        val duration = if (v1) mv.getLong(body + 24) else mv.getInt(body + 16).toUInt().toLong()
        val nextIdPos = if (v1) body + 108 else body + 96
        if (timescale <= 0) return null
        val trackId = mv.getInt(nextIdPos)
        // 動画より長い分は捨てる（最後の 1 つは端数を含めて残す）
        val maxAus = if (duration > 0) ((duration * rate / timescale + AAC_FRAME - 1) / AAC_FRAME).toInt() else Int.MAX_VALUE
        val n = minOf(sizes.size, maxAus)
        if (n <= 0) return null
        var total = 0L
        for (i in 0 until n) total += sizes[i]

        val tailIsMoov = top.drop(moovIdx + 1).all { it.type == "free" || it.type == "skip" }
        val writePos = if (tailIsMoov) moov.start else io.size()
        if (!tailIsMoov) io.write(moov.start + 4, "free".toByteArray())
        val dataStart = writePos + 16
        io.write(writePos, Buf().apply { u32(1); raw("mdat"); u64(16 + total) }.bytes())
        var done = 0L
        while (done < total) {
            val k = minOf(1L shl 20, total - done).toInt()
            val b = data(done, k)
            require(b.size == k) { "AAC の長さが合いません" }
            io.write(dataStart + done, b)
            done += k
        }
        // チャンク：32 個ずつ
        val nChunks = (n + AAC_CHUNK - 1) / AAC_CHUNK
        val offsets = LongArray(nChunks)
        var pos = dataStart
        for (i in 0 until n) { if (i % AAC_CHUNK == 0) offsets[i / AAC_CHUNK] = pos; pos += sizes[i] }
        val lastCount = n - (nChunks - 1) * AAC_CHUNK
        val mediaDur = n.toLong() * AAC_FRAME
        val tkhd = soundTkhd(trackId, mediaDur * timescale / rate, enabled)
        val mdhd = fullBox("mdhd", 0, 0, Buf().apply {
            u32(0); u32(0); u32(rate.toLong()); u32(mediaDur.coerceAtMost(0xFFFFFFFFL)); u16(0x55C4); u16(0)
        }.bytes())
        val hdlr = fullBox("hdlr", 0, 0, Buf().apply {
            u32(0); raw("soun"); u32(0); u32(0); u32(0); raw("SoundHandler"); u8(0)
        }.bytes())
        val smhd = fullBox("smhd", 0, 0, Buf().apply { u16(0); u16(0) }.bytes())
        val dinf = box("dinf", fullBox("dref", 0, 0, Buf().apply { u32(1) }.bytes() + fullBox("url ", 0, 1, ByteArray(0))))
        var maxSize = 0; for (i in 0 until n) maxSize = maxOf(maxSize, sizes[i])
        val dsi = descriptor(0x05, asc)
        val dcd = descriptor(0x04, Buf().apply {
            u8(0x40); u8(0x15); u8(maxSize shr 16); u16(maxSize and 0xFFFF)
            u32(bitrate.toLong()); u32(bitrate.toLong())
        }.bytes() + dsi)
        val es = descriptor(0x03, Buf().apply { u16(0); u8(0) }.bytes() + dcd + descriptor(0x06, byteArrayOf(0x02)))
        val esds = fullBox("esds", 0, 0, es)
        val mp4a = box("mp4a", Buf().apply {
            repeat(6) { u8(0) }; u16(1); u32(0); u32(0)
            u16(channels); u16(16); u16(0); u16(0); u32(rate.toLong() shl 16)
        }.bytes() + esds)
        val stsd = fullBox("stsd", 0, 0, Buf().apply { u32(1) }.bytes() + mp4a)
        val stts = fullBox("stts", 0, 0, Buf().apply { u32(1); u32(n.toLong()); u32(AAC_FRAME.toLong()) }.bytes())
        val stsc = fullBox("stsc", 0, 0, Buf().apply {
            if (lastCount == AAC_CHUNK || nChunks == 1) { u32(1); u32(1); u32(if (nChunks == 1) lastCount.toLong() else AAC_CHUNK.toLong()); u32(1) }
            else { u32(2); u32(1); u32(AAC_CHUNK.toLong()); u32(1); u32(nChunks.toLong()); u32(lastCount.toLong()); u32(1) }
        }.bytes())
        val stsz = fullBox("stsz", 0, 0, Buf().apply { u32(0); u32(n.toLong()); for (i in 0 until n) u32(sizes[i].toLong()) }.bytes())
        val co64 = fullBox("co64", 0, 0, Buf().apply { u32(nChunks.toLong()); offsets.forEach { u64(it) } }.bytes())
        val stbl = box("stbl", stsd + stts + stsc + stsz + co64)
        val trak = box("trak", tkhd + box("mdia", mdhd + hdlr + box("minf", smhd + dinf + stbl)))

        val out = ByteArrayOutputStream()
        val lastTrak = kids.lastOrNull { it.type == "trak" }
        for (k in kids) {
            if (k === mvhd) {
                val copy = moovBytes.copyOfRange(k.start, k.end)
                ByteBuffer.wrap(copy).putInt(nextIdPos - k.start, trackId + 1)
                out.write(copy)
            } else out.write(moovBytes, k.start, k.end - k.start)
            if (k === lastTrak) out.write(trak)
        }
        if (lastTrak == null) out.write(trak)
        val newMoov = box("moov", out.toByteArray())
        val moovPos = dataStart + total
        io.write(moovPos, newMoov)
        io.truncate(moovPos + newMoov.size)
        return n
    }

    /** MPEG-4 の記述子（長さは 4 バイトの形で書く） */
    private fun descriptor(tag: Int, body: ByteArray): ByteArray {
        val n = body.size
        return byteArrayOf(tag.toByte(), (0x80 or (n shr 21 and 0x7F)).toByte(), (0x80 or (n shr 14 and 0x7F)).toByte(),
            (0x80 or (n shr 7 and 0x7F)).toByte(), (n and 0x7F).toByte()) + body
    }

    /**
     * 音声トラックの役割をそろえる：最初の音声トラックだけを「再生する」にし、残りは止める。
     * どれも代替グループ 1 にする（プレーヤーは 1 本だけを鳴らす）。大きさは変えずにその場で書き換える。
     * 切り出し（MediaMuxer はすべてのトラックを「再生する」で書く）の後に呼ぶ。
     * @return 音声トラックの数
     */
    fun setAudioRoles(io: Io): Int {
        val moov = topLevel(io).firstOrNull { it.type == "moov" } ?: return 0
        if (moov.size > MAX_MOOV) return 0
        val b = io.read(moov.start, moov.size.toInt())
        var count = 0
        for (trak in children(b, moov.header, b.size).filter { it.type == "trak" && handler(b, it) == "soun" }) {
            val tkhd = children(b, trak.start + trak.header, trak.end).firstOrNull { it.type == "tkhd" } ?: continue
            val p = tkhd.start + tkhd.header
            val v1 = b[p].toInt() == 1
            val flags = if (count == 0) 0x7 else 0x6
            io.write(moov.start + p + 1, byteArrayOf(0, 0, flags.toByte()))
            val alt = p + (if (v1) 44 else 32) + 2   // layer の後
            io.write(moov.start + alt, byteArrayOf(0, 1))
            count++
        }
        return count
    }

    /** 音声トラックの数（AAC・lpcm を問わず） */
    fun audioTrackCount(io: Io): Int {
        val moov = topLevel(io).firstOrNull { it.type == "moov" } ?: return 0
        if (moov.size > MAX_MOOV) return 0
        val b = io.read(moov.start, moov.size.toInt())
        return children(b, moov.header, b.size).count { it.type == "trak" && handler(b, it) == "soun" }
    }

    private const val AAC_FRAME = 1024
    private const val AAC_CHUNK = 32

    /** 音声のチャンク（0.1秒）と、1回に写すフレーム数 */
    private const val CHUNK_FRAMES = 4800
    private const val COPY_FRAMES = 48000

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
