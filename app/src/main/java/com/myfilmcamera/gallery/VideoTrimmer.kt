package com.myfilmcamera.gallery

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.provider.MediaStore
import com.myfilmcamera.record.Mp4NrMeta
import com.myfilmcamera.record.Mp4Timecode
import com.myfilmcamera.record.VideoRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer

/**
 * 動画の切り出し。再圧縮せずにそのまま写すので画質は落ちない。
 * 開始はその手前のキーフレームからになる（数フレーム前から始まることがある）。
 * タイムコードがあれば、切り出した位置に合わせて書き直す。
 */
object VideoTrimmer {
    private const val FOLDER = "Movies/MyFilmCamera"

    /** 映像のキーフレームの時刻 [ms]（切り出しの開始に使える位置） */
    suspend fun keyFramesMs(context: Context, uri: Uri): LongArray = withContext(Dispatchers.IO) {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(context, uri, null)
            val v = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
                ?: return@withContext LongArray(0)
            ex.selectTrack(v)
            val out = ArrayList<Long>()
            var last = -1L
            // キーフレームからキーフレームへ跳ぶ（全コマを読まない）
            ex.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            while (true) {
                val t = ex.sampleTime
                if (t < 0) break
                if ((ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0 && t != last) { out += t / 1000; last = t }
                ex.seekTo(t + 1, MediaExtractor.SEEK_TO_NEXT_SYNC)
                if (ex.sampleTime <= t) break
            }
            out.toLongArray()
        } catch (e: Exception) {
            LongArray(0)
        } finally {
            ex.release()
        }
    }

    suspend fun trim(context: Context, item: MediaItem, startUs: Long, endUs: Long): Uri = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val base = item.name.substringBeforeLast('.')
        val mov = item.name.endsWith(".mov", ignoreCase = true)
        // 元の無圧縮の音声（MOV）。MediaExtractor は 24bit の無圧縮を読めないので、自前で写す
        val lpcm = runCatching {
            resolver.openFileDescriptor(item.uri, "r")?.use { Mp4Timecode.readLpcm(VideoRecorder.FdIo(it.fileDescriptor)) }
        }.getOrNull()
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "${base}_trim_${System.currentTimeMillis() % 100000}.${if (mov) "mov" else "mp4"}")
            put(MediaStore.Video.Media.MIME_TYPE, if (mov) "video/quicktime" else "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, FOLDER)
            put(MediaStore.Video.Media.DATE_TAKEN, item.dateMs)
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
            ?: error("MediaStoreへの登録に失敗")
        val extractors = ArrayList<MediaExtractor>()
        try {
            resolver.openFileDescriptor(uri, "rw")!!.use { out ->
                val muxer = MediaMuxer(out.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                class Track(val ex: MediaExtractor, val mux: Int, val video: Boolean)
                val tracks = ArrayList<Track>()
                var maxInput = 1 shl 20
                val probe = MediaExtractor().apply { setDataSource(context, item.uri, null) }
                for (i in 0 until probe.trackCount) {
                    val f = probe.getTrackFormat(i)
                    val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                    val video = mime.startsWith("video/")
                    if (!video && !mime.startsWith("audio/")) continue   // タイムコードなどは後で書き直す
                    if (!video && (lpcm != null || mime == MediaFormat.MIMETYPE_AUDIO_RAW)) continue   // 無圧縮は後で写す
                    if (video && f.containsKey(MediaFormat.KEY_ROTATION)) muxer.setOrientationHint(f.getInteger(MediaFormat.KEY_ROTATION))
                    if (f.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) maxInput = maxOf(maxInput, f.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                    val ex = MediaExtractor().apply { setDataSource(context, item.uri, null); selectTrack(i) }
                    extractors += ex
                    tracks += Track(ex, muxer.addTrack(f), video)
                }
                probe.release()
                if (tracks.isEmpty()) error("映像・音声が見つかりません")

                // 映像のキーフレームを起点にそろえる
                val v = tracks.firstOrNull { it.video }
                v?.ex?.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                val baseUs = v?.ex?.sampleTime?.takeIf { it >= 0 } ?: startUs
                tracks.filter { it !== v }.forEach { it.ex.seekTo(baseUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC) }

                muxer.start()
                val buf = ByteBuffer.allocate(maxInput)
                val info = MediaCodec.BufferInfo()
                val live = tracks.toMutableList()
                while (live.isNotEmpty()) {
                    // 時刻の早いトラックから順に書く（映像と音声を交互に並べる）
                    val t = live.minBy { it.ex.sampleTime.let { s -> if (s < 0) Long.MAX_VALUE else s } }
                    val time = t.ex.sampleTime
                    if (time < 0 || time > endUs) { live.remove(t); continue }
                    if (time < baseUs) { t.ex.advance(); continue }
                    buf.clear()
                    val size = t.ex.readSampleData(buf, 0)
                    if (size < 0) { live.remove(t); continue }
                    val key = (t.ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                    info.set(0, size, time - baseUs, if (key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    muxer.writeSampleData(t.mux, buf, info)
                    t.ex.advance()
                }
                muxer.stop()
                muxer.release()

                // 無圧縮の音声：映像と同じ位置から切り出して写す
                if (lpcm != null) {
                    runCatching {
                        resolver.openFileDescriptor(item.uri, "r")?.use { src ->
                            val read = Mp4Timecode.lpcmReader(VideoRecorder.FdIo(src.fileDescriptor), lpcm)
                            val from = baseUs * lpcm.rate / 1_000_000
                            val to = minOf(lpcm.frames, endUs * lpcm.rate / 1_000_000)
                            if (to > from) Mp4Timecode.appendLpcm(VideoRecorder.FdIo(out.fileDescriptor), lpcm.rate, lpcm.channels, to - from) { f, n ->
                                read(from + f, n)
                            }
                        }
                    }
                }

                // タイムコード：元の開始＋切り出した位置
                val tc = runCatching {
                    resolver.openFileDescriptor(item.uri, "r")?.use { Mp4Timecode.read(VideoRecorder.FdIo(it.fileDescriptor)) }
                }.getOrNull()
                if (tc != null) {
                    val (start, fps) = tc
                    runCatching { Mp4Timecode.write(VideoRecorder.FdIo(out.fileDescriptor), start + baseUs * fps / 1_000_000, fps) }
                }
                if (mov) runCatching { Mp4Timecode.markQuickTime(VideoRecorder.FdIo(out.fileDescriptor)) }
                // ノイズリダクションの記録：切り出した範囲だけを、時刻を合わせて写す
                val meta = runCatching {
                    resolver.openFileDescriptor(item.uri, "r")?.use { Mp4NrMeta.read(VideoRecorder.FdIo(it.fileDescriptor)) }
                }.getOrNull()
                if (meta != null) {
                    runCatching {
                        Mp4NrMeta.append(VideoRecorder.FdIo(out.fileDescriptor), Mp4NrMeta.slice(meta, baseUs / 1e6, endUs / 1e6))
                    }
                }
            }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            uri
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        } finally {
            extractors.forEach { runCatching { it.release() } }
        }
    }
}
