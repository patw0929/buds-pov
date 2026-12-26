package com.buds2pocket

import java.io.File

/**
 * 用真機錄到的 CSV 重播校正，並輸出每一筆角度，給 reference-python 比對。參數：CSV 路徑、起始與結束秒數（epoch）。
 * 錄音裡右傾之後沒有停在正前方就拿下耳機，所以最後一次回正用右傾前的正前方補 2 秒。
 */
fun main(args: Array<String>) {
    val from = args[1].toDouble()
    val rows = File(args[0]).readLines().drop(1).map { it.split(',') }.filter { it[0].toDouble() in from..args[2].toDouble() }
    val samples = rows.map { r -> Triple(r[0].toDouble(), r[1].toLong(), Quat.fromRotvec(r[2].toDouble(), r[3].toDouble(), r[4].toDouble())) }
    val c = Calibrator()
    var front = samples.first().third
    for ((t, ns, q) in samples) {
        val was = c.step
        if (c.feed(ns, q)) {
            if (!was.gesture) front = q
            System.err.println("%.1f s  %s → %s".format(t - from, was, c.step))
        }
    }
    val end = samples.last().second
    for (i in 1..50) c.feed(end + i * 40_000_000L, front)
    System.err.println("step=${c.step} error=${c.error} leak=${c.leak}")
    val a = checkNotNull(c.axes) { "校正沒有完成，停在 ${c.step}" }
    println("${a.right.x},${a.right.y},${a.right.z},${a.up.x},${a.up.y},${a.up.z},${a.invert}")
    val q0 = c.center!!
    println("${q0.w},${q0.x},${q0.y},${q0.z}")
    for ((_, _, q) in samples) a.look(q, q0).let { println("${it.right},${it.up}") }
}
