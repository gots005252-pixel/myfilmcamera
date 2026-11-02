package com.myfilmcamera.editor

/**
 * 動画編集の素材（1本の動画）。
 * @param tcStartFrames 最初のコマのタイムコード [フレーム]（null = タイムコードなし）
 * @param tcFps タイムコードの 1 秒あたりのフレーム数
 */
data class EditSource(
    /** 素材の場所（content:// の文字列。Uri.parse で戻す） */
    val uri: String,
    val name: String,
    /** 表示用の記号（A・B・C…） */
    val label: String,
    val durationUs: Long,
    val fps: Int,
    val tcStartFrames: Long?,
    val tcFps: Int,
    val width: Int,
    val height: Int,
    val rotation: Int,
    /** 無圧縮の音声（MOV）を持っているか */
    val lpcm: Boolean,
    val hasAudio: Boolean,
    val mov: Boolean,
    /** 音を MS のまま（左 = M・右 = S）で録った素材（v0.47.4 の「MS 出力：MS のまま」） */
    val ms: Boolean = false,
) {
    /** 最初のコマのタイムコードを µs で（0時ちょうどから）。なければ null */
    val tcStartUs: Long? get() = tcStartFrames?.let { EditState.framesToUs(it, tcFps) }
    val tcEndUs: Long? get() = tcStartUs?.let { it + durationUs }
}

/** 切り貼りの1片：素材 src の inUs〜outUs（素材の頭からの時刻） */
data class Segment(val src: Int, val inUs: Long, val outUs: Long) {
    val lenUs: Long get() = outUs - inUs
}

enum class TitlePos(val label: String) { TOP("上"), MIDDLE("中央"), BOTTOM("下") }
enum class TitleSize(val label: String, val ratio: Float) { S("小", 0.045f), M("中", 0.065f), L("大", 0.095f) }

/** テロップ（できあがりの時刻で startUs〜endUs に出す） */
data class Title(
    val id: Long,
    val text: String,
    val startUs: Long,
    val endUs: Long,
    val pos: TitlePos = TitlePos.BOTTOM,
    val size: TitleSize = TitleSize.M,
)

/**
 * 編集の中身。片は先頭から順に並べてつなぐ（隙間なし）。
 * audioMaster：マルチカム用。指定すると、各片の音声を「その片のタイムコードの範囲」でこの素材から取る
 * （映像をカメラで切り替えても、音は1台のまま途切れずに続く）。範囲外の片は片自身の音を使う。
 */
data class EditState(
    val sources: List<EditSource>,
    val segments: List<Segment>,
    val titles: List<Title> = emptyList(),
    val audioMaster: Int? = null,
    /** 処理前の音（v0.47.0 の副トラック）を使う。副がない素材は主を使う */
    val rawAudio: Boolean = false,
    /** MS のまま録った素材を LR に戻すときの S の量 [%] */
    val msWidth: Int = 100,
) {
    val totalUs: Long get() = segments.sumOf { it.lenUs }

    /** 片 i の、できあがりの上での開始時刻 */
    fun segStartUs(i: Int): Long = segments.take(i).sumOf { it.lenUs }

    /** できあがりの時刻 t がどの片の何 µs 目か。範囲外は端に寄せる */
    fun locate(t: Long): Pair<Int, Long> {
        if (segments.isEmpty()) return 0 to 0L
        var acc = 0L
        for ((i, s) in segments.withIndex()) {
            if (t < acc + s.lenUs || i == segments.size - 1) return i to (t - acc).coerceIn(0L, s.lenUs)
            acc += s.lenUs
        }
        return segments.size - 1 to segments.last().lenUs
    }

    /** できあがりの時刻 t に映る素材と、その素材の時刻 */
    fun sourceAt(t: Long): Pair<Int, Long> {
        val (i, off) = locate(t)
        val s = segments[i]
        return s.src to (s.inUs + off)
    }

    /** 時刻 t のタイムコード [フレーム]（素材のタイムコードから）。なければ null */
    fun tcFramesAt(t: Long): Pair<Long, Int>? {
        val (src, st) = sourceAt(t)
        val s = sources[src]
        val start = s.tcStartUs ?: return null
        return (start + st) * s.tcFps / 1_000_000L to s.tcFps
    }

    /** 片の素材の上でのタイムコードの範囲 [µs]（なければ null） */
    fun segTcUs(i: Int): Pair<Long, Long>? {
        val s = segments[i]
        val start = sources[s.src].tcStartUs ?: return null
        return start + s.inUs to start + s.outUs
    }

    /** 時刻 t で片を2つに分ける。端に近すぎれば（1コマ未満）そのまま */
    fun split(t: Long, minUs: Long = MIN_US): EditState {
        val (i, off) = locate(t)
        val s = segments[i]
        if (off < minUs || s.lenUs - off < minUs) return this
        val a = s.copy(outUs = s.inUs + off)
        val b = s.copy(inUs = s.inUs + off)
        return copy(segments = segments.toMutableList().apply { set(i, a); add(i + 1, b) })
    }

    fun delete(i: Int): EditState {
        if (i !in segments.indices || segments.size <= 1) return this
        val start = segStartUs(i)
        val len = segments[i].lenUs
        // 消した片にかかるテロップは、後ろを詰めた分だけずらす（中にあったものは消す）
        val titles2 = titles.mapNotNull { ti ->
            when {
                ti.endUs <= start -> ti
                ti.startUs >= start + len -> ti.copy(startUs = ti.startUs - len, endUs = ti.endUs - len)
                ti.startUs >= start && ti.endUs <= start + len -> null
                else -> ti.copy(
                    startUs = if (ti.startUs >= start) start else ti.startUs,
                    endUs = if (ti.endUs > start + len) ti.endUs - len else start,
                ).takeIf { it.endUs - it.startUs >= MIN_US }
            }
        }
        return copy(segments = segments.toMutableList().apply { removeAt(i) }, titles = titles2)
    }

    /** 片 i を前（-1）・後ろ（+1）へ */
    fun move(i: Int, dir: Int): EditState {
        val j = i + dir
        if (i !in segments.indices || j !in segments.indices) return this
        return copy(segments = segments.toMutableList().apply { val t = this[i]; this[i] = this[j]; this[j] = t })
    }

    /** 片 i の始まり・終わりを素材の時刻で直す（範囲は素材の中・1コマ以上に収める） */
    fun trim(i: Int, inUs: Long? = null, outUs: Long? = null): EditState {
        if (i !in segments.indices) return this
        val s = segments[i]
        val dur = sources[s.src].durationUs
        var a = (inUs ?: s.inUs).coerceIn(0L, dur)
        var b = (outUs ?: s.outUs).coerceIn(0L, dur)
        if (b - a < MIN_US) { if (inUs != null) a = (b - MIN_US).coerceAtLeast(0L) else b = (a + MIN_US).coerceAtMost(dur) }
        return copy(segments = segments.toMutableList().apply { set(i, s.copy(inUs = a, outUs = b)) })
    }

    /** 片 i の始まり・終わりをタイムコード [µs] で直す。素材にタイムコードがなければそのまま */
    fun trimByTc(i: Int, inTcUs: Long? = null, outTcUs: Long? = null): EditState {
        if (i !in segments.indices) return this
        val start = sources[segments[i].src].tcStartUs ?: return this
        return trim(i, inTcUs?.let { it - start }, outTcUs?.let { it - start })
    }

    /** タイムコード [µs] が映っている、できあがりの時刻（最初に見つかった片）。なければ null */
    fun timeOfTc(tcUs: Long): Long? {
        for (i in segments.indices) {
            val (a, b) = segTcUs(i) ?: continue
            if (tcUs in a until b) return segStartUs(i) + (tcUs - a)
        }
        return null
    }

    /**
     * マルチカム：時刻 t から次の切れ目まで、映像をカメラ cam に替える（同じタイムコードの所を映す）。
     * cam がその範囲を撮っていなければ、撮っている所までにする。替えられなければそのまま
     */
    fun switchCamera(t: Long, cam: Int): EditState {
        val camStart = sources.getOrNull(cam)?.tcStartUs ?: return this
        val camEnd = camStart + sources[cam].durationUs
        val st = split(t)
        val (i, off) = st.locate(t)
        // 切れ目のちょうど後ろの片を替える
        val k = if (off >= st.segments[i].lenUs - MIN_US / 2 && i + 1 < st.segments.size) i + 1 else i
        val (a, b) = st.segTcUs(k) ?: return this
        if (st.segments[k].src == cam) return this
        val a2 = maxOf(a, camStart)
        val b2 = minOf(b, camEnd)
        if (b2 - a2 < MIN_US || a2 != a) return this   // 頭からは撮っていない：替えない
        val seg = Segment(cam, a2 - camStart, b2 - camStart)
        val list = st.segments.toMutableList()
        list[k] = seg
        // 終わりまで撮っていなければ、残りは元のカメラのまま
        if (b2 < b) list.add(k + 1, st.segments[k].copy(inUs = st.segments[k].inUs + (b2 - a)))
        return st.copy(segments = list)
    }

    /** できあがりの音：片 i の音をどの素材の何 µs から取るか（素材, 開始） */
    fun audioFor(i: Int): Pair<Int, Long> {
        val s = segments[i]
        val m = audioMaster
        if (m != null && m != s.src) {
            val ms = sources[m].tcStartUs
            val tc = segTcUs(i)
            if (ms != null && tc != null && tc.first >= ms && tc.second <= ms + sources[m].durationUs) return m to (tc.first - ms)
        }
        return s.src to s.inUs
    }

    /** できあがりの最初のコマのタイムコード（元のタイムコードを引き継ぐ） */
    fun outputTc(): Pair<Long, Int>? = if (segments.isEmpty()) null else tcFramesAt(0)

    fun titleAt(t: Long): List<Title> = titles.filter { t >= it.startUs && t < it.endUs }

    companion object {
        /** 片の最短（だいたい1コマ） */
        const val MIN_US = 33_000L

        /** 素材を並べた最初の状態（1本ずつ丸ごと） */
        fun of(sources: List<EditSource>): EditState =
            EditState(sources, sources.indices.map { Segment(it, 0, it.let { i -> sources[i].durationUs }) })

        /**
         * マルチカムの最初の状態：全員が撮っていたタイムコードの範囲を、カメラ A の映像で1片にする。
         * 音は A。重なる範囲がなければ null
         */
        fun multicam(sources: List<EditSource>): EditState? {
            val withTc = sources.filter { it.tcStartUs != null }
            if (withTc.size < 2) return null
            val a = withTc.maxOf { it.tcStartUs!! }
            val b = withTc.minOf { it.tcEndUs!! }
            if (b - a < 1_000_000L) return null
            val first = sources.indexOfFirst { it.tcStartUs != null }
            val s0 = sources[first].tcStartUs!!
            return EditState(sources, listOf(Segment(first, a - s0, b - s0)), audioMaster = first)
        }

        /** フレーム番号 → そのコマの始まりの µs（切り上げ。µs → フレームの切り捨てで同じ番号に戻る） */
        fun framesToUs(frames: Long, fps: Int): Long = (frames * 1_000_000L + fps - 1) / fps

        fun tcText(frames: Long, fps: Int): String {
            val f = ((frames % (fps * 86400L)) + fps * 86400L) % (fps * 86400L)
            val fr = f % fps
            val sec = f / fps
            return String.format(java.util.Locale.US, "%02d:%02d:%02d:%02d", sec / 3600, (sec / 60) % 60, sec % 60, fr)
        }

        /** "HH:MM:SS:FF"（区切りは : ; . のどれでも、桁が足りなければ前を 0 とみなす）→ µs。読めなければ null */
        fun parseTc(text: String, fps: Int): Long? {
            val parts = text.trim().split(':', ';', '.', ' ').filter { it.isNotEmpty() }
            val nums = if (parts.size == 1 && parts[0].length in 7..8 && parts[0].all { it.isDigit() })
                parts[0].padStart(8, '0').chunked(2) else parts
            if (nums.isEmpty() || nums.size > 4) return null
            val v = nums.map { it.toIntOrNull() ?: return null }
            val full = List(4 - v.size) { 0 } + v
            val (h, m, s, f) = full
            if (h > 23 || m > 59 || s > 59 || f >= fps) return null
            return framesToUs((h * 3600L + m * 60L + s) * fps + f, fps)
        }
    }
}
