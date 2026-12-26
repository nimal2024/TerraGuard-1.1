# TerraGuard v2.0 - Disaster Risk Map (Native Android App)

An offline-first, zero-API-key Native Android app (Kotlin) that visualizes a **2.5 km circular satellite map** around your live GPS location, stitches **AWS Terrarium DEM tiles (Zoom 14)**, renders **relative-elevation flood risk zones & 5m contour lines**, and exports **A4 PDF reports** for WhatsApp sharing.

## What's Fixed & Included in v2.0
- **Correct Esri `{z}/{y}/{x}` Satellite Tiles** & internal `osmdroid` cache storage (Android 10-15 safe).
- **Exact GPS Alignment:** Uses `GroundOverlay` + `zoomToBoundingBox` after layout.
- **High-Detail Zoom 14 DEM:** Atomic validated tile caching + `Dispatchers.IO`/`Default` split + `Float.NaN` fallback.
- **Live GPS & Tap-to-Refresh:** `FusedLocationProviderClient` with `getCurrentLocation` fallback.
- **PixelCopy A4 PDF Export:** Clean circularly clipped map on white A4 page + automatic >24h cache cleanup.
- **Full 4-Tab Interface:** `Map`, `Data`, `Alerts`, and `Settings` + `Safe Routes` highest-point marker & compass bearing.

## How to Build the APK on GitHub
1. Unzip `TerraGuard-Android-v2.zip` and upload everything inside the `TerraGuard` folder to your GitHub repository.
2. Open the **Actions** tab -> **Build TerraGuard APK**.
3. Download the compiled `TerraGuard-v2-debug-apk` artifact.
