package com.myfilmcamera.record

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/** タイムコードの進め方 */
enum class TcMode(val label: String) {
    OFF("オフ"),
    /** 時刻（フリーラン）：撮り始めの時刻をそのまま使う。複数台を時刻で合わせる */
    TOD("時刻"),
    /** レックラン：録画している間だけ進み、前回の続きから始まる */
    REC_RUN("レックラン"),
}

/**
 * タイムコード（ノンドロップ、HH:MM:SS:FF）。
 * 時刻モードは端末の時計に「ネットワーク時刻とのずれ」を足して使う（MENUの同期で測る）。
 */
object Timecode {
    private const val PREFS = "timecode"
    private const val DAY_SEC = 24L * 3600

    fun wrap(frames: Long, fps: Int): Long {
        val day = DAY_SEC * fps
        return ((frames % day) + day) % day
    }

    fun format(frames: Long, fps: Int): String {
        val f = wrap(frames, fps)
        val sec = f / fps
        return String.format(Locale.US, "%02d:%02d:%02d:%02d", sec / 3600, sec / 60 % 60, sec % 60, f % fps)
    }

    /** 端末の時計にずれを足した、いまの時刻 [ms] */
    fun nowMs(context: Context): Long = System.currentTimeMillis() + offsetMs(context)

    /** 時刻 wallMs（補正済み）を、その日の 0 時からのフレーム数にする */
    fun todFrames(wallMs: Long, fps: Int): Long {
        val t = Instant.ofEpochMilli(wallMs).atZone(ZoneId.systemDefault())
        val sec = t.toLocalTime().toSecondOfDay().toLong()
        val ms = t.nano / 1_000_000
        return sec * fps + ms * fps / 1000
    }

    /** 開始タイムコード [フレーム]。firstFrameWallMs は録画の最初のコマを描いた時刻（端末の時計） */
    fun startFrames(context: Context, mode: TcMode, fps: Int, firstFrameWallMs: Long): Long? = when (mode) {
        TcMode.OFF -> null
        TcMode.TOD -> todFrames(firstFrameWallMs + offsetMs(context), fps)
        TcMode.REC_RUN -> recRunMs(context) * fps / 1000
    }

    /** 録画が終わったら、レックランの続きを進める */
    fun advanceRecRun(context: Context, durationFrames: Long, fps: Int) {
        val ms = recRunMs(context) + durationFrames * 1000 / fps
        prefs(context).edit().putLong("recRunMs", ms % (DAY_SEC * 1000)).apply()
    }

    fun resetRecRun(context: Context) = prefs(context).edit().putLong("recRunMs", 0).apply()

    fun recRunMs(context: Context): Long = prefs(context).getLong("recRunMs", 0)

    fun offsetMs(context: Context): Long = prefs(context).getLong("offsetMs", 0)

    /** 最後に同期した時刻（端末の時計 [ms]）。0 = 未同期 */
    fun syncedAt(context: Context): Long = prefs(context).getLong("syncedAt", 0)

    /**
     * ネットワーク時刻（SNTP）と端末の時計のずれを測って保存する。（Bluetoothの同期は BleTimecodeSync）
     * @return ずれ [ms]（ネットワーク時刻 − 端末の時計）
     */
    suspend fun syncWithNetwork(context: Context, host: String = "time.google.com"): Long = withContext(Dispatchers.IO) {
        val best = (1..3).mapNotNull { runCatching { sntp(host) }.getOrNull() }.minByOrNull { it.second }
            ?: error("ネットワーク時刻を取得できません")
        setOffset(context, best.first, "ネットワーク時刻")
        best.first
    }

    /** ずれを保存する（ネットワーク時刻・Bluetoothの親機のどちらで測ったか） */
    fun setOffset(context: Context, ms: Long, source: String) {
        prefs(context).edit().putLong("offsetMs", ms).putLong("syncedAt", System.currentTimeMillis()).putString("source", source).apply()
    }

    /** 最後に合わせた相手 */
    fun syncSource(context: Context): String = prefs(context).getString("source", null) ?: "ネットワーク時刻"

    /** SNTP で (ずれ, 往復時間) [ms] を測る */
    private fun sntp(host: String): Pair<Long, Long> {
        DatagramSocket().use { s ->
            s.soTimeout = 3000
            val addr = InetAddress.getByName(host)
            val req = ByteArray(48).also { it[0] = 0x1B }   // LI=0, VN=3, Mode=3（クライアント）
            val t1 = System.currentTimeMillis()
            s.send(DatagramPacket(req, req.size, addr, 123))
            val res = DatagramPacket(ByteArray(48), 48)
            s.receive(res)
            val t4 = System.currentTimeMillis()
            val d = res.data
            val t2 = ntpMs(d, 32)
            val t3 = ntpMs(d, 40)
            return ((t2 - t1) + (t3 - t4)) / 2 to (t4 - t1) - (t3 - t2)
        }
    }

    private fun ntpMs(d: ByteArray, off: Int): Long {
        fun u32(o: Int): Long = ((d[o].toLong() and 0xFF) shl 24) or ((d[o + 1].toLong() and 0xFF) shl 16) or
            ((d[o + 2].toLong() and 0xFF) shl 8) or (d[o + 3].toLong() and 0xFF)
        val sec = u32(off)
        val frac = u32(off + 4)
        return (sec - 2_208_988_800L) * 1000 + frac * 1000 / 0x1_0000_0000L
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
