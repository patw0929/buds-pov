package com.budspov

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

    private val usual = Calibrator.usualFor("LinkBuds S")!!

    /** 真機錄音：省掉歪頭，結果要和做完三個動作的完全一樣。 */
    @Test fun linkBudsSkipTheTiltWithTheSameResult() {
        val name = "20261226_step2_three_calibrations.csv"
        val epochs = File("../recordings/$name").readLines().drop(1).map { it.substringBefore(',').toDouble() }
        val rows = csv(name)
        // 三次校正真正開始的時間（11:12:18、11:14:04、11:14:58）；中間還有別的動作，不能從頭接著重播
        for (start in listOf(1798254738.0, 1798254844.0, 1798254898.0)) {
            val full = Calibrator()
            val short = Calibrator(usual = usual)
            for (i in rows.indices) {
                if (epochs[i] < start || epochs[i] > start + 25) continue
                if (!full.finished) full.feed(rows[i].first, rows[i].second)
                if (!short.finished) short.feed(rows[i].first, rows[i].second)
            }
            assertEquals("$start", Calibrator.Step.DONE, full.step)
            assertEquals("$start", Calibrator.Step.DONE, short.step)
            assertFalse(short.tilt)
            assertEquals(0.0, short.axes!!.differenceTo(full.axes!!)!!, 1e-3)
        }
    }

    @Test fun otherHeadphonesStillNeedTheTilt() {
        for (n in listOf(null, "", "WF-1000XM5")) assertEquals(null, Calibrator.usualFor(n))
        assertTrue(Calibrator().tilt)
    }

    /** 依序停在這些角度（右, 上, 右傾），每次移動 0.6 秒、停 [hold] 秒。 */
    private fun perform(c: Calibrator, vararg poses: Triple<Int, Int, Int>, hold: Double = 1.5) {
        var t = 0L
        var at = Triple(0, 0, 0)
        fun feed(r: Double, u: Double, l: Double) {
            t += 40_000_000L
            c.feed(t, trackerQuat(r, u, l))
        }
        repeat(100) { feed(0.0, 0.0, 0.0) }
        for (p in poses) {
            for (i in 1..15) {
                val k = i / 15.0
                feed(at.first + (p.first - at.first) * k, at.second + (p.second - at.second) * k, at.third + (p.third - at.third) * k)
            }
            repeat((hold * 25).toInt()) { feed(p.first.toDouble(), p.second.toDouble(), p.third.toDouble()) }
            at = p
        }
    }

    private val front = Triple(0, 0, 0)

    @Test fun twoMovesAreEnoughWhenTheAxesAreKnown() {
        val c = Calibrator(usual = SONY_AXES)
        perform(c, Triple(45, 0, 0), front, Triple(0, 30, 0), front)
        assertEquals(c.error, Calibrator.Step.DONE, c.step)
        assertTrue(c.axes!!.differenceTo(SONY_AXES)!! < 1)
    }

    /** 左右轉反時不能直接採用：要補做歪頭，然後判定失敗。 */
    @Test fun turningTheWrongWayIsCaught() {
        val c = Calibrator(usual = SONY_AXES)
        perform(c, Triple(-45, 0, 0), front, Triple(0, 30, 0), front)
        assertEquals(Calibrator.Step.TILT, c.step)
        assertTrue(c.tilt)
        assertEquals(null, c.axes)
        val d = Calibrator(usual = SONY_AXES)
        perform(d, Triple(-45, 0, 0), front, Triple(0, 30, 0), front, Triple(0, 0, 30), front)
        assertEquals(Calibrator.Step.FAILED, d.step)
        assertEquals(null, d.axes)
    }

    /** 戴法和平常差很多：補做歪頭後仍然可以用。 */
    @Test fun unusualFitFallsBackToThreeMoves() {
        val odd = Axes(SONY_AXES.up, -SONY_AXES.right, true) // 繞著前方轉 90°
        val c = Calibrator(usual = odd)
        perform(c, Triple(45, 0, 0), front, Triple(0, 30, 0), front, Triple(0, 0, 30), front)
        assertEquals(c.error, Calibrator.Step.DONE, c.step)
        assertTrue(c.axes!!.differenceTo(SONY_AXES)!! < 1)
    }

    @Test fun waitsWhileDriftingOrUnknown() {
        val c = Calibrator()
        var t = 0L
        fun still(drifting: Boolean?) = repeat(125) {
            t += 40_000_000L
            c.feed(t, IDENTITY, drifting)
        }
        still(null)
        assertEquals(Calibrator.Step.FRONT_1, c.step)
        still(true)
        assertEquals(Calibrator.Step.FRONT_1, c.step)
        still(false)
        assertEquals(Calibrator.Step.TURN, c.step)
    }
}
