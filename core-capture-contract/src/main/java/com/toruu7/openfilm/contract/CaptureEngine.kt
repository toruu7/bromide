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

data class CaptureEngineState(
    val isReady: Boolean = false,
    val isCapturing: Boolean = false,
    val activeLens: LensDescriptor? = null,
    val activeTier: CaptureTier = CaptureTier.OEM_YUV,
    val availableLenses: List<LensDescriptor> = emptyList(),
    val previewBufferWidth: Int = 1440,
    val previewBufferHeight: Int = 1080,
    val lastFallbackReason: FallbackReason = FallbackReason.NONE,
    val lastError: String? = null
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
    suspend fun captureStill(request: CaptureRequestSpec): Result<CapturedNegative>
    fun setTierOverride(cameraId: String, tier: CaptureTier?)
    fun resetCircuitBreakers()
    fun release()
}
