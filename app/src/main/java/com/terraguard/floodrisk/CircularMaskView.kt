package com.terraguard.floodrisk

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View

/**
 * Draws a crisp circular mask around the MapView so the 2.5 km satellite
 * circle never suffers jagged edges or hardware-acceleration clipping bugs.
 */
class CircularMaskView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F4F6F9") // matches bg_light
        style = Paint.Style.FILL
    }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1E3A52")
        style = Paint.Style.STROKE
        strokeWidth = 6f
    }

    private val maskPath = Path()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val radius = (minOf(width, height) / 2f) - 4f

        maskPath.reset()
        maskPath.fillType = Path.FillType.EVEN_ODD
        maskPath.addRect(0f, 0f, width.toFloat(), height.toFloat(), Path.Direction.CW)
        maskPath.addCircle(cx, cy, radius, Path.Direction.CW)

        canvas.drawPath(maskPath, maskPaint)
        canvas.drawCircle(cx, cy, radius, borderPaint)
    }
}
