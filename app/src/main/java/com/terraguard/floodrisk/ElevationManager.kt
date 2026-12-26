package com.terraguard.floodrisk

import android.content.Context
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.*

data class ElevationGrid(
    val centerLat: Double,
    val centerLon: Double,
    val minLat: Double,
    val maxLat: Double,
    val minLon: Double,
    val maxLon: Double,
    val radiusMeters: Double,
    val size: Int,
    val elevations: FloatArray,
    val minElevation: Float,
    val maxElevation: Float,
    val centerElevation: Float,
    val highestLat: Double,
    val highestLon: Double,
    val highestDistanceMeters: Int,
    val highestBearingDegrees: Int,
    val hasData: Boolean
)

/**
 * Downloads AWS Terrarium Elevation PNG tiles at Zoom 14 (~9.5m/px),
 * validates & atomically caches them locally for offline use, and stitches
 * them into a continuous FloatArray DEM grid covering the 2.5 km circle.
 */
class ElevationManager(private val context: Context) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    val tileCacheDir: File = File(context.cacheDir, "terrarium_tiles").apply { mkdirs() }
    private val zoom = 14

    suspend fun loadElevationGrid(
        centerLat: Double,
        centerLon: Double,
        radiusMeters: Double = 2500.0,
        gridSize: Int = 200
    ): ElevationGrid {
        val latDelta = radiusMeters / 111320.0
        val lonDelta = radiusMeters / (111320.0 * cos(Math.toRadians(centerLat)).coerceAtLeast(0.01))

        val minLat = centerLat - latDelta
        val maxLat = centerLat + latDelta
        val minLon = centerLon - lonDelta
        val maxLon = centerLon + lonDelta

        // Phase 1: Download & decode all required Zoom-14 tiles on Dispatchers.IO
        val tileCache = withContext(Dispatchers.IO) {
            val map = HashMap<Pair<Int, Int>, IntArray?>()
            val xMin = lonToTileX(minLon, zoom)
            val xMax = lonToTileX(maxLon, zoom)
            val yMin = latToTileY(maxLat, zoom)
            val yMax = latToTileY(minLat, zoom)

            for (tx in minOf(xMin, xMax)..maxOf(xMin, xMax)) {
                for (ty in minOf(yMin, yMax)..maxOf(yMin, yMax)) {
                    map[tx to ty] = fetchTilePixels(zoom, tx, ty)
                }
            }
            map
        }

        // Phase 2: Build elevation matrix on Dispatchers.Default (fast CPU math)
        return withContext(Dispatchers.Default) {
            val elevations = FloatArray(gridSize * gridSize)
            var validSum = 0.0
            var validCount = 0

            val cx = (gridSize - 1) / 2.0
            val cy = (gridSize - 1) / 2.0
            val rSq = (gridSize / 2.0) * (gridSize / 2.0)

            var minElev = Float.MAX_VALUE
            var maxElev = -Float.MAX_VALUE
            var highestLat = centerLat
            var highestLon = centerLon

            for (y in 0 until gridSize) {
                val lat = maxLat - (y.toDouble() / (gridSize - 1)) * (maxLat - minLat)
                for (x in 0 until gridSize) {
                    val lon = minLon + (x.toDouble() / (gridSize - 1)) * (maxLon - minLon)
                    val elev = sampleElevation(lat, lon, tileCache)
                    val idx = y * gridSize + x
                    elevations[idx] = elev

                    if (!elev.isNaN()) {
                        validSum += elev
                        validCount++
                        val dx = x - cx
                        val dy = y - cy
                        if (dx * dx + dy * dy <= rSq) {
                            if (elev < minElev) minElev = elev
                            if (elev > maxElev) {
                                maxElev = elev
                                highestLat = lat
                                highestLon = lon
                            }
                        }
                    }
                }
            }

            val hasData = validCount > 0
            val avgElev = if (hasData) (validSum / validCount).toFloat() else 0f

            // Fill any missing pixels with neighborhood average instead of -32768m
            for (i in elevations.indices) {
                if (elevations[i].isNaN()) {
                    elevations[i] = avgElev
                }
            }

            if (minElev == Float.MAX_VALUE) minElev = avgElev
            if (maxElev == -Float.MAX_VALUE) maxElev = minElev + 5f

            val centerElev = elevations[(gridSize / 2) * gridSize + (gridSize / 2)]
            val highDist = haversineMeters(centerLat, centerLon, highestLat, highestLon).roundToInt()
            val bearing = bearingDegrees(centerLat, centerLon, highestLat, highestLon)

            ElevationGrid(
                centerLat = centerLat,
                centerLon = centerLon,
                minLat = minLat,
                maxLat = maxLat,
                minLon = minLon,
                maxLon = maxLon,
                radiusMeters = radiusMeters,
                size = gridSize,
                elevations = elevations,
                minElevation = minElev,
                maxElevation = maxElev,
                centerElevation = centerElev,
                highestLat = highestLat,
                highestLon = highestLon,
                highestDistanceMeters = highDist,
                highestBearingDegrees = bearing,
                hasData = hasData
            )
        }
    }

    private fun lonToTileX(lon: Double, z: Int): Int {
        val n = (1 shl z).toDouble()
        return floor((lon + 180.0) / 360.0 * n).toInt()
    }

    private fun latToTileY(lat: Double, z: Int): Int {
        val n = (1 shl z).toDouble()
        val latRad = Math.toRadians(lat)
        return floor((1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / PI) / 2.0 * n).toInt()
    }

    private fun sampleElevation(
        lat: Double,
        lon: Double,
        tileCache: HashMap<Pair<Int, Int>, IntArray?>
    ): Float {
        val n = (1 shl zoom).toDouble()
        val xTileF = (lon + 180.0) / 360.0 * n
        val latRad = Math.toRadians(lat)
        val yTileF = (1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / PI) / 2.0 * n

        val xTile = floor(xTileF).toInt()
        val yTile = floor(yTileF).toInt()
        val px = ((xTileF - xTile) * 256).toInt().coerceIn(0, 255)
        val py = ((yTileF - yTile) * 256).toInt().coerceIn(0, 255)

        val pixels = tileCache[xTile to yTile] ?: return Float.NaN
        val color = pixels[py * 256 + px]
        val r = (color shr 16) and 0xFF
        val g = (color shr 8) and 0xFF
        val b = color and 0xFF

        return (r * 256f + g + b / 256f) - 32768f
    }

    private fun fetchTilePixels(z: Int, x: Int, y: Int): IntArray? {
        val cacheFile = File(tileCacheDir, "${z}_${x}_${y}.png")
        if (cacheFile.exists() && cacheFile.length() > 0) {
            val cachedBytes = cacheFile.readBytes()
            decodeValidTile(cachedBytes)?.let { return it }
            // Corrupted cache file: remove and re-fetch
            cacheFile.delete()
        }

        val url = "https://s3.amazonaws.com/elevation-tiles-prod/terrarium/$z/$x/$y.png"
        val req = Request.Builder().url(url).build()
        return try {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val bytes = resp.body?.bytes() ?: return null
                val pixels = decodeValidTile(bytes) ?: return null

                // Atomic write: temp file then rename
                val tmp = File(tileCacheDir, "${z}_${x}_${y}.tmp")
                tmp.writeBytes(bytes)
                tmp.renameTo(cacheFile)
                pixels
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun decodeValidTile(bytes: ByteArray): IntArray? {
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        if (bmp.width != 256 || bmp.height != 256) {
            bmp.recycle()
            return null
        }
        val pixels = IntArray(256 * 256)
        bmp.getPixels(pixels, 0, 256, 0, 0, 256, 256)
        bmp.recycle()
        return pixels
    }

    private fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).pow(2) +
                cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
        return 2 * r * atan2(sqrt(a), sqrt(1 - a))
    }

    private fun bearingDegrees(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Int {
        val phi1 = Math.toRadians(lat1)
        val phi2 = Math.toRadians(lat2)
        val dLon = Math.toRadians(lon2 - lon1)
        val y = sin(dLon) * cos(phi2)
        val x = cos(phi1) * sin(phi2) - sin(phi1) * cos(phi2) * cos(dLon)
        val brng = Math.toDegrees(atan2(y, x))
        return ((brng + 360.0) % 360.0).roundToInt()
    }
}
