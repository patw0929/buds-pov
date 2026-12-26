package com.headpov

import com.headpov.CameraModel.Choice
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
        assertTrue(CameraModel.entries.all { it.verified == (it.range != null) })
        assertEquals(GimbalRange(-48.0..225.0, -44.0..70.0), CameraModel.POCKET_4.range)
    }

    /** App 能連的相機和公開的清單要一致。 */
    @Test
    fun publishedListMatchesVerifiedModels() {
        val cameras = java.io.File("../SUPPORTED_DEVICES.md").readText().substringAfter("## 相機").substringBefore("\n## ")
            .lines().filter { it.startsWith("| ") }.drop(2).map { it.split("|")[1].trim().removePrefix("DJI ") }
        assertEquals(CameraModel.entries.filter { it.verified }.map { it.label }, cameras)
    }

    @Test
    fun aLoneUntestedCameraIsBlocked() {
        for (n in listOf("OsmoPocket4P-1", "OsmoPocket3-1", "OsmoAction5", "DJI ?"))
            assertEquals(Choice.Unsupported(listOf(n)), CameraModel.choose(listOf(n)))
        assertEquals(Choice.Unsupported(emptyList()), CameraModel.choose(emptyList()))
    }

    @Test
    fun picksTheOnlyPocket4() {
        assertEquals(Choice.Use(1), CameraModel.choose(listOf("OsmoPocket4P-1", "OsmoPocket4-2", "OsmoAction5")))
        assertEquals(Choice.Many(listOf("OsmoPocket4-1", "OsmoPocket4-2")), CameraModel.choose(listOf("OsmoPocket4-1", "OsmoPocket4-2")))
    }
}
