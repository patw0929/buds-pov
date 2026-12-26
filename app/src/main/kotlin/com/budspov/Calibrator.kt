package com.budspov

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 三動作校正。每一步都等頭部停穩才自動取樣。
 *
 * 這副耳機回報的角速度永遠是 0，所以「停穩」是看最近 [WINDOW_NS] 內姿態的實際變化，不看角速度。
 */
class Calibrator(private val moveDeg: Double = MOVE_DEG) {
    enum class Step(val prompt: String, val gesture: Boolean) {
        FRONT_1("看正前方，頭不要動", false),
        TURN("往右轉頭約 45°，停住", true),
        FRONT_2("回到正前方，停住", false),
        UP("抬頭約 30°，停住", true),
        FRONT_3("回到正前方，停住", false),
        TILT("右耳靠近右肩約 30°，停住", true),
        FRONT_4("回到正前方，停住", false),
        DONE("校正完成", false),
        FAILED("校正失敗", false),
    }

    var step = Step.FRONT_1
        private set
    var axes: Axes? = null
        private set
    var center: Quat? = null
        private set
    var error: String? = null
        private set
    var issue: GestureIssue? = null
        private set
    val finished get() = step == Step.DONE || step == Step.FAILED

    private class Timed(val ns: Long, val q: Quat)

    private val window = ArrayDeque<Timed>()
    private var stepStart = -1L
    private var moved = false // 這一步裡頭真的動過；耳機自己慢慢漂移不算

    /** 等了很久都沒有頭部動作：耳機可能只送出假的角度（真機看過，和頭怎麼動無關）。 */
    var unresponsive = false
        private set
    private val fronts = mutableListOf<Quat>()
    private val holds = mutableListOf<Quat>()

    /** 右轉時混入的上下角度、抬頭時混入的左右角度，取大的（度）；越小越好。 */
    var leak = 0.0
        private set

    /** 送入一筆姿態；這一步完成時回傳 true。 */
    fun feed(ns: Long, q: Quat): Boolean {
        if (finished) return false
        if (stepStart < 0) stepStart = ns
        window.addLast(Timed(ns, q))
        while (ns - window.first().ns > WINDOW_NS) window.removeFirst()

        if (!moved) moved = window.any { ns - it.ns <= MOVE_NS && it.q.angleTo(q) >= moveDeg }
        unresponsive = step != Step.FRONT_1 && !moved && ns - stepStart > UNRESPONSIVE_NS

        // 第一步多等一下，讓使用者按完按鈕後把視線移到正前方
        val minWait = if (step == Step.FRONT_1) FIRST_WAIT_NS else WINDOW_NS
        if (ns - stepStart < minWait) return false
        if (ns - window.first().ns < WINDOW_NS * 3 / 4) return false
        if (window.any { it.q.angleTo(q) > STILL_DEG }) return false

        if (step != Step.FRONT_1 && !moved) return false
        if (step.gesture) {
            if (fronts.last().angleTo(q) < MIN_GESTURE_DEG) return false
            holds += q
        } else {
            // 要真的從上一個動作回來，才算回正
            if (holds.isNotEmpty()) {
                val gesture = fronts.last().angleTo(holds.last())
                if (holds.last().angleTo(q) < gesture / 2) return false
                if (fronts.last().angleTo(q) > MAX_FRONT_SHIFT_DEG) return false
            }
            fronts += q
        }
        next(ns)
        return true
    }

    fun fail(reason: String, code: GestureIssue = GestureIssue.UNCLEAR) {
        if (finished) return
        issue = code
        error = reason
        step = Step.FAILED
    }

    private fun next(ns: Long) {
        window.clear()
        stepStart = ns
        moved = false
        unresponsive = false
        if (step != Step.FRONT_4) {
            step = Step.entries[step.ordinal + 1]
            return
        }
        try {
            // 人回正時常會偏一點，所以每個動作都取「前、後兩次正前方」的平均
            val moves = holds.mapIndexed { i, hold ->
                val a = (fronts[i].conj() * hold).rotvec()
                val b = (fronts[i + 1].conj() * hold).rotvec()
                Vec((a.x + b.x) / 2, (a.y + b.y) / 2, (a.z + b.z) / 2)
            }
            val result = Axes.fromGestures(moves[0], moves[1], moves[2])
            val zero = Quat(1.0, 0.0, 0.0, 0.0)
            fun look(v: Vec) = result.look(Quat.fromRotvec(v.x / DEG, v.y / DEG, v.z / DEG), zero)
            leak = maxOf(abs(look(moves[0]).up), abs(look(moves[1]).right))
            if (leak > MAX_LEAK_DEG) throw GestureException(GestureIssue.MIXED, "右轉和抬頭的動作不夠單純（偏 ${leak.roundToInt()}°）")
            axes = result
            center = fronts.last()
            step = Step.DONE
        } catch (e: IllegalArgumentException) {
            fail(e.message ?: "動作不清楚", (e as? GestureException)?.issue ?: GestureIssue.UNCLEAR)
        }
    }

    companion object {
        const val WINDOW_NS = 800_000_000L
        const val FIRST_WAIT_NS = 3_000_000_000L
        const val STILL_DEG = 2.0

        /** [MOVE_NS] 內轉這麼多度才算頭在動（每秒 10°）。真機錄到的假資料最多 1.4°。 */
        const val MOVE_DEG = 4.0
        const val MOVE_NS = 400_000_000L
        const val UNRESPONSIVE_NS = 10_000_000_000L
        const val MIN_GESTURE_DEG = 15.0
        const val MAX_FRONT_SHIFT_DEG = 30.0
        const val MAX_LEAK_DEG = 15.0
    }
}
