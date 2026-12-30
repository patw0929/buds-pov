package com.budspov

import com.budspov.CameraSession.Job
import com.budspov.CameraSession.State

/** 由目前狀態決定唯一的畫面、文字和按鈕。純函數；真正的安全檢查仍在 FollowRun 和 Follower。 */
object UiMapper {
    fun map(i: UiInput): Screen = when {
        // 雲台在動時一定要看得到停止鈕，所以優先於其他頁面
        i.job == Job.FOLLOW -> running(i)
        i.job == Job.RECENTER -> Screen.Moving(Msg(R.string.moving_recenter), Msg(R.string.moving_recenter_body))
        i.job == Job.MOVE -> Screen.Moving(Msg(R.string.moving_test), Msg(R.string.moving_test_body))
        i.page != null -> page(i, i.page)
        !i.compatPassed -> compatibility(i)
        needsGuide(i) -> guide(i)
        i.step != null -> calibrating(i, i.step)
        i.last != null && shows(i.last) -> stopped(i, i.last)
        i.camera?.state != State.CONNECTED || !i.calibrated -> setup(i)
        else -> ready(i)
    }

    private fun shows(last: LastRun) = last.result.stop != null || !last.result.restored

    // ---- 跟隨 ----

    private fun running(i: UiInput): Screen.Running {
        val stop = when {
            i.locked -> StopHold.LOCKED
            i.prefs.stopMode == StopMode.TAP -> StopHold.TAP
            else -> StopHold.HOLD
        }
        val hold = i.run.hold
        return when {
            i.run.centering -> Screen.Running(
                Phase.CENTERING, Msg(R.string.run_centering), Msg(i.run.block?.let(::block) ?: R.string.run_centering_body), false, stop,
            )
            hold != null -> Screen.Running(
                Phase.PAUSED, Msg(R.string.run_paused), Msg(hold(hold)), hold == HoldReason.HANDLE_TILT || hold == HoldReason.HANDLE_JOINT, stop,
            )
            else -> Screen.Running(
                Phase.FOLLOWING, Msg(R.string.run_following),
                if (i.run.realigning) Msg(R.string.run_realigning) else if (i.prefs.earbudTap) Msg(R.string.run_tap_hint) else null,
                false, stop,
            )
        }
    }

    private fun block(b: StartBlock) = when (b) {
        StartBlock.NO_HEAD -> R.string.block_head
        StartBlock.NO_POSE -> R.string.block_pose
        StartBlock.MODE -> R.string.block_mode
        StartBlock.RANGE -> R.string.block_range
        StartBlock.HANDLE -> R.string.block_handle
        StartBlock.MOVING -> R.string.block_moving
        StartBlock.CHECKING -> R.string.block_checking
        StartBlock.DRIFT -> R.string.block_drift
    }

    private fun hold(h: HoldReason) = when (h) {
        HoldReason.HANDLE_TILT -> R.string.hold_handle
        HoldReason.HANDLE_JOINT -> R.string.hold_joint
        HoldReason.HANDLE_SHAKE -> R.string.hold_shake
        HoldReason.HEAD_DATA -> R.string.hold_head
        HoldReason.POSE_DATA -> R.string.hold_pose
        HoldReason.MANUAL -> R.string.run_paused
    }

    // ---- 停止 ----

    fun reason(s: StopReason) = Msg(
        when (s) {
            StopReason.USER -> R.string.stop_user_recal
            StopReason.LEFT_APP -> R.string.stop_left_app
            StopReason.HEAD_RESET -> R.string.stop_head_reset
            StopReason.HEAD_LOST -> R.string.stop_head_lost
            StopReason.HEAD_DRIFT -> R.string.stop_head_drift
            StopReason.NOT_STILL -> R.string.stop_not_still
            StopReason.HANDLE_TILTED -> R.string.stop_handle
            StopReason.POSE_LOST -> R.string.stop_pose
            StopReason.CAMERA_LOST -> R.string.stop_camera
            StopReason.UNSUPPORTED_MODE -> R.string.stop_mode
            StopReason.OUT_OF_RANGE -> R.string.stop_range
            StopReason.UNSAFE_TARGET -> R.string.stop_unsafe
            StopReason.RECENTER_TIMEOUT -> R.string.stop_recenter_timeout
            StopReason.HANDLE_MOVED -> R.string.stop_handle_moved
            StopReason.WRONG_DIRECTION -> R.string.stop_wrong_way
            StopReason.NOT_REACHED -> R.string.stop_not_reached
            StopReason.NOT_SETTLED -> R.string.stop_not_settled
        }
    )

    private fun stopped(i: UiInput, last: LastRun): Screen.Stopped {
        val r = last.result
        val stop = r.stop ?: StopReason.USER
        val main = recovery(i, stop)
        return Screen.Stopped(
            title = Msg(
                when {
                    last.job == Job.RECENTER && r.stop != null && !r.stop.byUser -> R.string.stopped_recenter
                    r.refused -> R.string.stopped_refused
                    else -> R.string.stopped_title
                }
            ),
            body = if (stop == StopReason.USER && main.act == Act.START) Msg(R.string.stop_user) else reason(stop),
            banner = when {
                !r.restored -> Banner(Msg(R.string.not_restored), Tone.BAD)
                stop == StopReason.UNSUPPORTED_MODE && main.act == Act.START && main.enabled -> Banner(Msg(R.string.stopped_mode_ok), Tone.OK)
                stop == StopReason.UNSUPPORTED_MODE -> null // 內文已經說了
                else -> problem(i) ?: logProblem(i)
            },
            offerSave = stop == StopReason.USER,
            saved = i.logSaved,
            main = main,
            more = main.act == Act.START && main.enabled,
        )
    }

    /** 停止後唯一該按的按鈕。先看現在缺什麼，再看停止的原因。 */
    private fun recovery(i: UiInput, stop: StopReason): Btn {
        val c = i.camera
        return when {
            c == null || c.state == State.ENDED -> Btn(Msg(R.string.btn_reconnect), Act.CONNECT)
            c.state == State.CONNECTING -> Btn(Msg(R.string.btn_wait_camera), Act.NONE, false)
            !i.headData -> Btn(Msg(R.string.btn_wait_head), Act.NONE, false)
            !i.calibrated || stop.recovery == Recovery.RECALIBRATE -> Btn(Msg(R.string.btn_recalibrate), Act.CALIBRATE)
            else -> start(i)
        }
    }

    /** 開始跟隨；雲台還不能動時反灰或改成回中。 */
    private fun start(i: UiInput): Btn = when {
        i.pose == null -> Btn(Msg(R.string.btn_wait_pose), Act.NONE, false)
        !i.pose.canFollow -> Btn(Msg(R.string.btn_wait_mode), Act.NONE, false)
        !i.pose.inReach -> Btn(Msg(R.string.btn_recenter), Act.RECENTER)
        !i.headData -> Btn(Msg(R.string.btn_wait_head), Act.NONE, false)
        else -> Btn(Msg(R.string.btn_start), Act.START)
    }

    private fun problem(i: UiInput): Banner? = when {
        i.camera?.state != State.CONNECTED -> i.camera?.issue?.let { Banner(issue(i.camera), Tone.BAD) }
        i.pose == null -> Banner(Msg(R.string.banner_pose))
        !i.pose.canFollow -> Banner(Msg(R.string.banner_mode))
        !i.pose.inReach -> Banner(Msg(R.string.banner_range))
        !i.headData -> Banner(i.headIssue?.let(::headIssue) ?: Msg(R.string.banner_head))
        i.drifting -> Banner(Msg(R.string.drift_banner))
        else -> null
    }

    /** 連上的相機不是我們測試過的機型。 */
    private fun untested(i: UiInput) = i.camera?.takeIf { it.state == State.CONNECTED }?.model?.takeIf { !it.verified }
        ?.let { Banner(Msg(if (it.reportsMode) R.string.banner_untested else R.string.banner_untested_mode, it.label)) }

    private fun logProblem(i: UiInput) = i.logProblem?.let {
        Banner(Msg(if (it == Incidents.Problem.FULL) R.string.logs_full else R.string.logs_write), Tone.BAD)
    }

    private fun ready(i: UiInput) = Screen.Ready(problem(i) ?: untested(i) ?: helperReminder(i) ?: logProblem(i), start(i))

    // ---- 準備 ----

    private fun compatibility(i: UiInput): Screen.Compatibility {
        val name = i.headsetName
        val (value, tone) = when (i.headset) {
            HeadsetCheck.NO_PERMISSION -> Msg(R.string.compat_need_permission) to Tone.PLAIN
            HeadsetCheck.NONE -> Msg(R.string.compat_none) to Tone.BAD
            HeadsetCheck.NO_HEAD_TRACKING -> Msg(R.string.compat_no_hid, name) to Tone.BAD
            HeadsetCheck.UNTESTED -> Msg(R.string.compat_untested, name) to Tone.WARN
            HeadsetCheck.KNOWN -> Msg(R.string.compat_known, name) to Tone.OK
        }
        return Screen.Compatibility(
            rows = listOf(
                Row(Msg(R.string.compat_android), Msg(R.string.compat_android_ok, i.androidRelease), Tone.OK), // minSdk 已經擋掉太舊的
                Row(Msg(R.string.compat_headset), value, tone),
                Row(Msg(R.string.compat_camera), Msg(R.string.compat_camera_later), Tone.PLAIN),
            ),
            banner = when {
                i.bluetoothDenied -> Banner(Msg(R.string.bluetooth_denied))
                i.headset == HeadsetCheck.NONE || i.headset == HeadsetCheck.NO_HEAD_TRACKING -> Banner(Msg(R.string.compat_blocked), Tone.BAD)
                i.headset == HeadsetCheck.UNTESTED -> Banner(Msg(R.string.compat_warn_untested))
                else -> null
            },
            main = when (i.headset) {
                HeadsetCheck.NO_PERMISSION ->
                    if (i.bluetoothDenied) Btn(Msg(R.string.open_app_settings), Act.APP_SETTINGS) else Btn(Msg(R.string.compat_allow), Act.ALLOW_BLUETOOTH)
                HeadsetCheck.NONE, HeadsetCheck.NO_HEAD_TRACKING -> Btn(Msg(R.string.compat_open_bluetooth), Act.BLUETOOTH)
                else -> Btn(Msg(R.string.compat_next), Act.PASS_COMPAT)
            },
        )
    }

    private val working = setOf(HeadUnlock.State.IDLE, HeadUnlock.State.CHECKING, HeadUnlock.State.STARTING, HeadUnlock.State.WORKING)

    /** 背景小程式沒啟動，而且感測器也讀不到時，才需要引導。 */
    private fun needsGuide(i: UiInput) = !i.sensor && when (i.unlock) {
        HeadUnlock.State.DONE -> false
        in working -> i.guidePending
        else -> true
    }

    private fun helperReminder(i: UiInput) =
        if (i.unlock == HeadUnlock.State.DONE || i.unlock in working) null else Banner(Msg(R.string.unlock_reminder))

    private fun guide(i: UiInput): Screen.PairGuide {
        val busy = i.unlock in working
        val failed = when (i.unlock) {
            HeadUnlock.State.NO_PORT -> R.string.unlock_no_port
            HeadUnlock.State.ADB_FAILED -> R.string.unlock_adb_failed
            HeadUnlock.State.NO_START -> R.string.unlock_no_start
            HeadUnlock.State.FAILED -> R.string.unlock_failed
            else -> null
        }
        val note = i.note?.let {
            when (it) {
                HelperStore.Note.WAITING -> Banner(Msg(R.string.note_waiting), Tone.PLAIN)
                HelperStore.Note.FOUND -> Banner(Msg(R.string.note_found), Tone.PLAIN)
                HelperStore.Note.BAD_CODE -> Banner(Msg(R.string.note_bad_code))
                HelperStore.Note.PAIRED -> Banner(Msg(R.string.note_paired), Tone.OK)
                HelperStore.Note.FAILED -> Banner(Msg(R.string.note_failed), Tone.BAD)
                HelperStore.Note.TIMED_OUT -> Banner(Msg(R.string.note_timeout))
                HelperStore.Note.NEED_NOTIFICATION -> Banner(Msg(R.string.note_notification, Msg(R.string.app_name)), Tone.BAD)
                HelperStore.Note.OPEN_SETTINGS_YOURSELF -> Banner(Msg(R.string.note_open_yourself))
            }
        }
        // 成功配對的訊息不能蓋掉後來的啟動失敗
        val banner = if (failed != null && (note == null || i.note == HelperStore.Note.PAIRED)) Banner(Msg(failed), Tone.BAD) else note
        fun steps(current: Int, vararg texts: Pair<Int, Int>) = texts.mapIndexed { n, (title, sub) ->
            GuideStep(Msg(title), Msg(sub), if (n < current) StepStatus.DONE else if (n == current) StepStatus.CURRENT else StepStatus.NEXT)
        }
        val wait = Btn(Msg(R.string.guide_working), Act.NONE, false)
        if (i.paired) {
            return Screen.PairGuide(
                Msg(R.string.guide_restart_title), Msg(R.string.guide_restart_body),
                steps(if (busy) 1 else 0, R.string.guide_r1 to R.string.guide_r1_sub, R.string.guide_r2 to R.string.guide_r2_sub),
                banner,
                when {
                    busy -> wait
                    i.unlock == HeadUnlock.State.ADB_OFF || i.unlock == HeadUnlock.State.NO_PORT -> Btn(Msg(R.string.guide_open_adb), Act.OPEN_ADB)
                    else -> Btn(Msg(R.string.guide_start), Act.START_HELPER)
                },
                if (busy) null else Btn(Msg(R.string.guide_repair), Act.PAIR),
            )
        }
        val at = when (i.note) {
            HelperStore.Note.FOUND, HelperStore.Note.BAD_CODE -> 1
            HelperStore.Note.PAIRED -> 2
            else -> 0
        }
        return Screen.PairGuide(
            Msg(R.string.guide_title), Msg(R.string.guide_body),
            steps(at, R.string.guide_s1 to R.string.guide_s1_sub, R.string.guide_s2 to R.string.guide_s2_sub, R.string.guide_s3 to R.string.guide_s3_sub),
            banner,
            when {
                i.note == HelperStore.Note.NEED_NOTIFICATION -> Btn(Msg(R.string.open_app_settings), Act.APP_SETTINGS)
                else -> Btn(Msg(R.string.guide_pair), Act.PAIR) // 確認中也可以按，配對不受影響
            },
            null,
        )
    }

    private fun setup(i: UiInput): Screen.Setup {
        val c = i.camera
        val connected = c?.state == State.CONNECTED
        val connecting = c?.state == State.CONNECTING
        val failed = c?.issue != null && c.state == State.ENDED
        val rows = listOf(
            Row(
                Msg(R.string.row_head),
                when {
                    i.headData -> Msg(R.string.head_on)
                    i.unlock in working -> Msg(R.string.head_helper)
                    i.sensor -> Msg(R.string.head_waiting)
                    else -> Msg(R.string.head_off)
                },
                if (i.headData) Tone.OK else Tone.PLAIN,
            ),
            Row(
                Msg(R.string.row_camera),
                Msg(if (connected) R.string.camera_on else if (connecting) R.string.camera_busy else R.string.camera_off),
                if (connected) Tone.OK else Tone.PLAIN,
                if (connecting) Act.NONE else Act.CHOOSE_CAMERA,
            ),
        )
        val (title, body) = when {
            connecting -> R.string.setup_connecting to stage(c.stage)
            failed -> R.string.setup_failed to R.string.setup_body
            !connected -> R.string.setup_title to R.string.setup_body
            !i.headData && i.headIssue == HeadIssue.PUT_IN_CASE -> R.string.setup_case to R.string.setup_case_body
            !i.headData -> R.string.setup_wait_head to R.string.setup_wait_head_body
            !i.steady -> R.string.setup_steady to R.string.setup_steady_body
            else -> R.string.setup_calibrate to R.string.setup_calibrate_body
        }
        val banner = when {
            i.bluetoothDenied && !connected -> Banner(Msg(R.string.bluetooth_denied))
            failed -> Banner(issue(c), Tone.BAD)
            connecting -> null // 照著步驟做就好，不要分心
            connected && !i.headData && i.headIssue == HeadIssue.PUT_IN_CASE -> null // 標題和內文已經說了
            !i.headData && i.headIssue != null -> Banner(headIssue(i.headIssue), if (i.headIssue.needsUser) Tone.WARN else Tone.PLAIN)
            i.drifting && i.steady -> Banner(Msg(R.string.drift_banner)) // 還沒穩定時，標題和內文已經說了
            i.gestureIssue != null -> Banner(Msg(gesture(i.gestureIssue)))
            i.calibrationLost != null -> Banner(
                Msg(
                    when (i.calibrationLost) {
                        CalibrationLost.DATA_GAP -> R.string.lost_gap
                        CalibrationLost.RECONNECTED -> R.string.lost_reconnected
                        CalibrationLost.RESET -> R.string.lost_reset
                    }
                )
            )
            else -> untested(i) ?: helperReminder(i) ?: logProblem(i)
        }
        // 附近有好幾台，重試也沒有用；找不到上次那台時，可能只是沒開機，所以兩種都給
        val choose = Btn(Msg(R.string.btn_choose_camera), Act.CHOOSE_CAMERA)
        val bluetooth = Btn(Msg(R.string.btn_bluetooth), Act.BLUETOOTH)
        return Screen.Setup(
            Msg(title), Msg(body), i.headData, connected, rows, banner,
            main = when {
                connecting -> Btn(Msg(R.string.btn_cancel), Act.DISCONNECT)
                i.bluetoothDenied && !connected -> Btn(Msg(R.string.open_app_settings), Act.APP_SETTINGS)
                failed && c.issue == CameraIssue.MULTIPLE -> choose
                !connected -> Btn(Msg(R.string.btn_connect), Act.CONNECT)
                !i.headData -> bluetooth
                !i.steady -> Btn(Msg(R.string.btn_wait_steady), Act.NONE, false)
                else -> Btn(Msg(R.string.btn_calibrate), Act.CALIBRATE)
            },
            second = if (failed && c.issue == CameraIssue.CHOSEN_NOT_FOUND) choose else if (!i.headData && !connected && !connecting) bluetooth else null,
        )
    }

    private fun headIssue(h: HeadIssue) = Msg(
        when (h) {
            HeadIssue.REREGISTERING -> R.string.hid_reregistering
            HeadIssue.RESTARTING -> R.string.hid_restarting
            HeadIssue.CONNECTING -> R.string.hid_connecting
            HeadIssue.WAITING_DATA -> R.string.hid_waiting
            HeadIssue.NO_HEADSET -> R.string.hid_no_headset
            HeadIssue.SWITCHED_OFF -> R.string.hid_switched_off
            HeadIssue.FAILED -> R.string.hid_failed
            HeadIssue.PUT_IN_CASE -> R.string.hid_case
        }
    )

    private fun gesture(g: GestureIssue) = when (g) {
        GestureIssue.TOO_SMALL -> R.string.gesture_small
        GestureIssue.MIXED -> R.string.gesture_mixed
        GestureIssue.TILT_MIXED -> R.string.gesture_tilt
        GestureIssue.UNCLEAR -> R.string.gesture_unclear
    }

    private fun stage(s: CameraStage) = when (s) {
        CameraStage.STARTING -> R.string.stage_starting
        CameraStage.SEARCHING -> R.string.stage_searching
        CameraStage.BLUETOOTH -> R.string.stage_bluetooth
        CameraStage.APPROVE -> R.string.stage_approve
        CameraStage.JOIN_WIFI -> R.string.stage_wifi
        CameraStage.LINKING, CameraStage.CONNECTED -> R.string.stage_linking
        CameraStage.RELINKING -> R.string.stage_relinking
    }

    private fun issue(c: CameraStatus): Msg = if (c.vpn) Msg(R.string.issue_vpn) else when (c.issue ?: CameraIssue.OTHER) {
        CameraIssue.BLUETOOTH_OFF -> Msg(R.string.issue_bluetooth_off)
        CameraIssue.WIFI_OFF -> Msg(R.string.issue_wifi_off)
        CameraIssue.NOT_FOUND -> Msg(R.string.issue_not_found)
        CameraIssue.MULTIPLE -> Msg(R.string.issue_multiple)
        CameraIssue.CHOSEN_NOT_FOUND -> Msg(R.string.issue_chosen_not_found)
        CameraIssue.UNSUPPORTED -> Msg(R.string.issue_unsupported, c.detail.ifEmpty { "DJI ?" })
        CameraIssue.BLUETOOTH_FAILED -> Msg(R.string.issue_bluetooth_failed)
        CameraIssue.BLUETOOTH_LOST -> Msg(R.string.issue_bluetooth_lost)
        CameraIssue.NOT_APPROVED -> Msg(R.string.issue_not_approved)
        CameraIssue.BUSY -> Msg(R.string.issue_busy)
        CameraIssue.NO_WIFI_INFO -> Msg(R.string.issue_no_wifi_info)
        CameraIssue.WIFI_NOT_JOINED -> Msg(R.string.issue_wifi_not_joined)
        CameraIssue.WIFI_LOST -> Msg(R.string.issue_wifi_lost)
        CameraIssue.VPN -> Msg(R.string.issue_vpn)
        CameraIssue.NO_ANSWER -> Msg(R.string.issue_no_answer)
        CameraIssue.NO_POSE -> Msg(R.string.issue_no_pose)
        CameraIssue.UNSTABLE -> Msg(R.string.issue_unstable)
        CameraIssue.OTHER -> Msg(R.string.issue_other)
    }

    // ---- 校正 ----

    private fun calibrating(i: UiInput, step: Calibrator.Step): Screen.Calibrating {
        val (title, body) = when (step) {
            Calibrator.Step.FRONT_1 -> R.string.cal_front to R.string.cal_front_body
            Calibrator.Step.TURN -> R.string.cal_turn to R.string.cal_turn_body
            Calibrator.Step.UP -> R.string.cal_up to R.string.cal_up_body
            Calibrator.Step.TILT -> R.string.cal_tilt to R.string.cal_tilt_body
            Calibrator.Step.FRONT_2, Calibrator.Step.FRONT_3, Calibrator.Step.FRONT_4 -> R.string.cal_back to R.string.cal_back_body
            Calibrator.Step.DONE, Calibrator.Step.FAILED -> R.string.cal_done to R.string.cal_back_body
        }
        return Screen.Calibrating(
            Msg(title), Msg(body), step, step.ordinal.coerceAtMost(7),
            when {
                i.drifting -> Banner(Msg(R.string.drift_banner))
                i.unresponsive -> Banner(Msg(R.string.cal_unresponsive))
                i.wrongPose -> when (step) {
                    Calibrator.Step.TURN -> Banner(Msg(R.string.cal_more_turn))
                    Calibrator.Step.UP -> Banner(Msg(R.string.cal_more_up))
                    else -> Banner(Msg(R.string.cal_more_front))
                }
                else -> null
            },
            i.tilt,
        )
    }

    // ---- 更多 ----

    private fun cameras(i: UiInput): Screen {
        val c = i.camera
        if (c != null && c.state != State.ENDED) {
            val connected = c.state == State.CONNECTED
            return Screen.CurrentCamera(
                (c.id ?: i.chosen)?.label, if (connected) Msg(R.string.camera_on) else Msg(stage(c.stage)), connected, untested(i),
            )
        }
        val problem = when {
            i.bluetoothDenied -> Banner(Msg(R.string.bluetooth_denied))
            i.scanIssue != null -> Banner(issue(CameraStatus(State.ENDED, CameraStage.SEARCHING, i.scanIssue)), Tone.BAD)
            else -> null
        }
        return Screen.Cameras(i.nearby, problem, if (i.bluetoothDenied) Btn(Msg(R.string.open_app_settings), Act.APP_SETTINGS) else null)
    }

    private fun page(i: UiInput, page: Page): Screen = when (page) {
        Page.MORE -> Screen.More(
            canTest = i.camera?.state == State.CONNECTED,
            cameraActive = i.camera != null && i.camera.state != State.ENDED,
            banner = i.moveResult?.let {
                when {
                    !it.restored -> Banner(Msg(R.string.not_restored), Tone.BAD)
                    it.stop == null -> Banner(Msg(R.string.test_ok), Tone.OK)
                    it.stop.byUser -> null
                    else -> Banner(Msg(R.string.test_failed, reason(it.stop)))
                }
            } ?: logProblem(i),
            logs = i.logs,
            camera = (i.camera?.takeIf { it.state != State.ENDED }?.id ?: i.chosen)?.label,
            canChoose = !needsGuide(i),
        )
        Page.CAMERAS -> cameras(i)
        Page.ABOUT -> Screen.About(i.version)
        Page.PREFS -> Screen.Preferences(i.prefs, i.language)
        Page.DIAGNOSTICS -> Screen.Diagnostics
        Page.LOGS -> Screen.Logs(i.logs, i.lastLog, logProblem(i))
        Page.SUPPORT -> Screen.Support
        Page.LICENSES -> Screen.Licenses
    }
}
