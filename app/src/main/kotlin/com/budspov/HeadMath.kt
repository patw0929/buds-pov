package com.budspov

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

// 移植自 reference-python/buds2pocket/head.py

const val DEG = 180.0 / PI

data class Vec(val x: Double, val y: Double, val z: Double) {
    operator fun minus(o: Vec) = Vec(x - o.x, y - o.y, z - o.z)
    operator fun times(k: Double) = Vec(x * k, y * k, z * k)
    operator fun unaryMinus() = Vec(-x, -y, -z)
    infix fun dot(o: Vec) = x * o.x + y * o.y + z * o.z
    infix fun cross(o: Vec) = Vec(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
    val norm get() = sqrt(this dot this)
    fun unit(): Vec {
        val n = norm
        require(n >= 1e-9) { "向量長度為零" }
        return this * (1 / n)
    }
}

data class Quat(val w: Double, val x: Double, val y: Double, val z: Double) {
    fun conj() = Quat(w, -x, -y, -z)
    operator fun times(o: Quat) = Quat(
        w * o.w - x * o.x - y * o.y - z * o.z,
        w * o.x + x * o.w + y * o.z - z * o.y,
        w * o.y - x * o.z + y * o.w + z * o.x,
        w * o.z + x * o.y - y * o.x + z * o.w,
    )

    fun rotate(v: Vec): Vec {
        val r = this * Quat(0.0, v.x, v.y, v.z) * conj()
        return Vec(r.x, r.y, r.z)
    }

    /** 旋轉向量（度）。 */
    fun rotvec(): Vec {
        val q = if (w < 0) Quat(-w, -x, -y, -z) else this
        val s = sqrt(q.x * q.x + q.y * q.y + q.z * q.z)
        if (s < 1e-12) return Vec(0.0, 0.0, 0.0)
        return Vec(q.x, q.y, q.z) * (2 * atan2(s, q.w) * DEG / s)
    }

    /** 和另一個姿態相差幾度。 */
    fun angleTo(o: Quat) = (conj() * o).rotvec().norm

    companion object {
        /** 感測器給的旋轉向量（弧度）。 */
        fun fromRotvec(x: Double, y: Double, z: Double): Quat {
            val a = sqrt(x * x + y * y + z * z)
            val k = if (a > 1e-9) sin(a / 2) / a else 0.5
            return Quat(cos(a / 2), x * k, y * k, z * k)
        }
    }
}

/** 校正動作不能用的原因。 */
enum class GestureIssue { TOO_SMALL, MIXED, TILT_MIXED, UNCLEAR }

class GestureException(val issue: GestureIssue, message: String) : IllegalArgumentException(message)

/** 往右、往上的角度（度）。 */
data class Look(val right: Double, val up: Double)

/** 追蹤器座標裡的 右／上 方向，以及四元數是否要取共軛。 */
data class Axes(val right: Vec, val up: Vec, val invert: Boolean) {
    /** 相對於 [q0] 的角度；用鼻尖方向計算，斜看時不會失真。 */
    fun look(q: Quat, q0: Quat): Look {
        val a = if (invert) q.conj() else q
        val b = if (invert) q0.conj() else q0
        val fwd = up cross right
        val v = (b.conj() * a).rotate(fwd)
        val r = v dot right
        val u = v dot up
        val f = v dot fwd
        return Look(atan2(r, f) * DEG, atan2(u, hypot(r, f)) * DEG)
    }

    /** 和另一組軸向相差幾度；左右手性不同時沒有意義，回傳 null。 */
    fun differenceTo(o: Axes): Double? {
        if (invert != o.invert) return null
        val trace = (right dot o.right) + (up dot o.up) + ((up cross right) dot (o.up cross o.right))
        return acos(((trace - 1) / 2).coerceIn(-1.0, 1.0)) * DEG
    }

    companion object {
        /** 已經知道左右手性 [invert] 時，只要右轉和抬頭就能推出座標系。 */
        fun fromTwoGestures(turnRight: Vec, lookUp: Vec, invert: Boolean): Axes {
            val down = turnRight.unit() * if (invert) -1.0 else 1.0
            val r0 = lookUp.unit() * if (invert) -1.0 else 1.0
            if (abs(down dot r0) > 0.6) throw GestureException(GestureIssue.MIXED, "「右轉」和「抬頭」的方向太接近")
            return Axes((r0 - down * (r0 dot down)).unit(), -down, invert)
        }

        /** 三個動作的旋轉向量（右轉、抬頭、右耳靠右肩）推出座標系與左右手性。 */
        fun fromGestures(turnRight: Vec, lookUp: Vec, tiltRight: Vec): Axes {
            for ((name, v) in listOf("右轉" to turnRight, "抬頭" to lookUp, "右傾" to tiltRight)) {
                if (v.norm < 10) throw GestureException(GestureIssue.TOO_SMALL, "「$name」的幅度太小（要大於 10°）")
            }
            val down = turnRight.unit()
            val r0 = lookUp.unit()
            if (abs(down dot r0) > 0.6) throw GestureException(GestureIssue.MIXED, "「右轉」和「抬頭」的方向太接近")
            val r = (r0 - down * (r0 dot down)).unit()
            val up = -down
            val side = tiltRight.unit() dot (up cross r)
            if (abs(side) < 0.5) throw GestureException(GestureIssue.TILT_MIXED, "「右傾」混入太多轉頭或點頭")
            return if (side > 0) Axes(r, up, false) else Axes(-r, down, true)
        }
    }
}
