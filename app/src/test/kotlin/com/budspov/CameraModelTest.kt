package com.budspov

import com.budspov.CameraModel.Choice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraModelTest {
    @Test
    fun recognisesModels() {
        for (n in listOf("OsmoPocket4", "OsmoPocket4-1A2B", "Osmo Pocket 4", "DJI Osmo Pocket 4_77", "OSMOPOCKET4-P12"))
            assertEquals(n, CameraModel.POCKET_4, CameraModel.of(n))
        for (n in listOf("OsmoPocket4P-1A2B", "Osmo Pocket 4 Pro", "Osmo Pocket 4P", "OsmoPocket4-Pro", "Osmo Pocket 4 Pro-99"))
            assertEquals(n, CameraModel.POCKET_4P, CameraModel.of(n))
        assertEquals(CameraModel.POCKET_3, CameraModel.of("OsmoPocket3-1234"))
        for (n in listOf("OsmoAction5", "OsmoPocket42", "OsmoPocket4X", "OsmoPocket", "Pat's camera", "DJI ?", ""))
            assertNull(n, CameraModel.of(n))
    }

    @Test
    fun onlyPocket4IsVerified() {
        assertEquals(listOf(CameraModel.POCKET_4), CameraModel.entries.filter { it.verified })
        assertTrue(CameraModel.entries.all { it.range == GimbalRange(-48.0..225.0, -44.0..70.0) })
    }

    /** 測試過的相機和公開的清單要一致。 */
    @Test
    fun publishedListMatchesVerifiedModels() {
        val cameras = java.io.File("../SUPPORTED_DEVICES.md").readText().substringAfter("## 相機").substringBefore("\n## ")
            .lines().filter { it.startsWith("| ") }.drop(2).map { it.split("|")[1].trim().removePrefix("DJI ") }
        assertEquals(CameraModel.entries.filter { it.verified }.map { it.label }, cameras)
    }

    private fun seen(name: String, code: Int? = null) = CameraModel.Seen(name, code)

    @Test
    fun theCodeWinsOverTheName() {
        assertEquals(CameraModel.POCKET_4, CameraModel.of(seen("Pat's camera", 0x21)))
        assertEquals(CameraModel.POCKET_4P, CameraModel.of(seen("OsmoPocket4", 0x22)))
        assertEquals(CameraModel.POCKET_3, CameraModel.of(seen("OsmoPocket4", 0x20)))
        assertNull("別的機型改名成 Pocket 4 也不能連", CameraModel.of(seen("OsmoPocket4", 0x18)))
        assertEquals("沒有代碼才看名稱", CameraModel.POCKET_3, CameraModel.of(seen("OsmoPocket3-1")))
        assertNull(CameraModel.of(seen("Pat's camera")))
    }

    @Test
    fun readsTheCodeFromTheAdvertisement() {
        fun hex(s: String) = s.split(" ").map { it.toInt(16).toByte() }.toByteArray()
        assertEquals(0x20, BleAdvert.modelCode(hex("20 00 01 02")))
        // 新格式：前兩個位元組是 0，產品類型在第 10–11 個
        assertEquals(0x21, BleAdvert.modelCode(hex("00 00 00 00 00 04 00 00 00 00 DB 00")))
        assertEquals(0x22, BleAdvert.modelCode(hex("00 00 00 00 00 04 00 00 00 00 DA 00 01")))
        assertEquals(0x20, BleAdvert.modelCode(hex("00 00 00 00 00 04 00 00 00 00 91 00")))
        val other = BleAdvert.modelCode(hex("00 00 00 00 00 04 00 00 00 00 21 00"))
        assertNull("產品類型 0x21 不是機型代碼 0x21", CameraModel.of(seen("OsmoPocket4", other)))
        for (p in listOf(ByteArray(0), hex("21"), hex("00 00"), hex("00 00 00 00 00 04 00 00 00 00 DB"), ByteArray(12)))
            assertNull(BleAdvert.modelCode(p))
    }

    @Test
    fun unknownCamerasAreBlocked() {
        for (n in listOf("OsmoAction5", "DJI ?"))
            assertEquals(Choice.Unsupported(listOf(n)), CameraModel.choose(listOf(seen(n))))
        assertEquals(Choice.Unsupported(emptyList()), CameraModel.choose(emptyList()))
    }

    @Test
    fun picksTheOnlyUsableCamera() {
        assertEquals(Choice.Use(0), CameraModel.choose(listOf(seen("OsmoPocket3-1"))))
        assertEquals(Choice.Use(1), CameraModel.choose(listOf(seen("OsmoAction5"), seen("Pat", 0x21))))
        assertEquals(Choice.Many(listOf("OsmoPocket4P-1", "Pat")), CameraModel.choose(listOf(seen("OsmoPocket4P-1"), seen("Pat", 0x21))))
    }
}
