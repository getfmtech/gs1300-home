package com.zamazmi.gs1300home

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View

/** Three slanted BMW M colour bars (light blue, blue, red), like the frame mockup. */
class StripesView(context: Context, private val gapPx: Float) : View(context) {
    private val colors = intArrayOf(0xFF81C4FF.toInt(), 0xFF1C69D4.toInt(), 0xFFE7222E.toInt())
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val h = height.toFloat()
        val slant = h * 0.7f // 35 degree lean
        // All three bars fit fully inside the view: first starts at the bottom-left corner,
        // last ends at the top-right corner
        val bar = (width - slant - 2 * gapPx) / 3f
        for (i in 0 until 3) {
            val x = i * (bar + gapPx)
            path.reset()
            path.moveTo(x + slant, 0f)
            path.lineTo(x + slant + bar, 0f)
            path.lineTo(x + bar, h)
            path.lineTo(x, h)
            path.close()
            paint.color = colors[i]
            canvas.drawPath(path, paint)
        }
    }
}
