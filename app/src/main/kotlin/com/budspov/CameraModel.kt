package com.budspov

/** 各機型的雲台可動範圍（度）。 */
data class GimbalRange(val pan: ClosedFloatingPointRange<Double>, val tilt: ClosedFloatingPointRange<Double>)

/**
 * 支援機型清單。只有 [verified] 的機型可以連線與移動；要新增機型，先用真機確認 10° 小動作的方向、
 * 範圍和停止都正確，再填 [range] 並改成 true。[pattern] 比對的是去掉空白、轉成小寫的藍牙名稱。
 */
enum class CameraModel(val label: String, private val pattern: Regex, val verified: Boolean, val range: GimbalRange?) {
    // 順序有意義：4P 的名稱也以 pocket4 開頭，要先判斷
    POCKET_4P("Osmo Pocket 4P", Regex("pocket4[-_]?(p|pro)(?![a-z0-9]).*"), false, null),
    POCKET_4(
        "Osmo Pocket 4", Regex("pocket4(?![a-z0-9]).*"), true,
        GimbalRange(Gimbal.PAN_MIN..Gimbal.PAN_MAX, Gimbal.TILT_MIN..Gimbal.TILT_MAX),
    ),
    POCKET_3("Osmo Pocket 3", Regex("pocket3(?![a-z0-9]).*"), false, null),
    ;

    companion object {
        /** 認不出來回傳 null，和未測試的機型一樣不能用。 */
        fun of(name: String): CameraModel? {
            val n = name.lowercase().filterNot { it.isWhitespace() }
            return entries.firstOrNull { it.pattern.containsMatchIn(n) }
        }

        /** 從附近的裝置名稱選出唯一一台已確認的機型，回傳它的位置。 */
        fun choose(names: List<String>): Choice {
            val ok = names.indices.filter { of(names[it])?.verified == true }
            return when {
                ok.size == 1 -> Choice.Use(ok[0])
                ok.size > 1 -> Choice.Many(ok.map { names[it] })
                else -> Choice.Unsupported(names)
            }
        }
    }

    sealed class Choice {
        data class Use(val index: Int) : Choice()
        data class Many(val names: List<String>) : Choice()
        data class Unsupported(val names: List<String>) : Choice()
    }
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
    BLUETOOTH_OFF, WIFI_OFF, NOT_FOUND, MULTIPLE, UNSUPPORTED, BLUETOOTH_FAILED, BLUETOOTH_LOST,
    NOT_APPROVED, BUSY, NO_WIFI_INFO, WIFI_NOT_JOINED, WIFI_LOST, VPN, NO_ANSWER, NO_POSE, UNSTABLE, OTHER,
}
