package com.charoverlay.demo

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

/** 在整屏上画人名高亮框，点框回调人物 id */
class HighlightView(context: Context) : View(context) {

    data class Box(val rect: Rect, val id: String, val label: String)

    private var boxes: List<Box> = emptyList()
    private var srcW = 1
    private var srcH = 1
    private var downX = 0f
    private var downY = 0f
    private var moved = false

    var onPick: ((String) -> Unit)? = null
    var onEmptyTap: (() -> Unit)? = null

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x3DF2A93B
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFFD98A16.toInt()
        strokeWidth = 2.2f * resources.displayMetrics.density
    }

    fun setData(list: List<Box>, w: Int, h: Int) {
        boxes = list
        srcW = if (w > 0) w else 1
        srcH = if (h > 0) h else 1
        invalidate()
    }

    private fun map(r: Rect): RectF {
        val sx = width.toFloat() / srcW
        val sy = height.toFloat() / srcH
        val pad = 2f * resources.displayMetrics.density
        return RectF(
            r.left * sx - pad,
            r.top * sy - pad,
            r.right * sx + pad,
            r.bottom * sy + pad
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        for (b in boxes) {
            val r = map(b.rect)
            canvas.drawRoundRect(r, 6f, 6f, fillPaint)
            canvas.drawRoundRect(r, 6f, 6f, strokePaint)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x
                downY = e.y
                moved = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (abs(e.x - downX) > 24f || abs(e.y - downY) > 24f) moved = true
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (moved) return true
                val ex = 8f * resources.displayMetrics.density
                var best: Box? = null
                var bestArea = Float.MAX_VALUE
                for (b in boxes) {
                    val r = map(b.rect)
                    if (e.x >= r.left - ex && e.x <= r.right + ex &&
                        e.y >= r.top - ex && e.y <= r.bottom + ex
                    ) {
                        val a = r.width() * r.height()
                        if (a < bestArea) {
                            bestArea = a
                            best = b
                        }
                    }
                }
                val hit = best
                if (hit != null) onPick?.invoke(hit.id) else onEmptyTap?.invoke()
                return true
            }
        }
        return true
    }
}
