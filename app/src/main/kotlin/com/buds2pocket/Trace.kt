package com.buds2pocket

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.util.concurrent.Executors

/** 系統記錄和 [Incidents] 的共同入口。不可傳入 Wi-Fi 名稱、密碼、藍牙位址、配對碼或金鑰。 */
object Trace {
    private const val TAG = "buds2pocket"

    @Volatile var incidents: Incidents? = null
        private set

    fun init(context: Context) {
        if (incidents != null) return
        val app = context.applicationContext
        val version = app.packageManager.getPackageInfo(app.packageName, 0)
        // 外部儲存空間的 App 專用資料夾：adb pull 就能拿，不需要權限
        incidents = Incidents(
            File(app.getExternalFilesDir(null) ?: app.filesDir, "incidents"),
            { "buds2pocket ${version.versionName}（${version.longVersionCode}） ${Build.MODEL} Android ${Build.VERSION.SDK_INT}" },
            Executors.newSingleThreadExecutor { Thread(it, "incidents").apply { isDaemon = true } },
        )
    }

    fun i(text: String) {
        Log.i(TAG, text)
        incidents?.add(TAG, text)
    }

    fun w(text: String, e: Throwable? = null) {
        if (e == null) Log.w(TAG, text) else Log.w(TAG, text, e)
        incidents?.add(TAG, if (e == null) "W $text" else "W $text ${e.javaClass.simpleName}")
    }

    /** 逐筆資料。只進記憶體；要同時看系統記錄時：adb shell setprop log.tag.<tag> DEBUG */
    fun raw(tag: String, text: String) {
        if (Log.isLoggable(tag, Log.DEBUG)) Log.d(tag, text)
        incidents?.add(tag, text)
    }

    fun trigger(reason: Incidents.Reason, detail: String) {
        Log.w(TAG, "incident: ${reason.slug} $detail")
        incidents?.trigger(reason, detail)
    }
}
