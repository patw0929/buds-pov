package com.budspov

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PrefsTest {
    @Test
    fun defaultsMatchTheBehaviourBeforePrefsExisted() {
        assertEquals(FollowSettings(maxSpeed = 60.0), Prefs().followSettings())
        assertEquals(Prefs(), Prefs.from(emptyMap<String, Any>()))
    }

    @Test
    fun survivesSaving() {
        val p = Prefs(ThemeMode.LIGHT, SpeedLimit.FASTEST, Smoothness.STEADY, Gain.HIGHEST, true, true, StopMode.TAP, false, false)
        assertEquals(p, Prefs.from(p.toMap()))
    }

    @Test
    fun badValuesFallBackToDefaults() {
        val bad = mapOf("follow_speed" to "WARP", "gain_preset" to 9, "invert_pan" to "yes", "stop_mode" to null, "axes" to "1,2,3")
        assertEquals(Prefs(), Prefs.from(bad))
    }

    @Test
    fun staysInsideTheAgreedLimits() {
        for (s in SpeedLimit.entries) for (g in Gain.entries) for (m in Smoothness.entries) for (inv in listOf(true, false)) {
            val f = Prefs(speed = s, gain = g, smooth = m, invertPan = inv, invertTilt = inv).followSettings()
            assertTrue(f.maxSpeed in 30.0..120.0 && abs(f.panGain) <= 1.5 && abs(f.tiltGain) <= 1.5)
            // 手把的平滑時間不開放調整
            assertEquals(FollowSettings().handleTau to FollowSettings().turnTau, f.handleTau to f.turnTau)
        }
    }

    @Test
    fun remembersTheCamera() {
        val saved = mapOf("camera_address" to "00:11:22:33:44:55", "camera_model" to "POCKET_4", "camera_tag" to "1A2B")
        assertEquals(CameraId("00:11:22:33:44:55", CameraModel.POCKET_4, "1A2B"), PrefsStore.cameraFrom(saved))
        assertEquals(null, PrefsStore.cameraFrom(emptyMap<String, Any>()))
        assertEquals(null, PrefsStore.cameraFrom(saved + ("camera_model" to "POCKET_9")))
        assertEquals(null, PrefsStore.cameraFrom(saved + ("camera_address" to 3)))
    }

    @Test
    fun lockedWhileTheGimbalMoves() {
        for (j in CameraSession.Job.entries) assertEquals(j == CameraSession.Job.NONE, Prefs.canEdit(j))
    }

    /** 反轉和 1.5 倍靈敏度也要遵守限速和可動範圍。 */
    @Test
    fun invertAndGainKeepTheSafetyLimits() {
        for (inv in listOf(false, true)) {
            val f = Follower(SONY_AXES, Prefs(speed = SpeedLimit.FASTEST, gain = Gain.HIGHEST, invertPan = inv, invertTilt = inv).followSettings())
            assertEquals(null, f.center(head(0.0, 0.0, 0.0), pose(), 0.0))
            var t = 0.0
            repeat(200) {
                t += .05
                val before = f.target
                f.update(head(80.0, 60.0, t), pose(f.target.first, f.target.second), t)
                assertTrue(kotlin.math.hypot(f.target.first - before.first, f.target.second - before.second) <= 120 * .05 + 1e-6)
                assertTrue(f.target.first in Gimbal.PAN_MIN..Gimbal.PAN_MAX && f.target.second in Gimbal.TILT_MIN..Gimbal.TILT_MAX)
            }
            assertTrue(f.armed)
            assertEquals(if (inv) Gimbal.PAN_MIN else 120.0, f.target.first, 2.0)
            assertEquals(if (inv) Gimbal.TILT_MIN else Gimbal.TILT_MAX, f.target.second, 1.0)
        }
        assertFalse(Prefs().invertPan)
    }
}
