package com.budspov.taptest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TapStatsTest {
    private val still = quat(0.0, 0.0, 0.0)

    private fun run(tapAt: Double, silent: ClosedFloatingPointRange<Double>?): TapStats.Tap {
        val s = TapStats()
        var tapped = false
        for (i in 0..250) {
            val t = i * 0.04
            if (!tapped && t > tapAt) { s.tap(tapAt, "X"); tapped = true }
            if (silent == null || t !in silent) s.sample(t, still)
        }
        assertEquals(1, s.settle(10.0).size)
        assertEquals(0, s.settle(10.0).size)
        return s.taps.single()
    }

    @Test
    fun steadyDataHasNoGap() = assertEquals(0.04, run(2.0, null).gap, 0.021)

    @Test
    fun dataThatStopsAtTheTapIsCounted() = assertEquals(1.0, run(2.0, 2.0..2.95).gap, 0.05)

    @Test
    fun dataThatNeverReturnsFillsTheWindow() = assertEquals(TapStats.WINDOW, run(2.0, 2.0..99.0).gap, 0.05)

    @Test
    fun tapWithoutDataIsMarked() {
        val s = TapStats()
        s.tap(1.0, "X")
        assertFalse(s.taps.single().hadData)
        s.sample(5.0, still)
        s.tap(5.1, "X")
        assertTrue(s.taps.last().hadData)
    }

    @Test
    fun angleIsAccurate() {
        assertEquals(1.0, angle(still, quat(Math.toRadians(1.0), 0.0, 0.0)), 1e-6)
        assertEquals(90.0, angle(still, quat(0.0, Math.toRadians(90.0), 0.0)), 1e-6)
    }
}
