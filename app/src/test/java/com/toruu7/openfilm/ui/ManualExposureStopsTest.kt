package com.toruu7.openfilm.ui

import com.toruu7.openfilm.contract.ManualExposureRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualExposureStopsTest {
    private val range = ManualExposureRange(isoMin = 50, isoMax = 3200, exposureMinNs = 100_000L, exposureMaxNs = 500_000_000L)

    @Test
    fun stopsStayInsideSensorLimits() {
        val shutters = ManualExposureStops.shutterStopsNs(range)
        assertTrue(shutters.all { it in 100_000L..500_000_000L })
        assertEquals(125_000L, shutters.first()) // 1/8000 s
        assertEquals(500_000_000L, shutters.last())
        val isos = ManualExposureStops.isoStops(range)
        assertEquals(50, isos.first())
        assertEquals(3200, isos.last())
    }

    @Test
    fun nearestIndexUsesLogDistance() {
        val isos = ManualExposureStops.isoStops(range)
        assertEquals(isos.indexOf(400), ManualExposureStops.nearestIndex(isos, 420.0))
        assertEquals(isos.indexOf(50), ManualExposureStops.nearestIndex(isos, 10.0))
    }

    @Test
    fun formatsShutterLikeACamera() {
        assertEquals("1/125", ManualExposureStops.formatShutter(8_000_000L))
        assertEquals("1/4", ManualExposureStops.formatShutter(250_000_000L))
        assertEquals("0.5\"", ManualExposureStops.formatShutter(500_000_000L))
        assertEquals("2\"", ManualExposureStops.formatShutter(2_000_000_000L))
    }
}
