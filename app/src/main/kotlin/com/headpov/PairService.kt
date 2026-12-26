package com.headpov

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon

/**
 * 配對碼的視窗一離開就失效，所以用通知輸入 6 位數，不用切回 App。
 * shortService 最多約 3 分鐘，時間到系統會呼叫 onTimeout。
 */
class PairService : Service() {
    @Volatile private var port = 0
    private var searching = false
    private var pairing = false
    @Volatile private var destroyed = false

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        manager().createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.pair_channel), NotificationManager.IMPORTANCE_HIGH))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(ID, note(getString(R.string.pair_wait_title), getString(R.string.pair_wait_text)), ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
        val code = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(CODE)?.toString()?.trim()
        if (code == null) search() else pair(code)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        destroyed = true
        super.onDestroy()
    }

    override fun onTimeout(startId: Int) {
        HelperStore.note(HelperStore.Note.TIMED_OUT)
        stopSelf()
    }

    private fun search() {
        if (searching) return
        searching = true
        port = 0 // 每次打開配對視窗，埠都不同
        Thread {
            val end = System.nanoTime() + 150_000_000_000L
            while (port == 0 && !destroyed && System.nanoTime() < end) port = AdbLocal(this).findPort(AdbLocal.PAIRING, 10_000) ?: 0
            searching = false
            if (port > 0 && !destroyed) {
                HelperStore.note(HelperStore.Note.FOUND)
                manager().notify(ID, note(getString(R.string.pair_code_title), getString(R.string.pair_code_text), input = true))
            }
        }.start()
    }

    private fun pair(code: String) {
        if (pairing) return
        if (!Regex("\\d{6}").matches(code) || port == 0) {
            HelperStore.note(HelperStore.Note.BAD_CODE)
            manager().notify(ID, note(getString(R.string.pair_code_title), getString(R.string.pair_code_bad), input = port > 0))
            return
        }
        pairing = true
        manager().notify(ID, note(getString(R.string.pair_working), ""))
        Thread {
            val error = runCatching { AdbLocal(this).pair(port, code) }.exceptionOrNull()
            // 例外訊息可能很長，只記類別和簡短原因；配對碼不記
            if (error == null) HelperStore.setPaired(this)
            if (error == null) HelperStore.note(HelperStore.Note.PAIRED)
            else HelperStore.note(HelperStore.Note.FAILED, "${error.javaClass.simpleName} ${error.message.orEmpty().replace(code, "******").take(120)}")
            pairing = false
            stopForeground(STOP_FOREGROUND_DETACH)
            manager().notify(ID, note(
                getString(if (error == null) R.string.pair_ok else R.string.pair_failed),
                getString(if (error == null) R.string.pair_ok_text else R.string.pair_failed_text, getString(R.string.app_name)), ongoing = false))
            stopSelf()
        }.start()
    }

    private fun note(title: String, text: String, input: Boolean = false, ongoing: Boolean = true): Notification {
        val b = Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(title).setContentText(text).setOngoing(ongoing)
        if (input) {
            val reply = PendingIntent.getForegroundService(
                this, 1, Intent(this, PairService::class.java), PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            b.addAction(Notification.Action.Builder(null as Icon?, getString(R.string.pair_code_action), reply)
                .addRemoteInput(RemoteInput.Builder(CODE).setLabel(getString(R.string.pair_code_label)).build()).build())
        }
        return b.build()
    }

    private fun manager() = getSystemService(NotificationManager::class.java)

    private companion object {
        const val CHANNEL = "pair"
        const val ID = 1
        const val CODE = "code"
    }
}
