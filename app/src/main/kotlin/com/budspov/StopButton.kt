package com.budspov

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.Button

/**
 * 停止鈕。[hold] 決定要按多久；TalkBack 的點擊一律立刻停止，因為沒辦法長按。
 * 計時用延遲訊息而不是動畫，畫面卡住時也會準時停止。
 */
class StopButton(context: Context, private val onStop: () -> Unit) : View(context) {
    var hold = StopHold.HOLD
        set(v) {
            if (field == v) return
            field = v
            release()
            describe()
            invalidate()
        }

    private val d = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val box = RectF()
    private val clip = Path()
    private var downAt = 0L
    private val fire = Runnable {
        if (downAt == 0L) return@Runnable
        release()
        onStop()
    }

    init {
        minimumHeight = (112 * d).toInt()
        isClickable = true
        isFocusable = true
        describe()
    }

    private fun main() = context.getString(if (hold == StopHold.TAP) R.string.stop_tap else R.string.stop_hold)
    private fun sub() = context.getString(
        when (hold) {
            StopHold.TAP -> R.string.stop_tap_sub
            StopHold.HOLD -> R.string.stop_hold_sub
            StopHold.LOCKED -> R.string.stop_locked
        }
    )

    private fun describe() {
        contentDescription = context.getString(R.string.stop_tap)
    }

    override fun getAccessibilityClassName(): CharSequence = Button::class.java.name

    override fun performClick(): Boolean {
        super.performClick()
        onStop()
        return true
    }

    @SuppressLint("ClickableViewAccessibility") // 觸控要看按住的時間；無障礙點擊走 performClick
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> if (hold == StopHold.TAP) {
                onStop() // 手指一碰到就停，不等放開
            } else {
                downAt = SystemClock.uptimeMillis()
                postDelayed(fire, hold.ms)
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> if (e.x < 0 || e.y < 0 || e.x > width || e.y > height) release()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> release()
        }
        return true
    }

    private fun release() {
        removeCallbacks(fire)
        downAt = 0
        invalidate()
    }

    override fun onDetachedFromWindow() {
        release()
        super.onDetachedFromWindow()
    }

    override fun onDraw(c: Canvas) {
        val rad = 30 * d
        box.set(d, d, width - d, height - d)
        paint.style = Paint.Style.FILL
        paint.color = 0xFF0A0C0B.toInt()
        c.drawRoundRect(box, rad, rad, paint)
        if (downAt > 0) {
            val k = ((SystemClock.uptimeMillis() - downAt).toFloat() / hold.ms).coerceIn(0f, 1f)
            clip.rewind()
            clip.addRoundRect(box, rad, rad, Path.Direction.CW)
            c.save()
            c.clipPath(clip)
            paint.color = 0xB3FF5C5C.toInt()
            c.drawRect(box.left, box.top, box.left + box.width() * k, box.bottom, paint)
            c.restore()
            postInvalidateOnAnimation()
        }
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = d
        paint.color = 0x33FFFFFF
        c.drawRoundRect(box, rad, rad, paint)
        paint.style = Paint.Style.FILL
        val scale = minOf(resources.configuration.fontScale, 1.3f)
        paint.typeface = Typeface.create(Typeface.DEFAULT, 600, false)
        paint.textSize = 28 * d * scale
        val text = main()
        val half = paint.measureText(text) / 2
        val cx = width / 2f + 14 * d
        val y = height / 2f + 2 * d
        paint.color = 0xFFFF5C5C.toInt()
        val sq = 17 * d
        c.drawRoundRect(cx - half - 12 * d - sq, y - sq - 2 * d, cx - half - 12 * d, y - 2 * d, 4 * d, 4 * d, paint)
        paint.color = 0xFFFFFFFF.toInt()
        c.drawText(text, cx, y, paint)
        paint.typeface = Typeface.DEFAULT
        paint.textSize = 14 * d * scale
        paint.color = 0xBFFFFFFF.toInt()
        c.drawText(sub(), width / 2f, y + 28 * d, paint)
    }
}
