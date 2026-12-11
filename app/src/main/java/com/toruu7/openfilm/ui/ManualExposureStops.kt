package com.toruu7.openfilm.ui

import com.toruu7.openfilm.contract.ManualExposureRange
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToLong

/** Third-stop shutter and ISO scales for the manual exposure dial, limited to what the sensor supports. */
object ManualExposureStops {
    private val SHUTTER_SECONDS = doubleArrayOf(
        1.0 / 8000, 1.0 / 6400, 1.0 / 5000, 1.0 / 4000, 1.0 / 3200, 1.0 / 2500, 1.0 / 2000, 1.0 / 1600,
        1.0 / 1250, 1.0 / 1000, 1.0 / 800, 1.0 / 640, 1.0 / 500, 1.0 / 400, 1.0 / 320, 1.0 / 250,
        1.0 / 200, 1.0 / 160, 1.0 / 125, 1.0 / 100, 1.0 / 80, 1.0 / 60, 1.0 / 50, 1.0 / 40,
        1.0 / 30, 1.0 / 25, 1.0 / 20, 1.0 / 15, 1.0 / 13, 1.0 / 10, 1.0 / 8, 1.0 / 6,
        1.0 / 5, 1.0 / 4, 0.3, 0.4, 0.5, 0.6, 0.8, 1.0, 1.3, 1.6, 2.0, 2.5, 3.2, 4.0
    )
    private val ISO = intArrayOf(
        25, 32, 40, 50, 64, 80, 100, 125, 160, 200, 250, 320, 400, 500, 640, 800,
        1000, 1250, 1600, 2000, 2500, 3200, 4000, 5000, 6400, 8000, 10000, 12800
    )

    fun shutterStopsNs(range: ManualExposureRange): List<Long> =
        SHUTTER_SECONDS.map { (it * 1e9).roundToLong() }
            .filter { it in range.exposureMinNs..range.exposureMaxNs }
            .ifEmpty { listOf(range.exposureMinNs) }

    fun isoStops(range: ManualExposureRange): List<Int> =
        ISO.filter { it in range.isoMin..range.isoMax }.ifEmpty { listOf(range.isoMin) }

    /** Index of the stop closest to [value] in log space (stops are geometric). */
    fun <T : Number> nearestIndex(stops: List<T>, value: Double): Int {
        if (stops.isEmpty()) return 0
        val target = ln(value.coerceAtLeast(1e-12))
        return stops.indices.minBy { abs(ln(stops[it].toDouble().coerceAtLeast(1e-12)) - target) }
    }

    fun formatShutter(ns: Long): String {
        val seconds = ns / 1e9
        return if (seconds < 0.29) {
            "1/${(1.0 / seconds).roundToLong()}"
        } else {
            val tenths = (seconds * 10).roundToLong()
            if (tenths % 10 == 0L) "${tenths / 10}\"" else "${tenths / 10}.${tenths % 10}\""
        }
    }
}
