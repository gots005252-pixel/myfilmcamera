package com.myfilmcamera.record

import android.content.ContentValues
import android.content.Context
import android.media.MediaRecorder
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.view.Surface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 動画の書き出し。映像は GL で仕上げた絵をサーフェス経由で受け取り（PreviewRenderer が描く）、
 * H.264 + AAC の MP4 として Movies/MyFilmCamera に保存する。
 */
class VideoRecorder(private val context: Context) {

    private var recorder: MediaRecorder? = null
    private var pfd: ParcelFileDescriptor? = null
    private var uri: Uri? = null

    /**
     * 録画を始め、映像の入力サーフェスを返す。
     * @param orientationHint 再生時に回す角度（縦位置で撮ったとき 90 / 270）
     */
    fun start(width: Int, height: Int, fps: Int, audio: Boolean, orientationHint: Int): Surface {
        val resolver = context.contentResolver
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "MFC_$stamp.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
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
            if (audio) r.setAudioSource(MediaRecorder.AudioSource.CAMCORDER)
            r.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setOutputFile(fd.fileDescriptor)
            r.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            r.setVideoEncodingBitRate(BITRATE)
            r.setVideoFrameRate(fps)
            r.setVideoSize(width, height)
            if (audio) {
                r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                r.setAudioSamplingRate(48_000)
                r.setAudioEncodingBitRate(192_000)
                r.setAudioChannels(2)
            }
            r.setOrientationHint(orientationHint)
            r.prepare()
            val surface = r.surface
            r.start()
            return surface
        } catch (e: Exception) {
            cleanup(keep = false)
            throw e
        }
    }

    /** 録画を止めて保存する。1コマも書けていなければ消して null を返す */
    fun stop(): Uri? {
        val ok = runCatching { recorder?.stop() }.isSuccess
        return cleanup(keep = ok)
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

    companion object {
        private const val FOLDER = "Movies/MyFilmCamera"
        private const val BITRATE = 20_000_000
        const val WIDTH = 1920
        const val HEIGHT = 1080
    }
}
