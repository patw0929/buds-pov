package com.budspov

import android.content.SharedPreferences

enum class ThemeMode { DARK, LIGHT, SYSTEM }

/** 跟隨速度上限（度/秒）。[verified] 是在真機確認過的。 */
enum class SpeedLimit(val degPerSec: Double, val verified: Boolean) {
    GENTLE(30.0, true), STANDARD(60.0, true), FAST(90.0, false), FASTEST(120.0, false)
}

/** 包裝平滑用的三個參數；平衡和原本的預設值相同。 */
enum class Smoothness(val minCutoff: Double, val beta: Double, val deadband: Double) {
    STEADY(0.8, 0.04, 0.5), BALANCED(1.5, 0.08, 0.3), RESPONSIVE(2.5, 0.12, 0.2)
}

enum class Gain(val factor: Double) { LOW(0.8), NORMAL(1.0), HIGH(1.2), HIGHEST(1.5) }

enum class StopMode { HOLD, TAP }

/**
 * 使用者可以改的設定。介面語言由系統保存，不在這裡。
 * 可動範圍、手把角度、斷訊時間、資料頻率和跳過校正都是安全限制，不可以加進來。
 */
data class Prefs(
    val theme: ThemeMode = ThemeMode.DARK,
    val speed: SpeedLimit = SpeedLimit.STANDARD,
    val smooth: Smoothness = Smoothness.BALANCED,
    val gain: Gain = Gain.NORMAL,
    val invertPan: Boolean = false,
    val invertTilt: Boolean = false,
    val stopMode: StopMode = StopMode.HOLD,
    val haptics: Boolean = true,
    /** 跟隨中點一下耳機就重新對正；這段時間耳機不能控制音樂。 */
    val earbudTap: Boolean = true,
) {
    fun followSettings() = FollowSettings(
        panGain = if (invertPan) -gain.factor else gain.factor,
        tiltGain = if (invertTilt) -gain.factor else gain.factor,
        maxSpeed = speed.degPerSec,
        minCutoff = smooth.minCutoff,
        beta = smooth.beta,
        deadband = smooth.deadband,
    )

    fun toMap(): Map<String, Any> = mapOf(
        "theme_mode" to theme.name, "follow_speed" to speed.name, "smooth_preset" to smooth.name, "gain_preset" to gain.name,
        "invert_pan" to invertPan, "invert_tilt" to invertTilt, "stop_mode" to stopMode.name, "haptics_enabled" to haptics,
        "earbud_tap" to earbudTap,
    )

    companion object {
        /** 沒存過、型別不對或認不得的值都用預設值。 */
        fun from(saved: Map<String, *>): Prefs {
            val d = Prefs()
            return Prefs(
                theme = pick(saved["theme_mode"], d.theme),
                speed = pick(saved["follow_speed"], d.speed),
                smooth = pick(saved["smooth_preset"], d.smooth),
                gain = pick(saved["gain_preset"], d.gain),
                invertPan = saved["invert_pan"] as? Boolean ?: d.invertPan,
                invertTilt = saved["invert_tilt"] as? Boolean ?: d.invertTilt,
                stopMode = pick(saved["stop_mode"], d.stopMode),
                haptics = saved["haptics_enabled"] as? Boolean ?: d.haptics,
                earbudTap = saved["earbud_tap"] as? Boolean ?: d.earbudTap,
            )
        }

        private inline fun <reified T : Enum<T>> pick(v: Any?, default: T): T =
            enumValues<T>().firstOrNull { it.name == v } ?: default

        /** 雲台有動作時不能改設定。 */
        fun canEdit(job: CameraSession.Job) = job == CameraSession.Job.NONE
    }
}

class PrefsStore(private val file: SharedPreferences) {
    var current = Prefs.from(file.all)
        private set

    /** 雲台正在動就不改，回傳 false。 */
    fun update(value: Prefs, job: CameraSession.Job): Boolean {
        if (!Prefs.canEdit(job)) return false
        current = value
        file.edit().apply {
            for ((k, v) in value.toMap()) if (v is Boolean) putBoolean(k, v) else putString(k, v as String)
        }.apply()
        return true
    }

    /** 上次連上的相機；沒有就是 null。只存在手機裡。 */
    var camera: CameraId? = cameraFrom(file.all)
        set(v) {
            if (v == field) return
            field = v
            file.edit().putString("camera_address", v?.address).putString("camera_model", v?.model?.name).putString("camera_tag", v?.tag).apply()
        }

    companion object {
        /** 沒存過或認不得的機型都當成沒有。 */
        fun cameraFrom(saved: Map<String, *>): CameraId? {
            val address = (saved["camera_address"] as? String)?.takeIf { it.isNotEmpty() } ?: return null
            val model = CameraModel.entries.firstOrNull { it.name == saved["camera_model"] } ?: return null
            return CameraId(address, model, saved["camera_tag"] as? String ?: "")
        }
    }

    /** 通過第一次的相容性檢查。 */
    var compatPassed: Boolean
        get() = file.getBoolean("compat_passed", false)
        set(v) = file.edit().putBoolean("compat_passed", v).apply()
}
