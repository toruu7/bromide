package com.toruu7.openfilm.camera

import kotlin.math.pow
import kotlin.math.roundToLong

/** ISO and shutter time for a fixed sensor exposure. */
internal data class SensorExposure(val iso: Int, val exposureNs: Long)

/**
 * Shifts a metered exposure by [evDelta] stops for a locked burst. Darker targets shorten the shutter
 * first (less motion blur, ISO only where the shutter bottoms out). Brighter targets raise ISO first,
 * because the burst merge removes noise far better than it removes blur, and only then lengthen the
 * shutter, never beyond [maxShutterNs] unless the metered shutter was already longer.
 */
internal fun shiftExposure(
    base: SensorExposure,
    evDelta: Float,
    isoRange: IntRange,
    exposureRange: LongRange,
    maxShutterNs: Long
): SensorExposure {
    val baseIso = base.iso.coerceIn(isoRange.first, isoRange.last)
    val baseExp = base.exposureNs.coerceIn(exposureRange.first, exposureRange.last)
    val target = baseIso.toDouble() * baseExp.toDouble() * 2.0.pow(evDelta.toDouble())
    return if (evDelta <= 0f) {
        val exp = (target / baseIso).roundToLong().coerceIn(exposureRange.first, baseExp)
        val iso = (target / exp).roundToLong().toInt().coerceIn(isoRange.first, isoRange.last)
        SensorExposure(iso, exp)
    } else {
        val iso = (target / baseExp).roundToLong().toInt().coerceIn(isoRange.first, isoRange.last)
        val shutterCap = maxOf(baseExp, minOf(exposureRange.last, maxShutterNs))
        val exp = (target / iso).roundToLong().coerceIn(exposureRange.first, shutterCap)
        SensorExposure(iso, exp)
    }
}
