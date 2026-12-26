package com.buds2pocket

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** 移植自 reference-python/tests/test_all.py；期望值取自 OpenCine 的測試與真機擷取。 */
class DumlTest {
    @Test
    fun crcAndFramesMatchUpstream() {
        assertEquals(0x92, Duml.crc8(hex("551104")))
        assertEquals(0xC2, Duml.crc8(hex("553304")))
        assertEquals("55110492020100a040020c01010001b63b", Frame(1, 2, 0x0C, hex("01010001"), seq = 0xA000).encode().toHex())
        val pin = Duml.setPairingPin().encode()
        assertEquals(51, pin.size)
        assertEquals("553304c202079280400745", pin.copyOf(11).toHex())
        assertEquals("a0b4", pin.copyOfRange(49, 51).toHex())
    }

    @Test
    fun transportMatchesUpstream() {
        assertEquals("25807c3a90b805ce", Duml.transport(5, ByteArray(29), 0x3A7C, 0xB890).copyOf(8).toHex())
        assertEquals("88b890b80000000006010000", Duml.routing(0xB890, 6).toHex())
        val hs = Duml.transport(0, Duml.handshakePayload(0xB887), 0x1234, 0)
        assertEquals(48, hs.size)
        assertEquals("308034120000009687b864006400", hs.copyOf(14).toHex())
        assertEquals(
            "64006400c005140000640000019001c005140000640014006400c00514000064000101040102",
            hs.copyOfRange(10, 48).toHex(),
        )
        assertEquals("3412341200000000" + "7856785600000000".repeat(2) + "0000", Duml.ackPayload(0x1234, 0x5678, 0x5678).toHex())
    }

    @Test
    fun gimbalTargetMatchesUpstream() {
        val f = Duml.gimbalTarget(25.3, -151.0, 5.0)
        assertArrayEquals(intArrayOf(253, 0, 0, 0, 26, 250, 5, 50), IntArray(8) { f.payload.u8(it) })
        assertEquals(0, f.flags)
    }

    @Test
    fun gimbalTargetRejectsOverflowInsteadOfWrapping() {
        assertThrows(IllegalArgumentException::class.java) { Duml.gimbalTarget(3277.0, 0.0) }
        assertThrows(IllegalArgumentException::class.java) { Duml.gimbalTarget(Double.NaN, 0.0) }
        assertThrows(IllegalArgumentException::class.java) { Duml.gimbalTarget(0.0, 0.0, 26.0) }
    }

    @Test
    fun scanIgnoresCorruption() {
        val raw = Duml.gimbalStop().encode()
        assertEquals(2, Duml.scanFrames("Ujunk".toByteArray() + raw + raw).size)
        assertEquals(0, Duml.scanFrames(raw.copyOf(raw.size - 1) + 0).size)
        assertEquals(0, Duml.scanFrames(ByteArray(3)).size)
    }

    @Test
    fun scanRestoresEveryField() {
        val f = Duml.scanFrames(Frame(0x28, 0x04, 0x99, hex("55aa"), 0xC0, 0xFEDC, 0x04).encode()).single()
        assertEquals(listOf(0x28, 0x04, 0x99, 0xC0, 0xFEDC, 0x04), listOf(f.receiver, f.cmdSet, f.cmdId, f.flags, f.seq, f.sender))
        assertEquals("55aa", f.payload.toHex())
    }

    // OpenCine Fixtures/dji-attitude-pocket3-49.tsv（真機）
    private val level = "17F900006EF9800083F800013FCF1A006B040000070005001D72C63C45D7C93D6FAD7EBFF9611D3B000000000000000000"
    private val up = "B70600006EF9800081F80001F3CA1A006B0400009CFF04006FB1903DD563C9BD301C7E3FFE76E53B000000000000000000"

    @Test
    fun capturedAttitude() {
        val a = Pose.parse(hex(level))!!
        val b = Pose.parse(hex(up))!!
        for ((p, want) in listOf(a to listOf(-176.9, 191.8, -0.7), b to listOf(171.9, 191.8, 10.0))) {
            assertEquals(want[0], p.native, 1e-9)
            assertEquals(want[1], p.yaw, 1e-9)
            assertEquals(want[2], p.pitch, 1e-9)
        }
        // 上游同一筆資料：抬頭 10.7° 必須送 -187.6°，不能折回另一側
        assertEquals(-1876, Gimbal.targetFrame(a, b, a.yaw, a.pitch + 10.7)!!.payload.s16(4))
        assertNull(Pose.parse(ByteArray(48)))
    }

    /** 第 4 步真機量到的姿態：手把傾斜約 35°。 */
    @Test
    fun tiltedHandleNarrowsRange() {
        val p = Pose(-0.2, 53.7, 161.8, false, 2)
        assertEquals(18.2, p.joint, 1e-9)
        assertEquals(35.5, p.handle, 1e-9)
        // 往下：地面座標允許 -44°，但關節只能到 -44°，也就是地面的 -8.5°
        val down = Gimbal.targetFrame(p, p, 0.0, -44.0)!!.payload.s16(4) / 10.0
        assertEquals(-44.0, Gimbal.wrap(180 - down), 0.1)
        // 關節超出範圍時，即使地面角度看起來正常也不能動
        assertNull(Gimbal.targetFrame(pose(), Pose(0.0, 0.0, 180.0 + 50, false, 2), 0.0, 0.0))
    }

    @Test
    fun handleMovementBlocksTargets() {
        fun leaned(d: Double) = Pose(0.0, 0.0, Gimbal.wrap(180 + d), false, 2)
        assertEquals(false, Gimbal.targetFrame(pose(), leaned(4.0), 1.0, 0.0) == null)
        assertNull(Gimbal.targetFrame(pose(), leaned(6.0), 1.0, 0.0))
        assertNull(Gimbal.targetFrame(pose(), leaned(-6.0), 1.0, 0.0))
    }

    @Test
    fun targetLimits() {
        assertEquals(1100, Gimbal.targetFrame(pose(), pose(), 0.0, 90.0)!!.payload.s16(4)) // 被夾到 70°
        assertEquals(-480, Gimbal.targetFrame(pose(), pose(), -90.0, 0.0)!!.payload.s16(0))
        assertNull(Gimbal.targetFrame(pose(), pose(), 200.0, 0.0)) // 不允許一次跨半圈
        assertNull(Gimbal.targetFrame(pose(), pose(), Double.NaN, 0.0))
    }
}
