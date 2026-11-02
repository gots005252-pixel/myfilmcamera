package com.myfilmcamera.audio

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import com.myfilmcamera.audio.dsp.Pcm
import com.myfilmcamera.audio.dsp.Resampler
import com.myfilmcamera.record.Mp4Timecode
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import kotlin.math.floor
import kotlin.math.roundToLong

/**
 * 録った音（24 bit・48 kHz・2ch のファイル）を、映像の頭にそろえ、時計のずれを直して、動画に書き足す。
 *  - MOV：24 bit の lpcm
 *  - MP4：AAC-LC 256 kbps（MediaCodec で圧縮してから書き足す）
 * 主（処理後）は再生されるトラック、副（処理前）は再生されないトラックにする。
 */
object AudioWriter {
    private const val RATE = 48_000
    private const val CH = 2
    private const val BPF = CH * 3
    const val AAC_BITRATE = 256_000
    /** AAC のエンコーダーが頭に足す無音（プライミング）。この分だけ早く始めて打ち消す */
    private const val AAC_PRIMING = 1024

    /**
     * 頭をそろえ、ずれを直した音を順に読む。
     * @param offset 音の最初のフレームが映像の最初のコマより何フレーム遅いか（負なら先に始まっている）
     */
    class Aligned(file: File, frames: Long, offset: Long, ratio: Double, private val float: Boolean = false) : AutoCloseable {
        private val bpf = if (float) CH * 4 else BPF
        private val pad = maxOf(0L, offset)
        private val skip = maxOf(0L, -offset).coerceAtMost(frames)
        private val input = BufferedInputStream(FileInputStream(file), 1 shl 20).also { s ->
            var left = skip * (if (float) CH * 4 else BPF)
            while (left > 0) { val k = s.skip(left); if (k <= 0) break; left -= k }
        }
        private var srcLeft = frames - skip
        private val buf = ByteArray(4096 * CH * 4)
        private val resampler = Resampler(CH, ratio) { out, n -> readSource(out, n) }
        val totalFrames: Long = pad + floor((frames - skip) / ratio).toLong()
        private var produced = 0L

        private fun readSource(out: FloatArray, n: Int): Int {
            val k = minOf(n.toLong(), srcLeft, (buf.size / bpf).toLong()).toInt()
            if (k <= 0) return 0
            var got = 0
            while (got < k * bpf) { val r = input.read(buf, got, k * bpf - got); if (r <= 0) break; got += r }
            val f = got / bpf
            if (float) for (i in 0 until f * CH) {
                val p = i * 4
                out[i] = java.lang.Float.intBitsToFloat((buf[p].toInt() and 0xFF) or ((buf[p + 1].toInt() and 0xFF) shl 8) or
                    ((buf[p + 2].toInt() and 0xFF) shl 16) or (buf[p + 3].toInt() shl 24))
            } else for (i in 0 until f * CH) out[i] = Pcm.from24(buf, i * 3)
            srcLeft -= f
            return f
        }

        /** 最大 n フレームを読む（インターリーブ）。足りなければ無音で埋めて n を返す（totalFrames まで） */
        fun read(out: FloatArray, n: Int): Int {
            val want = minOf(n.toLong(), totalFrames - produced).toInt()
            if (want <= 0) return 0
            var done = 0
            while (done < want && produced + done < pad) { out[done * CH] = 0f; out[done * CH + 1] = 0f; done++ }
            while (done < want) {
                val tmp = FloatArray((want - done) * CH)
                val g = resampler.read(tmp, want - done)
                if (g <= 0) break
                System.arraycopy(tmp, 0, out, done * CH, g * CH)
                done += g
            }
            // 足りない分（端数）は無音
            while (done < want) { out[done * CH] = 0f; out[done * CH + 1] = 0f; done++ }
            produced += done
            return done
        }

        override fun close() { runCatching { input.close() } }
    }

    /**
     * 録った音を動画に書き足す（主→副の順）。
     * @param videoStartNs 映像の最初のコマの時刻 [ns]。0 = 不明（頭合わせをしない）
     * @return 書いた内容の説明（記録用）
     */
    fun append(io: Mp4Timecode.Io, cap: AudioEngine.Captured, videoStartNs: Long, mov: Boolean, cacheDir: File): String {
        val offset0 = if (videoStartNs > 0 && cap.startNs > 0) ((cap.startNs - videoStartNs) / 1e9 * RATE).roundToLong() else 0L
        val log = StringBuilder()
        for ((file, frames, enabled) in listOfNotNull(
            Triple(cap.main, cap.frames, true),
            cap.raw?.let { Triple(it, cap.rawFrames, false) },
        )) {
            if (frames <= 0) continue
            if (mov) {
                Aligned(file, frames, offset0, cap.rateRatio, cap.float).use { a ->
                    val pcm = Pcm()
                    var next = 0L
                    val fl = FloatArray(48_000 * CH)
                    val obpf = if (cap.float) CH * 4 else BPF
                    val w = Mp4Timecode.appendLpcm(io, RATE, CH, a.totalFrames, enabled, float32 = cap.float) { from, n ->
                        require(from == next) { "音声は順に読む" }
                        val out = ByteArray(n * obpf)
                        var done = 0
                        while (done < n) {
                            val k = minOf(n - done, fl.size / CH)
                            val g = a.read(fl, k)
                            if (g <= 0) break
                            if (cap.float) for (i in 0 until g * CH) {
                                val v = java.lang.Float.floatToRawIntBits(fl[i]); val p = (done * CH + i) * 4
                                out[p] = v.toByte(); out[p + 1] = (v shr 8).toByte(); out[p + 2] = (v shr 16).toByte(); out[p + 3] = (v shr 24).toByte()
                            } else for (i in 0 until g * CH) pcm.to24(fl[i], out, (done * CH + i) * 3)
                            done += g
                        }
                        next += n
                        out
                    }
                    log.append(if (enabled) "main" else "raw").append(if (cap.float) " lpcm_f32=" else " lpcm=").append(w).append(' ')
                }
            } else {
                val tmp = File(cacheDir, "rec_aac_${System.nanoTime()}.aac")
                try {
                    val enc = Aligned(file, frames, offset0 - AAC_PRIMING, cap.rateRatio, cap.float).use { a -> encodeAac(a, tmp) }
                    RandomAccessFile(tmp, "r").use { raf ->
                        val w = Mp4Timecode.appendAac(io, RATE, CH, enc.asc, enc.sizes, AAC_BITRATE, enabled) { pos, n ->
                            val b = ByteArray(n); raf.seek(pos); raf.readFully(b); b
                        }
                        log.append(if (enabled) "main" else "raw").append(" aac=").append(w).append(" delay=").append(enc.delay).append(' ')
                    }
                } finally { tmp.delete() }
            }
        }
        log.append("offset=").append(offset0)
        return log.toString()
    }

    class Aac(val asc: ByteArray, val sizes: IntArray, val delay: Int)

    /** AAC-LC で圧縮し、アクセスユニットを詰めて out に書く */
    fun encodeAac(src: Aligned, out: File): Aac {
        val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, CH).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, AAC_BITRATE)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 1024 * CH * 2 * 4)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        val sizes = ArrayList<Int>()
        var asc: ByteArray? = null
        var delay = -1
        val pcm = Pcm()
        try {
            codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            BufferedOutputStream(FileOutputStream(out), 1 shl 20).use { os ->
                val info = MediaCodec.BufferInfo()
                val fl = FloatArray(4096 * CH)
                var fed = 0L
                var inDone = false
                var outDone = false
                val total = src.totalFrames
                var chunk = ByteArray(0)
                while (!outDone) {
                    if (!inDone) {
                        val ii = codec.dequeueInputBuffer(10_000)
                        if (ii >= 0) {
                            val buf = codec.getInputBuffer(ii)!!
                            buf.clear()
                            val n = minOf(buf.capacity() / (CH * 2), fl.size / CH, (total - fed).toInt().coerceAtLeast(0))
                            val g = if (n > 0) src.read(fl, n) else 0
                            if (g <= 0) {
                                codec.queueInputBuffer(ii, 0, 0, fed * 1_000_000L / RATE, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inDone = true
                            } else {
                                buf.order(java.nio.ByteOrder.LITTLE_ENDIAN)
                                for (i in 0 until g * CH) buf.putShort(pcm.to16(fl[i]))
                                codec.queueInputBuffer(ii, 0, g * CH * 2, fed * 1_000_000L / RATE, 0)
                                fed += g
                            }
                        }
                    }
                    val oi = codec.dequeueOutputBuffer(info, 10_000)
                    when {
                        oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val of = codec.outputFormat
                            of.getByteBuffer("csd-0")?.let { b -> asc = ByteArray(b.remaining()).also { b.get(it) } }
                            if (of.containsKey("encoder-delay")) delay = of.getInteger("encoder-delay")
                        }
                        oi >= 0 -> {
                            val b = codec.getOutputBuffer(oi)!!
                            if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                                if (asc == null && info.size > 0) { b.position(info.offset); asc = ByteArray(info.size).also { b.get(it) } }
                            } else if (info.size > 0) {
                                if (chunk.size < info.size) chunk = ByteArray(info.size)
                                b.position(info.offset); b.get(chunk, 0, info.size)
                                os.write(chunk, 0, info.size)
                                sizes += info.size
                            }
                            codec.releaseOutputBuffer(oi, false)
                            if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outDone = true
                        }
                    }
                }
            }
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
        }
        // AudioSpecificConfig が取れなければ、AAC-LC・48 kHz・2ch の値（0x1190）
        return Aac(asc ?: byteArrayOf(0x11, 0x90.toByte()), sizes.toIntArray(), delay)
    }
}
