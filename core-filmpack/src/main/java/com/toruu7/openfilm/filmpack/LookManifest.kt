package com.toruu7.openfilm.filmpack

import kotlinx.serialization.Serializable

@Serializable
enum class LutInputSpace {
    /**
     * Canonical OpenFilm Log/Filmic Shaper domain [0..1] derived from Linear sRGB (middle grey 0.18 -> ~0.46).
     */
    OPENFILM_SHAPER_01
}

@Serializable
enum class BorderStyle {
    NONE,
    INSTANT_SQUARE_CREAM,
    INSTANT_WIDE_WHITE,
    FILMSTRIP_135_SPROCKETS
}

@Serializable
data class HalationConfig(
    val enabled: Boolean = false,
    val linearThreshold: Float = 0.95f,
    val radiusNorm: Float = 0.018f, // Normalized to frame short edge (resolution-independent)
    val strength: Float = 0.35f,
    val tintR: Float = 1.0f,
    val tintG: Float = 0.24f,
    val tintB: Float = 0.08f
)

@Serializable
data class GrainConfig(
    val sizeNorm: Float = 1.25f,    // Normalized against 12MP reference diagonal
    val intensity: Float = 0.22f,
    val shadowWeight: Float = 0.72f,
    val chromaGrain: Float = 0.14f
)

@Serializable
data class OpticsConfig(
    val pincushionK1: Float = 0.0f,
    val edgeBlurStrength: Float = 0.0f,
    val vignetteStrength: Float = 0.18f,
    val vignetteMidpoint: Float = 0.65f,
    val fauxIrFoliageSwap: Boolean = false,
    val ccdHighlightBloom: Float = 0.0f
)

/**
 * Renderer-only look manifest (Schema v1).
 * Never inspects CaptureTier, Build.MODEL, or Camera2 metadata.
 */
@Serializable
data class LookManifest(
    val schemaVersion: Int = 1,
    val minEngineVersion: Int = 1,
    val id: String,
    val author: String = "toruu7",
    val license: String = "GPL-3.0",
    val cleanRoomOrigin: String = "Generated clean-room sensitometry LUT",
    val lutAssetPath: String,
    val lutInputSpace: LutInputSpace = LutInputSpace.OPENFILM_SHAPER_01,
    val contrast: Float = 1.04f,
    val saturation: Float = 1.02f,
    val shadowLift: Float = 0.0f,
    val warmthShift: Float = 0.0f,
    val highlightRolloff: Float = 0.65f,
    val halation: HalationConfig = HalationConfig(),
    val grain: GrainConfig = GrainConfig(),
    val optics: OpticsConfig = OpticsConfig(),
    val borderStyle: BorderStyle = BorderStyle.NONE,
    val defaultLightLeakStrength: Float = 0.0f,
    val defaultMistMode: MistMode = MistMode.NONE,
    val defaultGlowIntensity: Float = 0.0f,
    val defaultDustIntensity: Float = 0.0f,
    val timestampDefaultHex: String = "#FF6A1A"
)
