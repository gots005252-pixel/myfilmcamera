package com.myfilmcamera.record

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaRecorder
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.system.Os
import android.view.Surface
import com.myfilmcamera.save.MediaFiles
import java.io.FileDescriptor

/** 動画の圧縮方式 */
enum class VideoCodec(val label: String, val encoder: Int) {
    H264("H.264", MediaRecorder.VideoEncoder.H264),
    HEVC("H.265", MediaRecorder.VideoEncoder.HEVC),
}

/**
 * 動画の入れ物（拡張子）。
 * MP4：音声は AAC（どこでも再生できる）。MOV：音声は無圧縮の 24bit・48kHz（編集向け。QuickTime の印に書き換える）
 */
enum class VideoContainer(val label: String, val ext: String, val mime: String) {
    MP4("MP4", "mp4", "video/mp4"),
    MOV("MOV", "mov", "video/quicktime"),
}

/** 録音に使うマイク */
enum class MicInput(val label: String) {
    AUTO("自動"),        // 外部マイクがつながっていれば外部（端末の標準の振り分け）
    BUILTIN("内蔵"),
    EXTERNAL("外部"),    // USB・有線のマイクを優先
}

/** 録画の設定。音は AudioEngine が録る（null = 音なし） */
data class VideoConfig(
    val width: Int,
    val height: Int,
    val fps: Int,
    val bitrate: Int,
    val codec: VideoCodec,
    val orientationHint: Int,
    val container: VideoContainer = VideoContainer.MP4,
    /** 録音の向き（端末の向きを 0・90・180・270 にそろえたもの。左右の割り当てに使う） */
    val audioOrientation: Int = 270,
)

/** 録画の結果 */
data class VideoResult(val uri: Uri, val name: String, val durationFrames: Long?, val timecode: String?)

/**
 * 動画の書き出し。映像は GL で仕上げた絵をサーフェス経由で受け取り（PreviewRenderer が描く）、
 * MP4・MOV として Movies/MyFilmCamera に保存する。
 * 音は AudioEngine がアプリの処理を通して別に録り、止めたあとで書き足す（MP4 は AAC、MOV は 24 bit の lpcm。
 * 処理前の音は再生されない副のトラック）。その後でタイムコードトラックを書き足す。
 */
class VideoRecorder(private val context: Context) {

    private var recorder: MediaRecorder? = null
    private var pfd: ParcelFileDescriptor? = null
    private var uri: Uri? = null
    private var config: VideoConfig? = null
    /** 音を録っているエンジン（null = 音なし） */
    private var engine: com.myfilmcamera.audio.AudioEngine? = null
    /** 音の書き足しの結果（記録用） */
    var audioLog: String = ""
        private set
    /** 保存するファイル名（拡張子つき） */
    var fileName: String = ""
        private set

    /** 録画を始め、映像の入力サーフェスを返す。engine は動いている（start 済みの）もの */
    fun start(c: VideoConfig, audio: com.myfilmcamera.audio.AudioEngine?): Surface {
        config = c
        fileName = "MFC_${MediaFiles.stamp()}.${c.container.ext}"
        val u = MediaFiles.create(context, video = true, fileName, c.container.mime)
        uri = u
        try {
            val fd = context.contentResolver.openFileDescriptor(u, "rw") ?: error("出力先を開けません")
            pfd = fd
            // 音は MediaRecorder の準備・開始より前から書き始める（映像の最初のコマは撮った時刻で記録され、
            // 開始の手続きより前の時刻になるため。v0.47.0 は後から始めて頭の約 0.3 秒が無音になっていた）。
            // 余った分は止めたあとで頭合わせのときに捨てる
            // 32bit float は MOV（lpcm）のときだけ（MP4 の AAC は 0 dBFS を超えられない）
            val float = c.container == VideoContainer.MOV && audio?.params?.floatRec == true
            if (audio != null && audio.beginRecording(c.audioOrientation, context.cacheDir, float)) engine = audio
            val r = MediaRecorder(context)
            recorder = r
            r.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setOutputFile(fd.fileDescriptor)
            r.setVideoEncoder(c.codec.encoder)
            r.setVideoEncodingBitRate(c.bitrate)
            r.setVideoFrameRate(c.fps)
            r.setVideoSize(c.width, c.height)
            r.setOrientationHint(c.orientationHint)
            r.prepare()
            val surface = r.surface
            r.start()
            return surface
        } catch (e: Exception) {
            cleanup(keep = false)
            throw e
        }
    }

    /**
     * 録画を止めて保存する。1コマも書けていなければ消して null を返す。
     * @param tcStartFrames 開始タイムコード [フレーム]。null = タイムコードを書かない
     * @param videoStartNs 映像の最初のコマの時刻 [ns]（System.nanoTime の時計）。無圧縮の音声の頭合わせに使う。0 = 不明
     * @param nrMeta 埋め込むノイズリダクションの記録（CSV）。null = 書かない
     */
    fun stop(tcStartFrames: Long?, videoStartNs: Long = 0L, nrMeta: (() -> String?)? = null): VideoResult? {
        val ok = runCatching { recorder?.stop() }.isSuccess
        runCatching { recorder?.release() }
        recorder = null
        val cap = engine?.endRecording()
        engine = null
        // 音を最初に書き足す（タイムコードはその後で moov を書き直す）
        if (ok && cap != null) {
            val mov = config?.container == VideoContainer.MOV
            pfd?.let { fd ->
                audioLog = runCatching { com.myfilmcamera.audio.AudioWriter.append(FdIo(fd.fileDescriptor), cap, videoStartNs, mov, context.cacheDir) }
                    .getOrElse { "error: ${it.message}" } + "; " + cap.info
            }
        }
        cap?.main?.delete(); cap?.raw?.delete()
        var frames: Long? = null
        val fps = config?.fps ?: 30
        if (ok && tcStartFrames != null) {
            pfd?.let { fd -> frames = runCatching { Mp4Timecode.write(FdIo(fd.fileDescriptor), tcStartFrames, fps) }.getOrNull() }
        }
        if (ok && config?.container == VideoContainer.MOV) {
            pfd?.let { fd -> runCatching { Mp4Timecode.markQuickTime(FdIo(fd.fileDescriptor)) } }
        }
        // ノイズリダクションの記録は最後に（タイムコードの書き込みが moov を書き直すため、その後で末尾に足す）
        if (ok) {
            val csv = runCatching { nrMeta?.invoke() }.getOrNull()
            if (csv != null) pfd?.let { fd -> runCatching { Mp4NrMeta.append(FdIo(fd.fileDescriptor), csv) } }
        }
        val u = cleanup(keep = ok) ?: return null
        return VideoResult(u, fileName, frames, tcStartFrames?.let { Timecode.format(it, fps) })
    }

    private fun cleanup(keep: Boolean): Uri? {
        runCatching { recorder?.release() }
        recorder = null
        engine?.endRecording()?.let { it.main.delete(); it.raw?.delete() }
        engine = null
        runCatching { pfd?.close() }
        pfd = null
        val u = uri ?: return null
        uri = null
        return if (keep) u.also { MediaFiles.publish(context, it) } else { MediaFiles.discard(context, u); null }
    }

    /** FileDescriptor を位置指定で読み書きする */
    class FdIo(private val fd: FileDescriptor) : Mp4Timecode.Io {
        override fun size(): Long = Os.fstat(fd).st_size
        override fun read(pos: Long, n: Int): ByteArray {
            val b = ByteArray(n)
            var done = 0
            while (done < n) {
                val r = Os.pread(fd, b, done, n - done, pos + done)
                if (r <= 0) error("読み込みに失敗")
                done += r
            }
            return b
        }
        override fun write(pos: Long, data: ByteArray) {
            var done = 0
            while (done < data.size) {
                val w = Os.pwrite(fd, data, done, data.size - done, pos + done)
                if (w <= 0) error("書き込みに失敗")
                done += w
            }
        }
        override fun truncate(length: Long) = Os.ftruncate(fd, length)
    }

    companion object {
        const val WIDTH = 1920
        const val HEIGHT = 1080

        /** つながっている外部マイク */
        fun externalMics(context: Context): List<AudioDeviceInfo> = com.myfilmcamera.audio.AudioEngine.externalMics(context)
    }
}
