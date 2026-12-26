package com.headpov

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.sin

/** 整條路徑：耳機資料 → HeadFeed → 跟隨 → 假相機。使用真實時間，所以分成兩個類別同時跑。 */
abstract class FollowRig {
    private val open = mutableListOf<AutoCloseable>()

    @After
    fun closeAll() = open.asReversed().forEach { it.close() }

    /** [motion] 的時間從開始跟隨算起（負數是等待中），回傳頭部（右, 上）；null 代表斷訊。 */
    protected inner class Rig(val motion: (Double) -> Pair<Double, Double>?) : AutoCloseable {
        val p = FakePocket().also { open += it }
        val c = CameraLink("127.0.0.1", p.port, p.tcpPort).also { open += it }
        @Volatile var stop = false
        @Volatile var input: HeadInput? = null
        @Volatile var armedAt: Double? = null
        @Volatile var armed = false
        @Volatile var status = ""
        @Volatile var reconnect = false
        private var alive = true
        private val feed = HeadFeed()
        private val source = thread(isDaemon = true) {
            while (alive) {
                val now = monotonic()
                if (reconnect) feed.sensorChanged().also { reconnect = false }
                motion(armedAt?.let { now - it } ?: -1.0)?.let { (r, u) ->
                    input = feed.add(trackerQuat(r, u), now, false, now)
                }
                Thread.sleep(40)
            }
        }

        init {
            open += this
            c.open(5.0)
            c.waitPose()
        }

        override fun close() {
            alive = false
            source.join(500)
        }

        /** 執行跟隨；開始 [seconds] 秒後按停止。 */
        fun run(seconds: Double, speed: Double = 60.0, during: (Double) -> Unit = {}): RunResult {
            thread(isDaemon = true) {
                val limit = monotonic() + 25
                try {
                    while (monotonic() < limit) {
                        val t = armedAt?.let { monotonic() - it }
                        if (t != null) during(t)
                        if (t != null && t > seconds) break
                        Thread.sleep(10)
                    }
                } finally {
                    stop = true // during 出錯也要停，否則測試會一直等
                }
            }
            val r = FollowRun(c, { stop }, { status = it }, {})
                .follow(SONY_AXES, FollowSettings(maxSpeed = speed), { input }) {
                    armed = it
                    if (it) armedAt = monotonic()
                }
            Thread.sleep(80)
            return r
        }

        val targets get() = p.commands.filter { it.isCommand(4, 0x14) && it.payload.u8(6) == 5 }

        fun assertClean() {
            assertFalse(armed)
            assertTrue(p.commands.last { it.isCommand(4, 0x14) }.payload.contentEquals(Duml.gimbalStop().payload))
            assertEquals(1 to 1, p.speed to p.tiltLock)
        }
    }
}

class FollowRunTest : FollowRig() {
    @Test
    fun followsHeadAt30() = follows(30.0)

    @Test
    fun followsHeadAt60() = follows(60.0)

    private fun follows(speed: Double) {
        val r = Rig { t -> if (t < 0.5) 0.0 to 0.0 else 20.0 to 10.0 }
        var peak = 0.0
        assertEquals(RunResult(StopReason.USER, "已停止"), r.run(3.0, speed) { peak = maxOf(peak, r.p.yaw) })
        assertEquals(20.0, r.p.yaw, 1.0)
        assertEquals(10.0, r.p.pitch, 1.0)
        assertTrue(peak < 21)
        val yaws = r.targets.map { it.payload.s16(0) / 10.0 }
        assertTrue(yaws.zipWithNext().all { (a, b) -> abs(b - a) <= speed * 0.1 + 0.1 })
        r.assertClean()
    }

    @Test
    fun reconnectStopsFollowing() {
        val r = Rig { 0.0 to 0.0 }
        var done = false
        val why = r.run(5.0) { t -> if (t > 0.5 && !done) { r.reconnect = true; done = true } }
        assertEquals(why.text, StopReason.HEAD_RESET, why.stop)
        assertTrue(why.abnormal)
        r.assertClean()
    }

    @Test
    fun recenterReturnsToFront() {
        val r = Rig { t -> if (t < 0.3) 0.0 to 0.0 else 15.0 to 0.0 }
        r.run(1.5)
        val back = FollowRun(r.c, { false }, {}, {}).recenter()
        assertTrue(back.text, back.text.startsWith("已回中"))
        assertEquals(null, back.stop)
        assertEquals(0.0, r.p.yaw, 1.0)
    }
}

class FollowStopTest : FollowRig() {
    @Test
    fun driftStopsFollowing() {
        // 頭先正常動，之後不動但耳機以每秒 3.5° 漂移
        val r = Rig { t -> (if (t < 1) 8 * sin(maxOf(t, 0.0) * 3) else 8 * sin(3.0) + (t - 1) * 3.5) to 0.0 }
        val why = r.run(10.0)
        assertEquals(why.text, StopReason.HEAD_DRIFT, why.stop)
        assertTrue("漂移造成的轉動要有限：${r.p.yaw}", r.p.yaw < 15)
        r.assertClean()
    }

    @Test
    fun waitsForDriftToEndBeforeStarting() {
        val t0 = monotonic()
        val r = Rig { val s = monotonic() - t0; minOf(s, 5.0) * 3.5 to 0.0 }
        assertEquals("已停止", r.run(0.5).text)
        assertTrue("漂移停止後才開始", r.armedAt!! - t0 > 5.0)
        assertEquals(0.0, r.p.yaw, 1.0)
    }

    @Test
    fun headLossStopsAfterThreeSeconds() {
        val r = Rig { t -> if (t < 1) 0.0 to 0.0 else null }
        val why = r.run(8.0)
        assertTrue(why.text, "耳機資料中斷" in why.text)
        assertEquals(StopReason.HEAD_LOST, why.stop)
        r.assertClean()
    }
}
