package com.budspov

import com.budspov.HidStall.Step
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
        // 重新註冊後感測器是新的
        assertEquals(listOf(12 to Step.RESTART, 24 to Step.RESTART), run(5, 300, sensorAt = 4.0))
    }

    @Test fun dataStoppingMidwayIsHandled() {
        assertTrue(run(0, 6, data = true).isEmpty())
        assertEquals(listOf(13 to Step.REREGISTER), run(6, 14, dataAt = 5.0))
    }

    @Test fun flowingDataMeansNothingToDo() {
        assertTrue(run(0, 300, data = true).isEmpty())
        assertFalse(s.remind)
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

    @Test fun remindsAfterTenSecondsAndKeepsRetrying() {
        run(0, 5)
        run(5, 10, sensorAt = 4.0)
        assertFalse(s.remind)
        // 重新註冊後感測器是新的，但不能重新計時
        assertEquals(listOf(12 to Step.RESTART, 24 to Step.RESTART), run(10, 60, sensorAt = 4.0))
        assertTrue(s.remind)
    }

    @Test fun reminderCountsFromTheLastData() {
        run(0, 6, data = true)
        run(6, 15, dataAt = 5.0)
        assertFalse(s.remind)
        run(15, 16, dataAt = 5.0)
        assertTrue(s.remind)
    }

    @Test fun reminderStaysWhileTheSensorIsBrieflyGone() {
        run(0, 13)
        run(13, 15, sensorAt = null)
        assertTrue(s.remind)
    }

    @Test fun reminderEndsWithDataOrInTheCase() {
        run(0, 20)
        run(20, 21, data = true)
        assertFalse(s.remind)
        run(21, 40, dataAt = 20.0)
        assertTrue(s.remind)
        run(40, 41, audio = null, sensorAt = null)
        assertFalse(s.remind)
        run(41, 50, audio = "again", sensorAt = 41.0)
        assertFalse(s.remind)
    }

    @Test fun noReminderBeforeTheSensorAppears() {
        run(0, 60, sensorAt = null)
        assertFalse(s.remind)
    }
}
