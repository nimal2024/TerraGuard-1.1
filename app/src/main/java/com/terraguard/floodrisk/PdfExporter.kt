package com.terraguard.floodrisk

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.*
import android.graphics.pdf.PdfDocument
import android.widget.Toast
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.abs

/**
 * Generates an A4 PDF report (595 x 842 pt) on Dispatchers.IO with a crisp
 * circularly clipped map snapshot, cleans up stale PDFs (>24h), and shares
 * safely via FileProvider on Android 8-15+.
 */
object PdfExporter {

    suspend fun generateA4PdfFile(
        context: Context,
        mapSnapshot: Bitmap,
        lat: Double,
        lon: Double,
        elevationMeters: Int,
        rainfallMm: Int,
        riskPercent: Int,
        highCutoff: Float,
        cautionCutoff: Float
    ): File = withContext(Dispatchers.IO) {
        val reportsDir = File(context.cacheDir, "reports").apply { mkdirs() }
        // Clean up PDFs older than 24 hours
        val cutoffTime = System.currentTimeMillis() - 24L * 60L * 60L * 1000L
        reportsDir.listFiles()?.forEach { f ->
            if (f.isFile && f.lastModified() < cutoffTime) f.delete()
        }

        val pdf = PdfDocument()
        val pageInfo = PdfDocument.PageInfo.Builder(595, 842, 1).create()
        val page = pdf.startPage(pageInfo)
        val canvas = page.canvas

        val bgPaint = Paint().apply { color = Color.WHITE }
        canvas.drawRect(0f, 0f, 595f, 842f, bgPaint)

        // Header Bar
        val headerPaint = Paint().apply { color = Color.parseColor("#1E3A52") }
        canvas.drawRect(0f, 0f, 595f, 86f, headerPaint)

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 20f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        canvas.drawText("TERRAGUARD - DISASTER RISK MAP (2.5 km)", 32f, 40f, titlePaint)

        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#D0E0EE")
            textSize = 11f
        }
        val dateStr = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
        val ns = if (lat >= 0) "N" else "S"
        val ew = if (lon >= 0) "E" else "W"
        val coordsStr = String.format(Locale.US, "%.4f° %s, %.4f° %s", abs(lat), ns, abs(lon), ew)
        canvas.drawText("Generated: $dateStr   |   GPS: $coordsStr", 32f, 64f, subPaint)

        // Circularly clipped Map Snapshot on clean white background
        val mapSize = 370
        val left = (595 - mapSize) / 2f
        val top = 118f
        val cx = left + mapSize / 2f
        val cy = top + mapSize / 2f
        val radius = mapSize / 2f - 2f

        val scaled = Bitmap.createScaledBitmap(mapSnapshot, mapSize, mapSize, true)
        canvas.save()
        val clipPath = Path().apply { addCircle(cx, cy, radius, Path.Direction.CW) }
        canvas.clipPath(clipPath)
        canvas.drawBitmap(scaled, left, top, null)
        canvas.restore()
        scaled.recycle()

        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#1E3A52")
            style = Paint.Style.STROKE
            strokeWidth = 3f
        }
        canvas.drawCircle(cx, cy, radius, ringPaint)

        // Summary Info Box
        val infoTop = 520f
        val boxPaint = Paint().apply {
            color = Color.parseColor("#F4F6F9")
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(32f, infoTop, 563f, infoTop + 175f, 12f, 12f, boxPaint)

        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#1A2634")
            textSize = 13f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#334455")
            textSize = 12f
        }

        canvas.drawText("Location Elevation: ${elevationMeters} m", 52f, infoTop + 34f, labelPaint)
        canvas.drawText("Daily Rainfall Input: $rainfallMm mm", 52f, infoTop + 62f, labelPaint)
        canvas.drawText("Estimated Lowland Flood Risk: $riskPercent%", 52f, infoTop + 90f, labelPaint)

        val swatch = Paint()
        swatch.color = Color.parseColor("#D9383A")
        canvas.drawRect(52f, infoTop + 120f, 66f, infoTop + 134f, swatch)
        canvas.drawText(String.format(Locale.US, "High Risk (<= %.0fm)", highCutoff), 74f, infoTop + 132f, valuePaint)

        swatch.color = Color.parseColor("#E89225")
        canvas.drawRect(220f, infoTop + 120f, 234f, infoTop + 134f, swatch)
        canvas.drawText(String.format(Locale.US, "Caution (%.0f-%.0fm)", highCutoff, cautionCutoff), 242f, infoTop + 132f, valuePaint)

        swatch.color = Color.parseColor("#2E9E5B")
        canvas.drawRect(405f, infoTop + 120f, 419f, infoTop + 134f, swatch)
        canvas.drawText(String.format(Locale.US, "Safe (> %.0fm)", cautionCutoff), 427f, infoTop + 132f, valuePaint)

        // Disclaimer Footer
        val footPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#667788")
            textSize = 10f
        }
        canvas.drawText(
            "Disclaimer: Terrain and contours are derived from open DEM data (SRTM/Terrarium). Flood risk is an estimate only.",
            32f, 765f, footPaint
        )
        canvas.drawText(
            "Always follow official DMC / Meteorology Department advisories during severe weather.",
            32f, 783f, footPaint
        )

        pdf.finishPage(page)

        val file = File(reportsDir, "TerraGuard_RiskMap_${System.currentTimeMillis()}.pdf")
        FileOutputStream(file).use { pdf.writeTo(it) }
        pdf.close()
        file
    }

    fun sharePdfFile(context: Context, file: File, rainfallMm: Int, riskPercent: Int) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, "TerraGuard Flood Risk Map (2.5 km) - Rainfall: $rainfallMm mm | Risk: $riskPercent%")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            context.startActivity(Intent.createChooser(shareIntent, "Share A4 PDF via WhatsApp or Save"))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, "No app found to share PDF.", Toast.LENGTH_SHORT).show()
        }
    }

    suspend fun generateA4PdfFileWith3d(
        context: Context,
        mapSnapshot: Bitmap,
        terrain3dSnapshot: Bitmap?,
        lat: Double,
        lon: Double,
        elevationMeters: Int,
        rainfallMm: Int,
        riskPercent: Int,
        highCutoff: Float,
        cautionCutoff: Float
    ): File {
        val file = generateA4PdfFile(
            context = context,
            mapSnapshot = mapSnapshot,
            lat = lat,
            lon = lon,
            elevationMeters = elevationMeters,
            rainfallMm = rainfallMm,
            riskPercent = riskPercent,
            highCutoff = highCutoff,
            cautionCutoff = cautionCutoff
        )
        if (terrain3dSnapshot != null && !terrain3dSnapshot.isRecycled) {
            val reportsDir = File(context.cacheDir, "reports").apply { mkdirs() }
            val snapFile = File(reportsDir, file.nameWithoutExtension + "_3d.png")
            snapFile.outputStream().use { out ->
                terrain3dSnapshot.compress(Bitmap.CompressFormat.PNG, 90, out)
            }
        }
        return file
    }
}
