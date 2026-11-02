package com.myfilmcamera.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.MicrophoneDirection
import android.os.Build
import com.myfilmcamera.audio.dsp.Pcm
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * 音のテスト（MENU → 音声 → 音のテスト）。端末の音源ごとの性質を実測し、zip で送る。
 * 音源 5 種（CAMCORDER・UNPROCESSED・VOICE_RECOGNITION・MIC・VOICE_PERFORMANCE）を各 8 秒、
 * 画面の指示（静かに → 話す → 上端を叩く → 下端を叩く）に従って録る。
 * 分かること：左右（どのチャンネルが上端のマイクか）、各音源の自動音量・雑音除去の有無、雑音の床、2 本の差。
 */
object AudioDiag {
    class Result(val zip: File, val summary: String)

    private const val RATE = 48_000
    private val PHASES = listOf("静かにしてください", "話してください（いつもの声で）",
        "上端（カメラ側）の縁を爪で何回か叩いてください", "下端（充電口側）の縁を爪で何回か叩いてください")

    @SuppressLint("MissingPermission")
    fun run(context: Context, version: String, prompt: (String) -> Unit): Result {
        val am = context.getSystemService(AudioManager::class.java)
        val dir = File(context.cacheDir, "audiotest").apply { deleteRecursively(); mkdirs() }
        val info = StringBuilder()
        info.append("MyFilmCamera ").append(version).append(" audio test\n")
        info.append("device=").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append(" sdk=").append(Build.VERSION.SDK_INT).append('\n')
        info.append("unprocessed=").append(am.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED)).append('\n')
        info.append("output_rate=").append(am.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)).append('\n')
        runCatching {
            for (m in am.microphones) {
                val p = m.position
                info.append("mic: ").append(m.description).append(" id=").append(m.id).append(" type=").append(m.type)
                    .append(" loc=").append(m.location).append(" group=").append(m.group)
                    .append(String.format(Locale.US, " pos=%.4f,%.4f,%.4f", p.x, p.y, p.z))
                    .append(" dir=").append(m.directionality).append(" sens=").append(m.sensitivity)
                    .append(" maxSpl=").append(m.maxSpl).append(" minSpl=").append(m.minSpl).append('\n')
            }
        }.onFailure { info.append("microphones: ").append(it.message).append('\n') }
        for (d in am.getDevices(AudioManager.GET_DEVICES_INPUTS))
            info.append("input: ").append(d.productName).append(" type=").append(d.type).append(" ch=").append(d.channelCounts.joinToString("/"))
                .append(" rates=").append(d.sampleRates.joinToString("/")).append(" enc=").append(d.encodings.joinToString("/")).append('\n')

        val summary = StringBuilder()
        val sources = listOf(
            MediaRecorder.AudioSource.CAMCORDER to "CAMCORDER",
            MediaRecorder.AudioSource.UNPROCESSED to "UNPROCESSED",
            MediaRecorder.AudioSource.VOICE_RECOGNITION to "VOICE_RECOGNITION",
            MediaRecorder.AudioSource.MIC to "MIC",
            MediaRecorder.AudioSource.VOICE_PERFORMANCE to "VOICE_PERFORMANCE",
        )
        // 内蔵マイクに固定して測る（USB マイクがつながっていると、CAMCORDER 以外はそちらに回されるため）。
        // 外部マイクがあれば、最後にそれも 1 回測る
        val builtin = am.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_MIC }
        val exts = AudioRoute.externals(context)
        for (e in exts) info.append("external: ").append(e.name).append(" role=").append(e.role).append(" (").append(e.reason)
            .append(") address=").append(e.input.address).append('\n')
        val ext = exts.firstOrNull()?.input
        val runs = sources.map { Triple(it.first, it.second, builtin) } +
            listOfNotNull(ext?.let { Triple(MediaRecorder.AudioSource.VOICE_RECOGNITION, "EXTERNAL", it) })
        for ((idx, run) in runs.withIndex()) {
            val (src, name, dev) = run
            val r = open(src)
            if (r == null) { info.append("\n[$name] open failed\n"); continue }
            dev?.let { r.first.setPreferredDevice(it) }
            val (rec, label) = r
            info.append("\n[$name] format=").append(label).append(" ch=").append(rec.channelCount).append(" session=").append(rec.audioSessionId).append('\n')
            val wav = File(dir, "${idx + 1}_$name.wav")
            try {
                rec.startRecording()
                runCatching {
                    for (m in rec.activeMicrophones) {
                        info.append("  active: ").append(m.description).append(" ch=")
                            .append(m.channelMapping.joinToString("/") { "${it.first}:${it.second}" }).append('\n')
                    }
                }
                if (Build.VERSION.SDK_INT >= 29) {
                    info.append("  fieldDimension(1)=").append(runCatching { rec.setPreferredMicrophoneFieldDimension(1f) }.getOrNull())
                        .append(" direction(away)=").append(runCatching { rec.setPreferredMicrophoneDirection(MicrophoneDirection.MIC_DIRECTION_AWAY_FROM_USER) }.getOrNull()).append('\n')
                }
                info.append("  routed: ").append(rec.routedDevice?.let { "${it.productName} type=${it.type}" }).append('\n')
                val stats = record(rec, wav) { phase -> prompt("音のテスト ${idx + 1}/${runs.size}（$name）：${PHASES[phase]}") }
                info.append(stats.text)
                summary.append(name).append("：").append(stats.short).append('\n')
            } catch (e: Exception) {
                info.append("  error: ").append(e.message).append('\n')
            } finally {
                runCatching { rec.stop() }; rec.release()
            }
        }
        File(dir, "info.txt").writeText(info.toString() + "\nsummary:\n" + summary)
        val zip = File(File(context.cacheDir, "share").apply { mkdirs() }, "MyFilmCamera_audiotest_${System.currentTimeMillis()}.zip")
        ZipOutputStream(FileOutputStream(zip)).use { z ->
            for (f in dir.listFiles().orEmpty().sortedBy { it.name }) {
                z.putNextEntry(ZipEntry(f.name)); f.inputStream().use { it.copyTo(z) }; z.closeEntry()
            }
        }
        dir.deleteRecursively()
        return Result(zip, summary.toString().trim())
    }

    @SuppressLint("MissingPermission")
    private fun open(src: Int): Pair<AudioRecord, String>? {
        for ((enc, label) in listOf(AudioFormat.ENCODING_PCM_24BIT_PACKED to "24bit", AudioFormat.ENCODING_PCM_FLOAT to "float", AudioFormat.ENCODING_PCM_16BIT to "16bit")) {
            val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_STEREO, enc)
            if (min <= 0) continue
            val r = runCatching {
                AudioRecord.Builder().setAudioSource(src)
                    .setAudioFormat(AudioFormat.Builder().setEncoding(enc).setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build())
                    .setBufferSizeInBytes(max(min * 4, RATE * 8)).build()
            }.getOrNull() ?: continue
            if (r.state != AudioRecord.STATE_INITIALIZED || r.audioFormat != enc) { r.release(); continue }
            return r to label
        }
        return null
    }

    private class Stats(val text: String, val short: String)

    /** 8 秒（2 秒 × 4 区間）録って WAV に書き、区間ごとの値をまとめる */
    private fun record(rec: AudioRecord, wav: File, onPhase: (Int) -> Unit): Stats {
        val ch = rec.channelCount
        val enc = rec.audioFormat
        val frames = RATE / 50
        val n = frames * ch
        val b24 = if (enc == AudioFormat.ENCODING_PCM_24BIT_PACKED) ByteArray(n * 3) else null
        val fl = if (enc == AudioFormat.ENCODING_PCM_FLOAT) FloatArray(n) else null
        val sh = if (enc == AudioFormat.ENCODING_PCM_16BIT) ShortArray(n) else null
        val total = RATE * 8
        val sum = Array(4) { DoubleArray(2) }; val peak = Array(4) { FloatArray(2) }; val cross = DoubleArray(4)
        // 叩いた区間（3・4 区間目）の音を残し、立ち上がりの時間差で上端のマイクを決める
        val tapL = Array(2) { FloatArray(RATE * 2) }; val tapR = Array(2) { FloatArray(RATE * 2) }
        val pcm = Pcm()
        RandomAccessFile(wav, "rw").use { out ->
            out.setLength(0); out.write(ByteArray(44))
            var done = 0
            var phase = -1
            val buf = ByteArray(frames * 6)
            while (done < total) {
                val ph = minOf(3, done / (RATE * 2))
                if (ph != phase) { phase = ph; onPhase(ph) }
                val got = when {
                    b24 != null -> rec.read(b24, 0, b24.size, AudioRecord.READ_BLOCKING).let { if (it > 0) it / 3 else it }
                    fl != null -> rec.read(fl, 0, n, AudioRecord.READ_BLOCKING)
                    else -> rec.read(sh!!, 0, n, AudioRecord.READ_BLOCKING)
                }
                if (got <= 0) break
                val f = got / ch
                for (i in 0 until f) {
                    val a = s(b24, fl, sh, i * ch); val b = if (ch > 1) s(b24, fl, sh, i * ch + 1) else a
                    sum[ph][0] += a * a.toDouble(); sum[ph][1] += b * b.toDouble(); cross[ph] += a * b.toDouble()
                    peak[ph][0] = max(peak[ph][0], abs(a)); peak[ph][1] = max(peak[ph][1], abs(b))
                    if (ph >= 2) { val k = done + i - ph * RATE * 2; if (k in 0 until RATE * 2) { tapL[ph - 2][k] = a; tapR[ph - 2][k] = b } }
                    pcm.to24(a, buf, i * 6); pcm.to24(b, buf, i * 6 + 3)
                }
                out.write(buf, 0, f * 6)
                done += f
            }
            val dataBytes = done * 6
            out.seek(0); out.write(wavHeader(dataBytes))
        }
        val names = listOf("quiet", "speech", "tap_top", "tap_bottom")
        val t = StringBuilder()
        val nPh = RATE * 2.0
        fun db(x: Double) = 10 * log10(x + 1e-20) + 3.01
        for (p in 0..3) {
            val c = cross[p] / sqrt(sum[p][0] * sum[p][1] + 1e-30)
            t.append(String.format(Locale.US, "  %-10s rms_ch0=%.1f rms_ch1=%.1f dBFS  peak_ch0=%.1f peak_ch1=%.1f  corr=%.3f\n",
                names[p], db(sum[p][0] / nPh), db(sum[p][1] / nPh), 20 * log10(peak[p][0] + 1e-9f), 20 * log10(peak[p][1] + 1e-9f), c))
        }
        // 叩いた側：立ち上がりで先に届いたチャンネル（時間差、正 = ch0 が遅い = ch1 が近い）と山の比
        val top = 20 * log10((peak[2][1] + 1e-9f) / (peak[2][0] + 1e-9f))
        val bottom = 20 * log10((peak[3][1] + 1e-9f) / (peak[3][0] + 1e-9f))
        val lagTop = onsetLags(tapL[0], tapR[0]); val lagBottom = onsetLags(tapL[1], tapR[1])
        t.append(String.format(Locale.US, "  tap: top ch1/ch0=%+.1f dB, bottom ch1/ch0=%+.1f dB\n", top, bottom))
        t.append("  tap lags (samples, + = ch0 later): top=").append(lagTop).append(" bottom=").append(lagBottom).append('\n')
        val mt = median(lagTop); val mb = median(lagBottom)
        val topCh = when {
            mt == null || mb == null || mt == mb -> -1
            mt > mb -> 1          // 上端を叩くと ch0 が遅れる → ch1 が上端
            else -> 0
        }
        t.append("  top_channel=").append(topCh).append('\n')
        val short = String.format(Locale.US, "静か %.0f dB、声 %.0f dB、左右の相関 %.2f、", db(sum[0][0] / nPh), db(sum[1][0] / nPh),
            cross[0] / sqrt(sum[0][0] * sum[0][1] + 1e-30)) + if (topCh < 0) "上端は判定できず" else "上端=ch$topCh（時間差 ${mt}→${mb}）"
        return Stats(t.toString(), short)
    }

    /** 大きい立ち上がり（最大 6 個、0.1 秒以上離れたもの）ごとの、ch0 と ch1 の時間差 [サンプル] */
    private fun onsetLags(l: FloatArray, r: FloatArray): List<Int> {
        val env = FloatArray(l.size) { max(abs(l[it]), abs(r[it])) }
        val out = ArrayList<Int>()
        repeat(6) {
            var bi = -1; var bv = 1e-3f
            for (i in env.indices) if (env[i] > bv) { bv = env[i]; bi = i }
            if (bi < 0) return out
            val from = max(1, bi - 480); val to = minOf(l.size, bi + 480)
            var best = 0; var bestV = -Double.MAX_VALUE
            for (lag in -30..30) {
                var acc = 0.0
                for (i in from until to) {
                    val j = i + lag
                    if (j < 1 || j >= r.size) continue
                    acc += (l[i] - l[i - 1]).toDouble() * (r[j] - r[j - 1])
                }
                if (acc > bestV) { bestV = acc; best = lag }
            }
            out += -best
            for (i in max(0, bi - 4800) until minOf(env.size, bi + 4800)) env[i] = 0f
        }
        return out
    }

    private fun median(v: List<Int>): Int? = if (v.size < 2) null else v.sorted()[v.size / 2]

    private fun s(b24: ByteArray?, fl: FloatArray?, sh: ShortArray?, i: Int): Float = when {
        b24 != null -> Pcm.from24(b24, i * 3)
        fl != null -> fl[i]
        else -> sh!![i] / 32768f
    }

    private fun wavHeader(dataBytes: Int): ByteArray {
        val b = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()); b.putInt(36 + dataBytes); b.put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()); b.putInt(16); b.putShort(1); b.putShort(2); b.putInt(RATE); b.putInt(RATE * 6); b.putShort(6); b.putShort(24)
        b.put("data".toByteArray()); b.putInt(dataBytes)
        return b.array()
    }
}
