package com.buds2pocket

import java.io.Closeable
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** 移植自 reference-python/buds2pocket/sim.py 的假相機。依文件描述撰寫，不是從真機錄下來的。 */
class FakePocket(private val size: Int = 50, private val maxRate: Double = 180.0) : Closeable {
    @Volatile var yaw = 0.0
    @Volatile var pitch = 0.0
    @Volatile var speed = 1
    @Volatile var tiltLock = 1
    @Volatile var push = true
    @Volatile var mode = 2
    @Volatile var handle = 0.0 // 手把傾斜：pitch 相對地面，native 相對手把

    /** 用手傾斜手把：關節不動，鏡頭跟著歪（第 4 步真機錄音的行為）。 */
    @Synchronized fun lean(to: Double) {
        val d = to - handle
        handle = to
        pitch += d
        goal = goal.first to goal.second + d
    }
    @Volatile var answerParams = true
    @Volatile var reversed = false // 模擬方向相反的雲台
    @Volatile var rejected = 0
    @Volatile var acks = 0
    val commands = CopyOnWriteArrayList<Frame>()

    private val local = InetAddress.getByName("127.0.0.1")
    private val udp = DatagramSocket(InetSocketAddress(local, 0)).apply { soTimeout = 20 }
    private val tcp = ServerSocket(0, 5, local)
    val port get() = udp.localPort
    val tcpPort get() = tcp.localPort

    @Volatile private var stop = false
    @Volatile private var poked = false
    private var goal = 0.0 to 0.0
    private var until = 0.0
    private var peer: SocketAddress? = null
    private var session = 0
    private var next = 0x4008
    private var tx = 0x6000
    private val native get() = Gimbal.wrap(180 - (pitch - handle))
    private val clients = CopyOnWriteArrayList<Socket>()

    private val threads = listOf(
        thread(isDaemon = true) {
            while (!stop) try {
                val c = tcp.accept()
                clients += c
                val b = ByteArray(256)
                val n = c.getInputStream().read(b)
                poked = n > 0 && Duml.scanFrames(b.copyOf(n)).any { it.isCommand(7, 0x45) }
            } catch (_: IOException) {
            }
        },
        thread(isDaemon = true) { serve() },
    )

    private fun serve() {
        var last = monotonic()
        var pushed = last
        while (!stop) {
            try {
                val p = DatagramPacket(ByteArray(4096), 4096)
                udp.receive(p)
                handle(p.data.copyOf(p.length), p.socketAddress)
            } catch (_: IOException) {
            }
            val now = monotonic()
            move(now, now - last)
            last = now
            if (push && now - pushed >= 0.1) {
                pushed = now
                val b = ByteArray(size)
                fun put(i: Int, v: Double) {
                    val n = Math.rint(v * 10).toInt()
                    b[i] = n.toByte()
                    b[i + 1] = (n shr 8).toByte()
                }
                put(0, native)
                put(4, Gimbal.wrap(yaw))
                put(20, -pitch)
                b[6] = (mode shl 6).toByte()
                reply(1, Frame(2, 4, 5, b, 0, sender = 4).encode())
            }
        }
    }

    @Synchronized private fun move(now: Double, dt: Double) {
        val left = maxOf(until - now, dt, 1e-3)
        fun step(to: Double, cur: Double) = ((to - cur) * minOf(dt / left, 1.0)).coerceIn(-maxRate * dt, maxRate * dt)
        yaw += step(goal.first, yaw)
        pitch += step(goal.second, pitch)
    }

    private fun reply(kind: Int, body: ByteArray) {
        val to = peer ?: return
        tx = (tx + 8) and 0xFFFF
        val d = Duml.transport(kind, body, session, tx)
        udp.send(DatagramPacket(d, d.size, to))
    }

    private fun handle(d: ByteArray, from: SocketAddress) {
        when (d.u8(6)) {
            Duml.PKT_HANDSHAKE -> if (poked) {
                peer = from
                session = d.u16(2)
                next = 0x4008
                reply(0, byteArrayOf(1, 0, 0, 0, 0, 0, 0))
                reply(1, Duml.ackPayload(0x4000, 0x5000, 0x5800))
            }
            Duml.PKT_ACK -> acks++
            Duml.PKT_COMMAND -> {
                val seq = d.u16(4)
                if (seq != next || d.u16(8) != ((seq - 8) and 0xFFFF) || d.u16(10) != seq) {
                    rejected++ // 真機會默默丟掉序號錯誤的寫入
                    return
                }
                next = (seq + 8) and 0xFFFF
                Duml.scanFrames(d).forEach(::command)
            }
        }
    }

    @Synchronized private fun command(f: Frame) {
        commands += f
        val p = f.payload
        if (f.isCommand(4, 0x50)) {
            if (p.u8(0) == 1 && !answerParams) return
            val out = if (p.u8(0) == 1) {
                byteArrayOf(0, 1, 4, 1, tiltLock.toByte(), 5, 1, speed.toByte())
            } else {
                if (p.u8(1) == 4) tiltLock = p.u8(3) else speed = p.u8(3)
                ByteArray(2)
            }
            reply(3, Frame(2, 4, 0x50, out, Duml.ACK80, f.seq, 4).encode())
        } else if (f.isCommand(4, 0x4C)) {
            goal = 0.0 to 0.0
            until = monotonic() + 0.5
        } else if (f.isCommand(4, 0x14)) {
            if (p.u8(6) == 4) {
                goal = yaw to pitch
            } else {
                goal = (p.s16(0) / 10.0 * if (reversed) -1 else 1).coerceIn(Gimbal.PAN_MIN, Gimbal.PAN_MAX) to
                    (pitch - Gimbal.wrap(p.s16(4) / 10.0 - native)).coerceIn(Gimbal.TILT_MIN, Gimbal.TILT_MAX)
                until = monotonic() + p.u8(7) / 10.0
            }
        }
    }

    override fun close() {
        stop = true
        udp.close()
        tcp.close()
        clients.forEach { it.close() }
        threads.forEach { it.join(1000) }
    }
}
