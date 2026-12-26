package com.headpov

import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executor

/**
 * 平常只在記憶體保留最近 [BEFORE_MS] 的記錄；出現異常時立刻寫成檔案，再繼續寫 [AFTER_MS]。
 * 所以沒接電腦、重開機或 App 被關掉，都查得到當時的資料。格式和 `logcat -v time` 相同。
 * 不會刪除任何檔案：累積到 [maxBytes] 就停止存檔，由使用者整理。
 */
class Incidents(
    private val dir: File,
    private val header: () -> String,
    private val io: Executor, // 必須依序執行
    private val now: () -> Long = System::currentTimeMillis,
    private val maxBytes: Long = MAX_BYTES,
) {
    enum class Reason(val slug: String, val label: String) {
        DRIFT("drift", "耳機角度漂移"),
        FAKE_ANGLE("fake_angle", "耳機角度沒有反應"),
        NO_DATA("no_data", "耳機沒有送資料"),
        HEAD_LOST("head_lost", "耳機中斷或座標重設"),
        STOPPED("stopped", "雲台動作異常停止"),
        CAMERA_LOST("camera_lost", "相機斷線"),
        HELPER_GONE("helper_gone", "背景小程式不見了"),
        MANUAL("manual", "手動存下"),
    }

    enum class Problem { FULL, WRITE_FAILED }

    private class Line(val at: Long, val tag: String, val text: String)
    private class Active(val file: File, var until: Long, val latest: Long) { val pending = mutableListOf<Line>(); var flushed = 0L }

    private val recent = ArrayDeque<Line>()
    private val facts = LinkedHashMap<String, Line>()
    private val lastEnd = HashMap<Reason, Long>()
    private val reasons = mutableSetOf<Reason>()
    private var active: Active? = null

    // 以下由 [io] 寫入
    private var used = 0L
    @Volatile var count = 0
        private set
    @Volatile var lastFile: String? = null
        private set
    @Volatile var problem: Problem? = null
        private set

    init {
        io.execute {
            val files = dir.listFiles().orEmpty()
            used = files.sumOf { it.length() }
            count = files.size
            if (used >= maxBytes) problem = Problem.FULL
        }
    }

    @Synchronized
    fun add(tag: String, text: String) = append(Line(now(), tag, text))

    /** 很久以前發生、但分析時需要的事（例如這次的校正軸向），每個檔案開頭都會附上最新的一筆。 */
    @Synchronized
    fun fact(name: String, text: String) {
        facts[name] = Line(now(), "fact", "$name $text")
    }

    /** 出現異常。正在存檔時只加註原因並延長；同樣的原因剛存過就不重複存。 */
    @Synchronized
    fun trigger(reason: Reason, detail: String) {
        val t = now()
        append(Line(t, "incident", "${reason.slug} $detail"))
        val a = active
        if (a != null) {
            a.until = minOf(t + AFTER_MS, a.latest)
            reasons += reason
            return
        }
        if (reason != Reason.MANUAL && lastEnd[reason]?.let { t - it in 0 until COOLDOWN_MS } == true) return
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date(t))
        val started = Active(File(dir, "${stamp}_${reason.slug}.txt"), t + AFTER_MS, t + MAX_AFTER_MS)
        active = started
        reasons.clear()
        reasons += reason
        write(started.file, "# ${reason.label}：$detail\n# ${header()}\n", facts.values + recent, first = true)
    }

    /** App 離開畫面時呼叫，把還沒寫入的寫完並結束。 */
    @Synchronized
    fun flush() {
        active?.let { finish(it, now()) }
    }

    private fun append(line: Line) {
        active?.let {
            if (line.at > it.until) finish(it, line.at) // 這一筆已經超過範圍
        }
        recent.addLast(line)
        // 時鐘可能被往回調，所以也限制筆數
        while (recent.size > MAX_LINES || line.at - recent.first().at > BEFORE_MS) recent.removeFirst()
        val a = active ?: return
        a.pending += line
        if (line.at - a.flushed !in 0 until FLUSH_MS) {
            a.flushed = line.at
            write(a.file, "", a.pending.toList())
            a.pending.clear()
        }
    }

    private fun finish(a: Active, at: Long) {
        write(a.file, "", a.pending.toList())
        reasons.forEach { lastEnd[it] = at }
        active = null
    }

    private fun write(file: File, head: String, lines: List<Line>, first: Boolean = false) {
        if (head.isEmpty() && lines.isEmpty()) return
        io.execute {
            if (first && used >= maxBytes) {
                problem = Problem.FULL
                return@execute
            }
            if (!first && !file.exists()) return@execute // 開頭沒有寫成，不留下半份
            try {
                dir.mkdirs()
                val format = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
                val bytes = (head + lines.joinToString("") { "${format.format(Date(it.at))} I/${it.tag}: ${it.text}\n" }).toByteArray()
                file.appendBytes(bytes)
                used += bytes.size
                if (first) {
                    count++
                    lastFile = file.name
                    problem = null
                }
            } catch (e: IOException) {
                problem = Problem.WRITE_FAILED
            }
        }
    }

    companion object {
        const val BEFORE_MS = 60_000L
        const val AFTER_MS = 15_000L
        const val MAX_AFTER_MS = 120_000L
        const val COOLDOWN_MS = 60_000L
        const val FLUSH_MS = 1_000L
        const val MAX_LINES = 10_000
        const val MAX_BYTES = 50_000_000L
    }
}
