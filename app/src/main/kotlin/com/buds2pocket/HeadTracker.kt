package com.buds2pocket

import android.hardware.Sensor
import android.hardware.SensorAdditionalInfo
import android.hardware.SensorEvent
import android.hardware.SensorEventCallback
import android.hardware.SensorManager
import android.os.Handler
import android.os.SystemClock

/** 一筆頭部姿態（感測器原始座標）。角速度欄位在真機上永遠是 0，所以不提供。 */
class HeadSample(
    val q: Quat,
    val sensorNs: Long,
    val discontinuity: Boolean,
    val receivedAtMs: Long,
)

/**
 * 監聽動態的 head tracker。耳機會斷線再出現，每次都是新的 Sensor，
 * 所以每次連線都重新取得，不保留舊的。所有回呼都在 [handler] 的執行緒上。
 */
class HeadTracker(
    private val newManager: () -> SensorManager,
    private val handler: Handler,
    private val onSensor: (Sensor?) -> Unit,
    private val onSample: (HeadSample) -> Unit,
) {
    private var manager = newManager()
    private var current: Sensor? = null
    private var running = false

    private val events = object : SensorEventCallback() {
        override fun onSensorChanged(event: SensorEvent) {
            if (event.sensor.id != current?.id || event.values.size < 6) return
            // 逐筆原始資料，供異常記錄分析漂移與軸向
            Trace.raw("buds2raw", "${event.timestamp},${event.values.joinToString(",")},${event.firstEventAfterDiscontinuity}")
            onSample(
                HeadSample(
                    Quat.fromRotvec(
                        event.values[0].toDouble(), event.values[1].toDouble(), event.values[2].toDouble()
                    ),
                    event.timestamp,
                    event.firstEventAfterDiscontinuity,
                    SystemClock.elapsedRealtime(),
                )
            )
        }

        override fun onSensorAdditionalInfo(info: SensorAdditionalInfo) = Unit
    }

    private val connections = object : SensorManager.DynamicSensorCallback() {
        override fun onDynamicSensorConnected(sensor: Sensor) = refresh()
        override fun onDynamicSensorDisconnected(sensor: Sensor) {
            if (sensor.id == current?.id) detach()
            refresh()
        }
    }

    fun start() {
        if (running) return
        running = true
        manager.registerDynamicSensorCallback(connections, handler)
        refresh()
    }

    fun stop() {
        if (!running) return
        running = false
        manager.unregisterDynamicSensorCallback(connections)
        detach()
    }

    /**
     * 解除限制後呼叫。舊的 SensorManager 會記住「找不到」的清單，所以要換一個新的；
     * 已經有感測器時不動它，避免清掉校正。
     */
    fun reload() {
        if (current != null) return
        val wasRunning = running
        stop()
        manager = newManager()
        if (wasRunning) start()
    }

    /** 感測器在卻沒有資料時，重新註冊同一個感測器。會通知 [onSensor]，校正要重做。 */
    fun reregister() {
        detach()
        refresh()
    }

    /** 重新查詢清單；解除限制後不一定會有連線通知，所以畫面也會定時呼叫。 */
    fun refresh() {
        if (!running) return
        val found = manager.getDynamicSensorList(Sensor.TYPE_HEAD_TRACKER).firstOrNull()
        if (found != null && found.id == current?.id) return
        if (found == null && current == null) return
        detach()
        if (found == null) return
        if (manager.registerListener(events, found, SAMPLE_PERIOD_US, handler)) {
            current = found
            onSensor(found)
        }
    }

    private fun detach() {
        if (current == null) return
        manager.unregisterListener(events)
        current = null
        onSensor(null)
    }

    private companion object {
        const val SAMPLE_PERIOD_US = 40_000 // 耳機約 25 Hz
    }
}
