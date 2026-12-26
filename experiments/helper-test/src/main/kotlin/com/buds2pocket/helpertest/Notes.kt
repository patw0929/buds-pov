package com.buds2pocket.helpertest

import android.content.Context
import android.util.Log
import java.io.File
import java.time.LocalTime
import java.time.temporal.ChronoUnit

/** 畫面上的記錄，同時存檔，沒接電腦或 App 被關掉也留得住。不可寫入配對碼和金鑰。 */
object Notes {
    var onChange: (() -> Unit)? = null

    private fun file(c: Context) = File(c.filesDir, "log.txt")

    @Synchronized
    fun add(c: Context, text: String) {
        Log.i(Helper.TAG, text)
        file(c).appendText("${LocalTime.now().truncatedTo(ChronoUnit.SECONDS)}  $text\n")
        onChange?.invoke()
    }

    @Synchronized
    fun read(c: Context) = file(c).takeIf { it.exists() }?.readLines()?.takeLast(60)?.asReversed()?.joinToString("\n").orEmpty()

    /** 背景小程式和 App 共用的金鑰，只存在 App 自己的資料夾。 */
    @Synchronized
    fun key(c: Context): ByteArray {
        val f = File(c.filesDir, "helper_key")
        if (!f.exists()) f.writeText(Wire.hex(Wire.newKey()))
        return Wire.unhex(f.readText())
    }
}
