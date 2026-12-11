package com.toruu7.openfilm.camera

import org.junit.Assert.assertEquals
import org.junit.Test

class ExposureMathTest {
    private val iso = 50..6400
    private val exp = 10_000L..500_000_000L
    private val cap = 66_000_000L

    @Test
    fun zeroDeltaKeepsMeteredExposure() {
        assertEquals(SensorExposure(400, 20_000_000L), shiftExposure(SensorExposure(400, 20_000_000L), 0f, iso, exp, cap))
    }

    @Test
    fun underexposureShortensShutterFirst() {
        val out = shiftExposure(SensorExposure(400, 20_000_000L), -1f, iso, exp, cap)
        assertEquals(400, out.iso)
        assertEquals(10_000_000L, out.exposureNs)
    }

    @Test
    fun underexposureFallsBackToIsoAtShortestShutter() {
        val out = shiftExposure(SensorExposure(400, 20_000L), -1f, iso, exp, cap)
        assertEquals(10_000L, out.exposureNs)
        assertEquals(400, out.iso)
        val lower = shiftExposure(SensorExposure(400, 10_000L), -1f, iso, exp, cap)
        assertEquals(10_000L, lower.exposureNs)
        assertEquals(200, lower.iso)
    }

    @Test
    fun overexposureRaisesIsoThenShutterUpToCap() {
        val out = shiftExposure(SensorExposure(400, 20_000_000L), 1f, iso, exp, cap)
        assertEquals(800, out.iso)
        assertEquals(20_000_000L, out.exposureNs)
        val maxed = shiftExposure(SensorExposure(6400, 20_000_000L), 2f, iso, exp, cap)
        assertEquals(6400, maxed.iso)
        assertEquals(cap, maxed.exposureNs)
    }

    @Test
    fun longMeteredShutterIsNeverShortenedByCap() {
        val out = shiftExposure(SensorExposure(6400, 200_000_000L), 1f, iso, exp, cap)
        assertEquals(200_000_000L, out.exposureNs)
    }
}
