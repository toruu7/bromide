package com.toruu7.openfilm.contract

import kotlinx.coroutines.flow.StateFlow

/**
 * Capture request passed from session/UI layer into the isolated Camera2 capture module.
 */
data class CaptureRequestSpec(
    val shotId: String,
    val cameraProfileId: String,
    val evBias: Float = 0f,
    val wbKelvin: Int? = null,
    val requestFlash: Boolean = false,
    val flashGelColorRgb: FloatArray? = null,
    val ndStops: Float = 0f,
    val preferBurstHdr: Boolean = true,
    val saveOptionalDng: Boolean = false,
    val maxBurstFrames: Int = 4,
    val deviceRotationDegrees: Int = 0,
    val stagingDirPath: String,
    val onShutterReleased: (() -> Unit)? = null
)

/** Sensor limits for manual exposure on the active lens. */
data class ManualExposureRange(
    val isoMin: Int,
    val isoMax: Int,
    val exposureMinNs: Long,
    val exposureMaxNs: Long
)

/** A fixed sensor exposure (ISO and shutter time) that replaces auto-exposure. */
data class ManualExposure(
    val iso: Int,
    val exposureTimeNs: Long
)

data class CaptureEngineState(
    val isReady: Boolean = false,
    val isCapturing: Boolean = false,
    val activeLens: LensDescriptor? = null,
    val activeTier: CaptureTier = CaptureTier.OEM_YUV,
    val availableLenses: List<LensDescriptor> = emptyList(),
    val previewBufferWidth: Int = 1440,
    val previewBufferHeight: Int = 1080,
    val lastFallbackReason: FallbackReason = FallbackReason.NONE,
    val lastError: String? = null,
    /** Non-null when the active lens supports manual sensor control. */
    val manualExposureRange: ManualExposureRange? = null,
    /** The manual exposure currently applied, or null when auto-exposure is running. */
    val manualExposure: ManualExposure? = null
)

interface CaptureEngine {
    val state: StateFlow<CaptureEngineState>
    val capabilityReport: StateFlow<DeviceCapabilityReport?>

    suspend fun initialize(): DeviceCapabilityReport
    suspend fun switchLens(role: LensRole)
    fun setExposureBias(ev: Float)
    fun setWhiteBalanceKelvin(kelvin: Int?)
    fun setFlashEnabled(enabled: Boolean)
    fun triggerTapToFocus(normX: Float, normY: Float)
    /** Switches to a fixed ISO / shutter time, or back to auto-exposure when [exposure] is null. */
    fun setManualExposure(exposure: ManualExposure?) {}
    /** The exposure auto-exposure is currently using on the preview, if known. */
    fun currentMeteredExposure(): ManualExposure? = null
    suspend fun captureStill(request: CaptureRequestSpec): Result<CapturedNegative>
    fun setTierOverride(cameraId: String, tier: CaptureTier?)
    fun resetCircuitBreakers()
    fun release()
}
