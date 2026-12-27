package com.budspov

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sin

class FollowTest {
    private fun armed(cfg: FollowSettings = FollowSettings()) = Follower(SONY_AXES, cfg).also {
        assertNull(it.center(head(5.0, 3.0, 0.0), pose(10.0, 5.0), 0.0))
    }

    // ---- 移植自 test_all.py ----

    @Test
    fun startsByReturningToTheCameraFrontThenFollows() {
        // 鏡頭停在側面、俯仰也歪掉，甚至朝向自己：都限速轉回正前方
        for ((yaw, pitch) in listOf(10.0 to 5.0, -39.0 to -9.0, 180.0 to 20.0)) {
            val f = Follower(SONY_AXES, FollowSettings(maxSpeed = 60.0))
            assertNull(f.center(head(5.0, 3.0, 0.0), pose(yaw, pitch), 0.0))
            assertEquals(yaw to pitch, f.target)
            var t = 0.0
            repeat(80) {
                t += .05
                val (y, p) = f.target
                assertNotNull(f.update(head(5.0, 3.0, t), pose(y, p), t))
                assertTrue(kotlin.math.hypot(f.target.first - y, f.target.second - p) <= 60 * .05 + 1e-6)
            }
            assertEquals(0.0, f.target.first, .3)
            assertEquals(0.0, f.target.second, .3)
        }
        val f = armed()
        var t = 0.0
        repeat(100) {
            t += .05
            f.update(head(25.0, 3.0, t), pose(f.target.first, f.target.second), t)
        }
        assertEquals(20.0, f.target.first, .6)
        assertEquals(0.0, f.target.second, .6)
    }

    @Test
    fun speedLimit() {
        val f = armed(FollowSettings(maxSpeed = 60.0, minCutoff = 50.0))
        f.update(head(90.0, 3.0, .05), pose(10.0, 5.0), .05)
        assertTrue(abs(f.target.first - 10) <= 60 * .05 + 1e-6)
    }

    @Test
    fun centerRefusals() {
        val f = Follower(SONY_AXES, FollowSettings())
        assertNotNull(f.center(null, pose(), 0.0))
        assertNotNull(f.center(head(0.0, 0.0, 0.0), null, 0.0))
        assertTrue("不動" in f.center(head(0.0, 0.0, 0.0, speed = 1.0), pose(), 0.0)!!)
        assertTrue("不動" in f.center(head(0.0, 0.0, 0.0, speed = null), pose(), 0.0)!!) // Python 版會放行
        assertTrue("FPV" in f.center(head(0.0, 0.0, 0.0), pose(mode = 1), 0.0)!!)
        assertTrue("範圍" in f.center(head(0.0, 0.0, 0.0), pose(pitch = 80.0), 0.0)!!)
        assertFalse(f.armed)
    }

    @Test
    fun stops() {
        var f = armed()
        assertNull(f.update(null, pose(10.0, 5.0), .1)) // 斷訊：保留校正
        assertTrue(f.armed)
        f.update(head(65.0, 3.0, .2), pose(12.0, 5.0), .2)
        assertTrue(abs(f.target.first - 12) <= 120 * .05 + .01) // 恢復時不會猛甩
        assertNull(f.update(head(5.0, 3.0, .3, reset = 1), pose(12.0, 5.0), .3))
        assertFalse(f.armed)
        f = armed()
        assertNull(f.update(head(5.0, 3.0, .1), pose(10.0, 5.0, mode = 1), .1))
        assertFalse(f.armed)
    }

    @Test
    fun tooMuchHandleTiltPausesButKeepsCalibration() {
        fun leaned(d: Double) = Pose(10.0, 5.0 + d, Gimbal.wrap(180 - 5.0), false, 2)
        for ((d, why) in listOf(55.0 to "斜了 55°", 30.0 to "太快")) {
            val f = armed()
            assertNull(f.update(head(5.0, 3.0, .1), leaned(d), .1))
            assertTrue(f.reason, why in f.reason)
            assertTrue(f.waitingForHandle)
            assertTrue(f.armed)
        }
    }

    // ---- 頭部轉速 ----

    @Test
    fun headMotionMeasuresSpeedFromPose() {
        val m = HeadMotion()
        var last: Double? = null
        for (i in 0..20) {
            last = m.add(trackerQuat(i * 0.04 * 30, 0.0), i * 0.04) // 每秒 30°
            if (i * 0.04 < 0.29) assertNull(last)
        }
        assertEquals(30 / DEG, last!!, 1e-6)
        assertNull(m.add(trackerQuat(0.0, 0.0), 2.0)) // 中斷後要重新累積
    }

    // ---- 迴圈：以 test_dropout_sends_stop_and_recovers 的情境為本，不經過網路 ----

    private class Rig(val motion: (Double) -> Double) {
        val follower = Follower(SONY_AXES, FollowSettings())
        val loop = FollowLoop(follower)
        val motionSpeed = HeadMotion()
        var t = 0.0
        var yaw = 0.0
        var pitch = 0.0
        var headOn = true
        var poseOn = true
        var mode = 2
        var reset = 0
        var input: HeadInput? = null
        var poseAt = 0.0
        var livePose = pose()
        val sent = mutableListOf<Frame>()

        fun run(seconds: Double) {
            repeat((seconds / FollowLoop.PERIOD).toInt()) {
                t += FollowLoop.PERIOD
                if (headOn) {
                    val q = trackerQuat(motion(t), 0.0)
                    input = HeadInput(q, motionSpeed.add(q, t), reset, t)
                }
                if (poseOn) {
                    livePose = pose(yaw, pitch, mode)
                    poseAt = t
                }
                val out = loop.step(t, input, livePose, poseAt).frames
                sent += out
                for (f in out) if (f.payload.u8(6) == 5) yaw = f.payload.s16(0) / 10.0
            }
        }

        fun drain() = sent.toList().also { sent.clear() }
    }

    private fun Frame.isStop() = payload.contentEquals(Duml.gimbalStop().payload)

    @Test
    fun loopFollowsAndDoesNotRepeatTargets() {
        val r = Rig { if (it > 1.5) 30.0 else 0.0 }
        r.run(0.5)
        r.loop.requestCenter(r.t)
        r.run(4.0)
        assertTrue(r.follower.armed)
        assertEquals(30.0, r.yaw, 0.5)
        r.drain()
        r.run(1.0)
        assertEquals(0, r.drain().size) // 到位後不重送
    }

    @Test
    fun headDropoutSendsOneStopAndRecovers() {
        val r = Rig { if (it > 1) 20 * sin((it - 1) * 2) else 0.0 }
        r.run(0.5)
        r.loop.requestCenter(r.t)
        r.run(1.5)
        r.drain()
        r.headOn = false
        r.run(0.8)
        val out = r.drain()
        assertEquals(1, out.count { it.isStop() })
        assertTrue(out.last().isStop())
        assertTrue(out.size <= 5) // 0.2 秒內就停
        assertTrue(r.follower.armed && r.follower.reason.isNotEmpty())
        r.headOn = true
        r.run(0.8)
        assertEquals("", r.follower.reason)
        assertTrue(r.drain().any { !it.isStop() })
    }

    @Test
    fun poseDropoutStopsButKeepsCalibration() {
        val r = Rig { if (it > 1) 20 * sin((it - 1) * 2) else 0.0 }
        r.run(0.5)
        r.loop.requestCenter(r.t)
        r.run(1.5)
        r.drain()
        r.poseOn = false
        r.run(0.8)
        assertTrue(r.drain().last().isStop())
        assertTrue(r.follower.armed)
    }

    @Test
    fun resetModeChangeAndShutdownStopAndDisarm() {
        val breaks = listOf<(Rig) -> Unit>({ it.reset++ }, { it.mode = 1 }, { it.sent += it.loop.shutdown("App 離開前景") })
        for (breakIt in breaks) {
            val r = Rig { if (it > 1) 20 * sin((it - 1) * 2) else 0.0 }
            r.run(0.5)
            r.loop.requestCenter(r.t)
            r.run(1.5)
            r.drain()
            breakIt(r)
            r.run(0.5)
            val out = r.drain()
            assertEquals(1, out.size)
            assertTrue(out.single().isStop())
            assertFalse(r.follower.armed)
        }
    }

    @Test
    fun centerTimesOutWhileHeadKeepsMoving() {
        val r = Rig { it * 30 }
        r.run(0.5)
        r.loop.requestCenter(r.t)
        r.run(3.5)
        assertFalse(r.follower.armed)
        assertTrue("校正失敗" in r.follower.reason)
        assertEquals(0, r.drain().size)
    }

    @Test
    fun pauseStopsAndRecenterDisarms() {
        val r = Rig { if (it > 1) 20 * sin((it - 1) * 2) else 0.0 }
        r.run(0.5)
        r.loop.requestCenter(r.t)
        r.run(1.5)
        r.drain()
        r.loop.togglePause()
        r.run(0.5)
        assertTrue(r.drain().single().isStop())
        assertTrue(r.follower.armed)
        r.loop.togglePause()
        r.run(0.5)
        assertTrue(r.drain().isNotEmpty())
        val out = r.loop.recenter()
        assertTrue(out[0].isStop() && out[1].isCommand(0x04, 0x4C))
        assertFalse(r.follower.armed)
    }

    // ---- 重新對正 ----

    /** 耳機角度偏了 12° 後看正前方點耳機：鏡頭限速轉回相機的正前方。 */
    @Test
    fun realignReturnsToTheCameraFront() {
        val f = armed(FollowSettings(maxSpeed = 60.0))
        var t = 0.0
        fun run(n: Int, right: Double) = repeat(n) {
            t += .05
            val before = f.target.first
            f.update(head(right, 3.0, t), pose(f.target.first, f.target.second), t)
            assertTrue(abs(f.target.first - before) <= 60 * .05 + 1e-6)
        }
        run(60, 17.0)
        assertEquals(12.0, f.target.first, .6)
        assertTrue(f.realign(head(17.0, 3.0, t), pose(f.target.first, f.target.second)))
        assertEquals(12.0, f.target.first, .6) // 不會瞬間跳過去
        run(60, 17.0)
        assertEquals(0.0, f.target.first, .6)
        assertEquals(0.0, f.target.second, .6)
        run(60, 37.0) // 之後照常跟隨
        assertEquals(20.0, f.target.first, .6)
    }

    @Test
    fun realignRefusals() {
        val f = armed()
        val p = pose(10.0, 5.0)
        val h = head(5.0, 3.0, .1)
        assertFalse(f.realign(null, p))
        assertFalse(f.realign(h, null))
        assertFalse(f.realign(h.copy(speed = 1.0), p))
        assertFalse(f.realign(h.copy(speed = null), p))
        assertFalse(f.realign(h.copy(drifting = true), p))
        assertFalse(f.realign(h.copy(drifting = null), p))
        assertFalse(f.realign(h.copy(reset = 1), p))
        assertFalse(f.realign(h, pose(10.0, 5.0, mode = 1)))
        f.hold("x")
        assertFalse(f.realign(h, p))
        assertFalse(Follower(SONY_AXES, FollowSettings()).realign(h, p))
        assertTrue(armed().realign(h, p))
    }

    @Test
    fun loopWaitsForTheHeadThenGivesUp() {
        fun loop(moving: Boolean): List<Pair<Double, Boolean>> {
            val l = FollowLoop(Follower(SONY_AXES, FollowSettings()))
            l.requestRealign(0.0) // 還沒開始跟隨：不理會
            assertFalse(l.realigning)
            l.requestCenter(0.0)
            l.step(0.0, head(0.0, 0.0, 0.0), pose(), 0.0)
            l.requestRealign(1.0)
            val out = mutableListOf<Pair<Double, Boolean>>()
            for (i in 0..100) {
                val t = 1 + i * .05
                l.step(t, head(0.0, 0.0, t, speed = if (moving) 1.0 else 0.0), pose(), t).realigned?.let { out += t to it }
            }
            assertFalse(l.realigning)
            return out
        }
        val ok = loop(false).single()
        assertTrue(ok.second)
        assertEquals(1.35, ok.first, .06)
        val failed = loop(true).single()
        assertFalse(failed.second)
        assertEquals(4.0, failed.first, .11)
    }
}
