package com.budspov

/** 停下來之後，使用者唯一該做的事。 */
enum class Recovery { START, RECALIBRATE, RECONNECT, RESTORE_MODE, RECENTER }

/** 雲台動作結束的原因。畫面只看這個，不看文字；文字只給記錄用。 */
enum class StopReason(val recovery: Recovery) {
    USER(Recovery.START),
    LEFT_APP(Recovery.RECONNECT),
    HEAD_RESET(Recovery.RECALIBRATE),
    HEAD_LOST(Recovery.RECALIBRATE), // 斷了超過 1 秒，座標不能假設還連續
    HEAD_DRIFT(Recovery.START),
    NOT_STILL(Recovery.START),
    HANDLE_TILTED(Recovery.START),
    POSE_LOST(Recovery.START),
    CAMERA_LOST(Recovery.RECONNECT),
    UNSUPPORTED_MODE(Recovery.RESTORE_MODE),
    OUT_OF_RANGE(Recovery.RECENTER),
    UNSAFE_TARGET(Recovery.RECALIBRATE),
    RECENTER_TIMEOUT(Recovery.START),

    // 以下只有 10° 雲台測試會用到
    HANDLE_MOVED(Recovery.START),
    WRONG_DIRECTION(Recovery.START),
    NOT_REACHED(Recovery.START),
    NOT_SETTLED(Recovery.START),
    ;

    val byUser get() = this == USER || this == LEFT_APP
}

/** 還不能把目前方向設成正前方的原因；[stop] 是等到逾時後的停止原因。 */
enum class StartBlock(val stop: StopReason) {
    NO_HEAD(StopReason.HEAD_LOST),
    NO_POSE(StopReason.POSE_LOST),
    MODE(StopReason.UNSUPPORTED_MODE),
    RANGE(StopReason.OUT_OF_RANGE),
    HANDLE(StopReason.HANDLE_TILTED),
    MOVING(StopReason.NOT_STILL),
    CHECKING(StopReason.NOT_STILL),
    DRIFT(StopReason.HEAD_DRIFT),
}

/** 跟隨中暫停的原因；[stop] 是暫停太久而停止時的原因。 */
enum class HoldReason(val stop: StopReason) {
    HEAD_DATA(StopReason.HEAD_LOST),
    POSE_DATA(StopReason.POSE_LOST),
    HANDLE_TILT(StopReason.HANDLE_TILTED),
    HANDLE_JOINT(StopReason.HANDLE_TILTED),
    HANDLE_SHAKE(StopReason.HANDLE_TILTED),
    MANUAL(StopReason.USER),
}

/** 跟隨途中的狀態。[centering] 是還在等頭停穩；[hold] 不是 null 就是暫停中；[realigning] 是點了耳機、正在等頭停穩。 */
data class RunState(val centering: Boolean, val block: StartBlock? = null, val hold: HoldReason? = null, val realigning: Boolean = false)

/**
 * 雲台動作的結果。[stop] 是 null 代表做完了；[refused] 代表還沒開始就拒絕，雲台沒有動過；
 * [restored] 為 false 代表無法確認使用者的雲台設定已還原。
 */
data class RunResult(
    val stop: StopReason?,
    val text: String,
    val refused: Boolean = false,
    val restored: Boolean = true,
) {
    /** 需要存異常記錄。 */
    val abnormal get() = !restored || stop != null && !stop.byUser && !refused
}
