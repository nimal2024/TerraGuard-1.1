package com.terraguard.floodrisk

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class TerraGuardUiState(
    val zoneLabel: String = "Minuwangoda",
    val radiusKm: Double = TerraGuardPalette.REFERENCE_MASK_RADIUS_KM,
    val thresholdMm: Int = TerraGuardPalette.DEFAULT_THRESHOLD_MM,
    val allowStaleForSimulation: Boolean = false,
    val telemetry: GuardedTelemetry = GuardedTelemetry(
        status = TelemetryStatus.OFFLINE,
        rainfallMm = null,
        soilMoistureMm = null,
        provenanceLabel = "DEM/OSM Missing | Weather N/A (Offline)",
        isUsableForStress = false,
        isSimulatedFromStale = false
    ),
    val metrics: StressMetrics = StressMetrics(
        radiusKm = TerraGuardPalette.REFERENCE_MASK_RADIUS_KM,
        watchAreaKm2 = TerrainAreaCalculator.watchAreaKm2(TerraGuardPalette.REFERENCE_MASK_RADIUS_KM),
        loadRatioPct = null,
        surplusGapMm = null,
        thresholdMarginMm = null,
        excessVolumeEquivalentM3 = null,
        highRiskAreaKm2ForRadius = TerraGuardPalette.REFERENCE_HIGH_RISK_AREA_KM2,
        highRiskAreaM2ForRadius = TerrainAreaCalculator.areaKm2ToM2(TerraGuardPalette.REFERENCE_HIGH_RISK_AREA_KM2),
        isRadiusMaskExact = true
    ),
    val isExporting: Boolean = false,
    val lastExportUri: Uri? = null,
    val lastExportError: String? = null
)

class TerraGuardController(private val repository: HydroRepository) {
    private val _uiState = MutableStateFlow(TerraGuardUiState())
    val uiState: StateFlow<TerraGuardUiState> = _uiState.asStateFlow()

    fun refresh(
        zoneLabel: String = _uiState.value.zoneLabel,
        radiusKm: Double = _uiState.value.radiusKm,
        thresholdMm: Int = _uiState.value.thresholdMm,
        allowStaleForSimulation: Boolean = _uiState.value.allowStaleForSimulation
    ) {
        val safeThreshold = thresholdMm.coerceIn(0, TerraGuardPalette.MAX_THRESHOLD_MM)
        val (telemetry, metrics) = repository.evaluateState(
            radiusKm = radiusKm,
            thresholdMm = safeThreshold,
            allowStaleForSimulation = allowStaleForSimulation
        )
        _uiState.value = _uiState.value.copy(
            zoneLabel = zoneLabel,
            radiusKm = radiusKm,
            thresholdMm = safeThreshold,
            allowStaleForSimulation = allowStaleForSimulation,
            telemetry = telemetry,
            metrics = metrics,
            lastExportError = null
        )
    }

    fun export(context: Context, asPdf: Boolean, onComplete: (Result<Uri>) -> Unit) {
        val state = _uiState.value
        val payload = ReportRenderPayload(
            zoneLabel = state.zoneLabel,
            radiusKm = state.radiusKm,
            thresholdMm = state.thresholdMm,
            telemetry = state.telemetry,
            metrics = state.metrics,
            isSimulatedFromStale = state.telemetry.isSimulatedFromStale
        )
        val authority = "${context.packageName}.fileprovider"

        _uiState.value = state.copy(isExporting = true, lastExportError = null)

        val callback: (Result<Uri>) -> Unit = { result ->
            _uiState.value = _uiState.value.copy(
                isExporting = false,
                lastExportUri = result.getOrNull(),
                lastExportError = result.exceptionOrNull()?.message
            )
            onComplete(result)
        }

        if (asPdf) {
            SafeReportExportRunner.exportPdfAsync(context, authority, payload, callback)
        } else {
            SafeReportExportRunner.exportPngAsync(context, authority, payload, callback)
        }
    }
}
