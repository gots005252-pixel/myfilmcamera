package com.myfilmcamera.audio

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import com.myfilmcamera.audio.dsp.AudioChain
import com.myfilmcamera.audio.dsp.AudioParams
import com.myfilmcamera.audio.dsp.AudioProcessing
import com.myfilmcamera.audio.dsp.MonitorMode
import com.myfilmcamera.audio.dsp.Pcm
import com.myfilmcamera.record.MicInput
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 録音の土台（v0.47.0）。MP4 も MOV も、音は常にここで AudioRecord から受け、アプリの処理を通して
 * ファイル（24 bit・48 kHz・2ch）に貯める。映像への書き足し（AAC・lpcm）は録画を止めた後に VideoRecorder が行う。
 *
 * スレッド：読み取り（読むだけ、最優先）→ リングバッファ（4 秒）→ 処理（AudioChain・メーター・モニター・ファイル）。
 * 処理は読み取りより 100 ms 遅らせて進める（操作音の時刻が少し遅れて届いても間に合うように）。
 *
 * 録画していない間も動かしておけば、メーターと雑音の床・校正の学習が録画の前からそろう（待機中のメーター）。
 */
class AudioEngine(private val context: Context, params: AudioParams, private val mic: MicInput, calibDb: FloatArray?) {

    /** いまの設定。広がり・絞り・風・雑音・音量などは [update] で録音を止めずに変えられる */
    @Volatile var params: AudioParams = params
        private set

    /** 画面のメーター（読み出すたびに山をリセット） */
    data class Meter(
        val dbL: Float, val dbR: Float, val clip: Boolean, val wind: Int, val limiting: Boolean, val occluded: Int,
        val silenced: Boolean, val gaps: Int, val degraded: Int, val externalLost: Boolean, val mono: Boolean,
        /** MS のまま書いている（メーターの左 = M、右 = S） */
        val msRaw: Boolean = false,
        /** いまの音の重心：左右の偏り（−1 = 左だけ、+1 = 右だけ。MS のままなら左右に戻して測る） */
        val pan: Float = 0f,
        /** 左右の似かた（1 = 真ん中にまとまる、0 = 広がる、負 = 逆相） */
        val corr: Float = 1f,
        /** その間の大きさ [dBFS]（重心の点の大きさに使う） */
        val rmsDb: Float = -120f,
    )

    /** 録り終えた音（VideoRecorder が映像に書き足す） */
    class Captured(
        val main: File, val raw: File?, val frames: Long, val rawFrames: Long,
        /** 最初のフレームが録れた時刻 [ns]（System.nanoTime の時計） */
        val startNs: Long,
        /** 音の時計の実際の速さ ÷ 48 kHz（ずれの補正に使う。1 = 補正なし） */
        val rateRatio: Double,
        val info: String,
    )

    val rate = 48_000
    private val chain = AudioChain(rate, calibDb).also { it.params = params }

    /** その場で変えられる設定を反映する（restartKey が同じときだけ呼ぶ） */
    fun update(p: AudioParams) {
        params = p
        chain.params = p
        if (p.zoomLink && Build.VERSION.SDK_INT >= 29) fieldSent = -1f   // 次のズームで送り直す
        refreshMonitor()
    }
    private val pcmMain = Pcm(); private val pcmRaw = Pcm()

    private var rec: AudioRecord? = null
    /** 実際に使っている音源・形式（表示・記録用） */
    var sourceLabel = ""
        private set
    var formatLabel = ""
        private set
    private var inChannels = 2
    private var encoding = AudioFormat.ENCODING_PCM_16BIT
    private val processApp get() = params.processing == AudioProcessing.APP

    // マイクの並び（上端のマイクがどのチャンネルか）
    private var topChannel = 1
    @Volatile private var swap = false
    /** 処理に渡している左右が入れ替わっているか（校正は入れ替えない並びで保存する） */
    @Volatile private var chainSwap = false
    private var micInfo = ""

    // リングバッファ（インターリーブの 2ch）
    private val ringFrames = rate * 4
    private val ring = FloatArray(ringFrames * 2)
    @Volatile private var writeIdx = 0L
    @Volatile private var readIdx = 0L
    /**
     * 処理を読み取りより遅らせる分。操作音の抑制が、操作の知らせ（タッチ・キー・衝撃。音より 10〜40 ms 遅れて届く）を
     * 音を処理する前に受け取るため。v0.53.0 で 100 → 60 ms（イヤホンで聞く「録る音」の遅れを詰める）
     */
    private val lag = rate * 6 / 100

    // 時刻：HAL のフレーム位置と時刻の組（最後の 1 組）と、ずれを求めるための組の並び
    @Volatile private var anchorIdx = -1L
    @Volatile private var anchorNs = 0L
    private var kBase = Long.MAX_VALUE
    private var kOver = 0
    private val stamps = ArrayList<LongArray>()   // (HAL の位置, ns)。録画中だけ
    @Volatile private var gaps = 0
    @Volatile private var silenced = false
    @Volatile private var externalLost = false
    private var startedExternal = false

    // 録画
    @Volatile private var recStart = -1L
    @Volatile private var recEnd = Long.MAX_VALUE
    private var mainOut: BufferedOutputStream? = null
    private var rawOut: BufferedOutputStream? = null
    private var mainFile: File? = null
    private var rawFile: File? = null
    @Volatile private var mainFrames = 0L
    @Volatile private var rawFrames = 0L
    private var doneLatch: CountDownLatch? = null

    // メーター
    private val meterLock = Any()
    private var peakL = 0f; private var peakR = 0f; private var clipUntil = 0L
    private var limitUntil = 0L

    // 記録（1 秒ごとの A 行）
    val metaRows = ConcurrentLinkedQueue<Pair<Long, String>>()
    private var secSumL = 0.0; private var secSumR = 0.0; private var secPkL = 0f; private var secPkR = 0f; private var secN = 0

    @Volatile private var running = false
    private var reader: Thread? = null
    private var worker: Thread? = null
    private var sensor: SensorEventListener? = null

    /** ズーム連動の位置（0〜1）。端末に指向性を頼む API にも渡す */
    var zoom01: Float = 0f
        set(v) {
            field = v; chain.zoom01 = v
            // ズーム連動：端末にも頼む（効くかどうかは端末次第。音のテストの fieldDimension で分かる）
            if (params.zoomLink && Build.VERSION.SDK_INT >= 29 && abs(v - fieldSent) > 0.05f) {
                fieldSent = v
                rec?.let { r -> runCatching { r.setPreferredMicrophoneFieldDimension(v) } }
            }
        }
    private var fieldSent = 0f

    /** 学習した校正（止めたあとで保存する） */
    val calibration: FloatArray get() = chain.calibration.copyOf().also { c -> if (chainSwap) for (i in c.indices) c[i] = -c[i] }
    /** 校正を学習した長さ [s] */
    val calibSeconds: Float get() = chain.stats.calibSeconds
    /** いま掛かっている音量 [dB] */
    val gainNowDb: Float get() = chain.stats.gainDb
    /** 外部マイクで録っている */
    val external: Boolean get() = startedExternal

    // ------------------------------------------------------------ 開始・停止

    /** 音源を開いて動かし始める。開けなければ false */
    fun start(): Boolean {
        // 内蔵マイクで左右が同じ（片方のマイクを両方に写した）音源は飛ばし、次の音源を試す
        val skip = HashSet<String>()
        var r: AudioRecord
        while (true) {
            r = open(skip) ?: return false
            r.startRecording()
            if (r.recordingState != AudioRecord.RECORDSTATE_RECORDING) { runCatching { r.release() }; skip += sourceLabel; continue }
            val routed = r.routedDevice
            startedExternal = routed != null && routed.type in EXTERNAL_TYPES
            if (startedExternal || inChannels < 2 || isStereo(r)) break
            monoSkipped += sourceLabel
            runCatching { r.stop() }; r.release(); skip += sourceLabel
        }
        rec = r
        running = true
        readMicLayout(r)
        chain.externalMic = startedExternal
        if (params.zoomLink && Build.VERSION.SDK_INT >= 29) runCatching { r.setPreferredMicrophoneFieldDimension(0f) }
        monDirty = true
        if (params.clickSuppress && processApp) startShockSensor()
        reader = Thread({
            runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO) }
            readLoop(r)
        }, "AudioReader").apply { start() }
        worker = Thread({ workLoop() }, "AudioDsp").apply { priority = Thread.NORM_PRIORITY + 2; start() }
        return true
    }

    fun stop() {
        running = false
        runCatching { reader?.join(1000) }
        runCatching { worker?.join(2000) }
        runCatching { rec?.stop() }
        runCatching { rec?.release() }
        rec = null
        closeMonitor()
        sensor?.let { runCatching { context.getSystemService(SensorManager::class.java).unregisterListener(it) } }
        sensor = null
        closeFiles()
    }

    /** 左右が同じで飛ばした音源（表示・記録用） */
    val monoSkipped = ArrayList<String>()

    /** 0.3 秒読んで、左右が本当に別の音か（同じなら片方のマイクを両方に写している） */
    private fun isStereo(r: AudioRecord): Boolean {
        val n = rate * 3 / 10 * inChannels
        var d = 0.0; var s = 0.0; var got = 0
        val b24 = if (encoding == AudioFormat.ENCODING_PCM_24BIT_PACKED) ByteArray(n * 3) else null
        val fl = if (encoding == AudioFormat.ENCODING_PCM_FLOAT) FloatArray(n) else null
        val sh = if (encoding == AudioFormat.ENCODING_PCM_16BIT) ShortArray(n) else null
        while (got < n) {
            val k = when {
                b24 != null -> r.read(b24, got * 3, (n - got) * 3, AudioRecord.READ_BLOCKING).let { if (it > 0) it / 3 else it }
                fl != null -> r.read(fl, got, n - got, AudioRecord.READ_BLOCKING)
                else -> r.read(sh!!, got, n - got, AudioRecord.READ_BLOCKING)
            }
            if (k <= 0) return true
            got += k
        }
        for (i in 0 until got / 2) {
            val a = sample(b24, fl, sh, 2 * i); val b = sample(b24, fl, sh, 2 * i + 1)
            d += (a - b).toDouble() * (a - b); s += (a + b).toDouble() * (a + b)
        }
        // 無音なら判定できないのでステレオとみなす
        return s < 1e-12 || d > 1e-6 * s
    }

    @SuppressLint("MissingPermission")
    private fun open(skip: Set<String>): AudioRecord? {
        val unprocessed = context.getSystemService(AudioManager::class.java)
            .getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
        val sources = when (params.processing) {
            AudioProcessing.DEVICE -> listOf(MediaRecorder.AudioSource.CAMCORDER to "CAMCORDER", MediaRecorder.AudioSource.MIC to "MIC")
            else -> listOfNotNull(
                if (unprocessed) MediaRecorder.AudioSource.UNPROCESSED to "UNPROCESSED" else null,
                MediaRecorder.AudioSource.VOICE_RECOGNITION to "VOICE_RECOGNITION",
                MediaRecorder.AudioSource.MIC to "MIC",
                // どれも内蔵マイクで左右が同じなら、端末の処理が入っても 2 本のステレオを取る
                MediaRecorder.AudioSource.CAMCORDER to "CAMCORDER",
            )
        }.filter { it.second !in skip }
        val device = micDevice(context, mic)
        for (mask in listOf(AudioFormat.CHANNEL_IN_STEREO, AudioFormat.CHANNEL_IN_MONO)) for ((src, name) in sources) for ((enc, label) in listOf(
            AudioFormat.ENCODING_PCM_24BIT_PACKED to "24bit",
            AudioFormat.ENCODING_PCM_FLOAT to "float",
            AudioFormat.ENCODING_PCM_16BIT to "16bit",
        )) {
            val min = AudioRecord.getMinBufferSize(rate, mask, enc)
            if (min <= 0) continue
            val fmt = AudioFormat.Builder().setEncoding(enc).setSampleRate(rate).setChannelMask(mask).build()
            val r = runCatching {
                AudioRecord.Builder().setAudioSource(src).setAudioFormat(fmt).setBufferSizeInBytes(max(min * 4, rate / 2 * 8)).build()
            }.getOrNull() ?: continue
            if (r.state != AudioRecord.STATE_INITIALIZED || r.audioFormat != enc) { r.release(); continue }
            device?.let { r.setPreferredDevice(it) }
            inChannels = r.channelCount
            encoding = enc
            sourceLabel = name
            formatLabel = "$label ${inChannels}ch"
            return r
        }
        return null
    }

    /** 内蔵マイクの位置とチャンネルの対応（分からなければ ch0 = 下端、ch1 = 上端と見なす） */
    private fun readMicLayout(r: AudioRecord) {
        topChannel = 1
        micInfo = "unknown"
        val mics = runCatching { r.activeMicrophones }.getOrNull() ?: return
        val pos = ArrayList<Triple<Int, Float, android.media.MicrophoneInfo.Coordinate3F>>()
        for (m in mics) {
            val p = m.position
            val ch = m.channelMapping.firstOrNull()?.first ?: continue
            if (p == android.media.MicrophoneInfo.POSITION_UNKNOWN) continue
            pos += Triple(ch, p.y, p)
        }
        micInfo = mics.joinToString(";") { m ->
            val p = m.position
            "${m.description}|type=${m.type}|loc=${m.location}|ch=${m.channelMapping.joinToString("/") { "${it.first}:${it.second}" }}|" +
                String.format(Locale.US, "pos=%.3f,%.3f,%.3f", p.x, p.y, p.z) + "|dir=${m.directionality}"
        }
        if (pos.size >= 2) {
            val top = pos.maxBy { it.second }; val bottom = pos.minBy { it.second }
            if (top.first != bottom.first) topChannel = top.first
            val dx = top.third.x - bottom.third.x; val dy = top.third.y - bottom.third.y; val dz = top.third.z - bottom.third.z
            val d = sqrt(dx * dx + dy * dy + dz * dz).toDouble()
            if (d in 0.05..0.3) chain.micSpacing = d
        }
    }

    // ------------------------------------------------------------ 録画

    /** 左右：上端が左（270）なら上端のマイクが L。縦位置はモノラル（または上下のまま） */
    private fun applyOrientation(orientation: Int) {
        val portrait = orientation == 0 || orientation == 180
        val topIsLeft = orientation == 270 || orientation == 0
        val devMaps = params.processing == AudioProcessing.DEVICE   // 端末の処理は向きを自分で見ている（見ていなくても入れ替えない）
        val wantSwap = if (devMaps || inChannels < 2) false else (topIsLeft != (topChannel == 0))
        swap = wantSwap xor params.swapLR
        chain.forceMono = processApp && portrait && params.portraitMono
    }

    /** 待機中の向き（イヤホンで聞く左右・メーターを、録るときと同じにする）。録画中は録り始めの向きのまま */
    fun standbyOrientation(orientation: Int) {
        if (recStart < 0) applyOrientation(orientation)
    }

    /**
     * ここから書き始める。
     * @param orientation 端末の向き（OrientationEventListener を 0・90・180・270 にそろえたもの）
     */
    fun beginRecording(orientation: Int, dir: File): Boolean {
        if (!running) return false
        applyOrientation(orientation)
        val stamp = System.currentTimeMillis()
        val m = File(dir, "rec_main_$stamp.pcm"); val rw = File(dir, "rec_raw_$stamp.pcm")
        mainFile = m; rawFile = if (processApp && params.keepRaw) rw else null
        mainOut = BufferedOutputStream(FileOutputStream(m), 1 shl 20)
        rawOut = rawFile?.let { BufferedOutputStream(FileOutputStream(it), 1 shl 20) }
        mainFrames = 0; rawFrames = 0
        synchronized(stamps) { stamps.clear() }
        doneLatch = CountDownLatch(1)
        recEnd = Long.MAX_VALUE
        // まだ処理していない一番古い所から書く（処理は 100 ms 遅れて進むので、その分さかのぼれる）
        recStart = maxOf(readIdx + 2 * 480, writeIdx - lag)
        return true
    }

    /** 書くのをやめ、録った音を返す（処理の遅れの分が書き終わるまで待つ） */
    fun endRecording(): Captured? {
        val start = recStart
        if (start < 0) return null
        recEnd = writeIdx
        val ok = doneLatch?.await(3, TimeUnit.SECONDS) ?: false
        recStart = -1
        val m = mainFile ?: return null
        closeFiles()
        val startNs = nsOf(start)
        val ratio = measuredRatio()
        val info = "source=$sourceLabel; format=$formatLabel; processing=${params.processing}; scene=${params.scene}; mics=$micInfo; " +
            "top_ch=$topChannel; swap=$swap; mono=${chain.forceMono}; spacing=${String.format(Locale.US, "%.3f", chain.micSpacing)}; " +
            "external=$startedExternal; mono_skipped=$monoSkipped; ms_raw=${if (processApp && chain.stats.msRawOut) 1 else 0}; " +
            "stereo=${params.stereo}; width=${params.width}; focus=${params.focus}; zoom_link=${params.zoomLink}; gaps=$gaps; drift_ppm=${String.format(Locale.US, "%.1f", (ratio - 1) * 1e6)}; flushed=$ok"
        return Captured(m, rawFile, mainFrames, rawFrames, startNs, ratio, info)
    }

    private fun closeFiles() {
        runCatching { mainOut?.close() }; runCatching { rawOut?.close() }
        mainOut = null; rawOut = null
    }

    /** 音の位置（このエンジンの通し番号）→ 録れた時刻 [ns] */
    private fun nsOf(idx: Long): Long {
        val ai = anchorIdx
        return if (ai < 0) System.nanoTime() - (writeIdx - idx) * 1_000_000_000L / rate
        else anchorNs + (idx - ai) * 1_000_000_000L / rate
    }

    /** 時刻 [ns] → 音の位置 */
    private fun idxOf(ns: Long): Long {
        val ai = anchorIdx
        return if (ai < 0) writeIdx - (System.nanoTime() - ns) * rate / 1_000_000_000L
        else ai + (ns - anchorNs) * rate / 1_000_000_000L
    }

    /** 録画中の (HAL の位置, 時刻) から、音の時計の速さを最小二乗で求める。10 秒に満たなければ 1 */
    private fun measuredRatio(): Double {
        val s = synchronized(stamps) { stamps.toList() }
        if (s.size < 8) return 1.0
        val span = (s.last()[1] - s.first()[1]) / 1e9
        if (span < 10) return 1.0
        val x0 = s.first()[0].toDouble(); val y0 = s.first()[1].toDouble()
        var sx = 0.0; var sy = 0.0; var sxx = 0.0; var sxy = 0.0
        for (p in s) { val x = p[0] - x0; val y = p[1] - y0; sx += x; sy += y; sxx += x * x; sxy += x * y }
        val n = s.size
        val slope = (n * sxy - sx * sy) / (n * sxx - sx * sx)   // ns / フレーム
        if (!slope.isFinite() || slope <= 0) return 1.0
        val actual = 1e9 / slope
        val ratio = actual / rate
        return if (abs(ratio - 1) > 1e-3 || abs(ratio - 1) < 5e-6) 1.0 else ratio
    }

    // ------------------------------------------------------------ 操作音

    /** 操作の時刻 [ns]（System.nanoTime の時計）。その前後の急な音を抑える */
    fun addEventNs(ns: Long) {
        if (processApp && params.clickSuppress) chain.addEvent(idxOf(ns))
    }

    private fun startShockSensor() {
        val sm = context.getSystemService(SensorManager::class.java) ?: return
        val acc = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        val offset = SystemClock.elapsedRealtimeNanos() - System.nanoTime()
        val l = object : SensorEventListener {
            private var px = 0f; private var py = 0f; private var pz = 0f; private var last = 0L; private var init = false
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
            override fun onSensorChanged(e: SensorEvent) {
                val x = e.values[0]; val y = e.values[1]; val z = e.values[2]
                if (init) {
                    val j = sqrt((x - px) * (x - px) + (y - py) * (y - py) + (z - pz) * (z - pz))
                    val ns = e.timestamp - offset
                    // 持ち替え・ぶつけた衝撃（1 サンプルで 4 m/s² 以上の変化）。150 ms に 1 回まで
                    if (j > 4f && ns - last > 150_000_000L) { last = ns; addEventNs(ns) }
                }
                px = x; py = y; pz = z; init = true
            }
        }
        sm.registerListener(l, acc, SensorManager.SENSOR_DELAY_GAME)
        sensor = l
    }

    // ------------------------------------------------------------ 読み取り

    private fun readLoop(r: AudioRecord) {
        val frames = rate / 100   // 10 ms
        val n = frames * inChannels
        val b24 = if (encoding == AudioFormat.ENCODING_PCM_24BIT_PACKED) ByteArray(n * 3) else null
        val fl = if (encoding == AudioFormat.ENCODING_PCM_FLOAT) FloatArray(n) else null
        val sh = if (encoding == AudioFormat.ENCODING_PCM_16BIT) ShortArray(n) else null
        val ts = AudioTimestamp()
        var lastCheck = 0L
        var lastSlow = 0L
        val am = context.getSystemService(AudioManager::class.java)
        val tmp = FloatArray(frames * 2)
        while (running) {
            val got = when {
                b24 != null -> r.read(b24, 0, b24.size, AudioRecord.READ_BLOCKING).let { if (it > 0) it / 3 else it }
                fl != null -> r.read(fl, 0, n, AudioRecord.READ_BLOCKING)
                else -> r.read(sh!!, 0, n, AudioRecord.READ_BLOCKING)
            }
            if (got <= 0) { if (got < 0) Thread.sleep(5); continue }
            val f = got / inChannels
            for (i in 0 until f) {
                var a: Float; var b: Float
                if (inChannels == 1) {
                    a = sample(b24, fl, sh, i); b = a
                } else {
                    a = sample(b24, fl, sh, i * inChannels); b = sample(b24, fl, sh, i * inChannels + 1)
                }
                tmp[2 * i] = a; tmp[2 * i + 1] = b
            }
            push(tmp, f)
            if (monMode == MonitorMode.DIRECT) {
                // リングはマイクの並びのまま（左右の入れ替えは処理の側でする）。聞く分だけここで入れ替える
                val sw = swap; val mono = chain.forceMono
                for (i in 0 until f) {
                    val a = tmp[2 * i]; val b = tmp[2 * i + 1]
                    if (mono) { val m = 0.5f * (a + b); tmp[2 * i] = m; tmp[2 * i + 1] = m }
                    else if (sw) { tmp[2 * i] = b; tmp[2 * i + 1] = a }
                }
                writeMonitor(tmp, f)
            }
            val now = System.nanoTime()
            if (now - lastCheck > 250_000_000L) { lastCheck = now; checkTime(r, ts) }
            if (now - lastSlow > 1_000_000_000L) { lastSlow = now; checkRouting(r, am) }
        }
    }

    private fun sample(b24: ByteArray?, fl: FloatArray?, sh: ShortArray?, i: Int): Float = when {
        b24 != null -> Pcm.from24(b24, i * 3)
        fl != null -> fl[i]
        else -> sh!![i] / 32768f
    }

    private fun push(src: FloatArray, frames: Int) {
        var w = writeIdx
        for (i in 0 until frames) {
            val p = ((w % ringFrames) * 2).toInt()
            ring[p] = src[2 * i]; ring[p + 1] = src[2 * i + 1]
            w++
        }
        writeIdx = w
    }

    private val zeros = FloatArray(rate / 100 * 2)
    private fun pushSilence(frames: Long) {
        var left = frames
        while (left > 0) { val k = min(left, (rate / 100).toLong()).toInt(); push(zeros, k); left -= k }
    }

    /** 時刻の組を取り、抜け（読めずに捨てられた分）を見張る */
    private fun checkTime(r: AudioRecord, ts: AudioTimestamp) {
        if (r.getTimestamp(ts, AudioTimestamp.TIMEBASE_MONOTONIC) != AudioRecord.SUCCESS || ts.framePosition <= 0) return
        val k = ts.framePosition - writeIdx
        if (writeIdx < rate * 2) { kBase = min(kBase, k) }
        else if (kBase != Long.MAX_VALUE) {
            // 読み取りが 100 ms 以上遅れたまま 1 秒続く＝その分は捨てられている → 同じ長さの無音を入れて後ろをずらさない
            if (k - kBase > rate / 10) kOver++ else kOver = 0
            if (kOver >= 4) {
                val lost = k - kBase
                pushSilence(lost)
                gaps++
                kOver = 0
            }
        }
        if (kBase != Long.MAX_VALUE) {
            anchorIdx = ts.framePosition - kBase
            anchorNs = ts.nanoTime
        }
        if (recStart >= 0 && recEnd == Long.MAX_VALUE) synchronized(stamps) { stamps += longArrayOf(ts.framePosition, ts.nanoTime) }
    }

    private fun checkRouting(r: AudioRecord, am: AudioManager) {
        if (Build.VERSION.SDK_INT >= 29) {
            silenced = runCatching {
                am.activeRecordingConfigurations.any { it.clientAudioSessionId == r.audioSessionId && it.isClientSilenced }
            }.getOrDefault(false)
        }
        val dev = r.routedDevice
        if (startedExternal && (dev == null || dev.type !in EXTERNAL_TYPES)) externalLost = true
    }

    // ------------------------------------------------------------ 処理

    private fun workLoop() {
        val b = 480
        val l = FloatArray(b); val r = FloatArray(b); val ol = FloatArray(b); val or = FloatArray(b)
        val raw24 = ByteArray(b * 6); val main24 = ByteArray(b * 6)
        val mon = FloatArray(b * 2)
        val d = if (processApp) chain.delay.toLong() else 0L
        var slowSince = 0L; var fastSince = 0L
        fun endOf(e: Long, plus: Long) = if (e == Long.MAX_VALUE) Long.MAX_VALUE else e + plus
        while (true) {
            if (!running) {
                // 止めるとき：書きかけ（終わりが決まっている）なら、処理の遅れの分を無音で押し出して書き終える
                val re = recEnd
                if (recStart < 0 || re == Long.MAX_VALUE || readIdx >= re + d) break
                if (reader?.isAlive == true) { Thread.sleep(2); continue }
                if (writeIdx - readIdx < b) pushSilence(b.toLong())
            } else if (writeIdx - readIdx < lag + b) { Thread.sleep(4); continue }
            val avail = writeIdx - readIdx
            if (avail > ringFrames - rate / 10) {
                // 追いつけずに上書きされた：その分は捨てて無音を書く（抜けとして数える。後ろの時刻はずらさない）
                val skip = writeIdx - lag - b - readIdx
                writeZeros(skip)
                readIdx += skip; gaps++
            }
            val base = readIdx
            // 左右の入れ替え（端末の向き）。変わったら校正（2 本の差）も左右を入れ替えて、同じマイクに効かせ続ける
            val sw = swap
            if (sw != chainSwap) { chain.mirrorCalibration(); chainSwap = sw }
            val li = if (sw) 1 else 0; val ri = 1 - li
            for (i in 0 until b) {
                val p = (((base + i) % ringFrames) * 2).toInt()
                l[i] = ring[p + li]; r[i] = ring[p + ri]
            }
            // 副（処理前）
            val rs = recStart
            val raw = rawOut
            if (rs >= 0 && raw != null) {
                val from = max(0L, rs - base).toInt(); val to = min(b.toLong(), endOf(recEnd, -base)).toInt()
                if (to > from) {
                    for (i in from until to) { pcmRaw.to24(l[i], raw24, (i - from) * 6); pcmRaw.to24(r[i], raw24, (i - from) * 6 + 3) }
                    raw.write(raw24, 0, (to - from) * 6); rawFrames += to - from
                }
            }
            if (processApp) chain.process(l, r, b, ol, or)
            else { System.arraycopy(l, 0, ol, 0, b); System.arraycopy(r, 0, or, 0, b) }
            // 主（処理後）：出力の i 番目は入力の base + i − d 番目
            val mo = mainOut
            if (rs >= 0 && mo != null) {
                val from = max(0L, rs + d - base).toInt(); val to = min(b.toLong(), endOf(recEnd, d - base)).toInt()
                if (to > from) {
                    for (i in from until to) { pcmMain.to24(ol[i], main24, (i - from) * 6); pcmMain.to24(or[i], main24, (i - from) * 6 + 3) }
                    mo.write(main24, 0, (to - from) * 6); mainFrames += to - from
                }
                if (recEnd != Long.MAX_VALUE && base + b >= recEnd + d) { runCatching { mo.flush(); rawOut?.flush() }; doneLatch?.countDown() }
            }
            readIdx = base + b
            meter(ol, or, b)
            manageMonitor(d)
            if (monMode == MonitorMode.RECORDED) {
                // MS のままなら、聞くときだけ LR に戻す（S の量の設定で）
                if (processApp && chain.stats.msRawOut) {
                    val w = params.effectiveWidth(zoom01)
                    for (i in 0 until b) { mon[2 * i] = ol[i] + w * or[i]; mon[2 * i + 1] = ol[i] - w * or[i] }
                } else for (i in 0 until b) { mon[2 * i] = ol[i]; mon[2 * i + 1] = or[i] }
                writeMonitor(mon, b)
            }
            // 間に合わないときは重い段から外し、余裕が続けば戻す
            val behind = writeIdx - readIdx
            val now = System.nanoTime()
            if (behind > rate) { if (slowSince == 0L) slowSince = now; if (now - slowSince > 500_000_000L && chain.degrade < 3) { chain.degrade++; slowSince = now } }
            else slowSince = 0L
            if (behind < rate * 3 / 10 && chain.degrade > 0) { if (fastSince == 0L) fastSince = now; if (now - fastSince > 10_000_000_000L) { chain.degrade--; fastSince = now } }
            else fastSince = 0L
            secondRow(ol, or, b, base)
        }
        doneLatch?.countDown()
    }

    /** 抜けた分の無音を、書いている最中のファイルに足す */
    private fun writeZeros(frames: Long) {
        if (recStart < 0 || frames <= 0) return
        val z = ByteArray(6 * 480)
        val bpf = 6
        var left = frames
        while (left > 0) {
            val k = min(left, 480L).toInt()
            mainOut?.write(z, 0, k * bpf); mainFrames += k
            rawOut?.let { it.write(z, 0, k * bpf); rawFrames += k }
            left -= k
        }
    }

    private var eLL = 0.0; private var eRR = 0.0; private var eLR = 0.0; private var eN = 0

    private fun meter(l: FloatArray, r: FloatArray, n: Int) {
        var a = 0f; var c = 0f
        for (i in 0 until n) { a = max(a, abs(l[i])); c = max(c, abs(r[i])) }
        // 重心：MS のままなら、聞こえる左右（S の量で戻したもの）で測る
        val msw = if (processApp && chain.stats.msRawOut) params.effectiveWidth(zoom01) else -1f
        var ll = 0.0; var rr = 0.0; var lr = 0.0
        for (i in 0 until n) {
            val x = if (msw >= 0f) l[i] + msw * r[i] else l[i]
            val y = if (msw >= 0f) l[i] - msw * r[i] else r[i]
            ll += x * x.toDouble(); rr += y * y.toDouble(); lr += x * y.toDouble()
        }
        synchronized(meterLock) {
            eLL += ll; eRR += rr; eLR += lr; eN += n
            peakL = max(peakL, a); peakR = max(peakR, c)
            if (a > 0.89f || c > 0.89f) clipUntil = System.nanoTime() + 3_000_000_000L
        }
    }

    fun takeMeter(): Meter {
        val (a, c, clip) = synchronized(meterLock) {
            val v = Triple(peakL, peakR, System.nanoTime() < clipUntil); peakL = 0f; peakR = 0f; v
        }
        val (pan, corr, rms) = synchronized(meterLock) {
            val e = eLL + eRR
            val v = if (eN == 0 || e < 1e-12) Triple(0f, 1f, -120f)
                else Triple(((eLL - eRR) / e).toFloat().let { -it }, (eLR / sqrt(eLL * eRR + 1e-24)).toFloat().coerceIn(-1f, 1f),
                    (10 * log10(e / (2.0 * eN) + 1e-20)).toFloat())
            eLL = 0.0; eRR = 0.0; eLR = 0.0; eN = 0; v
        }
        val st = chain.stats
        if (st.grNow > 0.5f) limitUntil = System.nanoTime() + 1_000_000_000L
        val w = if (!processApp) 0 else when { st.windLevel > 0.7f -> 3; st.windLevel > 0.4f -> 2; st.windLevel > 0.15f -> 1; else -> 0 }
        return Meter(db(a), db(c), clip, w, System.nanoTime() < limitUntil, if (processApp) st.occluded else 0, silenced, gaps,
            if (processApp) chain.degrade else 0, externalLost, chain.forceMono || params.width == 0 && processApp,
            processApp && st.msRawOut, pan, corr, rms)
    }

    private var secStartIdx = -1L
    private fun secondRow(l: FloatArray, r: FloatArray, n: Int, base: Long) {
        if (secStartIdx < 0) secStartIdx = base
        for (i in 0 until n) { secSumL += l[i] * l[i].toDouble(); secSumR += r[i] * r[i].toDouble(); secPkL = max(secPkL, abs(l[i])); secPkR = max(secPkR, abs(r[i])) }
        secN += n
        if (secN < rate) return
        if (recStart >= 0) {
            val st = chain.stats
            val d = if (processApp) chain.delay else 0
            val ns = nsOf(secStartIdx - d)
            fun f(v: Float) = String.format(Locale.US, "%.1f", v)
            val row = listOf(
                "A", "", sourceLabel, formatLabel.replace(' ', '_'),
                f(10 * log10(secSumL / secN + 1e-20).toFloat() + 3.01f), f(10 * log10(secSumR / secN + 1e-20).toFloat() + 3.01f),
                f(db(secPkL)), f(db(secPkR)), f(st.noiseDb), String.format(Locale.US, "%.2f", st.windLevel), f(st.nsDepthDb), f(st.gainDb),
                f(st.takeGr()), "", gaps.toString(), st.takeClicks().toString(), st.occluded.toString(), chain.degrade.toString(),
                st.humHz.toString(), if (st.monoInput) "1" else "0", if (startedExternal) "1" else "0", if (silenced) "1" else "0",
                f(st.calibSeconds), ((writeIdx - readIdx) * 1000 / rate).toString(),
            ).joinToString(",")
            metaRows.add(ns to row)
            while (metaRows.size > 600) metaRows.poll()
        }
        secSumL = 0.0; secSumR = 0.0; secPkL = 0f; secPkR = 0f; secN = 0; secStartIdx = -1
    }

    private fun db(x: Float) = if (x <= 1e-6f) -120f else 20 * log10(x)

    // ------------------------------------------------------------ モニター

    private val monLock = Any()
    private var monTrack: AudioTrack? = null
    /** いま鳴らしている音（OFF = 鳴らしていない）。読み取り（直接）と処理（録る音）のどちらが書くかを決める */
    @Volatile private var monMode = MonitorMode.OFF
    @Volatile private var monDirty = true
    /** スピーカーに回された・鳴らないので止めた時刻（2 秒おいてから開き直す） */
    private var monRetryAt = 0L
    private var monCheckNs = 0L
    private var monWritten = 0L
    private var monTarget = 0
    private var monGain = 1f
    /** 開き方の段（0 = float・低遅延、1 = 16bit・低遅延、2 = 16bit・普通）。鳴らなければ次の段へ */
    private var monStage = 0
    private var monShort = false
    private var monShortBuf = ShortArray(0)
    private var monLastHead = -1L
    private var monStuckSince = 0L
    private var monDropped = 0; private var monFilled = 0
    /** 鳴らしている機器の名前（null = 鳴らしていない） */
    @Volatile var monitorName: String? = null
        private set
    /** マイクからイヤホンまでのおおよその遅れ [ms] */
    @Volatile var monitorLatencyMs: Int = 0
        private set
    /** モニターの状態（音声の画面に出す。鳴らないときの手がかり） */
    @Volatile var monitorState: String = "切"
        private set

    /** 機器の抜き差し・設定の変更のあとに呼ぶ（次の処理の回で開く・閉じるを決め直す） */
    fun refreshMonitor() { monDirty = true }

    /** 処理の回ごとに呼ぶ。0.25 秒ごと（または変更のあと）に、開く・閉じる・行き先・鳴っているかを確かめる */
    private fun manageMonitor(dspDelay: Long) {
        val now = System.nanoTime()
        val dirty = monDirty
        if (!dirty && now - monCheckNs < 250_000_000L) return
        monDirty = false; monCheckNs = now
        if (dirty) { monRetryAt = 0L; monStage = 0 }
        val want = params.monitor
        monGain = Math.pow(10.0, params.monitorDb / 20.0).toFloat()
        if (want == MonitorMode.OFF) { closeMonitor(); monitorState = "切"; return }
        val out = headphoneOut(context)
        if (out == null) { closeMonitor(); monitorState = "イヤホンが見つからない（出力：${outputsLabel(context)}）"; return }
        val t = monTrack
        if (t != null && monMode == want) {
            val routed = runCatching { t.routedDevice }.getOrNull()
            // スピーカーに回されたら止める（イヤホンを抜いた直後など）。ハウリングを防ぐ
            if (routed != null && routed.type !in HEADPHONE_TYPES) {
                closeMonitor(); monRetryAt = now + 2_000_000_000L
                monitorState = "スピーカーに回されたので止めた（${typeLabel(routed.type)} ${routed.type}）"; return
            }
            // 鳴っているか：再生位置が 1 秒進まなければ、開き方を変えて開き直す
            val head = runCatching { t.playbackHeadPosition.toLong() and 0xFFFFFFFFL }.getOrDefault(0L)
            if (head != monLastHead) { monLastHead = head; monStuckSince = now }
            else if (now - monStuckSince > 1_000_000_000L) {
                closeMonitor(); monStage = (monStage + 1) % 3
                monitorState = "鳴らないので開き直す（段 $monStage）"; return
            }
            monitorState = "鳴らしている：${routed?.let { typeLabel(it.type) + " " + it.productName } ?: "行き先不明"}・" +
                (if (monShort) "16bit" else "float") + (if (monStage < 2) "・低遅延" else "") +
                "・位置 ${head / rate} 秒・捨て $monDropped・足し $monFilled"
            return
        }
        closeMonitor()
        if (now < monRetryAt) return
        openMonitor(out, want, dspDelay)
    }

    private fun openMonitor(out: AudioDeviceInfo, mode: MonitorMode, dspDelay: Long) {
        // 直接は短く（10 ms ごとに書く）、録る音は処理の回のむらを吸う分だけ長めに
        val target = if (mode == MonitorMode.DIRECT) rate / 50 else rate / 40
        val short = monStage >= 1
        val enc = if (short) AudioFormat.ENCODING_PCM_16BIT else AudioFormat.ENCODING_PCM_FLOAT
        val bpf = if (short) 4 else 8
        var err = ""
        val t = runCatching {
            val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO, enc)
            AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(enc).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
                .setPerformanceMode(if (monStage < 2) AudioTrack.PERFORMANCE_MODE_LOW_LATENCY else AudioTrack.PERFORMANCE_MODE_NONE)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(max(min, target * 3 * bpf))
                .build()
        }.onFailure { err = it.toString() }.getOrNull()
        if (t == null || t.state != AudioTrack.STATE_INITIALIZED) {
            runCatching { t?.release() }
            monitorState = "開けない（段 $monStage）：$err"
            monStage = (monStage + 1) % 3
            monRetryAt = System.nanoTime() + 500_000_000L
            return
        }
        // 行き先は端末の音の行き先（いまメディアが鳴る所）に任せる。イヤホンでなければ上で止める
        synchronized(monLock) {
            monTarget = target
            monShort = short
            monDropped = 0; monFilled = 0
            // 頭に少し無音を入れてから鳴らす（鳴らし始めの途切れを防ぐ）
            monWritten = 0
            writeTrack(t, FloatArray(target * 2), target)
            runCatching { t.play() }
            monTrack = t
            monMode = mode
        }
        monLastHead = -1L; monStuckSince = System.nanoTime()
        val bt = out.type in BLUETOOTH_TYPES
        val pathMs = (if (mode == MonitorMode.DIRECT) 10 else (lag + dspDelay).toInt() * 1000 / rate) + target * 1000 / rate + 10
        monitorLatencyMs = pathMs + (if (bt) 150 else 0)
        monitorName = out.productName?.toString()?.takeIf { it.isNotBlank() } ?: typeLabel(out.type)
        monitorState = "開いた：${typeLabel(out.type)}（段 $monStage）"
    }

    /** float を書く（16bit で開いたときは変換して書く）。書けたフレーム数を monWritten に足す */
    private fun writeTrack(t: AudioTrack, buf: FloatArray, frames: Int) {
        val n = frames * 2
        val w = if (monShort) {
            if (monShortBuf.size < n) monShortBuf = ShortArray(n)
            for (i in 0 until n) monShortBuf[i] = (buf[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
            t.write(monShortBuf, 0, n, AudioTrack.WRITE_NON_BLOCKING)
        } else t.write(buf, 0, n, AudioTrack.WRITE_NON_BLOCKING)
        if (w > 0) monWritten += w / 2
    }

    /** イヤホンに書く（音量を掛け、たまり過ぎたら捨て、空になりそうなら無音を足して途切れを短くする） */
    private fun writeMonitor(buf: FloatArray, frames: Int) {
        synchronized(monLock) {
            val t = monTrack ?: return
            val head = t.playbackHeadPosition.toLong() and 0xFFFFFFFFL
            val fill = monWritten - head
            if (fill > monTarget * 3) { monDropped++; return }       // 入力の時計が速い：この回は捨てる
            if (fill < frames / 2) { monFilled++; writeTrack(t, FloatArray(frames * 2), frames) }   // 出力の時計が速い：無音で埋めてから
            val g = monGain
            for (i in 0 until frames * 2) buf[i] = (buf[i] * g).coerceIn(-1f, 1f)
            writeTrack(t, buf, frames)
        }
    }

    private fun closeMonitor() {
        synchronized(monLock) {
            val t = monTrack ?: run { monMode = MonitorMode.OFF; return }
            monTrack = null
            monMode = MonitorMode.OFF
            monitorName = null
            runCatching { t.pause(); t.flush() }
            runCatching { t.release() }
        }
    }

    companion object {
        val EXTERNAL_TYPES get() = AudioRoute.EXTERNAL_TYPES
        /** 有線・USB（遅れが少ない。先に選ぶ） */
        private val WIRED_TYPES = setOf(
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE,
        )
        /** Bluetooth（約 0.15 秒余計に遅れる）。通話用（SCO）は入れない：マイクの行き先を変えてしまうため */
        private val BLUETOOTH_TYPES = setOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, 26 /* TYPE_BLE_HEADSET */, AudioDeviceInfo.TYPE_HEARING_AID)
        private val HEADPHONE_TYPES = WIRED_TYPES + BLUETOOTH_TYPES

        private fun typeLabel(t: Int) = when (t) {
            in BLUETOOTH_TYPES -> "Bluetooth"
            AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE -> "USB"
            else -> "有線"
        }

        private val MEDIA_ATTR = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()

        /**
         * 聞く先のイヤホン：端末がいまメディアの音を鳴らす所がイヤホンなら、それ（音楽アプリと同じ所に鳴る）。
         * 分からなければ、つながっている出力から有線・USB → Bluetooth の順。スピーカーには決して鳴らさない
         */
        fun headphoneOut(context: Context): AudioDeviceInfo? {
            val am = context.getSystemService(AudioManager::class.java)
            val routed = runCatching { am.getAudioDevicesForAttributes(MEDIA_ATTR) }.getOrNull()
            if (routed != null && routed.isNotEmpty()) {
                val outs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                for (r in routed) if (r.type in HEADPHONE_TYPES) return outs.firstOrNull { it.type == r.type && it.address == r.address } ?: outs.firstOrNull { it.type == r.type }
                return null
            }
            val outs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            return outs.firstOrNull { it.type in WIRED_TYPES } ?: outs.firstOrNull { it.type in BLUETOOTH_TYPES }
        }

        /** つながっている出力の一覧（鳴らないときの手がかり） */
        fun outputsLabel(context: Context): String {
            val am = context.getSystemService(AudioManager::class.java)
            val media = runCatching { am.getAudioDevicesForAttributes(MEDIA_ATTR).joinToString("/") { "${it.type}" } }.getOrDefault("?")
            return am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).joinToString(",") { "${it.type}" } + "・メディア先 $media"
        }

        /** イヤホンの表示名（null = つながっていない） */
        fun headphoneName(context: Context): String? = headphoneOut(context)?.let { o ->
            val n = o.productName?.toString()?.takeIf { it.isNotBlank() }
            typeLabel(o.type) + (n?.let { "：$it" } ?: "")
        }

        /** マイクと判定した外部機器（聞く用の USB 機器は含まない） */
        fun externalMics(context: Context): List<AudioDeviceInfo> = AudioRoute.externalMics(context)

        fun headphones(context: Context): Boolean = headphoneOut(context) != null

        fun micDevice(context: Context, mic: MicInput): AudioDeviceInfo? = AudioRoute.chooseInput(context, mic)

        fun supportsUnprocessed(context: Context): Boolean =
            context.getSystemService(AudioManager::class.java).getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
    }
}
