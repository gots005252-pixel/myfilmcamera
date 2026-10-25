package com.myfilmcamera.record

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTimestamp
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 無圧縮の録音（MOV 用）。マイクの音をそのまま 24bit・リトルエンディアンでファイルに貯める。
 * 本体が 24bit を受け付けなければ 32bit 浮動小数点、それも無理なら 16bit で受け、24bit に直して書く。
 * 録画を止めたあとで Mp4Timecode.appendLpcm が MOV に書き足す。
 *
 * 映像との頭合わせ用に、最初のフレームの時刻（System.nanoTime と同じ時計）を startNs に残す。
 */
class PcmCapture private constructor(
    private val rec: AudioRecord,
    val file: File,
    /** 本体が受け付けた形式（表示用）："24bit" / "32bit浮動小数点" / "16bit" */
    val sourceFormat: String,
) {
    val rate: Int = rec.sampleRate
    val channels: Int = rec.channelCount
    /** 1フレームのバイト数（書き出す形式：24bit × チャンネル数） */
    val bytesPerFrame: Int get() = channels * 3

    /** 書いたフレーム数 */
    @Volatile var frames: Long = 0L
        private set
    /** 最初のフレームの時刻 [ns]（System.nanoTime の時計）。0 = まだ分からない */
    @Volatile var startNs: Long = 0L
        private set
    @Volatile private var peak = 0f
    @Volatile private var running = false
    private var thread: Thread? = null
    private var fallbackStartNs = 0L

    /** 前回呼んでからの最大の大きさ（0〜1） */
    fun level(): Float { val p = peak; peak = 0f; return p }

    fun start() {
        running = true
        fallbackStartNs = System.nanoTime()
        rec.startRecording()
        thread = Thread({ loop() }, "PcmCapture").apply { priority = Thread.MAX_PRIORITY; start() }
    }

    /** 止めてファイルを閉じる。startNs が分からなければ録音開始の呼び出し時刻で代える */
    fun stop() {
        running = false
        runCatching { rec.stop() }
        runCatching { thread?.join(2000) }
        runCatching { rec.release() }
        if (startNs == 0L) startNs = fallbackStartNs
    }

    private fun loop() {
        val out = BufferedOutputStream(FileOutputStream(file), 1 shl 20)
        val ts = AudioTimestamp()
        val framesPerRead = rate / 50   // 20ms ごと
        val n = framesPerRead * channels
        val b24 = ByteArray(n * 3)
        val fl = if (rec.audioFormat == AudioFormat.ENCODING_PCM_FLOAT) FloatArray(n) else null
        val sh = if (rec.audioFormat == AudioFormat.ENCODING_PCM_16BIT) ShortArray(n) else null
        try {
            while (running) {
                var got: Int   // 読めたサンプル数（全チャンネル合わせて）
                var pk = 0
                when {
                    fl != null -> {
                        got = rec.read(fl, 0, n, AudioRecord.READ_BLOCKING)
                        for (i in 0 until maxOf(got, 0)) {
                            val v = (fl[i].coerceIn(-1f, 1f) * 8388607f).roundToInt()
                            pk = maxOf(pk, abs(v))
                            put24(b24, i, v)
                        }
                    }
                    sh != null -> {
                        got = rec.read(sh, 0, n, AudioRecord.READ_BLOCKING)
                        for (i in 0 until maxOf(got, 0)) {
                            val v = sh[i].toInt() shl 8
                            pk = maxOf(pk, abs(v))
                            put24(b24, i, v)
                        }
                    }
                    else -> {
                        val bytes = rec.read(b24, 0, b24.size, AudioRecord.READ_BLOCKING)
                        got = if (bytes > 0) bytes / 3 else bytes
                        var i = 0
                        while (i < maxOf(got, 0)) {
                            val v = (b24[i * 3].toInt() and 0xFF) or ((b24[i * 3 + 1].toInt() and 0xFF) shl 8) or (b24[i * 3 + 2].toInt() shl 16)
                            pk = maxOf(pk, abs(v))
                            i += 4   // 大きさの表示用なので間引いて見る
                        }
                    }
                }
                if (got <= 0) { if (!running) break else continue }
                val whole = got - got % channels
                out.write(b24, 0, whole * 3)
                frames += whole / channels
                peak = maxOf(peak, pk / 8388607f)
                // 最初のフレームの時刻：本体が返す「あるフレームが録れた時刻」から逆算する
                if (startNs == 0L && rec.getTimestamp(ts, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS && ts.framePosition > 0) {
                    startNs = ts.nanoTime - ts.framePosition * 1_000_000_000L / rate
                }
            }
        } finally {
            runCatching { out.close() }
        }
    }

    private fun put24(b: ByteArray, i: Int, v: Int) {
        b[i * 3] = v.toByte()
        b[i * 3 + 1] = (v shr 8).toByte()
        b[i * 3 + 2] = (v shr 16).toByte()
    }

    companion object {
        const val RATE = 48_000

        /**
         * 録音を用意する（まだ始めない）。使えなければ null（呼ぶ側は AAC に戻す）。
         * @param source MediaRecorder.AudioSource の値（CAMCORDER・UNPROCESSED）
         */
        @SuppressLint("MissingPermission")
        fun create(context: Context, source: Int, device: AudioDeviceInfo?): PcmCapture? {
            val file = File(context.cacheDir, "rec_audio.pcm").apply { delete() }
            for ((enc, label) in listOf(
                AudioFormat.ENCODING_PCM_24BIT_PACKED to "24bit",
                AudioFormat.ENCODING_PCM_FLOAT to "32bit浮動小数点",
                AudioFormat.ENCODING_PCM_16BIT to "16bit",
            )) {
                val fmt = AudioFormat.Builder().setEncoding(enc).setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build()
                val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_STEREO, enc)
                if (min <= 0) continue
                val rec = runCatching {
                    AudioRecord.Builder().setAudioSource(source).setAudioFormat(fmt)
                        .setBufferSizeInBytes(maxOf(min * 4, RATE / 2 * 2 * 4)).build()
                }.getOrNull() ?: continue
                if (rec.state != AudioRecord.STATE_INITIALIZED || rec.audioFormat != enc) { rec.release(); continue }
                device?.let { rec.setPreferredDevice(it) }
                return PcmCapture(rec, file, label)
            }
            return null
        }
    }
}
