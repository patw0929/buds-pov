package com.buds2pocket

import java.nio.ByteBuffer
import java.nio.ByteOrder

// DJI DUML 封包與 UDP 傳輸層（純位元組運算，不碰 socket）。
// 移植自 reference-python/buds2pocket/duml.py，
// 原始來源 OpenCine / OpenPocketCine，Copyright 2026 Erik Sutton and OpenPocketCine contributors，Apache-2.0。
// 已改寫為 Kotlin；完整聲明見 reference-python/NOTICE。

fun hex(s: String): ByteArray = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it.toInt() and 0xFF) }

internal fun ByteArray.u8(i: Int) = this[i].toInt() and 0xFF
internal fun ByteArray.u16(i: Int) = u8(i) or (u8(i + 1) shl 8)
internal fun ByteArray.s16(i: Int) = u16(i).toShort().toInt()

private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
private fun le(size: Int, fill: ByteBuffer.() -> Unit): ByteArray =
    ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply(fill).array()

/** 一個 DUML 封包。 */
class Frame(
    val receiver: Int,
    val cmdSet: Int,
    val cmdId: Int,
    val payload: ByteArray = ByteArray(0),
    val flags: Int = Duml.REQUEST,
    val seq: Int = 0,
    val sender: Int = Duml.APP,
) {
    fun isCommand(set: Int, id: Int) = cmdSet == set && cmdId == id

    fun encode(seq: Int = this.seq): ByteArray {
        val total = 13 + payload.size
        require(total <= 0x3FF) { "DUML 封包太長：$total" }
        val head = bytes(0x55, total and 0xFF, (1 shl 2) or (total shr 8))
        val body = le(total - 2) {
            put(head)
            put(Duml.crc8(head).toByte())
            put(sender.toByte())
            put(receiver.toByte())
            putShort(seq.toShort())
            put(flags.toByte())
            put(cmdSet.toByte())
            put(cmdId.toByte())
            put(payload)
        }
        return body + le(2) { putShort(Duml.crc16(body).toShort()) }
    }
}

object Duml {
    const val APP = 0x02
    const val RX_GIMBAL = 0x04
    const val RX_WIFI = 0x07

    const val REQUEST = 0x40
    const val RESPONSE = 0xC0
    const val ACK80 = 0x80
    const val NOTIFY = 0x00

    const val PKT_HANDSHAKE = 0
    const val PKT_TELEMETRY = 1
    const val PKT_VIDEO = 2
    const val PKT_ACKED = 3
    const val PKT_ACK = 4
    const val PKT_COMMAND = 5

    /** OpenPocketCine 使用的 App 識別碼。 */
    const val IDENTIFIER = "284ae5b8d76b3375a04a6417ad71bea3"

    private fun crc(data: ByteArray, init: Int, poly: Int): Int {
        var c = init
        for (b in data) {
            c = c xor (b.toInt() and 0xFF)
            repeat(8) { c = if (c and 1 != 0) (c shr 1) xor poly else c shr 1 }
        }
        return c
    }

    fun crc8(data: ByteArray) = crc(data, 0x77, 0x8C)
    fun crc16(data: ByteArray) = crc(data, 0x3692, 0x8408)

    /** 找出 [raw] 裡所有 CRC 正確的 DUML 封包。 */
    fun scanFrames(raw: ByteArray): List<Frame> {
        val out = mutableListOf<Frame>()
        for (i in 0..raw.size - 13) {
            if (raw.u8(i) != 0x55 || raw.u8(i + 2) shr 2 != 1) continue
            val total = raw.u8(i + 1) or ((raw.u8(i + 2) and 3) shl 8)
            val end = i + total
            if (total < 13 || end > raw.size) continue
            if (crc8(raw.copyOfRange(i, i + 3)) != raw.u8(i + 3)) continue
            if (crc16(raw.copyOfRange(i, end - 2)) != raw.u16(end - 2)) continue
            out += Frame(
                sender = raw.u8(i + 4),
                receiver = raw.u8(i + 5),
                seq = raw.u16(i + 6),
                flags = raw.u8(i + 8),
                cmdSet = raw.u8(i + 9),
                cmdId = raw.u8(i + 10),
                payload = raw.copyOfRange(i + 11, end - 2),
            )
        }
        return out
    }

    // ---- 傳輸層 ----

    fun transport(type: Int, payload: ByteArray, session: Int, seq: Int): ByteArray {
        val head = le(7) {
            putShort((0x8000 or ((8 + payload.size) and 0x3FFF)).toShort())
            putShort(session.toShort())
            putShort(seq.toShort())
            put(type.toByte())
        }
        val check = head.fold(0) { x, b -> x xor (b.toInt() and 0xFF) }
        return head + check.toByte() + payload
    }

    fun routing(seq: Int, counter: Int): ByteArray = le(12) {
        putShort((seq - 8).toShort())
        putShort(seq.toShort())
        putInt(0)
        put(counter.toByte())
        put(1)
        putShort(0)
    }

    fun handshakePayload(baseSeq: Int): ByteArray = le(2) { putShort(baseSeq.toShort()) } +
        hex("64006400c005140000640000019001c005140000640014006400c00514000064000101040102")

    fun ackPayload(video: Int, acked: Int, extra: Int): ByteArray = le(26) {
        for (v in intArrayOf(video, acked, extra)) {
            putShort(v.toShort())
            putShort(v.toShort())
            putInt(0)
        }
    }

    // ---- 指令 ----

    fun packString(s: String): ByteArray {
        val b = s.toByteArray()
        require(b.size <= 255) { "字串太長" }
        return byteArrayOf(b.size.toByte()) + b
    }

    fun unpackStatusString(p: ByteArray): String =
        if (p.size >= 2) String(p, 2, minOf(p.u8(1), p.size - 2)) else ""

    fun setPairingPin(pin: String = "osmo") =
        Frame(RX_WIFI, 0x07, 0x45, packString(IDENTIFIER) + packString(pin), seq = 0x8092)

    fun appDeviceInfo(): Frame {
        val b = ByteArray(62)
        "APP".toByteArray().copyInto(b, 1)
        b[41] = 0x02
        b[50] = 0x02
        b[51] = 0x08
        return Frame(2 shl 5 or 8, 0x00, 0x81, b, ACK80)
    }

    fun appPresence() = Frame(1 shl 5 or 8, 0x00, 0x88, hex("170046237c415050000000000002"))

    fun gimbalInit() = Frame(0x03, 0x03, 0xDA, hex("05ffffffff"))

    fun subscribe(key: String, subId: Int): Frame {
        val n = key.toByteArray()
        return Frame(1 shl 5 or 8, 0x00, 0x99, le(19 + n.size) {
            put(2)
            put(2)
            putShort(0)
            putInt(subId)
            put(ByteArray(3))
            putShort((n.size + 6).toShort())
            putShort(n.size.toShort())
            put(n)
            putInt(0)
        })
    }

    fun liveViewEnable() = Frame(0x08, 0x09, 0xA8, hex("00040200000000000000"))

    fun gimbalParamsGet() = Frame(RX_GIMBAL, 0x04, 0x50, bytes(1, 4, 5))
    fun gimbalSetTiltLock(v: Int) = Frame(RX_GIMBAL, 0x04, 0x50, bytes(0, 4, 1, v))

    /** 0 快／1 預設／2 慢 */
    fun gimbalSetSpeed(v: Int) = Frame(RX_GIMBAL, 0x04, 0x50, bytes(0, 5, 1, v))
    fun gimbalRecenter() = Frame(RX_GIMBAL, 0x04, 0x4C, bytes(0xFE, 0x08))

    /** 絕對角度指令 0x04/0x14 mode 5；角度單位 0.1°，時間單位 0.1 秒。 */
    fun gimbalTarget(yawDeg: Double, nativePitchDeg: Double, duration: Double = 0.1): Frame {
        val ds = Math.rint(duration * 10).toInt()
        require(ds in 1..255) { "duration 必須在 0.1 到 25.5 秒之間" }
        return Frame(RX_GIMBAL, 0x04, 0x14, le(8) {
            putShort(tenths(yawDeg))
            putShort(0)
            putShort(tenths(nativePitchDeg))
            put(5)
            put(ds.toByte())
        }, NOTIFY)
    }

    fun gimbalStop() = Frame(RX_GIMBAL, 0x04, 0x14, bytes(0, 0, 0, 0, 0, 0, 4, 1), NOTIFY)

    /** Math.rint 和 Python 的 round 一樣取最近偶數；超出 int16 時報錯，不能默默溢位成別的角度。 */
    private fun tenths(deg: Double): Short {
        val v = Math.rint(deg * 10)
        require(v >= Short.MIN_VALUE && v <= Short.MAX_VALUE) { "角度超出範圍：$deg" }
        return v.toInt().toShort()
    }
}
