package com.headpov

import java.io.Closeable
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import kotlin.concurrent.thread
import kotlin.random.Random

// Pocket 4 的 Wi-Fi 控制連線：TCP 7001 啟動、UDP 9004 控制。
// 移植自 reference-python/buds2pocket/camera.py（來源與授權同 Duml.kt）。

/** [issue] 決定畫面顯示什麼，[detail] 是要顯示的裝置名稱；訊息只給記錄用，不可放裝置名稱。 */
class CameraException(
    message: String,
    val issue: CameraIssue = CameraIssue.OTHER,
    val detail: String = "",
    cause: Throwable? = null,
) : IOException(message, cause)

/** 單調時間（秒）。頭部、姿態與跟隨迴圈要用同一個時鐘。 */
fun monotonic() = System.nanoTime() / 1e9

/** 讓 socket 走相機的 Wi-Fi，而不是行動網路或家裡的 Wi-Fi。必須在 connect 之前呼叫。 */
interface SocketBinder {
    fun bind(socket: Socket)
    fun bind(socket: DatagramSocket)

    object None : SocketBinder {
        override fun bind(socket: Socket) = Unit
        override fun bind(socket: DatagramSocket) = Unit
    }
}

/** 所有方法都會做網路 I/O，不能在主執行緒呼叫；[pose]、[freshPose] 與 [rxAge] 例外。 */
class CameraLink(
    private val host: String = HOST,
    private val udpPort: Int = 9004,
    private val tcpPort: Int = 7001,
    private val binder: SocketBinder = SocketBinder.None,
    private val log: (String) -> Unit = {},
) : Closeable {
    /** 每筆姿態的原始內容，供記錄使用；在接收執行緒呼叫。 */
    @Volatile var onRawPose: ((ByteArray) -> Unit)? = null
    @Volatile var pose: Pose? = null
        private set
    @Volatile var poseAt = Double.NEGATIVE_INFINITY
        private set
    @Volatile var poseCount = 0
        private set
    @Volatile private var rxAt = Double.NEGATIVE_INFINITY
    @Volatile var tiltLock: Int? = null
        private set
    @Volatile var speed: Int? = null
        private set
    val rxAge get() = monotonic() - rxAt

    private val lock = Any()
    @Volatile private var closed = false
    private var tcp: Socket? = null
    private var udp: DatagramSocket? = null
    private var threads = listOf<Thread>()
    private var saved: Pair<Int, Int>? = null

    // 以下都由 lock 保護
    private var session = 0
    private var base = 0
    private var seq = 0
    private var dumlSeq = 0
    private var counter = 0
    private var handshakeAcked = false
    private var window: Int? = null
    private var video: Int? = null
    private var telemetryVideo = 0
    private var acked: Int? = null
    private var extra: Int? = null

    private val ready get() = synchronized(lock) { handshakeAcked && window != null }

    // ---- 連線 ----

    fun open(timeout: Double = 20.0) {
        try {
            poke()
            handshake(monotonic() + timeout)
        } catch (e: Exception) {
            close()
            throw e
        }
        // 指令序號必須從相機給的視窗開始，否則寫入會被默默丟掉
        synchronized(lock) { seq = window!! }
        ack()
        for (f in listOf(Duml.appDeviceInfo(), Duml.appPresence(), Duml.gimbalInit())) {
            send(f)
            ack()
        }
        send(Duml.subscribe("cam_status", 0x69DF)) // 姿態是相機主動推送的，不用訂閱
        val socket = udp
        threads = threads + thread(isDaemon = true, name = "camera-pump") {
            var n = 0
            while (udp === socket && !closed) {
                Thread.sleep(25)
                ack()
                if (++n % 40 == 0) send(Duml.appPresence())
            }
        }
    }

    private fun checkOpen() {
        if (closed) throw CameraException("已中斷連線")
    }

    private fun poke() {
        var error: IOException? = null
        repeat(4) {
            checkOpen()
            val s = Socket()
            try {
                binder.bind(s)
                s.connect(InetSocketAddress(host, tcpPort), 2000)
                s.getOutputStream().write(Duml.setPairingPin().encode())
                Thread.sleep(400)
                synchronized(lock) { tcp = s } // 整段連線期間都要保持開啟
                thread(isDaemon = true, name = "camera-tcp") {
                    try {
                        val buffer = ByteArray(65536)
                        while (s.getInputStream().read(buffer) >= 0) Unit
                    } catch (_: IOException) {
                    }
                }
                return
            } catch (e: IOException) {
                error = e
                s.close()
                Thread.sleep(350)
            }
        }
        throw CameraException("連不到相機的 TCP $tcpPort（${error?.javaClass?.simpleName}：${error?.message}）", CameraIssue.NO_ANSWER)
    }

    private fun handshake(deadline: Double) {
        while (monotonic() < deadline) {
            bindUdp()
            for (i in 0 until 20) {
                checkOpen()
                synchronized(lock) {
                    transmit(Duml.transport(Duml.PKT_HANDSHAKE, Duml.handshakePayload(base), session, seq))
                    seq = (seq + 8) and 0xFFFF
                }
                val until = minOf(monotonic() + 0.35, deadline)
                while (monotonic() < until && !ready) Thread.sleep(10)
                if (ready) return
                if (monotonic() >= deadline) break
            }
            closeUdp()
        }
        throw CameraException("相機沒有回應 UDP 握手。請關閉 VPN 和 DJI Mimo 後再試", CameraIssue.NO_ANSWER)
    }

    private fun bindUdp() {
        val s = DatagramSocket(null)
        binder.bind(s)
        s.bind(InetSocketAddress(0))
        s.soTimeout = 250
        s.connect(InetSocketAddress(host, udpPort))
        synchronized(lock) {
            session = Random.nextInt(0x1000, 0xFFFE)
            base = Random.nextInt(0x1000, 0xF000) and 0xFFF8
            seq = 0
            dumlSeq = 0xA000
            counter = 0
            handshakeAcked = false
            window = null
            video = null
            telemetryVideo = 0
            acked = null
            extra = null
            udp = s
        }
        threads = listOf(thread(isDaemon = true, name = "camera-udp") { receive(s) })
    }

    private fun closeUdp() {
        val s = synchronized(lock) { udp.also { udp = null } }
        s?.close()
        for (t in threads) if (t !== Thread.currentThread()) t.join(600)
        threads = emptyList()
    }

    /** 只關閉連線，不送任何雲台指令。 */
    override fun close() {
        closed = true
        closeUdp()
        synchronized(lock) { tcp.also { tcp = null } }?.close()
    }

    // ---- 傳送 ----

    fun send(frame: Frame): Boolean = synchronized(lock) {
        if (udp == null) return false
        counter = (counter + 1) and 0xFF
        val body = Duml.routing(seq, counter) + frame.encode(dumlSeq)
        if (!transmit(Duml.transport(Duml.PKT_COMMAND, body, session, seq))) return false
        dumlSeq = (dumlSeq + 1) and 0xFFFF
        seq = (seq + 8) and 0xFFFF
        true
    }

    private fun ack() {
        synchronized(lock) {
            transmit(
                Duml.transport(
                    Duml.PKT_ACK, Duml.ackPayload(video ?: telemetryVideo, acked ?: base, extra ?: base), session, 0
                )
            )
        }
    }

    private fun transmit(packet: ByteArray): Boolean {
        val s = udp ?: return false
        return try {
            s.send(DatagramPacket(packet, packet.size))
            true
        } catch (_: IOException) {
            false
        }
    }

    // ---- 接收 ----

    private fun receive(s: DatagramSocket) {
        val packet = DatagramPacket(ByteArray(65536), 65536)
        while (!s.isClosed) {
            try {
                packet.length = packet.data.size
                s.receive(packet)
            } catch (_: SocketTimeoutException) {
                continue
            } catch (_: IOException) {
                // 握手期間可能收到 ICMP 拒絕，要能繼續等
                if (!s.isClosed) Thread.sleep(50)
                continue
            }
            ingest(packet.data.copyOf(packet.length))
        }
    }

    private fun forward(next: Int) {
        val current = acked
        if (current == null || (next - current and 0xFFFF) in 1..0x7FFF) acked = next
    }

    private fun ingest(d: ByteArray) {
        if (d.size < 8) return
        val now = monotonic()
        rxAt = now
        synchronized(lock) {
            when (d.u8(6)) {
                Duml.PKT_HANDSHAKE -> handshakeAcked = true
                Duml.PKT_TELEMETRY -> if (d.size == 34) {
                    if (window == null) window = (d.u16(8) + 8) and 0xFFFF
                    telemetryVideo = d.u16(10)
                    forward(d.u16(18))
                    extra = d.u16(26)
                }
                Duml.PKT_VIDEO -> {
                    video = d.u16(4)
                    return
                }
                Duml.PKT_ACKED -> forward(d.u16(4))
            }
        }
        for (f in Duml.scanFrames(d)) {
            if (f.isCommand(0x04, 0x05)) {
                Pose.parse(f.payload)?.let {
                    pose = it
                    poseAt = now
                    poseCount++
                }
                onRawPose?.invoke(f.payload)
            } else if (f.isCommand(0x04, 0x50) && (f.flags == Duml.RESPONSE || f.flags == Duml.ACK80)) {
                val p = f.payload
                if (p.size >= 8 && p.u8(0) == 0 && p.u8(2) == 4 && p.u8(5) == 5) {
                    tiltLock = p.u8(4)
                    speed = p.u8(7)
                }
            }
        }
    }

    // ---- 雲台 ----

    fun freshPose(maxAge: Double = FollowLoop.POSE_MAX_AGE): Pose? = pose.takeIf { monotonic() - poseAt <= maxAge }

    fun waitPose(timeout: Double = 3.0): Pose {
        for (attempt in 0..1) {
            val end = monotonic() + timeout
            while (monotonic() < end) {
                checkOpen()
                freshPose()?.let { return it }
                Thread.sleep(20)
            }
            if (attempt == 0) {
                log("還沒收到雲台姿態，啟動即時預覽後再等一次")
                send(Duml.liveViewEnable())
            }
        }
        throw CameraException("已連線，但收不到雲台姿態", CameraIssue.NO_POSE)
    }

    /** 向相機讀取（俯仰鎖定, 速度）；讀不到回傳 null。 */
    private fun readSettings(tries: Int): Pair<Int, Int>? {
        repeat(tries) {
            speed = null
            send(Duml.gimbalParamsGet())
            val end = monotonic() + 0.3
            while (monotonic() < end) {
                val s = speed
                if (s != null) return tiltLock!! to s
                Thread.sleep(10)
            }
        }
        return null
    }

    /**
     * 記住使用者的雲台設定，再切到快速、解除俯仰鎖定。只在要控制雲台時呼叫。
     * 和 Python 版不同：讀不到原設定時就不改，因為之後無法還原。
     */
    fun prepare(): Boolean {
        if (saved == null) saved = readSettings(5)
        val before = saved
        if (before == null) {
            log("讀不到原本的雲台設定，所以不更改設定")
            return false
        }
        log("原本的雲台設定：俯仰鎖定 ${before.first}、速度 ${before.second}")
        send(Duml.gimbalSetTiltLock(0))
        send(Duml.gimbalSetSpeed(0))
        return true
    }

    /** 還原使用者設定，並讀回確認。 */
    fun restore(): Boolean {
        val want = saved ?: return true
        repeat(3) {
            send(Duml.gimbalSetTiltLock(want.first))
            send(Duml.gimbalSetSpeed(want.second))
            Thread.sleep(50)
            if (readSettings(1) == want) {
                saved = null
                log("已還原雲台設定")
                return true
            }
        }
        log("無法確認雲台設定已還原（原本：俯仰鎖定 ${want.first}、速度 ${want.second}）")
        return false
    }

    /** 控制過雲台後要用這個結束：先停止，再還原使用者設定。 */
    fun shutdown() {
        send(Duml.gimbalStop())
        restore()
        Thread.sleep(150)
        close()
    }

    companion object {
        const val HOST = "192.168.2.1"
    }
}
