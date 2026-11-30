package com.toruu7.openfilm.filmpack

import kotlinx.serialization.Serializable

@Serializable
enum class FisheyeMode {
    NONE,
    FULL_CIRCLE, // Fisheye F
    WIDE_FULL    // Fisheye W
}

@Serializable
enum class FlashGelColor(val label: String, val r: Float, val g: Float, val b: Float, val argbHex: Long) {
    NONE("Off", 1f, 1f, 1f, 0xFFFFFFFF),
    RED("Red Gel", 1.0f, 0.22f, 0.18f, 0xFFFF382E),
    BLUE("Blue Gel", 0.22f, 0.56f, 1.0f, 0xFF388FFF),
    YELLOW("Amber Gel", 1.0f, 0.80f, 0.20f, 0xFFFFCC33),
    GREEN("Emerald Gel", 0.25f, 0.92f, 0.45f, 0xFF40EB73)
}

@Serializable
enum class DoubleExposureBlend {
    SCREEN,
    ADDITIVE,
    LIGHTEN
}

@Serializable
enum class MistMode(
    val label: String,
    val shortBadge: String,
    val defaultIntensity: Float,
    val linearThreshold: Float,
    val softKnee: Float,
    val veilLift: Float,
    val tintR: Float,
    val tintG: Float,
    val tintB: Float
) {
    NONE("Off", "", 0f, 0.96f, 0.14f, 0f, 1f, 1f, 1f),
    // Tiffen Black Pro-Mist 1/4: zero shadow fog, selective crisp warm highlight halo
    BLACK_MIST_14("Black Mist 1/4", "Mist 1/4", 0.54f, 0.72f, 0.16f, 0.00f, 1.00f, 0.96f, 0.90f),
    // Tiffen Black Pro-Mist 1/2: deeper cinematic wide specular bloom with velvety rich blacks preserved
    BLACK_MIST_12("Black Mist 1/2", "Mist 1/2", 0.72f, 0.54f, 0.18f, 0.00f, 1.00f, 0.94f, 0.87f),
    // White Pro-Mist: airy dreamy pastel scatter + subtle highlight-adjacent contrast softening
    WHITE_MIST("White Mist", "W-Mist", 0.64f, 0.48f, 0.20f, 0.06f, 1.00f, 0.99f, 0.97f),
    // Liit Orton Dream Glow: lush wide chroma-rich highlight aura blended via filmic screen
    DREAM_GLOW("Dream Glow", "Glow", 0.74f, 0.40f, 0.22f, 0.04f, 1.05f, 0.95f, 0.88f)
}

/**
 * Immutable snapshot of all optical accessories & Liit-style glow/mist/dust filters latched per shot.
 */
@Serializable
data class AccessoryState(
    val fisheye: FisheyeMode = FisheyeMode.NONE,
    val prismEnabled: Boolean = false,
    val starEnabled: Boolean = false,
    val starRays: Int = 4,
    val ndEnabled: Boolean = false,           // -1.5 EV highlight protection + smooth shadow lift
    val flashGel: FlashGelColor = FlashGelColor.NONE,
    val doubleExposureEnabled: Boolean = false,
    val doubleExposureBlend: DoubleExposureBlend = DoubleExposureBlend.SCREEN,
    val lightLeakEnabled: Boolean = false,
    val jitterEnabled: Boolean = false,       // Subtle still-photo film gate micro-shift + RGB offset
    val timestampEnabled: Boolean = false,
    // Polaroid / 135 filmstrip border toggle for instant & sprocket cameras (default ON)
    val borderEnabled: Boolean = true,
    // Leica/Dazz rangefinder digital frame-line crop factor (1.0 = full optical sensor, e.g. 35/24 = 1.46x crop)
    val digitalCropFactor: Float = 1.0f,
    // Liit-grade in-camera optical diffusion, halation & analog dust
    val mistMode: MistMode = MistMode.NONE,
    val glowIntensity: Float = 0.58f,
    val halationBoost: Float = 0.0f,
    val dustScratchesIntensity: Float = 0.0f
) {
    /**
     * Declarative compatibility & mutual-exclusion normalizer so UI and renderer share one rule table.
     */
    fun normalizedFor(profile: CameraProfile): AccessoryState {
        // Half-Frame Diptych and Double Exposure are mutually exclusive 2-shot state machines
        val resolvedDoubleExp = if (profile.shootingMode == ShootingMode.HALF_FRAME_DIPTYCH) {
            false
        } else {
            doubleExposureEnabled
        }
        return copy(doubleExposureEnabled = resolvedDoubleExp)
    }

    fun activeBadgeLabels(): List<String> = buildList {
        if (mistMode != MistMode.NONE) add(mistMode.shortBadge)
        if (halationBoost > 0.05f) add("Halo+")
        if (dustScratchesIntensity > 0.05f) add("Dust")
        when (fisheye) {
            FisheyeMode.FULL_CIRCLE -> add("Fisheye F")
            FisheyeMode.WIDE_FULL -> add("Fisheye W")
            FisheyeMode.NONE -> Unit
        }
        if (prismEnabled) add("Prism")
        if (starEnabled) add("Star ${starRays}pt")
        if (ndEnabled) add("ND -1.5")
        if (flashGel != FlashGelColor.NONE) add(flashGel.label)
        if (doubleExposureEnabled) add("2x Exp")
        if (lightLeakEnabled) add("Leak")
        if (jitterEnabled) add("Jitter")
        if (timestampEnabled) add("Date")
    }

    fun hasOpticalOrGlowFilter(): Boolean =
        mistMode != MistMode.NONE ||
            halationBoost > 0.05f ||
            dustScratchesIntensity > 0.05f ||
            fisheye != FisheyeMode.NONE ||
            prismEnabled ||
            starEnabled ||
            ndEnabled ||
            flashGel != FlashGelColor.NONE ||
            doubleExposureEnabled ||
            lightLeakEnabled ||
            jitterEnabled
}
