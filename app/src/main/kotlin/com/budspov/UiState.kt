package com.budspov

/** 要顯示的文字：資源編號和參數，參數可以是另一段文字。畫面才轉成目前的語言。 */
data class Msg(val id: Int, val args: List<Any> = emptyList()) {
    constructor(id: Int, vararg a: Any) : this(id, a.toList())
}

/** 使用者按下按鈕後要做的事，由 MainActivity 執行。 */
enum class Act {
    NONE, PASS_COMPAT, ALLOW_BLUETOOTH, PAIR, OPEN_ADB, START_HELPER, BLUETOOTH, APP_SETTINGS, CONNECT, DISCONNECT, CHOOSE_CAMERA, CHANGE_CAMERA,
    CALIBRATE, CANCEL_CALIBRATION, START, STOP, RECENTER, TEST_MOVE, SAVE_LOG,
}

/** 從「更多」進去的頁面。 */
enum class Page { MORE, CAMERAS, ABOUT, PREFS, DIAGNOSTICS, LOGS, SUPPORT, LICENSES }

enum class Tone { PLAIN, OK, WARN, BAD }

data class Btn(val text: Msg, val act: Act, val enabled: Boolean = true)
data class Banner(val text: Msg, val tone: Tone = Tone.WARN)

/** [act] 不是 NONE 時整列可以按。 */
data class Row(val label: Msg, val value: Msg, val tone: Tone, val act: Act = Act.NONE)

enum class StepStatus { DONE, CURRENT, NEXT }
data class GuideStep(val title: Msg, val sub: Msg, val status: StepStatus)

/** 目前該顯示的畫面。內容相同就不必重畫；每秒變很多次的角度放在 [Live]。 */
sealed class Screen {
    data class Compatibility(val rows: List<Row>, val banner: Banner?, val main: Btn) : Screen()
    data class PairGuide(
        val title: Msg, val body: Msg, val steps: List<GuideStep>, val banner: Banner?, val main: Btn, val second: Btn?,
    ) : Screen()
    data class Setup(
        val title: Msg, val body: Msg, val headOn: Boolean, val cameraOn: Boolean, val rows: List<Row>,
        val banner: Banner?, val main: Btn, val second: Btn?,
    ) : Screen()

    /** [done] 是完成了幾步；[tilt] 為 false 時沒有歪頭，共五步，否則七步。 */
    data class Calibrating(
        val title: Msg, val body: Msg, val step: Calibrator.Step, val done: Int, val banner: Banner?, val tilt: Boolean = true,
    ) : Screen()
    data class Ready(val banner: Banner?, val main: Btn) : Screen()

    /** 等頭停穩、跟隨中、暫停共用一個畫面，切換時停止鈕才不會被換掉。 */
    data class Running(val phase: Phase, val title: Msg, val body: Msg?, val showHandle: Boolean, val stop: StopHold) : Screen()

    /** 回中或 10° 測試：雲台正在動，停止一律單擊。 */
    data class Moving(val title: Msg, val body: Msg) : Screen()
    data class Stopped(
        val title: Msg, val body: Msg, val banner: Banner?, val offerSave: Boolean, val saved: Boolean, val main: Btn, val more: Boolean,
    ) : Screen()
    data class More(
        val canTest: Boolean, val cameraActive: Boolean, val banner: Banner?, val logs: Int,
        /** 目前或上次的相機；[canChoose] 為 false 時要先完成耳機的準備。 */
        val camera: String? = null, val canChoose: Boolean = true,
    ) : Screen()

    /** 還沒連線：附近的相機清單。 */
    data class Cameras(val list: List<CameraRow>, val banner: Banner?, val main: Btn?) : Screen()

    /** 已經連線或正在連線的那一台。 */
    data class CurrentCamera(val name: String?, val status: Msg, val connected: Boolean, val banner: Banner?) : Screen()
    data class About(val version: String) : Screen()
    data class Preferences(val prefs: Prefs, val language: String) : Screen()
    data object Diagnostics : Screen()
    data class Logs(val count: Int, val last: String?, val banner: Banner?) : Screen()
    data object Support : Screen()
    data object Licenses : Screen()
}

enum class Phase { CENTERING, FOLLOWING, PAUSED }

/** 停止鈕要按多久；鎖定時一律要按 [LOCKED]，但永遠停得了。 */
enum class StopHold(val ms: Long) { TAP(0), HOLD(400), LOCKED(1500) }

/** 一直在變的數值，每次更新都直接交給畫面。 */
class Live(
    val look: Look? = null,
    val pose: Pose? = null,
    val headRate: Double = 0.0,
    val headSpeed: Double = 0.0,
    val headAgeMs: Long? = null,
    val poseRate: Double = 0.0,
    val helper: Boolean = false,
    val sensor: Boolean = false,
    val calibrationError: Double? = null,
    val speedLimit: Double = 0.0,
)

/** 手機上配對過的耳機。 */
enum class HeadsetCheck { NO_PERMISSION, NONE, NO_HEAD_TRACKING, UNTESTED, KNOWN }

/** 補接耳機通道的進度。 */
enum class HeadIssue(/** 要使用者動手，App 自己處理不了。 */ val needsUser: Boolean = false) {
    REREGISTERING, RESTARTING, CONNECTING, WAITING_DATA, NO_HEADSET(true), SWITCHED_OFF(true), FAILED(true), PUT_IN_CASE(true)
}

/** 校正失效的原因。 */
enum class CalibrationLost { DATA_GAP, RECONNECTED, RESET }

data class CameraStatus(
    val state: CameraSession.State, val stage: CameraStage, val issue: CameraIssue? = null, val detail: String = "", val vpn: Boolean = false,
    val id: CameraId? = null,
) {
    val model get() = id?.model
}

data class PoseStatus(val canFollow: Boolean, val inReach: Boolean)
data class LastRun(val job: CameraSession.Job, val result: RunResult)

/** 決定畫面需要的全部狀態。 */
data class UiInput(
    val page: Page? = null,
    val prefs: Prefs = Prefs(),
    val language: String = "",
    val androidRelease: String = "",
    val compatPassed: Boolean = true,
    val headset: HeadsetCheck = HeadsetCheck.KNOWN,
    val headsetName: String = "",
    val unlock: HeadUnlock.State = HeadUnlock.State.DONE,
    val paired: Boolean = true,
    /** 上次確認時需要使用者處理；正在重試時先留在引導畫面，避免閃來閃去。 */
    val guidePending: Boolean = false,
    val note: HelperStore.Note? = null,
    val sensor: Boolean = true,
    val headData: Boolean = true,
    val headIssue: HeadIssue? = null,
    val drifting: Boolean = false,
    /** 這次連上後已經確認耳機沒有在漂移，見 [HeadFeed.steady]。 */
    val steady: Boolean = true,
    val bluetoothDenied: Boolean = false,
    /** null 代表還沒連過或已經中斷。 */
    val camera: CameraStatus? = null,
    /** 上次連上或剛選的相機。 */
    val chosen: CameraId? = null,
    /** 相機頁掃描到的清單和問題。 */
    val nearby: List<CameraRow> = emptyList(),
    val scanIssue: CameraIssue? = null,
    val version: String = "",
    val pose: PoseStatus? = null,
    val job: CameraSession.Job = CameraSession.Job.NONE,
    val run: RunState = RunState(centering = true),
    val locked: Boolean = false,
    val step: Calibrator.Step? = null,
    val tilt: Boolean = true,
    val unresponsive: Boolean = false,
    val wrongPose: Boolean = false,
    val calibrated: Boolean = false,
    val gestureIssue: GestureIssue? = null,
    val calibrationLost: CalibrationLost? = null,
    val last: LastRun? = null,
    val moveResult: RunResult? = null,
    val logSaved: Boolean = false,
    val logs: Int = 0,
    val lastLog: String? = null,
    val logProblem: Incidents.Problem? = null,
)
