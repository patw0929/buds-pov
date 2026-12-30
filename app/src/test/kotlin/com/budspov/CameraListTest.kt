package com.budspov

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 和 ESP32 版的 core/test/cams.c 測同樣的規則。 */
class CameraListTest {
    private val a = "01:02:03:04:05:06"
    private val b = "01:02:03:04:05:07"

    private fun CameraList.signal(now: Long, n: Int = 0) = rows(now, null)[n].signal

    @Test
    fun keepsTheOrderAndMarksTheLastOne() {
        val l = CameraList()
        l.add(a, "", 0x21, -50, 1000)
        l.add(b, "", 0x20, -80, 1100)
        l.add(a, "", 0x21, -90, 1200)
        val rows = l.rows(1200, b)
        assertEquals(listOf(a, b), rows.map { it.id.address })
        assertEquals(listOf(false, true), rows.map { it.last })
        assertEquals("平滑後是 -60", Signal.MEDIUM, rows[0].signal)
    }

    @Test
    fun signalFadesAndDoesNotFlicker() {
        val l = CameraList()
        l.add(a, "", 0x21, -50, 0)
        assertEquals(Signal.STRONG, l.signal(0))
        repeat(20) { l.add(a, "", 0x21, -62, 100) }
        assertEquals("原本是強，-62 還是強", Signal.STRONG, l.signal(100))
        l.add(b, "", 0x21, -62, 100)
        assertEquals("原本不是強，-62 只算中", Signal.MEDIUM, l.signal(100, 1))
        assertEquals(Signal.STRONG, l.signal(100 + CameraList.GONE_MS))
        assertEquals(Signal.GONE, l.signal(101 + CameraList.GONE_MS))
    }

    @Test
    fun missingNamesAndCodesDoNotEraseEarlierOnes() {
        val l = CameraList()
        l.add(a, "OsmoPocket4-1A2B", null, -50, 0)
        l.add(a, "", 0x21, -50, 1)
        l.add(a, "", null, -50, 2)
        assertEquals(CameraId(a, CameraModel.POCKET_4, "1A2B"), l.id(a))
        assertEquals(CameraModel.Seen("OsmoPocket4-1A2B", 0x21), l.found().single().seen)
    }

    @Test
    fun onlyKnownModelsAreListed() {
        val l = CameraList()
        l.add(a, "OsmoAction5", 0x18, -50, 0)
        l.add(b, "", null, -50, 0)
        assertEquals(emptyList<CameraRow>(), l.rows(0, null))
        assertNull(l.id(a))
        assertEquals("不能連的也要留給錯誤說明", listOf("OsmoAction5", CameraList.UNNAMED), l.found().map { it.seen.name })
    }

    @Test
    fun tagComesOnlyFromDefaultNames() {
        for ((n, t) in listOf("OsmoPocket4-1A2B" to "1A2B", "OsmoPocket3-00ff" to "00ff", "OsmoPocket4P-ABCD" to "ABCD"))
            assertEquals(t, CameraId.tagOf(n))
        for (n in listOf("OsmoPocket4", "OsmoPocket4-1A2", "OsmoPocket4-1A2BC", "OsmoPocket4-14 C", "Home-CAFE", "-1A2B", ""))
            assertEquals(n, "", CameraId.tagOf(n))
        assertEquals("Osmo Pocket 4 · 0506", CameraId(a, CameraModel.POCKET_4).label)
    }
}
