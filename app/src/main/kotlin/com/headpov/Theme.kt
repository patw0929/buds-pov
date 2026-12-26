package com.headpov

import android.content.Context
import android.content.res.Configuration

/** 一組顏色。數值是定案的設計 Token，要改請先改設計文件。 */
class Palette(
    val dark: Boolean,
    val bg: Int, val surface: Int, val surface2: Int, val line: Int, val lineStrong: Int,
    val ink: Int, val ink2: Int, val ink3: Int,
    val ok: Int, val okSoft: Int, val onOk: Int, val warn: Int, val warnSoft: Int, val bad: Int, val badSoft: Int,
) {
    companion object {
        private fun c(v: Long) = v.toInt()

        val DARK = Palette(
            true, c(0xFF0C0E0D), c(0xFF151917), c(0xFF1D2320), c(0x17FFFFFF), c(0x29FFFFFF),
            c(0xFFF4F5F2), c(0xFFA4AEA8), c(0xFF6C7670),
            c(0xFF22D38E), c(0x2422D38E), c(0xFF051F15), c(0xFFF5B400), c(0x29F5B400), c(0xFFFF5C5C), c(0x29FF5C5C),
        )
        val LIGHT = Palette(
            false, c(0xFFF5F4F0), c(0xFFEAE8E1), c(0xFFDFDCD3), c(0x1A111715), c(0x2E111715),
            c(0xFF111513), c(0xFF4A534F), c(0xFF7A847F),
            c(0xFF0C8F5D), c(0x1F0C8F5D), c(0xFFFFFFFF), c(0xFFB87D00), c(0x38F5B400), c(0xFFD93838), c(0x1FD93838),
        )

        /** 跟隨中：放在深松綠漸層上。 */
        val FOLLOW = Palette(
            true, c(0xFF083324), c(0x14FFFFFF), c(0x24FFFFFF), c(0x24FFFFFF), c(0x3DFFFFFF),
            c(0xFFF3FAF6), c(0xFFA8DAC4), c(0xFF66B493),
            c(0xFF54F2B3), c(0x2922D38E), c(0xFF051F15), c(0xFFF5B400), c(0x29F5B400), c(0xFFFF5C5C), c(0x29FF5C5C),
        )

        /** 暫停中：放在琥珀漸層上。 */
        val PAUSE = Palette(
            false, c(0xFFF5B400), c(0x1F151103), c(0x33151103), c(0x29141004), c(0x38151103),
            c(0xFF151103), c(0xFF2E2405), c(0xFF5E4B0C),
            c(0xFF151103), c(0x1F151103), c(0xFFFFC224), c(0xFF151103), c(0x1F151103), c(0xFF151103), c(0x1F151103),
        )

        fun of(mode: ThemeMode, context: Context): Palette {
            val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
            return if (mode == ThemeMode.DARK || mode == ThemeMode.SYSTEM && night) DARK else LIGHT
        }
    }
}
