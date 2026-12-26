package com.buds2pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CalibratorTest {
    private fun csv(name: String) = File("../recordings/$name").readLines().drop(1).map { line ->
        val c = line.split(',')
        c[1].toLong() to Quat.fromRotvec(c[2].toDouble(), c[3].toDouble(), c[4].toDouble())
    }

    /** 整段錄音一直重複校正，回傳每一步完成的時間。 */
    private fun steps(rows: List<Pair<Long, Quat>>, moveDeg: Double): List<Pair<Long, Calibrator.Step>> {
        var c = Calibrator(moveDeg)
        val out = mutableListOf<Pair<Long, Calibrator.Step>>()
        for ((ns, q) in rows) {
            if (c.feed(ns, q)) out += ns to c.step
            if (c.finished) c = Calibrator(moveDeg)
        }
        return out
    }

    /** 真機：耳機送出和頭部無關的角度，慢慢滑到固定位置。不能當成動作，而且要提示。 */
    @Test fun frozenEarbudsAreNotAGesture() {
        val lines = File("../recordings/20261226_calibration_stuck.txt").readLines()
        var c = Calibrator()
        var old = Calibrator(0.0)
        var hints = 0
        var oldFooled = false
        for (l in lines) {
            if ("sensor changed" in l) {
                c = Calibrator()
                old = Calibrator(0.0)
            }
            val v = l.substringAfter("buds2raw: ", "").split(',')
            if (v.size < 4) continue
            val q = Quat.fromRotvec(v[1].toDouble(), v[2].toDouble(), v[3].toDouble())
            c.feed(v[0].toLong(), q)
            old.feed(v[0].toLong(), q)
            oldFooled = oldFooled || old.step > Calibrator.Step.TURN
            if (c.unresponsive) hints++
            assertTrue("被當成動作：${c.step}", c.step <= Calibrator.Step.TURN)
        }
        assertTrue(oldFooled) // 舊條件真的會被騙，確認這段錄音測得到問題
        assertTrue(hints > 0)
    }

    /** 真機正常校正：多加的條件不能讓任何一步變慢或過不了。 */
    @Test fun realCalibrationsAreUnchanged() {
        for (name in listOf("20261226_step2_three_calibrations.csv", "20261226_三動作.csv")) {
            val before = steps(csv(name), 0.0)
            println("CAL $name ${before.size} ${before.count { it.second == Calibrator.Step.DONE }}")
            println("CAL new ${steps(csv(name), Calibrator.MOVE_DEG).map { it.second }}")
            assertEquals(before, steps(csv(name), Calibrator.MOVE_DEG))
        }
    }

    @Test fun hintDisappearsOnceTheHeadMoves() {
        val c = Calibrator()
        var t = 0L
        fun hold(right: Double, seconds: Double) = repeat((seconds * 25).toInt()) {
            t += 40_000_000L
            c.feed(t, trackerQuat(right, 0.0))
        }
        hold(0.0, 15.0)
        assertTrue(c.unresponsive)
        for (i in 1..20) hold(i * 2.0, 0.04) // 每秒 50°
        assertFalse(c.unresponsive)
        hold(40.0, 1.5)
        assertEquals(Calibrator.Step.FRONT_2, c.step)
    }
}
