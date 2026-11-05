package com.myfilmcamera.audio.dsp

/**
 * 録音の設定（音声の画面の行）。Android に依存しない（単体テストで使う）。
 * シーンを選ぶと各項目がまとめて決まり、個別に変えるとシーンは「カスタム」になる。
 */

/**
 * 音処理：アプリの処理か、端末の処理（CAMCORDER、比べる用）か。
 * v0.51.0 で「なし」をやめた（処理前の音は、アプリの処理のときに副トラックとして必ず残るため）
 */
enum class AudioProcessing(val label: String) {
    APP("アプリ"), DEVICE("端末まかせ");
}

enum class AudioScene(val label: String) {
    NATURAL("自然"), SPEECH("会話"), MUSIC("音楽"), OUTDOOR("屋外"), CUSTOM("カスタム");
}

/**
 * ステレオの作り方（v0.49.0 から指向性は「広がり」と「前の絞り」の 2 つの量で決める）。
 *  - AB：2 本の音をそのまま使う（時間差の定位）。絞りは左右の両方に掛ける
 *  - MS：M（和）と S（差を横向きの 8 の字にそろえたもの）に分ける（大きさの差の定位）。絞りは M にだけ掛ける
 */
enum class StereoMode(val label: String) { AB("AB"), MS("MS"); }

/**
 * 音量の決め方（v0.51.0 で「自動」と「最適化」を 1 つにまとめた）。
 *  - 固定：gainDb のまま（リミッターだけが山を抑える）
 *  - 自動：約 10 秒の大きさを −20 dBFS に向けて連続的に動かす（固定と同じ GAIN_MIN〜GAIN_MAX の範囲）。ただし同時に 2 つの上限を守る：
 *    山（最近 2 秒）が −3 dBFS を超えない、雑音の床（雑音除去の後）が −60 dBFS を超えない。
 *    録り始め（エンジンを動かして 3 秒）は速く合わせる。
 *    v0.53.0：小さい音を上げるのは足りない分の半分（2:1）。遠い音ほど小さいという距離の手がかりを残す
 *    （全部埋めると、遠い音も近い音と同じ大きさになり、近くに聞こえる）。大きい音を下げるのは全部
 */
enum class GainMode(val label: String) { FIXED("固定"), AUTO("自動"); }

/**
 * イヤホンで聞く音（v0.53.0 から既定は「録る音」：イヤホンをつなげばそのまま聞ける。スピーカーには鳴らさない）。
 *  - RECORDED：録る音（処理後）そのもの。処理の分だけ約 0.12 秒遅れる
 *  - DIRECT：マイクの音をすぐ返す（約 0.03 秒）。処理は掛からない（口の動きと合わせて聞きたいとき）
 */
enum class MonitorMode(val label: String) { OFF("切"), RECORDED("録る音"), DIRECT("直接") }

enum class WindMode(val label: String) { OFF("切"), AUTO("自動"), STRONG("強"); }

/** 定常雑音の除去。抑える上限 [dB] */
enum class NoiseMode(val label: String, val depthDb: Float) {
    OFF("切", 0f), LOW("弱", 6f), MID("中", 10f), HIGH("強", 15f);
}

data class AudioParams(
    val processing: AudioProcessing = AudioProcessing.APP,
    val scene: AudioScene = AudioScene.NATURAL,
    val stereo: StereoMode = StereoMode.AB,
    /** 広がり [%]：0 = モノラル、100 = そのまま、200 = 広く（MS では S の量） */
    val width: Int = 100,
    /** 前の絞り [%]：0 = 全方向、100 = 横の音と周りに広がった音を強く抑える（内蔵マイクのとき） */
    val focus: Int = 0,
    /** ズームに合わせて絞り・広がりを動かす */
    val zoomLink: Boolean = false,
    val wind: WindMode = WindMode.AUTO,
    val noise: NoiseMode = NoiseMode.LOW,
    /** 低域カット [Hz]。0 = 切（20 Hz 以下は常に切る） */
    val lowCutHz: Int = 40,
    /** 声の聞きやすさ（低域を少し下げ、3 kHz 付近を上げ、遅れて届く残響を少し抑える） */
    val voice: Boolean = false,
    /** 音量の決め方（固定のときは gainDb）。リミッター（−1 dBFS）は常に掛ける */
    val gainMode: GainMode = GainMode.FIXED,
    val gainDb: Int = 0,
    /** 操作音・衝撃音の抑制 */
    val clickSuppress: Boolean = true,
    /** 縦位置で録るときモノラルにする（false = 上下のまま） */
    val portraitMono: Boolean = true,
    /** 左右：false = 自動、true = 反転（自動の判定が合わないときの逃げ道） */
    val swapLR: Boolean = false,
    /** 処理前の音を副トラックに残す */
    val keepRaw: Boolean = true,
    /** 録画していない間もメーターを出す */
    val standbyMeter: Boolean = true,
    /** イヤホンで聞く（切・録る音・直接） */
    val monitor: MonitorMode = MonitorMode.RECORDED,
    /** イヤホンの音量 [dB]（録る音には影響しない） */
    val monitorDb: Int = 0,
    /** MS：デコードせず、左 = M・右 = S のまま書く（編集で広がりを決める） */
    val msRaw: Boolean = false,
) {
    /** シーンの設定に戻す（シーン以外の個別の行は保つ） */
    fun withScene(s: AudioScene): AudioParams = when (s) {
        AudioScene.NATURAL -> copy(scene = s, lowCutHz = 40, wind = WindMode.AUTO, noise = NoiseMode.LOW, width = 100, focus = 0, voice = false, gainMode = GainMode.FIXED, gainDb = 0)
        AudioScene.SPEECH -> copy(scene = s, lowCutHz = 80, wind = WindMode.AUTO, noise = NoiseMode.MID, width = 50, focus = 100, voice = true, gainMode = GainMode.AUTO)
        AudioScene.MUSIC -> copy(scene = s, lowCutHz = 40, wind = WindMode.OFF, noise = NoiseMode.OFF, width = 140, focus = 0, voice = false, gainMode = GainMode.FIXED, gainDb = -6)
        AudioScene.OUTDOOR -> copy(scene = s, lowCutHz = 120, wind = WindMode.STRONG, noise = NoiseMode.MID, width = 100, focus = 0, voice = false, gainMode = GainMode.FIXED, gainDb = 0)
        AudioScene.CUSTOM -> copy(scene = s)
    }

    /** 個別の行を変えたら、どのシーンとも同じでなければ「カスタム」にする */
    fun normalizedScene(): AudioParams {
        val match = AudioScene.entries.filter { it != AudioScene.CUSTOM }.firstOrNull { withScene(it) == copy(scene = it) }
        return copy(scene = match ?: AudioScene.CUSTOM)
    }

    /** エンジンの作り直しが要る設定（音源を開き直す・衝撃のセンサーを付け外しする）。それ以外は動かしたまま渡す */
    fun restartKey(): AudioParams = AudioParams(processing = processing, clickSuppress = clickSuppress)

    /**
     * 録画中は変えられない設定（録り始めに決まり、途中で変えるとファイルの中身の意味が変わるもの）。
     * 作り直しの要るもの＋向きの扱い・処理前の保存・MS のまま。広がり・絞り・風・雑音・音量・イヤホンは録画中も変えられる
     */
    fun recordingLockKey(): AudioParams = restartKey().copy(
        portraitMono = portraitMono, swapLR = swapLR, keepRaw = keepRaw, msRaw = msRaw && stereo == StereoMode.MS,
    )

    /** ズーム連動を入れた、いまの絞り・広がり（0〜1・0〜2） */
    fun effectiveFocus(zoom01: Float): Float { val f = focus / 100f; val z = if (zoomLink) zoom01.coerceIn(0f, 1f) else 0f; return f + (1 - f) * z }
    fun effectiveWidth(zoom01: Float): Float { val z = if (zoomLink) zoom01.coerceIn(0f, 1f) else 0f; return width / 100f * (1 - 0.5f * z) }

    companion object {
        val LOW_CUTS = listOf(0, 40, 80, 120)
        /** 音量の範囲 [dB]（固定のつまみと、自動が動ける範囲。同じにする） */
        const val GAIN_MIN = -20
        const val GAIN_MAX = 30
        /** イヤホンの音量の選択肢 [dB] */
        val MONITOR_DBS = listOf(-12, -6, 0, 6, 12)
        /** 自動の音量が保つ大きさ・山の上限・雑音の床の上限 [dBFS] */
        const val AUTO_TARGET = -20f
        const val AUTO_PEAK_MAX = -3f
        const val AUTO_NOISE_MAX = -60f
        /** 小さい音を上げるとき、−20 dBFS まで足りない分のうち埋める割合 */
        const val AUTO_BOOST_RATIO = 0.5f
        /** 絞りの量 → 横の音の抑え（0〜0.75）と、周りに広がった音の残し方（1〜0.42） */
        fun lateralDepth(focus01: Float) = 0.75f * focus01
        fun diffuseFloor(focus01: Float): Float { val t = ((focus01 - 0.4f) / 0.6f).coerceIn(0f, 1f); return 1f - 0.58f * t * t * (3 - 2 * t) }
    }
}
