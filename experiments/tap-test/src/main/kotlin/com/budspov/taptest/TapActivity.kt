package com.budspov.taptest

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.io.PrintWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 測試用：點耳機時 App 收不收得到、頭部資料會不會中斷。不連相機，也不解除感測器限制
 * （解除限制和接 HID 由 Buds POV 做，兩者對整支手機都有效）。
 */
class TapActivity : Activity() {
    private enum class Phase(val title: String, val hint: String) {
        IDLE("待機", "選一個測試開始"),
        STILL("1 不點", "坐著不動、不要碰耳機，等 30 秒"),
        SINGLE("2 點一下", "點右耳 1 下，等震動和結果出來再點，共 10 次"),
        DOUBLE("3 點兩下", "快點右耳 2 下，等震動和結果出來再點，共 10 次"),
        MUSIC("4 放音樂", "先到音樂 App 播放，再回來點 1 下，共 5 次；記下音樂有沒有停"),
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var manager: SensorManager
    private lateinit var session: MediaSession
    private lateinit var text: TextView
    private lateinit var results: TextView
    private lateinit var takeButton: Button
    private var sensor: Sensor? = null
    private var track: AudioTrack? = null
    private var out: PrintWriter? = null
    private var phase = Phase.IDLE
    private var stats = TapStats()
    private var take = true
    private var count = 0
    private var rate = 0
    private var ticks = 0
    private var lastSample = 0.0
    private val clock = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    private fun now() = SystemClock.elapsedRealtimeNanos() / 1e9

    private fun log(line: String, system: Boolean = true) {
        out?.println("${clock.format(Date())} $line")
        if (system) Log.i("taptest", line)
    }

    private val events = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            if (e.values.size < 3) return
            val at = now()
            count++
            lastSample = at
            stats.sample(at, quat(e.values[0].toDouble(), e.values[1].toDouble(), e.values[2].toDouble()))
            log("raw ${e.timestamp},${e.values.joinToString(",")},${e.firstEventAfterDiscontinuity}", system = false)
        }

        override fun onAccuracyChanged(s: Sensor?, a: Int) = Unit
    }

    private val dynamic = object : SensorManager.DynamicSensorCallback() {
        override fun onDynamicSensorConnected(s: Sensor) = find()
        override fun onDynamicSensorDisconnected(s: Sensor) = find()
    }

    private val tick = object : Runnable {
        override fun run() {
            if (++ticks % 4 == 0) {
                rate = count
                count = 0
                find()
                out?.flush()
            }
            for (t in stats.settle(now())) {
                log("result key=${t.key} hadData=${t.hadData} gap=${f(t.gap)}s moved=${f(t.moved)}deg")
                getSystemService(Vibrator::class.java).vibrate(VibrationEffect.createOneShot(80, VibrationEffect.DEFAULT_AMPLITUDE))
            }
            draw()
            handler.postDelayed(this, 250)
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val dir = getExternalFilesDir(null) ?: filesDir
        val file = File(dir, "tap_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.txt")
        out = runCatching { PrintWriter(file.bufferedWriter()) }.getOrNull()
        manager = newManager()
        session = MediaSession(this, "taptest").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onMediaButtonEvent(intent: Intent): Boolean {
                    val e = intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java) ?: return false
                    val key = KeyEvent.keyCodeToString(e.keyCode).removePrefix("KEYCODE_")
                    log("key $key action=${e.action} repeat=${e.repeatCount} phase=$phase")
                    if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) stats.tap(now(), key)
                    return true // 不往下傳，狀態一直保持「播放中」
                }
            }, handler)
        }
        setContentView(layout())
        log("start file=${file.name}")
    }

    private fun newManager() = applicationContext.createAttributionContext(null).getSystemService(SensorManager::class.java)

    override fun onResume() {
        super.onResume()
        // 舊的 SensorManager 會記住「找不到」的清單，每次回來都換新的
        manager = newManager()
        manager.registerDynamicSensorCallback(dynamic, handler)
        find()
        if (take) takeOver()
        handler.post(tick)
    }

    override fun onPause() {
        handler.removeCallbacks(tick)
        manager.unregisterDynamicSensorCallback(dynamic)
        manager.unregisterListener(events)
        sensor = null
        release()
        log("pause")
        out?.flush()
        super.onPause()
    }

    override fun onDestroy() {
        session.release()
        out?.close()
        out = null
        super.onDestroy()
    }

    private fun find() {
        val found = manager.getDynamicSensorList(Sensor.TYPE_HEAD_TRACKER).firstOrNull()
        if (found?.id == sensor?.id) return
        manager.unregisterListener(events)
        sensor = found?.takeIf { manager.registerListener(events, it, 40_000, handler) }
        log("sensor=${sensor?.name}")
    }

    /** 系統把按鍵交給最近播放聲音的 App，所以要真的播放（無聲），並宣告播放中。不要求音訊焦點，音樂不會被停掉。 */
    private fun takeOver() {
        release()
        session.setPlaybackState(
            PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 0, 1f).setActions(
                PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                    PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS
            ).build()
        )
        session.isActive = true
        val frames = 48_000
        val t = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
            )
            .setAudioFormat(
                AudioFormat.Builder().setSampleRate(frames).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build()
            )
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(frames * 4).build()
        t.write(ByteArray(frames * 4), 0, frames * 4)
        t.setLoopPoints(0, frames, -1)
        t.play()
        track = t
        log("take over on, music=${getSystemService(AudioManager::class.java).isMusicActive}")
    }

    private fun release() {
        track?.let {
            runCatching { it.stop() }
            it.release()
            log("take over off")
        }
        track = null
        // 不改成停止的話，離開後系統還會把按鍵交給這裡
        session.setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_STOPPED, 0, 0f).build())
        session.isActive = false
    }

    private fun begin(p: Phase) {
        phase = p
        stats = TapStats()
        log("phase $p take=$take rate=$rate")
        draw()
    }

    private fun f(x: Double) = "%.2f".format(Locale.US, x)

    private fun draw() {
        val age = now() - lastSample
        val head = when {
            sensor == null -> "找不到耳機的頭部資料\n先開 Buds POV，等耳機連上，再回來這裡"
            lastSample == 0.0 || age > 1 -> "耳機在，但沒有資料（${if (lastSample == 0.0) "還沒收到" else "停了 ${f(age)} 秒"}）"
            else -> "頭部資料正常：每秒 $rate 筆"
        }
        text.text = "$head\n\n${phase.title}：${phase.hint}\n已收到 ${stats.taps.size} 次"
        text.setTextColor(if (sensor != null && age < 1) Color.WHITE else Color.rgb(255, 180, 80))
        takeButton.text = if (take) "接管點按：開" else "接管點按：關"
        results.text = stats.taps.asReversed().joinToString("\n") {
            "${it.key}　" + when {
                !it.done -> "量測中…"
                !it.hadData -> "點之前就沒有資料"
                else -> "最長中斷 ${f(it.gap)} 秒　晃動 ${f(it.moved)}°"
            }
        }
    }

    private fun layout(): View {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        text = TextView(this).apply { textSize = 18f }
        results = TextView(this).apply { textSize = 15f; setTextColor(Color.LTGRAY) }
        box.addView(text)
        for (p in Phase.entries.drop(1)) box.addView(Button(this).apply { this.text = p.title; setOnClickListener { begin(p) } })
        takeButton = Button(this).apply {
            setOnClickListener {
                take = !take
                if (take) takeOver() else release()
                draw()
            }
        }
        box.addView(takeButton)
        box.addView(results)
        return ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(box)
            setOnApplyWindowInsetsListener { v, i ->
                val b = i.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
                v.setPadding(pad + b.left, pad + b.top, pad + b.right, pad + b.bottom)
                i
            }
        }
    }
}
