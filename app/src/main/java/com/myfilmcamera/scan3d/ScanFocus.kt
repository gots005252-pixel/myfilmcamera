package com.myfilmcamera.scan3d

import kotlin.math.abs

/**
 * v0.103.0：観測した距離で AF の迷いを止める（Android に依存しない）。
 * 鮮明に撮れた写真の「AF の位置 − 1/距離」を溜めると端末の目盛りのずれが分かり、以後は物の面までの距離だけで合うべき位置が決まる。
 * レンズは送らない（ARCore が流れを握っているので、送ると取り合いになる）。連続 AF が正しい位置に来たときに AF ロックを掛け、
 * 距離が変わって合わなくなったら外して合わせ直させる。序盤（鮮明な写真が LEARN_MIN 枚たまるまで）は AF に任せる。
 */
class ScanFocus {
    enum class Act { NONE, LOCK, FREE }
    private val offs = ArrayDeque<Float>()
    var offset = Float.NaN; private set
    var locked = false; private set
    var locks = 0; private set
    var frees = 0; private set
    var confirmed = 0; private set
    /** ロックを掛けても端末が従わない（AF の状態がロックにならない）ときは、以後使わない */
    val dead get() = locks >= DEAD_TRIES && confirmed == 0
    private var lastF = -1f; private var lastMs = 0L; private var actMs = 0L; private var nearN = 0; private var strayMs = 0L; private var badMs = 0L; private var holdOffMs = 0L; private var unsharpN = 0; private var seen = false

    /** 鮮明な写真が撮れた：f＝AF の位置 [D]、d＝面までの距離 [m]（分からなければ null） */
    fun sharp(f: Float, d: Float?) {
        unsharpN = 0
        if (f < 0f || d == null || d < 0.05f || locked) return // ロック中の値は自分の予測の写しなので学ばない
        offs.addLast(f - 1f / d); if (offs.size > LEARN_MAX) offs.removeFirst()
        val s = offs.sorted(); offset = if (s.size >= LEARN_MIN && s[s.size * 3 / 4] - s[s.size / 4] < LEARN_IQR) s[s.size / 2] else Float.NaN
    }

    /** ぼけて見送った。ロック中に続くなら予測の方が間違っているので、しばらく AF に任せる */
    fun unsharp() { if (locked) unsharpN++ }

    fun want(d: Float?): Float? = if (d == null || d < 0.05f || offset.isNaN()) null else (1f / d + offset).coerceAtLeast(0f)

    /** カメラのコマごと。afLocked は端末の AF の状態（ロック中か） */
    fun step(ms: Long, f: Float, d: Float?, afLocked: Boolean): Act {
        val dt = ms - lastMs; val v = if (lastF >= 0f && dt in 1..200) (f - lastF) / dt else 0f; lastF = f; lastMs = ms
        if (locked && afLocked && !seen) { seen = true; confirmed++ }
        val g = want(d); if (f < 0f || dead) return if (locked) free(ms) else Act.NONE
        if (locked) {
            if (unsharpN >= UNSHARP_MAX) { holdOffMs = ms + HOLD_OFF_MS; return free(ms) }
            // 掛けた直後はレンズがまだ動いているので待つ
            if (g != null && abs(f - g) <= OUT_D || ms - actMs < SETTLE_MS) { badMs = 0L; return Act.NONE }
            if (badMs == 0L) badMs = ms
            return if (ms - badMs >= (if (g == null) 500 else 150)) free(ms) else Act.NONE
        }
        if (g == null || ms < holdOffMs || ms - actMs < SETTLE_MS) { nearN = 0; return Act.NONE }
        if (abs(f - g) > OUT_D) strayMs = ms
        nearN = if (abs(f - g) <= IN_D) nearN + 1 else 0
        // 落ち着いているなら AF の微調整を待ってから。迷っている最中は、効くまでの遅れの分だけ先を見て、通りがかりに止める
        val pass = strayMs != 0L && ms - strayMs < STRAY_MS && abs(f + v * LAG_MS - g) <= IN_D
        if (nearN < CALM && !pass) return Act.NONE
        locked = true; locks++; actMs = ms; badMs = 0L; nearN = 0; unsharpN = 0; seen = false; return Act.LOCK
    }

    private fun free(ms: Long): Act { locked = false; frees++; actMs = ms; nearN = 0; badMs = 0L; unsharpN = 0; return Act.FREE }
    fun release(ms: Long): Act = if (locked) free(ms) else Act.NONE
    override fun toString() = "offset %.2f n ${offs.size} locks $locks confirmed $confirmed frees $frees".format(java.util.Locale.US, offset) + if (dead) " (no effect, off)" else ""

    companion object {
        const val LEARN_MIN = 12; const val LEARN_MAX = 40; const val LEARN_IQR = 0.8f
        const val IN_D = 0.3f       // この差 [D] 以内で掛ける（FHD で約 1 画素のぼけ）
        const val OUT_D = 0.6f      // これを超えて外れたら外す
        const val CALM = 6          // 続けてこのコマ数 合っていたら掛ける
        const val STRAY_MS = 2000L; const val LAG_MS = 100L; const val SETTLE_MS = 300L
        const val UNSHARP_MAX = 3; const val HOLD_OFF_MS = 3000L; const val DEAD_TRIES = 8
    }
}
