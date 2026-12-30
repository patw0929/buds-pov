package com.budspov

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale
import kotlin.math.abs

/** 畫面上的操作；由 MainActivity 執行。 */
interface UiActions {
    fun act(a: Act)

    /** null 代表離開「更多」。 */
    fun open(p: Page?)
    fun back()
    fun lock(on: Boolean)
    fun change(p: Prefs)

    /** 從清單選了一台相機。 */
    fun pick(camera: CameraId)

    /** 空字串代表跟隨系統。 */
    fun language(tag: String)
}

/**
 * 把 [Screen] 畫出來。畫面內容沒變時只更新 [Live] 的數值，不重建；
 * 跟隨、暫停和等待共用 [RunView]，手指按著停止鈕時才不會因為換畫面而失效。
 */
/** 已確認裝置的清單放在 GitHub 的 SUPPORTED_DEVICES.md，新增裝置才不用更新 App。null 時不顯示連結。 */
val DEVICES_URL: String? = "https://github.com/patw0929/buds-pov/blob/main/SUPPORTED_DEVICES.md"

/** 原始碼。 */
const val SOURCE_URL = "https://github.com/patw0929/buds-pov"

class ScreenHost(private val activity: Activity, private val actions: UiActions, private val devicesUrl: String? = DEVICES_URL) {
    val root = FrameLayout(activity)
    private var p = Palette.DARK
    private var shown: Screen? = null
    private var run: RunView? = null
    private var update: (Live) -> Unit = {}
    private var scroll: ScrollView? = null

    init {
        activity.setContentView(root)
        root.setOnApplyWindowInsetsListener { _, insets ->
            val b = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            root.setPadding(b.left, b.top, b.right, b.bottom)
            insets
        }
    }

    /** 主題、語言或字級改變：下一次 [show] 會整個重畫。 */
    fun applyTheme(mode: ThemeMode) {
        p = Palette.of(mode, activity)
        shown = null
        run = null
    }

    fun show(screen: Screen, live: Live) {
        if (screen != shown) {
            val before = shown
            shown = screen
            val r = run
            if (screen is Screen.Running && r != null) r.bind(screen) else build(screen, before)
        }
        run?.live(live)
        update(live)
    }

    private fun build(s: Screen, before: Screen?) {
        val keep = if (before != null && before::class == s::class) scroll?.scrollY ?: 0 else 0
        run = null
        scroll = null
        update = {}
        root.removeAllViews()
        val v = when (s) {
            is Screen.Running -> RunView().also { run = it; it.bind(s) }.view
            is Screen.Moving -> moving(s)
            is Screen.Compatibility -> compatibility(s)
            is Screen.PairGuide -> guide(s)
            is Screen.Setup -> setup(s)
            is Screen.Calibrating -> calibrating(s)
            is Screen.Ready -> ready(s)
            is Screen.Stopped -> stopped(s)
            is Screen.More -> more(s)
            is Screen.Preferences -> preferences(s)
            is Screen.Cameras -> cameras(s)
            is Screen.CurrentCamera -> currentCamera(s)
            is Screen.About -> about(s)
            is Screen.Diagnostics -> diagnostics()
            is Screen.Logs -> logs(s)
            is Screen.Support -> support()
            is Screen.Licenses -> article(R.string.more_licenses, R.string.license_body)
        }
        if (s !is Screen.Running) background(solid(p.bg, 0f), !p.dark)
        root.addView(v, MATCH, MATCH)
        if (keep > 0) scroll?.let { it.post { it.scrollTo(0, keep) } }
    }

    private fun background(b: Drawable, lightBars: Boolean) {
        root.background = b
        val flags = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        activity.window.insetsController?.setSystemBarsAppearance(if (lightBars) flags else 0, flags)
    }

    // ---- 文字與元件 ----

    private fun str(m: Msg): String = activity.getString(m.id, *m.args.map { if (it is Msg) str(it) else it }.toTypedArray())
    private fun str(id: Int) = activity.getString(id)
    private fun dp(v: Int) = (v * activity.resources.displayMetrics.density).toInt()

    private fun solid(color: Int, radius: Float, border: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius * activity.resources.displayMetrics.density
        if (border != null) setStroke(maxOf(1, dp(1)), border)
    }

    private fun pressable(v: View, base: Drawable?, ink: Int, radius: Float) {
        v.background = RippleDrawable(ColorStateList.valueOf(ink and 0xFFFFFF or 0x26000000), base, solid(Color.WHITE, radius))
    }

    private fun text(s: CharSequence, size: Float, color: Int, weight: Int = 400) = TextView(activity).apply {
        text = s
        textSize = size
        setTextColor(color)
        typeface = Typeface.create(Typeface.DEFAULT, weight, false)
        setLineSpacing(0f, 1.15f)
    }

    private fun number(v: TextView) = v.apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        fontFeatureSettings = "tnum"
    }

    private fun column(vararg views: View?) = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        views.filterNotNull().forEach { addView(it, MATCH, WRAP) }
    }

    private fun gap(h: Int) = View(activity).apply { minimumHeight = dp(h) }
    private fun lp(w: Int, h: Int, weight: Float = 0f) = LinearLayout.LayoutParams(w, h, weight)

    private fun title(m: Msg, q: Palette = p, size: Float = 32f) = text(str(m), size, q.ink, 600).apply {
        letterSpacing = -0.01f
        isAccessibilityHeading = true
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }

    private fun primary(b: Btn, emerald: Boolean = false, tall: Boolean = false) = text(str(b.text), if (tall) 21f else 18f, 0, 600).apply {
        gravity = Gravity.CENTER
        minimumHeight = dp(if (tall) 74 else 62)
        setPadding(dp(16), dp(12), dp(16), dp(12))
        val (bg, ink) = when {
            !b.enabled -> p.surface2 to p.ink2
            emerald -> p.ok to p.onOk
            else -> p.ink to p.bg
        }
        setTextColor(ink)
        pressable(this, solid(bg, 21f), ink, 21f)
        button(this, b)
    }

    private fun secondary(b: Btn) = text(str(b.text), 16f, p.ink, 500).apply {
        gravity = Gravity.CENTER
        minimumHeight = dp(50)
        setPadding(dp(10), dp(8), dp(10), dp(8))
        pressable(this, solid(p.surface, 16f, p.line), p.ink, 16f)
        button(this, b)
    }

    private fun button(v: View, b: Btn) {
        v.isEnabled = b.enabled
        v.accessibilityDelegate = asButton
        v.setOnClickListener { actions.act(b.act) }
    }

    private val asButton = object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = android.widget.Button::class.java.name
        }
    }

    private fun iconButton(kind: IconView.Kind, label: Int, q: Palette = p, click: () -> Unit) = IconView(activity, kind, q.ink).apply {
        contentDescription = str(label)
        pressable(this, solid(q.surface, 24f, q.line), q.ink, 24f)
        accessibilityDelegate = asButton
        setOnClickListener { click() }
        layoutParams = lp(dp(48), dp(48))
    }

    private fun topBar(left: View?, center: String?, right: View?) = LinearLayout(activity).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(56)
        if (left != null) addView(left)
        else if (center != null && right != null) addView(View(activity), dp(48), 1)
        addView(text(center.orEmpty(), 17f, p.ink, 600).apply {
            gravity = Gravity.CENTER
            if (center != null) isAccessibilityHeading = true
        }, lp(0, WRAP, 1f))
        if (right != null) addView(right) else if (left != null) addView(View(activity), dp(48), 1)
    }

    private fun moreButton() = iconButton(IconView.Kind.MORE, R.string.a11y_more) { actions.open(Page.MORE) }
    private fun backBar(title: Int) = topBar(iconButton(IconView.Kind.BACK, R.string.back) { actions.back() }, str(title), null)

    private fun banner(b: Banner?): View? {
        b ?: return null
        val (bg, bar) = when (b.tone) {
            Tone.PLAIN -> p.surface to p.ink3
            Tone.OK -> p.okSoft to p.ok
            Tone.WARN -> p.warnSoft to p.warn
            Tone.BAD -> p.badSoft to p.bad
        }
        return LinearLayout(activity).apply {
            background = solid(bg, 16f)
            setPadding(dp(14), dp(13), dp(16), dp(13))
            addView(View(activity).apply { background = solid(bar, 2f) }, lp(dp(4), MATCH).apply { marginEnd = dp(12) })
            addView(text(str(b.text), 15.5f, p.ink, 500).apply {
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }, lp(0, WRAP, 1f))
            layoutParams = lp(MATCH, WRAP)
        }
    }

    /** 上面可以捲動，按鈕固定在下面。 */
    private fun page(top: View, content: LinearLayout, bottom: LinearLayout?) = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(4), dp(20), dp(16))
        addView(top, MATCH, WRAP)
        addView(ScrollView(activity).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            addView(content, MATCH, WRAP)
            scroll = this
        }, lp(MATCH, 0, 1f))
        if (bottom != null) addView(bottom, lp(MATCH, WRAP).apply { topMargin = dp(12) })
    }

    private fun stage(v: View, min: Int) = FrameLayout(activity).apply {
        background = solid(p.surface, 28f, p.line)
        clipToOutline = true
        v.minimumHeight = dp(min)
        addView(v, MATCH, MATCH)
    }

    private fun dot(tone: Tone, q: Palette = p) = View(activity).apply {
        background = solid(toneColor(tone, q), 5f)
        layoutParams = lp(dp(9), dp(9)).apply { marginEnd = dp(12) }
    }

    private fun toneColor(t: Tone, q: Palette = p) = when (t) {
        Tone.PLAIN -> q.ink3
        Tone.OK -> q.ok
        Tone.WARN -> q.warn
        Tone.BAD -> q.bad
    }

    private fun rows(list: List<Row>) = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        list.forEachIndexed { n, r ->
            if (n > 0) addView(divider(0), lp(MATCH, maxOf(1, dp(1))))
            addView(LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(50)
                addView(dot(r.tone))
                addView(text(str(r.label), 16.5f, p.ink, 500))
                addView(text(str(r.value), 15f, if (r.tone == Tone.OK) p.ok else if (r.tone == Tone.BAD) p.bad else p.ink2, 500).apply {
                    gravity = Gravity.END
                }, lp(0, WRAP, 1f).apply { marginStart = dp(12) })
                if (r.act != Act.NONE) {
                    addView(IconView(activity, IconView.Kind.CHEVRON, p.ink3), lp(dp(18), dp(18)).apply { marginStart = dp(6) })
                    pressable(this, null, p.ink, 12f)
                    accessibilityDelegate = asButton
                    setOnClickListener { actions.act(r.act) }
                }
            })
        }
    }

    private fun divider(inset: Int) = View(activity).apply {
        setBackgroundColor(p.line)
        layoutParams = lp(MATCH, maxOf(1, dp(1))).apply { marginStart = dp(inset) }
    }

    private fun LinearLayout.space(h: Int) = apply { addView(View(activity), lp(MATCH, dp(h))) }
    private fun LinearLayout.fill(v: View) = apply { addView(v, lp(MATCH, 0, 1f)) }
    private fun LinearLayout.put(v: View?, top: Int = 0) = apply {
        if (v != null) addView(v, lp(MATCH, WRAP).apply { topMargin = dp(top) })
    }

    private fun pairOf(a: Btn, b: Btn) = LinearLayout(activity).apply {
        addView(secondary(a), lp(0, MATCH, 1f))
        addView(secondary(b), lp(0, MATCH, 1f).apply { marginStart = dp(10) })
    }

    private val recenterAndCalibrate get() =
        pairOf(Btn(Msg(R.string.btn_recenter), Act.RECENTER), Btn(Msg(R.string.btn_recalibrate), Act.CALIBRATE))

    // ---- 準備 ----

    private fun compatibility(s: Screen.Compatibility) = page(
        topBar(null, null, null),
        column(title(Msg(R.string.compat_title))).put(text(str(R.string.compat_body), 16f, p.ink2), 8).space(18)
            .fill(stage(DevicesView(activity, p, headOn = s.rows[1].tone == Tone.OK, cameraOn = false), 170))
            .put(rows(s.rows), 10).put(banner(s.banner), 10),
        column(text(str(R.string.compat_note), 14f, p.ink2)).put(primary(s.main), 14),
    )

    private fun guide(s: Screen.PairGuide) = page(
        topBar(null, null, moreButton()),
        column(title(s.title)).put(text(str(s.body), 16f, p.ink2), 8).space(12).apply { s.steps.forEachIndexed { n, x -> put(guideStep(n + 1, x), 10) } }
            .put(banner(s.banner), 14),
        column(primary(s.main, emerald = true)).put(s.second?.let(::secondary), 10),
    )

    private fun guideStep(n: Int, s: GuideStep) = LinearLayout(activity).apply {
        val now = s.status == StepStatus.CURRENT
        background = solid(if (now) p.okSoft else p.surface, 18f, if (now) p.ok else p.line)
        setPadding(dp(16), dp(15), dp(16), dp(15))
        val done = s.status == StepStatus.DONE
        addView(number(text(if (done) "✓" else "$n", 14f, if (now) p.onOk else if (done) p.ok else p.ink2)).apply {
            gravity = Gravity.CENTER
            background = solid(if (now) p.ok else if (done) p.okSoft else p.surface2, 15f)
            if (done) contentDescription = str(R.string.a11y_done) else if (now) contentDescription = "$n, ${str(R.string.a11y_current)}"
        }, lp(dp(30), dp(30)).apply { marginEnd = dp(14) })
        addView(column(text(str(s.title), 16.5f, p.ink, 600)).put(text(str(s.sub), 14.5f, p.ink2), 3), lp(0, WRAP, 1f))
    }

    private fun setup(s: Screen.Setup) = page(
        topBar(null, null, moreButton()),
        column(title(s.title)).put(text(str(s.body), 16f, p.ink2), 8).space(18)
            .fill(stage(DevicesView(activity, p, s.headOn, s.cameraOn), 200))
            .put(rows(s.rows), 10).put(banner(s.banner), 10),
        column(primary(s.main, emerald = s.main.act == Act.CALIBRATE)).put(s.second?.let(::secondary), 10),
    )

    // ---- 校正 ----

    private fun calibrating(s: Screen.Calibrating) = page(
        topBar(iconButton(IconView.Kind.BACK, R.string.back) { actions.act(Act.CANCEL_CALIBRATION) }, null, null),
        column(title(s.title, size = 36f)).put(text(str(s.body), 17f, p.ink2), 8).put(banner(s.banner), 14).space(18)
            .fill(stage(CalibrationView(activity, p, s.step), 240)),
        column(LinearLayout(activity).apply {
            // 看前方，然後每個動作各有「做」和「回正」兩步
            listOfNotNull(R.string.cal_p1, R.string.cal_p2, R.string.cal_p3.takeIf { s.tilt }).forEachIndexed { n, name ->
                val part = (s.done - 1 - 2 * n).coerceIn(0, 2)
                val active = s.done in 1 + 2 * n..2 + 2 * n || n == 0 && s.done == 0
                addView(column(ProgressBar(activity, p, part / 2f), text(str(name), 15f, if (active) p.ink else p.ink2, if (active) 700 else 400).apply {
                    setPadding(0, dp(7), 0, 0)
                }), lp(0, WRAP, 1f).apply { if (n > 0) marginStart = dp(8) })
            }
        }).put(text(str(R.string.cal_hint), 14f, p.ink2).apply { gravity = Gravity.CENTER }, 12),
    )

    // ---- 準備好了、停止 ----

    /** 頭和相機的圖，右邊是上下角度。 */
    private fun beside(motion: View, pitch: View) = LinearLayout(activity).apply {
        addView(motion, lp(0, MATCH, 1f))
        addView(pitch, lp(dp(64), MATCH))
    }

    private fun ready(s: Screen.Ready): View {
        val strip = AzimuthView(activity, p)
        val motion = MotionView(activity, p, labels = false)
        motion.minimumHeight = dp(170)
        val pitch = PitchView(activity, p)
        update = {
            strip.degrees = it.look?.right
            pitch.degrees = it.look?.up
            motion.set(it.look, Look(0.0, 0.0)) // 雲台還沒開始動
        }
        val stage = FrameLayout(activity).apply {
            background = solid(p.surface, 28f, p.line)
            addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(8), dp(16), dp(8), 0)
                addView(strip, lp(MATCH, dp(104)))
                addView(divider(0), lp(MATCH, maxOf(1, dp(1))).apply { setMargins(dp(16), dp(8), dp(16), 0) })
                addView(beside(motion, pitch), lp(MATCH, 0, 1f))
            }, MATCH, MATCH)
        }
        return page(
            topBar(null, null, moreButton()),
            column(title(Msg(R.string.ready_title))).put(text(str(R.string.ready_body), 16f, p.ink2), 8).put(banner(s.banner), 14).space(16).fill(stage),
            column(text(str(R.string.ready_note), 14f, p.ink2)).put(primary(s.main, emerald = true, tall = true), 12).put(recenterAndCalibrate, 10),
        )
    }


    private fun stopped(s: Screen.Stopped) = page(
        topBar(null, null, moreButton()),
        column(title(s.title)).put(text(str(s.body), 17f, p.ink2), 8).put(banner(s.banner), 14).space(18)
            .fill(stage(DevicesView(activity, p, headOn = s.main.act == Act.START, cameraOn = s.main.act != Act.CONNECT), 170))
            .put(if (s.offerSave) saveCard(s.saved) else null, 14),
        column(primary(s.main, emerald = true, tall = true)).put(if (s.more) recenterAndCalibrate else null, 10),
    )

    private fun saveCard(saved: Boolean) = LinearLayout(activity).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = solid(p.surface, 18f, p.line)
        setPadding(dp(16), dp(12), dp(12), dp(12))
        addView(column(text(str(R.string.save_title), 16f, p.ink, 600)).put(text(str(R.string.save_body), 14f, p.ink2), 2), lp(0, WRAP, 1f))
        addView(secondary(Btn(Msg(if (saved) R.string.save_done else R.string.save_btn), Act.SAVE_LOG, !saved)).apply {
            setPadding(dp(18), dp(8), dp(18), dp(8))
            if (saved) setTextColor(p.ok)
        }, lp(WRAP, WRAP).apply { marginStart = dp(12) })
    }

    // ---- 雲台正在動 ----

    private fun moving(s: Screen.Moving): View {
        val motion = MotionView(activity, p, labels = false)
        update = { live -> live.pose?.let { motion.set(null, Look(it.yaw, it.pitch)) } }
        return LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(60), dp(20), dp(16))
            put(title(s.title, size = 36f)).put(text(str(s.body), 17f, p.ink2), 8).space(18).fill(stage(motion, 120))
            addView(StopButton(activity) { actions.act(Act.STOP) }.apply { hold = StopHold.TAP }, lp(MATCH, dp(116)).apply { topMargin = dp(16) })
        }
    }

    /** 等待、跟隨中和暫停。停止鈕從頭到尾是同一個。 */
    private inner class RunView {
        val view = FrameLayout(activity)
        private val hazard = HazardView(activity)
        private val tools = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL or Gravity.END; minimumHeight = dp(56) }
        private val name = text("", 40f, 0, 600).apply {
            isAccessibilityHeading = true
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE
        }
        private val body = text("", 19f, 0, 600).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        private val art = FrameLayout(activity)
        private val stop = StopButton(activity) { actions.act(Act.STOP) }
        private var strip: AzimuthView? = null
        private var motion: MotionView? = null
        private var pitch: PitchView? = null
        private var handle: HandleView? = null
        private var bound: Screen.Running? = null

        init {
            val column = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(10), dp(20), dp(16))
                put(tools).put(name).put(body, 8)
                addView(art, lp(MATCH, 0, 1f).apply { topMargin = dp(12) })
                addView(stop, lp(MATCH, dp(116)).apply { topMargin = dp(12) })
            }
            view.addView(column, MATCH, MATCH)
            view.addView(hazard, FrameLayout.LayoutParams(MATCH, dp(10), Gravity.TOP))
        }

        fun bind(s: Screen.Running) {
            val before = bound
            bound = s
            stop.hold = s.stop
            val paused = s.phase == Phase.PAUSED
            val q = if (paused) Palette.PAUSE else if (s.phase == Phase.FOLLOWING) Palette.FOLLOW else p
            if (before?.phase != s.phase) {
                hazard.visibility = if (paused) View.VISIBLE else View.GONE
                background(
                    when (s.phase) {
                        Phase.CENTERING -> solid(p.bg, 0f)
                        Phase.FOLLOWING -> GradientDrawable().apply {
                            gradientType = GradientDrawable.RADIAL_GRADIENT
                            colors = intArrayOf(0xFF106043.toInt(), 0xFF083324.toInt(), 0xFF041E15.toInt())
                            setGradientCenter(0.5f, 0.34f)
                            gradientRadius = activity.resources.displayMetrics.heightPixels * 0.62f
                        }
                        Phase.PAUSED -> GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xFFFFC224.toInt(), 0xFFF0AA00.toInt()))
                    },
                    lightBars = !q.dark,
                )
            }
            name.text = str(s.title)
            name.setTextColor(q.ink)
            body.text = s.body?.let(::str).orEmpty()
            body.visibility = if (s.body == null) View.GONE else View.VISIBLE
            body.setTextColor(q.ink2)
            tools.removeAllViews()
            val locked = s.stop == StopHold.LOCKED
            if (locked) {
                tools.addView(text(str(R.string.locked_hint), 15f, q.ink2, 600).apply { gravity = Gravity.END }, lp(0, WRAP, 1f).apply { marginEnd = dp(12) })
                // 解鎖要長按，輕碰只提示，才不會誤觸就解開
                tools.addView(iconButton(IconView.Kind.LOCKED, R.string.unlock, q) {
                    Toast.makeText(activity, R.string.locked_hint, Toast.LENGTH_SHORT).show()
                }.apply { setOnLongClickListener { actions.lock(false); true } })
            } else {
                tools.addView(iconButton(IconView.Kind.UNLOCKED, R.string.lock, q) { actions.lock(true) })
            }
            if (before?.phase == s.phase && before.showHandle == s.showHandle) return
            art.removeAllViews()
            strip = null
            motion = null
            pitch = null
            handle = null
            if (s.showHandle) {
                handle = HandleView(activity, q).also { art.addView(it, MATCH, MATCH) }
                return
            }
            val st = AzimuthView(activity, q).also { strip = it }
            val mo = MotionView(activity, q, labels = true).also { motion = it }
            val pi = PitchView(activity, q).also { pitch = it }
            art.addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(st, lp(MATCH, dp(104)))
                addView(beside(mo, pi), lp(MATCH, 0, 1f))
            }, MATCH, MATCH)
        }

        fun live(l: Live) {
            strip?.degrees = l.pose?.yaw
            pitch?.degrees = l.pose?.pitch
            motion?.set(l.look, l.pose?.let { Look(it.yaw, it.pitch) } ?: Look(0.0, 0.0))
            handle?.handle = l.pose?.handle
        }
    }

    // ---- 更多 ----

    private fun group(label: Int, vararg items: View?) = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        addView(text(str(label), 14f, p.ink2, 600).apply {
            setPadding(dp(6), dp(18), 0, dp(7))
            isAccessibilityHeading = true
        })
        addView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = solid(p.surface, 20f, p.line)
            clipToOutline = true
            items.filterNotNull().forEachIndexed { n, v ->
                if (n > 0) addView(divider(16))
                addView(v, MATCH, WRAP)
            }
        }, MATCH, WRAP)
    }

    private fun item(label: String, value: String?, color: Int = p.ink, enabled: Boolean = true, click: (() -> Unit)?) = LinearLayout(activity).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(54)
        setPadding(dp(16), dp(10), dp(14), dp(10))
        addView(text(label, 16f, if (enabled) color else p.ink3, 500), lp(WRAP, WRAP))
        addView(text(value.orEmpty(), 15f, p.ink2).apply { gravity = Gravity.END }, lp(0, WRAP, 1f).apply { marginStart = dp(12) })
        if (click != null) {
            addView(IconView(activity, IconView.Kind.CHEVRON, p.ink3), lp(dp(18), dp(18)).apply { marginStart = dp(6) })
            pressable(this, null, p.ink, 0f)
            isEnabled = enabled
            accessibilityDelegate = asButton
            setOnClickListener { click() }
        }
    }

    private fun more(s: Screen.More) = page(
        backBar(R.string.more_title),
        column(banner(s.banner)).put(
            group(
                R.string.grp_app,
                item(str(R.string.more_prefs), null) { actions.open(Page.PREFS) },
            )
        ).put(
            group(
                R.string.row_camera,
                item(str(R.string.cam_title), s.camera, enabled = s.canChoose) { actions.act(Act.CHOOSE_CAMERA) },
                item(str(R.string.more_test), str(R.string.more_test_value), enabled = s.canTest) { confirmTest() },
                if (s.cameraActive) item(str(R.string.more_disconnect), null, p.bad) { actions.act(Act.DISCONNECT); actions.open(null) } else null,
            )
        ).put(
            group(
                R.string.grp_head,
                item(str(R.string.btn_bluetooth), null) { actions.act(Act.BLUETOOTH) },
                item(str(R.string.more_repair), null) { actions.act(Act.PAIR) },
            )
        ).put(
            group(
                R.string.grp_logs,
                item(str(R.string.more_save), null) { actions.act(Act.SAVE_LOG) },
                item(str(R.string.more_logs), activity.getString(R.string.more_logs_value, "${s.logs}")) { actions.open(Page.LOGS) },
                item(str(R.string.more_diag), null) { actions.open(Page.DIAGNOSTICS) },
            )
        ).put(
            group(
                R.string.grp_about,
                item(str(R.string.more_about), null) { actions.open(Page.ABOUT) },
                item(str(R.string.more_support), null) { actions.open(Page.SUPPORT) },
                item(str(R.string.more_licenses), null) { actions.open(Page.LICENSES) },
            )
        ).space(20),
        null,
    )

    // ---- 相機 ----

    private fun cameras(s: Screen.Cameras): View {
        val content = column(banner(s.banner))
        if (s.list.isNotEmpty()) {
            content.put(group(R.string.cam_nearby, *s.list.map(::cameraItem).toTypedArray()))
                .put(note(if (s.list.any { !it.id.model.verified }) R.string.cam_untested else R.string.cam_closer))
        } else if (s.banner == null) {
            content.put(title(Msg(R.string.cam_searching), size = 24f), 24).put(text(str(R.string.cam_searching_body), 16f, p.ink2), 8)
        }
        return page(backBar(R.string.cam_title), content.space(20), s.main?.let { column(primary(it)) })
    }

    private fun cameraItem(c: CameraRow): View {
        val signal = str(
            when (c.signal) {
                Signal.GONE -> R.string.cam_gone
                Signal.WEAK -> R.string.cam_weak
                Signal.MEDIUM -> R.string.cam_medium
                Signal.STRONG -> R.string.cam_strong
            }
        )
        val value = if (c.last) activity.getString(R.string.cam_last, signal) else signal
        return item(c.id.label, value, if (c.id.model.verified) p.ink else p.warn, c.signal != Signal.GONE) { actions.pick(c.id) }
    }

    private fun currentCamera(s: Screen.CurrentCamera) = page(
        backBar(R.string.row_camera),
        column(title(s.name?.let { Msg(R.string.cam_name, it) } ?: Msg(R.string.row_camera), size = 26f)).apply { setPadding(dp(4), dp(24), dp(4), 0) }
            .put(text(str(s.status), 17f, if (s.connected) p.ok else p.ink2, 500), 6).put(banner(s.banner), 16).space(20),
        column(secondary(Btn(Msg(R.string.cam_change), Act.CHANGE_CAMERA)))
            .put(secondary(Btn(Msg(if (s.connected) R.string.more_disconnect else R.string.btn_cancel), Act.DISCONNECT)), 10),
    )

    private fun about(s: Screen.About) = page(
        backBar(R.string.more_about),
        column(title(Msg(R.string.app_name))).apply { setPadding(0, dp(24), 0, 0) }.put(
            group(
                R.string.more_about,
                item(str(R.string.about_version), s.version, click = null),
                item(str(R.string.about_author), "Patrick Wang (@patw0929)", click = null),
                item(str(R.string.about_source), "GitHub") { openWeb(SOURCE_URL) },
            )
        ).put(note(R.string.sup_unofficial)).space(20),
        null,
    )

    private fun dialog() = AlertDialog.Builder(
        activity, if (p.dark) android.R.style.Theme_DeviceDefault_Dialog_Alert else android.R.style.Theme_DeviceDefault_Light_Dialog_Alert,
    )

    private fun confirmTest() {
        dialog().setTitle(R.string.test_confirm_title).setMessage(R.string.test_confirm_body)
            .setNegativeButton(R.string.btn_cancel, null)
            .setPositiveButton(R.string.test_confirm_go) { _, _ -> actions.act(Act.TEST_MOVE) }
            .show()
    }

    // ---- 偏好設定 ----

    private fun <T> choose(title: Int, options: List<Pair<T, String>>, now: T, pick: (T) -> Unit) = item(
        str(title), options.first { it.first == now }.second,
    ) {
        dialog().setTitle(title)
            .setSingleChoiceItems(options.map { it.second }.toTypedArray(), options.indexOfFirst { it.first == now }) { d, n ->
                d.dismiss()
                pick(options[n].first)
            }
            .setNegativeButton(R.string.btn_cancel, null).show()
    }

    private fun toggle(title: Int, on: Boolean, change: (Boolean) -> Unit) = LinearLayout(activity).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(54)
        setPadding(dp(16), dp(10), dp(16), dp(10))
        addView(text(str(title), 16f, p.ink, 500), lp(0, WRAP, 1f))
        addView(ToggleView(activity, p, on), lp(dp(46), dp(28)))
        pressable(this, null, p.ink, 0f)
        contentDescription = str(title)
        stateDescription = str(if (on) R.string.on else R.string.off)
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = android.widget.Switch::class.java.name
            }
        }
        setOnClickListener { change(!on) }
    }

    private fun note(id: Int): View = text(str(id), 14f, p.ink2).apply { setPadding(dp(6), dp(8), dp(6), 0) }

    private fun speedName(s: SpeedLimit) = str(
        when (s) {
            SpeedLimit.GENTLE -> R.string.speed_gentle
            SpeedLimit.STANDARD -> R.string.speed_standard
            SpeedLimit.FAST -> R.string.speed_fast
            SpeedLimit.FASTEST -> R.string.speed_fastest
        }
    )

    private fun preferences(s: Screen.Preferences): View {
        val v = s.prefs
        val speed = item(str(R.string.pref_speed), speedName(v.speed)) {
            val all = SpeedLimit.entries
            val names = all.map { "${speedName(it)}\n${str(if (it.verified) R.string.speed_verified else R.string.speed_advanced)}" }
            dialog().setTitle(R.string.pref_speed).setSingleChoiceItems(names.toTypedArray(), v.speed.ordinal) { d, n ->
                d.dismiss()
                actions.change(v.copy(speed = all[n]))
            }.setNegativeButton(R.string.btn_cancel, null).show()
        }
        return page(
            backBar(R.string.more_prefs),
            column(
                group(
                    R.string.pref_app,
                    choose(
                        R.string.pref_lang,
                        listOf("" to str(R.string.lang_system), "zh" to str(R.string.lang_zh), "en" to str(R.string.lang_en)),
                        s.language.takeIf { it == "zh" || it == "en" }.orEmpty(),
                    ) { actions.language(if (it == "zh") "zh-Hant" else it) },
                    choose(
                        R.string.pref_theme,
                        listOf(
                            ThemeMode.DARK to str(R.string.theme_dark), ThemeMode.LIGHT to str(R.string.theme_light),
                            ThemeMode.SYSTEM to str(R.string.theme_system),
                        ), v.theme,
                    ) { actions.change(v.copy(theme = it)) },
                ),
                group(
                    R.string.pref_follow,
                    speed,
                    choose(
                        R.string.pref_smooth,
                        listOf(
                            Smoothness.STEADY to str(R.string.smooth_steady), Smoothness.BALANCED to str(R.string.smooth_balanced),
                            Smoothness.RESPONSIVE to str(R.string.smooth_responsive),
                        ), v.smooth,
                    ) { actions.change(v.copy(smooth = it)) },
                    choose(R.string.pref_gain, Gain.entries.map { it to activity.getString(R.string.gain_value, "${it.factor}") }, v.gain) {
                        actions.change(v.copy(gain = it))
                    },
                    toggle(R.string.pref_invert_pan, v.invertPan) { actions.change(v.copy(invertPan = it)) },
                    toggle(R.string.pref_invert_tilt, v.invertTilt) { actions.change(v.copy(invertTilt = it)) },
                ),
                if (v.speed.verified) null else note(R.string.speed_advanced),
                group(
                    R.string.pref_control,
                    choose(
                        R.string.pref_stop,
                        listOf(StopMode.HOLD to str(R.string.stop_mode_hold), StopMode.TAP to str(R.string.stop_mode_tap)), v.stopMode,
                    ) { actions.change(v.copy(stopMode = it)) },
                    toggle(R.string.pref_tap, v.earbudTap) { actions.change(v.copy(earbudTap = it)) },
                    toggle(R.string.pref_haptics, v.haptics) { actions.change(v.copy(haptics = it)) },
                ),
                if (v.earbudTap) note(R.string.pref_tap_note) else null,
                if (v.stopMode == StopMode.TAP) note(R.string.stop_mode_tap_note) else null,
                if (v.haptics) null else note(R.string.haptics_off_note),
            ).put(secondary(Btn(Msg(R.string.pref_reset), Act.NONE)).apply {
                setOnClickListener {
                    dialog().setTitle(R.string.pref_reset).setMessage(R.string.pref_reset_body)
                        .setNegativeButton(R.string.btn_cancel, null)
                        .setPositiveButton(R.string.pref_reset) { _, _ ->
                            actions.change(Prefs())
                            actions.language("")
                        }.show()
                }
            }, 26).space(20),
            null,
        )
    }

    // ---- 診斷與說明 ----

    private fun diagnostics(): View {
        val live = mutableListOf<(Live) -> Unit>()
        fun row(label: Int, unit: String = "", color: (Live) -> Int = { p.ink }, value: (Live) -> String?) = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(46)
            setPadding(dp(16), dp(7), dp(16), dp(7))
            addView(text(str(label), 15.5f, p.ink2, 500), lp(WRAP, WRAP))
            val v = number(text("—", 16f, p.ink)).apply { gravity = Gravity.END }
            addView(v, lp(0, WRAP, 1f).apply { marginStart = dp(12) })
            if (unit.isNotEmpty()) addView(text(unit, 13f, p.ink2).apply { setPadding(dp(5), 0, 0, 0) }, lp(dp(38), WRAP))
            live += { l ->
                val t = value(l) ?: "—"
                if (!TextUtils.equals(v.text, t)) v.text = t
                v.setTextColor(color(l))
            }
        }
        fun f(x: Double) = "%.1f".format(Locale.US, abs(x))
        fun signed(x: Double) = (if (x < -0.05) "−" else if (x > 0.05) "+" else "") + f(x)
        fun state(on: Boolean) = if (on) p.ok else p.ink2
        val light = View(activity).apply { layoutParams = lp(dp(48), dp(9)) }
        val v = page(
            topBar(iconButton(IconView.Kind.BACK, R.string.back) { actions.back() }, str(R.string.more_diag), FrameLayout(activity).apply {
                addView(light, FrameLayout.LayoutParams(dp(9), dp(9), Gravity.CENTER))
                layoutParams = lp(dp(48), dp(48))
            }),
            column(
                group(
                    R.string.grp_head,
                    row(R.string.diag_look, "°") { l -> l.look?.let { "${signed(it.right)} / ${signed(it.up)}" } },
                    row(R.string.diag_speed, "°/s") { l -> f(l.headSpeed) },
                    row(R.string.diag_rate, "Hz", { state(it.headRate > 1) }) { "%.0f".format(Locale.US, it.headRate) },
                    row(R.string.diag_age, "ms") { l -> l.headAgeMs?.let { if (it < 10_000) "$it" else "> 9999" } },
                    row(R.string.diag_error, "°") { l -> l.calibrationError?.let(::f) },
                ),
                group(
                    R.string.grp_gimbal,
                    row(R.string.diag_yaw, "°") { l -> l.pose?.let { signed(it.yaw) } },
                    row(R.string.diag_pitch, "°") { l -> l.pose?.let { signed(it.pitch) } },
                    row(R.string.diag_native, "°") { l -> l.pose?.let { signed(it.native) } },
                    row(R.string.diag_handle, "°") { l -> l.pose?.let { signed(it.handle) } },
                    row(R.string.diag_mode) { l ->
                        l.pose?.mode?.let { str(if (it == 1) R.string.mode_fpv else if (it == 2) R.string.mode_stable else R.string.mode_unknown) }
                    },
                    row(R.string.diag_pose_rate, "Hz", { state(it.poseRate > 1) }) { "%.0f".format(Locale.US, it.poseRate) },
                    row(R.string.pref_speed, "°/s") { "%.0f".format(Locale.US, it.speedLimit) },
                ),
                group(
                    R.string.grp_system,
                    row(R.string.diag_helper, "", { state(it.helper) }) { str(if (it.helper) R.string.diag_running else R.string.diag_stopped) },
                    row(R.string.diag_hid, "", { state(it.sensor) }) { str(if (it.sensor) R.string.diag_attached else R.string.diag_detached) },
                ),
            ).space(20),
            null,
        )
        var on: Boolean? = null
        update = { l ->
            live.forEach { it(l) }
            val now = l.headRate > 1
            if (now != on) light.background = solid(if (now) p.ok else p.ink3, 5f)
            on = now
        }
        return v
    }

    private fun logs(s: Screen.Logs) = page(
        backBar(R.string.more_logs),
        column(banner(s.banner)).put(
            group(
                R.string.grp_logs,
                item(str(R.string.logs_count), "${s.count}", click = null),
                item(str(R.string.logs_last), s.last ?: if (s.count == 0) str(R.string.logs_none) else "—", click = null),
            )
        ).put(text(str(R.string.logs_body), 15.5f, p.ink2), 18)
            .put(number(text("/sdcard/Android/data/${activity.packageName}/files/incidents", 14f, p.ink)).apply { setTextIsSelectable(true) }, 10)
            .space(20),
        column(primary(Btn(Msg(R.string.more_save), Act.SAVE_LOG))),
    )

    private fun openWeb(url: String) {
        runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { Trace.w("no browser: ${it.javaClass.simpleName}") }
    }

    /** 只寫條件，不列機型；機型會一直增加。 */
    private fun support(): View {
        fun fact(name: Int, value: Int) = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            addView(text(str(name), 16f, p.ink, 600))
            put(text(str(value), 15f, p.ink2), 3)
        }
        return page(
            backBar(R.string.more_support),
            column(
                group(
                    R.string.sup_devices,
                    fact(R.string.sup_camera, R.string.sup_camera_text),
                    fact(R.string.sup_headphones, R.string.sup_headphones_text),
                    fact(R.string.sup_phone, R.string.sup_phone_text),
                    devicesUrl?.let { url -> item(str(R.string.sup_list), "GitHub", p.ok) { openWeb(url) } },
                )
            ).put(
                group(
                    R.string.sup_before,
                    fact(R.string.sup_calibrate, R.string.sup_calibrate_text),
                    fact(R.string.sup_reboot, R.string.sup_reboot_text),
                    fact(R.string.sup_conflict, R.string.sup_conflict_text),
                    fact(R.string.sup_mode, R.string.sup_mode_text),
                )
            ).put(
                group(
                    R.string.sup_during,
                    fact(R.string.sup_range, R.string.sup_range_text),
                    fact(R.string.sup_tilt, R.string.sup_tilt_text),
                    fact(R.string.sup_leave, R.string.sup_leave_text),
                )
            ).put(text(str(R.string.sup_unofficial), 14f, p.ink2).apply { setPadding(dp(6), 0, dp(6), 0) }, 18).space(20),
            null,
        )
    }

    private fun article(title: Int, body: Int) = page(
        backBar(title), column(text(str(body), 16f, p.ink).apply { setLineSpacing(0f, 1.3f) }).apply { setPadding(dp(4), dp(18), dp(4), dp(20)) }, null,
    )

    private companion object {
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }
}
