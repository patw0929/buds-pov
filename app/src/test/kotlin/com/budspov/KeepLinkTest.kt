package com.budspov

import com.budspov.CameraSession.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeepLinkTest {
    @Test
    fun oneBackPressNeverLeaves() {
        val g = BackGuard()
        assertFalse(g.press(1_000))
        assertFalse("隔太久要重新算", g.press(3_001))
        assertTrue(g.press(5_001))
        assertFalse("離開後回來要重新按兩次", g.press(5_002))
    }

    @Test
    fun linkIsKeptForThreeMinutesOnly() {
        assertFalse(KeepLink.over(0, 0, State.CONNECTED))
        assertFalse(KeepLink.over(0, 179_999, State.CONNECTING))
        assertTrue(KeepLink.over(0, 180_000, State.CONNECTED))
        assertTrue(KeepLink.over(0, 0, State.ENDED))
        assertTrue(KeepLink.over(0, 0, null))
    }

    @Test
    fun comingBackWithinTimeCanStartAgainWithoutCalibration() {
        val i = UiInput(
            camera = CameraStatus(State.CONNECTED, CameraStage.CONNECTED), pose = PoseStatus(true, true), calibrated = true,
            last = LastRun(CameraSession.Job.FOLLOW, RunResult(StopReason.LEFT_APP, "")),
        )
        assertEquals(Act.START, (UiMapper.map(i) as Screen.Stopped).main.act)
    }
}
