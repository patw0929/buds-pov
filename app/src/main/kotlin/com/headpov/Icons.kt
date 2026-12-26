package com.headpov

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View

/** 介面上的小圖示，畫在 24×24 的格子裡。 */
@SuppressLint("ViewConstructor")
class IconView(context: Context, private val kind: Kind, private val ink: Int) : View(context) {
    enum class Kind { BACK, MORE, CHEVRON, LOCKED, UNLOCKED }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ink
        style = Paint.Style.STROKE
        strokeWidth = 2f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()
    private val r = RectF()

    override fun onDraw(c: Canvas) {
        val s = minOf(width / 24f, resources.displayMetrics.density)
        c.translate(width / 2f - 12 * s, height / 2f - 12 * s)
        c.scale(s, s)
        path.rewind()
        when (kind) {
            Kind.BACK -> { path.moveTo(14.5f, 5.5f); path.lineTo(8f, 12f); path.lineTo(14.5f, 18.5f) }
            Kind.CHEVRON -> { path.moveTo(9f, 5f); path.lineTo(16f, 12f); path.lineTo(9f, 19f) }
            Kind.MORE -> {
                paint.style = Paint.Style.FILL
                for (x in listOf(5.5f, 12f, 18.5f)) c.drawCircle(x, 12f, 1.8f, paint)
                return
            }
            Kind.LOCKED, Kind.UNLOCKED -> {
                r.set(5f, 11f, 19f, 20.5f)
                paint.style = if (kind == Kind.LOCKED) Paint.Style.FILL_AND_STROKE else Paint.Style.STROKE
                c.drawRoundRect(r, 2f, 2f, paint)
                paint.style = Paint.Style.STROKE
                path.moveTo(8f, 11f)
                path.lineTo(8f, 7f)
                r.set(8f, 3f, 16f, 11f)
                path.arcTo(r, 180f, if (kind == Kind.LOCKED) 180f else 150f)
                if (kind == Kind.LOCKED) path.lineTo(16f, 11f)
            }
        }
        c.drawPath(path, paint)
    }
}

/** 校正進度的一段。 */
@SuppressLint("ViewConstructor")
class ProgressBar(context: Context, private val p: Palette, private val part: Float) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    // View 預設會撐滿上層給的空間，所以自己固定高度
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (5 * resources.displayMetrics.density).toInt())

    override fun onDraw(c: Canvas) {
        val rad = height / 2f
        paint.color = p.lineStrong
        c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), rad, rad, paint)
        if (part <= 0) return
        paint.color = p.ok
        c.drawRoundRect(0f, 0f, width * part, height.toFloat(), rad, rad, paint)
    }
}

@SuppressLint("ViewConstructor")
class ToggleView(context: Context, private val p: Palette, private val on: Boolean) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onDraw(c: Canvas) {
        val h = height.toFloat()
        paint.color = if (on) p.ok else p.lineStrong
        c.drawRoundRect(0f, 0f, width.toFloat(), h, h / 2, h / 2, paint)
        paint.color = if (on) p.onOk else p.ink2
        // 位置也不同，不只靠顏色
        c.drawCircle(if (on) width - h / 2 else h / 2, h / 2, h * 0.36f, paint)
    }
}
