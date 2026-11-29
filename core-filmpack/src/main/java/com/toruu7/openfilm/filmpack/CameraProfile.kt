package com.toruu7.openfilm.filmpack

import kotlinx.serialization.Serializable

@Serializable
enum class CameraFamily(val displayName: String) {
    GLOW_DREAM("Glow & Mist"),
    FILM_35MM("35mm & Disposable"),
    DIGITAL_RAW_R("Digital & RAW R"),
    MEDIUM_INSTANT("Medium & Instant"),
    HALF_FRAME("Half-Frame")
}

@Serializable
enum class AspectRatioSpec(val label: String, val ratioWidthToHeight: Float) {
    RATIO_3_2("3:2", 3f / 2f),
    RATIO_4_3("4:3", 4f / 3f),
    RATIO_1_1("1:1", 1f),
    RATIO_6_7("6:7", 6f / 7f)
}

@Serializable
enum class ShootingMode {
    SINGLE_SHOT,
    HALF_FRAME_DIPTYCH
}

/**
 * App/capture-only camera body definition referencing a LookManifest by ID.
 */
@Serializable
data class CameraProfile(
    val schemaVersion: Int = 1,
    val id: String,
    val displayName: String,
    val shortBadge: String,
    val tagline: String,
    val family: CameraFamily,
    val lookManifestId: String,
    val aspectRatio: AspectRatioSpec = AspectRatioSpec.RATIO_3_2,
    val shootingMode: ShootingMode = ShootingMode.SINGLE_SHOT,
    val preferBurstHdr: Boolean = true,
    val defaultBurstFrames: Int = 6,
    val defaultSaveDng: Boolean = false,
    val defaultTimestampEnabled: Boolean = false,
    val swatchPrimaryHex: Long = 0xFFD97B43,
    val swatchSecondaryHex: Long = 0xFF282522,
    val swatchAccentHex: Long = 0xFFF2E2C9
)
