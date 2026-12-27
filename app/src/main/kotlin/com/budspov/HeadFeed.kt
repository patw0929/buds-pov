package com.budspov

import kotlin.math.sqrt

/**
 * 偵測異常的等速漂移。真機錄音中，耳機剛開始送資料或被快速甩動後，靜止時也會以約 3–4°/秒
 * 穩定轉動數秒。人的動作忽快忽慢，漂移則幾乎等速，所以看 [WINDOW] 秒內每一小段的角速度是否一致。
 */
class DriftDetector {
    private val window = ArrayDeque<Pair<Double, Quat>>()

    /** 平均角速度（度/秒），供記錄使用。 */
    var rate = 0.0
        private set

    private var seenAt: Double? = null // 上次還像漂移的時間；null 代表沒有在漂移

    fun reset() {
        window.clear()
        seenAt = null
    }

    /** 回傳是否在漂移；資料還不到 [WINDOW] 秒時回傳 null。 */
    fun add(q: Quat, at: Double): Boolean? {
        if (window.isNotEmpty() && (at <= window.last().first || at - window.last().first > HeadMotion.MAX_GAP)) reset()
        window.addLast(at to q)
        while (window.size > 2 && at - window[1].first >= WINDOW) window.removeFirst()
        val start = window.first().first
        if (at - start < WINDOW) return null
        val marks = mutableListOf(window.first())
        for (s in window) if (s.first - start >= WINDOW * marks.size / PARTS && marks.size < PARTS) marks += s
        marks += window.last()
        val v = marks.zipWithNext { a, b ->
            val r = (a.second.conj() * b.second).rotvec()
            val dt = b.first - a.first
            if (dt <= 0) return seenAt != null
            Vec(r.x / dt, r.y / dt, r.z / dt)
        }
        val m = Vec(v.sumOf { it.x } / v.size, v.sumOf { it.y } / v.size, v.sumOf { it.z } / v.size)
        rate = sqrt(m.x * m.x + m.y * m.y + m.z * m.z)
        val spread = sqrt(v.sumOf { (it.x - m.x).sq() + (it.y - m.y).sq() + (it.z - m.z).sq() } / v.size)
        // 戴著時頭會輕微晃動，數值會在門檻附近來回；開始後要連續 CLEAR 秒不像漂移才解除
        val limit = if (seenAt == null) MAX_SPREAD else KEEP_SPREAD
        if (rate in MIN_RATE..MAX_RATE && spread <= rate * limit) seenAt = at
        if (seenAt?.let { at - it >= CLEAR } == true) seenAt = null
        return seenAt != null
    }

    private fun Double.sq() = this * this

    companion object {
        const val WINDOW = 3.0
        const val PARTS = 6
        const val MIN_RATE = 1.5

        /** 真機的漂移是每秒 3–4°；更快又等速的是人在轉身，不能當成漂移。 */
        const val MAX_RATE = 8.0

        /** 角速度的不均勻程度。真機錄音：三段漂移最低 0.01–0.09，正常動作最低 0.34。 */
        const val MAX_SPREAD = 0.25
        const val KEEP_SPREAD = 0.5
        const val CLEAR = 1.0
    }
}

/** 把感測器資料變成 [HeadInput]，並判斷座標是否可能已經重設。 */
class HeadFeed {
    private val motion = HeadMotion()
    private val drift = DriftDetector()
    private var last: Pair<Double, Quat>? = null
    private var reset = 0
    val driftRate get() = drift.rate

    /** 這次連上後已經確認過沒有在漂移。剛開始收資料時常會漂移（真機 6 次都是，最長約 36 秒）；短暫斷訊不用重等。 */
    var steady = false
        private set

    /** 感測器消失或重新註冊：座標會歸零。 */
    fun sensorChanged() {
        reset++
        steady = false
        last = null
        motion.reset()
        drift.reset()
    }

    /** [sensorAt] 是感測器時間，用來算速度；[now] 是收到的時間，用來判斷過期。單位都是秒。 */
    fun add(q: Quat, sensorAt: Double, discontinuity: Boolean, now: Double): HeadInput {
        val before = last
        if (discontinuity) {
            sensorChanged()
        } else if (before != null) {
            val dt = sensorAt - before.first
            val angle = before.second.angleTo(q)
            // 中斷太久，或一筆之間跳得比頭能轉的還快：不能假設座標還連續
            if (dt < 0 || dt > MAX_GAP || angle > JUMP && angle / maxOf(dt, 0.03) > JUMP_SPEED) sensorChanged()
        }
        last = sensorAt to q
        val drifting = drift.add(q, sensorAt)
        if (drifting != null) steady = !drifting
        return HeadInput(q, motion.add(q, sensorAt), reset, now, drifting)
    }

    companion object {
        const val MAX_GAP = 1.0
        const val JUMP = 25.0
        const val JUMP_SPEED = 600.0
    }
}
