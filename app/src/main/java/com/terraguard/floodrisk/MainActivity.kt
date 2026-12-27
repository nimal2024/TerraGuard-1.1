package com.terraguard.floodrisk

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.terraguard.floodrisk.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.MapTileProviderBasic
import org.osmdroid.tileprovider.cachemanager.CacheManager
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.util.MapTileIndex
import org.osmdroid.views.overlay.GroundOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.TilesOverlay
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var elevationManager: ElevationManager

    private var currentLat = 6.9271
    private var currentLon = 79.8612
    private var currentGrid: ElevationGrid? = null
    private var lastRender: RiskRenderResult? = null

    private var overlayJob: Job? = null
    private var rainfallJob: Job? = null
    private var riskGroundOverlay: GroundOverlay? = null
    private var roadsOverlay: TilesOverlay? = null
    private var labelsOverlay: TilesOverlay? = null
    private var showRiskLayer = true
    private var safePointMarker: Marker? = null
    private var safeRouteLine: Polyline? = null
    private var showSafeRoute = false

    private var liveRainfallMm: Int? = null
    private var isManualSimulation = false
    private var hasAutoFittedCamera = false

    // Watch Rings (1, 3, 5, 10 km) + 16-Bearing Radial Transects + 110 mm Stress Threshold
    private var selectedRadiusMeters = 5000.0
    private val ringRadiiMeters = listOf(1000.0, 3000.0, 5000.0, 10000.0)
    private val rangeRings = mutableListOf<Polygon>()
    private val radialLines = mutableListOf<Polyline>()
    private val stressThresholdMm = 110

    private val weatherHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { perms ->
        val granted = perms[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            perms[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (granted) fetchGpsLocation(forceFresh = true) else loadMapAndTerrain(fitCamera = true)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val osmdroidConfig = Configuration.getInstance()
        osmdroidConfig.userAgentValue = packageName
        osmdroidConfig.osmdroidBasePath = filesDir
        osmdroidConfig.osmdroidTileCache = File(cacheDir, "osmdroid").apply { mkdirs() }

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        elevationManager = ElevationManager(this)
        setupMapView()
        setupRadiusButtons()
        setupControls()
        setupBottomNavigation()
        checkLocationPermission(forceFresh = false)
        setupAutoUpdater()
    }

    private fun setupRadiusButtons() {
        val buttons = listOf(
            1000.0 to binding.btnRadius1km,
            3000.0 to binding.btnRadius3km,
            5000.0 to binding.btnRadius5km,
            10000.0 to binding.btnRadius10km
        )

        fun refreshStyles() {
            buttons.forEach { (radius, btn) ->
                val selected = abs(radius - selectedRadiusMeters) < 1.0
                val kmLabel = String.format(Locale.US, "%.1f km", radius / 1000.0)
                btn.text = if (selected) "✓ $kmLabel" else kmLabel
                btn.alpha = if (selected) 1.0f else 0.78f
            }
        }

        buttons.forEach { (radius, btn) ->
            btn.setOnClickListener {
                selectedRadiusMeters = radius
                refreshStyles()
                drawWatchRingsAndRadials(currentLat, currentLon)
                fitCameraToSelectedRadius(currentLat, currentLon, selectedRadiusMeters)
                updateStressMetrics(binding.sbRainfall.progress, currentGrid)
            }
        }
        refreshStyles()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupMapView() {
        val esriSatellite = object : OnlineTileSourceBase(
            "EsriWorldImagery",
            1, 18, 256, ".jpg",
            arrayOf("https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/")
        ) {
            override fun getTileURLString(pMapTileIndex: Long): String {
                val z = MapTileIndex.getZoom(pMapTileIndex)
                val x = MapTileIndex.getX(pMapTileIndex)
                val y = MapTileIndex.getY(pMapTileIndex)
                return "$baseUrl$z/$y/$x"
            }
        }
        binding.mapView.setTileSource(esriSatellite)
        binding.mapView.setMultiTouchControls(true)

        val esriRoads = object : OnlineTileSourceBase(
            "EsriWorldRoads",
            1, 18, 256, ".png",
            arrayOf("https://server.arcgisonline.com/ArcGIS/rest/services/Reference/World_Transportation/MapServer/tile/")
        ) {
            override fun getTileURLString(pMapTileIndex: Long): String {
                val z = MapTileIndex.getZoom(pMapTileIndex)
                val x = MapTileIndex.getX(pMapTileIndex)
                val y = MapTileIndex.getY(pMapTileIndex)
                return "$baseUrl$z/$y/$x"
            }
        }
        val roadsProvider = MapTileProviderBasic(applicationContext, esriRoads)
        roadsOverlay = TilesOverlay(roadsProvider, applicationContext).apply {
            loadingBackgroundColor = Color.TRANSPARENT
            loadingLineColor = Color.TRANSPARENT
        }
        binding.mapView.overlays.add(roadsOverlay)

        val esriLabels = object : OnlineTileSourceBase(
            "EsriWorldLabels",
            1, 18, 256, ".png",
            arrayOf("https://server.arcgisonline.com/ArcGIS/rest/services/Reference/World_Boundaries_and_Places/MapServer/tile/")
        ) {
            override fun getTileURLString(pMapTileIndex: Long): String {
                val z = MapTileIndex.getZoom(pMapTileIndex)
                val x = MapTileIndex.getX(pMapTileIndex)
                val y = MapTileIndex.getY(pMapTileIndex)
                return "$baseUrl$z/$y/$x"
            }
        }
        val labelsProvider = MapTileProviderBasic(applicationContext, esriLabels)
        labelsOverlay = TilesOverlay(labelsProvider, applicationContext).apply {
            loadingBackgroundColor = Color.TRANSPARENT
            loadingLineColor = Color.TRANSPARENT
        }
        binding.mapView.overlays.add(labelsOverlay)

        binding.mapView.controller.setZoom(12.0)
        binding.mapView.controller.setCenter(GeoPoint(currentLat, currentLon))
    }

    private fun fitCameraToSelectedRadius(lat: Double, lon: Double, radiusMeters: Double) {
        val latDelta = radiusMeters / 111_320.0
        val lonDelta = radiusMeters / (111_320.0 * cos(Math.toRadians(lat)).coerceAtLeast(0.2))
        val bbox = BoundingBox(lat + latDelta, lon + lonDelta, lat - latDelta, lon - lonDelta)
        binding.mapView.post {
            if (!isFinishing && !isDestroyed) {
                binding.mapView.zoomToBoundingBox(bbox, false, 24)
                binding.mapView.controller.setCenter(GeoPoint(lat, lon))
            }
        }
    }

    private fun drawWatchRingsAndRadials(lat: Double, lon: Double) {
        rangeRings.forEach { binding.mapView.overlays.remove(it) }
        radialLines.forEach { binding.mapView.overlays.remove(it) }
        rangeRings.clear()
        radialLines.clear()

        val center = GeoPoint(lat, lon)
        val colors = listOf(
            Color.parseColor("#E53935"),
            Color.parseColor("#FB8C00"),
            Color.parseColor("#1E88E5"),
            Color.parseColor("#43A047")
        )

        ringRadiiMeters.forEachIndexed { idx, radius ->
            val isSelected = abs(radius - selectedRadiusMeters) < 1.0
            val circle = Polygon(binding.mapView).apply {
                points = Polygon.pointsAsCircle(center, radius)
                fillPaint.color = if (isSelected) Color.parseColor("#181E88E5") else Color.TRANSPARENT
                outlinePaint.color = colors[idx]
                outlinePaint.strokeWidth = if (isSelected) 6f else 3f
            }
            rangeRings.add(circle)
            binding.mapView.overlays.add(circle)
        }

        // Exact 16-bearing radial transects (every 22.5 degrees)
        for (i in 0 until 16) {
            val bearing = i * 22.5
            val endPoint = destinationPoint(lat, lon, selectedRadiusMeters, bearing)
            val line = Polyline().apply {
                setPoints(listOf(center, endPoint))
                outlinePaint.color = Color.parseColor("#80FFFFFF")
                outlinePaint.strokeWidth = 2f
            }
            radialLines.add(line)
            binding.mapView.overlays.add(line)
        }

        binding.mapView.invalidate()
    }

    private fun destinationPoint(lat: Double, lon: Double, distMeters: Double, bearingDeg: Double): GeoPoint {
        val r = 6378137.0
        val brng = Math.toRadians(bearingDeg)
        val lat1 = Math.toRadians(lat)
        val lon1 = Math.toRadians(lon)
        val lat2 = asin(
            sin(lat1) * cos(distMeters / r) +
                cos(lat1) * sin(distMeters / r) * cos(brng)
        )
        val lon2 = lon1 + atan2(
            sin(brng) * sin(distMeters / r) * cos(lat1),
            cos(distMeters / r) - sin(lat1) * sin(lat2)
        )
        return GeoPoint(Math.toDegrees(lat2), Math.toDegrees(lon2))
    }

    private fun setupControls() {
        binding.tvToggleRiskLayer.setOnClickListener {
            showRiskLayer = !showRiskLayer
            riskGroundOverlay?.let { it.isEnabled = showRiskLayer }
            binding.tvToggleRiskLayer.text = if (showRiskLayer) "🛰️ Satellite Only" else "🌊 Show Risk"
            binding.mapView.invalidate()
        }

        binding.btnView3dTerrain.setOnClickListener {
            showTerrain3dDialog()
        }

        binding.cardLocation.setOnClickListener {
            Toast.makeText(this, "Refreshing GPS location...", Toast.LENGTH_SHORT).show()
            checkLocationPermission(forceFresh = true)
        }

        binding.tvLiveRainBtn.setOnClickListener {
            isManualSimulation = false
            fetchLiveRainfall(showToast = true, forceApplySlider = true)
        }

        binding.sbRainfall.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) isManualSimulation = true
                updateRainfallLabel(progress)
                updateOverlayOnly(progress)
                updateStressMetrics(progress, currentGrid)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        binding.btnSafePoint.setOnClickListener {
            val grid = currentGrid
            if (grid == null || !grid.hasData) {
                Toast.makeText(this, "Terrain data not loaded yet.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            showSafeRoute = !showSafeRoute
            updateSafeRouteOverlay(grid)
            if (showSafeRoute) {
                val dir = bearingToCompass(grid.highestBearingDegrees)
                Toast.makeText(
                    this,
                    String.format(
                        Locale.US,
                        "Highest ground: %dm (%dm %s)",
                        grid.maxElevation.roundToInt(),
                        grid.highestDistanceMeters,
                        dir
                    ),
                    Toast.LENGTH_LONG
                ).show()
            }
        }

        binding.btnOfflineCache.setOnClickListener {
            cacheCurrentAreaOffline()
        }

        binding.btnExportShare.setOnClickListener {
            val grid = currentGrid
            val render = lastRender
            if (grid == null || render == null || !grid.hasData) {
                Toast.makeText(this, "Map still loading, please wait...", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            exportPdfWithPixelCopy(grid, render)
        }

        binding.btnRefreshGpsSettings.setOnClickListener {
            binding.bottomNav.selectedItemId = R.id.nav_map
            checkLocationPermission(forceFresh = true)
        }

        binding.btnClearCache.setOnClickListener {
            lifecycleScope.launch(Dispatchers.IO) {
                elevationManager.tileCacheDir.listFiles()?.forEach { it.deleteRecursively() }
                File(cacheDir, "osmdroid").listFiles()?.forEach { it.deleteRecursively() }
                File(cacheDir, "reports").listFiles()?.forEach { it.deleteRecursively() }
                withContext(Dispatchers.Main) {
                    if (!isFinishing && !isDestroyed) {
                        updateCacheStats()
                        Toast.makeText(this@MainActivity, "Offline cache cleared.", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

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

    private fun setupBottomNavigation() {
        binding.bottomNav.setOnItemSelectedListener { item ->
            binding.tabMap.visibility = if (item.itemId == R.id.nav_map) View.VISIBLE else View.GONE
            binding.tabData.visibility = if (item.itemId == R.id.nav_data) View.VISIBLE else View.GONE
            binding.tabAlerts.visibility = if (item.itemId == R.id.nav_alerts) View.VISIBLE else View.GONE
            binding.tabSettings.visibility = if (item.itemId == R.id.nav_settings) View.VISIBLE else View.GONE

            if (item.itemId == R.id.nav_settings) updateCacheStats()
            true
        }
    }

    private fun checkLocationPermission(forceFresh: Boolean) {
        val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
        val coarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (fine == PackageManager.PERMISSION_GRANTED || coarse == PackageManager.PERMISSION_GRANTED) {
            fetchGpsLocation(forceFresh)
        } else {
            locationPermissionLauncher.launch(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            )
        }
    }

    @SuppressLint("MissingPermission")
    private fun fetchGpsLocation(forceFresh: Boolean) {
        val fused = LocationServices.getFusedLocationProviderClient(this)
        if (forceFresh) {
            requestCurrentLocation(fused)
            return
        }
        fused.lastLocation.addOnSuccessListener { loc ->
            if (loc != null) {
                applyLocation(loc.latitude, loc.longitude, loc.accuracy)
            } else {
                requestCurrentLocation(fused)
            }
        }.addOnFailureListener {
            requestCurrentLocation(fused)
        }
    }

    @SuppressLint("MissingPermission")
    private fun requestCurrentLocation(fused: FusedLocationProviderClient) {
        binding.tvGpsStatus.text = "5.0 km Watch  •  ● Acquiring Live GPS..."
        val cts = CancellationTokenSource()
        fused.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, cts.token)
            .addOnSuccessListener { loc ->
                if (loc != null) {
                    applyLocation(loc.latitude, loc.longitude, loc.accuracy)
                } else {
                    binding.tvGpsStatus.text = "5.0 km Watch  •  ● Default View (Tap Card for GPS)"
                    loadMapAndTerrain(fitCamera = true)
                }
            }
            .addOnFailureListener {
                binding.tvGpsStatus.text = "5.0 km Watch  •  ● Default View (Tap Card for GPS)"
                loadMapAndTerrain(fitCamera = true)
            }
    }

    private fun applyLocation(lat: Double, lon: Double, accuracy: Float) {
        currentLat = lat
        currentLon = lon
        binding.tvGpsAccuracy.text = String.format(Locale.US, "GPS Accuracy: %dm", accuracy.roundToInt())
        loadMapAndTerrain(fitCamera = true)
    }

    private fun setButtonsEnabled(enabled: Boolean) {
        binding.btnSafePoint.isEnabled = enabled
        binding.btnOfflineCache.isEnabled = enabled
        binding.btnExportShare.isEnabled = enabled
    }

    private fun loadMapAndTerrain(fitCamera: Boolean) {
        binding.tvLocationCoords.text = "Current Location: ${formatCoords(currentLat, currentLon)}"
        binding.pbLoading.visibility = View.VISIBLE
        setButtonsEnabled(false)

        lifecycleScope.launch {
            try {
                val grid = elevationManager.loadElevationGrid(currentLat, currentLon, 2500.0, 200)
                currentGrid = grid

                drawWatchRingsAndRadials(currentLat, currentLon)
                if (fitCamera || !hasAutoFittedCamera) {
                    fitCameraToSelectedRadius(currentLat, currentLon, selectedRadiusMeters)
                    hasAutoFittedCamera = true
                }
                updateStressMetrics(binding.sbRainfall.progress, grid)

                if (!grid.hasData) {
                    binding.tvElevation.text = "Elevation: Unavailable"
                    binding.tvRiskWarning.text = "⚠ No internet & no offline terrain data for this area"
                } else {
                    binding.tvElevation.text = String.format(Locale.US, "Elevation: %dm", grid.centerElevation.roundToInt())
                    updateRainfallLabel(binding.sbRainfall.progress)
                    updateOverlayOnly(binding.sbRainfall.progress)
                    updateDataTab(grid)
                    if (showSafeRoute) updateSafeRouteOverlay(grid)
                    fetchLiveRainfall(showToast = false, forceApplySlider = liveRainfallMm == null && !isManualSimulation)
                }
            } finally {
                binding.pbLoading.visibility = View.GONE
                setButtonsEnabled(true)
            }
        }
    }

    private fun fetchLiveRainfall(showToast: Boolean, forceApplySlider: Boolean) {
        if (showToast) {
            Toast.makeText(this, "Fetching live 24h rainfall...", Toast.LENGTH_SHORT).show()
        }
        val lat = currentLat
        val lon = currentLon
        rainfallJob?.cancel()
        rainfallJob = lifecycleScope.launch(Dispatchers.IO) {
            try {
                val url = String.format(
                    Locale.US,
                    "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f&hourly=precipitation&past_hours=24&forecast_hours=0",
                    lat, lon
                )
                val req = Request.Builder().url(url).header("User-Agent", "TerraGuard-Android").build()
                weatherHttpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw Exception("HTTP ${resp.code}")
                    val body = resp.body?.string() ?: throw Exception("Empty response")
                    val json = JSONObject(body)
                    val hourly = json.getJSONObject("hourly")
                    val arr = hourly.getJSONArray("precipitation")
                    var sum = 0.0
                    for (i in 0 until arr.length()) {
                        if (!arr.isNull(i)) sum += arr.optDouble(i, 0.0)
                    }
                    val liveMm = sum.roundToInt().coerceIn(0, 300)
                    withContext(Dispatchers.Main) {
                        if (isFinishing || isDestroyed) return@withContext
                        liveRainfallMm = liveMm
                        val activeMm = if (forceApplySlider || !isManualSimulation) {
                            val clamped = liveMm.coerceAtMost(binding.sbRainfall.max)
                            binding.sbRainfall.progress = clamped
                            clamped
                        } else {
                            binding.sbRainfall.progress
                        }
                        updateRainfallLabel(activeMm)
                        updateOverlayOnly(activeMm)
                        updateStressMetrics(activeMm, currentGrid)
                        if (showToast) {
                            Toast.makeText(
                                this@MainActivity,
                                "Live 24h rainfall: $liveMm mm (Open-Meteo)",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            } catch (_: Exception) {
                if (showToast) {
                    withContext(Dispatchers.Main) {
                        if (!isFinishing && !isDestroyed) {
                            Toast.makeText(
                                this@MainActivity,
                                "Offline: Adjust 0-150 mm slider manually.",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            }
        }
    }

    private fun updateRainfallLabel(mm: Int) {
        val label = when {
            mm < 40 -> "Light Rain"
            mm < 100 -> "Moderate Rain"
            mm < 180 -> "Heavy Rain"
            else -> "Extreme Rain"
        }
        val base = liveRainfallMm
        binding.tvRainfallValue.text = when {
            base == null -> String.format(Locale.US, "%d mm (%s)", mm, label)
            !isManualSimulation -> String.format(Locale.US, "● Live: %d mm (%s)", base, label)
            else -> {
                val diff = mm - base
                val sign = if (diff > 0) "+" else ""
                String.format(Locale.US, "Sim: %d mm (%s%d vs %d)", mm, sign, diff, base)
            }
        }
    }

    private fun updateStressMetrics(rainfallMm: Int, grid: ElevationGrid?) {
        val radiusKm = selectedRadiusMeters / 1000.0
        val areaSqKm = Math.PI * radiusKm * radiusKm
        val soilMoistureMm = 44
        val surplusGapMm = rainfallMm - soilMoistureMm
        val stressLoadRatio = (rainfallMm.toDouble() / stressThresholdMm.toDouble()) * 100.0
        val rainfallVolumeM3 = (rainfallMm.coerceAtLeast(0) / 1000.0) * (areaSqKm * 1_000_000.0)
        val lowlandExposurePct = if (grid != null && grid.hasData) lastRender?.riskPercent ?: 0 else 0

        binding.tvStressLoad.text = String.format(Locale.US, "%.1f%%", stressLoadRatio)
        binding.tvMoistureGap.text = String.format(Locale.US, "%+d mm", surplusGapMm)
        binding.tvExcessVolume.text = String.format(Locale.US, "%.2fM m³", rainfallVolumeM3 / 1_000_000.0)
        binding.tvTerrainImpact.text = String.format(Locale.US, "%d%%", lowlandExposurePct)

        binding.tvGpsStatus.text = String.format(
            Locale.US,
            "%.1f km (%.2f km²) • Load %.1f%% • Gap %+d mm • %d%%",
            radiusKm,
            areaSqKm,
            stressLoadRatio,
            surplusGapMm,
            lowlandExposurePct
        )
    }

    private fun updateOverlayOnly(rainfallMm: Int) {
        val grid = currentGrid ?: return
        if (!grid.hasData) return

        overlayJob?.cancel()
        overlayJob = lifecycleScope.launch {
            val result = withContext(Dispatchers.Default) {
                RiskOverlayGenerator.generateOverlay(grid, rainfallMm)
            }
            lastRender = result

            val overlay = riskGroundOverlay ?: GroundOverlay().also {
                riskGroundOverlay = it
                binding.mapView.overlays.add(0, it)
            }
            overlay.isEnabled = showRiskLayer
            overlay.setPosition(GeoPoint(grid.maxLat, grid.minLon), GeoPoint(grid.minLat, grid.maxLon))
            overlay.image = result.bitmap
            binding.mapView.invalidate()

            binding.tvRiskWarning.text = String.format(
                Locale.US,
                "⚠ Warning: Estimated Lowland Flood Risk %d%%",
                result.riskPercent
            )
            binding.tvLegendHigh.text = String.format(Locale.US, "■ High (<=%.0fm)", result.highCutoffMeters)
            binding.tvLegendCaution.text = String.format(
                Locale.US,
                "■ Caution (%.0f-%.0fm)",
                result.highCutoffMeters,
                result.cautionCutoffMeters
            )
            binding.tvLegendSafe.text = String.format(Locale.US, "■ Safe (>%.0fm)", result.cautionCutoffMeters)

            updateAlertsTab(rainfallMm, result)
            updateStressMetrics(rainfallMm, grid)
        }
    }

    private fun updateSafeRouteOverlay(grid: ElevationGrid) {
        safePointMarker?.let { binding.mapView.overlays.remove(it) }
        safeRouteLine?.let { binding.mapView.overlays.remove(it) }
        safePointMarker = null
        safeRouteLine = null

        if (showSafeRoute) {
            val start = GeoPoint(grid.centerLat, grid.centerLon)
            val end = GeoPoint(grid.highestLat, grid.highestLon)

            val line = Polyline().apply {
                setPoints(listOf(start, end))
                outlinePaint.color = Color.parseColor("#2E9E5B")
                outlinePaint.strokeWidth = 7f
            }
            val marker = Marker(binding.mapView).apply {
                position = end
                title = String.format(Locale.US, "Highest Ground (%dm)", grid.maxElevation.roundToInt())
                snippet = String.format(
                    Locale.US,
                    "%dm %s from you",
                    grid.highestDistanceMeters,
                    bearingToCompass(grid.highestBearingDegrees)
                )
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
            }
            safeRouteLine = line
            safePointMarker = marker
            binding.mapView.overlays.add(line)
            binding.mapView.overlays.add(marker)
        }
        binding.mapView.invalidate()
    }

    private fun cacheCurrentAreaOffline() {
        val grid = currentGrid
        if (grid == null || !grid.hasData) {
            Toast.makeText(this, "Wait for terrain data before caching offline.", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, "Caching satellite & terrain tiles for offline use...", Toast.LENGTH_SHORT).show()

        try {
            val bbox = BoundingBox(grid.maxLat, grid.maxLon, grid.minLat, grid.minLon)
            val cacheManager = CacheManager(binding.mapView)
            cacheManager.downloadAreaAsyncNoUI(
                this,
                bbox,
                13,
                15,
                object : CacheManager.CacheManagerCallback {
                    override fun onTaskComplete() {
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) {
                                Toast.makeText(this@MainActivity, "Offline map saved!", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    override fun updateProgress(progress: Int, currentZoomLevel: Int, zoomMin: Int, zoomMax: Int) {}
                    override fun downloadStarted() {}
                    override fun setPossibleTilesInArea(total: Int) {}
                    override fun onTaskFailed(errors: Int) {
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) {
                                Toast.makeText(this@MainActivity, "Offline tile cache had $errors issue(s).", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
            )
        } catch (_: Exception) {
            Toast.makeText(this, "Terrain cache kept; map tile cache skipped.", Toast.LENGTH_SHORT).show()
        }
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
                    val file = withContext(Dispatchers.IO) {
                        if (terrain3dSnapshot != null) {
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

    private fun updateDataTab(grid: ElevationGrid) {
        val dir = bearingToCompass(grid.highestBearingDegrees)
        binding.tvDataDetails.text = String.format(
            Locale.US,
            "Center GPS: %s\n" +
                "Center Elevation: %d m\n" +
                "Lowest Point (2.5 km grid): %.1f m\n" +
                "Highest Point (2.5 km grid): %.1f m\n" +
                "Elevation Range: %.1f m\n" +
                "Nearest Highland Peak: %d m away (%s, %d°)\n" +
                "Active Watch Ring: %.1f km\n" +
                "DEM Source: AWS Terrarium (Zoom 14, ~9.5m/px)",
            formatCoords(grid.centerLat, grid.centerLon),
            grid.centerElevation.roundToInt(),
            grid.minElevation,
            grid.maxElevation,
            grid.maxElevation - grid.minElevation,
            grid.highestDistanceMeters,
            dir,
            grid.highestBearingDegrees,
            selectedRadiusMeters / 1000.0
        )
    }

    private fun updateAlertsTab(rainfallMm: Int, render: RiskRenderResult) {
        val severity = when {
            rainfallMm < 40 -> "LOW (Light Rain)"
            rainfallMm < 100 -> "MODERATE (Watch Lowlands)"
            rainfallMm < 180 -> "HIGH (Heavy Rain Alert)"
            else -> "CRITICAL (Extreme Rain)"
        }
        binding.tvAlertsDetails.text = String.format(
            Locale.US,
            "Simulated Rainfall: %d mm / 24h\n" +
                "Alert Level: %s\n" +
                "Estimated Lowland Area at Risk: %d%%\n" +
                "High Risk Cutoff: <= %.0f m\n" +
                "Caution Zone: %.0f m - %.0f m\n" +
                "Safe Highlands: > %.0f m\n\n" +
                "Official Emergency Contacts (Sri Lanka):\n" +
                "• Disaster Management Centre (DMC): 117\n" +
                "• Police Emergency: 119\n" +
                "• Ambulance (Suwa Seriya): 1990",
            rainfallMm,
            severity,
            render.riskPercent,
            render.highCutoffMeters,
            render.highCutoffMeters,
            render.cautionCutoffMeters,
            render.cautionCutoffMeters
        )
    }

    private fun updateCacheStats() {
        val demSize = folderSizeBytes(elevationManager.tileCacheDir)
        val osmSize = folderSizeBytes(File(cacheDir, "osmdroid"))
        val pdfSize = folderSizeBytes(File(cacheDir, "reports"))
        val totalMb = (demSize + osmSize + pdfSize) / (1024.0 * 1024.0)
        binding.tvCacheInfo.text = String.format(
            Locale.US,
            "Offline Cache Used: %.2f MB\n• Terrain Tiles: %.2f MB\n• Satellite Tiles: %.2f MB\n• PDF Reports: %.2f MB",
            totalMb,
            demSize / (1024.0 * 1024.0),
            osmSize / (1024.0 * 1024.0),
            pdfSize / (1024.0 * 1024.0)
        )
    }

    private fun folderSizeBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    private fun formatCoords(lat: Double, lon: Double): String {
        val ns = if (lat >= 0) "N" else "S"
        val ew = if (lon >= 0) "E" else "W"
        return String.format(Locale.US, "%.4f° %s, %.4f° %s", abs(lat), ns, abs(lon), ew)
    }

    private fun bearingToCompass(deg: Int): String {
        val dirs = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
        return dirs[((deg + 22.5) / 45.0).toInt() % 8]
    }

    private fun setupAutoUpdater() {
        binding.tvAppVersion.text = String.format(
            Locale.US,
            "TerraGuard v%s (Build #%d) • Zero-API-Key Native Android App\nData: Esri World Imagery + AWS Terrarium DEM (Zoom 14)",
            BuildConfig.VERSION_NAME,
            BuildConfig.VERSION_CODE
        )
        binding.etGithubRepo.setText(AppUpdater.getSavedRepo(this))

        binding.btnCheckUpdates.setOnClickListener {
            val repoText = binding.etGithubRepo.text.toString()
            AppUpdater.saveRepo(this, repoText)
            if (AppUpdater.getSavedRepo(this).isEmpty()) {
                Toast.makeText(this, "Enter your GitHub repo as username/repo", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            checkUpdatesNow(silent = false)
        }

        if (AppUpdater.getSavedRepo(this).isNotEmpty()) {
            checkUpdatesNow(silent = true)
        }
    }

    private fun checkUpdatesNow(silent: Boolean) {
        lifecycleScope.launch {
            if (!silent) {
                Toast.makeText(this@MainActivity, "Checking GitHub Releases...", Toast.LENGTH_SHORT).show()
            }
            val update = AppUpdater.checkForUpdate(this@MainActivity)
            if (update != null) {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Update Available (${update.tagName})")
                    .setMessage("A newer version of TerraGuard is ready on GitHub Releases.\n\nDownload and install now?")
                    .setPositiveButton("Update Now") { _, _ ->
                        downloadAndInstallUpdate(update)
                    }
                    .setNegativeButton("Later", null)
                    .show()
            } else if (!silent) {
                Toast.makeText(
                    this@MainActivity,
                    "You are on the latest version (v${BuildConfig.VERSION_NAME}).",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun downloadAndInstallUpdate(update: UpdateInfo) {
        Toast.makeText(this, "Downloading ${update.tagName}...", Toast.LENGTH_LONG).show()
        lifecycleScope.launch {
            val apkFile = AppUpdater.downloadApk(this@MainActivity, update.apkUrl)
            if (apkFile != null) {
                AppUpdater.installApk(this@MainActivity, apkFile)
            } else {
                Toast.makeText(this@MainActivity, "Update download failed. Try again later.", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        binding.mapView.onResume()
    }

    override fun onPause() {
        super.onPause()
        binding.mapView.onPause()
    }

    override fun onDestroy() {
        overlayJob?.cancel()
        rainfallJob?.cancel()
        binding.mapView.onDetach()
        super.onDestroy()
    }
}
