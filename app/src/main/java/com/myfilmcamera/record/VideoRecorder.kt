package com.myfilmcamera.record

import android.content.ContentValues
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaRecorder
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.system.Os
import android.view.Surface
import java.io.FileDescriptor
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 動画の圧縮方式 */
enum class VideoCodec(val label: String, val encoder: Int) {
    H264("H.264", MediaRecorder.VideoEncoder.H264),
    HEVC("H.265", MediaRecorder.VideoEncoder.HEVC),
}

/** 動画の入れ物（拡張子）。中身（映像・音声・タイムコード）は同じで、MOV は QuickTime の印に書き換える */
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

/** 録画の設定 */
data class VideoConfig(
    val width: Int,
    val height: Int,
    val fps: Int,
    val bitrate: Int,
    val codec: VideoCodec,
    val audio: Boolean,
    val mic: MicInput,
    /** 録音の処理（自動音量・雑音除去）を切る */
    val rawAudio: Boolean,
    val orientationHint: Int,
    val container: VideoContainer = VideoContainer.MP4,
)

/** 録画の結果 */
data class VideoResult(val uri: Uri, val name: String, val durationFrames: Long?, val timecode: String?)

/**
 * 動画の書き出し。映像は GL で仕上げた絵をサーフェス経由で受け取り（PreviewRenderer が描く）、
 * MP4 として Movies/MyFilmCamera に保存する。止めたあとでタイムコードトラックを書き足す。
 */
class VideoRecorder(private val context: Context) {

    private var recorder: MediaRecorder? = null
    private var pfd: ParcelFileDescriptor? = null
    private var uri: Uri? = null
    private var config: VideoConfig? = null
    /** 保存するファイル名（拡張子つき） */
    var fileName: String = ""
        private set

    /** 録画を始め、映像の入力サーフェスを返す */
    fun start(c: VideoConfig): Surface {
        config = c
        val resolver = context.contentResolver
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        fileName = "MFC_$stamp.${c.container.ext}"
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Video.Media.MIME_TYPE, c.container.mime)
            put(MediaStore.Video.Media.RELATIVE_PATH, FOLDER)
            put(MediaStore.Video.Media.DATE_TAKEN, System.currentTimeMillis())
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val u = resolver.insert(collection, values) ?: error("MediaStoreへの登録に失敗")
        uri = u
        try {
            val fd = resolver.openFileDescriptor(u, "rw") ?: error("出力先を開けません")
            pfd = fd
            val r = MediaRecorder(context)
            recorder = r
            if (c.audio) {
                r.setAudioSource(
                    if (c.rawAudio && supportsRawAudio(context)) MediaRecorder.AudioSource.UNPROCESSED
                    else MediaRecorder.AudioSource.CAMCORDER
                )
            }
            r.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setOutputFile(fd.fileDescriptor)
            r.setVideoEncoder(c.codec.encoder)
            r.setVideoEncodingBitRate(c.bitrate)
            r.setVideoFrameRate(c.fps)
            r.setVideoSize(c.width, c.height)
            if (c.audio) {
                r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                r.setAudioSamplingRate(48_000)
                r.setAudioEncodingBitRate(256_000)
                r.setAudioChannels(2)
                micDevice(context, c.mic)?.let { r.setPreferredDevice(it) }
            }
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

    /** 録音の大きさ（0〜1、前回呼んでからの最大）。音なしなら 0 */
    fun level(): Float = runCatching { (recorder?.maxAmplitude ?: 0) / 32767f }.getOrDefault(0f)

    /**
     * 録画を止めて保存する。1コマも書けていなければ消して null を返す。
     * @param tcStartFrames 開始タイムコード [フレーム]。null = タイムコードを書かない
     * @param nrMeta 埋め込むノイズリダクションの記録（CSV）。null = 書かない
     */
    fun stop(tcStartFrames: Long?, nrMeta: (() -> String?)? = null): VideoResult? {
        val ok = runCatching { recorder?.stop() }.isSuccess
        runCatching { recorder?.release() }
        recorder = null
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
        runCatching { pfd?.close() }
        pfd = null
        val u = uri ?: return null
        uri = null
        val resolver = context.contentResolver
        return if (keep) {
            resolver.update(u, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            u
        } else {
            runCatching { resolver.delete(u, null, null) }
            null
        }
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
        private const val FOLDER = "Movies/MyFilmCamera"
        const val WIDTH = 1920
        const val HEIGHT = 1080

        /** 外部マイクとして扱う入力（Bluetooth は通話用の音質になるため除く） */
        private val EXTERNAL_TYPES = setOf(
            AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY,
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_LINE_DIGITAL,
        )

        /** つながっている外部マイク */
        fun externalMics(context: Context): List<AudioDeviceInfo> =
            context.getSystemService(AudioManager::class.java)
                .getDevices(AudioManager.GET_DEVICES_INPUTS)
                .filter { it.type in EXTERNAL_TYPES }

        private fun micDevice(context: Context, mic: MicInput): AudioDeviceInfo? = when (mic) {
            MicInput.AUTO -> null
            MicInput.EXTERNAL -> externalMics(context).firstOrNull()
            MicInput.BUILTIN -> context.getSystemService(AudioManager::class.java)
                .getDevices(AudioManager.GET_DEVICES_INPUTS)
                .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
        }

        fun supportsRawAudio(context: Context): Boolean =
            context.getSystemService(AudioManager::class.java)
                .getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
    }
}
