package com.myfilmcamera.lens

import android.content.Context
import android.os.Build

/** 校正値の保存（物理カメラごと）。QR を読んだら put、MENU から消せる */
class LensStore(context: Context) {
    private val prefs = context.getSharedPreferences("lens_profiles", Context.MODE_PRIVATE)

    @Volatile var profiles: Map<String, LensProfile> = load()
        private set

    private fun load(): Map<String, LensProfile> = prefs.all.mapNotNull { (k, v) ->
        (v as? String)?.let { LensProfile.parse(it) }?.takeIf { it.device == Build.MODEL }?.let { k to it }
    }.toMap()

    /** 登録する。別の機種の値なら false */
    fun put(p: LensProfile): Boolean {
        if (p.device != Build.MODEL) return false
        prefs.edit().putString(p.cam, p.encode()).apply()
        profiles = load()
        return true
    }

    fun clear() {
        prefs.edit().clear().apply()
        profiles = emptyMap()
    }
}
