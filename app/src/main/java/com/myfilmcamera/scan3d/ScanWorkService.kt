package com.myfilmcamera.scan3d

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder

/**
 * 撮影後の処理（仕上げ・保存）を、アプリを切り替えても続けるための前面サービス（v0.63.2）。
 * Android は裏に回ったアプリを数秒で凍結するので、処理の間だけ通知を出して前面サービスにする。
 * 計算そのものは ScanEngine の作業スレッドのまま。このサービスはプロセスを生かしておくだけ。
 * 終わったら「できました（タップで開く）」の通知を残して止まる。
 */
class ScanWorkService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val text = intent?.getStringExtra(EXTRA_TEXT) ?: "3D モデルを仕上げています"
        startForeground(ID_WORK, build(this, text, true), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        return START_NOT_STICKY
    }

    companion object {
        private const val CHANNEL = "scan3d"
        private const val ID_WORK = 3001
        private const val ID_DONE = 3002
        private const val EXTRA_TEXT = "text"
        @Volatile private var running = false
        @Volatile private var lastUpdateMs = 0L

        private fun channel(c: Context) {
            val nm = c.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL) == null)
                nm.createNotificationChannel(NotificationChannel(CHANNEL, "3D スキャンの処理", NotificationManager.IMPORTANCE_LOW))
        }

        private fun build(c: Context, text: String, ongoing: Boolean): Notification {
            channel(c)
            val open = PendingIntent.getActivity(c, 0, Intent(c, ScanActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            return Notification.Builder(c, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle(if (ongoing) "3D スキャン：処理中" else "3D スキャン")
                .setContentText(text)
                .setOngoing(ongoing)
                .setAutoCancel(!ongoing)
                .setOnlyAlertOnce(true)
                .setContentIntent(open)
                .build()
        }

        /** 処理を始めるとき（主スレッドでも作業スレッドでもよい） */
        fun start(c: Context, text: String) {
            c.getSystemService(NotificationManager::class.java).cancel(ID_DONE)
            running = true
            try {
                c.startForegroundService(Intent(c, ScanWorkService::class.java).putExtra(EXTRA_TEXT, text))
            } catch (e: Exception) {
                // 前面サービスを始められない（通知が許可されていない等）ときも、処理そのものは続ける
                running = false
            }
        }

        /** 途中の様子（1 秒に 1 回まで） */
        fun progress(c: Context, text: String) {
            if (!running) return
            val now = System.currentTimeMillis()
            if (now - lastUpdateMs < 1000) return
            lastUpdateMs = now
            c.getSystemService(NotificationManager::class.java).notify(ID_WORK, build(c, text, true))
        }

        /** 終わったとき：サービスを止め、結果の通知を残す（画面が前にあるときは残さない） */
        fun finish(c: Context, text: String, showResult: Boolean) {
            if (running) { running = false; c.stopService(Intent(c, ScanWorkService::class.java)) }
            val nm = c.getSystemService(NotificationManager::class.java)
            nm.cancel(ID_WORK)
            if (showResult) nm.notify(ID_DONE, build(c, text, false))
        }

        fun clearResult(c: Context) = c.getSystemService(NotificationManager::class.java).cancel(ID_DONE)
    }
}
