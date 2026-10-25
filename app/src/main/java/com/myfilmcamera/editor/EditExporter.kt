package com.myfilmcamera.editor

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLUtils
import android.os.Handler
import android.os.HandlerThread
import android.provider.MediaStore
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.Surface
import com.myfilmcamera.gallery.MediaItem
import com.myfilmcamera.record.Mp4Timecode
import com.myfilmcamera.record.VideoRecorder
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 編集の書き出し。各片をデコードして GL で描き（テロップを重ね）、エンコードし直す（コマ単位で切れる）。
 * 音声は先に1本につないでおき、MP4 は AAC に、MOV は無圧縮 24bit のまま書き足す。
 * タイムコードは最初の片の元のタイムコードを引き継ぐ。
 */
object EditExporter {
    private const val FOLDER = "Movies/MyFilmCamera"
    private const val TIMEOUT_US = 10_000L

    /** 素材を読み込む（長さ・コマ数・タイムコード・向き・音声の種類） */
    fun load(context: Context, items: List<MediaItem>): List<EditSource> = items.mapIndexed { i, item ->
        val r = MediaMetadataRetriever()
        var w = item.width; var h = item.height; var rot = 0; var dur = item.durationMs * 1000L
        runCatching {
            r.setDataSource(context, item.uri)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()?.let { w = it }
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()?.let { h = it }
            rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.let { dur = it * 1000L }
        }
        runCatching { r.release() }
        var fps = 30
        var hasAudio = false
        val ex = MediaExtractor()
        runCatching {
            ex.setDataSource(context, item.uri, null)
            for (t in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(t)
                val m = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (m.startsWith("video/")) {
                    if (f.containsKey(MediaFormat.KEY_FRAME_RATE)) fps = runCatching { f.getInteger(MediaFormat.KEY_FRAME_RATE) }
                        .getOrElse { f.getFloat(MediaFormat.KEY_FRAME_RATE).toInt() }.coerceIn(1, 240)
                    if (f.containsKey(MediaFormat.KEY_DURATION)) dur = f.getLong(MediaFormat.KEY_DURATION)
                }
                if (m.startsWith("audio/")) hasAudio = true
            }
        }
        ex.release()
        val (tc, lpcm) = runCatching {
            context.contentResolver.openFileDescriptor(item.uri, "r")?.use { pfd ->
                val io = VideoRecorder.FdIo(pfd.fileDescriptor)
                Mp4Timecode.read(io) to (Mp4Timecode.readLpcm(io) != null)
            }
        }.getOrNull() ?: (null to false)
        EditSource(
            uri = item.uri.toString(), name = item.name, label = ('A' + i).toString(),
            durationUs = dur, fps = tc?.second ?: fps, tcStartFrames = tc?.first, tcFps = tc?.second ?: fps,
            width = w, height = h, rotation = rot, lpcm = lpcm, hasAudio = hasAudio || lpcm,
            mov = item.name.endsWith(".mov", ignoreCase = true),
        )
    }

    /**
     * 書き出す。cancelled が true になったら途中でやめて消す。
     * @return 保存した動画の Uri
     */
    fun export(context: Context, e: EditState, progress: (String, Float) -> Unit, cancelled: () -> Boolean): Uri {
        require(e.segments.isNotEmpty()) { "片がありません" }
        val first = e.sources[e.segments[0].src]
        val mov = first.mov
        val useLpcm = mov
        val resolver = context.contentResolver
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val name = "MFC_EDIT_$stamp.${if (mov) "mov" else "mp4"}"
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, if (mov) "video/quicktime" else "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, FOLDER)
            put(MediaStore.Video.Media.DATE_TAKEN, System.currentTimeMillis())
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
            ?: error("MediaStoreへの登録に失敗")
        val pcm = File(context.cacheDir, "edit_audio.pcm")
        try {
            // 1. 音声をつなぐ
            val hasAudio = e.segments.indices.any { e.sources[e.audioFor(it).first].hasAudio }
            val audioFrames = if (hasAudio) EditAudio.render(context, e, pcm, { progress("音声", it) }, cancelled) else 0L
            if (cancelled()) error("中止しました")

            // 2. 映像（＋MP4 なら AAC）を書き出す
            resolver.openFileDescriptor(uri, "rw")!!.use { out ->
                VideoJob(context, e, out.fileDescriptor, if (hasAudio && !useLpcm) pcm else null, audioFrames, progress, cancelled).run()
                if (cancelled()) error("中止しました")
                val io = VideoRecorder.FdIo(out.fileDescriptor)
                // 3. MOV：無圧縮の音声を書き足す
                if (hasAudio && useLpcm && audioFrames > 0) {
                    progress("音声を書き込み中", 1f)
                    RandomAccessFile(pcm, "r").use { raf ->
                        Mp4Timecode.appendLpcm(io, EditAudio.RATE, EditAudio.CH, audioFrames) { from, n ->
                            val b = ByteArray(n * EditAudio.BPF)
                            raf.seek(from * EditAudio.BPF); raf.readFully(b); b
                        }
                    }
                }
                // 4. タイムコード（最初の片の元のタイムコード）
                e.outputTc()?.let { (f, fps) -> runCatching { Mp4Timecode.write(io, f, fps) } }
                if (mov) runCatching { Mp4Timecode.markQuickTime(io) }
            }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            return uri
        } catch (ex: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw ex
        } finally {
            pcm.delete()
        }
    }

    // ------------------------------------------------------------ 映像

    private class VideoJob(
        val context: Context,
        val e: EditState,
        val fd: java.io.FileDescriptor,
        /** MP4 のときに AAC にする音声（null = 音なし、または MOV で後から書き足す） */
        val pcm: File?,
        val audioFrames: Long,
        val progress: (String, Float) -> Unit,
        val cancelled: () -> Boolean,
    ) {
        private val first = e.sources[e.segments[0].src]
        /** 出力の大きさ（最初の素材の符号化の大きさ・向き） */
        private val outW = (first.width / 2 * 2).coerceAtLeast(16)
        private val outH = (first.height / 2 * 2).coerceAtLeast(16)
        private val outRot = first.rotation
        private val fps = first.fps

        private lateinit var muxer: MediaMuxer
        private var muxStarted = false
        private var videoTrack = -1
        private var audioTrack = -1
        private val pendingAudio = ArrayList<Pair<ByteArray, MediaCodec.BufferInfo>>()

        private lateinit var enc: MediaCodec
        private var aenc: MediaCodec? = null
        private var pcmRaf: RandomAccessFile? = null
        private var audioFed = 0L
        private var audioInDone = false
        private var audioOutDone = false

        // EGL
        private var dpy: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var ctx: EGLContext = EGL14.EGL_NO_CONTEXT
        private var surf: EGLSurface = EGL14.EGL_NO_SURFACE
        private var oesProg = 0
        private var bmpProg = 0
        private var oesTex = 0
        private var titleTex = 0
        private var titleShown: Long = -1L
        private lateinit var st: SurfaceTexture
        private lateinit var decSurface: Surface
        private val frameLock = Object()
        private var frameReady = false
        private val tex = FloatArray(16)
        private val cbThread = HandlerThread("EditFrames").apply { start() }

        fun run() {
            muxer = MediaMuxer(fd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            if (outRot != 0) muxer.setOrientationHint(outRot)
            val mime = MediaFormat.MIMETYPE_VIDEO_AVC
            // エンコーダが受け付けるビットレート・コマ数の範囲に収める（超えると設定で失敗する）
            val want = if (outW * outH > 2_500_000) 80_000_000 else 40_000_000
            val list = android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS)
            val probe = MediaFormat.createVideoFormat(mime, outW, outH)
            val encName = list.findEncoderForFormat(probe)
            val caps = encName?.let { n -> list.codecInfos.firstOrNull { it.name == n }?.getCapabilitiesForType(mime)?.videoCapabilities }
            val bitrate = caps?.bitrateRange?.clamp(want) ?: 20_000_000
            val vf = MediaFormat.createVideoFormat(mime, outW, outH).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, fps.coerceIn(1, 60))
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            enc = if (encName != null) MediaCodec.createByCodecName(encName) else MediaCodec.createEncoderByType(mime)
            try {
                enc.configure(vf, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            } catch (e: Exception) {
                // 控えめな設定でやり直す
                vf.setInteger(MediaFormat.KEY_BIT_RATE, 20_000_000)
                vf.setInteger(MediaFormat.KEY_FRAME_RATE, 30)
                enc.reset()
                enc.configure(vf, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            }
            val input = enc.createInputSurface()
            enc.start()
            if (pcm != null && audioFrames > 0) {
                pcmRaf = RandomAccessFile(pcm, "r")
                val af = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, EditAudio.RATE, EditAudio.CH).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_BIT_RATE, 256_000)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
                }
                aenc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).also { it.configure(af, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); it.start() }
            } else { audioInDone = true; audioOutDone = true }
            try {
                setupGl(input)
                val total = e.totalUs.coerceAtLeast(1L)
                var base = 0L
                for ((i, seg) in e.segments.withIndex()) {
                    if (cancelled()) return
                    renderSegment(seg, base) { t -> progress("映像 ${i + 1}/${e.segments.size}", (t.toFloat() / total).coerceIn(0f, 1f)) }
                    base += seg.lenUs
                }
                enc.signalEndOfInputStream()
                drainVideo(true)
                // 残りの音声
                feedAudioUntil(Long.MAX_VALUE)
                while (!audioOutDone) { feedAudioUntil(Long.MAX_VALUE); drainAudio(); if (!audioOutDone) Thread.sleep(2) }
                if (!muxStarted) error("映像を書き出せませんでした（コマが1枚も出ませんでした）")
                muxer.stop()
            } finally {
                runCatching { muxer.release() }
                runCatching { enc.stop() }; runCatching { enc.release() }
                runCatching { aenc?.stop() }; runCatching { aenc?.release() }
                runCatching { pcmRaf?.close() }
                releaseGl()
                input.release()
                cbThread.quitSafely()
            }
        }

        // ---------------------------------------------------- 片ごとのデコード

        private fun renderSegment(seg: Segment, baseUs: Long, onProgress: (Long) -> Unit) {
            val src = e.sources[seg.src]
            val ex = MediaExtractor()
            ex.setDataSource(context, Uri.parse(src.uri), null)
            val ti = (0 until ex.trackCount).first { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
            val fmt = ex.getTrackFormat(ti)
            // 向きはこちらで回すので、デコーダには回させない（二重に回るのを防ぐ）
            if (fmt.containsKey(MediaFormat.KEY_ROTATION)) fmt.setInteger(MediaFormat.KEY_ROTATION, 0)
            ex.selectTrack(ti)
            ex.seekTo(seg.inUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val dec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            dec.configure(fmt, decSurface, null, 0)
            dec.start()
            val info = MediaCodec.BufferInfo()
            var inDone = false
            // 片の中で最後に出したコマ（同じ時刻のコマを2度書かない）
            var lastOut = -1L
            try {
                while (!cancelled()) {
                    if (!inDone) {
                        val ii = dec.dequeueInputBuffer(TIMEOUT_US)
                        if (ii >= 0) {
                            val t = ex.sampleTime
                            // 終わりより少し先（並べ替えのある符号化のため）まで入れる
                            if (t < 0 || t > seg.outUs + 300_000) {
                                dec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inDone = true
                            } else {
                                val size = ex.readSampleData(dec.getInputBuffer(ii)!!, 0)
                                dec.queueInputBuffer(ii, 0, size, t, 0)
                                ex.advance()
                            }
                        }
                    }
                    val oi = dec.dequeueOutputBuffer(info, TIMEOUT_US)
                    if (oi >= 0) {
                        val pts = info.presentationTimeUs
                        val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        val use = info.size > 0 && pts >= seg.inUs && pts < seg.outUs && pts > lastOut
                        dec.releaseOutputBuffer(oi, use)
                        if (use && awaitFrame()) {
                            val outPts = baseUs + (pts - seg.inUs)
                            draw(src, outPts)
                            EGLExt.eglPresentationTimeANDROID(dpy, surf, outPts * 1000L)
                            EGL14.eglSwapBuffers(dpy, surf)
                            lastOut = pts
                            drainVideo(false)
                            feedAudioUntil(outPts)
                            drainAudio()
                            onProgress(outPts)
                        }
                        if (eos || pts >= seg.outUs) break
                    }
                }
            } finally {
                runCatching { dec.stop() }; runCatching { dec.release() }
                ex.release()
            }
        }

        private var missed = 0

        /** デコードしたコマが届くのを待つ。届かなければ false（そのコマは飛ばす。続けば失敗） */
        private fun awaitFrame(): Boolean {
            synchronized(frameLock) {
                val until = System.currentTimeMillis() + 1500
                while (!frameReady) {
                    val left = until - System.currentTimeMillis()
                    if (left <= 0) {
                        if (++missed > 10) error("デコードしたコマが届きません")
                        return false
                    }
                    frameLock.wait(left)
                }
                frameReady = false
            }
            missed = 0
            st.updateTexImage()
            st.getTransformMatrix(tex)
            return true
        }

        // ---------------------------------------------------- 符号化の取り出し

        private fun drainVideo(endOfStream: Boolean) {
            val info = MediaCodec.BufferInfo()
            while (true) {
                val oi = enc.dequeueOutputBuffer(info, if (endOfStream) TIMEOUT_US else 0)
                when {
                    oi == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!endOfStream) return
                    oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> { videoTrack = muxer.addTrack(enc.outputFormat); maybeStart() }
                    oi >= 0 -> {
                        val buf = enc.getOutputBuffer(oi)!!
                        if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) info.size = 0
                        if (info.size > 0) {
                            // 音声の形式が分かるまで（開始前）は、音声を先に回してから書く
                            val until = System.currentTimeMillis() + 3000
                            while (!muxStarted && aenc != null && audioTrack < 0 && !audioOutDone && System.currentTimeMillis() < until) {
                                feedAudioUntil(info.presentationTimeUs + 100_000); drainAudio(); Thread.sleep(1)
                            }
                            if (!muxStarted && audioTrack < 0) { runCatching { aenc?.stop() }; aenc = null; audioInDone = true; audioOutDone = true }
                            maybeStart()
                            if (muxStarted) {
                                buf.position(info.offset); buf.limit(info.offset + info.size)
                                muxer.writeSampleData(videoTrack, buf, info)
                            }
                        }
                        enc.releaseOutputBuffer(oi, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return
                    }
                }
            }
        }

        private fun maybeStart() {
            if (muxStarted || videoTrack < 0) return
            if (aenc != null && audioTrack < 0) return
            muxer.start(); muxStarted = true
            for ((b, i) in pendingAudio) muxer.writeSampleData(audioTrack, ByteBuffer.wrap(b), i)
            pendingAudio.clear()
        }

        /** 音声を時刻 untilUs まで AAC エンコーダに入れる */
        private fun feedAudioUntil(untilUs: Long) {
            val a = aenc ?: return
            val raf = pcmRaf ?: return
            while (!audioInDone) {
                val target = if (untilUs == Long.MAX_VALUE) audioFrames else minOf(audioFrames, (untilUs + 50_000) * EditAudio.RATE / 1_000_000L)
                if (audioFed >= target) {
                    if (audioFed >= audioFrames) {
                        val ii = a.dequeueInputBuffer(TIMEOUT_US)
                        if (ii < 0) return
                        a.queueInputBuffer(ii, 0, 0, audioFed * 1_000_000L / EditAudio.RATE, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        audioInDone = true
                    }
                    return
                }
                val ii = a.dequeueInputBuffer(0)
                if (ii < 0) return
                val buf = a.getInputBuffer(ii)!!
                val n = minOf((target - audioFed).toInt(), buf.capacity() / (EditAudio.CH * 2), 1024)
                val raw = ByteArray(n * EditAudio.BPF)
                raf.seek(audioFed * EditAudio.BPF); raf.readFully(raw)
                // 24bit → 16bit（四捨五入）
                buf.clear(); buf.order(ByteOrder.LITTLE_ENDIAN)
                for (k in 0 until n * EditAudio.CH) {
                    val v = (raw[k * 3].toInt() and 0xFF) or ((raw[k * 3 + 1].toInt() and 0xFF) shl 8) or (raw[k * 3 + 2].toInt() shl 16)
                    buf.putShort(((v + 128) shr 8).coerceIn(-32768, 32767).toShort())
                }
                a.queueInputBuffer(ii, 0, n * EditAudio.CH * 2, audioFed * 1_000_000L / EditAudio.RATE, 0)
                audioFed += n
            }
        }

        private fun drainAudio() {
            val a = aenc ?: return
            val info = MediaCodec.BufferInfo()
            while (true) {
                val oi = a.dequeueOutputBuffer(info, 0)
                when {
                    oi == MediaCodec.INFO_TRY_AGAIN_LATER -> return
                    oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> { audioTrack = muxer.addTrack(a.outputFormat); maybeStart() }
                    oi >= 0 -> {
                        val buf = a.getOutputBuffer(oi)!!
                        if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) info.size = 0
                        if (info.size > 0) {
                            buf.position(info.offset); buf.limit(info.offset + info.size)
                            if (muxStarted) muxer.writeSampleData(audioTrack, buf, info)
                            else {
                                val b = ByteArray(info.size); buf.get(b)
                                pendingAudio += b to MediaCodec.BufferInfo().also { it.set(0, info.size, info.presentationTimeUs, info.flags) }
                            }
                        }
                        a.releaseOutputBuffer(oi, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) { audioOutDone = true; return }
                    }
                }
            }
        }

        // ---------------------------------------------------- GL

        private fun setupGl(input: Surface) {
            dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val ver = IntArray(2)
            EGL14.eglInitialize(dpy, ver, 0, ver, 1)
            val attrs = intArrayOf(
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR, EGL_RECORDABLE_ANDROID, 1, EGL14.EGL_NONE,
            )
            val cfgs = arrayOfNulls<EGLConfig>(1)
            val num = IntArray(1)
            EGL14.eglChooseConfig(dpy, attrs, 0, cfgs, 0, 1, num, 0)
            val cfg = cfgs[0] ?: error("EGL の設定が見つかりません")
            ctx = EGL14.eglCreateContext(dpy, cfg, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
            surf = EGL14.eglCreateWindowSurface(dpy, cfg, input, intArrayOf(EGL14.EGL_NONE), 0)
            EGL14.eglMakeCurrent(dpy, surf, surf, ctx)
            oesProg = program(VERT, OES_FRAG)
            bmpProg = program(VERT, BMP_FRAG)
            val t = IntArray(2)
            GLES30.glGenTextures(2, t, 0)
            oesTex = t[0]; titleTex = t[1]
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, titleTex)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            st = SurfaceTexture(oesTex)
            st.setOnFrameAvailableListener({ synchronized(frameLock) { frameReady = true; frameLock.notifyAll() } }, Handler(cbThread.looper))
            decSurface = Surface(st)
        }

        private fun releaseGl() {
            runCatching { decSurface.release() }
            runCatching { st.release() }
            if (dpy != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                EGL14.eglDestroySurface(dpy, surf)
                EGL14.eglDestroyContext(dpy, ctx)
                EGL14.eglTerminate(dpy)
            }
        }

        private val quad: ByteBuffer = ByteBuffer.allocateDirect(4 * 4 * 4).order(ByteOrder.nativeOrder())

        /** 1コマ描く：素材の絵（向き・大きさを出力に合わせて収める）＋テロップ */
        private fun draw(src: EditSource, outPts: Long) {
            GLES30.glViewport(0, 0, outW, outH)
            GLES30.glClearColor(0f, 0f, 0f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            // 出力の符号化の向きで見た、素材の絵の回転と大きさ
            val dRot = ((src.rotation - outRot) % 360 + 360) % 360
            val sw = if (dRot % 180 == 0) src.width else src.height
            val sh = if (dRot % 180 == 0) src.height else src.width
            val scale = minOf(outW.toFloat() / sw, outH.toFloat() / sh)
            val hx = sw * scale / outW
            val hy = sh * scale / outH
            // 四隅（左下・右下・左上・右上）の位置と、元の絵の座標（回転を反映）
            val uv = arrayOf(floatArrayOf(0f, 0f), floatArrayOf(1f, 0f), floatArrayOf(0f, 1f), floatArrayOf(1f, 1f))
            val r = (dRot / 90) % 4
            fun rot(p: FloatArray): FloatArray { var x = p[0]; var y = p[1]; repeat(r) { val nx = y; val ny = 1f - x; x = nx; y = ny }; return floatArrayOf(x, y) }
            val pos = arrayOf(floatArrayOf(-hx, -hy), floatArrayOf(hx, -hy), floatArrayOf(-hx, hy), floatArrayOf(hx, hy))
            quad.clear()
            for (k in 0..3) { val t = rot(uv[k]); quad.putFloat(pos[k][0]).putFloat(pos[k][1]).putFloat(t[0]).putFloat(t[1]) }
            drawQuad(oesProg, GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex, tex)

            // テロップ（同じ時刻に複数あれば重ねる。表示中のものが変わったときだけ描き直す）
            val titles = e.titleAt(outPts)
            if (titles.isNotEmpty()) {
                val key = titles.fold(17L) { a, t -> a * 31 + t.hashCode() }
                if (key != titleShown) { uploadTitles(titles); titleShown = key }
                quad.clear()
                val full = arrayOf(floatArrayOf(-1f, -1f, 0f, 1f), floatArrayOf(1f, -1f, 1f, 1f), floatArrayOf(-1f, 1f, 0f, 0f), floatArrayOf(1f, 1f, 1f, 0f))
                for (p in full) quad.putFloat(p[0]).putFloat(p[1]).putFloat(p[2]).putFloat(p[3])
                GLES30.glEnable(GLES30.GL_BLEND)
                GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
                drawQuad(bmpProg, GLES30.GL_TEXTURE_2D, titleTex, IDENTITY)
                GLES30.glDisable(GLES30.GL_BLEND)
            }
        }

        private fun drawQuad(prog: Int, target: Int, texId: Int, m: FloatArray) {
            GLES30.glUseProgram(prog)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(target, texId)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(prog, "uTex"), 0)
            GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(prog, "uTexM"), 1, false, m, 0)
            val aPos = GLES30.glGetAttribLocation(prog, "aPos")
            val aUv = GLES30.glGetAttribLocation(prog, "aUv")
            quad.position(0)
            GLES30.glVertexAttribPointer(aPos, 2, GLES30.GL_FLOAT, false, 16, quad)
            GLES30.glEnableVertexAttribArray(aPos)
            quad.position(8)
            GLES30.glVertexAttribPointer(aUv, 2, GLES30.GL_FLOAT, false, 16, quad)
            GLES30.glEnableVertexAttribArray(aUv)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        }

        /** テロップを、見たときの向き（回転後）で描いた透明な絵にして、符号化の向きへ回して載せる */
        private fun uploadTitles(titles: List<Title>) {
            val dispW = if (outRot % 180 == 0) outW else outH
            val dispH = if (outRot % 180 == 0) outH else outW
            val bmp = renderTitles(titles, dispW, dispH)
            val coded = if (outRot == 0) bmp else Bitmap.createBitmap(bmp, 0, 0, dispW, dispH, Matrix().apply { postRotate(-outRot.toFloat()) }, true)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, titleTex)
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, coded, 0)
            if (coded !== bmp) coded.recycle()
            bmp.recycle()
        }
    }

    /** テロップの絵（透明の上に白い字・黒い縁と影）。見たときの向きの大きさで */
    fun renderTitles(titles: List<Title>, w: Int, h: Int): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val short = minOf(w, h)
        for (t in titles) {
            val size = short * t.size.ratio * 1.6f
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = size; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD); color = Color.WHITE
            }
            val stroke = TextPaint(paint).apply { style = Paint.Style.STROKE; strokeWidth = size * 0.12f; color = Color.BLACK; strokeJoin = Paint.Join.ROUND }
            val maxW = (w * 0.9f).toInt()
            fun layout(p: TextPaint) = StaticLayout.Builder.obtain(t.text, 0, t.text.length, p, maxW).setAlignment(Layout.Alignment.ALIGN_CENTER).build()
            val l = layout(paint); val ls = layout(stroke)
            val margin = h * 0.06f
            val y = when (t.pos) {
                TitlePos.TOP -> margin
                TitlePos.MIDDLE -> (h - l.height) / 2f
                TitlePos.BOTTOM -> h - margin - l.height
            }
            c.save()
            c.translate((w - maxW) / 2f, y)
            ls.draw(c)
            l.draw(c)
            c.restore()
        }
        return bmp
    }

    // ------------------------------------------------------------ シェーダ

    private const val EGL_RECORDABLE_ANDROID = 0x3142
    private val IDENTITY = FloatArray(16).also { android.opengl.Matrix.setIdentityM(it, 0) }

    private const val VERT = """#version 300 es
in vec2 aPos;
in vec2 aUv;
uniform mat4 uTexM;
out vec2 vUv;
void main() {
    gl_Position = vec4(aPos, 0.0, 1.0);
    vUv = (uTexM * vec4(aUv, 0.0, 1.0)).xy;
}
"""
    private const val OES_FRAG = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision mediump float;
in vec2 vUv;
uniform samplerExternalOES uTex;
out vec4 o;
void main() { o = vec4(texture(uTex, vUv).rgb, 1.0); }
"""
    private const val BMP_FRAG = """#version 300 es
precision mediump float;
in vec2 vUv;
uniform sampler2D uTex;
out vec4 o;
void main() { o = texture(uTex, vUv); }
"""

    private fun program(vs: String, fs: String): Int {
        fun sh(type: Int, src: String): Int {
            val s = GLES30.glCreateShader(type)
            GLES30.glShaderSource(s, src); GLES30.glCompileShader(s)
            val ok = IntArray(1); GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) error("シェーダ：" + GLES30.glGetShaderInfoLog(s))
            return s
        }
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, sh(GLES30.GL_VERTEX_SHADER, vs))
        GLES30.glAttachShader(p, sh(GLES30.GL_FRAGMENT_SHADER, fs))
        GLES30.glLinkProgram(p)
        return p
    }
}
