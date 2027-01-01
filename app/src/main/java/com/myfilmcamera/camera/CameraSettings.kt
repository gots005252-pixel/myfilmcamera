package com.myfilmcamera.camera

import android.content.Context
import android.hardware.camera2.CameraMetadata
import com.myfilmcamera.audio.dsp.AudioParams
import com.myfilmcamera.audio.dsp.AudioProcessing
import com.myfilmcamera.audio.dsp.AudioScene
import com.myfilmcamera.audio.dsp.StereoMode
import com.myfilmcamera.audio.dsp.NoiseMode
import com.myfilmcamera.audio.dsp.WindMode
import com.myfilmcamera.record.BleRole
import com.myfilmcamera.record.MicInput
import com.myfilmcamera.record.TcMode
import com.myfilmcamera.record.VideoContainer
import com.myfilmcamera.record.VideoCodec
import com.myfilmcamera.tone.ToneParams
import java.util.Locale

/** 撮影モード。Pixel は絞り固定なので Av は持たない。M はやめた（保存されていた M は P として読む） */
/**
 * 露出のモード。
 *  - AUTO：ISO とシャッター速度の両方をアプリが決める（プログラム線図で釣り合いをとる。ISO を固定するとそれが上限）
 *  - P：本体の自動露出（ISO を固定すると、シャッター速度だけをアプリが合わせる）
 *  - Tv：シャッター速度を決め、ISO をアプリが合わせる（ISO を固定するとそれが上限）
 */
enum class ExposureMode(val label: String) {
    AUTO("AUTO"), P("P"), TV("Tv");
}

enum class WhiteBalance(val label: String, val awbMode: Int) {
    AUTO("AWB", CameraMetadata.CONTROL_AWB_MODE_AUTO),
    DAYLIGHT("晴天", CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT),
    SHADE("日陰", CameraMetadata.CONTROL_AWB_MODE_SHADE),
    CLOUDY("くもり", CameraMetadata.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT),
    TUNGSTEN("電球", CameraMetadata.CONTROL_AWB_MODE_INCANDESCENT),
    FLUORESCENT("蛍光灯", CameraMetadata.CONTROL_AWB_MODE_FLUORESCENT);
}

enum class Metering(val label: String) {
    EVALUATIVE("評価"), CENTER("中央重点"), SPOT("スポット");
}

enum class Drive(val label: String, val delaySec: Int) {
    SINGLE("オフ", 0), TIMER2("2秒", 2), TIMER10("10秒", 10);
}

/** 写真の縦横比（長辺 : 短辺） */
enum class Aspect(val label: String, val long: Int, val short: Int) {
    R3_2("3:2", 3, 2), R4_3("4:3", 4, 3), R16_9("16:9", 16, 9), R1_1("1:1", 1, 1);
}

/** 画面の情報表示（DISPで切り替え） */
enum class Disp(val label: String) {
    BASIC("基本"), FULL("詳細"), NONE("なし");
}

data class CameraSettings(
    val mode: ExposureMode = ExposureMode.P,
    val userEv: Float = 0f,
    /** null = ISO AUTO */
    val iso: Int? = null,
    /** Tv のシャッター速度 [ns]。動画では 1コマの長さを超えられない（CameraController で切り詰める） */
    val shutterNs: Long = 1_000_000_000L / 125,
    val wb: WhiteBalance = WhiteBalance.AUTO,
    val metering: Metering = Metering.EVALUATIVE,
    val drive: Drive = Drive.SINGLE,
    val aspect: Aspect = Aspect.R3_2,
    val disp: Disp = Disp.BASIC,
    val tone: ToneParams = ToneParams.STANDARD,
    /** ネガを重ねる（FUNC のボタン） */
    val nega: Boolean = false,
    /** モノクロにする（FUNC のボタン） */
    val mono: Boolean = false,
    /** 録画中（画角は 16:9。露出のモードはそのまま効く）。撮影モードではなく、保存もしない */
    val video: Boolean = false,
    val videoFps: Int = 30,
    /** 動画を 4K（3840×2160）で撮る。false = FHD */
    val video4k: Boolean = false,
    /** 顔・瞳を見つけて、露出（評価測光）とピントを合わせる */
    val facePriority: Boolean = true,
    /** 動画に音を入れるか */
    val audio: Boolean = true,
    /** 動画のビットレート [Mbps] */
    val videoMbps: Int = 20,
    val videoCodec: VideoCodec = VideoCodec.H264,
    val mic: MicInput = MicInput.AUTO,
    /** 録音の処理（v0.47.0：アプリの処理・端末まかせ・なし と、その中身） */
    val audioParams: AudioParams = AudioParams(),
    val tcMode: TcMode = TcMode.TOD,
    /** Bluetoothでのタイムコード同期の役割 */
    val bleRole: BleRole = BleRole.OFF,
    /** 動画の電子手ぶれ補正 */
    val eis: Boolean = true,
    /** 写真を高画素出力で撮る（端末が対応していれば） */
    val highRes: Boolean = false,
    /** 動画の入れ物（MP4 / MOV） */
    val container: VideoContainer = VideoContainer.MP4,
    /** 録画中のジャイロを記録する（Gyroflow 用の .gcsv） */
    val gyro: Boolean = true,
    /** アプリのノイズ処理（オフにすると本体の処理だけ。比べる用） */
    val appNr: Boolean = true,
    /** シャープネス（0 = 切、1 = 弱、2 = 中、3 = 強）。場所ごとに強さを変える（process/Sharpen） */
    val sharpness: Int = 2,
) {
    /** ISPのAEを止めてアプリ側で露出を決めるか */
    val manualSensor: Boolean get() = mode != ExposureMode.P || iso != null

    /** 動画の1コマの長さ [ns] */
    val frameNs: Long get() = 1_000_000_000L / videoFps.coerceAtLeast(1)

    /** 動画の実際のビットレート [Mbps]。videoMbps は FHD・30p までの値で、画素数とコマ数に合わせて増やす（倍にはしない：隣のコマ・画素と似ているため） */
    fun effectiveMbps(base: Int = videoMbps): Int = (base * (if (video4k) 2.5f else 1f) * (if (videoFps > 30) 1.5f else 1f)).toInt()

    /** 実際に使うトーン（スタイルにネガ・モノクロを重ねたもの） */
    val toneApplied: ToneParams get() = tone.let { if (nega) it.nega() else it }.let { if (mono) it.mono() else it }

    /** 画面・記録の縦横比 */
    val frameAspect: Aspect get() = if (video) Aspect.R16_9 else aspect

    fun save(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("mode", mode.name)
            .putFloat("userEv", userEv)
            .putInt("iso", iso ?: 0)
            .putLong("shutterNs", shutterNs)
            .putString("wb", wb.name)
            .putString("metering", metering.name)
            .putString("drive", drive.name)
            .putString("aspect", aspect.name)
            .putString("disp", disp.name)
            .putString("tone", tone.id)
            .putBoolean("nega", nega)
            .putBoolean("mono", mono)
            .putInt("videoFps", videoFps)
            .putBoolean("video4k", video4k)
            .putBoolean("facePriority", facePriority)
            .putBoolean("audio", audio)
            .putInt("videoMbps", videoMbps)
            .putString("videoCodec", videoCodec.name)
            .putString("mic", mic.name)
            .putString("a_proc", audioParams.processing.name)
            .putString("a_scene", audioParams.scene.name)
            .putString("a_stereo", audioParams.stereo.name)
            .putInt("a_width", audioParams.width)
            .putInt("a_focus", audioParams.focus)
            .putBoolean("a_zoomlink", audioParams.zoomLink)
            .putString("a_wind", audioParams.wind.name)
            .putString("a_noise", audioParams.noise.name)
            .putInt("a_lowcut", audioParams.lowCutHz)
            .putBoolean("a_voice", audioParams.voice)
            .putString("a_gainmode", audioParams.gainMode.name)
            .putInt("a_gain", audioParams.gainDb)
            .putBoolean("a_click", audioParams.clickSuppress)
            .putBoolean("a_pmono", audioParams.portraitMono)
            .putBoolean("a_swap", audioParams.swapLR)
            .putBoolean("a_keepraw", audioParams.keepRaw)
            .putBoolean("a_standby", audioParams.standbyMeter)
            .putString("a_monitor3", audioParams.monitor.name).putInt("a_monitor_db", audioParams.monitorDb)
            .putBoolean("a_msraw", audioParams.msRaw)
            .putString("tcMode", tcMode.name)
            .putString("bleRole", bleRole.name)
            .putBoolean("eis", eis)
            .putBoolean("highRes", highRes)
            .putString("container", container.name)
            .putBoolean("gyro", gyro)
            .putBoolean("appNr", appNr)
            .putInt("sharpness", sharpness)
            .putInt("ver", VERSION)
            .apply()
    }

    companion object {
        private const val PREFS = "camera_settings"
        /** 設定の版。3：推奨の絵作り（スタンダード）を初期値にした */
        private const val VERSION = 3
        private val OLD_NEGA = mapOf("soft_nega" to ToneParams.PORTRAIT, "standard_nega" to ToneParams.STANDARD)
        private val OLD_MONO = mapOf("mono" to ToneParams.STANDARD, "mono_hard" to ToneParams.PRINT, "mono_soft" to ToneParams.STANDARD)

        fun load(context: Context): CameraSettings {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val d = CameraSettings()
            fun <E : Enum<E>> pick(values: Array<E>, key: String, def: E): E =
                values.firstOrNull { it.name == p.getString(key, null) } ?: def
            return CameraSettings(
                mode = pick(ExposureMode.entries.toTypedArray(), "mode", d.mode),
                userEv = p.getFloat("userEv", d.userEv),
                iso = p.getInt("iso", 0).takeIf { it > 0 },
                shutterNs = p.getLong("shutterNs", d.shutterNs),
                wb = pick(WhiteBalance.entries.toTypedArray(), "wb", d.wb),
                metering = pick(Metering.entries.toTypedArray(), "metering", d.metering),
                drive = pick(Drive.entries.toTypedArray(), "drive", d.drive),
                aspect = pick(Aspect.entries.toTypedArray(), "aspect", d.aspect),
                disp = pick(Disp.entries.toTypedArray(), "disp", d.disp),
                // 版が古い設定のトーンは引き継がず、推奨の絵作りから始める
                tone = if (p.getInt("ver", 0) < VERSION) d.tone
                    else ToneParams.PRESETS.firstOrNull { it.id == p.getString("tone", null) }
                        ?: OLD_NEGA[p.getString("tone", null)] ?: OLD_MONO[p.getString("tone", null)] ?: d.tone,
                // 以前の「ソフトネガ」「スタンダードネガ」は、ポートレート・スタンダードにネガを重ねたものとして読む
                nega = p.getBoolean("nega", p.getString("tone", null) in OLD_NEGA),
                // 以前の「ノーマルモノクロ」「ハードモノクロ」は、スタンダード・プリントにモノクロを重ねたものとして読む
                mono = p.getBoolean("mono", p.getString("tone", null) in OLD_MONO),
                video = false,   // 動画は録画中だけの状態（撮影モードではない）
                videoFps = p.getInt("videoFps", d.videoFps),
                video4k = p.getBoolean("video4k", d.video4k),
                facePriority = p.getBoolean("facePriority", d.facePriority),
                audio = p.getBoolean("audio", d.audio),
                videoMbps = p.getInt("videoMbps", d.videoMbps),
                videoCodec = pick(VideoCodec.entries.toTypedArray(), "videoCodec", d.videoCodec),
                mic = pick(MicInput.entries.toTypedArray(), "mic", d.mic),
                audioParams = loadAudio(p),
                tcMode = pick(TcMode.entries.toTypedArray(), "tcMode", d.tcMode),
                bleRole = pick(BleRole.entries.toTypedArray(), "bleRole", d.bleRole),
                eis = p.getBoolean("eis", d.eis),
                highRes = p.getBoolean("highRes", d.highRes),
                container = pick(VideoContainer.entries.toTypedArray(), "container", d.container),
                gyro = p.getBoolean("gyro", d.gyro),
                appNr = p.getBoolean("appNr", d.appNr),
                sharpness = p.getInt("sharpness", d.sharpness).coerceIn(0, 3),
            )
        }

        private fun loadAudio(p: android.content.SharedPreferences): AudioParams {
            val d = AudioParams()
            fun <E : Enum<E>> pick(values: Array<E>, key: String, def: E): E = values.firstOrNull { it.name == p.getString(key, null) } ?: def
            // 以前の「音処理：なし」は、処理なしとして引き継ぐ
            val oldRaw = !p.contains("a_proc") && p.getBoolean("rawAudio", false)
            // v0.48 までの「指向性」の選択を、広がりと絞りの量に読み替える
            val old = when (p.getString("a_dir", null)) {
                "WIDE" -> 140 to 0; "NARROW" -> 50 to 50; "FRONT" -> 50 to 100; "MONO" -> 0 to 0
                "MS" -> p.getInt("a_msw", 100) to when (p.getString("a_msmid", null)) { "OMNI" -> 0; "SHARP" -> 100; else -> 50 }
                else -> 100 to 0
            }
            return AudioParams(
                // 「なし」（v0.50 まで）は、処理前の音が副トラックに残る「アプリ」として読む
                processing = if (oldRaw) AudioProcessing.APP else pick(AudioProcessing.entries.toTypedArray(), "a_proc", d.processing),
                scene = pick(AudioScene.entries.toTypedArray(), "a_scene", d.scene),
                stereo = if (p.contains("a_stereo")) pick(StereoMode.entries.toTypedArray(), "a_stereo", d.stereo)
                    else if (p.getString("a_dir", null) == "MS") StereoMode.MS else d.stereo,
                width = (if (p.contains("a_width")) p.getInt("a_width", d.width) else old.first).coerceIn(0, 200),
                focus = (if (p.contains("a_focus")) p.getInt("a_focus", d.focus) else old.second).coerceIn(0, 100),
                zoomLink = p.getBoolean("a_zoomlink", p.getString("a_dir", null) == "ZOOM"),
                wind = pick(WindMode.entries.toTypedArray(), "a_wind", d.wind),
                noise = pick(NoiseMode.entries.toTypedArray(), "a_noise", d.noise),
                lowCutHz = p.getInt("a_lowcut", d.lowCutHz).let { v -> if (v in AudioParams.LOW_CUTS) v else d.lowCutHz },
                voice = p.getBoolean("a_voice", d.voice),
                // 「最適化」（v0.50）は「自動」にまとめた
                gainMode = when (p.getString("a_gainmode", null)) {
                    "AUTO", "OPTIMIZE" -> com.myfilmcamera.audio.dsp.GainMode.AUTO
                    "FIXED" -> com.myfilmcamera.audio.dsp.GainMode.FIXED
                    else -> if (p.getBoolean("a_autogain", false)) com.myfilmcamera.audio.dsp.GainMode.AUTO else d.gainMode
                },
                gainDb = p.getInt("a_gain", d.gainDb).coerceIn(AudioParams.GAIN_MIN, AudioParams.GAIN_MAX),
                clickSuppress = p.getBoolean("a_click", d.clickSuppress),
                portraitMono = p.getBoolean("a_pmono", d.portraitMono),
                swapLR = p.getBoolean("a_swap", d.swapLR),
                keepRaw = p.getBoolean("a_keepraw", d.keepRaw),
                standbyMeter = p.getBoolean("a_standby", d.standbyMeter),
                // v0.53.0：既定を「録る音」にした。前の版で残った「切」（既定のまま）は引き継がない。「直接」は引き継ぐ
                monitor = p.getString("a_monitor3", null)?.let { n -> com.myfilmcamera.audio.dsp.MonitorMode.entries.firstOrNull { it.name == n } }
                    ?: p.getString("a_monitor2", null)?.takeIf { it == "DIRECT" }?.let { com.myfilmcamera.audio.dsp.MonitorMode.DIRECT }
                    ?: d.monitor,
                monitorDb = p.getInt("a_monitor_db", d.monitorDb).let { v -> if (v in AudioParams.MONITOR_DBS) v else d.monitorDb },
                msRaw = p.getBoolean("a_msraw", d.msRaw),
            )
        }

        /** 1/3段刻みのシャッター速度 [s]（長い順） */
        private val SHUTTER_SECONDS = listOf(
            1.0, 0.8, 0.6, 0.5, 0.4, 0.3, 1 / 4.0, 1 / 5.0, 1 / 6.0, 1 / 8.0, 1 / 10.0, 1 / 13.0, 1 / 15.0,
            1 / 20.0, 1 / 25.0, 1 / 30.0, 1 / 40.0, 1 / 50.0, 1 / 60.0, 1 / 80.0, 1 / 100.0, 1 / 125.0,
            1 / 160.0, 1 / 200.0, 1 / 250.0, 1 / 320.0, 1 / 400.0, 1 / 500.0, 1 / 640.0, 1 / 800.0,
            1 / 1000.0, 1 / 1250.0, 1 / 1600.0, 1 / 2000.0, 1 / 2500.0, 1 / 3200.0, 1 / 4000.0,
        )

        private val ISO_VALUES = listOf(50, 64, 80, 100, 125, 160, 200, 250, 320, 400, 500, 640, 800,
            1000, 1250, 1600, 2000, 2500, 3200, 4000, 5000, 6400)

        /** 端末が対応する範囲に絞ったシャッター速度 [ns] */
        fun shutterChoices(minNs: Long, maxNs: Long): List<Long> =
            SHUTTER_SECONDS.map { (it * 1e9).toLong() }.filter { it in minNs..maxNs }

        fun isoChoices(min: Int, max: Int): List<Int> = ISO_VALUES.filter { it in min..max }

        fun shutterLabel(ns: Long?): String {
            if (ns == null || ns <= 0) return "-"
            val sec = ns / 1e9
            return if (sec >= 0.3) String.format(Locale.US, "%.1f\"", sec).replace(".0\"", "\"")
            else "1/${Math.round(1 / sec)}"
        }

        fun evLabel(ev: Float): String {
            val r = Math.round(ev * 3) / 3f
            return if (kotlin.math.abs(r) < 0.01f) "±0" else String.format(Locale.US, "%+.1f", r)
        }
    }
}
