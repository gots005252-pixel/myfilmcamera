package com.myfilmcamera.audio.dsp

/**
 * 録音の設定（音声の画面の行）。Android に依存しない（単体テストで使う）。
 * シーンを選ぶと各項目がまとめて決まり、個別に変えるとシーンは「カスタム」になる。
 */

/** 音処理：アプリの処理か、端末の処理（CAMCORDER）か、処理なし（UNPROCESSED） */
enum class AudioProcessing(val label: String) {
    APP("アプリ"), DEVICE("端末まかせ"), NONE("なし");
}

enum class AudioScene(val label: String) {
    NATURAL("自然"), SPEECH("会話"), MUSIC("音楽"), OUTDOOR("屋外"), CUSTOM("カスタム");
}

/** 指向性と広がり（内蔵マイクのときだけ。外部マイクは広がりだけ） */
enum class Directivity(val label: String) {
    WIDE("広め"), NATURAL("自然"), NARROW("狭め"), FRONT("前方強調"), ZOOM("ズーム連動"), MONO("モノラル"),
    /** MS：M（前・指向を選べる）と S（横向きの 8 の字）に分け、S の量で広がりを決める */
    MS("MS");
}

/** MS の M（前）の指向。横から来る音・周りに広がった音を M からだけ抑える */
enum class MidPattern(val label: String, val lateral: Float, val diffuseFloor: Float) {
    OMNI("全方向", 0f, 1f), NARROW("狭め", 0.5f, 1f), SHARP("鋭い", 0.75f, 0.42f);
}

enum class WindMode(val label: String) { OFF("切"), AUTO("自動"), STRONG("強"); }

/** 定常雑音の除去。抑える上限 [dB] */
enum class NoiseMode(val label: String, val depthDb: Float) {
    OFF("切", 0f), LOW("弱", 6f), MID("中", 10f), HIGH("強", 15f);
}

data class AudioParams(
    val processing: AudioProcessing = AudioProcessing.APP,
    val scene: AudioScene = AudioScene.NATURAL,
    val directivity: Directivity = Directivity.NATURAL,
    val wind: WindMode = WindMode.AUTO,
    val noise: NoiseMode = NoiseMode.LOW,
    /** 低域カット [Hz]。0 = 切（20 Hz 以下は常に切る） */
    val lowCutHz: Int = 40,
    /** 声の聞きやすさ（低域を少し下げ、3 kHz 付近を上げ、遅れて届く残響を少し抑える） */
    val voice: Boolean = false,
    /** 音量：true = 自動、false = 固定（gainDb） */
    val autoGain: Boolean = false,
    val gainDb: Int = 0,
    val limiter: Boolean = true,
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
    /** ヘッドホンで処理後の音を聞く */
    val monitor: Boolean = false,
    /** MS：S の量 [%]（0 = モノラル、100 = M と同じ重み、200 = 広く） */
    val msWidth: Int = 100,
    /** MS：M の指向 */
    val msMid: MidPattern = MidPattern.NARROW,
    /** MS：デコードせず、左 = M・右 = S のまま書く（編集で広がりを決める） */
    val msRaw: Boolean = false,
) {
    /** シーンの設定に戻す（シーン以外の個別の行は保つ） */
    fun withScene(s: AudioScene): AudioParams = when (s) {
        AudioScene.NATURAL -> copy(scene = s, lowCutHz = 40, wind = WindMode.AUTO, noise = NoiseMode.LOW, directivity = Directivity.NATURAL, voice = false, autoGain = false, gainDb = 0)
        AudioScene.SPEECH -> copy(scene = s, lowCutHz = 80, wind = WindMode.AUTO, noise = NoiseMode.MID, directivity = Directivity.FRONT, voice = true, autoGain = true)
        AudioScene.MUSIC -> copy(scene = s, lowCutHz = 40, wind = WindMode.OFF, noise = NoiseMode.OFF, directivity = Directivity.WIDE, voice = false, autoGain = false, gainDb = -6)
        AudioScene.OUTDOOR -> copy(scene = s, lowCutHz = 120, wind = WindMode.STRONG, noise = NoiseMode.MID, directivity = Directivity.NATURAL, voice = false, autoGain = false, gainDb = 0)
        AudioScene.CUSTOM -> copy(scene = s)
    }

    /** 個別の行を変えたら、どのシーンとも同じでなければ「カスタム」にする */
    fun normalizedScene(): AudioParams {
        val match = AudioScene.entries.filter { it != AudioScene.CUSTOM }.firstOrNull { withScene(it) == copy(scene = it) }
        return copy(scene = match ?: AudioScene.CUSTOM)
    }

    companion object {
        val LOW_CUTS = listOf(0, 40, 80, 120)
        val GAINS = (-12..24 step 3).toList()
        val MS_WIDTHS = listOf(0, 25, 50, 75, 100, 125, 150, 200)
    }
}
