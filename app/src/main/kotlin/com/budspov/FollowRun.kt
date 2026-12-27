package com.budspov

import java.util.Locale
import kotlin.math.abs

/** 頭部跟隨與雲台回中。都會等到結束才返回，並一定送出停止。 */
class FollowRun(
    private val link: CameraLink,
    private val cancelled: () -> Boolean,
    private val status: (String) -> Unit,
    private val log: (String) -> Unit,
) {
    /** 跟隨到使用者停止或出現異常；回傳結束原因。[onArmed] 在開始與結束跟隨時呼叫，[onState] 每一輪都呼叫。[realign] 回傳 true 代表使用者要重新對正，結果交給 [onRealigned]。 */
    fun follow(
        axes: Axes,
        settings: FollowSettings,
        head: () -> HeadInput?,
        onHandle: (Boolean) -> Unit = {},
        onState: (RunState) -> Unit = {},
        realign: () -> Boolean = { false },
        onRealigned: (Boolean) -> Unit = {},
        onArmed: (Boolean) -> Unit,
    ): RunResult {
        val pose = link.freshPose() ?: return RunResult(StopReason.POSE_LOST, "已停止：雲台姿態中斷")
        if (!pose.canFollow) return refuse(StopReason.UNSUPPORTED_MODE, "無法開始：雲台在「${Gimbal.modeName(pose.mode!!)}」模式，請在相機上切到「增穩」")
        if (!pose.inReach) return refuse(StopReason.OUT_OF_RANGE, "無法開始：雲台超出可控範圍，請先回中")
        val follower = Follower(axes, settings)
        val loop = FollowLoop(follower, CENTER_TIMEOUT)
        var result: RunResult
        try {
            link.prepare() // 先改設定，再記住正前方，避免改設定時鏡頭移動
            loop.requestCenter(monotonic())
            var held: Double? = null
            var logged = 0
            while (true) {
                if (cancelled()) {
                    result = RunResult(StopReason.USER, "已停止")
                    break
                }
                if (link.rxAge > LINK_LOST) {
                    result = RunResult(StopReason.CAMERA_LOST, "已停止：相機斷線")
                    break
                }
                val now = monotonic()
                if (realign()) loop.requestRealign(now)
                val out = loop.step(now, head(), link.pose, link.poseAt)
                out.frames.forEach { link.send(it) }
                if (out.centered) {
                    log("follow origin=${link.pose}")
                    onArmed(true)
                }
                out.realigned?.let {
                    log("realign ok=$it pose=${link.pose}")
                    onRealigned(it)
                }
                if (loop.centering) {
                    status("看向正前方，頭保持不動…\n${loop.waiting}")
                } else if (!follower.armed) {
                    result = RunResult(follower.stopped, "已停止：${follower.reason}")
                    break
                } else if (follower.waitingForHandle) {
                    held = null // 不限時間，等使用者拿回來
                    status("暫停：${follower.reason}，會自動繼續")
                } else if (follower.reason.isNotEmpty()) {
                    val since = held ?: now.also { held = it }
                    if (now - since > HOLD_LIMIT) {
                        val why = follower.holding?.stop ?: StopReason.HEAD_LOST
                        result = RunResult(why, "已停止：${follower.reason}超過 ${HOLD_LIMIT.toInt()} 秒")
                        break
                    }
                    status("暫停：${follower.reason}")
                } else {
                    held = null
                    status("跟隨中\n頭　右 ${f(follower.look.right)}°　上 ${f(follower.look.up)}°")
                }
                onHandle(follower.waitingForHandle)
                onState(RunState(loop.centering, follower.blocked.takeIf { loop.centering }, follower.holding, loop.realigning))
                if (++logged % 4 == 0 && follower.armed) {
                    val p = link.pose
                    log(
                        "follow look=${f(follower.look.right)},${f(follower.look.up)} " +
                            "target=${f(follower.target.first)},${f(follower.target.second)} " +
                            "pose=${p?.let { "${f(it.yaw)},${f(it.pitch)},${f(it.native)}" }} handle=${f(follower.handle)} turn=${f(follower.turn)} hold=${follower.reason}"
                    )
                }
                Thread.sleep((FollowLoop.PERIOD * 1000).toLong())
            }
            loop.shutdown("已停止")
        } finally {
            stop()
            onArmed(false)
            onHandle(false)
        }
        return restored(link, result)
    }

    fun recenter(): RunResult {
        val pose = link.freshPose() ?: return refuse(StopReason.POSE_LOST, "無法回中：雲台姿態中斷")
        if (!pose.canFollow) return refuse(StopReason.UNSUPPORTED_MODE, "無法回中：雲台在「${Gimbal.modeName(pose.mode!!)}」模式，請在相機上切到「增穩」")
        status("雲台回中…")
        link.send(Duml.gimbalStop())
        link.send(Duml.gimbalRecenter())
        val start = monotonic()
        var before = pose
        var still = start
        while (monotonic() - start < RECENTER_TIMEOUT) {
            Thread.sleep(50)
            val p = link.freshPose()
            if (cancelled() || p == null) {
                stop()
                return if (p == null) RunResult(StopReason.POSE_LOST, "已停止：雲台姿態中斷") else RunResult(StopReason.USER, "已停止")
            }
            if (maxOf(abs(p.yaw - before.yaw), abs(p.pitch - before.pitch)) > 0.3) {
                before = p
                still = monotonic()
            }
            if (monotonic() - still > 0.8) return RunResult(null, "已回中：水平 ${f(p.yaw)}°、俯仰 ${f(p.pitch)}°")
        }
        stop()
        return RunResult(StopReason.RECENTER_TIMEOUT, "已停止：回中超過 ${RECENTER_TIMEOUT.toInt()} 秒")
    }

    private fun refuse(why: StopReason, text: String) = RunResult(why, text, refused = true)

    private fun stop() {
        link.send(Duml.gimbalStop())
        Thread.sleep(50)
        link.send(Duml.gimbalStop()) // UDP 可能掉包，多送一次
    }

    private fun f(x: Double) = "%.1f".format(Locale.US, x)

    companion object {
        /** 漂移通常幾秒內會停，所以比 Python 版的 3 秒長。 */
        const val CENTER_TIMEOUT = 12.0
        const val HOLD_LIMIT = 3.0
        const val LINK_LOST = 1.0
        const val RECENTER_TIMEOUT = 5.0

        /** 還原使用者的雲台設定；不能確認時在結果裡註明。 */
        fun restored(link: CameraLink, result: RunResult) = if (link.restore()) result else result.copy(
            text = result.text + "\n注意：無法確認雲台速度與俯仰鎖定已還原，請在相機上檢查", restored = false,
        )
    }
}
