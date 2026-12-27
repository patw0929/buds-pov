package com.budspov

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 三動作校正。每一步都等頭部停穩才自動取樣。
 *
 * 這副耳機回報的角速度永遠是 0，所以「停穩」是看最近 [WINDOW_NS] 內姿態的實際變化，不看角速度。
 *
 * [usual] 是這款耳機平常的軸向，左右手性也已經知道；給了就省掉「右耳靠右肩」。
 * 算出來和平常差太多時（轉錯邊、戴法不同）不能直接採用，會自動補做那個動作。
 */
class Calibrator(private val moveDeg: Double = MOVE_DEG, private val usual: Axes? = null) {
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

    /** 這次要不要做「右耳靠右肩」。 */
    var tilt = usual == null
        private set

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

    /**
     * 送入一筆姿態；這一步完成時回傳 true。[drifting] 見 [HeadInput.drifting]：
     * 漂移時不取樣；第一步還要等到確定沒有在漂移，因為剛開始收資料時常會漂移。
     */
    fun feed(ns: Long, q: Quat, drifting: Boolean? = false): Boolean {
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

        if (drifting == true || drifting == null && step == Step.FRONT_1) return false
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
        if (step == Step.FRONT_3 && !tilt) {
            if (finishWithoutTilt()) return
            tilt = true
        }
        if (step != Step.FRONT_4) {
            step = Step.entries[step.ordinal + 1]
            return
        }
        finish()
    }

    /** 每個動作的旋轉向量。人回正時常會偏一點，所以取「前、後兩次正前方」的平均。 */
    private fun moves() = holds.mapIndexed { i, hold ->
        val a = (fronts[i].conj() * hold).rotvec()
        val b = (fronts[i + 1].conj() * hold).rotvec()
        Vec((a.x + b.x) / 2, (a.y + b.y) / 2, (a.z + b.z) / 2)
    }

    /** 右轉時混入的上下角度、抬頭時混入的左右角度，取大的。 */
    private fun leakOf(a: Axes, moves: List<Vec>): Double {
        val zero = Quat(1.0, 0.0, 0.0, 0.0)
        fun look(v: Vec) = a.look(Quat.fromRotvec(v.x / DEG, v.y / DEG, v.z / DEG), zero)
        return maxOf(abs(look(moves[0]).up), abs(look(moves[1]).right))
    }

    private fun finishWithoutTilt(): Boolean {
        val moves = moves()
        val result = try {
            Axes.fromTwoGestures(moves[0], moves[1], usual!!.invert)
        } catch (_: IllegalArgumentException) {
            return false
        }
        val difference = usual.differenceTo(result) ?: return false
        val l = leakOf(result, moves)
        if (difference > MAX_UNUSUAL_DEG || l > MAX_LEAK_DEG) return false
        leak = l
        axes = result
        center = fronts.last()
        step = Step.DONE
        return true
    }

    private fun finish() {
        try {
            val moves = moves()
            val result = Axes.fromGestures(moves[0], moves[1], moves[2])
            // 手性是耳機固定的，算出相反的結果代表有動作做反了
            if (usual != null && result.invert != usual.invert) throw GestureException(GestureIssue.UNCLEAR, "有動作做反了")
            leak = leakOf(result, moves)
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

        /** 和平常的軸向最多差幾度。真機 9 次校正最多差 12.5°；左右轉反會差 180°。 */
        const val MAX_UNUSUAL_DEG = 45.0

        /** LinkBuds S 的軸向：2026-12-26 真機 9 次校正的平均，手性都相同。只用來檢查，不會直接拿來跟隨。 */
        private val LINKBUDS_S = Axes(Vec(0.8332, 0.4103, 0.3707).unit(), Vec(-0.5506, 0.5534, 0.6250).unit(), false)

        /** 這款耳機平常的軸向；沒有真機資料的耳機回傳 null，三個動作都要做。 */
        fun usualFor(sensorName: String?) = if (sensorName == "LinkBuds S") LINKBUDS_S else null
    }
}
