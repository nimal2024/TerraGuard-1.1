package com.terraguard.floodrisk

import android.graphics.Canvas
import android.graphics.Paint
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.annotation.ColorInt
import kotlin.math.PI
import kotlin.math.roundToLong

object TerraGuardPalette {
    @ColorInt const val RAINFALL: Int = 0xFF2563EB.toInt()
    @ColorInt const val SOIL_MOISTURE: Int = 0xFFD97706.toInt()
    @ColorInt const val THRESHOLD: Int = 0xFFDC2626.toInt()
    @ColorInt const val SAFE_BUFFER: Int = 0xFF15803D.toInt()
    @ColorInt const val SURPLUS_FILL: Int = 0x332563EB.toInt()
    @ColorInt const val TRACK_BG: Int = 0xFFE2E8F0.toInt()
    @ColorInt const val TEXT_PRIMARY: Int = 0xFF0F172A.toInt()
    @ColorInt const val TEXT_SECONDARY: Int = 0xFF334155.toInt()

    const val DEFAULT_THRESHOLD_MM = 110
    const val MAX_THRESHOLD_MM = 150
    const val REFERENCE_MASK_RADIUS_KM = 5.0
    const val REFERENCE_HIGH_RISK_AREA_KM2 = 13.35
    const val REFERENCE_HIGH_RISK_SHARE_PCT = 17.0
    const val STALE_AFTER_MINUTES = 180L
    const val LIVE_WINDOW_MINUTES = 30L
    const val DMC_EMERGENCY_NOTE =
        "DMC 117 Official Alerts Only | Susceptibility/Stress Index Only (Not Modeled Flood Depth)"
}

enum class TelemetryStatus { LIVE, CACHED, STALE, OFFLINE, INVALID }

data class OpenMeteoSnapshot(
    val rainfallMm: Float?,
    val soilMoistureMm: Float?,
    val fetchedAtIso: String?,
    val ageMinutes: Long?,
    val isFromCache: Boolean
) {
    fun normalized(): OpenMeteoSnapshot = copy(ageMinutes = ageMinutes?.coerceAtLeast(0L))
}

data class GuardedTelemetry(
    val status: TelemetryStatus,
    val rainfallMm: Float?,
    val soilMoistureMm: Float?,
    val provenanceLabel: String,
    val isUsableForStress: Boolean,
    val isSimulatedFromStale: Boolean = false
)

data class StressMetrics(
    val radiusKm: Double,
    val watchAreaKm2: Double,
    val loadRatioPct: Double?,
    val surplusGapMm: Double?,
    val thresholdMarginMm: Double?,
    val excessVolumeEquivalentM3: Long?,
    val highRiskAreaKm2ForRadius: Double?,
    val highRiskAreaM2ForRadius: Long?,
    val isRadiusMaskExact: Boolean
)

data class ReportRenderPayload(
    val zoneLabel: String,
    val radiusKm: Double,
    val thresholdMm: Int,
    val telemetry: GuardedTelemetry,
    val metrics: StressMetrics,
    val isSimulatedFromStale: Boolean,
    val pageWidth: Int = 1240,
    val pageHeight: Int = 1754
)

object TerrainAreaCalculator {
    fun watchAreaKm2(radiusKm: Double): Double {
        val safeRadius = radiusKm.coerceAtLeast(0.0)
        return PI * safeRadius * safeRadius
    }

    fun areaKm2ToM2(areaKm2: Double): Long = (areaKm2 * 1_000_000.0).roundToLong()
}

interface HydroSourceGateway {
    fun isTerrainReady(radiusKm: Double): Boolean
    fun loadOpenMeteoSnapshot(): OpenMeteoSnapshot?
}

class HydroRepository(private val gateway: HydroSourceGateway) {
    fun evaluateState(
        radiusKm: Double,
        thresholdMm: Int,
        allowStaleForSimulation: Boolean = false
    ): Pair<GuardedTelemetry, StressMetrics> {
        val terrainReady = gateway.isTerrainReady(radiusKm)
        val raw = gateway.loadOpenMeteoSnapshot()?.normalized()
        val terrainPrefix = if (terrainReady) "DEM+OSM Ready" else "DEM/OSM Missing"

        if (raw == null || raw.rainfallMm == null || raw.soilMoistureMm == null) {
            val telemetry = GuardedTelemetry(
                status = TelemetryStatus.OFFLINE,
                rainfallMm = null,
                soilMoistureMm = null,
                provenanceLabel = "$terrainPrefix | Weather N/A (Offline)",
                isUsableForStress = false,
                isSimulatedFromStale = false
            )
            return telemetry to emptyMetrics(radiusKm)
        }

        if (raw.rainfallMm < 0f || raw.soilMoistureMm < 0f || raw.rainfallMm.isNaN() || raw.soilMoistureMm.isNaN()) {
            val telemetry = GuardedTelemetry(
                status = TelemetryStatus.INVALID,
                rainfallMm = null,
                soilMoistureMm = null,
                provenanceLabel = "$terrainPrefix | Invalid Telemetry Guarded",
                isUsableForStress = false,
                isSimulatedFromStale = false
            )
            return telemetry to emptyMetrics(radiusKm)
        }

        val age = raw.ageMinutes ?: Long.MAX_VALUE
        val status = when {
            !raw.isFromCache && age <= TerraGuardPalette.LIVE_WINDOW_MINUTES -> TelemetryStatus.LIVE
            age <= TerraGuardPalette.STALE_AFTER_MINUTES -> TelemetryStatus.CACHED
            else -> TelemetryStatus.STALE
        }

        val timePart = raw.fetchedAtIso ?: "unknown"
        val isSimulated = (status == TelemetryStatus.STALE && allowStaleForSimulation)
        val usable = status == TelemetryStatus.LIVE || status == TelemetryStatus.CACHED || isSimulated

        val labelTag = when {
            status == TelemetryStatus.LIVE -> "Open-Meteo (Live)"
            status == TelemetryStatus.CACHED -> "Open-Meteo (Cached)"
            isSimulated -> "Open-Meteo (Stale • SIM)"
            else -> "Open-Meteo (Stale • Blocked)"
        }

        val telemetry = GuardedTelemetry(
            status = status,
            rainfallMm = if (usable) raw.rainfallMm else null,
            soilMoistureMm = if (usable) raw.soilMoistureMm else null,
            provenanceLabel = "$terrainPrefix | $labelTag • $timePart",
            isUsableForStress = usable,
            isSimulatedFromStale = isSimulated
        )

        val watchArea = TerrainAreaCalculator.watchAreaKm2(radiusKm)
        val maskExact = kotlin.math.abs(radiusKm - TerraGuardPalette.REFERENCE_MASK_RADIUS_KM) < 0.001
        val maskAreaKm2 = if (maskExact) TerraGuardPalette.REFERENCE_HIGH_RISK_AREA_KM2 else null
        val maskAreaM2 = maskAreaKm2?.let(TerrainAreaCalculator::areaKm2ToM2)

        val rain = telemetry.rainfallMm
        val moist = telemetry.soilMoistureMm
        if (!usable || rain == null || moist == null) {
            return telemetry to StressMetrics(
                radiusKm = radiusKm,
                watchAreaKm2 = watchArea,
                loadRatioPct = null,
                surplusGapMm = null,
                thresholdMarginMm = null,
                excessVolumeEquivalentM3 = null,
                highRiskAreaKm2ForRadius = maskAreaKm2,
                highRiskAreaM2ForRadius = maskAreaM2,
                isRadiusMaskExact = maskExact
            )
        }

        val safeThreshold = thresholdMm.coerceAtLeast(1).toDouble()
        val gap = (rain - moist).toDouble()
        val margin = thresholdMm - rain.toDouble()
        val ratio = (rain / safeThreshold) * 100.0
        val surplusDepthM = gap.coerceAtLeast(0.0) / 1000.0
        val volumeEq = (watchArea * 1_000_000.0 * surplusDepthM).roundToLong()

        val metrics = StressMetrics(
            radiusKm = radiusKm,
            watchAreaKm2 = watchArea,
            loadRatioPct = ratio,
            surplusGapMm = gap,
            thresholdMarginMm = margin,
            excessVolumeEquivalentM3 = volumeEq,
            highRiskAreaKm2ForRadius = maskAreaKm2,
            highRiskAreaM2ForRadius = maskAreaM2,
            isRadiusMaskExact = maskExact
        )
        return telemetry to metrics
    }

    private fun emptyMetrics(radiusKm: Double): StressMetrics {
        val maskExact = kotlin.math.abs(radiusKm - TerraGuardPalette.REFERENCE_MASK_RADIUS_KM) < 0.001
        val maskAreaKm2 = if (maskExact) TerraGuardPalette.REFERENCE_HIGH_RISK_AREA_KM2 else null
        return StressMetrics(
            radiusKm = radiusKm,
            watchAreaKm2 = TerrainAreaCalculator.watchAreaKm2(radiusKm),
            loadRatioPct = null,
            surplusGapMm = null,
            thresholdMarginMm = null,
            excessVolumeEquivalentM3 = null,
            highRiskAreaKm2ForRadius = maskAreaKm2,
            highRiskAreaM2ForRadius = maskAreaKm2?.let(TerrainAreaCalculator::areaKm2ToM2),
            isRadiusMaskExact = maskExact
        )
    }
}

object ConsolidatedReportRenderer {
    fun render(canvas: Canvas, payload: ReportRenderPayload) {
        val margin = 36f
        val maxWidth = (payload.pageWidth - margin * 2f).roundToLong().toInt().coerceAtLeast(120)
        val bottomLimit = payload.pageHeight - 48f

        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 26f
            isFakeBoldText = true
            color = TerraGuardPalette.TEXT_PRIMARY
        }
        val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 18f
            color = TerraGuardPalette.TEXT_SECONDARY
        }
        val warnPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 18f
            isFakeBoldText = true
            color = TerraGuardPalette.THRESHOLD
        }

        var y = 48f
        fun drawBlock(text: String, paint: TextPaint, maxLines: Int = 3) {
            if (y >= bottomLimit) return
            val layout = StaticLayout.Builder
                .obtain(text, 0, text.length, paint, maxWidth)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setMaxLines(maxLines)
                .setIncludePad(false)
                .build()

            val availHeight = (bottomLimit - y).coerceAtLeast(0f)
            val drawHeight = layout.height.toFloat().coerceAtMost(availHeight)
            canvas.save()
            canvas.translate(margin, y)
            canvas.clipRect(0f, 0f, maxWidth.toFloat(), drawHeight)
            layout.draw(canvas)
            canvas.restore()
            y += drawHeight + 14f
        }

        drawBlock("TerraGuard — ${payload.zoneLabel} (${payload.radiusKm} km)", titlePaint, maxLines = 2)
        drawBlock("${payload.telemetry.provenanceLabel} | Status: ${payload.telemetry.status}", bodyPaint, maxLines = 2)

        if (payload.isSimulatedFromStale) {
            drawBlock("SIMULATION ONLY (STALE CACHE) — NOT FOR OPERATIONAL USE", warnPaint, maxLines = 2)
        }

        val ratioText = payload.metrics.loadRatioPct?.let { String.format("%.1f%%", it) } ?: "N/A"
        val gapText = payload.metrics.surplusGapMm?.let { String.format("%+.0f mm", it) } ?: "N/A"
        val gapNote = when {
            payload.metrics.surplusGapMm == null -> "Unavailable"
            payload.metrics.surplusGapMm <= 0.0 -> "No runoff surplus above soil moisture"
            else -> "Surplus above soil moisture"
        }
        val volText = payload.metrics.excessVolumeEquivalentM3?.let {
            String.format("%.2fM m³ (%.2f km²)", it / 1_000_000.0, payload.metrics.watchAreaKm2)
        } ?: "N/A"

        drawBlock("Threshold: ${payload.thresholdMm} mm | Load Ratio: $ratioText | Gap: $gapText ($gapNote)", bodyPaint, maxLines = 2)
        drawBlock("Area-Eq Volume: $volText", bodyPaint, maxLines = 2)

        val maskText = if (payload.metrics.isRadiusMaskExact && payload.metrics.highRiskAreaKm2ForRadius != null) {
            "High Risk (<20m): ${TerraGuardPalette.REFERENCE_HIGH_RISK_SHARE_PCT}% (${payload.metrics.highRiskAreaKm2ForRadius} km² / ${payload.metrics.highRiskAreaM2ForRadius} m²)"
        } else {
            "High Risk (<20m): N/A (radius mask pending; 5.0 km ref = ${TerraGuardPalette.REFERENCE_HIGH_RISK_AREA_KM2} km²)"
        }
        drawBlock(maskText, bodyPaint, maxLines = 2)
        drawBlock(TerraGuardPalette.DMC_EMERGENCY_NOTE, bodyPaint, maxLines = 3)
    }
}
