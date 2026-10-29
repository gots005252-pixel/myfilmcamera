package com.myfilmcamera.render

import android.opengl.GLES30
import android.util.Log

/** GL の共通の手順（プレビューと編集の書き出しで同じものを使う） */
object Gl {
    private const val TAG = "Gl"

    /** 頂点・断片シェーダをコンパイルしてつなぐ。失敗したらログに書いて例外を投げる */
    fun program(vs: String, fs: String): Int {
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, compile(GLES30.GL_VERTEX_SHADER, vs))
        GLES30.glAttachShader(p, compile(GLES30.GL_FRAGMENT_SHADER, fs))
        GLES30.glLinkProgram(p)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(p)
            Log.e(TAG, log)
            throw IllegalStateException("シェーダのリンクに失敗: $log")
        }
        return p
    }

    private fun compile(type: Int, src: String): Int {
        val s = GLES30.glCreateShader(type)
        GLES30.glShaderSource(s, src)
        GLES30.glCompileShader(s)
        val ok = IntArray(1)
        GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(s)
            Log.e(TAG, log)
            throw IllegalStateException("シェーダのコンパイルに失敗: $log")
        }
        return s
    }
}
