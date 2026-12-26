package com.buds2pocket.helpertest

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/** 免 Shizuku 的小測試。不連相機，不會動雲台。 */
class TestActivity : Activity() {
    private lateinit var log: TextView
    private val buttons = mutableListOf<Button>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setPadding(pad, pad, pad, pad)
        }
        fun button(text: String, work: () -> Unit) = Button(this).apply {
            this.text = text
            setOnClickListener { work() }
            buttons += this
            box.addView(this)
        }
        button("1 配對（只做一次）") { startPairing() }
        button("2 啟動小程式") { background { startHelper() } }
        button("3 測試解除限制") { background { testUnlock() } }
        button("4 測試重接耳機") { background { testHid() } }
        button("看小程式是否還在") { background { say("小程式還在：${call(Command.PING)}（${network()}）") } }
        button("停止小程式") { background { call(Command.EXIT); say("小程式已停止") } }
        log = TextView(this).apply { textSize = 15f; setTextIsSelectable(true) }
        box.addView(log)
        setContentView(ScrollView(this).apply { addView(box) })
    }

    override fun onStart() {
        super.onStart()
        Notes.onChange = { runOnUiThread { log.text = Notes.read(this) } }
        log.text = Notes.read(this)
    }

    override fun onStop() {
        Notes.onChange = null
        super.onStop()
    }

    private fun say(text: String) = Notes.add(this, text)

    private fun call(c: Command) = Wire.call(Notes.key(this), c)

    private fun background(work: () -> Unit) {
        buttons.forEach { it.isEnabled = false }
        Thread {
            try {
                work()
            } catch (e: IOException) {
                say("沒有完成：連不上小程式或無線偵錯（${e.javaClass.simpleName}，${network()}）")
            } catch (e: Exception) {
                say("沒有完成：${e.javaClass.simpleName} ${e.message.orEmpty().take(120)}")
            }
            runOnUiThread { buttons.forEach { it.isEnabled = true } }
        }.start()
    }

    private fun startPairing() {
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
            say("請允許通知，再按一次「1 配對」")
            return
        }
        startForegroundService(Intent(this, PairService::class.java))
        say("開始等配對視窗")
        runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
            .onFailure { say("請自己打開「設定 → 開發人員選項 → 無線偵錯」") }
    }

    private fun startHelper() {
        val running = runCatching { call(Command.PING) }.getOrNull()
        if (running != null) {
            if (running.startsWith("v=${Helper.VERSION} ")) return say("小程式已經在執行：$running")
            say("換掉舊版的小程式")
            call(Command.EXIT)
            Thread.sleep(500)
        }
        val adb = AdbLocal(this)
        val port = adb.findPort(AdbLocal.CONNECT, 10_000)
            ?: return say("找不到無線偵錯。請確認已連 Wi-Fi、無線偵錯是打開的")
        val r = adb.shell(port, Helper.startCommand(applicationInfo.sourceDir, Notes.key(this)))
        say("啟動指令 exit=${r.exitCode} ${r.allOutput.trim().take(120)}")
        repeat(20) {
            Thread.sleep(300)
            runCatching { call(Command.PING) }.onSuccess { return say("小程式啟動成功：$it") }
        }
        say("小程式沒有啟動")
    }

    /**
     * 先確定耳機接上而且讀得到，再恢復限制、確認讀不到，最後解除、確認又讀得到。
     * 少了第一步，耳機沒接上時的「找不到」會被誤認成限制的效果。
     */
    private fun testUnlock() {
        call(Command.UNLOCK)
        val hid = call(Command.CONNECT_HID)
        val start = samples(8_000)
        say("耳機：${hidText(hid)}，${describe(start)}")
        if (start == null || start == 0) return say("耳機還沒有資料，先不測限制。請點一下耳機，再按「4」")
        if (!call(Command.RESTRICT).endsWith("=0")) return say("無法恢復限制，測試不算數")
        var blocked = false
        try {
            blocked = samples(3_000) == null
            say("限制時：${if (blocked) "找不到感測器（正確）" else "還找得到，測試不算數"}")
        } finally {
            say("解除限制：${call(Command.UNLOCK)}")
        }
        val after = samples(6_000)
        say("解除後：${describe(after)} → ${if (blocked && after != null && after > 0) "3 通過" else "3 沒通過"}（${network()}）")
    }

    private fun hidText(r: String) =
        com.buds2pocket.HidLink.Result.entries.firstOrNull { it.name == r }?.let { "$r ${it.message}" } ?: r

    private fun testHid() {
        say("解除限制：${call(Command.UNLOCK)}")
        val result = call(Command.RESTART_HID)
        Thread.sleep(1_500) // 重接後感測器會重新出現
        val n = samples(8_000)
        say("重接耳機：${hidText(result)}，${describe(n)} → ${if (result == "CONNECTED" && n != null && n > 0) "4 通過" else "4 沒通過"}（${network()}）")
    }

    private fun describe(n: Int?) = if (n == null) "找不到感測器" else "找到感測器，收到 $n 筆"

    /** null 代表找不到感測器。舊的 SensorManager 會記住找不到的清單，所以每次換新的 Context。 */
    private fun samples(ms: Long): Int? {
        val manager = createAttributionContext(null).getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val seen = object : SensorManager.DynamicSensorCallback() {}
        manager.registerDynamicSensorCallback(seen, mainThreadHandler)
        val count = AtomicInteger()
        val listener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) { count.incrementAndGet() }
            override fun onAccuracyChanged(s: Sensor?, a: Int) = Unit
        }
        try {
            val end = System.nanoTime() + ms * 1_000_000
            var sensor: Sensor? = null
            while (sensor == null && System.nanoTime() < end) {
                sensor = manager.getDynamicSensorList(HEAD_TRACKER).firstOrNull()
                if (sensor == null) Thread.sleep(100)
            }
            if (sensor == null || !manager.registerListener(listener, sensor, 20_000, mainThreadHandler)) return null
            while (System.nanoTime() < end) Thread.sleep(50)
            return count.get()
        } finally {
            manager.unregisterListener(listener)
            manager.unregisterDynamicSensorCallback(seen)
        }
    }

    private fun network(): String {
        val cm = getSystemService(ConnectivityManager::class.java)
        val wifi = cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val adb = Settings.Global.getInt(contentResolver, "adb_wifi_enabled", 0) == 1
        return "Wi-Fi ${if (wifi) "開" else "沒連"}、無線偵錯${if (adb) "開" else "關"}"
    }

    private val mainThreadHandler by lazy { android.os.Handler(mainLooper) }

    private companion object {
        const val HEAD_TRACKER = 37
    }
}
