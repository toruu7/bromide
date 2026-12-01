package com.toruu7.openfilm.contract

import kotlinx.serialization.Serializable

/**
 * 4-tier capture ladder ordered from highest radiometric fidelity to safest fallback.
 * Downstream film shaders never inspect hardware models; only the IDT ingest stage reads CaptureTier.
 */
@Serializable
enum class CaptureTier(val displayBadge: String, val isSceneReferredLinear: Boolean) {
    HDR_PLUS_RAW("HDR+", true),
    SINGLE_RAW("RAW", true),
    TEN_BIT_YUV("10-BIT", false),
    OEM_YUV("STD", false),
    SAFE_OEM_YUV("SAFE", false)
}

@Serializable
enum class PixelBufferFormat {
    /**
     * Canonical scene-referred 16-bit half-float RGBA linear sRGB buffer.
     * Middle grey pinned near 0.18; specular highlights extend above 1.0 (unclipped).
     */
    RGBA16F_LINEAR_SRGB,

    /**
     * Display-referred 8-bit sRGB RGBA buffer (already tone-mapped & gamma encoded by OEM ISP).
     */
    RGBA8_DISPLAY_SRGB,

    /**
     * 10-bit HLG / P010-derived normalized linear/display buffer with extended bit depth.
     */
    RGBA16F_TEN_BIT_HLG
}

@Serializable
enum class LensRole(val label: String, val sortOrder: Int) {
    ULTRAWIDE("0.6x", 0),
    MAIN_WIDE("1x", 1),
    TELEPHOTO("3x", 2),
    SUPER_TELEPHOTO("5x", 3),
    FRONT("SELFIE", 4)
}

@Serializable
enum class FallbackReason {
    NONE,
    NO_RAW_CAPABILITY,
    LIMITED_HARDWARE_LEVEL,
    FLASH_BYPASS_ZSL,
    THERMAL_THROTTLE,
    LOW_MEMORY_BACKPRESSURE,
    CIRCUIT_BREAKER_TRIPPED,
    CAPTURE_SESSION_FAILED,
    MULTI_FRAME_ALIGNMENT_DEGRADED,
    USER_OVERRIDE
}
