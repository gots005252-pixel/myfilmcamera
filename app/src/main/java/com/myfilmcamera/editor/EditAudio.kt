package com.myfilmcamera.editor

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import com.myfilmcamera.record.Mp4Timecode
import com.myfilmcamera.save.MediaFiles
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt

/**
 * 編集の音声：各片の音を素材から取り出し、48kHz・ステレオ・24bit（リトルエンディアン）の
 * 1本のファイルにつなぐ。無圧縮（MOV）はそのまま写し、AAC などはデコードする。
 */
object EditAudio {
    const val RATE = 48_000
    const val CH = 2
    const val BPF = CH * 3

    /** 編集の音声を out に書き、フレーム数を返す。progress は 0〜1 */
    fun render(context: Context, e: EditState, out: File, progress: (Float) -> Unit, cancelled: () -> Boolean): Long {
        var total = 0L
        // MS のまま録った片（処理後の音を使うとき）の位置。書き終えてから LR に戻す
        val msRanges = ArrayList<LongRange>()
        BufferedOutputStream(FileOutputStream(out), 1 shl 20).use { os ->
            for (i in e.segments.indices) {
                if (cancelled()) break
                val (srcIdx, startUs) = e.audioFor(i)
                val src = e.sources[srcIdx]
                // 片の長さぴったりのフレーム数（端数は前の片からの積み上げで合わせ、つなぎ目でずれないように）
                val endFrames = (e.segStartUs(i) + e.segments[i].lenUs) * RATE / 1_000_000L
                val n = endFrames - total
                if (n <= 0) continue
                val written = when {
                    src.lpcm -> copyLpcm(context, Uri.parse(src.uri), startUs, n, os, e.rawAudio)
                    src.hasAudio -> decode(context, Uri.parse(src.uri), startUs, n, os, cancelled, e.rawAudio)
                    else -> 0L
                }
                // 足りない分（素材の音が短い・音なし）は無音
                if (written < n) writeSilence(os, n - written)
                if (src.ms && !e.rawAudio) msRanges += total until total + n
                total += n
                progress((i + 1f) / e.segments.size)
            }
        }
        if (msRanges.isNotEmpty()) decodeMs(out, msRanges, e.msWidth / 100f)
        return total
    }

    /** MS（左 = M・右 = S）を LR に戻す：L = M + w·S、R = M − w·S（その場で書き換える） */
    private fun decodeMs(file: File, ranges: List<LongRange>, w: Float) {
        java.io.RandomAccessFile(file, "rw").use { raf ->
            val blk = RATE / 10
            val b = ByteArray(blk * BPF)
            for (r in ranges) {
                var f = r.first
                while (f <= r.last) {
                    val k = minOf(blk.toLong(), r.last - f + 1).toInt()
                    raf.seek(f * BPF); raf.readFully(b, 0, k * BPF)
                    for (i in 0 until k) {
                        val m = com.myfilmcamera.audio.dsp.Pcm.from24(b, i * BPF); val s = com.myfilmcamera.audio.dsp.Pcm.from24(b, i * BPF + 3)
                        put24(b, i * BPF, m + w * s); put24(b, i * BPF + 3, m - w * s)
                    }
                    raf.seek(f * BPF); raf.write(b, 0, k * BPF)
                    f += k
                }
            }
        }
    }

    /** −1 dBFS までそのまま、その上は 0 dBFS に近づくように柔らかく丸める */
    private fun softClip(x: Float): Float {
        val a = kotlin.math.abs(x); val k = 0.891f
        if (a <= k) return x
        val y = k + (1f - k) * kotlin.math.tanh((a - k) / (1f - k))
        return if (x < 0) -y else y
    }

    private fun put24(b: ByteArray, at: Int, x: Float) {
        val v = (x.coerceIn(-1f, 1f) * 8388607f).roundToInt()
        b[at] = v.toByte(); b[at + 1] = (v shr 8).toByte(); b[at + 2] = (v shr 16).toByte()
    }

    private fun writeSilence(os: BufferedOutputStream, frames: Long) {
        val z = ByteArray(RATE / 10 * BPF)
        var left = frames
        while (left > 0) {
            val k = minOf(left, (RATE / 10).toLong()).toInt()
            os.write(z, 0, k * BPF); left -= k
        }
    }

    private fun copyLpcm(context: Context, uri: Uri, startUs: Long, frames: Long, os: BufferedOutputStream, raw: Boolean): Long {
        return MediaFiles.withIo(context, uri) { io ->
            val all = Mp4Timecode.readLpcmAll(io)
            val l = (if (raw) all.getOrNull(1) else null) ?: all.firstOrNull() ?: return 0L
            if (l.rate != RATE) return 0L
            val read = Mp4Timecode.lpcmReader(io, l)
            val from = startUs * RATE / 1_000_000L
            val n = minOf(frames, l.frames - from).coerceAtLeast(0L)
            var done = 0L
            while (done < n) {
                val k = minOf(n - done, RATE.toLong()).toInt()
                val b0 = read(from + done, k)
                // 32bit float の素材は 24bit にそろえる。0 dBFS を超える山は −1 dBFS から柔らかく丸める
                val b = if (!l.float) b0 else ByteArray(k * l.channels * 3).also { o ->
                    for (i in 0 until k * l.channels) {
                        val p4 = i * 4
                        val x = java.lang.Float.intBitsToFloat((b0[p4].toInt() and 0xFF) or ((b0[p4 + 1].toInt() and 0xFF) shl 8) or
                            ((b0[p4 + 2].toInt() and 0xFF) shl 16) or (b0[p4 + 3].toInt() shl 24))
                        put24(o, i * 3, softClip(x))
                    }
                }
                if (l.channels == CH) os.write(b) else {
                    // モノラルなどはステレオにそろえる（先頭の2チャンネル、1チャンネルなら両方に）
                    val o = ByteArray(k * BPF)
                    for (f in 0 until k) for (c in 0 until CH) {
                        val sc = minOf(c, l.channels - 1)
                        System.arraycopy(b, (f * l.channels + sc) * 3, o, f * BPF + c * 3, 3)
                    }
                    os.write(o)
                }
                done += k
            }
            n
        } ?: 0L
    }

    /** AAC などをデコードして startUs から frames 分を書く。書けたフレーム数を返す */
    private fun decode(context: Context, uri: Uri, startUs: Long, frames: Long, os: BufferedOutputStream, cancelled: () -> Boolean, raw: Boolean = false): Long {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(context, uri, null)
            val tracks = (0 until ex.trackCount).filter {
                val m = ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME) ?: ""
                m.startsWith("audio/") && m != MediaFormat.MIMETYPE_AUDIO_RAW
            }
            // 主（処理後）は 1 本目、副（処理前）は 2 本目
            val ti = (if (raw) tracks.getOrNull(1) else null) ?: tracks.firstOrNull() ?: return 0L
            val fmt = ex.getTrackFormat(ti)
            ex.selectTrack(ti)
            ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val c = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            codec = c
            c.configure(fmt, null, null, 0)
            c.start()
            var inRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var inCh = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var written = 0L
            // 出力の何フレーム目まで書いたかを、素材の時刻で追う（リサンプルは線形補間）
            val res = Resampler()
            while (written < frames && !cancelled()) {
                if (!inputDone) {
                    val ii = c.dequeueInputBuffer(10_000)
                    if (ii >= 0) {
                        val buf = c.getInputBuffer(ii)!!
                        val size = ex.readSampleData(buf, 0)
                        if (size < 0) { c.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
                        else { c.queueInputBuffer(ii, 0, size, ex.sampleTime, 0); ex.advance() }
                    }
                }
                val oi = c.dequeueOutputBuffer(info, 10_000)
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = c.outputFormat
                    inRate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE); inCh = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                } else if (oi >= 0) {
                    if (info.size > 0) {
                        val buf = c.getOutputBuffer(oi)!!
                        buf.position(info.offset); buf.limit(info.offset + info.size)
                        val shorts = ShortArray(info.size / 2)
                        buf.order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(shorts)
                        val nIn = shorts.size / inCh
                        // この塊の最初のサンプルの時刻。startUs より前は捨てる
                        var skip = 0
                        if (info.presentationTimeUs < startUs) skip = ((startUs - info.presentationTimeUs) * inRate / 1_000_000L).toInt().coerceAtMost(nIn)
                        if (!res.started && skip < nIn) res.start(inRate)
                        if (res.started) {
                            val out = res.push(shorts, inCh, skip, nIn)
                            val k = minOf(out.size / CH, (frames - written).toInt())
                            val b = ByteArray(k * BPF)
                            for (j in 0 until k * CH) {
                                val v = out[j]
                                b[j * 3] = v.toByte(); b[j * 3 + 1] = (v shr 8).toByte(); b[j * 3 + 2] = (v shr 16).toByte()
                            }
                            os.write(b)
                            written += k
                        }
                    }
                    c.releaseOutputBuffer(oi, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                }
            }
            return written
        } catch (e: Exception) {
            return 0L
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            ex.release()
        }
    }

    /** 16bit の任意のサンプリング周波数・チャンネル数 → 48kHz・ステレオ・24bit 相当の整数 */
    private class Resampler {
        var started = false
        private var step = 1.0
        private var pos = 0.0          // 次に出すサンプルの、入力の上での位置（直前の塊の頭を 0）
        private var prevL = 0
        private var prevR = 0

        fun start(inRate: Int) { started = true; step = inRate.toDouble() / RATE; pos = 0.0 }

        fun push(s: ShortArray, ch: Int, skip: Int, n: Int): IntArray {
            fun l(i: Int) = s[i * ch].toInt() shl 8
            fun r(i: Int) = s[i * ch + minOf(1, ch - 1)].toInt() shl 8
            if (step == 1.0) {
                val out = IntArray((n - skip) * CH)
                for (i in skip until n) { out[(i - skip) * 2] = l(i); out[(i - skip) * 2 + 1] = r(i) }
                return out
            }
            val res = ArrayList<Int>()
            // pos は「この塊の skip 番目を 0」とした位置。-1〜0 の間は直前の塊の最後との補間
            var p = pos
            val count = n - skip
            while (p < count - 1 + 1e-9) {
                val i0 = kotlin.math.floor(p).toInt()
                val fr = p - i0
                val l0 = if (i0 < 0) prevL else l(skip + i0)
                val r0 = if (i0 < 0) prevR else r(skip + i0)
                val l1 = l(skip + i0 + 1)
                val r1 = r(skip + i0 + 1)
                res += (l0 + (l1 - l0) * fr).roundToInt(); res += (r0 + (r1 - r0) * fr).roundToInt()
                p += step
            }
            if (count > 0) { prevL = l(n - 1); prevR = r(n - 1) }
            pos = p - count
            return res.toIntArray()
        }
    }
}
