package com.toruu7.openfilm.filmpack

import kotlinx.serialization.Serializable
import kotlin.math.abs

/**
 * Full non-destructive Liit-style Darkroom editing state rendered live on the GLES 3.2 GPU pipeline.
 */
@Serializable
data class DarkroomAdjustments(
    val filterId: String? = null,             // null = Original (no LUT grade)
    val filterIntensity: Float = 0.85f,       // 0..1 blend between clean source and 3D LUT look
    val customLutPath: String? = null,        // Optional user-imported .cube file path
    val customLutName: String? = null,
    // Optical Glow & Mist Diffusion
    val mistMode: MistMode = MistMode.NONE,
    val glowIntensity: Float = 0.0f,          // 0..1 linear-light optical bloom strength
    val glowRadius: Float = 1.0f,             // 0.5..1.8 bloom spread multiplier
    val halationStrength: Float = 0.0f,       // 0..1.4 warm red/coral cine halation bleed
    val halationWarmth: Float = 0.5f,         // 0=rose-pink, 0.5=cine-red-orange, 1=amber-gold
    // Analog Texture & Framing
    val grainIntensity: Float = 0.0f,         // 0..1 silver-halide film grain
    val dustIntensity: Float = 0.0f,          // 0..1 organic scanned-negative dust & hairline scratches
    val lightLeakIntensity: Float = 0.0f,     // 0..1 warm edge exposure flare
    val vignetteIntensity: Float = 0.0f,      // 0..1 optical edge falloff
    val timestampEnabled: Boolean = false,
    val borderStyle: BorderStyle = BorderStyle.NONE,
    // Manual Tone & Color (Liit Adjust tools)
    val exposureEv: Float = 0.0f,             // -2.0..+2.0 EV
    val contrast: Float = 0.0f,               // -0.5..+0.5
    val highlights: Float = 0.0f,             // -1.0..+1.0
    val shadows: Float = 0.0f,                // -1.0..+1.0
    val fade: Float = 0.0f,                   // 0.0..0.45 analog black-point lift
    val temperature: Float = 0.0f,            // -1.0 (cool) .. +1.0 (warm)
    val tint: Float = 0.0f,                   // -1.0 (green) .. +1.0 (magenta)
    val saturation: Float = 0.0f,             // -1.0 (B&W) .. +1.0 (vivid)
    val seed: Float = 0.42f                   // Stable deterministic seed during interactive scrubbing
) {
    fun isModified(): Boolean = activeLayerCount() > 0

    fun activeLayerCount(): Int {
        var n = 0
        if ((filterId != null || customLutPath != null) && filterIntensity > 0.01f) n++
        if (mistMode != MistMode.NONE || glowIntensity > 0.01f) n++
        if (halationStrength > 0.01f) n++
        if (grainIntensity > 0.01f) n++
        if (dustIntensity > 0.01f) n++
        if (lightLeakIntensity > 0.01f) n++
        if (vignetteIntensity > 0.01f) n++
        if (timestampEnabled) n++
        if (borderStyle != BorderStyle.NONE) n++
        if (abs(exposureEv) > 0.01f) n++
        if (abs(contrast) > 0.01f) n++
        if (abs(highlights) > 0.01f) n++
        if (abs(shadows) > 0.01f) n++
        if (fade > 0.01f) n++
        if (abs(temperature) > 0.01f) n++
        if (abs(tint) > 0.01f) n++
        if (abs(saturation) > 0.01f) n++
        return n
    }

    companion object {
        val NEUTRAL = DarkroomAdjustments()
    }
}
