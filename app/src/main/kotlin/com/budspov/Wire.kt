package com.budspov

import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** 背景小程式只認得這幾個固定動作，不接受任意指令。舊版小程式靠順序辨認，新的只能加在最後。 */
enum class Command { PING, UNLOCK, CONNECT_HID, RESTART_HID, EXIT }

/**
 * App 和背景小程式在本機 127.0.0.1 上的對話。雙方都要證明自己有同一把金鑰，金鑰本身不會送出，
 * 所以其他 App 連得到這個埠也無法下指令，也無法假冒小程式。
 */
object Wire {
    const val PORT = 47140 // 47137 是 experiments/helper-test 用的；47138（buds2pocket）和 47139（Head POV）是改名前的，舊的小程式重開機前還在
    private const val NONCE = 16
    private const val MAX_TEXT = 4000

    fun newKey() = ByteArray(32).also { SecureRandom().nextBytes(it) }

    private fun mac(key: ByteArray, vararg parts: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, "HmacSHA256"))
        parts.forEach { update(it) }
        doFinal()
    }

    private fun nonce() = ByteArray(NONCE).also { SecureRandom().nextBytes(it) }

    /** 處理一個連線。金鑰不對就直接關掉，不執行也不回應。 */
    fun serve(socket: Socket, key: ByteArray, run: (Command) -> String) = socket.use { s ->
        s.soTimeout = 3_000
        val input = DataInputStream(s.getInputStream())
        val out = DataOutputStream(s.getOutputStream())
        val mine = nonce()
        out.write(mine)
        out.flush()
        val theirs = ByteArray(NONCE).also { input.readFully(it) }
        val code = input.readUnsignedByte()
        val proof = ByteArray(32).also { input.readFully(it) }
        val head = byteArrayOf(code.toByte())
        if (!MessageDigest.isEqual(proof, mac(key, "app".toByteArray(), mine, theirs, head))) return@use
        val command = Command.entries.getOrNull(code) ?: return@use
        val text = run(command).take(MAX_TEXT)
        out.write(mac(key, "helper".toByteArray(), mine, theirs, head, text.toByteArray()))
        out.writeUTF(text)
        out.flush()
    }

    /** 連不上時丟出 IOException；回應的證明不對時丟出 SecurityException。 */
    fun call(key: ByteArray, command: Command, port: Int = PORT, timeoutMs: Int = 15_000): String = Socket().use { s ->
        s.connect(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 1_000)
        s.soTimeout = timeoutMs
        val input = DataInputStream(s.getInputStream())
        val out = DataOutputStream(s.getOutputStream())
        val theirs = ByteArray(NONCE).also { input.readFully(it) }
        val mine = nonce()
        val head = byteArrayOf(command.ordinal.toByte())
        out.write(mine)
        out.write(head)
        out.write(mac(key, "app".toByteArray(), theirs, mine, head))
        out.flush()
        val proof = ByteArray(32).also { input.readFully(it) }
        val text = input.readUTF()
        if (!MessageDigest.isEqual(proof, mac(key, "helper".toByteArray(), theirs, mine, head, text.toByteArray())))
            throw SecurityException("背景小程式的回應無法驗證")
        text
    }

    fun listen(port: Int = PORT) = ServerSocket().apply {
        reuseAddress = true
        bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 8)
    }

    fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    fun unhex(s: String): ByteArray {
        require(s.length == 64 && s.all { it in "0123456789abcdef" }) { "bad key" }
        return s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }
}
