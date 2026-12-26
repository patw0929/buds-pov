package com.buds2pocket

import android.content.Context
import java.io.Closeable
import kotlin.concurrent.thread

/** 藍牙配對 → 加入 Wi-Fi → 控制連線。只有使用者按下按鈕時才會送轉動指令。 */
class CameraSession(context: Context) : Closeable {
    enum class State { CONNECTING, CONNECTED, ENDED }

    @Volatile var state = State.CONNECTING
        private set
    @Volatile var message = "準備連線…"
        private set
    @Volatile var link: CameraLink? = null
        private set
    @Volatile private var closed = false
    private var wasConnected = false // 只在連線執行緒使用

    enum class Job { NONE, MOVE, FOLLOW, RECENTER }

    /** 雲台動作的狀態文字；空字串代表還沒動過。 */
    @Volatile var jobMessage = ""
        private set
    @Volatile var job = Job.NONE
        private set

    /** 已記住正前方，頭部動作正在控制雲台。 */
    @Volatile var armed = false

    /** 手把角度不對而暫停跟隨；拿回來會自動繼續。 */
    @Volatile var waitingForHandle = false
        private set
    @Volatile private var stopJob = false
    private var task: ((FollowRun, CameraLink) -> String)? = null
    private var next: Pair<Job, (FollowRun, CameraLink) -> String>? = null
    private val lock = Any()

    private val ble = BleLink(context.applicationContext, ::status)
    private val wifi = CameraWifiJoiner(context.applicationContext)

    init {
        thread(isDaemon = true, name = "camera-session") {
            try {
                run()
            } catch (e: Exception) {
                Trace.w("camera session ended: ${e.javaClass.simpleName}: ${e.message}")
                if (!closed) {
                    if (wasConnected) Trace.trigger(Incidents.Reason.CAMERA_LOST, "${e.javaClass.simpleName}: ${e.message}")
                    val vpn = if (link != null && wifi.vpnActive) "\n手機的 VPN 開著，請先關掉再試" else ""
                    message = (e.message ?: e.javaClass.simpleName) + vpn
                }
            } finally {
                state = State.ENDED
                release()
            }
        }
    }

    private fun status(s: String) {
        if (closed) return
        message = s
        Trace.i("camera: $s")
    }

    private fun run() {
        val credentials = ble.open()
        status("請在系統視窗按「連線」，加入相機的 Wi-Fi")
        wifi.join(credentials)
        var failures = 0
        while (!closed) {
            status(if (failures == 0) "已加入 Wi-Fi，正在連接相機…" else "連線中斷，重新連接…")
            state = State.CONNECTING
            var bleReported = false
            val l = CameraLink(binder = wifi, log = ::status)
            link = l
            l.onRawPose = { p -> Trace.raw("buds2pose", p.joinToString("") { "%02x".format(it) }) }
            try {
                l.open()
                l.waitPose()
                state = State.CONNECTED
                wasConnected = true
                status("相機已連線")
                val since = monotonic()
                while (!closed && l.rxAge < LOST_AFTER) {
                    if (monotonic() - since > 10) failures = 0
                    if (!ble.isConnected && !bleReported) {
                        bleReported = true
                        Trace.w("ble lost while the control link is up")
                    }
                    if (job != Job.NONE) runJob(l)
                    Thread.sleep(100)
                }
            } catch (e: Exception) {
                if (closed || failures >= 2) throw e
                Trace.w("camera link failed: ${e.message}")
            } finally {
                l.close()
            }
            if (closed) return
            if (wasConnected) Trace.trigger(Incidents.Reason.CAMERA_LOST, "link lost failures=$failures")
            failures++
            if (failures > 3) throw CameraException("相機一直斷線，請重新連接")
            state = State.CONNECTING
            wifi.awaitNetwork(8.0)
        }
    }

    // ---- 雲台動作：只由使用者按下按鈕啟動，在連線的執行緒上執行 ----

    fun startMove() = start(Job.MOVE) { _, l -> GimbalMove(l, ::cancelled, ::jobStatus, ::log).run() }

    fun startFollow(axes: Axes, head: () -> HeadInput?) = start(Job.FOLLOW) { r, _ ->
        r.follow(axes, FollowSettings(maxSpeed = FOLLOW_SPEED), head, { waitingForHandle = it }) { armed = it }
    }

    /** 正在跟隨時會先停止，再回中。 */
    fun recenter() = start(Job.RECENTER) { r, _ -> r.recenter() }

    fun stopJob() = synchronized(lock) {
        next = null
        stopJob = true
    }

    private fun start(kind: Job, action: (FollowRun, CameraLink) -> String) = synchronized(lock) {
        if (closed || state != State.CONNECTED) return@synchronized
        if (job != Job.NONE) {
            if (kind == Job.RECENTER && job != Job.RECENTER) {
                next = kind to action
                stopJob = true
            }
            return@synchronized
        }
        begin(kind, action)
    }

    private fun begin(kind: Job, action: (FollowRun, CameraLink) -> String) {
        stopJob = false
        jobMessage = "準備中…"
        task = action
        job = kind
    }

    private fun cancelled() = closed || stopJob
    private fun jobStatus(s: String) {
        jobMessage = s
    }

    private fun log(s: String) {
        Trace.i("move: $s")
    }

    private fun runJob(l: CameraLink) {
        log("start $job")
        try {
            jobMessage = task!!(FollowRun(l, ::cancelled, ::jobStatus, ::log), l)
            log("result: $jobMessage")
            // 使用者自己停止時只有「已停止」，沒有原因
            if (job != Job.MOVE && ("已停止：" in jobMessage || "注意：" in jobMessage)) {
                Trace.trigger(Incidents.Reason.STOPPED, "$job ${jobMessage.replace('\n', ' ')}")
            }
        } finally {
            synchronized(lock) {
                job = Job.NONE
                task = null
                next?.takeIf { !closed }?.let { begin(it.first, it.second) }
                next = null
            }
        }
    }

    private fun release() {
        link?.close()
        wifi.close()
        ble.close()
    }

    /** 可以在主執行緒呼叫。 */
    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            message = "已中斷相機連線"
            // 雲台正在動：由連線執行緒先送停止、還原設定，再關閉
            if (job != Job.NONE) return
        }
        thread(isDaemon = true, name = "camera-close") { release() }
    }

    private companion object {
        const val LOST_AFTER = 2.0
        const val FOLLOW_SPEED = 60.0 // 度/秒；放在桌上用 60、手持用 30 都在真機確認過
    }
}
