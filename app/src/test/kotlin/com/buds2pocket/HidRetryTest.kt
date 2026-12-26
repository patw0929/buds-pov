package com.buds2pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HidRetryTest {
    private val r = HidRetry()

    /** 每秒問一次，回傳要求補接的時間。 */
    private fun run(
        from: Int, to: Int, audio: Any? = "LinkBuds", ready: Boolean = true, sensor: Boolean = false, busy: Boolean = false,
    ) = (from until to).filter { r.due(it.toDouble(), audio, ready, sensor, busy) }

    @Test fun waitsThenTriesAtMostThreeTimes() = assertEquals(listOf(3, 15, 27), run(0, 300))

    @Test fun systemConnectingByItselfNeedsNothing() {
        assertTrue(run(0, 2).isEmpty())
        assertTrue(run(2, 100, sensor = true).isEmpty())
    }

    @Test fun reconnectingHeadphonesStartsOver() {
        assertEquals(3, run(0, 100).size)
        assertTrue(run(100, 102, audio = null).isEmpty())
        assertEquals(listOf(105, 117, 129), run(102, 300))
    }

    @Test fun giveUpLastsUntilReconnected() {
        assertEquals(listOf(3), run(0, 4))
        r.giveUp()
        assertTrue(run(4, 100).isEmpty())
        run(100, 101, audio = null)
        assertEquals(104, run(101, 110).first())
    }

    @Test fun switchingHeadphonesStartsOver() {
        assertEquals(listOf(3), run(0, 4, audio = "iQOO"))
        r.giveUp()
        assertTrue(run(4, 50, audio = "iQOO").isEmpty())
        assertEquals(listOf(53, 65, 77), run(50, 200))
    }

    @Test fun neverWhileMovingOrLocked() {
        assertTrue(run(0, 50, busy = true).isEmpty())
        assertTrue(run(50, 100, ready = false).isEmpty())
        assertTrue(run(100, 150, audio = null).isEmpty())
        assertFalse(r.due(150.0, audio = "LinkBuds", ready = true, sensor = false, busy = false))
    }

    @Test fun flappingSensorDoesNotRetryForever() {
        var tries = 0
        for (i in 0 until 60) { // 每 20 秒只出現 5 秒
            tries += run(i * 20, i * 20 + 15).size
            run(i * 20 + 15, i * 20 + 20, sensor = true)
        }
        assertEquals(HidRetry.MAX, tries)
    }

    @Test fun stableSensorResetsCount() {
        run(0, 100)
        run(100, 131, sensor = true)
        assertEquals(listOf(134, 146, 158), run(131, 300))
    }
}
