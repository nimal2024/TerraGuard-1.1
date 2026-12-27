package com.terraguard.floodrisk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HydroRepositoryTest {

    private fun fakeRepo(snapshot: OpenMeteoSnapshot?, terrainReady: Boolean = true): HydroRepository =
        HydroRepository(object : HydroSourceGateway {
            override fun isTerrainReady(radiusKm: Double): Boolean = terrainReady
            override fun loadOpenMeteoSnapshot(): OpenMeteoSnapshot? = snapshot
        })

    @Test
    fun offlineNullSnapshot_blocksStressAndShowsNa() {
        val repo = fakeRepo(null)
        val (telemetry, metrics) = repo.evaluateState(5.0, 110)

        assertEquals(TelemetryStatus.OFFLINE, telemetry.status)
        assertFalse(telemetry.isUsableForStress)
        assertNull(metrics.loadRatioPct)
        assertNull(metrics.excessVolumeEquivalentM3)
    }

    @Test
    fun negativeAgeMinutes_isSanitizedToZeroAndLive() {
        val snap = OpenMeteoSnapshot(
            rainfallMm = 82f,
            soilMoistureMm = 44f,
            fetchedAtIso = "08:30 AM",
            ageMinutes = -15L,
            isFromCache = false
        )
        val repo = fakeRepo(snap)
        val (telemetry, metrics) = repo.evaluateState(5.0, 110)

        assertEquals(TelemetryStatus.LIVE, telemetry.status)
        assertTrue(telemetry.isUsableForStress)
        assertEquals(38.0, metrics.surplusGapMm ?: -1.0, 0.01)
    }

    @Test
    fun staleSnapshot_blockedByDefault_andMarkedSimWhenAllowed() {
        val snap = OpenMeteoSnapshot(
            rainfallMm = 90f,
            soilMoistureMm = 40f,
            fetchedAtIso = "01:00 AM",
            ageMinutes = 400L,
            isFromCache = true
        )
        val repo = fakeRepo(snap)

        val (blocked, blockedMetrics) = repo.evaluateState(5.0, 110, allowStaleForSimulation = false)
        assertFalse(blocked.isUsableForStress)
        assertNull(blockedMetrics.loadRatioPct)

        val (sim, simMetrics) = repo.evaluateState(5.0, 110, allowStaleForSimulation = true)
        assertTrue(sim.isUsableForStress)
        assertTrue(sim.isSimulatedFromStale)
        assertEquals(50.0, simMetrics.surplusGapMm ?: -1.0, 0.01)
    }

    @Test
    fun nonReferenceRadius_clearsExactHighRiskMask() {
        val snap = OpenMeteoSnapshot(82f, 44f, "08:30 AM", 10L, true)
        val repo = fakeRepo(snap)
        val (_, metrics) = repo.evaluateState(10.0, 110)

        assertFalse(metrics.isRadiusMaskExact)
        assertNull(metrics.highRiskAreaKm2ForRadius)
        assertTrue(metrics.watchAreaKm2 > 314.0)
    }
}
