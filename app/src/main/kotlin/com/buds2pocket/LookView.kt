package com.buds2pocket

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View

/** 以正前方為中心畫出目前看的方向；格線每 30°，範圍 ±90°。 */
class LookView(context: Context) : View(context) {
    var look: Look? = null
        set(value) {
            field = value
            invalidate()
        }

    private val grid = Paint().apply { color = Color.DKGRAY; strokeWidth = 2f }
    private val axis = Paint().apply { color = Color.GRAY; strokeWidth = 4f }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(80, 220, 120) }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val w = MeasureSpec.getSize(widthSpec)
        setMeasuredDimension(w, w * 3 / 4)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        for (deg in -90..90 step 30) {
            val p = if (deg == 0) axis else grid
            val x = w / 2 + deg / RANGE * w / 2
            val y = h / 2 - deg / RANGE * h / 2
            canvas.drawLine(x, 0f, x, h, p)
            canvas.drawLine(0f, y, w, y, p)
        }
        val l = look ?: return
        val x = w / 2 + (l.right.toFloat() / RANGE).coerceIn(-1f, 1f) * w / 2
        val y = h / 2 - (l.up.toFloat() / RANGE).coerceIn(-1f, 1f) * h / 2
        canvas.drawCircle(x, y, w / 30, dot)
    }

    private companion object {
        const val RANGE = 95f
    }
}
