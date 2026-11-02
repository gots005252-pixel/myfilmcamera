package com.myfilmcamera.audio

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import com.myfilmcamera.record.MicInput

/**
 * 録音に使うマイクの振り分け（v0.47.3）。
 * USB・有線の機器がつながっていても、それがマイクとは限らない（視聴しながら撮るためのヘッドホン・DAC・
 * マイク付きヘッドセット）。Android に任せると入力がそちらに回されるので、アプリで決めて明示する。
 *
 * 判別：同じ機器（USB のカード番号が同じ、なければ同じ名前）に出力もあれば「聞く用」、入力だけなら「マイク」。
 * 合わない機器は、音声の画面で機器ごとに「マイク／聞く用」を選べる（名前ごとに覚える）。
 * 「録音：自動」は、マイクと判定した外部機器があればそれ、なければ内蔵マイクを使う。
 */
object AudioRoute {
    enum class Role(val label: String) { MIC("マイク"), LISTEN("聞く用") }

    /** つながっている外部の入力機器と、その判定 */
    class Ext(
        val input: AudioDeviceInfo,
        val name: String,
        /** 同じ機器に出力（ヘッドホン・スピーカー）もある */
        val hasOutput: Boolean,
        val role: Role,
        /** 利用者が選んだ役割か（false = 自動の判定） */
        val manual: Boolean,
    ) {
        val reason: String get() = if (manual) "手で設定" else if (hasOutput) "出力もある機器" else "入力だけの機器"
    }

    /** 外部マイクとして扱いうる入力（Bluetooth は通話用の音質になるため除く） */
    val EXTERNAL_TYPES = setOf(
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY,
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_LINE_DIGITAL,
    )
    private val EXTERNAL_OUT_TYPES = setOf(
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY,
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_LINE_ANALOG,
        AudioDeviceInfo.TYPE_LINE_DIGITAL,
    )
    private const val PREFS = "audio_route_v1"

    private fun nameOf(d: AudioDeviceInfo): String = d.productName?.toString()?.trim()?.ifBlank { null } ?: "type${d.type}"

    /** USB の機器の番号（"card=1;device=0" の card）。なければ null */
    private fun cardOf(d: AudioDeviceInfo): String? =
        Regex("card=(\\d+)").find(d.address ?: "")?.groupValues?.get(1)

    fun externals(context: Context): List<Ext> {
        val am = context.getSystemService(AudioManager::class.java)
        val outs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter { it.type in EXTERNAL_OUT_TYPES }
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return am.getDevices(AudioManager.GET_DEVICES_INPUTS).filter { it.type in EXTERNAL_TYPES }.map { d ->
            val name = nameOf(d)
            val card = cardOf(d)
            val hasOut = when {
                // 3.5 mm のヘッドセット（変換アダプター含む）は聞く用の機器
                d.type == AudioDeviceInfo.TYPE_WIRED_HEADSET -> true
                d.type == AudioDeviceInfo.TYPE_LINE_ANALOG || d.type == AudioDeviceInfo.TYPE_LINE_DIGITAL -> false
                card != null -> outs.any { cardOf(it) == card }
                else -> outs.any { nameOf(it) == name }
            }
            val saved = prefs.getString(name, null)?.let { s -> Role.entries.firstOrNull { it.name == s } }
            Ext(d, name, hasOut, saved ?: if (hasOut) Role.LISTEN else Role.MIC, saved != null)
        }
    }

    /** 機器ごとの役割を覚える（null = 自動の判定に戻す） */
    fun setRole(context: Context, name: String, role: Role?) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().apply {
            if (role == null) remove(name) else putString(name, role.name)
        }.apply()
    }

    /** 外部マイクとして使える機器（マイクと判定したもの） */
    fun externalMics(context: Context): List<AudioDeviceInfo> =
        externals(context).filter { it.role == Role.MIC }.map { it.input }

    fun builtin(context: Context): AudioDeviceInfo? =
        context.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_INPUTS)
            .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }

    /**
     * 録音に使う入力。内蔵も明示する（null にすると Android が USB の機器へ回すことがあるため）。
     *  - 自動：マイクと判定した外部機器があればそれ、なければ内蔵
     *  - 内蔵：内蔵
     *  - 外部：マイクと判定した外部機器、なければ（聞く用でも）外部の入力
     */
    fun chooseInput(context: Context, mic: MicInput): AudioDeviceInfo? = when (mic) {
        MicInput.AUTO -> externalMics(context).firstOrNull() ?: builtin(context)
        MicInput.BUILTIN -> builtin(context)
        MicInput.EXTERNAL -> externalMics(context).firstOrNull() ?: externals(context).firstOrNull()?.input ?: builtin(context)
    }

    /** 振り分けが変わったかを見るための印（エンジンを作り直すか決める） */
    fun key(context: Context, mic: MicInput): String =
        chooseInput(context, mic)?.let { "${it.type}:${it.id}" } ?: "none"
}
