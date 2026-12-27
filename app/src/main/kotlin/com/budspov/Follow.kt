package com.budspov

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

// 頭部 -> 雲台的跟隨邏輯（不含 I/O，時間由外部傳入，單位秒）。
// 移植自 reference-python/buds2pocket/follow.py 與 __main__.py 的 follow_loop。

/**
 * 一筆頭部姿態。
 * [speed] 是頭部轉速（rad/s），由 [HeadMotion] 算出，null 代表還算不出來；
 * [reset] 在座標不連續或重新註冊感測器時要換成新的值；
 * [drifting] 由 [DriftDetector] 判斷，null 代表資料還不夠久。
 */
data class HeadInput(val q: Quat, val speed: Double?, val reset: Int, val at: Double, val drifting: Boolean? = false)

/**
 * 由姿態變化算頭部轉速。這副耳機回報的角速度永遠是 0，不能用。
 * 只比較相鄰兩筆時雜訊太大（戴著不動也只有 61% 低於門檻），所以看 [WINDOW] 秒內的變化。
 */
class HeadMotion {
    private val window = ArrayDeque<Pair<Double, Quat>>()

    fun reset() = window.clear()

    /** 加入一筆姿態，回傳轉速（rad/s）；資料還不夠或剛中斷過時回傳 null。 */
    fun add(q: Quat, at: Double): Double? {
        if (window.isNotEmpty() && (at <= window.last().first || at - window.last().first > MAX_GAP)) window.clear()
        window.addLast(at to q)
        // 保留剛好涵蓋 WINDOW 秒的最短一段
        while (window.size > 2 && at - window[1].first >= WINDOW) window.removeFirst()
        val (t0, q0) = window.first()
        if (at - t0 < WINDOW) return null
        return q0.angleTo(q) / DEG / (at - t0)
    }

    companion object {
        const val WINDOW = 0.3
        const val MAX_GAP = 0.2
    }
}

data class FollowSettings(
    val panGain: Double = 1.0,
    val tiltGain: Double = 1.0,
    /** 度/秒；第一次實機測試用 30。 */
    val maxSpeed: Double = 120.0,
    /** One Euro：越小越平滑、延遲越高。 */
    val minCutoff: Double = 1.5,
    /** One Euro：越大，快速動作的延遲越低。 */
    val beta: Double = 0.08,
    /** 度，忽略小於這個值的抖動。 */
    val deadband: Double = 0.3,
    /** 秒；手把傾斜的平滑時間。太短時走路的晃動會越修越晃，太長時拿起來要比較久才修正好。 */
    val handleTau: Double = 0.5,
    /** 秒；手把水平轉向的平滑時間。人轉身比傾斜手把快，所以比 [handleTau] 短。 */
    val turnTau: Double = 0.2,
)

class OneEuro(private val cutoff: Double, private val beta: Double) {
    private var x: Double? = null
    private var dx = 0.0

    fun filter(v: Double, dt: Double): Double {
        val last = x
        val next = when {
            last == null -> v
            dt > 0 -> {
                dx += alpha(1.0, dt) * ((v - last) / dt - dx)
                last + alpha(cutoff + beta * abs(dx), dt) * (v - last)
            }
            else -> last
        }
        x = next
        return next
    }

    private fun alpha(fc: Double, dt: Double) = 1 / (1 + 1 / (2 * PI * fc * dt))
}

/** [frontIsStart] 為 true 時，正前方是開始時鏡頭的方向，和電腦版相同；只給比對電腦版的測試用。 */
class Follower(private val axes: Axes, private val cfg: FollowSettings, private val frontIsStart: Boolean = false) {
    /** 開始跟隨時的姿態，只用來換算俯仰指令和手把轉向，不是跟隨的正前方。 */
    private var origin: Pose? = null
    var reason = "尚未校正"
        private set
    var look = Look(0.0, 0.0)
        private set

    /** 目前送出的目標（水平, 俯仰）。 */
    var target = 0.0 to 0.0
        private set
    val armed get() = origin != null

    /** 以下三項只供畫面分類，不影響計算：解除的原因、暫停的原因、還不能開始的原因。 */
    var stopped = StopReason.USER
        private set
    var holding: HoldReason? = null
        private set
    var blocked: StartBlock? = null
        private set

    private var q0 = Quat(1.0, 0.0, 0.0, 0.0)
    private var reset = 0
    private var raw = Look(0.0, 0.0)
    private var goal = 0.0 to 0.0
    private var fx = OneEuro(cfg.minCutoff, cfg.beta)
    private var fy = OneEuro(cfg.minCutoff, cfg.beta)
    private var at = 0.0
    private var headAt = 0.0
    private var held = false

    /** 因為手把的角度而暫停：不限時間，拿回可以轉動的角度就自動繼續。 */
    var waitingForHandle = false
        private set

    /** 用來修正指令的手把傾斜（度）；[handleSmooth] 是濾掉雜訊後的量測值。 */
    var handle = 0.0
        private set
    private var handleSmooth = 0.0
    private var handleFast = 0.0 // 反應較快，只用來判斷是否在甩動
    private var handleAt = 0.0

    /** 開始跟隨後，手把（通常是整個人）往右轉了幾度；超過 ±180° 也連續。 */
    var turn = 0.0
        private set
    private var turnRaw = 0.0
    private var neck = 0.0 // 頭相對手把的水平角，也就是鏡頭要轉的角度

    fun disarm(why: String, code: StopReason = StopReason.USER) {
        origin = null
        waitingForHandle = false
        stopped = code
        holding = null
        reason = why
    }

    /**
     * 把現在看的方向對到相機的正前方（水平 0°、相對地面水平）；鏡頭不管原本朝哪裡，都從那裡限速轉過去。
     * 成功回傳 null，失敗回傳原因。
     */
    fun center(head: HeadInput?, pose: Pose?, now: Double): String? {
        if (head == null) return block(StartBlock.NO_HEAD, "沒有收到耳機資料")
        if (pose == null) return block(StartBlock.NO_POSE, "沒有收到雲台姿態")
        if (!pose.canFollow) return block(StartBlock.MODE, "雲台在「${Gimbal.modeName(pose.mode!!)}」模式，請在相機上切到「增穩」")
        if (!pose.inReach) return block(StartBlock.RANGE, "雲台超出可控範圍，請先回中")
        if (abs(pose.handle) > HANDLE_MAX) return block(StartBlock.HANDLE, "手把太斜，請扶正")
        // 和 Python 版不同：算不出轉速時也拒絕，不能當成沒有動
        if (head.speed == null || head.speed >= STILL) return block(StartBlock.MOVING, "頭還在動，請保持不動")
        if (head.drifting == null) return block(StartBlock.CHECKING, "正在確認耳機是否穩定")
        if (head.drifting) return block(StartBlock.DRIFT, "耳機的角度正在漂移，請保持不動，等它停下來")
        origin = pose
        q0 = head.q
        reset = head.reset
        raw = Look(0.0, 0.0)
        look = raw
        target = pose.yaw to pose.pitch
        goal = target
        fx = OneEuro(cfg.minCutoff, cfg.beta)
        fy = OneEuro(cfg.minCutoff, cfg.beta)
        at = now
        headAt = head.at
        handle = pose.handle
        handleSmooth = handle
        handleFast = handle
        handleAt = now
        turn = 0.0
        turnRaw = 0.0
        neck = 0.0
        held = false
        reason = ""
        blocked = null
        holding = null
        return null
    }

    /**
     * 跟隨中重新對正：現在看的方向變成正前方，鏡頭限速轉回相機的正前方。
     * 頭要穩住；條件不符就回傳 false，什麼都不改，呼叫端可以再試。
     */
    fun realign(head: HeadInput?, pose: Pose?): Boolean {
        val o = origin ?: return false
        if (head == null || pose == null || held || !pose.canFollow || head.reset != reset) return false
        if (head.drifting != false || head.speed == null || head.speed >= STILL) return false
        // 手把朝向也要重新記，否則之前轉身的角度會再扣一次
        val heading = pose.handleHeading
        if (o.heading != null && heading == null) return false
        origin = o.copy(heading = heading?.let { Gimbal.wrap(it + o.yaw) })
        q0 = head.q
        headAt = head.at
        raw = Look(0.0, 0.0)
        look = raw
        fx = OneEuro(cfg.minCutoff, cfg.beta)
        fy = OneEuro(cfg.minCutoff, cfg.beta)
        turn = 0.0
        turnRaw = 0.0
        neck = 0.0
        return true
    }

    private fun block(code: StartBlock, why: String): String {
        blocked = code
        return why
    }

    /** 暫停輸出但保留校正；恢復時會從鏡頭目前的位置限速追上。 */
    fun hold(why: String, handle: Boolean = false, code: HoldReason = HoldReason.MANUAL) {
        held = true
        holding = code
        waitingForHandle = handle
        reason = why
    }

    /** 回傳要送出的指令；沒有東西要送時回傳 null，並在 [reason] 說明。 */
    fun update(head: HeadInput?, pose: Pose?, now: Double): Frame? {
        val o = origin ?: return null
        if (head == null || pose == null) {
            if (head == null) hold("耳機資料中斷", code = HoldReason.HEAD_DATA)
            else hold("雲台姿態中斷", code = HoldReason.POSE_DATA)
            return null
        }
        if (head.reset != reset) {
            disarm("耳機重新連線或座標重設了，請重新校正", StopReason.HEAD_RESET)
            return null
        }
        if (head.drifting == true) {
            disarm("耳機的角度在漂移。請保持不動幾秒，再重新開始", StopReason.HEAD_DRIFT)
            return null
        }
        if (!pose.canFollow) {
            disarm("雲台切到「${Gimbal.modeName(pose.mode!!)}」，已停止。請切回「增穩」，再重新開始", StopReason.UNSUPPORTED_MODE)
            return null
        }
        val handleDt = (now - handleAt).coerceIn(0.0, 0.2)
        handleAt = now
        val lag = Gimbal.wrap(pose.handle - handleFast)
        handleFast = Gimbal.wrap(handleFast + lag * handleDt / (HANDLE_FAST_TAU + handleDt))
        handleSmooth = Gimbal.wrap(
            handleSmooth + Gimbal.wrap(pose.handle - handleSmooth) * handleDt / (cfg.handleTau + handleDt)
        )
        val from = o.handleHeading
        val to = pose.handleHeading
        if (from != null && to != null) {
            turnRaw += Gimbal.wrap(to - from - turnRaw)
            turn += (turnRaw - turn) * handleDt / (cfg.turnTau + handleDt)
        }
        // 只暫停並保留校正，扶正或拿穩後限速追上；這種暫停不限時間
        // 恢復的門檻比暫停嚴，避免在邊緣反覆暫停；關節也要回到可動範圍，否則送出的指令不安全
        val tooFar = abs(pose.handle) > if (waitingForHandle) HANDLE_RESUME else HANDLE_MAX
        val joint = pose.joint !in Gimbal.TILT_MIN - JOINT_SLACK..Gimbal.TILT_MAX + JOINT_SLACK
        if (tooFar || joint || abs(lag) > HANDLE_JUMP) {
            hold(
                when {
                    tooFar -> "手把斜了 ${abs(pose.handle).roundToInt()}°，鏡頭轉不到你看的方向。請拿直一點"
                    joint -> "鏡頭超出可以轉動的範圍。請把手把拿直一點"
                    else -> "手把晃動太快，請拿穩"
                },
                handle = true,
                code = if (tooFar) HoldReason.HANDLE_TILT else if (joint) HoldReason.HANDLE_JOINT else HoldReason.HANDLE_SHAKE,
            )
            return null
        }
        if (held) {
            target = pose.yaw to pose.pitch
            handle = pose.handle
            handleSmooth = handle
            turn = turnRaw
            held = false
            waitingForHandle = false
            holding = null
            reason = ""
            goal = Double.POSITIVE_INFINITY to Double.POSITIVE_INFINITY
            at = now - 0.05
        }
        if (head.at > headAt) {
            val l = axes.look(head.q, q0)
            // 跨過 ±180° 時保持連續
            raw = Look(raw.right + Gimbal.wrap(l.right - raw.right), l.up)
            val dt = minOf(head.at - headAt, 0.2)
            look = Look(fx.filter(raw.right, dt), fy.filter(raw.up, dt))
            headAt = head.at
        }
        val dt = (now - at).coerceIn(0.0, 0.1)
        at = now
        // 差距在 HANDLE_SLACK 內不理會，避免雲台移動時的量測誤差讓鏡頭抖動
        val tilt = Gimbal.wrap(handleSmooth - handle)
        val excess = if (tilt > 0) maxOf(tilt - HANDLE_SLACK, 0.0) else minOf(tilt + HANDLE_SLACK, 0.0)
        handle = Gimbal.wrap(handle + excess.coerceIn(-HANDLE_SPEED * dt, HANDLE_SPEED * dt))
        neck += Gimbal.wrap(look.right - turn - neck)
        val (frontYaw, frontPitch) = if (frontIsStart) o.yaw to o.pitch else 0.0 to 0.0
        val want = (frontYaw + neck * cfg.panGain).coerceIn(Gimbal.PAN_MIN, Gimbal.PAN_MAX) to
            (frontPitch + look.up * cfg.tiltGain).coerceIn(Gimbal.pitchRange(handle))
        if (maxOf(abs(want.first - goal.first), abs(want.second - goal.second)) >= cfg.deadband) goal = want
        val dx = goal.first - target.first
        val dy = goal.second - target.second
        val dist = hypot(dx, dy)
        val step = cfg.maxSpeed * dt
        val k = if (dist <= step) 1.0 else step / dist
        target = target.first + dx * k to target.second + dy * k
        val frame = Gimbal.heldFrame(o, pose, target.first, target.second, handle)
        if (frame == null) disarm("目標超出安全範圍，已停止。請重新校正", StopReason.UNSAFE_TARGET)
        return frame
    }

    companion object {
        /** rad/s，校正時頭要穩住。 */
        const val STILL = 0.08

        /** 手把相對地面最多能斜幾度；再斜，鏡頭能動的範圍太小。 */
        const val HANDLE_MAX = 50.0

        /** 因為太斜而暫停後，回到這個角度以內才繼續。 */
        const val HANDLE_RESUME = 42.0
        const val JOINT_SLACK = 2.0

        /** 量測值領先 [HANDLE_FAST_TAU] 的濾波值這麼多度，代表手把在快速甩動（約每秒 130° 以上）。 */
        const val HANDLE_JUMP = 20.0
        const val HANDLE_FAST_TAU = 0.1
        const val HANDLE_SLACK = 0.5
        const val HANDLE_SPEED = 60.0
    }
}

/**
 * 每 [PERIOD] 秒呼叫一次 [step]，決定要送哪些指令：判斷資料是否過期、不重送相同目標、
 * 該停的時候只送一次停止。實際傳送由相機連線負責。
 */
class FollowLoop(private val follower: Follower, private val centerTimeout: Double = CENTER_TIMEOUT) {
    /** [centered] 為 true 時，呼叫端要先記住並切換雲台的速度與俯仰鎖定。 */
    class Output(val frames: List<Frame>, val centered: Boolean = false, /** 重新對正有結果時才不是 null。 */ val realigned: Boolean? = null)

    private var paused = false
    private var centerUntil: Double? = null
    val centering get() = centerUntil != null
    private var realignAt: Double? = null
    val realigning get() = realignAt != null

    /** 還不能開始的原因。 */
    var waiting = ""
        private set
    private var lastPayload: ByteArray? = null
    private var lastSent = 0.0
    private var moving = false

    /** 開始校正正前方；最多等 3 秒讓頭穩住。 */
    fun requestCenter(now: Double) {
        centerUntil = now + centerTimeout
        paused = false
    }

    /** 跟隨中重新對正；最多等 [REALIGN_TIMEOUT] 秒讓頭穩住，等待時照常跟隨。 */
    fun requestRealign(now: Double) {
        if (follower.armed && !centering) realignAt = now
    }

    fun togglePause() {
        if (follower.armed) paused = !paused
    }

    /** 雲台回中；完成後要重新校正。 */
    fun recenter(): List<Frame> {
        follower.disarm("雲台回中，完成後看向前方重新校正")
        centerUntil = null
        moving = false
        lastPayload = null
        return listOf(Duml.gimbalStop(), Duml.gimbalRecenter())
    }

    /** App 離開前景、關閉或相機斷線：一定回傳停止指令，並要求重新校正。 */
    fun shutdown(why: String): List<Frame> {
        follower.disarm(why)
        centerUntil = null
        paused = false
        moving = false
        lastPayload = null
        return listOf(Duml.gimbalStop())
    }

    fun step(now: Double, latestHead: HeadInput?, latestPose: Pose?, poseAt: Double): Output {
        val head = latestHead?.takeIf { now - it.at <= HEAD_MAX_AGE }
        val pose = latestPose?.takeIf { now - poseAt <= POSE_MAX_AGE }
        var centered = false
        centerUntil?.let { until ->
            val why = follower.center(head, pose, now)
            waiting = why.orEmpty()
            if (why == null) {
                centerUntil = null
                lastPayload = null
                centered = true
            } else if (now > until) {
                centerUntil = null
                follower.disarm("校正失敗：$why", follower.blocked?.stop ?: StopReason.NOT_STILL)
            }
        }
        var realigned: Boolean? = null
        realignAt?.let { since ->
            if (!follower.armed) {
                realignAt = null
            } else if (now - since >= REALIGN_SETTLE) { // 點耳機會晃到頭，等這段時間過去再看
                if (follower.realign(head, pose)) realigned = true
                else if (now - since > REALIGN_TIMEOUT) realigned = false
                if (realigned != null) realignAt = null
            }
        }
        val frame = if (paused && follower.armed) {
            follower.hold("已暫停")
            null
        } else {
            follower.update(head, pose, now)
        }
        if (frame == null) {
            if (!moving) return Output(emptyList(), centered, realigned)
            moving = false
            lastPayload = null
            return Output(listOf(Duml.gimbalStop()), centered, realigned)
        }
        // 相同目標不重送，除非鏡頭過了半秒還沒到位（可能掉包）
        val (yaw, pitch) = follower.target
        val late = pose != null && now - lastSent > RESEND_AFTER &&
            maxOf(abs(pose.yaw - yaw), abs(pose.pitch - pitch)) > 1
        if (!late && frame.payload.contentEquals(lastPayload)) return Output(emptyList(), centered, realigned)
        lastPayload = frame.payload
        lastSent = now
        moving = true
        return Output(listOf(frame), centered, realigned)
    }

    companion object {
        const val PERIOD = 0.05
        const val HEAD_MAX_AGE = 0.2
        const val POSE_MAX_AGE = 0.3
        const val CENTER_TIMEOUT = 3.0
        const val RESEND_AFTER = 0.5
        const val REALIGN_SETTLE = 0.35 // 比 HeadMotion.WINDOW 長一點
        const val REALIGN_TIMEOUT = 3.0
    }
}
