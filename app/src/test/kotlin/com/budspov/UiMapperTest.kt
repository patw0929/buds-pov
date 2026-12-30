package com.budspov

import com.budspov.CameraSession.Job
import com.budspov.CameraSession.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UiMapperTest {
    private val on = CameraStatus(State.CONNECTED, CameraStage.CONNECTED)
    private val good = PoseStatus(canFollow = true, inReach = true)
    private val fpv = PoseStatus(canFollow = false, inReach = true)
    private val ready = UiInput(camera = on, pose = good, calibrated = true)

    private inline fun <reified T : Screen> of(i: UiInput): T = UiMapper.map(i).let { it as? T ?: throw AssertionError("$it") }
    private fun after(s: StopReason, i: UiInput = ready, refused: Boolean = false, job: Job = Job.FOLLOW) =
        of<Screen.Stopped>(i.copy(last = LastRun(job, RunResult(s, "", refused))))

    @Test
    fun orderIsCameraThenCalibrationThenFollow() {
        val start = of<Screen.Setup>(UiInput())
        assertEquals(Act.CONNECT, start.main.act)
        // 還沒連相機就校正會被 Wi-Fi 視窗清掉，所以不提供
        assertNotEquals(Act.CALIBRATE, start.second?.act)
        assertEquals(Act.CALIBRATE, of<Screen.Setup>(UiInput(camera = on, pose = good)).main.act)
        assertEquals(Act.START, of<Screen.Ready>(ready).main.act)
    }

    @Test
    fun connectingShowsWhatToDoAndCanBeCancelled() {
        for (s in CameraStage.entries) {
            val v = of<Screen.Setup>(UiInput(camera = CameraStatus(State.CONNECTING, s)))
            assertEquals(Act.DISCONNECT, v.main.act)
        }
        val v = of<Screen.Setup>(UiInput(camera = CameraStatus(State.CONNECTING, CameraStage.JOIN_WIFI)))
        assertEquals(Msg(R.string.stage_wifi), v.body)
    }

    @Test
    fun cameraProblemsAreExplained() {
        for (x in CameraIssue.entries) {
            val v = of<Screen.Setup>(UiInput(camera = CameraStatus(State.ENDED, CameraStage.SEARCHING, x, "OsmoPocket4P-1")))
            assertEquals(Tone.BAD, v.banner!!.tone)
            assertEquals(if (x == CameraIssue.MULTIPLE) Act.CHOOSE_CAMERA else Act.CONNECT, v.main.act)
            if (x == CameraIssue.CHOSEN_NOT_FOUND) assertEquals(Act.CHOOSE_CAMERA, v.second!!.act)
        }
        val v = of<Screen.Setup>(UiInput(camera = CameraStatus(State.ENDED, CameraStage.SEARCHING, CameraIssue.UNSUPPORTED, "OsmoPocket4P-1")))
        assertEquals(Msg(R.string.issue_unsupported, "OsmoPocket4P-1"), v.banner!!.text)
    }

    @Test
    fun untestedCamerasWorkButAreFlagged() {
        for (m in CameraModel.entries) {
            val c = on.copy(id = CameraId("00:11:22:33:44:55", m))
            val warning = Banner(Msg(if (m == CameraModel.POCKET_3) R.string.banner_untested_mode else R.string.banner_untested, m.label)).takeIf { !m.verified }
            assertEquals(warning, of<Screen.Setup>(UiInput(camera = c, pose = good)).banner)
            val v = of<Screen.Ready>(ready.copy(camera = c))
            assertEquals(warning, v.banner)
            assertEquals(Act.START, v.main.act)
            // 真正的問題要優先顯示
            assertEquals(Banner(Msg(R.string.banner_mode)), of<Screen.Ready>(ready.copy(camera = c, pose = fpv)).banner)
        }
    }

    @Test
    fun wrongModeBlocksStartUntilSwitchedBack() {
        val v = of<Screen.Ready>(ready.copy(pose = fpv))
        assertFalse(v.main.enabled)
        assertEquals(Msg(R.string.btn_wait_mode), v.main.text)
        assertEquals(Banner(Msg(R.string.banner_mode)), v.banner)
        assertEquals(Btn(Msg(R.string.btn_start), Act.START), of<Screen.Ready>(ready).main)
    }

    @Test
    fun startNeedsPoseHeadAndRange() {
        assertFalse(of<Screen.Ready>(ready.copy(pose = null)).main.enabled)
        assertFalse(of<Screen.Ready>(ready.copy(headData = false)).main.enabled)
        assertEquals(Act.RECENTER, of<Screen.Ready>(ready.copy(pose = PoseStatus(true, false))).main.act)
    }

    @Test
    fun everyStopReasonHasOneWayOut() {
        val want = mapOf(
            Recovery.START to Act.START, Recovery.RECALIBRATE to Act.CALIBRATE, Recovery.RECONNECT to Act.START,
            Recovery.RESTORE_MODE to Act.START, Recovery.RECENTER to Act.START,
        )
        // 相機還連著、狀態都已恢復時
        for (s in StopReason.entries) assertEquals("$s", want[s.recovery], after(s).main.act)
        // 相機斷了，不管原因都要先重連
        for (s in StopReason.entries) for (c in listOf(null, on.copy(state = State.ENDED)))
            assertEquals("$s", Act.CONNECT, after(s, ready.copy(camera = c)).main.act)
        // 每個原因都有自己的說明
        assertEquals(StopReason.entries.size, StopReason.entries.map { UiMapper.reason(it) }.toSet().size)
    }

    @Test
    fun headReconnectAlwaysNeedsCalibration() {
        for (s in listOf(StopReason.HEAD_RESET, StopReason.HEAD_LOST)) {
            val v = after(s)
            assertEquals(Btn(Msg(R.string.btn_recalibrate), Act.CALIBRATE), v.main)
            assertFalse("不能繞過校正", v.more)
        }
        assertEquals(Act.CALIBRATE, after(StopReason.USER, ready.copy(calibrated = false)).main.act)
    }

    @Test
    fun leavingTheAppAsksToReconnect() {
        val v = after(StopReason.LEFT_APP, ready.copy(camera = null, pose = null, calibrated = false))
        assertEquals(Btn(Msg(R.string.btn_reconnect), Act.CONNECT), v.main)
        assertEquals(Msg(R.string.stop_left_app), v.body)
    }

    @Test
    fun modeChangeWaitsForStabilizedMode() {
        val waiting = after(StopReason.UNSUPPORTED_MODE, ready.copy(pose = fpv))
        assertEquals(Msg(R.string.stopped_title), waiting.title)
        assertEquals(Msg(R.string.stop_mode), waiting.body)
        assertFalse(waiting.main.enabled)
        val back = after(StopReason.UNSUPPORTED_MODE)
        assertTrue(back.main.enabled && back.main.act == Act.START)
        assertEquals(Tone.OK, back.banner!!.tone)
    }

    @Test
    fun onlyAUserStopOffersSaving() {
        for (s in StopReason.entries) assertEquals("$s", s == StopReason.USER, after(s).offerSave)
        val v = after(StopReason.USER)
        assertTrue(v.more)
        assertEquals(Msg(R.string.stop_user), v.body)
        assertTrue(of<Screen.Stopped>(ready.copy(last = LastRun(Job.FOLLOW, RunResult(StopReason.USER, "")), logSaved = true)).saved)
    }

    @Test
    fun unrestoredGimbalSettingsAreAlwaysReported() {
        val r = RunResult(StopReason.USER, "", restored = false)
        assertEquals(Banner(Msg(R.string.not_restored), Tone.BAD), of<Screen.Stopped>(ready.copy(last = LastRun(Job.FOLLOW, r))).banner)
        assertEquals(Banner(Msg(R.string.not_restored), Tone.BAD), of<Screen.More>(ready.copy(page = Page.MORE, moveResult = r)).banner)
    }

    @Test
    fun refusalsAndFailedRecenterHaveTheirOwnTitles() {
        assertEquals(Msg(R.string.stopped_refused), after(StopReason.UNSUPPORTED_MODE, refused = true).title)
        assertEquals(Msg(R.string.stopped_recenter), after(StopReason.RECENTER_TIMEOUT, job = Job.RECENTER).title)
        of<Screen.Ready>(ready.copy(last = LastRun(Job.RECENTER, RunResult(null, ""))))
    }

    @Test
    fun aMovingGimbalAlwaysShowsStop() {
        val messy = ready.copy(page = Page.PREFS, compatPassed = false, sensor = false, unlock = HeadUnlock.State.ADB_OFF, camera = null)
        of<Screen.Running>(messy.copy(job = Job.FOLLOW))
        of<Screen.Moving>(messy.copy(job = Job.MOVE))
        of<Screen.Moving>(messy.copy(job = Job.RECENTER))
    }

    @Test
    fun runningPhases() {
        fun run(s: RunState) = of<Screen.Running>(ready.copy(job = Job.FOLLOW, run = s))
        assertEquals(Phase.CENTERING, run(RunState(true, StartBlock.MOVING)).phase)
        assertEquals(Msg(R.string.block_moving), run(RunState(true, StartBlock.MOVING)).body)
        assertEquals(Phase.FOLLOWING, run(RunState(false)).phase)
        for (h in HoldReason.entries) {
            val v = run(RunState(false, hold = h))
            assertEquals(Phase.PAUSED, v.phase)
            assertEquals(h == HoldReason.HANDLE_TILT || h == HoldReason.HANDLE_JOINT, v.showHandle)
        }
    }

    @Test
    fun stopIsAlwaysReachable() {
        fun stop(p: Prefs, locked: Boolean) = of<Screen.Running>(ready.copy(job = Job.FOLLOW, prefs = p, locked = locked)).stop
        assertEquals(StopHold.HOLD, stop(Prefs(), false))
        assertEquals(StopHold.TAP, stop(Prefs(stopMode = StopMode.TAP), false))
        assertEquals(StopHold.LOCKED, stop(Prefs(stopMode = StopMode.TAP), true))
        assertEquals(400L, StopHold.HOLD.ms)
        assertTrue(StopHold.entries.all { it.ms <= 1500 })
    }

    @Test
    fun calibrationFollowsAllSevenSteps() {
        val steps = Calibrator.Step.entries.filter { it.ordinal < 7 }
        val shown = steps.map { of<Screen.Calibrating>(ready.copy(calibrated = false, step = it)) }
        assertEquals(
            listOf(R.string.cal_front, R.string.cal_turn, R.string.cal_back, R.string.cal_up, R.string.cal_back, R.string.cal_tilt, R.string.cal_back),
            shown.map { it.title.id },
        )
        assertEquals((0..6).toList(), shown.map { it.done })
        assertNull(shown[1].banner)
        assertNotNull(of<Screen.Calibrating>(ready.copy(step = Calibrator.Step.TURN, unresponsive = true)).banner)
        assertEquals(
            listOf(R.string.cal_more_turn, R.string.cal_more_up, R.string.cal_more_front),
            listOf(Calibrator.Step.TURN, Calibrator.Step.UP, Calibrator.Step.FRONT_3).map {
                of<Screen.Calibrating>(ready.copy(step = it, wrongPose = true)).banner!!.text.id
            },
        )
    }

    @Test
    fun headProblemsAreExplained() {
        val noData = UiInput(camera = on, pose = good, headData = false)
        assertEquals(Act.BLUETOOTH, of<Screen.Setup>(noData).main.act)
        for (h in HeadIssue.entries - HeadIssue.PUT_IN_CASE) assertNotNull("$h", of<Screen.Setup>(noData.copy(headIssue = h)).banner)
        // 放回充電盒的提醒直接當標題；還沒連相機時才用橫幅
        val case = of<Screen.Setup>(noData.copy(headIssue = HeadIssue.PUT_IN_CASE))
        assertEquals(Msg(R.string.setup_case), case.title)
        assertNull(case.banner)
        assertEquals(Banner(Msg(R.string.hid_case), Tone.WARN), of<Screen.Setup>(UiInput(headData = false, headIssue = HeadIssue.PUT_IN_CASE)).banner)
        val back = UiInput(camera = on, pose = good)
        assertEquals(Msg(R.string.drift_banner), of<Screen.Setup>(back.copy(drifting = true)).banner!!.text)
        for (g in GestureIssue.entries) assertNotNull(of<Screen.Setup>(back.copy(gestureIssue = g)).banner)
        for (c in CalibrationLost.entries) assertNotNull(of<Screen.Setup>(back.copy(calibrationLost = c)).banner)
        assertEquals(Msg(R.string.drift_banner), of<Screen.Ready>(ready.copy(drifting = true)).banner!!.text)
    }

    @Test
    fun compatibilityStopsUnsupportedHeadsets() {
        fun c(h: HeadsetCheck, denied: Boolean = false) =
            of<Screen.Compatibility>(UiInput(compatPassed = false, headset = h, headsetName = "X", bluetoothDenied = denied))
        assertEquals(Act.ALLOW_BLUETOOTH, c(HeadsetCheck.NO_PERMISSION).main.act)
        assertEquals(Act.APP_SETTINGS, c(HeadsetCheck.NO_PERMISSION, true).main.act)
        for (h in listOf(HeadsetCheck.NONE, HeadsetCheck.NO_HEAD_TRACKING)) assertEquals(Act.BLUETOOTH, c(h).main.act)
        assertEquals(Act.PASS_COMPAT, c(HeadsetCheck.KNOWN).main.act)
        assertNotNull("未測試要提醒", c(HeadsetCheck.UNTESTED).banner)
        assertEquals("相機要等連線才知道", Tone.PLAIN, c(HeadsetCheck.KNOWN).rows.last().tone)
    }

    @Test
    fun guideCoversFirstPairingAndReboot() {
        val base = UiInput(sensor = false, headData = false, paired = false, unlock = HeadUnlock.State.NOT_PAIRED)
        val first = of<Screen.PairGuide>(base)
        assertEquals(3, first.steps.size)
        assertEquals(Act.PAIR, first.main.act)
        assertEquals(StepStatus.CURRENT, of<Screen.PairGuide>(base.copy(note = HelperStore.Note.FOUND)).steps[1].status)
        assertEquals(Act.APP_SETTINGS, of<Screen.PairGuide>(base.copy(note = HelperStore.Note.NEED_NOTIFICATION)).main.act)
        val reboot = base.copy(paired = true, unlock = HeadUnlock.State.ADB_OFF)
        assertEquals(Act.OPEN_ADB, of<Screen.PairGuide>(reboot).main.act)
        assertEquals(Act.PAIR, of<Screen.PairGuide>(reboot).second!!.act)
        for (s in listOf(HeadUnlock.State.ADB_FAILED, HeadUnlock.State.NO_START, HeadUnlock.State.FAILED)) {
            val v = of<Screen.PairGuide>(reboot.copy(unlock = s, note = HelperStore.Note.PAIRED))
            assertEquals(Act.START_HELPER, v.main.act)
            assertEquals(Tone.BAD, v.banner!!.tone)
        }
    }

    @Test
    fun guideDoesNotFlickerWhileRetrying() {
        val i = UiInput(sensor = false, headData = false, unlock = HeadUnlock.State.CHECKING)
        assertFalse(of<Screen.PairGuide>(i.copy(guidePending = true)).main.enabled)
        of<Screen.Setup>(i) // 平常打開 App 時直接到準備畫面
        // 感測器還在就能繼續用，只提醒
        val v = of<Screen.Ready>(ready.copy(unlock = HeadUnlock.State.ADB_OFF))
        assertEquals(Msg(R.string.unlock_reminder), v.banner!!.text)
        assertTrue(v.main.enabled)
    }

    @Test
    fun morePages() {
        assertFalse(of<Screen.More>(UiInput(page = Page.MORE)).canTest)
        assertTrue(of<Screen.More>(ready.copy(page = Page.MORE)).canTest)
        val failed = ready.copy(page = Page.MORE, moveResult = RunResult(StopReason.WRONG_DIRECTION, ""))
        assertEquals(Msg(R.string.test_failed, Msg(R.string.stop_wrong_way)), of<Screen.More>(failed).banner!!.text)
        for (p in Page.entries) UiMapper.map(ready.copy(page = p))
        assertNotNull(of<Screen.Logs>(ready.copy(page = Page.LOGS, logProblem = Incidents.Problem.FULL)).banner)
    }

    @Test
    fun cameraPageListsOrShowsTheCurrentOne() {
        val id = CameraId("00:11:22:33:44:55", CameraModel.POCKET_4, "1A2B")
        val page = UiInput(page = Page.CAMERAS)
        val rows = listOf(CameraRow(id, Signal.STRONG, true))
        assertEquals(Screen.Cameras(rows, null, null), of<Screen.Cameras>(page.copy(nearby = rows)))
        // 上次連線失敗後也要能選
        assertEquals(rows, of<Screen.Cameras>(page.copy(nearby = rows, camera = on.copy(state = State.ENDED, issue = CameraIssue.MULTIPLE))).list)
        assertEquals(Msg(R.string.issue_bluetooth_off), of<Screen.Cameras>(page.copy(scanIssue = CameraIssue.BLUETOOTH_OFF)).banner!!.text)
        assertEquals(Act.APP_SETTINGS, of<Screen.Cameras>(page.copy(bluetoothDenied = true)).main!!.act)
        val now = of<Screen.CurrentCamera>(page.copy(camera = on.copy(id = id)))
        assertTrue(now.connected)
        assertEquals("Osmo Pocket 4 · 1A2B", now.name)
        assertEquals(Msg(R.string.stage_wifi), of<Screen.CurrentCamera>(page.copy(camera = CameraStatus(State.CONNECTING, CameraStage.JOIN_WIFI))).status)
        of<Screen.Running>(ready.copy(page = Page.CAMERAS, job = Job.FOLLOW))
    }

    @Test
    fun moreShowsTheRememberedCamera() {
        val id = CameraId("00:11:22:33:44:55", CameraModel.POCKET_4)
        val v = of<Screen.More>(UiInput(page = Page.MORE, chosen = id))
        assertEquals("Osmo Pocket 4 · 4455", v.camera)
        assertTrue(v.canChoose)
        // 引導畫面看不到連線進度，所以要先完成
        assertFalse(of<Screen.More>(UiInput(page = Page.MORE, sensor = false, unlock = HeadUnlock.State.ADB_OFF)).canChoose)
        assertEquals("0.10.0", of<Screen.About>(UiInput(page = Page.ABOUT, version = "0.10.0")).version)
    }

    @Test
    fun calibrationWaitsUntilTrackingIsSteady() {
        val i = UiInput(camera = on, pose = good, steady = false)
        for (d in listOf(true, false)) {
            val v = of<Screen.Setup>(i.copy(drifting = d))
            assertFalse(v.main.enabled)
            assertEquals(Act.NONE, v.main.act)
            assertEquals(Msg(R.string.setup_steady), v.title)
        }
        assertEquals(Act.CONNECT, of<Screen.Setup>(UiInput(steady = false)).main.act) // 等的時候可以先連相機
        assertEquals(Msg(R.string.drift_banner), of<Screen.Calibrating>(ready.copy(step = Calibrator.Step.UP, drifting = true)).banner!!.text)
        assertFalse(of<Screen.Calibrating>(ready.copy(step = Calibrator.Step.UP, tilt = false)).tilt)
    }

    @Test
    fun followingExplainsTheEarbudTap() {
        val run = ready.copy(job = Job.FOLLOW, run = RunState(false))
        assertEquals(Msg(R.string.run_tap_hint), of<Screen.Running>(run).body)
        assertNull(of<Screen.Running>(run.copy(prefs = Prefs(earbudTap = false))).body)
        assertEquals(Msg(R.string.run_realigning), of<Screen.Running>(run.copy(run = RunState(false, realigning = true))).body)
    }
}
