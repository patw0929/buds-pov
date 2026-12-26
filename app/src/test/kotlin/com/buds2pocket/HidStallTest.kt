package com.buds2pocket

import com.buds2pocket.HidStall.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HidStallTest {
    private val s = HidStall()

    /** 每秒問一次，回傳做了什麼。[data] 為 true 表示資料持續進來。 */
    private fun run(
        from: Int, to: Int, audio: Any? = "LinkBuds", ready: Boolean = true, sensorAt: Double? = 0.0,
        dataAt: Double? = null, data: Boolean = false, busy: Boolean = false,
    ) = (from until to).mapNotNull {
        val now = it.toDouble()
        s.next(now, audio, ready, sensorAt, if (data) now else dataAt, busy).takeIf { r -> r != Step.NONE }?.let { r -> it to r }
    }

    @Test fun reregistersFirstThenRestartsAtMostTwice() {
        assertEquals(listOf(4 to Step.REREGISTER), run(0, 5))
        assertFalse(s.exhausted)
        // 重新註冊後感測器是新的
        assertEquals(listOf(12 to Step.RESTART, 24 to Step.RESTART), run(5, 300, sensorAt = 4.0))
        assertTrue(s.exhausted)
    }

    @Test fun dataStoppingMidwayIsHandled() {
        assertTrue(run(0, 6, data = true).isEmpty())
        assertEquals(listOf(13 to Step.REREGISTER), run(6, 14, dataAt = 5.0))
    }

    @Test fun flowingDataMeansNothingToDo() {
        assertTrue(run(0, 300, data = true).isEmpty())
        assertFalse(s.exhausted)
    }

    @Test fun neverWhileMovingOrDisconnected() {
        assertTrue(run(0, 60, busy = true).isEmpty())
        assertTrue(run(60, 120, sensorAt = null).isEmpty())
        assertTrue(run(120, 180, audio = null).isEmpty())
    }

    @Test fun restartNeedsShizukuButReregisterDoesNot() =
        assertEquals(listOf(4 to Step.REREGISTER), run(0, 100, ready = false))

    @Test fun countStartsOverAfterReconnectOrStableData() {
        assertEquals(3, run(0, 100).size)
        assertEquals(3, run(100, 200, audio = "again", sensorAt = 100.0).size)
        run(200, 231, audio = "again", data = true)
        assertEquals(238 to Step.REREGISTER, run(231, 400, audio = "again", dataAt = 230.0).first())
    }

    @Test fun briefDataDoesNotResetCount() {
        run(0, 100)
        run(100, 110, data = true)
        assertTrue(run(110, 300, dataAt = 109.0).isEmpty())
    }
}
