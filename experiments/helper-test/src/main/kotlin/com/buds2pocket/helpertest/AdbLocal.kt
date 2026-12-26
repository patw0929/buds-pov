package com.buds2pocket.helpertest

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import com.flyfishxu.kadb.Kadb
import com.flyfishxu.kadb.cert.KadbCert
import com.flyfishxu.kadb.cert.OkioFilePrivateKeyStore
import kotlinx.coroutines.runBlocking
import okio.Path.Companion.toPath
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** 連到這支手機自己的無線偵錯。只連 127.0.0.1，不會連到別的裝置。所有方法都不能在主執行緒呼叫。 */
class AdbLocal(private val context: Context) {
    init {
        KadbCert.configure(store = OkioFilePrivateKeyStore(File(context.filesDir, "adb_key.pem").absolutePath.toPath()))
    }

    fun pair(port: Int, code: String) = runBlocking { Kadb.pair("127.0.0.1", port, code, "buds2pocket") }

    fun shell(port: Int, command: String) = Kadb.create("127.0.0.1", port).use { it.shell(command) }

    /** 等這支手機公布的無線偵錯埠；找不到時回傳 null。 */
    fun findPort(type: String, waitMs: Long): Int? {
        val nsd = context.getSystemService(NsdManager::class.java)
        val found = AtomicInteger(0)
        val done = CountDownLatch(1)
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) {
                @Suppress("DEPRECATION")
                nsd.resolveService(info, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(i: NsdServiceInfo, error: Int) = Unit
                    override fun onServiceResolved(i: NsdServiceInfo) {
                        @Suppress("DEPRECATION") val host = i.host ?: return
                        if (isOwn(host) && inUse(i.port) && found.compareAndSet(0, i.port)) done.countDown()
                    }
                })
            }

            override fun onServiceLost(info: NsdServiceInfo) = Unit
            override fun onDiscoveryStarted(t: String) = Unit
            override fun onDiscoveryStopped(t: String) = Unit
            override fun onStartDiscoveryFailed(t: String, error: Int) = done.countDown()
            override fun onStopDiscoveryFailed(t: String, error: Int) = Unit
        }
        nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener)
        try {
            done.await(waitMs, TimeUnit.MILLISECONDS)
        } finally {
            runCatching { nsd.stopServiceDiscovery(listener) }
        }
        return found.get().takeIf { it > 0 }
    }

    /** 同一個 Wi-Fi 上可能有別的手機也開著無線偵錯，只認自己的。 */
    private fun isOwn(host: InetAddress) = NetworkInterface.getNetworkInterfaces().asSequence()
        .any { n -> n.inetAddresses.asSequence().any { it.address.contentEquals(host.address) } }

    private fun inUse(port: Int) = try {
        ServerSocket().use { it.bind(InetSocketAddress("127.0.0.1", port), 1) }
        false
    } catch (_: java.io.IOException) {
        true
    }

    companion object {
        const val CONNECT = "_adb-tls-connect._tcp"
        const val PAIRING = "_adb-tls-pairing._tcp"
    }
}
