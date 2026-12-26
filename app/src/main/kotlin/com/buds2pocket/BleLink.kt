package com.buds2pocket

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import java.io.Closeable
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * 用藍牙喚醒相機的 Wi-Fi。流程參考 OpenCine 的 BleLink.kt（Apache-2.0，見 reference-python/NOTICE）。
 * [open] 會等待，不能在主執行緒呼叫。呼叫前要先取得藍牙權限。
 */
@SuppressLint("MissingPermission")
class BleLink(private val context: Context, private val status: (String) -> Unit) : Closeable {
    private class Event(val kind: String, val status: Int)

    private val events = LinkedBlockingQueue<Event>()
    private val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
    private var gatt: BluetoothGatt? = null
    private var fff5: BluetoothGattCharacteristic? = null
    @Volatile private var closed = false
    @Volatile private var lost = false
    val isConnected get() = !closed && !lost

    private val pairing = Pairing(::writeFrame, ::checkAlive)

    fun open(): CameraWifi {
        if (adapter?.isEnabled != true) throw IOException("請先打開手機的藍牙")
        status("正在用藍牙尋找相機…")
        val device = scan()
        status("找到相機，藍牙連線中…")
        connect(device)
        val wifi = pairing.run({ status("相機螢幕若出現配對要求，請按同意") })
        thread(isDaemon = true, name = "camera-ble") {
            try {
                while (isConnected) {
                    pairing.keepAlive()
                    Thread.sleep(780) // 加上寫入後的 0.12 秒約為 0.9 秒
                }
            } catch (e: IOException) {
                Trace.w("ble keepalive ended: ${e.message}")
            }
        }
        return wifi
    }

    private fun checkAlive() {
        if (closed) throw IOException("已取消")
        if (lost) throw IOException("相機的藍牙斷線了")
    }

    // ---- 尋找 ----

    private fun scan(): BluetoothDevice {
        class Found(val device: BluetoothDevice, val name: String)

        val found = ConcurrentHashMap<String, Found>()
        val failure = LinkedBlockingQueue<Int>()
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val record = result.scanRecord ?: return
                val name = record.deviceName ?: result.device.name ?: ""
                val isDji = DJI_IDS.any { record.getManufacturerSpecificData(it) != null }
                if (isDji || name.contains("osmo", true) || name.contains("pocket", true)) {
                    found[result.device.address] = Found(result.device, name.ifEmpty { "DJI 裝置" })
                }
            }

            override fun onScanFailed(errorCode: Int) {
                failure.put(errorCode)
            }
        }
        val scanner = adapter?.bluetoothLeScanner ?: throw IOException("手機的藍牙無法掃描")
        scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
        try {
            val start = monotonic()
            var pocketAt: Double? = null
            while (monotonic() - start < 20) {
                checkAlive()
                failure.poll(200, TimeUnit.MILLISECONDS)?.let { throw IOException("藍牙掃描失敗（代碼 $it）") }
                val all = found.values.toList()
                val pockets = all.filter { it.name.contains("pocket", true) }
                if (pockets.isNotEmpty() && pocketAt == null) pocketAt = monotonic()
                // 多等一下，確認附近沒有第二台；不要配對到別的 DJI 裝置
                val pool = when {
                    pocketAt != null && monotonic() - pocketAt > 1.5 -> pockets
                    pocketAt == null && monotonic() - start > 8 -> all
                    else -> continue
                }
                if (pool.size == 1) return pool[0].device
                val fours = pool.filter { it.name.replace(" ", "").contains("pocket4", true) }
                if (fours.size == 1) return fours[0].device
                if (pool.size > 1) {
                    throw IOException("附近有多台 DJI 裝置：${pool.joinToString("、") { it.name }}。請只開 Pocket 4")
                }
            }
        } finally {
            runCatching { scanner.stopScan(callback) }
        }
        throw IOException("找不到相機。請把 Pocket 4 開機、靠近手機，並關閉 DJI Mimo")
    }

    // ---- GATT：一次只能有一個操作，所以每一步都等到回呼 ----

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            Trace.i("ble connection status=$status state=$newState")
            if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) lost = true
            events.put(Event("connect", status))
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) = events.put(Event("mtu", status))
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) = events.put(Event("services", status))
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) =
            events.put(Event("notify", status))

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (c.uuid == FFF4) events.put(Event("arm", status))
        }

        private val streams = ConcurrentHashMap<UUID, DumlStream>()

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) =
            streams.getOrPut(c.uuid) { DumlStream() }.feed(value).forEach(pairing::received)
    }

    /** 等某個操作完成，回傳狀態；逾時回傳 null。 */
    private fun await(kind: String, timeout: Double): Int? {
        val end = monotonic() + timeout
        while (monotonic() < end) {
            checkAlive()
            val e = events.poll(100, TimeUnit.MILLISECONDS) ?: continue
            if (e.kind == kind) return e.status
        }
        return null
    }

    private fun connect(device: BluetoothDevice) {
        val g = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
            ?: throw IOException("藍牙連線失敗")
        gatt = g
        await("connect", 10.0) ?: throw IOException("藍牙連線逾時")
        // MTU 完成後才能找服務，否則請求可能被丟掉
        if (g.requestMtu(512)) await("mtu", 1.5)
        if (!g.discoverServices() || await("services", 10.0) != BluetoothGatt.GATT_SUCCESS) {
            throw IOException("讀不到相機的藍牙服務")
        }
        val service = g.getService(FFF0)
        val fff4 = service?.getCharacteristic(FFF4)
        fff5 = service?.getCharacteristic(FFF5)
        if (fff4 == null || fff5 == null) throw IOException("這台裝置沒有相機控制服務")
        if (!enableNotify(g, fff4)) throw IOException("無法開啟相機的藍牙通知")
        enableNotify(g, fff5!!) // 有些機型的 fff5 不支援通知
        val armed = g.writeCharacteristic(fff4, byteArrayOf(1, 0), BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
        if (armed != BluetoothStatusCodes.SUCCESS || await("arm", 5.0) != BluetoothGatt.GATT_SUCCESS) {
            throw IOException("相機不接受藍牙配對")
        }
    }

    private fun enableNotify(g: BluetoothGatt, c: BluetoothGattCharacteristic): Boolean {
        val d = c.getDescriptor(CCCD) ?: return false
        if (!g.setCharacteristicNotification(c, true)) return false
        val started = g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        return started == BluetoothStatusCodes.SUCCESS && await("notify", 5.0) == BluetoothGatt.GATT_SUCCESS
    }

    private fun writeFrame(data: ByteArray) {
        val c = fff5 ?: throw IOException("藍牙尚未連線")
        for (i in 0 until 10) {
            checkAlive()
            val r = gatt?.writeCharacteristic(c, data, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
            Thread.sleep(120) // 連續寫入會被相機丟掉
            if (r == BluetoothStatusCodes.SUCCESS) return
        }
        throw IOException("藍牙寫入失敗")
    }

    override fun close() {
        closed = true
        gatt?.let {
            runCatching { it.disconnect() }
            runCatching { it.close() }
        }
    }

    private companion object {
        val DJI_IDS = intArrayOf(0x08AA, 0xF7AA)
        fun uuid(short: String): UUID = UUID.fromString("0000$short-0000-1000-8000-00805f9b34fb")
        val FFF0 = uuid("fff0")
        val FFF4 = uuid("fff4")
        val FFF5 = uuid("fff5")
        val CCCD = uuid("2902")
    }
}
