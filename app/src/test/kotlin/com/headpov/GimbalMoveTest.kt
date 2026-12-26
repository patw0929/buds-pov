package com.headpov

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.concurrent.thread

/** 對假相機跑雲台測試：正常流程，以及每一種該停的情況。使用真實時間，所以分成兩個類別同時跑。 */
abstract class GimbalMoveRig {
    private val open = mutableListOf<AutoCloseable>()

    @After
    fun closeAll() = open.asReversed().forEach { it.close() }

    protected class Trace(val p: FakePocket, val run: RunResult, val yaw: List<Double>, val pitch: List<Double>) {
        val result = run.text
        val moves = p.commands.filter { it.isCommand(4, 0x14) }
        val targets = moves.filter { it.payload.u8(6) == 5 }
        fun lastIsStop() = moves.last().payload.contentEquals(Duml.gimbalStop().payload)
    }

    /** [during] 在每次狀態改變時呼叫；可以弄壞假相機，或回傳 true 表示使用者按停止。 */
    protected fun run(setup: (FakePocket) -> Unit = {}, during: (FakePocket, String) -> Boolean = { _, _ -> false }): Trace {
        val p = FakePocket().also { open += it }
        setup(p)
        val c = CameraLink("127.0.0.1", p.port, p.tcpPort).also { open += it }
        c.open(5.0)
        c.waitPose()
        var stop = false
        val yaw = mutableListOf<Double>()
        val pitch = mutableListOf<Double>()
        val m = GimbalMove(c, { stop }, { if (during(p, it)) stop = true }, {
            yaw += p.yaw
            pitch += p.pitch
        }, countdown = 1)
        val r = m.run()
        Thread.sleep(80)
        return Trace(p, r, yaw, pitch)
    }

    protected fun failsWith(why: String, breakIt: (FakePocket) -> Unit) {
        val t = run { p, s ->
            if (s.startsWith("往右")) breakIt(p)
            false
        }
        assertTrue(t.result, why in t.result)
        assertTrue(t.lastIsStop())
        assertEquals(1 to 1, t.p.speed to t.p.tiltLock)
    }
}

class GimbalMoveTest : GimbalMoveRig() {
    @Test
    fun rightThenUpAndBack() {
        val t = run()
        assertTrue(t.result, t.result.startsWith("測試完成"))
        assertEquals(10.0, t.yaw.max(), 1.0)
        assertEquals(10.0, t.pitch.max(), 1.0)
        assertTrue(t.yaw.min() > -1 && t.pitch.min() > -1)
        assertEquals(0.0, t.p.yaw, 0.5)
        assertEquals(0.0, t.p.pitch, 0.5)
        // 每個目標之間不超過 30°/秒（容許排程誤差）
        val yaws = t.targets.map { it.payload.s16(0) / 10.0 }
        assertTrue(yaws.zipWithNext().all { (a, b) -> kotlin.math.abs(a - b) <= 30 * 0.15 })
        assertTrue(t.lastIsStop())
        assertEquals("設定要還原", 1 to 1, t.p.speed to t.p.tiltLock)
        assertEquals(0, t.p.rejected)
    }

    @Test
    fun userStopsMidway() {
        val t = run { _, s ->
            if (s.startsWith("往右")) thread { Thread.sleep(150) }.join()
            s.startsWith("往右")
        }
        assertTrue(t.result, "使用者停止" in t.result)
        assertTrue(t.yaw.isEmpty() || t.yaw.max() < 9)
        assertTrue(t.lastIsStop())
        assertEquals(1 to 1, t.p.speed to t.p.tiltLock)
    }

    @Test
    fun poseLossStops() = failsWith("姿態中斷") { it.push = false }

    @Test
    fun refusesWithoutChangingAnything() {
        val t = run({ it.mode = 1 })
        assertTrue(t.result, "FPV" in t.result)
        assertTrue(t.targets.isEmpty())
        assertFalse(t.p.commands.any { it.isCommand(4, 0x50) })
    }
}

class GimbalMoveFaultTest : GimbalMoveRig() {
    @Test
    fun modeChangeStops() = failsWith("FPV") { it.mode = 1 }

    @Test
    fun handleTiltStops() = failsWith("手把") { it.handle = 12.0 }

    @Test
    fun wrongDirectionStops() = failsWith("預期方向") { it.reversed = true }

    @Test
    fun unreadableSettingsAreNotChanged() {
        val t = run({ it.answerParams = false })
        assertTrue(t.result, t.result.startsWith("測試完成"))
        assertFalse(t.p.commands.any { it.isCommand(4, 0x50) && it.payload.u8(0) == 0 })
    }
}
