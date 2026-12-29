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

    /** 真機（2026-12-29）：右轉只有 16°、抬頭其實是往左偏，舊版卻顯示校正完成。 */
    @Test fun smallOrSidewaysMovesAreNotAccepted() {
        val c = Calibrator(usual = SONY_AXES)
        perform(c, Triple(16, -1, 0), Triple(8, -1, 0), Triple(-7, 1, 0), Triple(-9, -20, 0), hold = 7.0)
        assertEquals(Calibrator.Step.TURN, c.step)
        assertTrue(c.wrongPose)

        val up = Calibrator(usual = SONY_AXES)
        perform(up, Triple(45, 0, 0), front, Triple(-24, 1, 0), hold = 7.0)
        assertEquals(Calibrator.Step.UP, up.step)
        assertTrue(up.wrongPose)

        val down = Calibrator(usual = SONY_AXES)
        perform(down, Triple(45, 0, 0), front, Triple(0, -25, 0), hold = 7.0)
        assertEquals(Calibrator.Step.UP, down.step)
    }

    @Test fun mustReallyReturnToTheFront() {
        val c = Calibrator(usual = SONY_AXES)
        perform(c, Triple(45, 0, 0), Triple(22, 0, 0), hold = 7.0)
        assertEquals(Calibrator.Step.FRONT_2, c.step)
        assertTrue(c.wrongPose)
        val d = Calibrator(usual = SONY_AXES)
        perform(d, Triple(45, 0, 0), front, Triple(0, 25, 0), Triple(0, -21, 0), hold = 7.0)
        assertEquals(Calibrator.Step.FRONT_3, d.step)
    }

    /** 照提示補足後要能完成，提示也要消失。 */
    @Test fun correctingTheMoveFinishes() {
        val c = Calibrator(usual = SONY_AXES)
        perform(c, Triple(12, 0, 0), Triple(48, 0, 0), Triple(-6, -3, 0), Triple(-24, 0, 0), Triple(5, 22, 0), front, hold = 7.0)
        assertEquals(c.error, Calibrator.Step.DONE, c.step)
        assertFalse(c.wrongPose)
        assertFalse(c.tilt)
        assertTrue(c.axes!!.differenceTo(SONY_AXES)!! < 8)
    }

    /** 真機（2026-12-29）：回正時取到偏掉的正前方，之後抬得再正確也過不了。 */
    @Test fun aBadFrontDoesNotBlockLookingUp() {
        for (bad in listOf(Triple(-15, 0, 0), Triple(15, 0, 0), Triple(0, 11, 0), Triple(-12, 8, 0))) {
            val c = Calibrator(usual = SONY_AXES)
            perform(c, Triple(45, 0, 0), bad, front, Triple(0, 20, 0), front)
            assertEquals("$bad ${c.error}", Calibrator.Step.DONE, c.step)
            assertTrue("$bad", c.axes!!.differenceTo(SONY_AXES)!! < 10)
        }
    }

    /** 正前方取得太高，更新起點也救不回來：要自動退回重取，不能卡住。 */
    @Test fun aFrontThatIsFarTooHighIsTakenAgain() {
        val c = Calibrator(usual = SONY_AXES)
        val up = Triple(0, 20, 0)
        val high = Triple(0, 18, 0)
        perform(c, Triple(45, 0, 0), high, front, up, front, hold = 3.0)
        assertEquals(Calibrator.Step.UP, c.step) // 還沒到重取的時間
        assertTrue(c.wrongPose)
        val d = Calibrator(usual = SONY_AXES)
        perform(d, Triple(45, 0, 0), high, front, up, front, up, front, up, front, front, up, front, hold = 3.0)
        assertEquals(d.error, Calibrator.Step.DONE, d.step)
        assertTrue(d.axes!!.differenceTo(SONY_AXES)!! < 10)
    }

    /** 起點可以更新，但低頭再回正不能算抬頭。 */
    @Test fun returningFromLookingDownIsNotLookingUp() {
        for (down in listOf(-8, -11, -15, -25)) {
            val c = Calibrator(usual = SONY_AXES)
            perform(c, Triple(45, 0, 0), front, Triple(0, down, 0), front, hold = 3.0)
            assertEquals("$down", Calibrator.Step.UP, c.step)
        }
    }

    /** 不認得的耳機：抬頭時又轉頭，不能前進。 */
    @Test fun otherHeadphonesAlsoRejectATurnInsteadOfLookingUp() {
        val c = Calibrator()
        perform(c, Triple(45, 0, 0), front, Triple(-24, 1, 0), hold = 7.0)
        assertEquals(Calibrator.Step.UP, c.step)
        assertTrue(c.wrongPose)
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
