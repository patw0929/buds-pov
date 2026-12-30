package com.budspov

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.os.SystemClock
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap

/**
 * 選定的那一台相機。[tag] 是預設名稱最後 4 碼，沒有就是空的。
 * 名稱等於 Wi-Fi 名稱，所以只留這 4 碼；位址和 4 碼都不寫進記錄。
 */
data class CameraId(val address: String, val model: CameraModel, val tag: String = "") {
    /** 收不到名稱或使用者改過名稱時，用藍牙位址最後 4 碼分辨。 */
    val label get() = "${model.label} · ${tag.ifEmpty { address.filter { it != ':' }.takeLast(4) }}"

    companion object {
        private val TAG = Regex("OsmoPocket.*-([0-9A-Fa-f]{4})")

        /** 從預設名稱（OsmoPocket4-1A2B）取最後 4 碼；改過的名稱不取。 */
        fun tagOf(name: String) = TAG.matchEntire(name)?.groupValues?.get(1).orEmpty()
    }
}

enum class Signal { GONE, WEAK, MEDIUM, STRONG }

/** 清單上的一台相機。[last] 是上次連過的那一台。 */
data class CameraRow(val id: CameraId, val signal: Signal, val last: Boolean = false)

/** 附近相機的清單，規則和 ESP32 版的 cams.h 相同。不碰硬體，可以直接測。 */
class CameraList {
    class Found(val address: String, val seen: CameraModel.Seen)
    private class Entry(var seen: CameraModel.Seen, var rssi: Int, var at: Long) {
        var tag = ""
        var signal = Signal.GONE
    }

    private val all = LinkedHashMap<String, Entry>() // 先看到的在前面，選的時候才不會跳位置

    /** 收到一次廣播。不一定每次都有名稱和機型代碼，不能蓋掉先前收到的。 */
    @Synchronized
    fun add(address: String, name: String, code: Int?, rssi: Int, now: Long) {
        val e = all[address]
        if (e == null) {
            all[address] = Entry(CameraModel.Seen(name.ifEmpty { UNNAMED }, code), rssi, now).apply { tag = CameraId.tagOf(name) }
            return
        }
        e.seen = CameraModel.Seen(name.ifEmpty { e.seen.name }, code ?: e.seen.code)
        if (name.isNotEmpty()) e.tag = CameraId.tagOf(name)
        e.rssi = (e.rssi * 3 + rssi) / 4
        e.at = now
    }

    @Synchronized
    fun found() = all.map { Found(it.key, it.value.seen) }

    @Synchronized
    fun id(address: String): CameraId? {
        val e = all[address] ?: return null
        return CameraId(address, CameraModel.of(e.seen) ?: return null, e.tag)
    }

    /** 只列出可以連的機型。 */
    @Synchronized
    fun rows(now: Long, last: String?) = all.mapNotNull { (address, e) ->
        val id = id(address) ?: return@mapNotNull null
        e.signal = level(e, now)
        CameraRow(id, e.signal, address == last)
    }

    /** 在門檻附近不要一直跳，所以要看上一次的結果。 */
    private fun level(e: Entry, now: Long) = when {
        now - e.at > GONE_MS -> Signal.GONE
        e.rssi > (if (e.signal == Signal.STRONG) -64 else -58) -> Signal.STRONG
        e.rssi > (if (e.signal >= Signal.MEDIUM) -79 else -73) -> Signal.MEDIUM
        else -> Signal.WEAK
    }

    companion object {
        const val GONE_MS = 10_000L
        const val UNNAMED = "DJI ?"
    }
}

/** 用藍牙找附近的 DJI 裝置。只聽廣播，不連線也不配對。呼叫前要先取得藍牙權限。 */
@SuppressLint("MissingPermission")
class CameraScan(private val adapter: BluetoothAdapter) : Closeable {
    val list = CameraList()

    /** 掃描失敗的代碼；null 代表沒有問題。 */
    @Volatile var failure: Int? = null
        private set
    private val devices = ConcurrentHashMap<String, BluetoothDevice>()

    private val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val record = result.scanRecord ?: return
            val name = record.deviceName ?: result.device.name ?: ""
            val isDji = DJI_IDS.any { record.getManufacturerSpecificData(it) != null }
            if (!isDji && !name.contains("osmo", true) && !name.contains("pocket", true)) return
            devices[result.device.address] = result.device
            val code = record.getManufacturerSpecificData(DJI_ID)?.let(BleAdvert::modelCode)
            list.add(result.device.address, name, code, result.rssi, SystemClock.elapsedRealtime())
        }

        override fun onScanFailed(errorCode: Int) {
            failure = errorCode
        }
    }

    /** 藍牙沒開時回傳 false。 */
    fun start(): Boolean {
        val scanner = adapter.bluetoothLeScanner ?: return false
        scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
        return true
    }

    fun device(address: String) = devices[address]

    override fun close() {
        runCatching { adapter.bluetoothLeScanner?.stopScan(callback) }
    }

    private companion object {
        const val DJI_ID = 0x08AA
        val DJI_IDS = intArrayOf(DJI_ID, 0xF7AA) // F7AA 是別的品牌沿用 DJI 的代碼，連線方式不同，所以不採用它的機型代碼
    }
}
