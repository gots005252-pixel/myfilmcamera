package com.myfilmcamera.record

import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * ノイズの測定記録（プレビュー中に約1秒ごと）。CSV で端末内に貯め、ワンタッチで共有する。
 * 共有先が選ばれたら、送った分を消す（共有をやめた分は残り、次の共有に含める）。
 * 解析して、カメラ × ISO × 明るさ × 細かさ ごとのノイズ表を作るためのもの。
 */
class NoiseLog(private val context: Context, private val appVersion: String) {
    private val dir = File(context.filesDir, "noiselog").apply { mkdirs() }
    private val live = File(dir, "noise_log.csv")
    private val sending = File(dir, "sending.csv")
    private val shareDir = File(context.cacheDir, "share").apply { mkdirs() }
    private val exec = Executors.newSingleThreadExecutor { Thread(it, "noiselog").apply { isDaemon = true } }

    /** 貯まっている件数（送信待ちを含む） */
    @Volatile var count: Int = 0
        private set

    init {
        exec.execute { count = lines(live) + lines(sending) }
    }

    private fun lines(f: File): Int = if (!f.exists()) 0 else f.useLines { s -> s.count { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("time") } }

    private fun header(): String = buildString {
        append("# MyFilmCamera noise log v2; app=").append(appVersion)
        append("; device=").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
        append("; sigma in 8-bit LSB of ISP output at the measurement pitch (sensor-pixel scale); bands=a trous 1,2,4,8,16,32 px\n")
        append(COLUMNS).append('\n')
    }

    fun append(line: String) {
        exec.execute {
            if (live.length() > MAX_BYTES) return@execute
            if (!live.exists() || live.length() == 0L) live.writeText(header())
            live.appendText(line + "\n")
            count++
        }
    }

    /** 共有する1つのファイルを作る（送信待ちに、いまの記録を足す）。記録がなければ null */
    fun prepareShare(): File? = exec.submit<File?> {
        if (live.exists() && live.length() > 0) {
            if (sending.exists()) {
                // 前回送らなかった分の後ろに、見出しを除いて足す
                live.useLines { s -> sending.appendText(s.filter { !it.startsWith("#") && !it.startsWith("time") }.joinToString("\n", postfix = "\n")) }
                live.delete()
            } else {
                live.renameTo(sending)
            }
        }
        if (!sending.exists() || lines(sending) == 0) return@submit null
        cleanShareDir()
        val name = "noise_log_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".csv"
        sending.copyTo(File(shareDir, name), overwrite = true)
    }.get()

    /**
     * 共有先が選ばれた：アプリの記録から送った分を消す。
     * 共有用に渡したファイルはすぐには消さない（共有先のアプリは、送信ボタンを押したときなど後から読みに来るため）。
     * 1日たったものを、次の共有のときに片付ける
     */
    fun confirmSent() {
        exec.execute {
            sending.delete()
            count = lines(live)
        }
    }

    private fun cleanShareDir() {
        val old = System.currentTimeMillis() - SHARE_KEEP_MS
        shareDir.listFiles()?.forEach { if (it.lastModified() < old) it.delete() }
    }

    companion object {
        const val COLUMNS = "time_ms,cam,zoom,scale,iso,exp_ns,gain_ev,mean_ev,strength,tint,radial," +
            "y0,y1,y2,y3,y4,y5,c0,c1,c2,c3,c4,c5,bin0,bin1,bin2,bin3,n0,n1,n2,n3,preview_w,preview_h,isp_nr"
        private const val MAX_BYTES = 8L * 1024 * 1024
        private const val SHARE_KEEP_MS = 24L * 60 * 60 * 1000
    }
}
