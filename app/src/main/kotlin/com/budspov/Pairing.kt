package com.budspov

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

// 藍牙配對對話。移植自 reference-python/buds2pocket/ble.py（來源與授權同 Duml.kt）。
// 只處理封包，不碰 Android 藍牙，所以可以在電腦上測試。

class CameraWifi(val ssid: String, val password: String) {
    override fun toString() = "CameraWifi(已隱藏)" // 避免不小心寫進記錄
}

/** 把可能被切成好幾段的通知組回完整封包。 */
class DumlStream {
    private var buf = ByteArray(0)

    fun feed(data: ByteArray): List<Frame> {
        val out = mutableListOf<Frame>()
        var b = buf + data
        while (true) {
            val i = b.indexOf(0x55)
            if (i < 0) {
                b = ByteArray(0)
                break
            }
            b = b.copyOfRange(i, b.size)
            if (b.size < 4) break
            val total = b.u8(1) or ((b.u8(2) and 3) shl 8)
            if (b.u8(2) shr 2 != 1 || total < 13 || Duml.crc8(b.copyOf(3)) != b.u8(3)) {
                b = b.copyOfRange(1, b.size)
                continue
            }
            if (b.size < total) break
            out += Duml.scanFrames(b.copyOf(total)).take(1)
            b = b.copyOfRange(total, b.size)
        }
        buf = b
        return out
    }
}

/** [write] 送出一個封包並負責間隔；[checkAlive] 在斷線或取消時丟出例外。 */
class Pairing(private val write: (ByteArray) -> Unit, private val checkAlive: () -> Unit) {
    private val inbox = LinkedBlockingQueue<Frame>()

    fun received(f: Frame) {
        inbox.put(f)
    }

    private fun send(f: Frame) = write(f.encode())

    private fun wait(timeout: Double, vararg ids: Pair<Int, Int>): Frame? {
        val end = monotonic() + timeout
        while (monotonic() < end) {
            checkAlive()
            val f = inbox.poll(100, TimeUnit.MILLISECONDS) ?: continue
            // 相機要求確認配對結果，要回覆
            if (f.isCommand(7, 0x46) && f.flags and 0x40 != 0 && f.flags and 0x80 == 0) {
                send(Frame(Duml.RX_WIFI, 7, 0x46, ByteArray(1), Duml.RESPONSE, f.seq))
            }
            if (ids.any { f.isCommand(it.first, it.second) }) return f
        }
        return null
    }

    /** 配對並取得相機 Wi-Fi。[askApproval] 在需要使用者看相機螢幕時呼叫。 */
    fun run(askApproval: () -> Unit, approvalTimeout: Double = 90.0): CameraWifi {
        send(Frame(RX_SESSION, 0, 0x2B, byteArrayOf(4, 0), seq = 0x802B))
        send(Duml.setPairingPin())
        askApproval()
        val f = wait(approvalTimeout, 7 to 0x45, 7 to 0x46) ?: throw CameraException("相機沒有回應配對", CameraIssue.NOT_APPROVED)
        if (f.isCommand(7, 0x45) && f.payload.size >= 2) {
            when (f.payload.u8(1)) {
                6 -> throw CameraException("相機暫時拒絕配對，請等幾秒再試", CameraIssue.BUSY)
                2 -> wait(approvalTimeout, 7 to 0x46) ?: throw CameraException("相機上沒有按同意", CameraIssue.NOT_APPROVED)
            }
        }
        send(Frame(RX_1C, 0x53, 0x10, ByteArray(4), seq = 0x8053))
        wait(2.0, 0x53 to 0x10)
        Thread.sleep(600)
        return CameraWifi(wifiString(0x07), wifiString(0x0E))
    }

    private fun wifiString(cmd: Int): String {
        repeat(8) { // 熱點還沒起來時會回空字串
            send(Frame(Duml.RX_WIFI, 7, cmd, seq = 0x8000 or cmd))
            val f = wait(3.0, 7 to cmd)
            if (f != null && f.payload.isNotEmpty() && f.payload.u8(0) == 0) {
                val s = Duml.unpackStatusString(f.payload)
                if (s.isNotEmpty()) return s
            }
            Thread.sleep(500)
        }
        throw CameraException("相機沒有給 Wi-Fi 資訊。請關閉 DJI Mimo，相機重新開機後再試", CameraIssue.NO_WIFI_INFO)
    }

    /** 每 0.9 秒送一次，相機才會維持 Wi-Fi。 */
    fun keepAlive() = send(Frame(RX_SESSION, 0, 0x2B, byteArrayOf(1, 1), seq = 0x802B))

    companion object {
        const val RX_SESSION = 0xF0
        const val RX_1C = 0x1C
    }
}
