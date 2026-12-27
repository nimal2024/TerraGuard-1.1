package com.terraguard.floodrisk

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import java.util.Locale
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

class Terrain3dBlockView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var yawDeg: Float = 35f
        set(value) { field = value; invalidate() }

    var exaggeration: Float = 10f
        set(value) { field = value; invalidate() }

    var minElev: Float = 0f
        set(value) { field = value; invalidate() }

    var maxElev: Float = 47f
        set(value) { field = value; invalidate() }

    var zoneLabel: String = "5.0 km"
        set(value) { field = value; invalidate() }

    var riskPercent: Int = 0
        set(value) { field = value; invalidate() }

    var stressMm: Int = 110
        set(value) { field = value; invalidate() }

    private var elevGrid: FloatArray? = null
    private var gridCols: Int = 0
    private var gridRows: Int = 0

    fun setElevationMatrix(values: FloatArray?, cols: Int, rows: Int) {
        elevGrid = values
        gridCols = cols
        gridRows = rows
        invalidate()
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val meshPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.4f
        color = Color.parseColor("#45263238")
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.4f
        color = Color.parseColor("#15324B")
    }
    private val waterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#441E88E5")
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#15324B")
        textSize = 30f
        isFakeBoldText = true
    }
    private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#455A64")
        textSize = 25f
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec).takeIf { it > 0 } ?: 760
        val h = (w * 0.82f).toInt().coerceIn(520, 820)
        setMeasuredDimension(w, h)
    }

    private fun sampleHeight(u: Float, v: Float): Float {
        val g = elevGrid
        if (g != null && gridCols > 1 && gridRows > 1 && g.size >= gridCols * gridRows) {
            val c = (u * (gridCols - 1)).toInt().coerceIn(0, gridCols - 1)
            val r = (v * (gridRows - 1)).toInt().coerceIn(0, gridRows - 1)
            return g[r * gridCols + c]
        }
        val dx = (u - 0.5f) * 2f
        val dy = (v - 0.5f) * 2f
        val ridge = cos(dx * 3.1f) * 0.35f + sin(dy * 2.7f) * 0.35f + 0.5f
        return minElev + (maxElev - minElev) * ridge.coerceIn(0f, 1f)
    }

    private fun heightColor(norm: Float): Int {
        val t = norm.coerceIn(0f, 1f)
        return when {
            t < 0.33f -> Color.parseColor("#E57373") // Lowland / High Risk
            t < 0.66f -> Color.parseColor("#FFD54F") // Mid / Caution
            else -> Color.parseColor("#81C784")      // Ridge / Safe
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.parseColor("#F4F7FA"))

        val cx = width * 0.5f
        val cy = height * 0.45f
        val rx = min(width * 0.34f, 260f)
        val ry = rx * 0.48f
        val skirtDepth = (height * 0.14f).coerceIn(48f, 105f)
        val reliefScale = (exaggeration / 10f).coerceIn(0.4f, 2.0f) * 42f

        val rad = Math.toRadians(yawDeg.toDouble())
        val cosA = cos(rad).toFloat()
        val sinA = sin(rad).toFloat()

        // Soil skirt base
        val skirtPath = Path().apply {
            moveTo(cx - rx, cy)
            lineTo(cx - rx, cy + skirtDepth)
            quadTo(cx, cy + ry * 2.05f + skirtDepth, cx + rx, cy + skirtDepth)
            lineTo(cx + rx, cy)
            quadTo(cx, cy + ry * 2.05f, cx - rx, cy)
            close()
        }
        fillPaint.color = Color.parseColor("#6D4C41")
        canvas.drawPath(skirtPath, fillPaint)
        canvas.drawPath(skirtPath, borderPaint)

        // Isometric DEM relief mesh (painter's order back-to-front)
        val steps = 18
        val span = max(1f, maxElev - minElev)
        for (r in 0 until steps) {
            val v0 = r.toFloat() / steps
            val v1 = (r + 1).toFloat() / steps
            for (c in 0 until steps) {
                val u0 = c.toFloat() / steps
                val u1 = (c + 1).toFloat() / steps

                fun project(u: Float, v: Float): Pair<Float, Float> {
                    val xLocal = (u - 0.5f) * 2f
                    val yLocal = (v - 0.5f) * 2f
                    val rotX = xLocal * cosA - yLocal * sinA
                    val rotY = xLocal * sinA + yLocal * cosA
                    val hNorm = ((sampleHeight(u, v) - minElev) / span).coerceIn(0f, 1f)
                    val px = cx + rotX * rx
                    val py = cy + rotY * ry - hNorm * reliefScale
                    return px to py
                }

                val (x00, y00) = project(u0, v0)
                val (x10, y10) = project(u1, v0)
                val (x11, y11) = project(u1, v1)
                val (x01, y01) = project(u0, v1)

                val distFromCenter = sqrt(((u0 + u1) * 0.5f - 0.5f).let { it * it } + ((v0 + v1) * 0.5f - 0.5f).let { it * it })
                if (distFromCenter > 0.62f) continue

                val avgNorm = (
                    ((sampleHeight(u0, v0) - minElev) / span) +
                        ((sampleHeight(u1, v1) - minElev) / span)
                    ) * 0.5f

                val cellPath = Path().apply {
                    moveTo(x00, y00)
                    lineTo(x10, y10)
                    lineTo(x11, y11)
                    lineTo(x01, y01)
                    close()
                }
                fillPaint.color = heightColor(avgNorm)
                canvas.drawPath(cellPath, fillPaint)
                canvas.drawPath(cellPath, meshPaint)
            }
        }

        // Reference stress water plane slice
        val waterLevel = (stressMm.coerceIn(0, 150) / 150f) * 0.35f
        val waterRect = RectF(
            cx - rx * (0.65f + waterLevel),
            cy + ry * 0.25f,
            cx + rx * (0.65f + waterLevel),
            cy + ry * 0.85f
        )
        canvas.drawOval(waterRect, waterPaint)

        // Compass labels
        canvas.drawText("N", cx - 10f, cy - ry - 36f, labelPaint)
        canvas.drawText("S", cx - 10f, cy + ry + skirtDepth + 36f, labelPaint)
        canvas.drawText("W", cx - rx - 36f, cy + 8f, labelPaint)
        canvas.drawText("E", cx + rx + 14f, cy + 8f, labelPaint)

        canvas.drawText(
            String.format(Locale.US, "%s  •  Min %.0fm • Max %.0fm • Risk %d%%", zoneLabel, minElev, maxElev, riskPercent),
            24f,
            height - 54f,
            labelPaint
        )
        canvas.drawText(
            String.format(Locale.US, "Yaw %.0f°  •  %.0fx Exaggeration  •  Stress Ref %d mm", yawDeg, exaggeration, stressMm),
            24f,
            height - 20f,
            subPaint
        )
    }

    fun renderSnapshotBitmap(): Bitmap {
        val w = width.takeIf { it > 0 } ?: 760
        val h = height.takeIf { it > 0 } ?: 600
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        draw(Canvas(bmp))
        return bmp
    }
}
