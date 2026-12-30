package com.budspov

import android.content.Context
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** 藍牙配對 → 加入 Wi-Fi → 控制連線。只有使用者按下按鈕時才會送轉動指令。[target] 是要連的相機，null 時連附近唯一的一台。 */
class CameraSession(context: Context, target: CameraId? = null) : Closeable {
    enum class State { CONNECTING, CONNECTED, ENDED }

    @Volatile var state = State.CONNECTING
        private set
    @Volatile var stage = CameraStage.STARTING
        private set

    /** 連不上或中斷的原因；null 代表沒有問題。[detail] 是要顯示的裝置名稱，不寫進記錄。 */
    @Volatile var issue: CameraIssue? = null
        private set
    @Volatile var detail = ""
        private set
    @Volatile var vpnActive = false
        private set
    @Volatile var link: CameraLink? = null
        private set
    @Volatile private var closed = false
    private var wasConnected = false // 只在連線執行緒使用

    enum class Job { NONE, MOVE, FOLLOW, RECENTER }

    /** 跟隨途中的狀態；沒有在跟隨時沒有意義。 */
    @Volatile var runState = RunState(centering = true)
        private set

    /** 最近一次動作的結果和種類；每次都是新的物件，畫面靠這個分辨有沒有處理過。 */
    @Volatile var finished: Finished? = null
        private set

    class Finished(val job: Job, val result: RunResult)

    @Volatile var job = Job.NONE
        private set

    /** 已記住正前方，頭部動作正在控制雲台。 */
    @Volatile var armed = false

    /** 手把角度不對而暫停跟隨；拿回來會自動繼續。 */
    @Volatile var waitingForHandle = false
        private set
    /** 最近一次重新對正的結果；每次都是新的物件。 */
    @Volatile var realigned: Realigned? = null
        private set

    class Realigned(val ok: Boolean)

    private val realign = AtomicBoolean()
    @Volatile private var stopJob = false
    @Volatile private var leaving = false
    private var task: ((FollowRun, CameraLink) -> RunResult)? = null
    private var next: Pair<Job, (FollowRun, CameraLink) -> RunResult>? = null
    private val lock = Any()

    private val ble = BleLink(context.applicationContext, target, ::status)
    private val wifi = CameraWifiJoiner(context.applicationContext)

    /** 正在連的那一台；還沒找到時是 null。 */
    val found get() = ble.found

    init {
        thread(isDaemon = true, name = "camera-session") {
            try {
                run()
            } catch (e: Exception) {
                Trace.w("camera session ended: ${e.javaClass.simpleName}: ${e.message}")
                if (!closed) {
                    if (wasConnected) Trace.trigger(Incidents.Reason.CAMERA_LOST, "${e.javaClass.simpleName}: ${e.message}")
                    vpnActive = link != null && wifi.vpnActive
                    detail = (e as? CameraException)?.detail.orEmpty()
                    issue = (e as? CameraException)?.issue ?: CameraIssue.OTHER
                }
            } finally {
                state = State.ENDED
                release()
            }
        }
    }

    private fun status(s: CameraStage) {
        if (closed) return
        stage = s
        Trace.i("camera: ${s.log}")
    }

    private fun run() {
        val credentials = ble.open()
        status(CameraStage.JOIN_WIFI)
        wifi.join(credentials)
        var failures = 0
        while (!closed) {
            status(if (failures == 0) CameraStage.LINKING else CameraStage.RELINKING)
            state = State.CONNECTING
            var bleReported = false
            val l = CameraLink(binder = wifi, log = { Trace.i("camera: $it") })
            link = l
            l.onRawPose = { p -> Trace.raw("buds2pose", p.joinToString("") { "%02x".format(it) }) }
            try {
                l.open()
                l.waitPose()
                state = State.CONNECTED
                wasConnected = true
                status(CameraStage.CONNECTED)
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
            if (failures > 3) throw CameraException("相機一直斷線，請重新連接", CameraIssue.UNSTABLE)
            state = State.CONNECTING
            wifi.awaitNetwork(8.0)
        }
    }

    // ---- 雲台動作：只由使用者按下按鈕啟動，在連線的執行緒上執行 ----

    fun startMove() = start(Job.MOVE) { _, l -> GimbalMove(l, ::cancelled, ::jobStatus, ::log).run() }

    fun startFollow(axes: Axes, settings: FollowSettings, head: () -> HeadInput?) = start(Job.FOLLOW) { r, _ ->
        r.follow(axes, settings, head, { waitingForHandle = it }, { runState = it }, { realign.getAndSet(false) }, { realigned = Realigned(it) }) { armed = it }
    }

    /** 跟隨中把現在看的方向當成正前方；沒有在跟隨時不動作。 */
    fun realign() {
        if (job == Job.FOLLOW && armed) realign.set(true)
    }

    /** 正在跟隨時會先停止，再回中。 */
    fun recenter() = start(Job.RECENTER) { r, _ -> r.recenter() }

    /** [leaving] 是離開 App 而不是使用者按停止。 */
    fun stopJob(leaving: Boolean = false) = synchronized(lock) {
        next = null
        if (leaving) this.leaving = true
        stopJob = true
    }

    private fun start(kind: Job, action: (FollowRun, CameraLink) -> RunResult) = synchronized(lock) {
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

    private fun begin(kind: Job, action: (FollowRun, CameraLink) -> RunResult) {
        stopJob = false
        leaving = false
        realign.set(false)
        runState = RunState(centering = true)
        task = action
        job = kind
    }

    private fun cancelled() = closed || stopJob
    private fun jobStatus(@Suppress("UNUSED_PARAMETER") s: String) = Unit // 畫面看 [runState]；逐筆數值已經有記錄

    private fun log(s: String) {
        Trace.i("move: $s")
    }

    private fun runJob(l: CameraLink) {
        log("start $job")
        var result = RunResult(StopReason.CAMERA_LOST, "已停止：動作中發生錯誤")
        try {
            result = task!!(FollowRun(l, ::cancelled, ::jobStatus, ::log), l)
            if (result.stop == StopReason.USER && leaving) result = result.copy(stop = StopReason.LEFT_APP)
            log("result: ${result.stop} ${result.text}")
            if (job != Job.MOVE && result.abnormal) {
                Trace.trigger(Incidents.Reason.STOPPED, "$job ${result.stop} ${result.text.replace('\n', ' ')}")
            }
        } finally {
            synchronized(lock) {
                finished = Finished(job, result) // 要在 job 變成 NONE 之前，畫面才不會先看到「沒有結果」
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
            // 雲台正在動：由連線執行緒先送停止、還原設定，再關閉
            if (job != Job.NONE) return
        }
        thread(isDaemon = true, name = "camera-close") { release() }
    }

    private companion object {
        const val LOST_AFTER = 2.0
    }
}
