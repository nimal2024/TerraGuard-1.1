package com.terraguard.floodrisk

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import kotlin.math.cos
import kotlin.math.sin

class Terrain3dBlockView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var yawDeg: Float = 35f
        set(value) { field = value; invalidate() }

    var exaggeration: Float = 10f
        set(value) { field = value; invalidate() }

    var minElev: Float = 11f
        set(value) { field = value; invalidate() }

    var maxElev: Float = 58f
        set(value) { field = value; invalidate() }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        color = Color.parseColor("#37474F")
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#263238")
        textSize = 32f
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height * 0.48f
        val rx = width * 0.30f
        val ry = rx * 0.50f
        val depth = (height * 0.16f).coerceAtMost(110f) * (exaggeration / 10f).coerceIn(0.5f, 1.5f)

        val rad = Math.toRadians(yawDeg.toDouble())
        val shiftX = (sin(rad) * 18f).toFloat()

        val sidePath = Path().apply {
            moveTo(cx - rx, cy)
            lineTo(cx - rx, cy + depth)
            quadTo(cx + shiftX, cy + ry * 2f + depth, cx + rx, cy + depth)
            lineTo(cx + rx, cy)
            quadTo(cx + shiftX, cy + ry * 2f, cx - rx, cy)
            close()
        }
        fillPaint.color = Color.parseColor("#8D6E63")
        canvas.drawPath(sidePath, fillPaint)
        canvas.drawPath(sidePath, strokePaint)

        val topPath = Path().apply {
            addOval(cx - rx, cy - ry, cx + rx, cy + ry, Path.Direction.CW)
        }
        fillPaint.color = Color.parseColor("#A5D6A7")
        canvas.drawPath(topPath, fillPaint)
        canvas.drawPath(topPath, strokePaint)

        val lowPath = Path().apply {
            addOval(cx - rx * 0.45f, cy - ry * 0.35f, cx + rx * 0.45f, cy + ry * 0.55f, Path.Direction.CW)
        }
        fillPaint.color = Color.parseColor("#EF9A9A")
        canvas.drawPath(lowPath, fillPaint)

        val angle = cos(rad).toFloat()
        canvas.drawLine(cx - rx * angle, cy, cx + rx * angle, cy, strokePaint)
        canvas.drawLine(cx, cy - ry, cx, cy + ry, strokePaint)

        canvas.drawText("Min ${minElev.toInt()}m • Max ${maxElev.toInt()}m", 28f, height - 24f, textPaint)
    }
}
