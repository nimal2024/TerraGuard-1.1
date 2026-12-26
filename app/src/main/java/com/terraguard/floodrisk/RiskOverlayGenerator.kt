package com.terraguard.floodrisk

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class RiskRenderResult(
    val bitmap: Bitmap,
    val riskPercent: Int,
    val highCutoffMeters: Float,
    val cautionCutoffMeters: Float
)

/**
 * Generates a clean, semi-transparent color-coded elevation + 10m contour overlay.
 * Uses relative elevation (E - E_min) for flood risk bands and 10m intervals
 * for crisp, uncluttered contour lines so satellite imagery & place names stay readable.
 */
object RiskOverlayGenerator {

    fun generateOverlay(grid: ElevationGrid, rainfallMm: Int): RiskRenderResult {
        val n = grid.size
        val pixels = IntArray(n * n)
        val elevRange = (grid.maxElevation - grid.minElevation).coerceAtLeast(2f)

        val rainFactor = (rainfallMm / 300f).coerceIn(0f, 1f)
        val highDelta = (elevRange * (0.06f + 0.42f * rainFactor)).coerceAtLeast(0.5f)
        val cautionDelta = (elevRange * (0.18f + 0.50f * rainFactor)).coerceAtLeast(highDelta + 0.5f)

        val highCutoffAbs = grid.minElevation + highDelta
        val cautionCutoffAbs = grid.minElevation + cautionDelta

        var insideCount = 0
        var highCount = 0
        val cx = (n - 1) / 2f
        val cy = (n - 1) / 2f
        val rMax = n / 2f

        for (y in 0 until n) {
            for (x in 0 until n) {
                val dx = x - cx
                val dy = y - cy
                val dist = sqrt(dx * dx + dy * dy)
                val idx = y * n + x

                if (dist > rMax) {
                    pixels[idx] = Color.TRANSPARENT
                    continue
                }

                val e = grid.elevations[idx]
                val rel = e - grid.minElevation
                insideCount++

                // 10-meter contour interval (clean, uncluttered lines)
                val band = floor(e / 10f).toInt()
                val isContour = if (x > 0 && y > 0) {
                    val leftBand = floor(grid.elevations[idx - 1] / 10f).toInt()
                    val upBand = floor(grid.elevations[idx - n] / 10f).toInt()
                    band != leftBand || band != upBand
                } else false

                pixels[idx] = when {
                    isContour -> Color.argb(150, 255, 255, 255) // Soft 10m white contour line
                    rel <= highDelta -> {
                        highCount++
                        Color.argb(110, 217, 56, 58) // Red: High Risk
                    }
                    rel <= cautionDelta -> Color.argb(95, 232, 146, 37) // Amber: Caution
                    else -> Color.argb(75, 46, 158, 91) // Green: Safe Highlands
                }
            }
        }

        val bitmap = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        bitmap.setPixels(pixels, 0, n, 0, 0, n, n)

        val riskPct = if (insideCount > 0) {
            ((highCount.toFloat() / insideCount) * 100f).roundToInt().coerceIn(0, 100)
        } else 0

        return RiskRenderResult(
            bitmap = bitmap,
            riskPercent = riskPct,
            highCutoffMeters = highCutoffAbs,
            cautionCutoffMeters = cautionCutoffAbs
        )
    }
}
