package com.budspov

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 和 reference-python 的實際輸出逐筆比對；資料由 tools/make_test_vectors.py 產生。 */
class PythonVectorsTest {
    private val rows = javaClass.getResource("/python_vectors.csv")!!.readText().trim().lines().map { it.split(',') }

    @Test
    fun framesAreByteIdentical() {
        val frames = mapOf(
            "pin" to Duml.setPairingPin(), "device_info" to Duml.appDeviceInfo(), "presence" to Duml.appPresence(),
            "gimbal_init" to Duml.gimbalInit(), "subscribe" to Duml.subscribe("cam_status", 0x69DF),
            "live_view" to Duml.liveViewEnable(), "params_get" to Duml.gimbalParamsGet(),
            "tilt_lock" to Duml.gimbalSetTiltLock(1), "speed" to Duml.gimbalSetSpeed(2),
            "recenter" to Duml.gimbalRecenter(), "stop" to Duml.gimbalStop(),
        )
        val want = rows.filter { it[0] == "frame" }.associate { it[1] to it[2] }
        assertEquals(want, frames.mapValues { it.value.encode(0xA123).toHex() })
    }

    @Test
    fun targetsAreByteIdentical() {
        val targets = rows.filter { it[0] == "target" }
        assertEquals(341, targets.size)
        for (r in targets) {
            assertEquals(r.toString(), r[4], Duml.gimbalTarget(r[1].toDouble(), r[2].toDouble(), r[3].toDouble()).payload.toHex())
        }
    }

    @Test
    fun followingIsIdentical() {
        var f = Follower(SONY_AXES, FollowSettings())
        var compact = false
        var updates = 0
        for ((n, r) in rows.withIndex()) {
            fun d(i: Int) = r[i].toDouble()
            when (r[0]) {
                "center" -> {
                    compact = r[11] == "1"
                    f = Follower(SONY_AXES, FollowSettings(d(1), d(2), d(3)), frontIsStart = true)
                    val p = Pose(d(8), d(9), d(10), compact, if (compact) null else 2)
                    assertNull(f.center(HeadInput(Quat(d(4), d(5), d(6), d(7)), 0.0, 0, 0.0), p, 0.0))
                }
                "update" -> {
                    updates++
                    val h = if (r[2] == "1") HeadInput(Quat(d(3), d(4), d(5), d(6)), 0.0, r[7].toInt(), d(8)) else null
                    val p = if (r[9] == "1") Pose(d(10), d(11), d(12), compact, r[13].toIntOrNull()) else null
                    val frame = f.update(h, p, d(1))
                    assertEquals("第 ${n + 1} 行", r[14], frame?.payload?.toHex() ?: "")
                    assertEquals("第 ${n + 1} 行", d(15), f.target.first, 1e-9)
                    assertEquals("第 ${n + 1} 行", d(16), f.target.second, 1e-9)
                    assertEquals("第 ${n + 1} 行", r[17] == "1", f.armed)
                }
            }
        }
        assertEquals(8000, updates)
    }
}
