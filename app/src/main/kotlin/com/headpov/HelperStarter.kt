package com.headpov

import android.content.Context
import android.util.Log
import java.io.File

/** 背景小程式的金鑰和配對狀態，只存在 App 自己的資料夾。 */
object HelperStore {
    /** 配對的進度，顯示在畫面上。 */
    enum class Note { WAITING, FOUND, BAD_CODE, PAIRED, FAILED, TIMED_OUT, NEED_NOTIFICATION, OPEN_SETTINGS_YOURSELF }

    @Volatile var note: Note? = null
        private set

    /** [log] 只寫進系統記錄，不可放配對碼。 */
    fun note(value: Note, log: String = "") {
        Log.i(Helper.TAG, "pair: $value $log")
        note = value
    }

    fun clearNote() {
        note = null
    }

    @Synchronized
    fun key(c: Context): ByteArray {
        val f = File(c.filesDir, "helper_key")
        if (!f.exists()) f.writeText(Wire.hex(Wire.newKey()))
        return Wire.unhex(f.readText())
    }

    /** 記住小程式是在哪一次開機啟動的；沒重開機卻不見了，就是被系統關掉。 */
    fun setHelperBoot(c: Context, boot: Int) = File(c.filesDir, "helper_boot").writeText("$boot")

    fun helperBoot(c: Context) = File(c.filesDir, "helper_boot").takeIf { it.exists() }?.readText()?.toIntOrNull()

    fun paired(c: Context) = File(c.filesDir, "adb_paired").exists()

    fun setPaired(c: Context) = File(c.filesDir, "adb_paired").writeText("1")
}

/** 確認背景小程式在執行，沒有就透過無線偵錯啟動。外部動作由建構子傳入，方便測試。會等待，不能在主執行緒呼叫。 */
class HelperStarter(
    private val call: (Command) -> String,
    private val findPort: () -> Int?,
    private val shell: (port: Int, start: Boolean) -> Unit, // start 為 false 時只確認連得上
    private val sleep: (Long) -> Unit = Thread::sleep,
) {
    /** [ensure] 開始時小程式就在執行。 */
    var wasRunning = false
        private set

    enum class Outcome { RUNNING, NOT_PAIRED, ADB_OFF, NO_PORT, ADB_FAILED, NO_START }

    fun ensure(paired: Boolean, adbOn: Boolean, onStarting: () -> Unit = {}): Outcome {
        val running = ping()
        wasRunning = running != null
        if (running != null && running.startsWith("v=${Helper.VERSION} ")) return Outcome.RUNNING
        // 更新 App 後舊的小程式還能用；沒辦法換掉時就繼續用它，出門在外才不會突然不能跟隨
        fun orOld(o: Outcome) = if (running != null) Outcome.RUNNING else o
        if (!paired) return orOld(Outcome.NOT_PAIRED)
        if (!adbOn) return orOld(Outcome.ADB_OFF)
        onStarting()
        val port = findPort() ?: return orOld(Outcome.NO_PORT)
        try {
            if (running != null) {
                shell(port, false) // 先確定啟動得了新的，才結束舊的
                runCatching { call(Command.EXIT) }
                sleep(500)
            }
            shell(port, true)
        } catch (e: Exception) {
            return if (ping() != null) Outcome.RUNNING else Outcome.ADB_FAILED
        }
        repeat(20) {
            sleep(300)
            if (ping() != null) return Outcome.RUNNING
        }
        return Outcome.NO_START
    }

    private fun ping() = runCatching { call(Command.PING) }.getOrNull()
}
