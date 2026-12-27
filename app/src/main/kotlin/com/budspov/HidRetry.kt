package com.budspov

/**
 * 決定什麼時候補接頭部動作通道（HID）。耳機自己連上手機時，手機只會接音樂和通話。
 * 每次連上最多試 [MAX] 次；感測器穩定出現一段時間後才重新計算次數，避免反覆斷線時一直重試。
 */
class HidRetry {
    private var waitingSince: Double? = null
    private var sensorSince: Double? = null
    private var lastAttempt = Double.NEGATIVE_INFINITY
    private var attempts = 0
    private var stopped = false
    private var current: Any? = null

    /**
     * [audio] 正在當音訊輸出的藍牙耳機，沒有就是 null；換了一副就重新計算次數。[ready] 已解除限制；[busy] 雲台正在動或正在補接。
     * 回傳 true 時，呼叫端要立刻補接一次。
     */
    fun due(now: Double, audio: Any?, ready: Boolean, sensor: Boolean, busy: Boolean): Boolean {
        if (audio != current) {
            current = audio
            waitingSince = null
            sensorSince = null
            attempts = 0
            stopped = false
        }
        if (audio == null) return false
        if (sensor) {
            waitingSince = null
            val since = sensorSince ?: now.also { sensorSince = it }
            if (now - since >= STABLE) {
                attempts = 0
                stopped = false
            }
            return false
        }
        sensorSince = null
        if (!ready || busy) {
            waitingSince = null
            return false
        }
        val since = waitingSince ?: now.also { waitingSince = it }
        if (stopped || attempts >= MAX || now - since < SETTLE || now - lastAttempt < INTERVAL) return false
        attempts++
        lastAttempt = now
        return true
    }

    /** 再試也不會成功（例如這副耳機沒有頭部動作功能），等下次連上再說。 */
    fun giveUp() {
        stopped = true
    }

    companion object {
        const val MAX = 3
        const val SETTLE = 3.0 // 剛連上時先讓系統自己接
        const val INTERVAL = 12.0 // 比一次補接的等待時間長
        const val STABLE = 30.0
    }
}

/**
 * 感測器在、耳機卻不送資料時該做什麼。真機上看過兩種恢復：App 重新註冊感測器後立刻有資料，
 * 以及耳機自己把通道斷開再接回。先做影響小的重新註冊，無效才重接通道。
 * 重接很少有用，放回充電盒才有用，所以 [REMIND] 秒後就提醒使用者，同時照樣重試。
 */
class HidStall {
    enum class Step { NONE, REREGISTER, RESTART }

    private var current: Any? = null
    private var attempts = 0
    private var lastRestart = Double.NEGATIVE_INFINITY
    private var dataSince: Double? = null

    private var quietSince: Double? = null

    private val exhausted get() = attempts > MAX_RESTARTS

    /** 太久沒有資料，該請使用者把耳機放回充電盒。App 自己重試不會重新計時。 */
    var remind = false
        private set

    /** [sensorAt] 感測器出現的時間，沒有就是 null；[dataAt] 這個感測器最後一筆資料的時間，沒送過就是 null。 */
    fun next(now: Double, audio: Any?, ready: Boolean, sensorAt: Double?, dataAt: Double?, busy: Boolean): Step {
        if (audio != current) {
            current = audio
            attempts = 0
            dataSince = null
            quietSince = null
            remind = false
        }
        if (dataAt != null && now - dataAt < 1.0) {
            val since = dataSince ?: now.also { dataSince = it }
            if (now - since >= HidRetry.STABLE) attempts = 0
            quietSince = null
            remind = false
            return Step.NONE
        }
        dataSince = null
        if (audio != null && quietSince == null) quietSince = dataAt ?: sensorAt
        remind = quietSince?.let { now - it >= REMIND } == true
        if (audio == null || busy || sensorAt == null || exhausted) return Step.NONE
        val quiet = now - (dataAt ?: sensorAt)
        if (attempts == 0) {
            // 送過資料的可能已經校正，重新註冊會清掉校正，所以等久一點
            if (quiet < if (dataAt == null) WAIT_FIRST else WAIT) return Step.NONE
            attempts++
            return Step.REREGISTER
        }
        if (!ready || quiet < WAIT || now - lastRestart < HidRetry.INTERVAL) return Step.NONE
        attempts++
        lastRestart = now
        return Step.RESTART
    }

    companion object {
        const val MAX_RESTARTS = 2
        const val WAIT_FIRST = 4.0
        const val WAIT = 8.0
        const val REMIND = 10.0
    }
}
