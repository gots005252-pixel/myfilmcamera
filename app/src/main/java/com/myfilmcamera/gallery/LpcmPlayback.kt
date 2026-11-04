package com.myfilmcamera.gallery

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.myfilmcamera.record.Mp4Timecode
import com.myfilmcamera.record.VideoRecorder

/**
 * MOV の無圧縮の音（lpcm：24 bit・32 bit float）を鳴らす。MediaPlayer は lpcm を鳴らせないため（v0.51.0 まで
 * 再生画面で MOV は無音だった）、映像は MediaPlayer、音はここで AudioTrack に流し、MediaPlayer の位置に合わせる。
 *
 * 使い方：約 0.1 秒ごとに [follow]（再生中か・映像の位置）を呼ぶ。止まれば止め、ずれ（80 ms 超）や飛びがあれば
 * 映像の位置から鳴らし直す。lpcm がない（MP4 の AAC など、MediaPlayer が鳴らせる）ファイルでは何もしない。
 * 鳴らすのは主のトラック（処理後の音）。
 */
class LpcmPlayback(context: Context, uri: Uri) : AutoCloseable {
    private val pfd: ParcelFileDescriptor? = runCatching { context.contentResolver.openFileDescriptor(uri, "r") }.getOrNull()
    private val io = pfd?.let { VideoRecorder.FdIo(it.fileDescriptor) }
    private val lpcm = io?.let { runCatching { Mp4Timecode.readLpcm(it) }.getOrNull() }
    private val read = if (io != null && lpcm != null) Mp4Timecode.lpcmReader(io, lpcm) else null

    /** この素材の音をここで鳴らす（false なら MediaPlayer に任せる） */
    val active: Boolean get() = lpcm != null

    private var track: AudioTrack? = null
    private var thread: Thread? = null
    @Volatile private var running = false
    @Volatile private var startFrame = 0L

    /** 再生中か・映像の位置 [ms] に合わせる */
    @Synchronized
    fun follow(playing: Boolean, positionMs: Long) {
        val l = lpcm ?: return
        if (!playing) { stopTrack(); return }
        val want = positionMs * l.rate / 1000
        val t = track
        if (t != null && running) {
            val now = startFrame + t.playbackHeadPosition
            if (kotlin.math.abs(now - want) < l.rate * 80 / 1000) return
        }
        stopTrack()
        startAt(want)
    }

    private fun startAt(frame: Long) {
        val l = lpcm ?: return
        val rd = read ?: return
        val min = AudioTrack.getMinBufferSize(l.rate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT)
        val t = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(l.rate).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(maxOf(min, l.rate / 5 * 8))
                .build()
        }.getOrNull() ?: return
        track = t
        startFrame = frame.coerceIn(0L, l.frames)
        running = true
        t.play()
        thread = Thread({
            val block = l.rate / 20
            val out = FloatArray(block * 2)
            var f = startFrame
            while (running && f < l.frames) {
                val n = minOf(block.toLong(), l.frames - f).toInt()
                val b = runCatching { rd(f, n) }.getOrNull() ?: break
                for (i in 0 until n) {
                    val a = sample(b, l, i, 0)
                    val c = if (l.channels > 1) sample(b, l, i, 1) else a
                    out[2 * i] = a.coerceIn(-1f, 1f); out[2 * i + 1] = c.coerceIn(-1f, 1f)
                }
                if (t.write(out, 0, n * 2, AudioTrack.WRITE_BLOCKING) < 0) break
                f += n
            }
        }, "LpcmPlayback").apply { start() }
    }

    private fun sample(b: ByteArray, l: Mp4Timecode.Lpcm, frame: Int, ch: Int): Float {
        if (l.float) {
            val p = frame * l.bytesPerFrame + ch * 4
            return java.lang.Float.intBitsToFloat((b[p].toInt() and 0xFF) or ((b[p + 1].toInt() and 0xFF) shl 8) or
                ((b[p + 2].toInt() and 0xFF) shl 16) or (b[p + 3].toInt() shl 24))
        }
        return com.myfilmcamera.audio.dsp.Pcm.from24(b, frame * l.bytesPerFrame + ch * 3)
    }

    private fun stopTrack() {
        running = false
        val t = track ?: return
        track = null
        runCatching { t.pause(); t.flush() }
        runCatching { thread?.join(300) }
        thread = null
        runCatching { t.release() }
    }

    @Synchronized
    override fun close() {
        stopTrack()
        runCatching { pfd?.close() }
    }
}
