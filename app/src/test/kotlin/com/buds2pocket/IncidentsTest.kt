package com.buds2pocket

import com.buds2pocket.Incidents.Reason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class IncidentsTest {
    @get:Rule val folder = TemporaryFolder()
    private var t = 1_000_000_000L
    private val dir by lazy { File(folder.root, "incidents") }

    private fun make(max: Long = Incidents.MAX_BYTES) = Incidents(dir, { "v" }, { it.run() }, { t }, max)

    /** 每 100 ms 一筆。 */
    private fun Incidents.run(seconds: Int, name: String) = repeat(seconds * 10) { t += 100; add("raw", "$name$it") }

    private fun files() = dir.listFiles().orEmpty().sortedBy { it.name }

    @Test fun nothingIsWrittenWithoutAnIncident() {
        make().run(300, "a")
        assertFalse(dir.exists())
    }

    @Test fun keepsOneMinuteBeforeAndFifteenSecondsAfter() {
        val x = make()
        x.fact("axes", "abc")
        x.run(120, "a")
        x.trigger(Reason.DRIFT, "rate=3")
        x.run(60, "b")
        val lines = files().single().readLines()
        assertTrue(files().single().name.endsWith("_drift.txt"))
        assertTrue(lines.any { it.endsWith("I/fact: axes abc") })
        assertEquals(600, lines.count { "raw: a" in it }, 2)
        assertEquals(150, lines.count { "raw: b" in it }, 2)
        assertEquals(1, lines.count { "incident: drift rate=3" in it })
        assertEquals(lines.size, lines.toSet().size) // 沒有重複
    }

    private fun assertEquals(want: Int, got: Int, tolerance: Int) = assertTrue("$got", got in want - tolerance..want + tolerance)

    @Test fun pastIsOnDiskImmediately() {
        val x = make()
        x.run(5, "a")
        x.trigger(Reason.CAMERA_LOST, "")
        assertEquals(50, files().single().readLines().count { "raw: a" in it })
    }

    @Test fun laterIncidentsExtendTheSameFileUpToTheLimit() {
        val x = make()
        x.trigger(Reason.DRIFT, "1")
        repeat(30) { x.run(10, "a"); if (t < 1_000_000_000L + 130_000) x.trigger(Reason.STOPPED, "2") }
        val span = files().first().readLines().count { "raw: a" in it } / 10
        assertEquals(120, span, 2)
    }

    @Test fun sameReasonIsNotSavedAgainRightAway() {
        val x = make()
        x.trigger(Reason.NO_DATA, ""); x.run(20, "a")
        x.trigger(Reason.NO_DATA, ""); x.run(20, "a")
        assertEquals(1, files().size)
        x.trigger(Reason.MANUAL, ""); x.run(20, "a") // 使用者按的一定要存
        x.run(60, "a")
        x.trigger(Reason.NO_DATA, "")
        assertEquals(3, files().size)
    }

    @Test fun flushWritesTheTail() {
        val x = make()
        x.trigger(Reason.DRIFT, "")
        t += 100; x.add("raw", "first")
        t += 100; x.add("raw", "tail")
        x.flush()
        assertTrue(files().single().readText().contains("tail"))
    }

    @Test fun fullStopsSavingAndNeverDeletes() {
        dir.mkdirs()
        File(dir, "old.txt").writeText("x".repeat(100))
        val x = make(max = 100)
        x.run(1, "a")
        x.trigger(Reason.DRIFT, ""); x.run(30, "b")
        assertEquals(listOf("old.txt"), files().map { it.name })
        assertEquals(Incidents.FULL, x.problem)
    }

    @Test fun clockGoingBackDoesNotLoseOrFlood() {
        val x = make()
        x.run(10, "a")
        t -= 3_600_000
        x.run(10, "b")
        x.trigger(Reason.DRIFT, ""); x.run(20, "c")
        assertTrue(files().single().readText().contains("raw: b99"))
        t += 7_200_000
        x.run(10, "d")
        assertEquals(1, files().size)
    }
}
