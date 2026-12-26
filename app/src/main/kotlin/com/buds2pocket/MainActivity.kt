package com.buds2pocket

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.hardware.Sensor
import android.hardware.SensorManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.util.Log
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale
import kotlin.math.abs

/** 第 6 步：先連相機，再校正頭部，然後讓雲台跟隨頭部。 */
class MainActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var tracker: HeadTracker
    private lateinit var unlock: HeadUnlock
    private val hidRetry = HidRetry()
    private val hidStall = HidStall()
    private val silence = SilentAudio()
    private var silenceFor: Any? = null
    private var sensorAt: Double? = null
    private var dataAt: Double? = null
    private var hidMessage: String? = null
    private var handleWaiting = false
    private var leaving = false
    private var unresponsive = false
    private val audio: AudioManager by lazy { getSystemService(AudioManager::class.java) }
    private val vibrator: Vibrator by lazy { getSystemService(VibratorManager::class.java).defaultVibrator }
    private lateinit var prompt: TextView
    private lateinit var angles: TextView
    private lateinit var lookView: LookView
    private lateinit var details: TextView
    private lateinit var calibrateButton: Button
    private lateinit var centerButton: Button
    private lateinit var bluetoothButton: Button
    private lateinit var startHelperButton: Button
    private lateinit var pairButton: Button
    private lateinit var cameraButton: Button
    private lateinit var cameraStatus: TextView
    private lateinit var cameraPose: TextView
    private lateinit var moveButton: Button
    private lateinit var incidentButton: Button
    private lateinit var incidentStatus: TextView
    private lateinit var jobStatus: TextView
    private lateinit var followButton: Button
    private lateinit var recenterButton: Button
    private lateinit var bar: LinearLayout

    private val feed = HeadFeed()
    @Volatile private var headInput: HeadInput? = null // 相機執行緒會讀
    private var wasArmed = false

    private var camera: CameraSession? = null
    private var cameraNotice: String? = null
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
    private var notice: String? = null
    private var comparison: String? = null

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
                camera?.let { Trace.i("camera=${it.state} poseRate=$poseRate pose=${it.link?.freshPose()}") }
            }
            // 校正途中資料中斷就重來；已校正時只暫停顯示，資料恢復後繼續
            val s = last
            if (calibrator != null && s != null && now - s.receivedAtMs > CALIBRATION_GAP_MS) {
                invalidate("耳機資料中斷，請重新校正")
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
        buildViews()
        tracker = HeadTracker(
            // 系統不會在取消回呼時解除內部的廣播接收器，用 application context 才不會洩漏 Activity
            // 每次建立新的 context，才會拿到新的 SensorManager
            { applicationContext.createAttributionContext(null).getSystemService(SensorManager::class.java) }, handler,
            onSensor = {
                sensor = it
                sensorAt = if (it == null) null else monotonic()
                dataAt = null
                hidMessage = null
                last = null
                feed.sensorChanged()
                headInput = null
                // 重新註冊後座標會歸零，舊的正前方不能再用
                invalidate("耳機重新連線，請重新校正")
                Trace.i("sensor changed: $it")
            },
            onSample = ::onSample,
        )
        unlock = HeadUnlock(applicationContext) { tracker.reload() }
        unlock.start()
    }

    override fun onResume() {
        super.onResume()
        leaving = false
        count = 0
        rate = 0.0
        windowStart = SystemClock.elapsedRealtime()
        tracker.start()
        unlock.retry()
        handler.post(tick)
    }

    override fun onPause() {
        leaving = true // 停止感測器會讓校正失效，這不是異常
        camera?.stopJob()
        handler.removeCallbacks(tick)
        silence.stop()
        tracker.stop()
        super.onPause()
    }

    // 系統的權限與 Wi-Fi 視窗只會觸發 onPause，所以離開 App（onStop）才中斷相機
    override fun onStop() {
        super.onStop()
        Trace.incidents?.flush()
        if (camera?.state == CameraSession.State.CONNECTED) disconnectCamera("離開 App，已中斷相機連線")
    }

    override fun onDestroy() {
        camera?.close()
        unlock.close()
        super.onDestroy()
    }

    /** 耳機自己連上時，手機不會接頭部動作通道；沒有感測器就由背景小程式補接。 */
    private fun reconnectHead() {
        val connected = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .filter { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }.map { it.id }.ifEmpty { null }
        if (connected == null) hidMessage = null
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
                hidMessage = "耳機沒有送資料，已重新啟用感測器…"
                return
            }
            HidStall.Step.RESTART -> {
                hidMessage = "耳機沒有送資料，正在重新接上頭部動作通道…"
                Trace.trigger(Incidents.Reason.NO_DATA, "restart hid")
                unlock.connectHid(restart = true) { if (last == null) hidMessage = it.message }
                return
            }
        }
        if (!hidRetry.due(now, connected, ready, sensor != null, busy)) return
        hidMessage = "耳機已連上，正在接上頭部動作通道…"
        unlock.connectHid {
            if (it.final) hidRetry.giveUp()
            if (sensor == null) hidMessage = it.message
        }
    }

    /** 和手機自己的無線偵錯配對，只需要做一次。配對碼在通知裡輸入，因為離開配對視窗它就會失效。 */
    private fun startPairing() {
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFY)
        }
        startForegroundService(Intent(this, PairService::class.java))
        HelperStore.note("正在等配對視窗：打開「無線偵錯」，按「使用配對碼配對裝置」，再從通知輸入 6 位數")
        openDeveloperSettings()
    }

    private fun onStartHelperButton() {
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
        runCatching { startActivity(intent) }
            .onFailure { HelperStore.note("請自己打開「設定 → 開發人員選項 → 無線偵錯」") }
    }

    // ---- 相機 ----

    private fun onCameraButton() {
        if (cameraActive()) return disconnectCamera("已中斷相機連線")
        val missing = CAMERA_PERMISSIONS.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) connectCamera() else requestPermissions(missing.toTypedArray(), REQUEST_CAMERA)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code == REQUEST_NOTIFY) {
            if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) startPairing()
            else HelperStore.note("配對碼要在通知裡輸入，請到系統設定允許 buds2pocket 的通知")
        }
        if (code != REQUEST_CAMERA) return
        if (results.isNotEmpty() && results.all { it == PackageManager.PERMISSION_GRANTED }) connectCamera()
        else cameraNotice = "需要「附近的裝置」權限才能用藍牙連接相機"
    }

    private fun cameraActive() = camera.let { it != null && it.state != CameraSession.State.ENDED }

    private fun connectCamera() {
        cameraNotice = null
        poseSeen = 0
        camera = CameraSession(this)
    }

    private fun disconnectCamera(why: String) {
        camera?.close()
        camera = null
        cameraNotice = why
    }

    private fun onMoveButton() = camera?.startMove()

    /** 同一個大按鈕：校正 → 開始跟隨 → 停止。 */
    private fun onFollowButton() {
        val c = camera
        val a = axes
        when {
            c != null && c.job != CameraSession.Job.NONE -> c.stopJob()
            a == null -> startCalibration()
            else -> c?.startFollow(a) { headInput }
        }
    }

    private fun renderCamera() {
        val c = camera
        val ready = c?.state == CameraSession.State.CONNECTED
        val job = c?.job ?: CameraSession.Job.NONE
        val busy = job != CameraSession.Job.NONE
        bar.visibility = if (ready || busy) View.VISIBLE else View.GONE
        val noData = last == null && !busy
        followButton.text = when {
            busy -> "停止"
            noData -> "等待耳機資料"
            calibrator != null -> "重新開始校正"
            axes == null -> "校正頭部"
            else -> "開始跟隨"
        }
        followButton.setBackgroundColor(
            when {
                busy -> Color.rgb(170, 30, 30)
                noData -> Color.rgb(60, 60, 60)
                else -> Color.rgb(30, 100, 60)
            }
        )
        followButton.isEnabled = busy || last != null
        recenterButton.isEnabled = calibrator == null && job != CameraSession.Job.RECENTER
        moveButton.visibility = if (ready && !busy) View.VISIBLE else View.GONE
        jobStatus.text = if (noData) "耳機沒有送資料：\n${details.text}" else c?.jobMessage.orEmpty().ifEmpty { FOLLOW_HELP }
        // 開始與停止用震動提醒，不必看手機
        val armed = c?.armed == true
        if (armed != wasArmed) {
            buzz(if (armed) 150 else 500)
            if (armed) center = last?.q
            wasArmed = armed
        }
        cameraButton.text = if (cameraActive()) "中斷相機" else "連接相機"
        cameraStatus.text = cameraNotice ?: c?.message ?: CAMERA_HELP
        val p = c?.link?.freshPose()
        cameraPose.text = when {
            c?.state != CameraSession.State.CONNECTED -> ""
            p == null -> "雲台姿態中斷"
            else -> "水平　${f1(p.yaw)}°\n俯仰　${f1(p.pitch)}°\n原始俯仰　${f1(p.native)}°\n" +
                "模式　${p.mode?.let(Gimbal::modeName) ?: "未提供"}　${poseRate.toInt()} Hz"
        }
        cameraPose.visibility = if (cameraPose.text.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun onSample(s: HeadSample) {
        val before = last
        last = s
        dataAt = monotonic()
        count++
        val drifting = headInput?.drifting == true
        val input = feed.add(s.q, s.sensorNs / 1e9, s.discontinuity, monotonic())
        headInput = input
        if ((input.drifting == true) != drifting) Trace.w("drifting=${input.drifting} rate=${f1(feed.driftRate)}")
        if (before != null && s.sensorNs > before.sensorNs) {
            speed = before.q.angleTo(s.q) * 1e9 / (s.sensorNs - before.sensorNs)
        }
        if (s.discontinuity) {
            invalidate("耳機座標重設，請重新校正")
            return
        }
        if (input.drifting == true && !drifting) Trace.trigger(Incidents.Reason.DRIFT, "rate=${f1(feed.driftRate)}")
        val c = calibrator ?: return
        if (c.feed(s.sensorNs, s.q)) {
            buzz(if (c.finished) 500 else 150)
            Trace.i("calibration step → ${c.step}")
        }
        if (c.unresponsive && !unresponsive) Trace.trigger(Incidents.Reason.FAKE_ANGLE, "step=${c.step}")
        unresponsive = c.unresponsive
        if (c.finished) finishCalibration(c)
    }

    /** 不用觸控回饋：使用者關掉「觸控震動」時會被系統擋掉。 */
    private fun buzz(ms: Long) = vibrator.vibrate(
        VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE),
        VibrationAttributes.createForUsage(VibrationAttributes.USAGE_NOTIFICATION),
    )

    private fun buzzTwice() = vibrator.vibrate(
        VibrationEffect.createWaveform(longArrayOf(0, 350, 200, 350), -1),
        VibrationAttributes.createForUsage(VibrationAttributes.USAGE_NOTIFICATION),
    )

    private fun startCalibration() {
        buzz(50)
        axes = null
        center = null
        notice = null
        comparison = null
        calibrator = Calibrator()
        unresponsive = false
    }

    private fun finishCalibration(c: Calibrator) {
        calibrator = null
        val a = c.axes
        if (a == null) {
            notice = "校正失敗：${c.error}\n請重新校正"
            Trace.w("calibration failed: ${c.error}")
            return
        }
        axes = a
        center = c.center
        val previous = loadAxes()
        val diff = previous?.differenceTo(a)
        comparison = "校正誤差約 ${f1(c.leak)}°" + when {
            previous == null -> ""
            diff == null -> "，和上次校正的左右手性不同"
            else -> "，和上次校正相差 ${f1(diff)}°"
        }
        Trace.i("axes=$a leak=${c.leak} previous=$previous diff=$diff")
        Trace.incidents?.fact("axes", "$a center=$center leak=${c.leak}")
        saveAxes(a)
    }

    /** 目前的校正或校正流程不能再用。 */
    private fun invalidate(reason: String) {
        if (calibrator == null && axes == null) return
        calibrator = null
        axes = null
        center = null
        comparison = null
        notice = reason
        Trace.w("calibration invalidated: $reason")
        if (!leaving) Trace.trigger(Incidents.Reason.HEAD_LOST, reason)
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
        renderCamera()
        val s = last
        val c = calibrator
        val look = currentLook()
        val busy = camera.let { it != null && it.job != CameraSession.Job.NONE }
        calibrateButton.isEnabled = s != null && !busy
        calibrateButton.text = if (c != null) "重新開始校正" else "開始校正"
        centerButton.isEnabled = look != null && !busy
        bluetoothButton.visibility = if (s == null && !busy) View.VISIBLE else View.GONE
        val setup = !busy && !unlock.working && unlock.state != HeadUnlock.State.DONE
        startHelperButton.visibility = if (setup && unlock.paired) View.VISIBLE else View.GONE
        pairButton.visibility = if (setup) View.VISIBLE else View.GONE
        pairButton.text = if (unlock.paired) "重新配對" else "配對"
        incidentStatus.text = Trace.incidents?.let { it.problem ?: "異常記錄：${it.count} 份" + it.lastFile?.let { f -> "\n最近：$f" }.orEmpty() }.orEmpty()
        lookView.look = look
        prompt.text = when {
            sensor == null -> "找不到頭部感測器"
            s != null && c == null && headInput?.drifting == true -> "耳機角度在漂移，請保持不動"
            s == null -> "已找到感測器，等待資料…"
            c == null && axes == null && now - s.receivedAtMs > CALIBRATION_GAP_MS -> "耳機資料中斷"
            c != null && c.unresponsive -> "偵測不到頭部動作。如果你已經動了頭，請把兩耳放回充電盒，等一下再拿出來"
            c != null -> "${c.step.ordinal + 1}／7　${c.step.prompt}"
            notice != null -> notice
            axes != null && look == null -> "耳機資料中斷"
            look != null -> "校正完成"
            else -> "請先校正"
        }
        angles.text = look?.let {
            "${if (it.right >= 0) "往右" else "往左"}　${f1(abs(it.right))}°\n" +
                "${if (it.up >= 0) "往上" else "往下"}　${f1(abs(it.up))}°"
        } ?: "—\n—"
        // 感測器還讀得到時也要說明，否則耳機下次重連就接不上
        val setupHelp = if (setup) listOfNotNull(unlock.state.message, HelperStore.message).joinToString("\n\n") + "\n\n" else ""
        details.text = setupHelp.takeIf { sensor != null }.orEmpty() + when {
            sensor == null && unlock.state != HeadUnlock.State.DONE ->
                listOfNotNull(unlock.state.message, HelperStore.message).joinToString("\n\n")
            s == null -> listOfNotNull(
                hidMessage,
                if (sensor != null && hidStall.exhausted) "請點一下耳機，再等幾秒（可能會開始播放音樂）" else null,
                RECONNECT_HELP,
            ).joinToString("\n\n")
            c != null || look == null -> CALIBRATION_HELP
            else -> listOfNotNull(
                comparison,
                "頻率 ${f1(rate)} Hz　上一筆 ${now - s.receivedAtMs} ms 前",
                "頭部轉速 ${f1(speed)}°/秒",
                "方向偏掉時，看正前方按「設為正前方」。",
            ).joinToString("\n")
        }
    }

    private fun buildViews() {
        fun label(size: Float) = TextView(this).apply {
            textSize = size
            setTextColor(Color.WHITE)
            setPadding(0, 24, 0, 24)
        }
        prompt = label(28f).apply { typeface = Typeface.DEFAULT_BOLD }
        angles = label(40f).apply { typeface = Typeface.MONOSPACE }
        lookView = LookView(this)
        details = label(16f)
        calibrateButton = Button(this).apply {
            textSize = 22f
            setOnClickListener { startCalibration() }
        }
        centerButton = Button(this).apply {
            textSize = 22f
            text = "設為正前方"
            setOnClickListener { last?.let { center = it.q } }
        }
        bluetoothButton = Button(this).apply {
            textSize = 22f
            text = "打開藍牙設定"
            setOnClickListener { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
        }
        startHelperButton = Button(this).apply {
            textSize = 22f
            text = "啟動"
            setOnClickListener { onStartHelperButton() }
        }
        pairButton = Button(this).apply {
            textSize = 22f
            setOnClickListener { startPairing() }
        }
        cameraButton = Button(this).apply {
            textSize = 22f
            setOnClickListener { onCameraButton() }
        }
        cameraStatus = label(18f)
        moveButton = Button(this).apply {
            textSize = 18f
            text = "雲台測試：右 10°、上 10°"
            setOnClickListener { onMoveButton() }
        }
        incidentButton = Button(this).apply {
            textSize = 18f
            text = "剛才怪怪的，存下記錄"
            setOnClickListener {
                buzz(50)
                Trace.trigger(Incidents.Reason.MANUAL, "button")
            }
        }
        incidentStatus = label(14f)
        jobStatus = label(20f)
        followButton = Button(this).apply {
            textSize = 30f
            minHeight = 260
            setTextColor(Color.WHITE)
            setOnClickListener { onFollowButton() }
        }
        recenterButton = Button(this).apply {
            textSize = 22f
            text = "雲台回中"
            setOnClickListener { camera?.recenter() }
        }
        // 固定在畫面底部，捲動時也按得到停止
        bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 0, 48, 24)
            for (v in listOf(jobStatus, followButton, recenterButton)) {
                addView(v, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            }
        }
        cameraPose = label(30f).apply { typeface = Typeface.MONOSPACE }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 24)
            for (v in listOf(
                cameraButton, cameraStatus, cameraPose,
                prompt, startHelperButton, pairButton, bluetoothButton, calibrateButton, centerButton, angles, lookView, details, moveButton, incidentButton, incidentStatus,
            )) {
                addView(v, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            }
        }
        val scroll = ScrollView(this).apply { addView(column) }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(bar, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                )
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        })
    }

    private fun f1(x: Double) = "%.1f".format(Locale.US, x)

    private companion object {
        const val STALE_MS = 200L
        const val CALIBRATION_GAP_MS = 1000L
        const val REQUEST_CAMERA = 1
        const val REQUEST_NOTIFY = 2
        const val ADB_WIRELESS = "toggle_adb_wireless"
        val CAMERA_PERMISSIONS = arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        const val CAMERA_HELP = "Pocket 4 開機並靠近手機，關閉 DJI Mimo 和 VPN。按下按鈕前，雲台不會動。"
        const val FOLLOW_HELP = "Pocket 4 放穩或拿穩、清空周圍。校正後看向正前方，再按「開始跟隨」。"
        const val RECONNECT_HELP =
            "1. 耳機已連上：到藍牙設定中斷 LinkBuds S，再手動連線\n" +
                "2. 還是沒有：兩邊耳機放回充電倉，等一下再拿出來戴好\n" +
                "3. 把「輸入裝置」關掉再打開\n" +
                "4. 回到這個 App"
        const val CALIBRATION_HELP =
            "把手機舉到正前方的眼睛高度，按「開始校正」。每次震動就做下一個動作：\n" +
                "右轉 → 回正 → 抬頭 → 回正 → 右耳靠右肩 → 回正\n" +
                "每個動作都要停住約 1 秒。"
    }
}
