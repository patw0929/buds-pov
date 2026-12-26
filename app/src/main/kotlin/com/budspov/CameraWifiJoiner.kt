package com.budspov

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import java.io.Closeable
import java.io.IOException
import java.net.DatagramSocket
import java.net.Socket

/**
 * 加入相機的 Wi-Fi。只有本 App 的 socket 會走這個網路，手機其他連線不受影響。
 * 做法參考 OpenCine 的 CameraApJoiner.kt（Apache-2.0，見 reference-python/NOTICE）。
 */
class CameraWifiJoiner(context: Context) : SocketBinder, Closeable {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val wifi = context.getSystemService(WifiManager::class.java)
    private var callback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var closed = false
    @Volatile private var unavailable = false
    @Volatile var network: Network? = null
        private set

    val vpnActive get() = connectivity.getNetworkCapabilities(connectivity.activeNetwork)
        ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true

    /** 會跳出系統的確認視窗。 */
    fun join(camera: CameraWifi) {
        if (!wifi.isWifiEnabled) throw CameraException("請先打開手機的 Wi-Fi", CameraIssue.WIFI_OFF)
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(
                WifiNetworkSpecifier.Builder().setSsid(camera.ssid).setWpa2Passphrase(camera.password).build()
            )
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) {
                Trace.i("camera wifi available")
                network = n
            }

            override fun onLost(n: Network) {
                Trace.i("camera wifi lost")
                if (network == n) network = null
            }

            override fun onUnavailable() {
                Trace.i("camera wifi unavailable")
                unavailable = true
            }
        }
        callback = cb
        connectivity.requestNetwork(request, cb, JOIN_TIMEOUT_MS)
        awaitNetwork(JOIN_TIMEOUT_MS / 1000.0 + 5)
    }

    /** Android 可能在加入幾秒後換一個 Network；等它回來。 */
    fun awaitNetwork(timeout: Double) {
        val end = monotonic() + timeout
        while (network == null) {
            if (closed) throw IOException("已取消")
            if (unavailable || monotonic() > end) throw CameraException("沒有連上相機的 Wi-Fi（被取消，或相機的 Wi-Fi 沒有開啟）", CameraIssue.WIFI_NOT_JOINED)
            Thread.sleep(50)
        }
    }

    private fun current() = network ?: throw CameraException("相機的 Wi-Fi 斷線了", CameraIssue.WIFI_LOST)
    override fun bind(socket: Socket) = explain { current().bindSocket(socket) }
    override fun bind(socket: DatagramSocket) = explain { current().bindSocket(socket) }

    /** VPN 開著時，系統會用 EPERM 拒絕 App 直接使用相機的 Wi-Fi。 */
    private fun explain(action: () -> Unit) = try {
        action()
    } catch (e: IOException) {
        if ("EPERM" in e.message.orEmpty()) throw CameraException("手機不允許使用相機的 Wi-Fi，請確認 VPN 已完全關閉", CameraIssue.VPN, cause = e)
        throw e
    }

    override fun close() {
        closed = true
        callback?.let { runCatching { connectivity.unregisterNetworkCallback(it) } }
        callback = null
        network = null
    }

    private companion object {
        const val JOIN_TIMEOUT_MS = 60_000
    }
}
