package com.budspov.taptest

import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** 旋轉向量（弧度）轉成四元數 w, x, y, z。 */
fun quat(x: Double, y: Double, z: Double): DoubleArray {
    val a = sqrt(x * x + y * y + z * z)
    val k = if (a > 1e-9) sin(a / 2) / a else 0.5
    return doubleArrayOf(cos(a / 2), x * k, y * k, z * k)
}

/** 兩個姿態相差幾度。用弦長計算，角度很小時才準。 */
fun angle(a: DoubleArray, b: DoubleArray): Double {
    var minus = 0.0
    var plus = 0.0
    for (i in 0..3) {
        minus += (a[i] - b[i]) * (a[i] - b[i])
        plus += (a[i] + b[i]) * (a[i] + b[i])
    }
    return Math.toDegrees(4 * asin((sqrt(minOf(minus, plus)) / 2).coerceAtMost(1.0)))
}

/**
 * 每次點按後看 [WINDOW] 秒：頭部資料最長中斷多久、角度最多晃了幾度。時間都是秒。
 * 只算點按之後的中斷；從點按前最後一筆開始算，才不會漏掉「一點就斷」。
 */
class TapStats {
    class Tap(val key: String, val at: Double, val before: DoubleArray?, var lastSample: Double) {
        var gap = 0.0
        var moved = 0.0
        var done = false
        val hadData = before != null && at - lastSample <= FRESH
    }

    val taps = mutableListOf<Tap>()
    private var last: Pair<Double, DoubleArray>? = null

    fun sample(at: Double, q: DoubleArray) {
        for (t in taps) if (!t.done) {
            t.gap = maxOf(t.gap, minOf(at, t.at + WINDOW) - t.lastSample)
            if (at <= t.at + WINDOW) {
                t.lastSample = at
                t.before?.let { t.moved = maxOf(t.moved, angle(it, q)) }
            }
        }
        last = at to q
    }

    fun tap(at: Double, key: String) {
        val l = last
        taps += Tap(key, at, l?.second, l?.first ?: at)
    }

    /** 時間到就結算，回傳剛結算的點按。 */
    fun settle(now: Double): List<Tap> = taps.filter { !it.done && now >= it.at + WINDOW }.onEach {
        it.gap = maxOf(it.gap, it.at + WINDOW - it.lastSample)
        it.done = true
    }

    companion object {
        const val WINDOW = 3.0
        const val FRESH = 0.5
    }
}
