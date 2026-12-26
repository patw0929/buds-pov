package com.headpov

import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot

/**
 * 不接耳機的雲台測試：右 10°、回來、上 10°、回來，最高 30°/秒。
 * 任何異常都直接停止並結束，不會自動恢復。[run] 會等到動作結束，並一定送停止、還原設定。
 */
class GimbalMove(
    private val link: CameraLink,
    private val cancelled: () -> Boolean,
    private val status: (String) -> Unit,
    private val log: (String) -> Unit,
    private val countdown: Int = 3,
    private val angle: Double = 10.0,
    private val maxSpeed: Double = 30.0,
) {
    private class Stop(message: String, val why: StopReason) : Exception(message)
    private class Leg(val name: String, val right: Double, val up: Double)

    private val legs = listOf(
        Leg("往右 ${angle.toInt()}°", angle, 0.0), Leg("回到原位", 0.0, 0.0),
        Leg("往上 ${angle.toInt()}°", 0.0, angle), Leg("回到原位", 0.0, 0.0),
    )
    private var lastPayload: ByteArray? = null
    private var lastSent = 0.0

    /** 回傳給使用者看的結果。 */
    fun run(): RunResult {
        var result: RunResult
        try {
            check(livePose()) // 不能動的話，連設定都不要改
            link.prepare()
            for (n in countdown downTo 1) {
                status("$n 秒後開始，手不要碰鏡頭")
                pause(1.0)
            }
            val origin = settledPose()
            check(origin)
            if (origin.yaw + angle > Gimbal.PAN_MAX || origin.pitch + angle > origin.pitchMax) {
                throw Stop("離可動範圍的邊界太近，請先把鏡頭轉向正前方", StopReason.OUT_OF_RANGE)
            }
            log("origin=$origin handle=${f(origin.handle)}")
            var from = origin.yaw to origin.pitch
            val reached = mutableListOf<String>()
            for (leg in legs) {
                val to = origin.yaw + leg.right to origin.pitch + leg.up
                status(leg.name)
                val p = go(origin, from, to)
                reached += "${leg.name}：右 ${f(p.yaw - origin.yaw)}°、上 ${f(p.pitch - origin.pitch)}°"
                log("reached ${reached.last()}")
                from = to
            }
            result = RunResult(null, "測試完成\n" + reached.joinToString("\n"))
        } catch (e: Stop) {
            result = RunResult(e.why, "已停止：${e.message}")
        } finally {
            link.send(Duml.gimbalStop())
            Thread.sleep(50)
            link.send(Duml.gimbalStop()) // UDP 可能掉包，多送一次
        }
        return FollowRun.restored(link, result)
    }

    private fun go(origin: Pose, from: Pair<Double, Double>, to: Pair<Double, Double>): Pose {
        val dx = to.first - from.first
        val dy = to.second - from.second
        val distance = hypot(dx, dy)
        val start = monotonic()
        var arrived: Double? = null
        while (true) {
            val now = monotonic()
            val p = livePose()
            check(p)
            if (Gimbal.handleMoved(origin, p)) throw Stop("手把的傾斜改變了", StopReason.HANDLE_MOVED)
            // 只能在起點和終點之間（各多 5°）；方向錯誤或撞到東西會離開這個範圍或逾時
            if (outside(p.yaw, from.first, to.first) || outside(p.pitch, from.second, to.second)) {
                throw Stop("雲台沒有照預期方向轉動", StopReason.WRONG_DIRECTION)
            }
            val k = minOf((now - start) * maxSpeed / distance, 1.0)
            val yaw = from.first + dx * k
            val pitch = from.second + dy * k
            val frame = Gimbal.targetFrame(origin, p, yaw, pitch) ?: throw Stop("目標超出安全範圍", StopReason.UNSAFE_TARGET)
            val error = maxOf(abs(p.yaw - yaw), abs(p.pitch - pitch))
            val late = now - lastSent > FollowLoop.RESEND_AFTER && error > 1
            if (late || !frame.payload.contentEquals(lastPayload)) {
                link.send(frame)
                lastPayload = frame.payload
                lastSent = now
            }
            log("target=${f(yaw)},${f(pitch)} pose=${f(p.yaw)},${f(p.pitch)},${f(p.native)}")
            if (k >= 1.0 && error <= 1.0) {
                val since = arrived ?: now.also { arrived = it }
                if (now - since >= DWELL) return p
            } else {
                arrived = null
            }
            if (now - start > LEG_TIMEOUT) throw Stop("${LEG_TIMEOUT.toInt()} 秒內沒有到位", StopReason.NOT_REACHED)
            pause(FollowLoop.PERIOD)
        }
    }

    private fun outside(v: Double, a: Double, b: Double) = v < minOf(a, b) - 5 || v > maxOf(a, b) + 5

    private fun livePose() = link.freshPose() ?: throw Stop("雲台姿態中斷", StopReason.POSE_LOST)

    private fun check(p: Pose) {
        if (!p.canFollow) throw Stop("雲台在「${Gimbal.modeName(p.mode!!)}」模式，請在相機上切到「增穩」", StopReason.UNSUPPORTED_MODE)
        if (!p.inReach) throw Stop("雲台超出可控範圍，請先把鏡頭轉向正前方", StopReason.OUT_OF_RANGE)
    }

    /** 半秒內沒有動才能當起點。 */
    private fun settledPose(): Pose {
        val a = livePose()
        pause(0.5)
        val b = livePose()
        if (maxOf(abs(a.yaw - b.yaw), abs(a.pitch - b.pitch)) > 0.5) throw Stop("雲台還在動，請放穩後再試", StopReason.NOT_SETTLED)
        return b
    }

    private fun pause(seconds: Double) {
        val end = monotonic() + seconds
        while (true) {
            if (cancelled()) throw Stop("使用者停止或離開 App", StopReason.USER)
            val left = end - monotonic()
            if (left <= 0) return
            Thread.sleep(minOf(left * 1000, 50.0).toLong() + 1)
        }
    }

    private fun f(x: Double) = "%.1f".format(Locale.US, x)

    private companion object {
        const val DWELL = 1.0
        const val LEG_TIMEOUT = 5.0
    }
}
