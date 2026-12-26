package com.buds2pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class PairingTest {
    /** 依 ble.py 的流程回應的假相機，不是真機錄音。[code] 是配對回應：1 已配對、2 等同意、6 拒絕。 */
    private class Camera(val code: Int, var emptyReplies: Int = 0) {
        val got = mutableListOf<Frame>()
        val pairing: Pairing = Pairing(::write) {}
        private val stream = DumlStream()

        // 相機的回應每 20 位元組切一段，像真的藍牙通知
        private fun reply(cmd: Int, payload: ByteArray, flags: Int = Duml.RESPONSE) =
            Frame(2, 7, cmd, payload, flags, 0x1234, 7).encode().toList().chunked(20)
                .flatMap { stream.feed(it.toByteArray()) }.forEach(pairing::received)

        private fun string(s: String) = byteArrayOf(0) + Duml.packString(s)

        fun write(data: ByteArray) {
            val f = Duml.scanFrames(data).single()
            got += f
            when {
                f.isCommand(7, 0x45) -> {
                    reply(0x45, byteArrayOf(0, code.toByte()))
                    if (code == 2) reply(0x46, byteArrayOf(1), Duml.REQUEST)
                }
                f.isCommand(7, 0x07) -> if (emptyReplies-- > 0) reply(0x07, byteArrayOf(0, 0)) else reply(0x07, string("OsmoPocket4-TEST"))
                f.isCommand(7, 0x0E) -> reply(0x0E, string("test-only-123"))
            }
        }
    }

    @Test
    fun pairsAfterApprovalAndReadsWifi() {
        val c = Camera(code = 2, emptyReplies = 1)
        val w = c.pairing.run({}, 3.0)
        assertEquals("OsmoPocket4-TEST" to "test-only-123", w.ssid to w.password)
        assertTrue("要回覆相機的配對確認", c.got.any { it.isCommand(7, 0x46) && it.flags == Duml.RESPONSE && it.seq == 0x1234 })
        assertFalse("test-only-123" in w.toString())
    }

    @Test
    fun refusalIsReported() {
        assertThrows(IOException::class.java) { Camera(code = 6).pairing.run({}, 1.0) }
    }

    @Test
    fun streamSurvivesJunkAndSplits() {
        val s = DumlStream()
        val raw = byteArrayOf(0x55, 1, 2, 0x55) + Duml.gimbalStop().encode() + Duml.setPairingPin().encode()
        assertEquals(listOf(0x14, 0x45), raw.flatMap { s.feed(byteArrayOf(it)) }.map { it.cmdId })
    }
}
