package com.buds2pocket

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import android.os.Process
import android.util.Log
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * 只在 shell 身分的程序中使用（BLUETOOTH_PRIVILEGED）。替已連線、有 HID 服務的耳機接上 HID，
 * 不碰音樂與通話，也不改「輸入裝置」開關。用的是沒有公開的介面，系統更新後可能失效。
 */
@SuppressLint("MissingPermission", "PrivateApi", "BlockedPrivateApi", "SoonBlockedPrivateApi", "DiscouragedPrivateApi")
object HidLink {
    enum class Result(val message: String, val final: Boolean) {
        CONNECTED("已接上頭部動作通道，等待耳機資料…", false),
        NO_HEADSET("連上的耳機沒有頭部動作功能", true),
        SWITCHED_OFF("藍牙設定裡 LinkBuds S 的「輸入裝置」是關閉的，請打開", true),
        REJECTED("系統拒絕接上頭部動作通道", false),
        TIMED_OUT("頭部動作通道沒有接上", false),
        ERROR("無法透過 Shizuku 接上頭部動作通道", false),
    }

    private const val TAG = "buds2pocket"
    private const val HID_HOST = 4
    private const val HID_UUID = "00001124-0000-1000-8000-00805f9b34fb"
    private const val POLICY_FORBIDDEN = 0
    private const val WAIT_MS = 6_000L

    /** 會等到接上或逾時，不能在主執行緒呼叫。 */
    fun connect(): Result = run(Action.CONNECT)

    /** 先斷開 HID 再接回；音樂和通話不動。 */
    fun restart(): Result = run(Action.RESTART)

    private enum class Action { CHECK, CONNECT, RESTART }

    private fun run(action: Action): Result = try {
        val context = ShellContext(systemContext())
        val adapter = BluetoothAdapter::class.java.getDeclaredMethod("createAdapter", Context::class.java)
            .apply { isAccessible = true }.invoke(null, context) as BluetoothAdapter
        withHidHost(context, adapter) { hid -> attach(adapter, hid, action) }
    } catch (e: Throwable) { // 隱藏介面改變時會是 NoSuchMethodError 之類，不能讓服務當掉
        Log.w(TAG, "hid failed", e)
        Result.ERROR
    }

    private fun attach(adapter: BluetoothAdapter, hid: BluetoothProfile, action: Action): Result {
        fun call(name: String, d: BluetoothDevice) =
            hid.javaClass.getMethod(name, BluetoothDevice::class.java).invoke(hid, d)

        val device = adapter.bondedDevices.firstOrNull(::isHeadset) ?: return Result.NO_HEADSET
        fun waitFor(wanted: Int, ms: Long): Boolean {
            val end = System.nanoTime() + ms * 1_000_000
            while (hid.getConnectionState(device) != wanted) {
                if (System.nanoTime() > end) return false
                Thread.sleep(50)
            }
            return true
        }

        var state = hid.getConnectionState(device)
        val policy = call("getConnectionPolicy", device) as Int
        Log.i(TAG, "hid state=$state policy=$policy action=$action") // 不記錄位址
        if (policy == POLICY_FORBIDDEN) return Result.SWITCHED_OFF
        if (action == Action.RESTART && state == BluetoothProfile.STATE_CONNECTED) {
            if (call("disconnect", device) != true) return Result.REJECTED
            if (!waitFor(BluetoothProfile.STATE_DISCONNECTED, 2_000)) Log.w(TAG, "hid disconnect not confirmed")
            Thread.sleep(300)
            state = hid.getConnectionState(device) // 耳機可能已經自己接回來
        }
        if (state == BluetoothProfile.STATE_CONNECTED) return Result.CONNECTED
        if (action == Action.CHECK) return Result.TIMED_OUT
        if (state != BluetoothProfile.STATE_CONNECTING && call("connect", device) != true) return Result.REJECTED
        return if (waitFor(BluetoothProfile.STATE_CONNECTED, WAIT_MS)) Result.CONNECTED else Result.TIMED_OUT
    }

    /** 已連線的音訊裝置，而且有 HID 服務；排除鍵盤、滑鼠和沒有頭部動作的耳機。 */
    private fun isHeadset(d: BluetoothDevice) =
        BluetoothDevice::class.java.getMethod("isConnected").invoke(d) == true &&
            d.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.AUDIO_VIDEO &&
            d.uuids.orEmpty().any { it.toString().equals(HID_UUID, ignoreCase = true) }

    private fun withHidHost(context: Context, adapter: BluetoothAdapter, block: (BluetoothProfile) -> Result): Result {
        val latch = CountDownLatch(1)
        var proxy: BluetoothProfile? = null
        val listener = object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, p: BluetoothProfile) {
                proxy = p
                latch.countDown()
            }

            override fun onServiceDisconnected(profile: Int) = Unit
        }
        if (!adapter.getProfileProxy(context, listener, HID_HOST)) return Result.ERROR
        if (!latch.await(3, TimeUnit.SECONDS)) return Result.ERROR
        val hid = proxy ?: return Result.ERROR
        return try {
            block(hid)
        } finally {
            adapter.closeProfileProxy(HID_HOST, hid)
        }
    }

    /** 第一次一定要在主執行緒呼叫（ActivityThread 會建立 Handler），之後哪個執行緒都可以。 */
    internal fun systemContext(): Context {
        val c = Class.forName("android.app.ActivityThread")
        // app_process 啟動的程序沒有做這一步，藍牙類別會找不到系統服務
        runCatching { c.getDeclaredMethod("initializeMainlineModules").apply { isAccessible = true }.invoke(null) }
        val thread = c.getMethod("currentActivityThread").invoke(null) ?: c.getMethod("systemMain").invoke(null)
        return c.getMethod("getSystemContext").invoke(thread) as Context
    }

    /** 系統會核對呼叫者的 uid 和套件名稱，shell 程序要用 shell 的名稱。 */
    private class ShellContext(base: Context) : ContextWrapper(base) {
        override fun getPackageName() = "com.android.shell"
        override fun getOpPackageName() = "com.android.shell"
        override fun getApplicationContext(): Context = this
        override fun getAttributionSource() =
            AttributionSource.Builder(Process.myUid()).setPackageName("com.android.shell").build()
    }

    /** 只查狀態、不連線的診斷：adb shell 'CLASSPATH=$(pm path com.buds2pocket | cut -d: -f2) app_process / com.buds2pocket.HidLink' */
    @JvmStatic
    fun main(args: Array<String>) {
        @Suppress("DEPRECATION") Looper.prepareMainLooper()
        systemContext()
        Thread {
            println("hid: ${run(Action.CHECK)}")
            exitProcess(0)
        }.start()
        Looper.loop()
    }
}
