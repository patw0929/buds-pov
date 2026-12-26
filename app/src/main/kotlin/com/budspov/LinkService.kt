package com.budspov

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon

/**
 * 相機連線期間的通知。沒有它，App 一到背景系統就會收回相機的 Wi-Fi、凍結程式。
 * 只負責讓程式活著；連線本身和何時中斷由 [MainActivity] 管。
 */
class LinkService : Service() {
    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == DISCONNECT) {
            Trace.i("link service: disconnect")
            onDisconnect?.invoke()
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.link_channel), NotificationManager.IMPORTANCE_LOW))
            startForeground(ID, note(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            Trace.i("link service: on")
        } catch (e: RuntimeException) { // 系統不允許時只是背景連線留不久，不影響使用
            Trace.w("link service failed", e)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    /** 從最近使用的 App 滑掉就是不用了。 */
    override fun onTaskRemoved(rootIntent: Intent?) {
        onDisconnect?.invoke()
        stopSelf()
    }

    private fun note(): Notification {
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val off = PendingIntent.getService(this, 3, Intent(this, LinkService::class.java).setAction(DISCONNECT), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(getString(R.string.link_title)).setContentText(getString(R.string.link_text))
            .setOngoing(true).setContentIntent(open)
            .addAction(Notification.Action.Builder(null as Icon?, getString(R.string.link_disconnect), off).build())
            .build()
    }

    companion object {
        private const val CHANNEL = "link"
        private const val ID = 2
        private const val DISCONNECT = "com.budspov.DISCONNECT"

        /** 在主執行緒呼叫。 */
        var onDisconnect: (() -> Unit)? = null

        /** 只在 App 還在畫面上時呼叫。用 startService：馬上又停止時，startForegroundService 會讓系統判定當機。 */
        fun start(c: Context) {
            runCatching { c.startService(Intent(c, LinkService::class.java)) }.onFailure { Trace.w("link service start: ${it.javaClass.simpleName}") }
        }

        fun stop(c: Context) {
            c.stopService(Intent(c, LinkService::class.java))
        }
    }
}
