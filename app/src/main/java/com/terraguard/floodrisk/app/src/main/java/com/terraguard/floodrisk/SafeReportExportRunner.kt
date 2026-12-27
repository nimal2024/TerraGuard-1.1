package com.terraguard.floodrisk

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors

object SafeReportExportRunner {
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private fun postResult(onResult: (Result<Uri>) -> Unit, result: Result<Uri>) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            onResult(result)
        } else {
            mainHandler.post { onResult(result) }
        }
    }

    private fun prepareExportFile(context: Context, prefix: String, ext: String): File {
        val outDir = File(context.cacheDir, "exports").apply { mkdirs() }
        outDir.listFiles { f -> f.name.startsWith(prefix) && f.name.endsWith(ext) }
            ?.sortedByDescending { it.lastModified() }
            ?.drop(5)
            ?.forEach { it.delete() }

        val stamp = System.currentTimeMillis()
        return File(outDir, "${prefix}_${stamp}${ext}")
    }

    fun exportPdfAsync(
        context: Context,
        authority: String,
        payload: ReportRenderPayload,
        onResult: (Result<Uri>) -> Unit
    ) {
        val appContext = context.applicationContext
        ioExecutor.execute {
            val doc = PdfDocument()
            try {
                val pageInfo = PdfDocument.PageInfo.Builder(payload.pageWidth, payload.pageHeight, 1).create()
                val page = doc.startPage(pageInfo)
                ConsolidatedReportRenderer.render(page.canvas, payload)
                doc.finishPage(page)

                val outFile = prepareExportFile(appContext, "terraguard_report", ".pdf")
                FileOutputStream(outFile).use { doc.writeTo(it) }

                val uri = FileProvider.getUriForFile(appContext, authority, outFile)
                postResult(onResult, Result.success(uri))
            } catch (t: Throwable) {
                postResult(onResult, Result.failure(t))
            } finally {
                doc.close()
            }
        }
    }

    fun exportPngAsync(
        context: Context,
        authority: String,
        payload: ReportRenderPayload,
        onResult: (Result<Uri>) -> Unit
    ) {
        val appContext = context.applicationContext
        ioExecutor.execute {
            var bitmap: Bitmap? = null
            try {
                bitmap = Bitmap.createBitmap(payload.pageWidth, payload.pageHeight, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                canvas.drawColor(0xFFFFFFFF.toInt())
                ConsolidatedReportRenderer.render(canvas, payload)

                val outFile = prepareExportFile(appContext, "terraguard_report", ".png")
                FileOutputStream(outFile).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                }

                val uri = FileProvider.getUriForFile(appContext, authority, outFile)
                postResult(onResult, Result.success(uri))
            } catch (t: Throwable) {
                postResult(onResult, Result.failure(t))
            } finally {
                bitmap?.recycle()
            }
        }
    }
}
