package com.buds2pocket

import kotlin.math.abs

// 雲台姿態解碼、可動範圍與目標角度編碼。移植自 reference-python/buds2pocket/gimbal.py（來源與授權同 Duml.kt）。

object Gimbal {
    // OpenPocketCine 實測的可動範圍（度）。水平 0 = 正前方，正向經過自拍面到 +225。
    const val PAN_MIN = -48.0
    const val PAN_MAX = 225.0
    const val TILT_MIN = -44.0
    const val TILT_MAX = 70.0
    const val GAP_MID = (PAN_MAX + PAN_MIN - 360) / 2
    const val FOLLOW_FAMILY = 2

    /** 10° 雲台測試時，手把傾斜可以改變的角度（度）；超過就停止。跟隨時改用持續修正，見 [heldFrame]。 */
    const val HANDLE_LIMIT = 5.0

    fun modeName(mode: Int) = when (mode) {
        1 -> "FPV 或 FPV-垂直" // 真機切換時兩種都是 1，分不出來
        2 -> "增穩或俯仰鎖定"
        else -> "未知"
    }

    fun wrap(deg: Double): Double {
        val d = (deg + 180).mod(360.0) - 180
        return if (d == -180.0) 180.0 else d
    }

    fun handleMoved(origin: Pose, live: Pose) = abs(wrap(live.handle - origin.handle)) > HANDLE_LIMIT

    /** 把（水平, 俯仰）目標編成指令；不安全就回傳 null。 */
    fun targetFrame(origin: Pose, live: Pose, yaw: Double, pitch: Double, duration: Double = 0.1): Frame? {
        if (!yaw.isFinite() || !pitch.isFinite()) return null
        val y = yaw.coerceIn(PAN_MIN, PAN_MAX)
        if (!origin.inReach || !live.inReach || abs(y - live.yaw) >= 175) return null
        if (handleMoved(origin, live)) return null
        val p = pitch.coerceIn(origin.pitchMin, origin.pitchMax)
        var native = origin.native - (p - origin.pitch)
        if (!live.compact) {
            native = wrap(native)
        } else if (abs(wrap(native - live.native)) > TILT_MAX - TILT_MIN) {
            return null
        }
        return Duml.gimbalTarget(y, native, duration)
    }

    /** 手把傾斜 [handle] 度時，相對地面的俯仰可以到的範圍：地面角度和關節角都不能超出。 */
    fun pitchRange(handle: Double) = maxOf(TILT_MIN, TILT_MIN + handle)..minOf(TILT_MAX, TILT_MAX + handle)

    /**
     * 手持跟隨用。[pitch] 相對地面，[handle] 是目前的手把傾斜，換算成相對手把的指令；超出範圍時停在邊界。
     * 不安全就回傳 null。手把沒有傾斜變化時，結果和 [targetFrame] 相同。
     */
    fun heldFrame(origin: Pose, live: Pose, yaw: Double, pitch: Double, handle: Double, duration: Double = 0.1): Frame? {
        if (!yaw.isFinite() || !pitch.isFinite() || !handle.isFinite()) return null
        val y = yaw.coerceIn(PAN_MIN, PAN_MAX)
        // 手動傾斜時地面角度可能暫時超出，但關節角一定要在可動範圍內（容許一點量測誤差）
        if (live.yaw !in PAN_MIN - SLACK..PAN_MAX + SLACK || live.joint !in TILT_MIN - SLACK..TILT_MAX + SLACK) return null
        if (abs(y - live.yaw) >= 175) return null
        val range = pitchRange(handle)
        if (range.isEmpty()) return null
        var native = origin.native - (pitch.coerceIn(range) - origin.pitch) + wrap(handle - origin.handle)
        if (!live.compact) {
            native = wrap(native)
        } else if (abs(wrap(native - live.native)) > TILT_MAX - TILT_MIN) {
            return null
        }
        return Duml.gimbalTarget(y, native, duration)
    }

    private const val SLACK = 3.0
}

data class Pose(
    /** 展開到 PAN_MIN…PAN_MAX 的水平角。 */
    val yaw: Double,
    /** 往上看為正。 */
    val pitch: Double,
    /** 0x04/0x14 使用的 pitch 座標（水平時約 180°）。 */
    val native: Double,
    /** 49 位元組格式：native 必須連續，不能折回 ±180。 */
    val compact: Boolean,
    val mode: Int?,
    /** 鏡頭相對環境的水平方向（往右為正，度；零點不固定）。沒有這項資料就是 null。 */
    val heading: Double? = null,
) {
    /** 手把相對環境的水平方向：鏡頭的方向扣掉雲台自己轉的部分。真機轉身 90° 再轉回來，會回到原值。 */
    val handleHeading get() = heading?.let { Gimbal.wrap(it - yaw) }

    /** 相對手把的俯仰（關節角）。[pitch] 是相對地面，兩者的差就是手把的傾斜。 */
    val joint get() = Gimbal.wrap(180 - native)
    val handle get() = Gimbal.wrap(pitch - joint)

    /** 同時滿足「相對地面」與「關節角」兩個範圍的俯仰；手把傾斜時會比原本窄。 */
    val pitchMin get() = maxOf(Gimbal.TILT_MIN, Gimbal.TILT_MIN + handle)
    val pitchMax get() = minOf(Gimbal.TILT_MAX, Gimbal.TILT_MAX + handle)

    val inReach get() = yaw in Gimbal.PAN_MIN..Gimbal.PAN_MAX && pitch in Gimbal.TILT_MIN..Gimbal.TILT_MAX &&
        joint in Gimbal.TILT_MIN - 1e-6..Gimbal.TILT_MAX + 1e-6 // 容許浮點誤差

    /** 可以跟隨的模式；49 位元組格式沒有模式欄位，視為可以。 */
    val canFollow get() = mode == null || mode == Gimbal.FOLLOW_FAMILY

    companion object {
        /** 位移 24 起是 4 個 float32 的四元數（w, x, y, z）；長度不是 1 就當作沒有。 */
        private fun heading(p: ByteArray): Double? {
            val b = java.nio.ByteBuffer.wrap(p, 24, 16).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            val (w, x, y, z) = List(4) { b.getFloat().toDouble() }
            if (abs(w * w + x * x + y * y + z * z - 1) > 0.02) return null // NaN 由下一行擋掉
            return Math.toDegrees(kotlin.math.atan2(2 * (w * z + x * y), 1 - 2 * (y * y + z * z))).takeIf { it.isFinite() }
        }

        /** 解析 0x04/0x05 的內容。 */
        fun parse(p: ByteArray): Pose? {
            if (p.size != 49 && p.size != 50) return null
            val y = p.s16(4) / 10.0
            val compact = p.size == 49
            return Pose(
                yaw = if (y < Gimbal.GAP_MID) y + 360 else y,
                pitch = -p.s16(20) / 10.0,
                native = p.s16(0) / 10.0,
                compact = compact,
                mode = if (compact) null else p.u8(6) shr 6,
                heading = heading(p),
            )
        }
    }
}
