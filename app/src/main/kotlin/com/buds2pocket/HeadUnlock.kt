package com.buds2pocket

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.provider.Settings
import rikka.shizuku.Shizuku
import java.net.ConnectException
import kotlin.system.exitProcess

/**
 * 備用路線。在 Shizuku 的 shell 程序中執行，只做兩件固定的事：解除第三方 App 讀取 head tracker 的限制，
 * 以及替已連線的耳機接上（或重接）HID。不接受外部傳入的內容。由 Shizuku 用無參數建構子建立。
 */
class UnlockService : Binder() {
    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean = when (code) {
        UNLOCK -> {
            data.enforceInterface(DESCRIPTOR)
            reply?.writeInt(Helper.unlock())
            true
        }
        CONNECT_HID -> {
            data.enforceInterface(DESCRIPTOR)
            reply?.writeInt(HidLink.connect().ordinal)
            true
        }
        RESTART_HID -> {
            data.enforceInterface(DESCRIPTOR)
            reply?.writeInt(HidLink.restart().ordinal)
            true
        }
        DESTROY -> exitProcess(0) // Shizuku 結束服務時使用的固定代碼
        else -> super.onTransact(code, data, reply, flags)
    }

    companion object {
        const val DESCRIPTOR = "com.buds2pocket.UnlockService"
        const val UNLOCK = IBinder.FIRST_CALL_TRANSACTION
        const val CONNECT_HID = IBinder.FIRST_CALL_TRANSACTION + 1
        const val RESTART_HID = IBinder.FIRST_CALL_TRANSACTION + 2
        const val DESTROY = 16777115
    }
}

/**
 * 重開機後限制會恢復，所以每次啟動 App 都解除一次。先用自己的背景小程式（[Helper]），
 * 沒有在執行就透過無線偵錯啟動；都不行時，Shizuku 剛好在執行而且已授權才用它。所有方法都在主執行緒呼叫。
 */
class HeadUnlock(private val context: Context, private val onUnlocked: () -> Unit) {
    enum class State(val message: String) {
        IDLE(""),
        CHECKING("正在確認背景小程式…"),
        STARTING("正在啟動背景小程式…"),
        WORKING("正在解除感測器限制…"),
        DONE("已解除感測器限制"),
        NOT_PAIRED("第一次使用要先配對：連上 Wi-Fi，再按「配對」"),
        ADB_OFF("手機重開機後要啟動一次：連上 Wi-Fi，打開「無線偵錯」，再回到這裡"),
        NO_PORT("找不到無線偵錯。請確認已連上 Wi-Fi，把「無線偵錯」關掉再打開"),
        ADB_FAILED("連不上無線偵錯。請再按一次「啟動」，還是不行就按「重新配對」"),
        NO_START("背景小程式沒有啟動。請再按一次「啟動」，還是不行就把手機重新開機"),
        FAILED("解除感測器限制失敗，請再按一次「啟動」"),
    }

    var state = State.IDLE
        private set(value) {
            if (field != value) Trace.i("unlock: $value")
            field = value
        }

    /** 正在自動處理，不需要使用者做事。 */
    val working get() = state in setOf(State.IDLE, State.CHECKING, State.STARTING, State.WORKING)

    /** 正在等小程式或 Shizuku 回應。 */
    var busy = false
        private set

    val paired get() = HelperStore.paired(context)

    private val main = Handler(Looper.getMainLooper())
    private val shizuku = ShizukuRoute(context, main)
    private var useShizuku = false
    private var started = false
    private var closed = false

    private val onBinder = Shizuku.OnBinderReceivedListener { main.post { retry() } } // Shizuku 較晚連上時也會收到

    fun start() {
        if (started) return
        started = true
        Shizuku.addBinderReceivedListenerSticky(onBinder)
        retry()
    }

    fun close() {
        closed = true
        Shizuku.removeBinderReceivedListener(onBinder)
        shizuku.close()
    }

    /** 回到 App 或按「啟動」時再試一次；已經完成或正在進行就不重複。 */
    fun retry() {
        if (!started || closed || busy || state == State.DONE) return
        state = State.CHECKING
        val adbOn = Settings.Global.getInt(context.contentResolver, "adb_wifi_enabled", 0) == 1
        background({
            val key = HelperStore.key(context)
            val adb by lazy { AdbLocal(context) }
            val starter = HelperStarter(
                call = { Wire.call(key, it, timeoutMs = 3_000) },
                findPort = { adb.findPort(AdbLocal.CONNECT, 10_000) },
                shell = { port, start ->
                    adb.shell(port, if (start) Helper.startCommand(context.applicationInfo.sourceDir, key) else "true")
                },
            )
            val outcome = starter.ensure(HelperStore.paired(context), adbOn) { main.post { if (!closed) state = State.STARTING } }
            val boot = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
            if (!starter.wasRunning && boot >= 0 && HelperStore.helperBoot(context) == boot) {
                Trace.trigger(Incidents.Reason.HELPER_GONE, "same boot, outcome=$outcome")
            }
            if (outcome == HelperStarter.Outcome.RUNNING) HelperStore.setHelperBoot(context, boot)
            val exit = if (outcome == HelperStarter.Outcome.RUNNING) {
                main.post { if (!closed) state = State.WORKING }
                Wire.call(key, Command.UNLOCK, timeoutMs = 8_000)
            } else null
            outcome to exit
        }) { result ->
            result.exceptionOrNull()?.let { Trace.w("helper failed: ${it.javaClass.simpleName}") }
            val (outcome, exit) = result.getOrNull() ?: (null to null)
            Trace.i("helper outcome=$outcome unlock=$exit")
            when {
                exit == "exit=0" -> finish(viaShizuku = false)
                shizuku.available() -> shizukuUnlock(1)
                else -> state = when (outcome) {
                    HelperStarter.Outcome.NOT_PAIRED -> State.NOT_PAIRED
                    HelperStarter.Outcome.ADB_OFF -> State.ADB_OFF
                    HelperStarter.Outcome.NO_PORT -> State.NO_PORT
                    HelperStarter.Outcome.ADB_FAILED -> State.ADB_FAILED
                    HelperStarter.Outcome.NO_START -> State.NO_START
                    HelperStarter.Outcome.RUNNING, null -> State.FAILED
                }
            }
        }
    }

    private fun finish(viaShizuku: Boolean) {
        useShizuku = viaShizuku
        Trace.i("unlock route=${if (viaShizuku) "shizuku" else "helper"}")
        state = State.DONE
        HelperStore.clearNote()
        onUnlocked()
    }

    /** 服務是整個 App 共用的，可能被另一個畫面關掉，所以失敗時隔一下再試。 */
    private fun shizukuUnlock(attempt: Int) {
        if (closed) return
        busy = true
        state = State.WORKING
        shizuku.send(UnlockService.UNLOCK) { exit ->
            busy = false
            Trace.i("shizuku unlock exit=$exit attempt=$attempt")
            when {
                exit == 0 -> finish(viaShizuku = true)
                attempt < MAX_ATTEMPTS && !closed -> {
                    busy = true
                    main.postDelayed({ shizukuUnlock(attempt + 1) }, RETRY_MS)
                }
                else -> state = State.FAILED
            }
        }
    }

    /** 替已連線的耳機接上 HID；[restart] 會先斷開再接回。要先解除限制成功（[State.DONE]）才能呼叫。 */
    fun connectHid(restart: Boolean = false, done: (HidLink.Result) -> Unit) {
        if (busy || closed) return
        fun report(r: HidLink.Result) {
            Trace.i("hid result=$r restart=$restart")
            done(r)
        }
        if (useShizuku) {
            busy = true
            shizuku.send(if (restart) UnlockService.RESTART_HID else UnlockService.CONNECT_HID) { code ->
                busy = false
                report(HidLink.Result.entries.getOrElse(code) { HidLink.Result.ERROR })
            }
            return
        }
        background({
            val command = if (restart) Command.RESTART_HID else Command.CONNECT_HID
            HidLink.Result.valueOf(Wire.call(HelperStore.key(context), command, timeoutMs = HID_TIMEOUT_MS))
        }) { result ->
            val error = result.exceptionOrNull()
            if (error != null) Trace.w("hid request failed: ${error.javaClass.simpleName}")
            report(result.getOrDefault(HidLink.Result.ERROR))
            if (error is ConnectException) { // 小程式被系統關掉了，重新啟動或改用備用
                state = State.IDLE
                retry()
            }
        }
    }

    private fun <T> background(work: () -> T, done: (Result<T>) -> Unit) {
        busy = true
        Thread {
            val result = runCatching(work)
            main.post {
                busy = false
                if (!closed) done(result)
            }
        }.start()
    }

    private companion object {
        const val MAX_ATTEMPTS = 4
        const val RETRY_MS = 1_500L
        const val HID_TIMEOUT_MS = 11_000 // 要比 HidLink 的等待時間長，比 HidRetry.INTERVAL 短
    }
}

/** 透過 Shizuku 執行 [UnlockService]。只在 Shizuku 已啟動、已授權時使用，不會主動要求授權。 */
private class ShizukuRoute(context: Context, private val main: Handler) {
    /** 一次只有一個要求；服務做完就結束。 */
    private class Request(val code: Int, val done: (Int) -> Unit) { var sent = false }
    private var request: Request? = null
    private val timeout = Runnable { request?.let { complete(it, -5) } }

    private val args = Shizuku.UserServiceArgs(ComponentName(context.packageName, UnlockService::class.java.name))
        .daemon(false).processNameSuffix("unlock").debuggable(false).version(4)

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val r = request
            if (binder == null || r == null || r.sent) return
            r.sent = true
            Thread {
                val result = call(binder, r.code)
                main.post { complete(r, result) }
            }.start()
        }

        override fun onServiceDisconnected(name: ComponentName?) = Unit
    }

    fun available() = runCatching {
        Shizuku.pingBinder() && !Shizuku.isPreV11() &&
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    fun close() {
        main.removeCallbacks(timeout)
        if (request != null) unbind()
        request = null
    }

    /** 一定會呼叫 [done]（關閉後除外）；Shizuku 已停止時回傳負數。 */
    fun send(code: Int, done: (Int) -> Unit) {
        val r = Request(code, done)
        request = r
        main.postDelayed(timeout, TIMEOUT_MS)
        try {
            Shizuku.bindUserService(args, connection)
        } catch (e: RuntimeException) { // Shizuku 已停止或取消授權
            Trace.w("shizuku bind failed", e)
            main.post { complete(r, -6) }
        }
    }

    private fun call(binder: IBinder, code: Int): Int {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(UnlockService.DESCRIPTOR)
            if (binder.transact(code, data, reply, 0)) reply.readInt() else -3
        } catch (e: Exception) {
            Trace.w("shell call failed", e)
            -4
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    private fun complete(r: Request, result: Int) {
        if (request !== r) return // 已經逾時或關閉
        main.removeCallbacks(timeout)
        request = null
        unbind()
        r.done(result)
    }

    private fun unbind() {
        runCatching { Shizuku.unbindUserService(args, connection, true) }
    }

    private companion object {
        const val TIMEOUT_MS = 11_000L // 要比 HidLink 的等待時間長，比 HidRetry.INTERVAL 短
    }
}
