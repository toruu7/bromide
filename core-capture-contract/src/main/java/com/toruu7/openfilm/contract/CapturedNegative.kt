package com.toruu7.openfilm.contract

import kotlinx.serialization.Serializable

/**
 * Immutable orientation and crop contract latched at shutter-down.
 * Applied before optical warps, directional light leaks, borders, or timestamps.
 */
@Serializable
data class CaptureOrientationMetadata(
    val sensorOrientationDegrees: Int,
    val deviceRotationDegrees: Int,
    val isFrontMirrored: Boolean,
    val cropLeftNorm: Float = 0f,
    val cropTopNorm: Float = 0f,
    val cropRightNorm: Float = 1f,
    val cropBottomNorm: Float = 1f
) {
    /**
     * Clockwise rotation in degrees required to orient native sensor pixels upright.
     */
    val uprightRotationDegrees: Int
        get() = if (isFrontMirrored) {
            (sensorOrientationDegrees - deviceRotationDegrees + 360) % 360
        } else {
            (sensorOrientationDegrees + deviceRotationDegrees) % 360
        }
}

/**
 * Canonical capture payload emitted by any capture implementation and consumed by the pure GPU film engine.
 * Stored on disk inside app-private staging so Foreground Service processing and Two-Shot modes survive process death.
 */
@Serializable
data class CapturedNegative(
    val shotId: String,
    val captureTimestampMs: Long,
    val width: Int,
    val height: Int,
    val pixelFormat: PixelBufferFormat,
    val captureTier: CaptureTier,
    val lensRole: LensRole,
    val cameraId: String,
    val activePhysicalId: String?,
    val bufferFilePath: String,
    val optionalDngPath: String? = null,
    val proxyThumbnailPath: String? = null,
    val orientation: CaptureOrientationMetadata,
    val isDisplayReferred: Boolean,
    val middleGreyAnchor: Float = 0.18f,
    val estimatedPeakLuminance: Float = 1.0f,
    val estimatedNoiseFloor: Float = 0.002f,
    val wbTempKelvin: Int = 5500,
    val wbTint: Float = 0f,
    val exposureBiasEv: Float = 0f,
    val flashFired: Boolean = false,
    val iso: Int = 100,
    val exposureTimeNs: Long = 10_000_000L,
    val focalLengthMm: Float = 5.4f,
    val aperture: Float = 1.8f,
    val mergedFrameCount: Int = 1,
    val trace: CaptureTrace
)
