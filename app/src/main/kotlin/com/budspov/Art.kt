package com.budspov

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** 頭和 Pocket 4 的平面圖形。像照鏡子，看得到臉和鏡頭，左右和使用者相同；座標沿用設計稿，單位由呼叫端縮放。 */
class Art {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val r = RectF()
    private val shoulders = Path().apply {
        moveTo(-74f, 116f); cubicTo(-74f, 88f, -56f, 76f, -32f, 70f); lineTo(-16f, 66f); lineTo(16f, 66f)
        lineTo(32f, 70f); cubicTo(56f, 76f, 74f, 88f, 74f, 116f); close()
    }
    private val chest = Path().apply {
        moveTo(-70f, 116f); cubicTo(-70f, 92f, -52f, 80f, -28f, 74f); lineTo(-12f, 70f); lineTo(12f, 70f)
        lineTo(28f, 74f); cubicTo(52f, 80f, 70f, 92f, 70f, 116f); close()
    }
    private val skull = Path().apply {
        moveTo(0f, -48f); cubicTo(24f, -48f, 39f, -31f, 39f, -6f); cubicTo(39f, 21f, 24f, 41f, 0f, 41f)
        cubicTo(-24f, 41f, -39f, 21f, -39f, -6f); cubicTo(-39f, -31f, -24f, -48f, 0f, -48f); close()
    }
    private val band = Path()
    private val neck = Path()

    /** 脖子：下端固定在肩膀，上端跟著頭歪，中間彎過去，歪頭時才不會和頭分開。 */
    private fun neck(c: Canvas, half: Float, top: Float, base: Float, roll: Double, color: Int) {
        val a = roll * PI / 180
        val sn = sin(a).toFloat()
        val cs = cos(a).toFloat()
        fun x(px: Float, py: Float) = px * cs - (py - PIVOT) * sn
        fun y(px: Float, py: Float) = PIVOT + px * sn + (py - PIVOT) * cs
        neck.rewind()
        neck.moveTo(-half, base)
        neck.quadTo(-half, PIVOT, x(-half, top), y(-half, top))
        neck.lineTo(x(half, top), y(half, top))
        neck.quadTo(half, PIVOT, half, base)
        neck.close()
        fill.color = color
        c.drawPath(neck, fill)
    }

    private fun rect(c: Canvas, x: Float, y: Float, w: Float, h: Float, rad: Float, color: Int) {
        fill.color = color
        r.set(x, y, x + w, y + h)
        c.drawRoundRect(r, rad, rad, fill)
    }

    private fun body(on: Boolean, dark: Boolean) = if (on) (if (dark) 0xFFE8ECE9 else 0xFF181E1B).toInt() else (if (dark) 0xFF38403C else 0xFFC2C7C3).toInt()
    private fun accent(on: Boolean, dark: Boolean) = if (on) (if (dark) 0xFF22D38E else 0xFF12B87A).toInt() else (if (dark) 0xFF4F5A54 else 0xFF9AA39E).toInt()

    /** 圖上的角度放大才看得清楚；數字仍是真實角度。 */
    private fun shown(yaw: Double) = (yaw * 2.1).coerceIn(-75.0, 75.0) * PI / 180

    fun head(c: Canvas, x: Float, y: Float, s: Float, yaw: Double, pitch: Double, on: Boolean, dark: Boolean, roll: Double = 0.0) {
        val a = shown(yaw)
        val sn = sin(a).toFloat()
        val cs = cos(a).toFloat()
        val p = (-sin((pitch * 1.4).coerceIn(-80.0, 80.0) * PI / 180) * 16).toFloat()
        val body = body(on, dark)
        val shadow = if (on) (if (dark) 0xFFBDC5C0 else 0xFF4A534F).toInt() else (if (dark) 0xFF2B322E else 0xFFB1B7B2).toInt()
        val ear = accent(on, dark)
        val ridge = sn * 26
        c.save()
        c.translate(x, y)
        c.scale(s, s)
        fill.color = shadow
        c.drawPath(shoulders, fill)
        neck(c, 16f, 30f, 67f, roll, shadow)
        fill.color = body
        c.drawPath(chest, fill)
        neck(c, 12f, 48f, 71f, roll, body)
        c.rotate(roll.toFloat(), 0f, PIVOT)
        fun earAt(side: Int) { // -1 左耳、1 右耳
            val depth = -side * sn // 正的是靠近看的人：右轉時左耳轉過來
            val k = 0.8f + 0.25f * maxOf(0f, 0.5f + depth)
            c.save()
            c.translate(side * cs * 37, 4 + p * 0.3f)
            c.scale(k, k)
            if (on) {
                fill.color = ear
                fill.alpha = 56
                c.drawCircle(0f, 0f, 14f, fill)
            }
            rect(c, -5.5f, -9.5f, 11f, 19f, 5.5f, ear)
            c.restore()
        }
        // 轉到後面的耳朵被頭擋住；看正前方時兩耳一樣
        val hidden = if (sn > 0.12f) 1 else if (sn < -0.12f) -1 else 0
        if (hidden != 0) earAt(hidden)
        fill.color = body
        c.drawPath(skull, fill)
        line.color = shadow
        line.strokeWidth = 2f
        line.pathEffect = null
        line.alpha = 140
        c.drawLine(ridge, -32 + p * 0.4f, ridge * 1.12f, 22 + p * 0.5f, line)
        band.rewind()
        band.moveTo(-28 + ridge * 0.25f, -12 + p * 0.5f)
        band.quadTo(ridge, -19 + p * 0.5f, 28 + ridge * 0.25f, -12 + p * 0.5f)
        line.color = if (on) accent(true, !dark) else shadow
        line.strokeWidth = 1.8f
        c.drawPath(band, line)
        if (hidden != -1) earAt(-1)
        if (hidden != 1) earAt(1)
        c.restore()
    }

    fun camera(c: Canvas, x: Float, y: Float, s: Float, yaw: Double, pitch: Double, on: Boolean, dark: Boolean) {
        val a = shown(yaw)
        val sn = sin(a).toFloat()
        val cs = cos(a).toFloat()
        val p = (-sin((pitch * 1.4).coerceIn(-80.0, 80.0) * PI / 180) * 12).toFloat()
        val w = 23 * cs + 20 * abs(sn)
        val body = body(on, dark)
        val trim = if (on) (if (dark) 0xFF111513 else 0xFFEAE8E1).toInt() else (if (dark) 0xFF252B28 else 0xFFA9B0AC).toInt()
        val lens = accent(on, dark)
        c.save()
        c.translate(x, y)
        c.scale(s, s)
        rect(c, -19f, 26f, 38f, 86f, 11f, body)
        rect(c, -13f, 36f, 26f, 36f, 5f, trim)
        if (on) {
            fill.color = lens
            c.drawCircle(0f, 46f, 2.2f, fill)
            rect(c, -6f, 53f, 12f, 1.8f, 0.9f, lens)
        }
        fill.color = trim
        c.drawCircle(0f, 88f, 4.5f, fill)
        rect(c, -5.5f, 12f, 11f, 17f, 3f, body)
        rect(c, -w, -23f, 2 * w, 42f, 12f, body)
        val lx = sn * 29
        rect(c, lx - 5 - 7 * cs, -12 + p, 10 + 14 * cs, 20f, 5.5f, lens)
        fill.color = if (dark) 0xFF051F15.toInt() else Color.WHITE
        fill.alpha = if (on) 166 else 51
        c.drawCircle(lx + 1, -2 + p, 3.2f * maxOf(0.3f, cs), fill)
        c.restore()
    }

    /** 從側面看，鏡頭朝右。[lean] 是順時針傾斜的度數；鏡頭由雲台保持水平，所以不跟著歪。原點在手把底部。 */
    fun cameraSide(c: Canvas, s: Float, lean: Float, ink: Int, trim: Int) {
        c.save()
        c.scale(s, s)
        c.save()
        c.rotate(lean)
        rect(c, -17f, -96f, 34f, 96f, 11f, ink)
        rect(c, -11f, -86f, 22f, 34f, 5f, trim)
        rect(c, -5f, -112f, 10f, 20f, 3f, ink)
        c.restore()
        val a = lean * PI / 180
        c.translate((sin(a) * 124).toFloat(), (-cos(a) * 124).toFloat())
        rect(c, -22f, -19f, 40f, 38f, 12f, ink)
        rect(c, 14f, -11f, 14f, 22f, 5f, ink)
        rect(c, 19f, -7f, 6f, 14f, 3f, trim)
        c.restore()
    }
}

private const val PIVOT = 58f // 歪頭時繞著脖子轉的高度

/** 共用的縮放和畫筆。 */
abstract class ArtView(context: Context, protected val p: Palette) : View(context) {
    protected val art = Art()
    protected val d = resources.displayMetrics.density
    protected val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    protected val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }

    init {
        contentDescription = context.getString(R.string.a11y_stage)
    }

    protected fun sp(v: Float) = v * d * minOf(resources.configuration.fontScale, 1.4f)

    /** [pair] 畫完後頭和相機的中心，標籤要對齊。 */
    protected var headX = 0f
    protected var cameraX = 0f

    /** 頭在左、相機在右，照可用的空間縮放並置中。 */
    protected fun pair(c: Canvas, top: Float, bottom: Float, head: Look, lens: Look, headOn: Boolean, cameraOn: Boolean) {
        val s = min((bottom - top) / 185f, width / 300f)
        val y = top + (bottom - top) / 2 - 34 * s
        headX = width / 2f - 42 * s // 頭寬 148、相機寬 48、中心相距 134
        cameraX = headX + 134 * s
        art.head(c, headX, y, s, head.right, head.up, headOn, p.dark)
        art.camera(c, cameraX, y, s * 1.03f, lens.right, lens.up, cameraOn, p.dark)
    }

    protected companion object { val FRONT = Look(0.0, 0.0) }
}

/** 準備、相容性檢查、停止：裝置連上了沒。 */
class DevicesView(context: Context, p: Palette, private val headOn: Boolean, private val cameraOn: Boolean) : ArtView(context, p) {
    override fun onDraw(c: Canvas) = pair(c, 14 * d, height - 14 * d, FRONT, FRONT, headOn, cameraOn)
}

/** 水平方位尺規：中央是目前角度，刻度跟著移動。 */
class AzimuthView(context: Context, p: Palette) : ArtView(context, p) {
    /** null 代表沒有資料。 */
    var degrees: Double? = null
        set(v) {
            if (field == v) return
            field = v
            invalidate()
        }
    private val mono = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)

    init {
        minimumHeight = (92 * d).toInt()
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO // 一直變的數字念出來只會干擾
        paint.fontFeatureSettings = "tnum"
    }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f
        val base = 38 * d
        val unit = 3.6f * d
        val v = degrees
        stroke.pathEffect = null
        stroke.color = p.ink3
        stroke.strokeWidth = d
        c.drawLine(10 * d, base, width - 10 * d, base, stroke)
        paint.typeface = mono
        paint.textAlign = Paint.Align.CENTER
        if (v != null) {
            val span = (width / unit / 2).toInt() + 5
            val first = ((v - span) / 5).toInt() * 5
            for (deg in first..(v + span).toInt() step 5) {
                val x = cx + ((deg - v) * unit).toFloat()
                if (x < 12 * d || x > width - 12 * d) continue
                val major = deg % 15 == 0
                stroke.color = if (deg == 0) p.ok else if (major) p.ink else p.ink3
                stroke.strokeWidth = if (deg == 0) 2.5f * d else 1.3f * d
                c.drawLine(x, if (major) base - 14 * d else base - 8 * d, x, base - d, stroke)
                if (deg % 30 == 0) {
                    paint.color = p.ink2
                    paint.textSize = sp(11f)
                    c.drawText(if (deg == 0) "0" else "${abs(deg)}", x, base - 20 * d, paint)
                }
            }
        }
        // 中央指標畫在尺規下方，不會蓋住數字
        stroke.color = p.ok
        stroke.strokeWidth = 3 * d
        c.drawLine(cx, base + 2 * d, cx, base + 10 * d, stroke)
        val n = v?.roundToInt()
        paint.color = p.ink
        paint.textSize = sp(30f)
        val number = if (n == null) "—" else "${abs(n)}°"
        val y = base + 14 * d + paint.textSize * 0.86f
        c.drawText(number, cx, y, paint)
        if (n == null) return
        val half = paint.measureText(number) / 2
        paint.color = p.ok
        paint.textSize = sp(14f)
        val name = context.getString(if (n == 0) R.string.dir_front else if (n > 0) R.string.dir_right else R.string.dir_left)
        if (n < 0) {
            paint.textAlign = Paint.Align.RIGHT
            c.drawText(name, cx - half - 10 * d, y, paint)
        } else {
            paint.textAlign = Paint.Align.LEFT
            c.drawText(name, cx + half + 10 * d, y, paint)
        }
    }
}

/** 上下角度的直式尺規，和 [AzimuthView] 同一種讀法：左側指標固定，刻度跟著移動，上面是正的。 */
class PitchView(context: Context, p: Palette) : ArtView(context, p) {
    /** null 代表沒有資料。 */
    var degrees: Double? = null
        set(v) {
            if (field == v) return
            field = v
            invalidate()
        }
    private val mono = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        paint.fontFeatureSettings = "tnum"
    }

    override fun onDraw(c: Canvas) {
        val v = degrees
        val cx = width / 2f
        // 數字在尺規上方，方向寫在數字上面
        val n = v?.roundToInt()
        paint.textAlign = Paint.Align.CENTER
        paint.typeface = mono
        paint.textSize = sp(14f)
        var y = 6 * d + paint.textSize
        if (n != null) {
            paint.color = p.ok
            c.drawText(context.getString(if (n == 0) R.string.dir_level else if (n > 0) R.string.dir_up else R.string.dir_down), cx, y, paint)
        }
        paint.color = p.ink
        paint.textSize = sp(22f)
        y += paint.textSize * 1.05f
        c.drawText(if (n == null) "—" else "${abs(n)}°", cx, y, paint)

        val top = y + 14 * d
        val bottom = height - 12 * d
        if (bottom - top < 60 * d) return // 太矮就只留數字
        val base = cx + 6 * d
        val cy = (top + bottom) / 2
        val unit = 2.6f * d
        stroke.pathEffect = null
        stroke.color = p.ink3
        stroke.strokeWidth = d
        c.drawLine(base, top, base, bottom, stroke)
        if (v != null) {
            val span = ((bottom - top) / unit / 2).toInt() + 5
            for (deg in ((v - span) / 5).toInt() * 5..(v + span).toInt() step 5) {
                val at = cy - ((deg - v) * unit).toFloat()
                if (at < top || at > bottom) continue
                val major = deg % 15 == 0
                stroke.color = if (deg == 0) p.ok else if (major) p.ink else p.ink3
                stroke.strokeWidth = if (deg == 0) 2.5f * d else 1.3f * d
                c.drawLine(base + d, at, base + (if (major) 14 else 8) * d, at, stroke)
            }
        }
        stroke.color = p.ok
        stroke.strokeWidth = 3 * d
        c.drawLine(base - 10 * d, cy, base - 2 * d, cy, stroke)
    }
}

/** 準備好了（只有頭動）和跟隨中（兩個都動）。 */
class MotionView(context: Context, p: Palette, private val labels: Boolean) : ArtView(context, p) {
    private var head = FRONT
    private var lens = FRONT
    private var headOn = true

    fun set(look: Look?, pose: Look) {
        val on = look != null
        val h = look ?: head
        if (on == headOn && h == head && pose == lens) return
        headOn = on
        head = h
        lens = pose
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        val bottom = height - (if (labels) 34 else 12) * d
        pair(c, 10 * d, bottom, head, lens, headOn, true)
        if (!labels) return
        paint.typeface = Typeface.DEFAULT_BOLD
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = sp(13f)
        paint.color = p.ink2
        c.drawText(context.getString(R.string.label_head), headX, height - 10 * d, paint)
        paint.color = p.ok
        c.drawText(context.getString(R.string.label_gimbal), cameraX, height - 10 * d, paint)
    }
}

/** 校正示範：照目前的步驟做動作，回正時頭轉回中央。 */
class CalibrationView(context: Context, p: Palette, private val step: Calibrator.Step) : ArtView(context, p) {
    private val start = SystemClock.uptimeMillis()
    private val dash = DashPathEffect(floatArrayOf(5 * d, 6 * d), 0f)
    private val oval = RectF()

    override fun onDraw(c: Canvas) {
        val animate = ValueAnimator.areAnimatorsEnabled() && step != Calibrator.Step.FRONT_1
        // 1.2 秒做動作，再停 1.6 秒，和實際要停住的時間接近
        val t = if (animate) ((SystemClock.uptimeMillis() - start) % 2800) / 1200f else 1f
        val e = ((1 - cos(t.coerceIn(0f, 1f) * PI)) / 2)
        val s = min(height / 215f, width / 205f)
        val cx = width / 2f
        val cy = height / 2f - 30 * s
        var yaw = 0.0
        var pitch = 0.0
        var roll = 0.0
        when (step) {
            Calibrator.Step.TURN -> yaw = 36 * e
            Calibrator.Step.FRONT_2 -> yaw = 36 * (1 - e)
            Calibrator.Step.UP -> pitch = 40 * e
            Calibrator.Step.FRONT_3 -> pitch = 40 * (1 - e)
            Calibrator.Step.TILT -> roll = 26 * e
            Calibrator.Step.FRONT_4 -> roll = 26 * (1 - e)
            else -> Unit
        }
        val rad = 84 * s
        oval.set(cx - rad, cy - rad, cx + rad, cy + rad)
        stroke.pathEffect = null
        stroke.color = p.line
        stroke.strokeWidth = d
        c.drawArc(oval, 150f, 240f, false, stroke)
        // 正前方的基準線；回正時亮起
        stroke.color = if (step.gesture) p.ink3 else p.ok
        stroke.strokeWidth = 2 * d
        c.drawLine(cx, cy - rad - 7 * d, cx, cy - rad + 7 * d, stroke)
        if (step == Calibrator.Step.TURN || step == Calibrator.Step.TILT) {
            stroke.color = p.ok
            stroke.strokeWidth = 2.5f * d
            stroke.pathEffect = dash
            c.drawArc(oval, -84f, if (step == Calibrator.Step.TURN) 56f else 36f, false, stroke)
            stroke.pathEffect = null
        } else if (step == Calibrator.Step.UP) {
            val x = cx + 62 * s
            stroke.color = p.ok
            stroke.strokeWidth = 2.5f * d
            c.drawLine(x, cy + 14 * s, x, cy - 34 * s, stroke)
            c.drawLine(x, cy - 34 * s, x - 7 * s, cy - 25 * s, stroke)
            c.drawLine(x, cy - 34 * s, x + 7 * s, cy - 25 * s, stroke)
        }
        art.head(c, cx, cy, s * 1.25f, yaw, pitch, true, p.dark, roll)
        if (animate) postInvalidateDelayed(33)
    }
}

/**
 * 手把斜了多少。姿態資料只量得到鏡頭前後方向的傾斜，所以從側面畫，鏡頭朝右；
 * 往右倒就是往鏡頭前方斜，往左倒就是往後。
 */
class HandleView(context: Context, p: Palette) : ArtView(context, p) {
    /** [Pose.handle]；正的是往後斜。 */
    var handle: Double? = null
        set(v) {
            if (v == null || field?.roundToInt() == v.roundToInt()) return // 斷訊時留著最後的角度
            field = v
            invalidate()
        }
    private val oval = RectF()
    private val dash = DashPathEffect(floatArrayOf(5 * d, 6 * d), 0f)

    override fun onDraw(c: Canvas) {
        val h = handle ?: return
        val lean = (-h).toFloat()
        val text = 58 * d // 下方兩行文字
        val s = min((height - text) / 185f, width / 330f)
        val cx = width / 2f
        val rad = 150 * s
        val cy = (height - text - 20 * s + rad) / 2 // 圖和文字一起置中；手把底部斜過來會再低 20
        val label = cy + 20 * s
        oval.set(cx - rad, cy - rad, cx + rad, cy + rad)
        paint.color = p.surface
        c.drawArc(oval, -90f, lean, true, paint)
        stroke.color = p.ink
        stroke.strokeWidth = 2.5f * d
        stroke.pathEffect = null
        c.drawArc(oval, -90f, lean, false, stroke)
        stroke.strokeWidth = 1.5f * d
        stroke.pathEffect = dash
        c.drawLine(cx, cy, cx, cy - rad - 10 * d, stroke)
        c.save()
        c.translate(cx, cy)
        art.cameraSide(c, s, lean, p.ink, 0xFFFFC224.toInt())
        c.restore()
        // 角度寫在扶正要去的那一側，不會和相機重疊
        val side = if (lean >= 0) -1 else 1
        paint.color = p.ink
        paint.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        paint.fontFeatureSettings = "tnum"
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = sp(40f)
        val deg = abs(h).roundToInt()
        c.drawText("$deg°", cx + side * width * 0.27f, cy - rad * 0.42f, paint)
        paint.typeface = Typeface.DEFAULT_BOLD
        paint.textSize = sp(15f)
        val way = context.getString(if (lean >= 0) R.string.handle_forward else R.string.handle_back)
        c.drawText(way, cx, label + 24 * d, paint)
        paint.typeface = Typeface.DEFAULT
        paint.textSize = sp(13f)
        c.drawText(context.getString(R.string.handle_target), cx, label + 46 * d, paint)
        contentDescription = String.format(Locale.US, context.getString(R.string.handle_now), "$deg", way)
    }
}

/** 暫停時最上方的斜紋；不靠顏色也看得出和跟隨中不同。 */
class HazardView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF151103.toInt() }
    private val path = Path()

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onDraw(c: Canvas) {
        val h = height.toFloat()
        val w = h * 1.1f
        c.clipRect(0f, 0f, width.toFloat(), h)
        path.rewind()
        var x = -h
        while (x < width) {
            path.moveTo(x, h)
            path.lineTo(x + h, 0f)
            path.lineTo(x + h + w, 0f)
            path.lineTo(x + w, h)
            path.close()
            x += 2 * w
        }
        c.drawPath(path, paint)
    }
}
