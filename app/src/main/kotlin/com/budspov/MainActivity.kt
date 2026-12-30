package com.budspov

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.LocaleManager
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.hardware.Sensor
import android.hardware.SensorManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.LocaleList
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import java.util.Locale

/** 生命週期、權限、震動和背景回呼。顯示哪個畫面由 [UiMapper] 決定，怎麼畫由 [ScreenHost] 負責。 */
class MainActivity : Activity(), UiActions {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var tracker: HeadTracker
    private lateinit var unlock: HeadUnlock
    private lateinit var store: PrefsStore
    private lateinit var host: ScreenHost
    private val hidRetry = HidRetry()
    private val hidStall = HidStall()
    private val silence = SilentAudio()
    private val taps by lazy { EarbudTaps(this, handler, ::onEarbudTap) }
    private var realigned: CameraSession.Realigned? = null
    private var silenceFor: Any? = null
    private var sensorAt: Double? = null
    private var dataAt: Double? = null
    private var headIssue: HeadIssue? = null
    private var handleWaiting = false
    private var leaving = false
    private var unresponsive = false
    private var wrongPose = false
    private val audio: AudioManager by lazy { getSystemService(AudioManager::class.java) }
    private val vibrator: Vibrator by lazy { getSystemService(VibratorManager::class.java).defaultVibrator }

    private val feed = HeadFeed()
    @Volatile private var headInput: HeadInput? = null // 相機執行緒會讀
    private var wasArmed = false

    private var camera: CameraSession? = null
    private var chosen: CameraId? = null // 上次連上的，或剛選的；選的那台連上後才存起來
    private var scan: CameraScan? = null // 只在相機頁開著時掃描
    private var scanIssue: CameraIssue? = null
    private var camerasFrom: Page? = null // 相機頁從哪裡進去，返回就回哪裡
    private val version by lazy { packageManager.getPackageInfo(packageName, 0).versionName.orEmpty() }
    private var bluetoothDenied = false
    private var poseSeen = 0
    private var poseRate = 0.0

    private var sensor: Sensor? = null
    private var last: HeadSample? = null
    private var speed = 0.0 // 度/秒，由前後兩筆姿態算出
    private var count = 0
    private var rate = 0.0
    private var windowStart = 0L

    private var calibrator: Calibrator? = null
    private var axes: Axes? = null
    private var center: Quat? = null
    private var leak: Double? = null
    private var gestureIssue: GestureIssue? = null
    private var calibrationLost: CalibrationLost? = null

    private var page: Page? = null
    private var headset = HeadsetCheck.NO_PERMISSION
    private var headsetName = ""
    private var guidePending = false
    private var locked = false
    private var lastRun: LastRun? = null
    private var moveResult: RunResult? = null
    private var logSaved = false
    private var seen: CameraSession.Finished? = null

    private val onBack = OnBackInvokedCallback { onBackPress() }
    private val backGuard = BackGuard()
    private var backRegistered = false

    // 離開 App 後保留連線
    private var linkService = false
    private var leftAt = 0L
    private val wakeLock by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "budspov:link").apply { setReferenceCounted(false) }
    }
    private val away = object : Runnable {
        override fun run() {
            val state = camera?.state
            if (!KeepLink.over(leftAt, SystemClock.elapsedRealtime(), state)) {
                handler.postDelayed(this, 1000)
                return
            }
            Trace.i("background link over: $state")
            if (state != CameraSession.State.ENDED) disconnectCamera() // 自己斷線的留著，回來才看得到原因
            keepAlive()
            releaseBackground()
            releaseHead()
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            if (now - windowStart >= 1000) {
                rate = count * 1000.0 / (now - windowStart)
                count = 0
                windowStart = now
                val poses = camera?.link?.poseCount ?: 0
                poseRate = maxOf(0, poses - poseSeen) * 1.0
                poseSeen = poses
                tracker.refresh()
                reconnectHead()
                Trace.i("sensor=${sensor?.name} rate=${f1(rate)} step=${calibrator?.step} look=${currentLook()}")
                keepAlive()
                camera?.let { Trace.i("camera=${it.state} poseRate=$poseRate pose=${it.link?.freshPose()}") }
            }
            // 校正途中資料中斷就重來；已校正時只暫停顯示，資料恢復後繼續
            val s = last
            if (calibrator != null && s != null && now - s.receivedAtMs > CALIBRATION_GAP_MS) {
                invalidate(CalibrationLost.DATA_GAP)
            }
            val waiting = camera?.waitingForHandle == true
            if (waiting != handleWaiting) {
                handleWaiting = waiting
                // 暫停：長震兩下；繼續：短震一下（按停止或出現異常而結束時不震）
                if (waiting) buzzTwice() else if (camera?.job == CameraSession.Job.FOLLOW) buzz(150)
            }
            render(now)
            handler.postDelayed(this, 50)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        Trace.init(this)
        store = PrefsStore(getPreferences(MODE_PRIVATE))
        chosen = store.camera
        host = ScreenHost(this, this)
        host.applyTheme(store.current.theme)
        tracker = HeadTracker(
            // 系統不會在取消回呼時解除內部的廣播接收器，用 application context 才不會洩漏 Activity
            // 每次建立新的 context，才會拿到新的 SensorManager
            { applicationContext.createAttributionContext(null).getSystemService(SensorManager::class.java) }, handler,
            onSensor = {
                sensor = it
                sensorAt = if (it == null) null else monotonic()
                dataAt = null
                headIssue = null
                last = null
                feed.sensorChanged()
                headInput = null
                // 重新註冊後座標會歸零，舊的正前方不能再用
                invalidate(CalibrationLost.RECONNECTED)
                Trace.i("sensor changed: $it")
            },
            onSample = ::onSample,
        )
        unlock = HeadUnlock(applicationContext) { tracker.reload() }
        if (unlock.paired) store.compatPassed = true // 以前就在用的人不用再檢查
        unlock.start()
        LinkService.onDisconnect = disconnect
    }

    /** 通知上的「中斷連線」，或 App 被滑掉。 */
    private val disconnect: () -> Unit = { disconnectCamera() }

    override fun onStart() {
        super.onStart()
        releaseBackground()
    }

    override fun onResume() {
        super.onResume()
        leaving = false
        count = 0
        rate = 0.0
        windowStart = SystemClock.elapsedRealtime()
        if (CAMERA_PERMISSIONS.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) bluetoothDenied = false
        if (!store.compatPassed) checkHeadset()
        tracker.start()
        unlock.retry()
        handler.post(tick)
    }

    override fun onPause() {
        // 感測器先留著，真的離開（onStop）才由 [away] 決定要不要停：系統視窗只會觸發 onPause，
        // 停掉再重新註冊會讓座標歸零，耳機也常會漂移幾十秒。雲台一定停止
        calibrator = null
        taps.stop()
        camera?.let {
            // 先記下原因；保留連線時，回來會換成真正的結果
            if (it.job == CameraSession.Job.FOLLOW) {
                lastRun = LastRun(CameraSession.Job.FOLLOW, RunResult(StopReason.LEFT_APP, "已停止：離開 App"))
            }
            it.stopJob(leaving = true)
        }
        handler.removeCallbacks(tick)
        stopScan()
        super.onPause()
    }

    // 系統的權限與 Wi-Fi 視窗只會觸發 onPause，所以離開 App（onStop）才開始計時
    override fun onStop() {
        super.onStop()
        Trace.incidents?.flush()
        leftAt = SystemClock.elapsedRealtime()
        if (camera?.state == CameraSession.State.CONNECTED) wakeLock.acquire(KeepLink.KEEP_MS + 10_000) // 關螢幕時也要持續回應相機
        away.run()
    }

    private fun releaseHead() {
        leaving = true
        silence.stop()
        tracker.stop()
    }

    private fun releaseBackground() {
        handler.removeCallbacks(away)
        if (wakeLock.isHeld) wakeLock.release()
    }

    /** 相機連著就掛通知。要在 App 還在畫面上時啟動，到背景才啟動可能被系統拒絕。 */
    private fun keepAlive() {
        val state = camera?.state
        if (state == CameraSession.State.CONNECTED && !linkService) {
            linkService = true
            LinkService.start(this)
        } else if (linkService && (state == null || state == CameraSession.State.ENDED)) {
            linkService = false
            LinkService.stop(this)
        }
    }

    override fun onDestroy() {
        taps.stop()
        releaseBackground()
        releaseHead()
        if (LinkService.onDisconnect === disconnect) LinkService.onDisconnect = null
        if (linkService) LinkService.stop(this)
        camera?.close()
        unlock.close()
        super.onDestroy()
    }

    /** 語言、深淺色和字級改變時只重畫，不重建 Activity，否則相機會斷線。 */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        host.applyTheme(store.current.theme)
    }

    /** 耳機自己連上時，手機不會接頭部動作通道；沒有感測器就由背景小程式補接。 */
    private fun reconnectHead() {
        val connected = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .filter { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }.map { it.id }.ifEmpty { null }
        if (connected == null) headIssue = null
        // 重新註冊時感測器會短暫消失，所以只在耳機斷線或更換時停止
        if (connected != silenceFor) silence.stop()
        if (connected != null && sensor != null && !silence.playing) {
            silence.start()
            silenceFor = connected
        }
        val moving = camera.let { it != null && it.job != CameraSession.Job.NONE }
        val ready = unlock.state == HeadUnlock.State.DONE
        val busy = moving || unlock.busy
        val now = monotonic()
        when (hidStall.next(now, connected, ready, sensorAt, dataAt, busy)) {
            HidStall.Step.NONE -> Unit
            HidStall.Step.REREGISTER -> {
                Trace.i("no data: reregister")
                Trace.trigger(Incidents.Reason.NO_DATA, "reregister")
                tracker.reregister()
                headIssue = HeadIssue.REREGISTERING
                return
            }
            HidStall.Step.RESTART -> {
                headIssue = HeadIssue.RESTARTING
                Trace.trigger(Incidents.Reason.NO_DATA, "restart hid")
                unlock.connectHid(restart = true) { if (last == null) headIssue = issueOf(it) }
                return
            }
        }
        if (!hidRetry.due(now, connected, ready, sensor != null, busy)) return
        headIssue = HeadIssue.CONNECTING
        unlock.connectHid {
            if (it.final) hidRetry.giveUp()
            if (sensor == null) headIssue = issueOf(it)
        }
    }

    private fun issueOf(r: HidLink.Result) = when (r) {
        HidLink.Result.CONNECTED -> HeadIssue.WAITING_DATA
        HidLink.Result.NO_HEADSET -> HeadIssue.NO_HEADSET
        HidLink.Result.SWITCHED_OFF -> HeadIssue.SWITCHED_OFF
        HidLink.Result.REJECTED, HidLink.Result.TIMED_OUT, HidLink.Result.ERROR -> HeadIssue.FAILED
    }

    // ---- 畫面上的動作 ----

    override fun act(a: Act) {
        when (a) {
            Act.NONE -> Unit
            Act.PASS_COMPAT -> store.compatPassed = true
            Act.ALLOW_BLUETOOTH -> requestPermissions(CAMERA_PERMISSIONS, REQUEST_HEADSET)
            Act.PAIR -> startPairing()
            Act.OPEN_ADB -> openDeveloperSettings()
            Act.START_HELPER -> startHelper()
            Act.BLUETOOTH -> startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            Act.APP_SETTINGS -> {
                HelperStore.clearNote()
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            }
            Act.CONNECT -> onConnect()
            Act.DISCONNECT -> {
                disconnectCamera()
                if (page == Page.CAMERAS) page = null
            }
            Act.CHOOSE_CAMERA -> open(Page.CAMERAS)
            Act.CHANGE_CAMERA -> { // 留在相機頁，接著就會開始找附近的相機
                disconnectCamera()
                askToScan()
            }
            Act.CALIBRATE -> startCalibration()
            Act.CANCEL_CALIBRATION -> calibrator = null
            Act.START -> startFollow()
            Act.STOP -> camera?.stopJob()
            Act.RECENTER -> camera?.recenter()
            Act.TEST_MOVE -> {
                moveResult = null
                camera?.startMove()
            }
            Act.SAVE_LOG -> {
                buzz(50)
                logSaved = true
                Trace.trigger(Incidents.Reason.MANUAL, "button")
            }
        }
    }

    override fun open(p: Page?) {
        if (p == Page.MORE && page == null) moveResult = null
        if (p == Page.CAMERAS && page != p) {
            camerasFrom = page
            if (!linked()) askToScan()
        }
        page = p
    }

    override fun pick(camera: CameraId) {
        if (linked()) return
        chosen = camera
        page = null
        stopScan() // 先停掉，連線時會自己再找一次
        connectCamera()
    }

    override fun back() {
        when {
            page == Page.MORE -> page = null
            page == Page.CAMERAS -> page = camerasFrom
            page != null -> page = Page.MORE
            calibrator != null -> calibrator = null
        }
    }

    private fun canGoBack() = job() == CameraSession.Job.NONE && (page != null || calibrator != null)
    private fun linked() = camera.let { it != null && it.state != CameraSession.State.ENDED }

    /** 系統的返回。主畫面一律按第二次才離開；用 moveTaskToBack，畫面不會被關掉，連線才留得住。 */
    private fun onBackPress() {
        Trace.i("back: page=$page job=${job()}")
        if (locked && job() != CameraSession.Job.NONE) { // 鎖定時返回不動作；停止鈕仍然可以按
            Toast.makeText(this, R.string.locked_hint, Toast.LENGTH_SHORT).show()
            return
        }
        if (canGoBack()) return back()
        if (job() == CameraSession.Job.MOVE) { // 雲台測試是從「更多」進去的：先停下來，再回到「更多」
            camera?.stopJob()
            return
        }
        if (backGuard.press(SystemClock.elapsedRealtime())) {
            moveTaskToBack(true)
            return
        }
        val text = when {
            job() != CameraSession.Job.NONE -> R.string.back_again_moving
            linked() -> R.string.back_again
            else -> R.string.back_again_plain
        }
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }

    /**
     * 有些系統（vivo Android 17）會忽略設定檔的 enableOnBackInvokedCallback，[onBack] 收不到，返回仍走這裡。
     * 新式返回有作用時系統不會呼叫這裡，所以不會重複。
     */
    @Deprecated("Deprecated in Java")
    @SuppressLint("GestureBackNavigation")
    override fun onBackPressed() {
        @Suppress("DEPRECATION")
        onBackPress()
    }

    override fun lock(on: Boolean) {
        locked = on
        buzz(50)
    }

    private fun job() = camera?.job ?: CameraSession.Job.NONE

    override fun change(p: Prefs) {
        val before = store.current
        if (store.update(p, job()) && p.theme != before.theme) host.applyTheme(p.theme)
    }

    override fun language(tag: String) {
        if (!Prefs.canEdit(job())) return
        getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags(tag)
    }

    private fun currentLanguage() = getSystemService(LocaleManager::class.java).applicationLocales.takeIf { !it.isEmpty }?.get(0)?.language.orEmpty()

    /** 和手機自己的無線偵錯配對，只需要做一次。配對碼在通知裡輸入，因為離開配對視窗它就會失效。 */
    private fun startPairing() {
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFY)
        }
        startForegroundService(Intent(this, PairService::class.java))
        HelperStore.note(HelperStore.Note.WAITING)
        openDeveloperSettings()
    }

    private fun startHelper() {
        HelperStore.clearNote()
        // 無線偵錯沒開就帶去打開，回到 App 時會自動再試
        if (Settings.Global.getInt(contentResolver, "adb_wifi_enabled", 0) == 1) unlock.retry() else openDeveloperSettings()
    }

    /** 請設定頁直接捲到「無線偵錯」。這是沒有公開的參數，不支援的手機會忽略，停在頁面最上方。 */
    private fun openDeveloperSettings() {
        val key = ":settings:fragment_args_key"
        val intent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK) // 已經開著的設定頁不會重新捲動
            .putExtra(key, ADB_WIRELESS)
            .putExtra(":settings:show_fragment_args", Bundle().apply { putString(key, ADB_WIRELESS) })
        runCatching { startActivity(intent) }.onFailure { HelperStore.note(HelperStore.Note.OPEN_SETTINGS_YOURSELF) }
    }

    /** 找手機配對過的耳機。只看有沒有頭部動作的服務；真的能不能用，要收到資料才知道。 */
    @SuppressLint("MissingPermission")
    private fun checkHeadset() {
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            headset = HeadsetCheck.NO_PERMISSION
            return
        }
        val bonded = runCatching { getSystemService(BluetoothManager::class.java).adapter?.bondedDevices }.getOrNull().orEmpty()
            .filter { it.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.AUDIO_VIDEO }
        fun hid(d: BluetoothDevice) = d.uuids.orEmpty().any { it.toString().startsWith("00001124", true) }
        fun known(d: BluetoothDevice) = d.name.orEmpty().contains("LinkBuds S", true)
        val best = bonded.firstOrNull { hid(it) && known(it) } ?: bonded.firstOrNull(::hid) ?: bonded.firstOrNull()
        headsetName = best?.name.orEmpty()
        headset = when {
            best == null -> HeadsetCheck.NONE
            !hid(best) -> HeadsetCheck.NO_HEAD_TRACKING
            known(best) -> HeadsetCheck.KNOWN
            else -> HeadsetCheck.UNTESTED
        }
    }

    // ---- 相機 ----

    private fun onConnect() {
        val missing = CAMERA_PERMISSIONS.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) connectCamera() else requestPermissions(missing.toTypedArray(), REQUEST_CAMERA)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        val granted = results.isNotEmpty() && results.all { it == PackageManager.PERMISSION_GRANTED }
        when (code) {
            REQUEST_NOTIFY -> if (granted) startPairing() else HelperStore.note(HelperStore.Note.NEED_NOTIFICATION)
            REQUEST_CAMERA -> {
                bluetoothDenied = !granted
                if (granted) connectCamera()
            }
            REQUEST_SCAN -> bluetoothDenied = !granted
            REQUEST_HEADSET -> {
                bluetoothDenied = !granted
                checkHeadset()
            }
        }
    }

    private fun connectCamera() {
        lastRun = null
        poseSeen = 0
        camera?.close()
        camera = CameraSession(this, chosen)
    }

    private fun canScan() = CAMERA_PERMISSIONS.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private fun askToScan() {
        if (!canScan()) requestPermissions(CAMERA_PERMISSIONS, REQUEST_SCAN)
    }

    /** 相機頁開著、又沒有連線時才掃描。失敗後不自動重試，離開再進來才會。 */
    private fun updateScan() {
        if (page != Page.CAMERAS || linked() || !canScan()) return stopScan()
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter?.isEnabled != true) {
            stopScan()
            scanIssue = CameraIssue.BLUETOOTH_OFF
            return
        }
        val s = scan ?: CameraScan(adapter).takeIf { it.start() }?.also { scan = it }
        scanIssue = if (s == null || s.failure != null) CameraIssue.BLUETOOTH_FAILED else null
    }

    private fun stopScan() {
        scan?.close()
        scan = null
        scanIssue = null
    }

    /** 連上了才記住。這次沒收到名稱時，保留之前的 4 碼。 */
    private fun rememberCamera(c: CameraSession) {
        val found = c.found?.takeIf { c.state == CameraSession.State.CONNECTED } ?: return
        chosen = if (found.tag.isEmpty() && chosen?.address == found.address) found.copy(tag = chosen!!.tag) else found
        store.camera = chosen
    }

    private fun disconnectCamera() {
        camera?.close()
        camera = null
        keepAlive()
    }

    /** 跟隨中點了一下耳機。結果在 [render] 裡處理。 */
    private fun onEarbudTap() {
        Trace.i("earbud tap armed=${camera?.armed}")
        camera?.realign()
    }

    private fun startFollow() {
        val c = camera ?: return
        val a = axes ?: return
        c.startFollow(a, store.current.followSettings()) { headInput }
        if (c.job != CameraSession.Job.FOLLOW) return
        lastRun = null
        locked = false
        logSaved = false
    }

    private fun onFinished(f: CameraSession.Finished) {
        when (f.job) {
            CameraSession.Job.MOVE -> moveResult = f.result
            CameraSession.Job.FOLLOW -> lastRun = LastRun(f.job, f.result)
            CameraSession.Job.RECENTER -> lastRun = LastRun(f.job, f.result).takeIf { f.result.stop != null }
            CameraSession.Job.NONE -> Unit
        }
        locked = false
        logSaved = false
    }

    private fun onSample(s: HeadSample) {
        val before = last
        last = s
        dataAt = monotonic()
        headIssue = null
        count++
        val drifting = headInput?.drifting == true
        val input = feed.add(s.q, s.sensorNs / 1e9, s.discontinuity, monotonic())
        headInput = input
        if ((input.drifting == true) != drifting) Trace.w("drifting=${input.drifting} rate=${f1(feed.driftRate)}")
        if (before != null && s.sensorNs > before.sensorNs) {
            speed = before.q.angleTo(s.q) * 1e9 / (s.sensorNs - before.sensorNs)
        }
        if (s.discontinuity) {
            invalidate(CalibrationLost.RESET)
            return
        }
        if (before != null && s.receivedAtMs - before.receivedAtMs > KeepLink.HEAD_GAP_MS) invalidate(CalibrationLost.DATA_GAP)
        if (input.drifting == true && !drifting) Trace.trigger(Incidents.Reason.DRIFT, "rate=${f1(feed.driftRate)}")
        val c = calibrator ?: return
        if (c.feed(s.sensorNs, s.q, input.drifting)) {
            buzz(if (c.finished) 500 else 150)
            Trace.i("calibration step → ${c.step}")
        }
        if (c.wrongPose && !wrongPose) c.describe(s.q).let {
            Trace.i("calibration pose $it")
            Trace.incidents?.fact("calibration pose", it)
        }
        wrongPose = c.wrongPose
        if (c.unresponsive && !unresponsive) Trace.trigger(Incidents.Reason.FAKE_ANGLE, "step=${c.step}")
        unresponsive = c.unresponsive
        if (c.finished) finishCalibration(c)
    }

    /** 不用觸控回饋：使用者關掉「觸控震動」時會被系統擋掉。 */
    private fun buzz(ms: Long) = vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
    private fun buzzTwice() = vibrate(VibrationEffect.createWaveform(longArrayOf(0, 350, 200, 350), -1))

    private fun vibrate(e: VibrationEffect) {
        if (store.current.haptics) vibrator.vibrate(e, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_NOTIFICATION))
    }

    private fun startCalibration() {
        if (job() != CameraSession.Job.NONE || last == null) return
        buzz(50)
        axes = null
        center = null
        leak = null
        gestureIssue = null
        calibrationLost = null
        lastRun = null
        calibrator = Calibrator(usual = Calibrator.usualFor(sensor?.name))
        unresponsive = false
        wrongPose = false
    }

    private fun finishCalibration(c: Calibrator) {
        calibrator = null
        val a = c.axes
        if (a == null) {
            gestureIssue = c.issue ?: GestureIssue.UNCLEAR
            Trace.w("calibration failed: ${c.error}")
            return
        }
        axes = a
        center = c.center
        leak = c.leak
        val previous = loadAxes()
        Trace.i("axes=$a leak=${c.leak} previous=$previous diff=${previous?.differenceTo(a)}")
        Trace.incidents?.fact("axes", "$a center=$center leak=${c.leak}")
        saveAxes(a)
    }

    /** 目前的校正或校正流程不能再用。 */
    private fun invalidate(why: CalibrationLost) {
        if (calibrator == null && axes == null) return
        calibrator = null
        axes = null
        center = null
        leak = null
        calibrationLost = why.takeIf { !leaving }
        Trace.w("calibration invalidated: $why leaving=$leaving")
        if (!leaving) Trace.trigger(Incidents.Reason.HEAD_LOST, why.name)
    }

    private fun currentLook(): Look? {
        val s = last ?: return null
        if (SystemClock.elapsedRealtime() - s.receivedAtMs > STALE_MS) return null
        return axes?.look(s.q, center ?: return null)
    }

    // 上次的軸向只用來比較「重新戴上後會不會變」，不會直接拿來用
    private fun saveAxes(a: Axes) = getPreferences(MODE_PRIVATE).edit()
        .putString("axes", listOf(a.right.x, a.right.y, a.right.z, a.up.x, a.up.y, a.up.z).joinToString(","))
        .putBoolean("invert", a.invert)
        .apply()

    private fun loadAxes(): Axes? {
        val p = getPreferences(MODE_PRIVATE)
        val v = p.getString("axes", null)?.split(',')?.map { it.toDouble() } ?: return null
        return Axes(Vec(v[0], v[1], v[2]), Vec(v[3], v[4], v[5]), p.getBoolean("invert", false))
    }

    private fun render(now: Long) {
        updateScan()
        val c = camera
        c?.let(::rememberCamera)
        // 先讀 job 再讀結果：結果一定比 job 變成 NONE 更早寫好
        val job = c?.job ?: CameraSession.Job.NONE
        c?.finished?.takeIf { it !== seen }?.let {
            seen = it
            onFinished(it)
        }
        // 開始與停止用震動提醒，不必看手機
        val armed = c?.armed == true
        if (armed != wasArmed) {
            buzz(if (armed) 150 else 500)
            if (armed) center = last?.q
            wasArmed = armed
        }
        c?.realigned?.takeIf { it !== realigned }?.let {
            realigned = it
            if (it.ok) {
                buzz(150)
                center = last?.q
            } else if (job == CameraSession.Job.FOLLOW) {
                Toast.makeText(this, R.string.realign_failed, Toast.LENGTH_SHORT).show()
            }
        }
        if (job == CameraSession.Job.FOLLOW && store.current.earbudTap) taps.start() else taps.stop()
        if (!unlock.working) guidePending = unlock.state != HeadUnlock.State.DONE
        val s = last
        val pose = c?.link?.freshPose()
        val logs = Trace.incidents
        val screen = UiMapper.map(
            UiInput(
                page = page,
                prefs = store.current,
                language = if (page == Page.PREFS) currentLanguage() else "",
                androidRelease = Build.VERSION.RELEASE,
                compatPassed = store.compatPassed,
                headset = headset,
                headsetName = headsetName,
                unlock = unlock.state,
                paired = unlock.paired,
                guidePending = guidePending,
                note = HelperStore.note,
                sensor = sensor != null,
                headData = s != null && now - s.receivedAtMs <= CALIBRATION_GAP_MS,
                headIssue = if (hidStall.remind && headIssue?.needsUser != true) HeadIssue.PUT_IN_CASE else headIssue,
                drifting = headInput?.drifting == true,
                steady = feed.steady,
                bluetoothDenied = bluetoothDenied,
                camera = c?.let { CameraStatus(it.state, it.stage, it.issue, it.detail, it.vpnActive, it.found) },
                chosen = chosen,
                nearby = scan?.list?.rows(now, store.camera?.address).orEmpty(),
                scanIssue = scanIssue,
                version = version,
                pose = pose?.let { PoseStatus(it.canFollow, it.inReach) },
                job = job,
                run = c?.runState ?: RunState(centering = true),
                locked = locked,
                step = calibrator?.step,
                tilt = calibrator?.tilt != false,
                unresponsive = calibrator?.unresponsive == true,
                wrongPose = calibrator?.wrongPose == true,
                calibrated = axes != null,
                gestureIssue = gestureIssue,
                calibrationLost = calibrationLost,
                last = lastRun,
                moveResult = moveResult,
                logSaved = logSaved,
                logs = logs?.count ?: 0,
                lastLog = logs?.lastFile,
                logProblem = logs?.problem,
            )
        )
        host.show(
            screen,
            Live(
                look = currentLook(), pose = pose, headRate = rate, headSpeed = speed, headAgeMs = s?.let { now - it.receivedAtMs },
                poseRate = poseRate, helper = unlock.state == HeadUnlock.State.DONE, sensor = sensor != null,
                calibrationError = leak, speedLimit = store.current.speed.degPerSec,
            ),
        )
        registerBack(true)
    }

    private fun registerBack(want: Boolean) {
        if (want == backRegistered) return
        backRegistered = want
        if (want) onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, onBack)
        else onBackInvokedDispatcher.unregisterOnBackInvokedCallback(onBack)
    }

    private fun f1(x: Double) = "%.1f".format(Locale.US, x)

    private companion object {
        const val STALE_MS = 200L
        const val CALIBRATION_GAP_MS = 1000L
        const val REQUEST_CAMERA = 1
        const val REQUEST_NOTIFY = 2
        const val REQUEST_HEADSET = 3
        const val REQUEST_SCAN = 4
        const val ADB_WIRELESS = "toggle_adb_wireless"
        val CAMERA_PERMISSIONS = arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    }
}
