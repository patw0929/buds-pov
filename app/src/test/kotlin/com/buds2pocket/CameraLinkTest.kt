package com.buds2pocket

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

/** 端對端：真的走 UDP/TCP，對象是假相機。移植自 test_all.py。 */
class CameraLinkTest {
    private val open = mutableListOf<AutoCloseable>()

    @After
    fun closeAll() = open.asReversed().forEach { it.close() }

    private fun rig(size: Int = 50): Pair<FakePocket, CameraLink> {
        val p = FakePocket(size).also { open += it }
        val c = CameraLink("127.0.0.1", p.port, p.tcpPort).also { open += it }
        c.open(5.0)
        c.waitPose()
        return p to c
    }

    /** 真時間的跟隨迴圈；motion(t) 是頭部往右、往上的角度，回傳 null 代表耳機斷訊。 */
    private class Runner(val c: CameraLink, val motion: (Double) -> Pair<Double, Double>?) {
        val f = Follower(SONY_AXES, FollowSettings())
        val loop = FollowLoop(f)
        private val speed = HeadMotion()
        private val t0 = monotonic()
        private var input: HeadInput? = null

        fun run(seconds: Double) {
            val end = monotonic() + seconds
            while (monotonic() < end) {
                val now = monotonic()
                motion(now - t0)?.let { (r, u) ->
                    val q = trackerQuat(r, u)
                    input = HeadInput(q, speed.add(q, now), 0, now)
                }
                val out = loop.step(now, input, c.pose, c.poseAt)
                if (out.centered) c.prepare()
                out.frames.forEach { c.send(it) }
                Thread.sleep(50)
            }
        }
    }

    /** 第 4 步的行為：只看姿態時，不能送出任何會動雲台或改設定的指令。 */
    @Test
    fun viewingPoseSendsNoGimbalCommands() {
        val (p, c) = rig()
        Thread.sleep(500)
        assertTrue(c.poseCount > 3)
        c.close()
        assertEquals(0, p.rejected)
        assertTrue(p.acks > 10)
        assertFalse(p.commands.any { it.cmdSet == 4 })
        assertEquals(1 to 1, p.speed to p.tiltLock)
    }

    private fun endToEnd(size: Int) {
        val (p, c) = rig(size)
        val r = Runner(c) { t -> if (t > 1.5) 30.0 to 15.0 else 0.0 to 0.0 }
        r.run(0.4)
        r.loop.requestCenter(monotonic())
        r.run(3.6)
        assertEquals(30.0, p.yaw, 1.0)
        assertEquals(15.0, p.pitch, 1.0)
        assertEquals(0, p.rejected)
        assertTrue(p.acks > 60)
        assertEquals(0 to 0, p.speed to p.tiltLock)
        c.shutdown()
        Thread.sleep(100)
        assertEquals("離開時要還原使用者設定", 1 to 1, p.speed to p.tiltLock)
    }

    @Test
    fun endToEnd50() = endToEnd(50)

    @Test
    fun endToEnd49() = endToEnd(49)

    @Test
    fun dropoutSendsStopAndRecovers() {
        val (p, c) = rig()
        var paused = false
        val r = Runner(c) { t -> if (paused) null else 20 * sin(maxOf(0.0, t - 1) * 2) to 0.0 }
        r.run(0.4)
        r.loop.requestCenter(monotonic())
        r.run(1.6)
        assertTrue(r.f.armed)
        paused = true
        val n = p.commands.size
        r.run(0.8)
        val gimbal = p.commands.drop(n).filter { it.isCommand(4, 0x14) }
        assertTrue(r.f.armed && r.f.reason.isNotEmpty())
        assertTrue(gimbal.size < 10)
        assertTrue(gimbal.any { it.payload.contentEquals(Duml.gimbalStop().payload) })
        paused = false
        r.run(0.8)
        assertEquals("", r.f.reason)
    }

    @Test
    fun unreachableCameraReportsError() {
        val c = CameraLink("127.0.0.1", 9, 9).also { open += it }
        assertThrows(CameraException::class.java) { c.open(1.0) }
    }
}
