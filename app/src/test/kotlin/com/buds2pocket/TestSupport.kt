package com.buds2pocket

import kotlin.math.cos
import kotlin.math.sin

/** sony-head-tracker 預設軸對應（reference-python 的 Axes()），只用在移植過來的測試。 */
val SONY_AXES = Axes(Vec(0.0, -1.0, 0.0), Vec(0.0, 0.0, -1.0), true)
val IDENTITY = Quat(1.0, 0.0, 0.0, 0.0)

/** 移植自 sim.py：頭部往右／往上／右傾時，追蹤器會輸出的四元數。 */
fun trackerQuat(right: Double, up: Double, roll: Double = 0.0): Quat {
    fun c(d: Double) = cos(d / DEG / 2)
    fun s(d: Double) = sin(d / DEG / 2)
    return (Quat(c(right), 0.0, 0.0, s(right)) * Quat(c(-up), 0.0, s(-up), 0.0) * Quat(c(-roll), s(-roll), 0.0, 0.0)).conj()
}

fun pose(yaw: Double = 0.0, pitch: Double = 0.0, mode: Int? = 2) =
    Pose(yaw, pitch, Gimbal.wrap(180 - pitch), false, mode)

fun head(right: Double, up: Double, at: Double, speed: Double? = 0.0, reset: Int = 0) =
    HeadInput(trackerQuat(right, up), speed, reset, at)
