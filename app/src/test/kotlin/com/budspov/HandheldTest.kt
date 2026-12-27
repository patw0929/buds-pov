package com.budspov

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

/** 手持時的跟隨，不經過網路：姿態 10 Hz、晚 0.1 秒，雲台照關節角走，手把一斜鏡頭就跟著歪。 */
class HandheldTest {
    private class Sim(val speed: Double = 60.0, tau: Double = FollowSettings().handleTau, val lean: (Double) -> Double, turnTau: Double = FollowSettings().turnTau, val body: (Double) -> Double = { 0.0 }, val look: (Double) -> Pair<Double, Double>) {
        val follower = Follower(SONY_AXES, FollowSettings(maxSpeed = speed, handleTau = tau, turnTau = turnTau))
        val loop = FollowLoop(follower)
        var t = 0.0
        var yaw = 0.0
        var joint = 0.0
        var goalYaw = 0.0
        var goalJoint = 0.0
        val pitch get() = joint + lean(t)
        val joints = mutableListOf<Double>()
        val sent = mutableListOf<Frame>()
        private val noise = Random(1)
        private var shown = pose().copy(heading = 100.0) // 真機每筆姿態都帶方向
        private var next = shown

        /** 讓第一筆姿態就符合手把的傾斜。 */
        fun startLevel() {
            joint = -lean(0.0)
            goalJoint = joint
            next = Pose(yaw, pitch, Gimbal.wrap(180 - joint), false, 2)
            shown = next
        }

        private var shownAt = 0.0

        init {
            loop.requestCenter(0.0)
        }

        /** 回傳這段時間內鏡頭俯仰和想看的方向的最大誤差。 */
        fun run(seconds: Double): Double {
            var worst = 0.0
            repeat((seconds / FollowLoop.PERIOD).toInt()) { i ->
                t += FollowLoop.PERIOD
                yaw += (goalYaw - yaw).coerceIn(-9.0, 9.0)
                joint += (goalJoint - joint).coerceIn(-9.0, 9.0)
                if (i % 2 == 0) {
                    shown = next
                    shownAt = t
                    val j = joint + noise.nextDouble(-0.1, 0.1)
                    next = Pose(yaw, pitch, Gimbal.wrap(180 - j), false, 2, Gimbal.wrap(100 + body(t) + yaw + noise.nextDouble(-0.1, 0.1)))
                }
                val (r, u) = look(t)
                val out = loop.step(t, head(r + body(t), u, t), shown, shownAt).frames
                sent += out
                for (f in out) if (f.payload.u8(6) == 5) {
                    goalYaw = f.payload.s16(0) / 10.0
                    goalJoint = Gimbal.wrap(180 - f.payload.s16(4) / 10.0)
                }
                joints += joint
                worst = maxOf(worst, abs(pitch - u))
            }
            return worst
        }
    }

    @Test fun picksUpAndKeepsLookingLevel() {
        // 1 秒後拿起來，2 秒內往後斜 20°
        val s = Sim(lean = { ((it - 1) * -10).coerceIn(-20.0, 0.0) }) { 0.0 to 0.0 }
        assertTrue(s.run(3.5) < 8) // 拿起的瞬間會落後，之後要修正回來
        s.run(2.0)
        assertTrue(s.follower.armed)
        assertEquals("", s.follower.reason)
        assertEquals(0.0, s.pitch, 1.0)
        assertEquals(20.0, s.joint, 1.0)
    }

    @Test fun followsHeadWhileHandSways() {
        val s = Sim(lean = { if (it < 1) 0.0 else 8 * sin((it - 1) * 0.6) }) { if (it < 2) 0.0 to 0.0 else 20.0 to 15.0 }
        s.run(4.0)
        val worst = s.run(12.0)
        assertTrue("慢慢晃 ±8° 時俯仰誤差 $worst", worst < 5)
        assertEquals(20.0, s.yaw, 1.0)
        assertTrue(s.follower.armed)
    }

    /** 走路的晃動比修正快，修正不了；但不能越修越晃。 */
    @Test fun walkingShakeIsNotAmplified() {
        for (hz in listOf(0.5, 1.0, 1.5, 2.0, 2.5)) {
            val s = Sim(lean = { if (it < 1) 0.0 else 4 * sin((it - 1) * 2 * Math.PI * hz) }) { 0.0 to 0.0 }
            s.run(5.0)
            val gain = s.run(15.0) / 4
            assertTrue("每秒晃 $hz 次時變成 $gain 倍", gain < 1.25)
        }
    }

    @Test fun steadyHandleDoesNotShakeCamera() {
        val s = Sim(lean = { 12.0 }) { 0.0 to 0.0 }
        s.startLevel()
        s.run(1.0)
        s.sent.clear()
        s.joints.clear()
        s.run(10.0)
        val shake = s.joints.max() - s.joints.min()
        println("STEADY 抖動 $shake 重送 ${s.sent.size}")
        assertTrue("手把不動時鏡頭抖動 $shake", shake < 0.5)
        assertTrue("靜止時重送 ${s.sent.size}", s.sent.size < 10)
    }

    @Test fun stopsAtJointLimitInsteadOfPushing() {
        // 手把前傾 40° 後往下看：關節最多到 -44°，也就是地面的 -4°
        val s = Sim(lean = { ((it - 1) * 20).coerceIn(0.0, 40.0) }) { 0.0 to if (it < 4) 0.0 else -40.0 }
        s.run(8.0)
        assertTrue(s.follower.reason, s.follower.armed)
        assertTrue(s.joints.min() >= Gimbal.TILT_MIN - 0.6)
        assertEquals(-4.0, s.pitch, 1.0)
    }

    @Test fun violentSwingPausesThenRecovers() {
        val s = Sim(speed = 30.0, lean = { if (it < 1) 0.0 else ((it - 1) * 300).coerceAtMost(35.0) }) { 0.0 to 0.0 }
        s.run(1.4)
        assertTrue(s.sent.any { it.payload.contentEquals(Duml.gimbalStop().payload) })
        assertTrue(s.follower.armed)
        s.run(3.0)
        assertEquals("", s.follower.reason)
        assertEquals(0.0, s.pitch, 1.0)
    }

    @Test fun lyingDownPausesUntilUpright() {
        val s = Sim(lean = { t -> if (t < 4) ((t - 1) * 60).coerceIn(0.0, 70.0) else (70 - (t - 4) * 60).coerceAtLeast(0.0) }) { 0.0 to 0.0 }
        s.run(3.5)
        assertTrue(s.follower.reason, "斜了 70°" in s.follower.reason && s.follower.waitingForHandle)
        s.run(4.0)
        assertFalse(s.follower.waitingForHandle)
        assertEquals("", s.follower.reason)
        assertEquals(0.0, s.pitch, 1.0)
    }

    /** 人連手把一起轉、頭相對身體不動：鏡頭要一直朝手把前方。 */
    @Test fun turningTheBodyDoesNotOverRotate() {
        for (deg in listOf(90.0, -90.0, 360.0)) for (speed in listOf(30.0, 60.0)) {
            val s = Sim(speed = speed, lean = { 0.0 }, body = { ((it - 1) / 2).coerceIn(0.0, 1.0) * deg }) { 0.0 to 0.0 }
            var worst = 0.0
            repeat(60) { s.run(0.1); worst = maxOf(worst, abs(s.yaw)) }
            if (abs(deg) == 90.0) assertTrue("途中偏 $worst", worst < 20)
            assertTrue(s.follower.reason, s.follower.armed)
            assertEquals(0.0, s.yaw, 1.5)
        }
    }

    /** 轉身之後，轉頭仍要對應到身體的左右。 */
    @Test fun headStillSteersAfterTurning() {
        val s = Sim(lean = { 0.0 }, body = { ((it - 1) * 45).coerceIn(0.0, 90.0) }) { if (it < 5) 0.0 to 0.0 else 30.0 to 10.0 }
        s.run(9.0)
        assertEquals(30.0, s.yaw, 1.5)
        assertEquals(10.0, s.pitch, 1.5)
    }

    /** 只用手把 Pocket 4 往右轉、頭不動：鏡頭要留在原本看的方向。 */
    @Test fun turningOnlyTheHandleKeepsTheView() {
        val s = Sim(lean = { 0.0 }, body = { ((it - 1) * 20).coerceIn(0.0, 40.0) }) { -((it - 1) * 20).coerceIn(0.0, 40.0) to 0.0 }
        s.run(6.0)
        assertEquals(-40.0, s.yaw, 1.5)
    }

    /** 走路時手把左右晃，不能放大。 */
    @Test fun walkingYawShakeIsNotAmplified() {
        for (hz in listOf(0.5, 1.0, 2.0)) {
            // body 會讓頭一起轉，所以扣掉，代表頭穩定、只有手把在晃
            val sway = { t: Double -> if (t < 1) 0.0 else 4 * sin((t - 1) * 2 * Math.PI * hz) }
            val s = Sim(lean = { 0.0 }, body = sway) { -sway(it) to 0.0 }
            s.run(4.0)
            var worst = 0.0
            repeat(200) { s.run(0.05); worst = maxOf(worst, abs(s.yaw + sway(s.t))) }
            assertTrue("每秒晃 $hz 次時變成 ${worst / 4} 倍", worst / 4 < 1.3)
        }
    }

    /** 真機錄音：右轉約 90°、轉回，再只轉手把、轉回。 */
    @Test fun recordedTurnsReturnToTheSameHeading() {
        val h = java.io.File("../recordings/20261226_turn_body.txt").readLines().filter { "buds2pose: " in it }.map { l ->
            val x = l.substringAfter("buds2pose: ").trim()
            l.substring(6, 14) to Pose.parse(ByteArray(x.length / 2) { x.substring(it * 2, it * 2 + 2).toInt(16).toByte() })!!.handleHeading!!
        }
        fun at(t: String) = h.first { it.first == t }.second
        assertEquals(97.0, at("16:12:54") - at("16:12:43"), 6.0)
        assertEquals(at("16:12:43"), at("16:13:11"), 3.0)
        assertEquals(72.0, at("16:13:21") - at("16:13:11"), 6.0)
        assertEquals(at("16:13:11"), at("16:13:30"), 3.0)
    }

    @Test fun heldFrameMatchesTargetFrameWhenHandleIsStill() {
        val o = Pose(5.0, 12.0, 171.0, false, 2)
        for (p in -40..60 step 5) assertTrue(
            Gimbal.targetFrame(o, o, 8.0, p.toDouble())!!.payload
                .contentEquals(Gimbal.heldFrame(o, o, 8.0, p.toDouble(), o.handle)!!.payload)
        )
        assertFalse(Gimbal.heldFrame(o, o, Double.NaN, 0.0, 0.0) != null)
    }

    /** 拿著相機轉身 60° 後重新對正：之前的轉身不能再扣一次，之後轉身仍然要扣。 */
    @Test
    fun realignAfterTurningTheBody() {
        var body = 0.0
        val s = Sim(lean = { 0.0 }, body = { body }) { 0.0 to 0.0 }
        s.run(1.0)
        repeat(20) { body += 3; s.run(0.1) }
        s.run(2.0)
        assertEquals(0.0, s.yaw, 1.5)
        s.loop.requestRealign(s.t)
        s.run(3.0)
        assertFalse(s.loop.realigning)
        assertEquals(0.0, s.yaw, 1.5)
        assertEquals(0.0, s.follower.turn, 1.5)
        repeat(20) { body -= 3; s.run(0.1) }
        s.run(2.0)
        assertEquals(0.0, s.yaw, 1.5)
        assertEquals(-60.0, s.follower.turn, 2.0)
    }
}

/** 同樣的情況走完整條路徑（假相機、真實時間）。 */
class HandheldRunTest : FollowRig() {
    @Test fun liftedCameraKeepsFollowing() {
        val r = Rig { t -> if (t < 0.5) 0.0 to 0.0 else 15.0 to 10.0 }
        assertEquals("已停止", r.run(4.0) { t -> r.p.lean(((t - 1) * -10).coerceIn(-15.0, 0.0)) }.text)
        assertEquals(15.0, r.p.yaw, 1.0)
        assertEquals(10.0, r.p.pitch, 1.5)
        r.assertClean()
    }

    /** 橫著拿 5 秒（超過其他異常的 3 秒上限）：不停止；拿直後自動繼續跟著頭。 */
    @Test fun lyingDownWaitsAndResumes() {
        val r = Rig { t -> if (t < 3) 0.0 to 0.0 else 20.0 to 0.0 }
        var paused = ""
        var before = 0
        var sentWhilePaused = 0
        val why = r.run(10.0) { t ->
            r.p.lean(if (t < 6) ((t - 0.5) * 60).coerceIn(0.0, 65.0) else (65 - (t - 6) * 60).coerceAtLeast(0.0))
            if (t in 3.0..5.5) {
                if (paused.isEmpty()) before = r.targets.size
                paused = r.status
                sentWhilePaused = r.targets.size - before
            }
        }
        assertEquals(RunResult(StopReason.USER, "已停止"), why)
        assertTrue(paused, "自動繼續" in paused)
        assertEquals("暫停中不能送目標", 0, sentWhilePaused)
        assertEquals(20.0, r.p.yaw, 1.5)
        assertEquals(0.0, r.p.pitch, 1.5)
        r.assertClean()
    }

    /** 在暫停角度附近來回晃，不能一直暫停又繼續。 */
    @Test fun edgeWobbleDoesNotFlicker() {
        val f = Follower(SONY_AXES, FollowSettings())
        fun leaned(d: Double) = Pose(0.0, d, 180.0, false, 2)
        f.center(head(0.0, 0.0, 0.0), leaned(48.0), 0.0)
        var changes = 0
        var was = false
        for (i in 1..200) {
            val t = i * 0.05
            f.update(head(0.0, 0.0, t), leaned(49 + 3 * kotlin.math.sin(t * 3)), t)
            if (f.waitingForHandle != was) changes++.also { was = !was }
        }
        assertEquals(1, changes)
    }
}
