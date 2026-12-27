package com.budspov

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import kotlin.math.sin

class HeadFeedTest {
    private class Row(val epoch: Double, val at: Double, val q: Quat)

    private fun recording(name: String) = File("../recordings/$name").readLines().drop(1).map { line ->
        val c = line.split(',')
        Row(c[0].toDouble(), c[1].toLong() / 1e9, Quat.fromRotvec(c[2].toDouble(), c[3].toDouble(), c[4].toDouble()))
    }

    private fun clock(epoch: Double) =
        Instant.ofEpochMilli((epoch * 1000).toLong()).atOffset(ZoneOffset.ofHours(8)).toLocalTime().toString().take(8)

    /** 真機錄到的三段漂移都要抓到，其他時間（包含三次校正動作）都不能誤判。 */
    @Test
    fun findsOnlyTheRecordedDrifts() {
        val d = DriftDetector()
        val hits = recording("20261226_step2_three_calibrations.csv").filter { d.add(it.q, it.at) == true }.map { clock(it.epoch) }
        val real = listOf("11:12:19".."11:12:24", "11:13:41".."11:13:45", "11:16:12".."11:16:22")
        for (r in real) assertTrue("$r", hits.any { it in r })
        assertEquals(emptyList<String>(), hits.filter { h -> real.none { h in it } }.distinct())
        val quiet = DriftDetector()
        assertEquals(0, recording("20261226_三動作.csv").count { quiet.add(it.q, it.at) == true })
    }

    /** 戴著耳機時的漂移（12:04:53 起）只能算一次，不能來回跳動；前面 94 秒含 60°/秒跟隨，不能誤判。 */
    @Test
    fun wornDriftIsReportedOnceWithoutFlicker() {
        val f = HeadFeed()
        var last = false
        val changes = recording("20261226_step6_head_raw.csv").mapNotNull {
            val d = f.add(it.q, it.at, false, it.at).drifting == true
            if (d != last) (clock(it.epoch) to d).also { last = d } else null
        }
        assertEquals(changes.toString(), listOf(true, false), changes.map { it.second })
        assertEquals("12:04:53", changes[0].first)
    }

    @Test
    fun recordedMotionDoesNotLookLikeReset() {
        val f = HeadFeed()
        val resets = recording("20261226_三動作.csv").map { f.add(it.q, it.at, false, it.at).reset }.distinct()
        assertEquals(listOf(0), resets)
    }

    @Test
    fun steadyRotationIsDriftButHeadMotionIsNot() {
        fun drifting(angle: (Double) -> Double): Boolean? {
            val d = DriftDetector()
            var r: Boolean? = null
            for (i in 0..150) r = d.add(trackerQuat(angle(i * 0.04), 0.0), i * 0.04)
            return r
        }
        assertEquals(true, drifting { it * 3 })
        assertEquals(false, drifting { 0.0 })
        assertEquals(false, drifting { it * 30 }) // 真機 16:06:50 等速轉身被誤判
        assertEquals(false, drifting { it * 0.15 }) // 真機戴著不動時的正常慢速漂移
        assertEquals(false, drifting { 20 * sin(it) })
    }

    @Test
    fun jumpsGapsAndReconnectsChangeReset() {
        val f = HeadFeed()
        val still = trackerQuat(0.0, 0.0)
        val a = f.add(still, 0.0, false, 0.0)
        assertNull(a.drifting) // 資料不夠久，還不能開始
        assertEquals(a.reset, f.add(still, 0.5, false, 0.5).reset) // 短暫中斷不算
        val gap = f.add(still, 2.0, false, 2.0)
        assertNotEquals(a.reset, gap.reset)
        val jump = f.add(trackerQuat(40.0, 0.0), 2.04, false, 2.04)
        assertNotEquals(gap.reset, jump.reset)
        val disc = f.add(trackerQuat(40.0, 0.0), 2.08, true, 2.08)
        assertNotEquals(jump.reset, disc.reset)
        f.sensorChanged()
        assertNotEquals(disc.reset, f.add(still, 2.12, false, 2.12).reset)
    }

    @Test
    fun followerRefusesAndStopsOnDrift() {
        val f = Follower(SONY_AXES, FollowSettings())
        val ok = head(0.0, 0.0, 0.0)
        assertTrue("漂移" in f.center(ok.copy(drifting = true), pose(), 0.0)!!)
        assertTrue("穩定" in f.center(ok.copy(drifting = null), pose(), 0.0)!!)
        assertNull(f.center(ok, pose(), 0.0))
        assertNull(f.update(head(1.0, 0.0, 0.05).copy(drifting = true), pose(), 0.05))
        assertFalse(f.armed)
    }

    /** 剛連上就漂移：停下來之前都不算穩定；之後短暫斷訊不用重等，重新連線才要。 */
    @Test
    fun steadyOnlyAfterTheStartupDriftEnds() {
        val f = HeadFeed()
        var t = 0.0
        var angle = 0.0
        fun run(seconds: Double, rate: Double) = repeat((seconds * 25).toInt()) {
            t += 0.04
            angle += rate * 0.04
            f.add(trackerQuat(angle, 0.0), t, false, t)
        }
        run(2.0, 3.4)
        assertFalse(f.steady)
        run(20.0, 3.4)
        assertFalse(f.steady)
        run(6.0, 0.0)
        assertTrue(f.steady)
        t += 0.5
        run(0.2, 0.0)
        assertTrue(f.steady)
        f.sensorChanged()
        assertFalse(f.steady)
    }
}
