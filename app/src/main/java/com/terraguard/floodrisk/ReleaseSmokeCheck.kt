package com.terraguard.floodrisk

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log

object ReleaseSmokeCheck {
    private const val TAG = "TerraGuardSmoke"

    fun logStateSummary(state: TerraGuardUiState) {
        Log.i(
            TAG,
            "zone=${state.zoneLabel} r=${state.radiusKm}km threshold=${state.thresholdMm}mm " +
                "status=${state.telemetry.status} usable=${state.telemetry.isUsableForStress} " +
                "sim=${state.telemetry.isSimulatedFromStale} maskExact=${state.metrics.isRadiusMaskExact} " +
                "prov='${state.telemetry.provenanceLabel}'"
        )
    }

    fun buildShareIntent(uri: Uri, mimeType: String): Intent =
        Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

    fun canResolveShare(context: Context, uri: Uri, mimeType: String): Boolean {
        val intent = buildShareIntent(uri, mimeType)
        return intent.resolveActivity(context.packageManager) != null
    }
}
