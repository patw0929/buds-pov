package com.budspov

import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * 以 shell 身分留在背景的小程式，由無線偵錯啟動一次；之後關掉無線偵錯和 Wi-Fi 也還在，重開機才會消失。
 * 金鑰從標準輸入讀取，不放在命令列。
 */
object Helper {
    const val TAG = "buds2helper"
    private const val PROCESS = "budspov_helper"

    /** 程式有改就加一。更新 App 後舊的小程式還在執行，靠這個分辨並換掉。 */
    const val VERSION = 3

    @JvmStatic
    fun main(args: Array<String>) {
        if (Process.myUid() != Process.SHELL_UID) exitProcess(3)
        val key = try { Wire.unhex(readln().trim()) } catch (_: Exception) { exitProcess(4) }
        val server = try { Wire.listen() } catch (e: Exception) {
            Log.w(TAG, "port busy", e)
            exitProcess(5)
        }
        @Suppress("DEPRECATION") Looper.prepareMainLooper() // HidLink 的回呼需要主執行緒
        try {
            HidLink.systemContext()
        } catch (e: Throwable) { // 只影響接耳機，解除限制仍然能用
            Log.w(TAG, "system context failed", e)
        }
        val started = SystemClock.elapsedRealtime()
        Log.i(TAG, "helper started pid=${Process.myPid()}")
        Thread {
            while (true) {
                val socket = try { server.accept() } catch (e: Exception) {
                    Log.w(TAG, "accept failed", e)
                    exitProcess(6)
                }
                var exit = false
                try {
                    Wire.serve(socket, key) { command ->
                        Log.i(TAG, "helper command=$command")
                        when (command) {
                            Command.PING -> "v=$VERSION pid=${Process.myPid()} up=${(SystemClock.elapsedRealtime() - started) / 1000}s"
                            Command.UNLOCK -> "exit=${unlock()}"
                            Command.CONNECT_HID -> HidLink.connect().name
                            Command.RESTART_HID -> HidLink.restart().name
                            Command.EXIT -> "bye".also { exit = true }
                        }.also { Log.i(TAG, "helper $command -> $it") }
                    }
                } catch (e: Exception) { // 一個壞掉的連線不能讓小程式結束
                    Log.w(TAG, "request failed: ${e.javaClass.simpleName}")
                }
                if (exit) exitProcess(0)
            }
        }.start()
        Looper.loop()
    }

    fun unlock(): Int = try {
        val p = ProcessBuilder("cmd", "sensorservice", "unrestrict-ht").redirectErrorStream(true).start()
        if (p.waitFor(5, TimeUnit.SECONDS)) p.exitValue() else (-1).also { p.destroy() }
    } catch (_: Exception) {
        -2
    }

    /**
     * 在 adb shell 執行的啟動指令。setsid 讓它脫離這次連線，無線偵錯關掉後才不會一起結束。
     * 先結束同名的舊程式：移除 App 再安裝後，它還在執行、佔住連接埠，但金鑰已經不同，沒辦法請它自己結束。
     */
    fun startCommand(apk: String, key: ByteArray): String {
        require(Regex("[A-Za-z0-9/_.=~+-]+").matches(apk)) { "unexpected apk path" }
        val run = "CLASSPATH=$apk exec app_process /system/bin --nice-name=$PROCESS ${Helper::class.java.name}"
        return "kill \$(pidof $PROCESS) 2>/dev/null; sleep 0.5; echo ${Wire.hex(key)} | setsid sh -c '$run' >/dev/null 2>&1 &"
    }
}
