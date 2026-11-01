package com.myfilmcamera.record

import android.os.Build
import com.myfilmcamera.process.NoiseReduction
import java.util.Locale

/**
 * 録画中のノイズリダクションの記録。録画を止めたら動画に埋め込む（Mp4NrMeta）。
 *  - S 行（約4回/秒）：その時に使っていた値（学習済みのプロファイル、強さ、ISP の NR、色の補正、ズーム・カメラ）
 *  - M 行（約1回/秒）：その時に測った生の値（ズームの直後などは測らないので抜ける）
 *  - S 行の末尾には揺らぎの確認用の値：描画に使った σ（測定値へ毎コマ追従させた値）と、前の S 行からの
 *    NR を通したコマ数・時間方向の平均をやり直したコマ数・平均を露出にそろえたコマ数とその最大の段 [EV]、
 *    時間方向の判定に使った1画素のノイズと、ならした2コマの差から測った値（どちらも 8bit の LSB）
 * t は動画の最初のコマからの秒。切り出しても t で合わせられる
 */
class NrMetaLog(private val appVersion: String, private val fps: Int) {
    private val sb = StringBuilder()
    private val lock = Any()

    class Row(
        val kind: Char, val t: Double, val cam: String, val zoom: Float, val scale: Float, val iso: Int, val expNs: Long,
        val gainEv: Float, val strength: Float, val ispNr: Boolean, val tint: Float, val tintG: Float, val profile: NoiseReduction.Profile?,
        /** 黒の底の色ずれ（線形 R・G・B）と、黒の近くで彩度を落とす強さ */
        val black: FloatArray? = null, val darkDesat: Float = Float.NaN,
        /** 描画に使ったプロファイル（S 行だけ） */
        val used: NoiseReduction.Profile? = null,
        /** 揺らぎの確認用の数（S 行だけ） */
        val flicker: com.myfilmcamera.render.PreviewRenderer.Snapshot? = null,
        /** 時間方向の判定に使った1画素のノイズと、ならした2コマの差から測った値（S 行だけ、0〜1） */
        val temporalSig: Float = Float.NaN, val motionSigma: Float = Float.NaN,
        /** 粗く見た（20 画素の平均の）1コマのノイズ（S 行だけ、0〜1） */
        val coarseSigma: Float = Float.NaN,
        /** 場面が動いていて使わなかったノイズの測定の数（前の S 行から） */
        val movingSkipped: Int = -1,
    )

    fun add(r: Row) {
        val p = r.profile
        fun f(v: Float) = if (v.isNaN()) "" else String.format(Locale.US, "%.3f", v)
        val line = buildString {
            append(r.kind).append(',').append(String.format(Locale.US, "%.3f", r.t)).append(',')
            append(r.cam.ifEmpty { "-" }).append(',').append(f(r.zoom)).append(',').append(f(r.scale)).append(',')
            append(r.iso).append(',').append(r.expNs).append(',').append(f(r.gainEv)).append(',').append(f(r.strength)).append(',')
            append(if (r.ispNr) 1 else 0).append(',').append(f(r.tint)).append(',').append(f(r.tintG)).append(',')
            append(p?.let { f(NoiseReduction.boost(it.luma[0] * 255f)) } ?: "")
            for (k in 0 until 6) append(',').append(p?.luma?.getOrNull(k)?.let { f(it * 255f) } ?: "")
            for (k in 0 until 6) append(',').append(p?.chroma?.getOrNull(k)?.let { f(it * 255f) } ?: "")
            for (k in 0 until NoiseReduction.BINS) append(',').append(p?.shape?.getOrNull(k)?.let { f(it) } ?: "")
            append(',').append(p?.let { f(it.radial) } ?: "")
            for (k in 0..2) append(',').append(r.black?.getOrNull(k)?.let { String.format(Locale.US, "%.5f", it) } ?: "")
            append(',').append(f(r.darkDesat))
            append(',').append(r.used?.let { f(it.luma[0] * 255f) } ?: "")
            val fl = r.flicker
            append(',').append(fl?.frames?.toString() ?: "").append(',').append(fl?.resets?.toString() ?: "")
            append(',').append(fl?.expSteps?.toString() ?: "").append(',').append(fl?.let { f(it.expStepMax) } ?: "")
            append(',').append(f(r.temporalSig * 255f)).append(',').append(f(r.motionSigma * 255f)).append(',').append(f(r.coarseSigma * 255f))
            append(',').append(if (r.movingSkipped >= 0) r.movingSkipped.toString() else "")
        }
        synchronized(lock) { sb.append(line).append('\n') }
    }

    /** 音声の行（A 行。列は AUDIO_COLUMNS）をそのまま足す */
    fun addLine(line: String) { synchronized(lock) { sb.append(line).append('\n') } }

    /** 埋め込む CSV（行がなければ null） */
    fun csv(): String? = synchronized(lock) {
        if (sb.isEmpty()) null else buildString {
            append("# MyFilmCamera NR meta v6; app=").append(appVersion).append("; device=")
                .append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append("; fps=").append(fps).append('\n')
            append("# t = seconds from the first video frame; S = values in use (learned profile), M = raw measurement; ")
                .append("sigma in 8-bit LSB of ISP output at sensor-pixel scale; m = luma boost; tint_g = gain on G\n")
            append("# A = audio (once per second, v0.47.0): ").append(AUDIO_COLUMNS).append('\n')
            append(COLUMNS).append('\n')
            append(sb)
        }
    }

    companion object {
        const val AUDIO_COLUMNS = "kind,t,source,format,rms_l_db,rms_r_db,peak_l_db,peak_r_db,noise_db,wind,ns_depth_db,gain_db," +
            "limiter_gr_db,drift_ppm,gaps,clicks,occluded,degrade,hum_hz,mono_input,external,silenced,calib_s,ring_ms"
        const val COLUMNS = "kind,t,cam,zoom,scale,iso,exp_ns,gain_ev,strength,isp_nr,tint,tint_g,m," +
            "y0,y1,y2,y3,y4,y5,c0,c1,c2,c3,c4,c5,shape0,shape1,shape2,shape3,radial,black_r,black_g,black_b,dark_desat," +
            "y0_used,nr_frames,resets,exp_steps,exp_step_max,tsig_used,tsig_motion,tsig_coarse,noise_moving"
    }
}
