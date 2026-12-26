package com.buds2pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class HeadMathTest {
    private fun check(right: Double, up: Double, l: Look, tol: Double = 0.01) {
        assertEquals(right, l.right, tol)
        assertEquals(up, l.up, tol)
    }

    /** 期望值由 sony-head-tracker 的 OrientationFilter 實際執行得到。 */
    @Test
    fun lookFromRealTrackerOutput() {
        val sony = listOf(
            listOf(-30.0, 0.0, 0.0) to Quat(0.965925826, 0.0, 0.0, 0.258819045),
            listOf(0.0, 20.0, 0.0) to Quat(0.984807753, 0.0, 0.173648178, 0.0),
            listOf(0.0, 0.0, 15.0) to Quat(0.991444861, 0.130526192, 0.0, 0.0),
            listOf(-45.0, 30.0, 0.0) to Quat(0.892399101, 0.099045761, 0.239117618, 0.369643811),
            listOf(60.0, -25.0, 0.0) to Quat(0.845497144, 0.108219807, -0.187442204, -0.488148004),
            listOf(-40.0, 20.0, 15.0) to Quat(0.909747407, 0.179674177, 0.117815553, 0.355241242),
        )
        for ((m, q) in sony) {
            check(m[0], m[1], SONY_AXES.look(q, IDENTITY)) // 傾斜不影響視線
            assertEquals(0.0, trackerQuat(m[0], m[1], m[2]).angleTo(q), 1e-4)
        }
    }

    @Test
    fun gesturesFindAxesInAnyMapping() {
        val g = listOf(trackerQuat(30.0, 0.0), trackerQuat(0.0, 20.0), trackerQuat(0.0, 0.0, 20.0))
        val a = Axes.fromGestures(g[0].rotvec(), g[1].rotvec(), g[2].rotvec())
        assertTrue(a.invert)
        check(40.0, 25.0, a.look(trackerQuat(40.0, 25.0), IDENTITY))
        // 沒有鏡射的來源（直接給實際旋轉）也要正確
        val b = Axes.fromGestures(g[0].conj().rotvec(), g[1].conj().rotvec(), g[2].conj().rotvec())
        assertFalse(b.invert)
        check(40.0, 25.0, b.look(trackerQuat(40.0, 25.0).conj(), IDENTITY))
        assertThrows(IllegalArgumentException::class.java) {
            Axes.fromGestures(g[0].rotvec(), g[0].rotvec(), g[2].rotvec())
        }
    }

    /** 真機錄音：第 2 步的三次校正都要成功，轉速也要能分辨動與不動。 */
    @Test
    fun recordedCalibrationsSucceed() {
        val rows = File("../recordings/20261226_step2_three_calibrations.csv").readLines().drop(1).map { it.split(',') }
        fun samples(from: String, seconds: Double): List<Pair<Long, Quat>> {
            val t = java.time.LocalDateTime.parse("2026-12-26T$from").toEpochSecond(java.time.ZoneOffset.ofHours(8)).toDouble()
            return rows.filter { it[0].toDouble() in t..t + seconds }
                .map { it[1].toLong() to Quat.fromRotvec(it[2].toDouble(), it[3].toDouble(), it[4].toDouble()) }
        }
        for (from in listOf("11:12:18", "11:14:04", "11:14:58")) {
            val c = Calibrator()
            for ((ns, q) in samples(from, 25.0)) c.feed(ns, q)
            assertEquals("$from ${c.error}", Calibrator.Step.DONE, c.step)
            assertFalse(c.axes!!.invert)
        }
    }
}
