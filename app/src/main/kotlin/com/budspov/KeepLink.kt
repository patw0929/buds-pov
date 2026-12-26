package com.budspov

/** 連線中要在 [WINDOW_MS] 內按兩次返回才離開，避免誤按。 */
class BackGuard {
    private var pressedAt: Long? = null

    /** 這一次該不該離開。時間用 elapsedRealtime。 */
    fun press(now: Long): Boolean {
        val leave = pressedAt?.let { now - it in 0..WINDOW_MS } == true
        pressedAt = if (leave) null else now
        return leave
    }

    companion object { const val WINDOW_MS = 2_000L }
}

/** 離開 App 後相機連線和校正保留多久。跟隨不在此限：一離開就停止。 */
object KeepLink {
    const val KEEP_MS = 3 * 60_000L

    /** 沒有資料超過這麼久，座標不能假設還連續，和跟隨中斷訊的標準一樣（[StopReason.HEAD_LOST]）。 */
    const val HEAD_GAP_MS = 3_000L

    /** 背景中該不該結束：時間到，或相機自己斷了。 */
    fun over(leftAt: Long, now: Long, state: CameraSession.State?) =
        state == null || state == CameraSession.State.ENDED || now - leftAt >= KEEP_MS
}
