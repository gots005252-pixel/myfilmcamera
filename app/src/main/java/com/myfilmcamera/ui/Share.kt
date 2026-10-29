package com.myfilmcamera.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File

/** 共有（写真・動画・記録・文字）。どの画面からも同じ手順で送る */
object Share {
    /**
     * uris を送る（複数ならまとめて）。uris が空なら文字だけを送る。
     * @return 共有の画面を出せたか
     */
    fun send(context: Context, uris: List<Uri>, mime: String, title: String?, text: String? = null, subject: String? = null): Boolean =
        runCatching {
            val send = if (uris.size > 1) Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                else Intent(Intent.ACTION_SEND).apply { uris.firstOrNull()?.let { putExtra(Intent.EXTRA_STREAM, it) } }
            send.type = mime
            text?.let { send.putExtra(Intent.EXTRA_TEXT, it) }
            subject?.let { send.putExtra(Intent.EXTRA_SUBJECT, it) }
            if (uris.isNotEmpty()) {
                // 受け取る側に読む権限を渡す（ClipData に載せないと渡らないアプリがある）
                send.clipData = ClipData.newRawUri("", uris[0]).also { c -> uris.drop(1).forEach { c.addItem(ClipData.Item(it)) } }
                send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(send, title)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess

    /** アプリの中のファイル（cache・files）を送る */
    fun file(context: Context, file: File, mime: String, title: String, text: String? = null): Boolean =
        runCatching { FileProvider.getUriForFile(context, "${context.packageName}.files", file) }.getOrNull()
            ?.let { send(context, listOf(it), mime, title, text) } ?: false

    /** 文字だけを送る */
    fun text(context: Context, text: String, title: String? = null, subject: String? = null): Boolean =
        send(context, emptyList(), "text/plain", title, text, subject)
}
