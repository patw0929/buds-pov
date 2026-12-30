package com.budspov

/** 各機型的雲台可動範圍（度）。 */
data class GimbalRange(val pan: ClosedFloatingPointRange<Double>, val tilt: ClosedFloatingPointRange<Double>)

/**
 * 可以連線的機型。[verified] 是我們用真機跟隨過的；其他的也能連，但畫面會提醒「未測試」。
 * [code] 是藍牙廣播裡的機型代碼，改名也不會變；沒有代碼時才用 [pattern] 比對名稱（去掉空白、轉成小寫）。
 * [range] 三個機型都用 OpenPocketCine 的數值（docs/head-tracking.md），只有 Pocket 4 在我們的真機確認過；跟隨程式用的是 [Gimbal] 的同一組常數。
 */
enum class CameraModel(val label: String, val code: Int, private val pattern: Regex, val verified: Boolean) {
    // 順序有意義：4P 的名稱也以 pocket4 開頭，要先判斷
    POCKET_4P("Osmo Pocket 4P", 0x22, Regex("pocket4[-_]?(p|pro)(?![a-z0-9]).*"), false),
    POCKET_4("Osmo Pocket 4", 0x21, Regex("pocket4(?![a-z0-9]).*"), true),
    POCKET_3("Osmo Pocket 3", 0x20, Regex("pocket3(?![a-z0-9]).*"), false),
    ;

    /** 姿態資料有沒有雲台模式。Pocket 3 沒有（OpenCine 收錄的真機資料），所以 App 擋不了 FPV，只能提醒。 */
    val reportsMode get() = this != POCKET_3

    val range = GimbalRange(Gimbal.PAN_MIN..Gimbal.PAN_MAX, Gimbal.TILT_MIN..Gimbal.TILT_MAX)

    /** 掃描到的一台裝置；[code] 是 null 代表廣播裡沒有機型代碼。 */
    data class Seen(val name: String, val code: Int?)

    companion object {
        fun of(name: String): CameraModel? {
            val n = name.lowercase().filterNot { it.isWhitespace() }
            return entries.firstOrNull { it.pattern.containsMatchIn(n) }
        }

        /** 有代碼就只看代碼，名稱可以隨便取；沒有代碼才看名稱。認不出來回傳 null，不能連線。 */
        fun of(seen: Seen): CameraModel? =
            if (seen.code != null) entries.firstOrNull { it.code == seen.code } else of(seen.name)

        /** 選出附近唯一一台可以連的相機，回傳它的位置。 */
        fun choose(seen: List<Seen>): Choice {
            val ok = seen.indices.filter { of(seen[it]) != null }
            return when {
                ok.size == 1 -> Choice.Use(ok[0])
                ok.size > 1 -> Choice.Many(ok.map { seen[it].name })
                else -> Choice.Unsupported(seen.map { it.name })
            }
        }
    }

    sealed class Choice {
        data class Use(val index: Int) : Choice()
        data class Many(val names: List<String>) : Choice()
        data class Unsupported(val names: List<String>) : Choice()
    }
}

/**
 * 從 DJI 的藍牙廣播（廠商資料，不含公司代碼）讀出機型代碼。
 * 移植自 OpenCine 的 BleAdvert.swift（Apache-2.0，來源與授權見 NOTICE），已改寫成 Kotlin，只保留 Pocket 系列的對照。
 */
object BleAdvert {
    private const val NEW_FORMAT = 0x04
    private val PRODUCT_TYPES = mapOf(145 to 0x20, 219 to 0x21, 218 to 0x22)

    /** 對照表沒有的產品加上這個值，才不會和舊格式的代碼混淆，也不會退回去看名稱。 */
    private const val UNKNOWN_PRODUCT = 0x10000

    /** 沒有代碼回傳 null。 */
    fun modelCode(p: ByteArray): Int? {
        val old = if (p.size >= 2) p.u16(0).takeIf { it != 0 } else null
        val type = if (p.size >= 12 && p.u8(5) and NEW_FORMAT != 0) p.u16(10) else null
        return type?.let { PRODUCT_TYPES[it] } ?: old ?: type?.let { UNKNOWN_PRODUCT + it }
    }

    private fun ByteArray.u16(at: Int) = u8(at) or (u8(at + 1) shl 8)
}

/** 連接相機的進度；[log] 只寫進記錄。 */
enum class CameraStage(val log: String) {
    STARTING("準備連線"),
    SEARCHING("正在用藍牙尋找相機"),
    BLUETOOTH("找到相機，藍牙連線中"),
    APPROVE("相機螢幕若出現配對要求，請按同意"),
    JOIN_WIFI("請在系統視窗按「連線」，加入相機的 Wi-Fi"),
    LINKING("已加入 Wi-Fi，正在連接相機"),
    RELINKING("連線中斷，重新連接"),
    CONNECTED("相機已連線"),
}

/** 連不上相機的原因。 */
enum class CameraIssue {
    BLUETOOTH_OFF, WIFI_OFF, NOT_FOUND, CHOSEN_NOT_FOUND, MULTIPLE, UNSUPPORTED, BLUETOOTH_FAILED, BLUETOOTH_LOST,
    NOT_APPROVED, BUSY, NO_WIFI_INFO, WIFI_NOT_JOINED, WIFI_LOST, VPN, NO_ANSWER, NO_POSE, UNSTABLE, OTHER,
}
