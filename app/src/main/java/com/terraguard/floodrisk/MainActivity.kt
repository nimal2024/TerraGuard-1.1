    private fun showTerrain3dDialog() {
        val grid = currentGrid
        val render = lastRender
        val view3d = Terrain3dBlockView(this).apply {
            zoneLabel = String.format(Locale.US, "%.1f km", selectedRadiusMeters / 1000.0)
            stressMm = binding.sbRainfall.progress
            riskPercent = render?.riskPercent ?: 0
            if (grid != null && grid.hasData) {
                minElev = grid.minElevation
                maxElev = grid.maxElevation
                val vals = grid.elevations
                if (vals != null && grid.cols > 1 && grid.rows > 1) {
                    setElevationMatrix(vals, grid.cols, grid.rows)
                }
            }
        }

        fun buildDialog(currentYaw: Float): AlertDialog {
            view3d.yawDeg = currentYaw
            return AlertDialog.Builder(this)
                .setTitle("3D Terrain Block (${view3d.zoneLabel} Zone)")
                .setView(view3d)
                .setPositiveButton("Export PDF") { _, _ ->
                    if (grid != null && render != null && grid.hasData) {
                        val snap3d = view3d.renderSnapshotBitmap()
                        exportPdfWithPixelCopy(grid, render, snap3d)
                    } else {
                        Toast.makeText(this, "Terrain data not ready yet.", Toast.LENGTH_SHORT).show()
                    }
                }
                .setNeutralButton("Rotate +35°") { dialog, _ ->
                    dialog.dismiss()
                    buildDialog((currentYaw + 35f) % 360f).show()
                }
                .setNegativeButton("Close", null)
                .show()
        }

        buildDialog(35f).show()
    }

    private fun exportPdfWithPixelCopy(
        grid: ElevationGrid,
        render: RiskRenderResult,
        terrain3dSnapshot: Bitmap? = null
    ) {
        val view = binding.mapContainer
        if (binding.tabMap.visibility != View.VISIBLE || view.width <= 0 || view.height <= 0) {
            terrain3dSnapshot?.let { if (!it.isRecycled) it.recycle() }
            Toast.makeText(this, "Switch to Map tab before exporting PDF.", Toast.LENGTH_SHORT).show()
            return
        }

        setButtonsEnabled(false)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        val location = IntArray(2)
        view.getLocationInWindow(location)
        val rect = Rect(location[0], location[1], location[0] + view.width, location[1] + view.height)

        val onBitmapReady: (Bitmap) -> Unit = { captured ->
            lifecycleScope.launch {
                try {
                    val file = if (terrain3dSnapshot != null) {
                        PdfExporter.generateA4PdfFileWith3d(
                            context = this@MainActivity,
                            mapSnapshot = captured,
                            terrain3dSnapshot = terrain3dSnapshot,
                            lat = currentLat,
                            lon = currentLon,
                            elevationMeters = grid.centerElevation.roundToInt(),
                            rainfallMm = binding.sbRainfall.progress,
                            riskPercent = render.riskPercent,
                            highCutoff = render.highCutoffMeters,
                            cautionCutoff = render.cautionCutoffMeters
                        )
                    } else {
                        PdfExporter.generateA4PdfFile(
                            context = this@MainActivity,
                            mapSnapshot = captured,
                            lat = currentLat,
                            lon = currentLon,
                            elevationMeters = grid.centerElevation.roundToInt(),
                            rainfallMm = binding.sbRainfall.progress,
                            riskPercent = render.riskPercent,
                            highCutoff = render.highCutoffMeters,
                            cautionCutoff = render.cautionCutoffMeters
                        )
                    }
                    PdfExporter.sharePdfFile(this@MainActivity, file, binding.sbRainfall.progress, render.riskPercent)
                } finally {
                    if (!captured.isRecycled) captured.recycle()
                    terrain3dSnapshot?.let { if (!it.isRecycled) it.recycle() }
                    setButtonsEnabled(true)
                }
            }
        }

        try {
            PixelCopy.request(
                window,
                rect,
                bitmap,
                { copyResult ->
                    if (copyResult == PixelCopy.SUCCESS) onBitmapReady(bitmap)
                    else {
                        val canvas = Canvas(bitmap)
                        view.draw(canvas)
                        onBitmapReady(bitmap)
                    }
                },
                Handler(Looper.getMainLooper())
            )
        } catch (_: Exception) {
            val canvas = Canvas(bitmap)
            view.draw(canvas)
            onBitmapReady(bitmap)
        }
    }
