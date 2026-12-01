package com.toruu7.openfilm.contract

import kotlinx.serialization.Serializable

@Serializable
data class LensDescriptor(
    val role: LensRole,
    val cameraId: String,
    val physicalCameraId: String? = null,
    val isViaLogicalMultiCamera: Boolean = false,
    val focalLengthMm: Float,
    val equivalentFocalLengthMm: Int,
    val hardwareLevel: String,
    val supportsRawSensor: Boolean,
    val supportsBurstCapture: Boolean,
    val supportsTenBitDynamicRange: Boolean,
    val supportsEdgeModeOff: Boolean,
    val supportsNoiseReductionOff: Boolean,
    val maxRawWidth: Int = 0,
    val maxRawHeight: Int = 0,
    val maxYuvWidth: Int = 0,
    val maxYuvHeight: Int = 0,
    val defaultCaptureTier: CaptureTier,
    val zoomRatioForLogical: Float = 1.0f,
    val opticalZoomLabel: String = role.label
)

@Serializable
data class DeviceCapabilityReport(
    val schemaVersion: Int = 1,
    val generatedAtMs: Long,
    val manufacturer: String,
    val model: String,
    val device: String,
    val socModel: String,
    val androidVersion: String,
    val sdkInt: Int,
    val buildFingerprint: String,
    val appVersion: String,
    val totalRamMb: Long,
    val glesRenderer: String = "unknown",
    val glesVersion: String = "unknown",
    val supportsRgba16fFbo: Boolean = false,
    val maxTextureSize: Int = 0,
    val lenses: List<LensDescriptor>,
    val rawCameraIdList: List<String>,
    val notes: List<String> = emptyList()
)

@Serializable
data class CaptureTrace(
    val shotId: String,
    val timestampMs: Long,
    val cameraId: String,
    val activePhysicalId: String? = null,
    val hardwareLevel: String = "UNKNOWN",
    val requestedTier: CaptureTier,
    val resolvedTier: CaptureTier,
    val fallbackReason: FallbackReason = FallbackReason.NONE,
    val requestedBurstFrames: Int = 1,
    val capturedBurstFrames: Int = 1,
    val mergedFrames: Int = 1,
    val alignmentRejectionRatio: Float = 0f,
    val requestedEdgeOff: Boolean = false,
    val actualEdgeMode: Int = -1,
    val requestedNrOff: Boolean = false,
    val actualNrMode: Int = -1,
    val flashFired: Boolean = false,
    val iso: Int = 0,
    val exposureTimeNs: Long = 0L,
    val thermalStatus: Int = 0,
    val peakNativeRssMb: Long = 0L,
    val captureDurationMs: Long = 0L,
    val hdrMergeDurationMs: Long = 0L,
    val filmRenderDurationMs: Long = 0L,
    val encodeDurationMs: Long = 0L,
    val nanPixelCount: Int = 0,
    val clippedWhiteRatio: Float = 0f,
    val meanLuminance: Float = 0f,
    val cameraProfileId: String = "",
    val errorSummary: String? = null
)
