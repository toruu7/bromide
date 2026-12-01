package com.toruu7.openfilm.filmpack

/**
 * Clean-room built-in catalog covering all four still-photo camera families:
 * 35mm & Disposable, Digital & RAW "R", Medium Format & Instant, and Half-Frame Diptych.
 * Every profile uses original clean-room names, calibrated 33x33x33 .cube LUTs, and
 * resolution-independent halation/grain/optics definitions.
 */
object BuiltInCameraCatalog {

    val looks: Map<String, LookManifest> = listOf(
        // --- 35mm & Disposable (10) ---
        LookManifest(
            id = "solaris_35",
            lutAssetPath = "filmpacks/luts/solaris_35.lut5",
            contrast = 1.06f, saturation = 1.06f, shadowLift = 0.015f, warmthShift = 0.05f,
            halation = HalationConfig(enabled = true, linearThreshold = 0.92f, radiusNorm = 0.017f, strength = 0.34f, tintR = 1.0f, tintG = 0.28f, tintB = 0.09f),
            grain = GrainConfig(sizeNorm = 1.25f, intensity = 0.22f, shadowWeight = 0.72f, chromaGrain = 0.16f),
            optics = OpticsConfig(vignetteStrength = 0.18f, vignetteMidpoint = 0.66f)
        ),
        LookManifest(
            id = "amber_classic",
            lutAssetPath = "filmpacks/luts/amber_classic.lut5",
            contrast = 1.04f, saturation = 0.98f, shadowLift = 0.025f, warmthShift = 0.07f,
            halation = HalationConfig(enabled = true, linearThreshold = 0.96f, radiusNorm = 0.015f, strength = 0.28f, tintR = 1.0f, tintG = 0.32f, tintB = 0.10f),
            grain = GrainConfig(sizeNorm = 1.35f, intensity = 0.26f, shadowWeight = 0.76f, chromaGrain = 0.18f),
            optics = OpticsConfig(vignetteStrength = 0.22f, vignetteMidpoint = 0.64f)
        ),
        LookManifest(
            id = "velvet_u",
            lutAssetPath = "filmpacks/luts/velvet_u.lut5",
            contrast = 1.08f, saturation = 1.03f, shadowLift = 0.01f, warmthShift = -0.02f,
            halation = HalationConfig(enabled = true, linearThreshold = 1.02f, radiusNorm = 0.014f, strength = 0.22f),
            grain = GrainConfig(sizeNorm = 1.15f, intensity = 0.18f, shadowWeight = 0.68f, chromaGrain = 0.12f),
            optics = OpticsConfig(vignetteStrength = 0.15f, vignetteMidpoint = 0.68f)
        ),
        LookManifest(
            id = "pocket_fun",
            lutAssetPath = "filmpacks/luts/pocket_fun.lut5",
            contrast = 1.12f, saturation = 1.10f, shadowLift = 0.035f, warmthShift = -0.01f,
            halation = HalationConfig(enabled = true, linearThreshold = 0.88f, radiusNorm = 0.020f, strength = 0.32f, tintR = 1.0f, tintG = 0.34f, tintB = 0.16f),
            grain = GrainConfig(sizeNorm = 1.65f, intensity = 0.36f, shadowWeight = 0.80f, chromaGrain = 0.24f),
            optics = OpticsConfig(edgeBlurStrength = 0.12f, vignetteStrength = 0.30f, vignetteMidpoint = 0.58f)
        ),
        LookManifest(
            id = "quartz_400",
            lutAssetPath = "filmpacks/luts/quartz_400.lut5",
            contrast = 1.10f, saturation = 0.96f, shadowLift = 0.012f, warmthShift = -0.04f,
            halation = HalationConfig(enabled = true, linearThreshold = 0.98f, radiusNorm = 0.016f, strength = 0.25f),
            grain = GrainConfig(sizeNorm = 1.30f, intensity = 0.25f, shadowWeight = 0.74f, chromaGrain = 0.14f),
            optics = OpticsConfig(vignetteStrength = 0.20f, vignetteMidpoint = 0.65f)
        ),
        LookManifest(
            id = "cine_800t",
            lutAssetPath = "filmpacks/luts/cine_800t.lut5",
            contrast = 1.12f, saturation = 1.05f, shadowLift = 0.018f, warmthShift = -0.08f,
            halation = HalationConfig(enabled = true, linearThreshold = 0.82f, radiusNorm = 0.025f, strength = 0.58f, tintR = 1.0f, tintG = 0.20f, tintB = 0.06f),
            grain = GrainConfig(sizeNorm = 1.40f, intensity = 0.28f, shadowWeight = 0.78f, chromaGrain = 0.16f),
            optics = OpticsConfig(vignetteStrength = 0.24f, vignetteMidpoint = 0.62f)
        ),
        LookManifest(
            id = "mono_400",
            lutAssetPath = "filmpacks/luts/mono_400.lut5",
            contrast = 1.18f, saturation = 0.0f, shadowLift = 0.010f,
            halation = HalationConfig(enabled = true, linearThreshold = 1.05f, radiusNorm = 0.015f, strength = 0.24f, tintR = 0.95f, tintG = 0.95f, tintB = 0.95f),
            grain = GrainConfig(sizeNorm = 1.38f, intensity = 0.30f, shadowWeight = 0.76f, chromaGrain = 0.0f),
            optics = OpticsConfig(vignetteStrength = 0.24f, vignetteMidpoint = 0.63f)
        ),
        LookManifest(
            id = "crimson_ir",
            lutAssetPath = "filmpacks/luts/crimson_ir.lut5",
            contrast = 1.10f, saturation = 1.14f, shadowLift = 0.015f,
            halation = HalationConfig(enabled = true, linearThreshold = 0.90f, radiusNorm = 0.022f, strength = 0.42f, tintR = 1.0f, tintG = 0.15f, tintB = 0.22f),
            grain = GrainConfig(sizeNorm = 1.35f, intensity = 0.24f, shadowWeight = 0.72f, chromaGrain = 0.15f),
            optics = OpticsConfig(vignetteStrength = 0.22f, vignetteMidpoint = 0.64f, fauxIrFoliageSwap = true)
        ),
        LookManifest(
            id = "chrome_slide",
            lutAssetPath = "filmpacks/luts/chrome_slide.lut5",
            contrast = 1.16f, saturation = 1.15f, shadowLift = 0.0f, warmthShift = 0.02f,
            halation = HalationConfig(enabled = true, linearThreshold = 1.08f, radiusNorm = 0.013f, strength = 0.18f),
            grain = GrainConfig(sizeNorm = 1.05f, intensity = 0.16f, shadowWeight = 0.65f, chromaGrain = 0.10f),
            optics = OpticsConfig(vignetteStrength = 0.20f, vignetteMidpoint = 0.66f)
        ),
        LookManifest(
            id = "sprocket_135",
            lutAssetPath = "filmpacks/luts/sprocket_135.lut5",
            contrast = 1.08f, saturation = 1.04f, shadowLift = 0.02f, warmthShift = 0.04f,
            halation = HalationConfig(enabled = true, linearThreshold = 0.94f, radiusNorm = 0.018f, strength = 0.32f),
            grain = GrainConfig(sizeNorm = 1.32f, intensity = 0.26f, shadowWeight = 0.75f, chromaGrain = 0.16f),
            optics = OpticsConfig(vignetteStrength = 0.22f, vignetteMidpoint = 0.64f),
            borderStyle = BorderStyle.FILMSTRIP_135_SPROCKETS
        ),

        // --- Digital & RAW "R" (8) ---
        LookManifest(
            id = "street_grd",
            lutAssetPath = "filmpacks/luts/street_grd.lut5",
            contrast = 1.15f, saturation = 0.92f, shadowLift = 0.005f, warmthShift = -0.02f,
            halation = HalationConfig(enabled = false),
            grain = GrainConfig(sizeNorm = 1.00f, intensity = 0.16f, shadowWeight = 0.80f, chromaGrain = 0.08f),
            optics = OpticsConfig(vignetteStrength = 0.20f, vignetteMidpoint = 0.68f)
        ),
        LookManifest(
            id = "ccd_2004",
            lutAssetPath = "filmpacks/luts/ccd_2004.lut5",
            contrast = 1.09f, saturation = 1.10f, shadowLift = 0.014f, warmthShift = -0.03f,
            halation = HalationConfig(enabled = true, linearThreshold = 0.90f, radiusNorm = 0.014f, strength = 0.26f, tintR = 0.92f, tintG = 0.96f, tintB = 1.0f),
            grain = GrainConfig(sizeNorm = 1.10f, intensity = 0.18f, shadowWeight = 0.82f, chromaGrain = 0.22f),
            optics = OpticsConfig(vignetteStrength = 0.16f, vignetteMidpoint = 0.68f, ccdHighlightBloom = 0.25f)
        ),
        LookManifest(
            id = "chrome_fx",
            lutAssetPath = "filmpacks/luts/chrome_fx.lut5",
            contrast = 1.09f, saturation = 0.90f, shadowLift = 0.010f, warmthShift = -0.01f,
            halation = HalationConfig(enabled = true, linearThreshold = 1.05f, radiusNorm = 0.014f, strength = 0.16f),
            grain = GrainConfig(sizeNorm = 1.12f, intensity = 0.15f, shadowWeight = 0.70f, chromaGrain = 0.09f),
            optics = OpticsConfig(vignetteStrength = 0.14f, vignetteMidpoint = 0.70f)
        ),
        LookManifest(
            id = "velvia_fq",
            lutAssetPath = "filmpacks/luts/velvia_fq.lut5",
            contrast = 1.12f, saturation = 1.18f, shadowLift = 0.0f, warmthShift = 0.01f,
            halation = HalationConfig(enabled = false),
            grain = GrainConfig(sizeNorm = 1.00f, intensity = 0.12f, shadowWeight = 0.65f, chromaGrain = 0.08f),
            optics = OpticsConfig(vignetteStrength = 0.14f, vignetteMidpoint = 0.70f)
        ),
        LookManifest(
            id = "cine_om",
            lutAssetPath = "filmpacks/luts/cine_om.lut5",
            contrast = 1.07f, saturation = 1.03f, shadowLift = 0.012f, warmthShift = 0.03f,
            halation = HalationConfig(enabled = true, linearThreshold = 0.92f, radiusNorm = 0.018f, strength = 0.38f, tintR = 1.0f, tintG = 0.24f, tintB = 0.08f),
            grain = GrainConfig(sizeNorm = 1.22f, intensity = 0.20f, shadowWeight = 0.74f, chromaGrain = 0.12f),
            optics = OpticsConfig(edgeBlurStrength = 0.04f, vignetteStrength = 0.18f, vignetteMidpoint = 0.66f)
        ),
        LookManifest(
            id = "gold_kv",
            lutAssetPath = "filmpacks/luts/gold_kv.lut5",
            contrast = 1.05f, saturation = 1.05f, shadowLift = 0.016f, warmthShift = 0.08f,
            halation = HalationConfig(enabled = true, linearThreshold = 0.95f, radiusNorm = 0.016f, strength = 0.30f, tintR = 1.0f, tintG = 0.36f, tintB = 0.12f),
            grain = GrainConfig(sizeNorm = 1.18f, intensity = 0.18f, shadowWeight = 0.70f, chromaGrain = 0.12f),
            optics = OpticsConfig(vignetteStrength = 0.16f, vignetteMidpoint = 0.67f)
        ),
        LookManifest(
            id = "pastel_pf",
            lutAssetPath = "filmpacks/luts/pastel_pf.lut5",
            contrast = 0.96f, saturation = 0.94f, shadowLift = 0.035f, warmthShift = 0.02f,
            halation = HalationConfig(enabled = true, linearThreshold = 0.98f, radiusNorm = 0.016f, strength = 0.22f, tintR = 1.0f, tintG = 0.55f, tintB = 0.45f),
            grain = GrainConfig(sizeNorm = 1.10f, intensity = 0.14f, shadowWeight = 0.65f, chromaGrain = 0.10f),
            optics = OpticsConfig(vignetteStrength = 0.10f, vignetteMidpoint = 0.72f)
        ),
        LookManifest(
            id = "pure_raw",
            lutAssetPath = "filmpacks/luts/pure_raw.lut5",
            contrast = 1.02f, saturation = 1.00f, shadowLift = 0.0f, warmthShift = 0.0f,
            halation = HalationConfig(enabled = false),
            grain = GrainConfig(sizeNorm = 1.00f, intensity = 0.05f, shadowWeight = 0.50f, chromaGrain = 0.04f),
            optics = OpticsConfig(vignetteStrength = 0.06f, vignetteMidpoint = 0.75f)
        ),

        // --- Medium Format & Instant (5) ---
        LookManifest(
            id = "medium_66",
            lutAssetPath = "filmpacks/luts/medium_66.lut5",
            contrast = 1.04f, saturation = 1.01f, shadowLift = 0.015f, warmthShift = 0.03f,
            halation = HalationConfig(enabled = true, linearThreshold = 0.98f, radiusNorm = 0.015f, strength = 0.24f),
            grain = GrainConfig(sizeNorm = 0.95f, intensity = 0.15f, shadowWeight = 0.66f, chromaGrain = 0.10f),
            optics = OpticsConfig(vignetteStrength = 0.18f, vignetteMidpoint = 0.66f)
        ),
        LookManifest(
            id = "toy_pincush",
            lutAssetPath = "filmpacks/luts/toy_pincush.lut5",
            contrast = 1.14f, saturation = 1.08f, shadowLift = 0.028f, warmthShift = 0.04f,
            halation = HalationConfig(enabled = true, linearThreshold = 0.88f, radiusNorm = 0.024f, strength = 0.36f, tintR = 1.0f, tintG = 0.32f, tintB = 0.14f),
            grain = GrainConfig(sizeNorm = 1.50f, intensity = 0.30f, shadowWeight = 0.78f, chromaGrain = 0.20f),
            optics = OpticsConfig(pincushionK1 = 0.16f, edgeBlurStrength = 0.42f, vignetteStrength = 0.46f, vignetteMidpoint = 0.50f)
        ),
        LookManifest(
            id = "studio_67",
            lutAssetPath = "filmpacks/luts/studio_67.lut5",
            contrast = 1.03f, saturation = 0.98f, shadowLift = 0.018f, warmthShift = 0.035f,
            halation = HalationConfig(enabled = true, linearThreshold = 1.00f, radiusNorm = 0.014f, strength = 0.20f),
            grain = GrainConfig(sizeNorm = 0.92f, intensity = 0.13f, shadowWeight = 0.62f, chromaGrain = 0.09f),
            optics = OpticsConfig(vignetteStrength = 0.14f, vignetteMidpoint = 0.68f)
        ),
        LookManifest(
            id = "instant_classic",
            lutAssetPath = "filmpacks/luts/instant_classic.lut5",
            contrast = 0.95f, saturation = 0.88f, shadowLift = 0.055f, warmthShift = 0.03f,
            halation = HalationConfig(enabled = true, linearThreshold = 0.92f, radiusNorm = 0.022f, strength = 0.26f, tintR = 0.96f, tintG = 0.88f, tintB = 0.76f),
            grain = GrainConfig(sizeNorm = 1.28f, intensity = 0.20f, shadowWeight = 0.65f, chromaGrain = 0.16f),
            optics = OpticsConfig(edgeBlurStrength = 0.18f, vignetteStrength = 0.22f, vignetteMidpoint = 0.60f),
            borderStyle = BorderStyle.INSTANT_SQUARE_CREAM
        ),
        LookManifest(
            id = "instant_wide",
            lutAssetPath = "filmpacks/luts/instant_wide.lut5",
            contrast = 0.98f, saturation = 0.94f, shadowLift = 0.042f, warmthShift = -0.01f,
            halation = HalationConfig(enabled = true, linearThreshold = 0.95f, radiusNorm = 0.018f, strength = 0.20f, tintR = 0.95f, tintG = 0.95f, tintB = 1.0f),
            grain = GrainConfig(sizeNorm = 1.18f, intensity = 0.17f, shadowWeight = 0.64f, chromaGrain = 0.12f),
            optics = OpticsConfig(edgeBlurStrength = 0.10f, vignetteStrength = 0.16f, vignetteMidpoint = 0.64f),
            borderStyle = BorderStyle.INSTANT_WIDE_WHITE
        ),

        // --- Half-Frame Diptych (1) ---
        LookManifest(
            id = "half_frame",
            lutAssetPath = "filmpacks/luts/half_frame.lut5",
            contrast = 1.07f, saturation = 1.03f, shadowLift = 0.020f, warmthShift = 0.04f,
            halation = HalationConfig(enabled = true, linearThreshold = 0.93f, radiusNorm = 0.019f, strength = 0.34f),
            grain = GrainConfig(sizeNorm = 1.48f, intensity = 0.30f, shadowWeight = 0.78f, chromaGrain = 0.18f),
            optics = OpticsConfig(vignetteStrength = 0.24f, vignetteMidpoint = 0.62f)
        ),

        // --- Liit-Inspired Glow & Mist Film Series (6) ---
        LookManifest(
            id = "glow_400",
            lutAssetPath = "filmpacks/luts/glow_400.lut5",
            contrast = 1.04f, saturation = 1.05f, shadowLift = 0.014f, warmthShift = 0.06f,
            halation = HalationConfig(enabled = true, linearThreshold = 0.78f, radiusNorm = 0.024f, strength = 0.48f, tintR = 1.0f, tintG = 0.34f, tintB = 0.10f),
            grain = GrainConfig(sizeNorm = 1.22f, intensity = 0.20f, shadowWeight = 0.70f, chromaGrain = 0.14f),
            optics = OpticsConfig(vignetteStrength = 0.18f, vignetteMidpoint = 0.66f),
            defaultMistMode = MistMode.BLACK_MIST_14,
            defaultGlowIntensity = 0.56f
        ),
        LookManifest(
            id = "mist_portra",
            lutAssetPath = "filmpacks/luts/mist_portra.lut5",
            contrast = 1.00f, saturation = 0.99f, shadowLift = 0.018f, warmthShift = 0.04f,
            halation = HalationConfig(enabled = true, linearThreshold = 0.84f, radiusNorm = 0.020f, strength = 0.26f, tintR = 1.0f, tintG = 0.52f, tintB = 0.38f),
            grain = GrainConfig(sizeNorm = 1.12f, intensity = 0.16f, shadowWeight = 0.64f, chromaGrain = 0.10f),
            optics = OpticsConfig(vignetteStrength = 0.14f, vignetteMidpoint = 0.70f),
            defaultMistMode = MistMode.WHITE_MIST,
            defaultGlowIntensity = 0.58f
        ),
        LookManifest(
            id = "neon_mist",
            lutAssetPath = "filmpacks/luts/neon_mist.lut5",
            contrast = 1.12f, saturation = 1.09f, shadowLift = 0.012f, warmthShift = -0.06f,
            halation = HalationConfig(enabled = true, linearThreshold = 0.66f, radiusNorm = 0.028f, strength = 0.78f, tintR = 1.0f, tintG = 0.20f, tintB = 0.07f),
            grain = GrainConfig(sizeNorm = 1.32f, intensity = 0.24f, shadowWeight = 0.76f, chromaGrain = 0.16f),
            optics = OpticsConfig(vignetteStrength = 0.24f, vignetteMidpoint = 0.62f),
            defaultMistMode = MistMode.BLACK_MIST_12,
            defaultGlowIntensity = 0.72f
        ),
        LookManifest(
            id = "kfsf_fade",
            lutAssetPath = "filmpacks/luts/kfsf_fade.lut5",
            contrast = 1.01f, saturation = 0.93f, shadowLift = 0.028f, warmthShift = 0.02f,
            halation = HalationConfig(enabled = true, linearThreshold = 0.84f, radiusNorm = 0.019f, strength = 0.28f, tintR = 1.0f, tintG = 0.38f, tintB = 0.16f),
            grain = GrainConfig(sizeNorm = 1.28f, intensity = 0.24f, shadowWeight = 0.74f, chromaGrain = 0.14f),
            optics = OpticsConfig(vignetteStrength = 0.20f, vignetteMidpoint = 0.64f),
            defaultMistMode = MistMode.BLACK_MIST_14,
            defaultGlowIntensity = 0.44f,
            defaultDustIntensity = 0.16f
        ),
        LookManifest(
            id = "velvet_dream",
            lutAssetPath = "filmpacks/luts/velvet_dream.lut5",
            contrast = 0.99f, saturation = 0.99f, shadowLift = 0.024f, warmthShift = 0.05f,
            halation = HalationConfig(enabled = true, linearThreshold = 0.74f, radiusNorm = 0.026f, strength = 0.42f, tintR = 1.0f, tintG = 0.44f, tintB = 0.36f),
            grain = GrainConfig(sizeNorm = 1.18f, intensity = 0.18f, shadowWeight = 0.66f, chromaGrain = 0.12f),
            optics = OpticsConfig(edgeBlurStrength = 0.05f, vignetteStrength = 0.16f, vignetteMidpoint = 0.68f),
            defaultMistMode = MistMode.DREAM_GLOW,
            defaultGlowIntensity = 0.74f,
            defaultDustIntensity = 0.12f
        ),
        LookManifest(
            id = "noir_mist",
            lutAssetPath = "filmpacks/luts/noir_mist.lut5",
            contrast = 1.18f, saturation = 0.0f, shadowLift = 0.012f,
            halation = HalationConfig(enabled = true, linearThreshold = 0.78f, radiusNorm = 0.024f, strength = 0.42f, tintR = 0.98f, tintG = 0.98f, tintB = 1.0f),
            grain = GrainConfig(sizeNorm = 1.30f, intensity = 0.26f, shadowWeight = 0.76f, chromaGrain = 0.0f),
            optics = OpticsConfig(vignetteStrength = 0.26f, vignetteMidpoint = 0.62f),
            defaultMistMode = MistMode.BLACK_MIST_12,
            defaultGlowIntensity = 0.68f
        )
    ).associateBy { it.id }

    val cameras: List<CameraProfile> = listOf(
        // 35mm & Disposable
        CameraProfile(id = "solaris_35", displayName = "CPM35", shortBadge = "CPM35", tagline = "Warm everyday 35mm negative with golden highlights and light halation", family = CameraFamily.FILM_35MM, lookManifestId = "solaris_35", aspectRatio = AspectRatioSpec.RATIO_3_2, defaultTimestampEnabled = true, swatchPrimaryHex = 0xFFE08C3E, swatchSecondaryHex = 0xFF2B241D, swatchAccentHex = 0xFFF7DEC0),
        CameraProfile(id = "velvet_u", displayName = "Classic U", shortBadge = "CLU", tagline = "Neutral daylight 35mm stock with clean greens and natural skin tones", family = CameraFamily.FILM_35MM, lookManifestId = "velvet_u", aspectRatio = AspectRatioSpec.RATIO_3_2, swatchPrimaryHex = 0xFF5D9E8F, swatchSecondaryHex = 0xFF1D2426, swatchAccentHex = 0xFFE5ECEB),
        CameraProfile(id = "pocket_fun", displayName = "D FunS", shortBadge = "FunS", tagline = "Disposable flash look with heavy grain, teal shadows, and date stamp", family = CameraFamily.FILM_35MM, lookManifestId = "pocket_fun", aspectRatio = AspectRatioSpec.RATIO_3_2, defaultTimestampEnabled = true, swatchPrimaryHex = 0xFFE6A532, swatchSecondaryHex = 0xFF1C2024, swatchAccentHex = 0xFFFFD868),
        CameraProfile(id = "amber_classic", displayName = "D Classic", shortBadge = "DCL", tagline = "90s consumer print film with warm amber mids and soft green shadows", family = CameraFamily.FILM_35MM, lookManifestId = "amber_classic", aspectRatio = AspectRatioSpec.RATIO_3_2, defaultTimestampEnabled = true, swatchPrimaryHex = 0xFFC78A47, swatchSecondaryHex = 0xFF212B26, swatchAccentHex = 0xFFEDE0C8),
        CameraProfile(id = "cine_800t", displayName = "CT2F", shortBadge = "CT2F", tagline = "Tungsten 800T night stock with cyan shadows and red-orange halation", family = CameraFamily.FILM_35MM, lookManifestId = "cine_800t", aspectRatio = AspectRatioSpec.RATIO_3_2, swatchPrimaryHex = 0xFFE05232, swatchSecondaryHex = 0xFF12232B, swatchAccentHex = 0xFF72C3D1),
        CameraProfile(id = "sprocket_135", displayName = "135 NE", shortBadge = "135NE", tagline = "35mm negative with a toggleable black sprocket filmstrip border", family = CameraFamily.FILM_35MM, lookManifestId = "sprocket_135", aspectRatio = AspectRatioSpec.RATIO_3_2, swatchPrimaryHex = 0xFFD49246, swatchSecondaryHex = 0xFF121212, swatchAccentHex = 0xFFE6C896),
        CameraProfile(id = "chrome_slide", displayName = "135 SR", shortBadge = "135SR", tagline = "E-6 slide film with strong saturation and deep shadow contrast", family = CameraFamily.FILM_35MM, lookManifestId = "chrome_slide", aspectRatio = AspectRatioSpec.RATIO_3_2, swatchPrimaryHex = 0xFFE8C838, swatchSecondaryHex = 0xFF1C2026, swatchAccentHex = 0xFFF7E078),
        CameraProfile(id = "quartz_400", displayName = "NT16", shortBadge = "NT16", tagline = "Cool-shadow 400-speed street film with tight highlights", family = CameraFamily.FILM_35MM, lookManifestId = "quartz_400", aspectRatio = AspectRatioSpec.RATIO_3_2, swatchPrimaryHex = 0xFF6B8DA8, swatchSecondaryHex = 0xFF1A2029, swatchAccentHex = 0xFFDDE5EE),
        CameraProfile(id = "mono_400", displayName = "GR F", shortBadge = "GR F", tagline = "High-contrast black-and-white street film with deep blacks", family = CameraFamily.FILM_35MM, lookManifestId = "mono_400", aspectRatio = AspectRatioSpec.RATIO_3_2, swatchPrimaryHex = 0xFFD6D6D6, swatchSecondaryHex = 0xFF161616, swatchAccentHex = 0xFF8C8C8C),
        CameraProfile(id = "crimson_ir", displayName = "IR", shortBadge = "IR", tagline = "False-color infrared shifting green foliage toward red and magenta", family = CameraFamily.FILM_35MM, lookManifestId = "crimson_ir", aspectRatio = AspectRatioSpec.RATIO_3_2, swatchPrimaryHex = 0xFFD93855, swatchSecondaryHex = 0xFF29141E, swatchAccentHex = 0xFFFF96A8),

        // Digital & RAW "R"
        CameraProfile(id = "ccd_2004", displayName = "CCD R", shortBadge = "CCD R", tagline = "Early-2000s compact CCD color with cyan skies and flash bloom", family = CameraFamily.DIGITAL_RAW_R, lookManifestId = "ccd_2004", aspectRatio = AspectRatioSpec.RATIO_4_3, defaultTimestampEnabled = true, swatchPrimaryHex = 0xFFD94A3E, swatchSecondaryHex = 0xFF262A30, swatchAccentHex = 0xFFEAECEF),
        CameraProfile(id = "chrome_fx", displayName = "FXN R", shortBadge = "FXN R", tagline = "Muted reds and cool documentary shadows", family = CameraFamily.DIGITAL_RAW_R, lookManifestId = "chrome_fx", aspectRatio = AspectRatioSpec.RATIO_3_2, defaultSaveDng = true, swatchPrimaryHex = 0xFF7B9489, swatchSecondaryHex = 0xFF1D2221, swatchAccentHex = 0xFFD6C9B4),
        CameraProfile(id = "street_grd", displayName = "GRD R", shortBadge = "GRD R", tagline = "High-contrast street digital look without OEM oversharpening", family = CameraFamily.DIGITAL_RAW_R, lookManifestId = "street_grd", aspectRatio = AspectRatioSpec.RATIO_3_2, defaultSaveDng = true, swatchPrimaryHex = 0xFF9EA6AD, swatchSecondaryHex = 0xFF181A1C, swatchAccentHex = 0xFFE4E7EA),
        CameraProfile(id = "velvia_fq", displayName = "FQS R", shortBadge = "FQS R", tagline = "Saturated landscape colors with deep blues and greens", family = CameraFamily.DIGITAL_RAW_R, lookManifestId = "velvia_fq", aspectRatio = AspectRatioSpec.RATIO_3_2, swatchPrimaryHex = 0xFF3E9C6F, swatchSecondaryHex = 0xFF142620, swatchAccentHex = 0xFF7AD6A7),
        CameraProfile(id = "cine_om", displayName = "OFM", shortBadge = "OFM", tagline = "Cinema linear RAW profile with gentle highlight roll-off", family = CameraFamily.DIGITAL_RAW_R, lookManifestId = "cine_om", aspectRatio = AspectRatioSpec.RATIO_3_2, defaultSaveDng = true, swatchPrimaryHex = 0xFFD96A3B, swatchSecondaryHex = 0xFF1F1B18, swatchAccentHex = 0xFFF2C9A0),
        CameraProfile(id = "gold_kv", displayName = "KV88", shortBadge = "KV88", tagline = "Warm golden-hour profile with amber midtones", family = CameraFamily.DIGITAL_RAW_R, lookManifestId = "gold_kv", aspectRatio = AspectRatioSpec.RATIO_3_2, swatchPrimaryHex = 0xFFE5AE49, swatchSecondaryHex = 0xFF292216, swatchAccentHex = 0xFFFFE5A8),
        CameraProfile(id = "pastel_pf", displayName = "PF", shortBadge = "PF", tagline = "Bright pastel portrait profile with lifted shadows", family = CameraFamily.DIGITAL_RAW_R, lookManifestId = "pastel_pf", aspectRatio = AspectRatioSpec.RATIO_3_2, swatchPrimaryHex = 0xFFE3A6A1, swatchSecondaryHex = 0xFF2B2526, swatchAccentHex = 0xFFF7E4E1),
        CameraProfile(id = "pure_raw", displayName = "Pure R", shortBadge = "PURE", tagline = "Unsharpened HDR+ linear negative with neutral sensor color", family = CameraFamily.DIGITAL_RAW_R, lookManifestId = "pure_raw", aspectRatio = AspectRatioSpec.RATIO_4_3, defaultSaveDng = true, swatchPrimaryHex = 0xFFB8B8B8, swatchSecondaryHex = 0xFF1A1A1A, swatchAccentHex = 0xFFFFFFFF),

        // Medium Format & Instant
        CameraProfile(id = "instant_wide", displayName = "Inst C", shortBadge = "InstC", tagline = "Instant print with pastel fade and toggleable white border", family = CameraFamily.MEDIUM_INSTANT, lookManifestId = "instant_wide", aspectRatio = AspectRatioSpec.RATIO_4_3, swatchPrimaryHex = 0xFFF2F0EB, swatchSecondaryHex = 0xFF242629, swatchAccentHex = 0xFF89B0D6),
        CameraProfile(id = "instant_classic", displayName = "Inst SQC", shortBadge = "SQC", tagline = "Square instant print with toggleable cream paper frame", family = CameraFamily.MEDIUM_INSTANT, lookManifestId = "instant_classic", aspectRatio = AspectRatioSpec.RATIO_1_1, swatchPrimaryHex = 0xFFE8E2D5, swatchSecondaryHex = 0xFF2B2A26, swatchAccentHex = 0xFF8EB8AD),
        CameraProfile(id = "studio_67", displayName = "S 67", shortBadge = "S 67", tagline = "6x7 portrait medium format with warm skin tones and soft shadows", family = CameraFamily.MEDIUM_INSTANT, lookManifestId = "studio_67", aspectRatio = AspectRatioSpec.RATIO_6_7, swatchPrimaryHex = 0xFFD6A87C, swatchSecondaryHex = 0xFF241F1C, swatchAccentHex = 0xFFF5E6D6),
        CameraProfile(id = "toy_pincush", displayName = "Hoga", shortBadge = "Hoga", tagline = "Toy plastic lens with pincushion distortion, edge blur, and vignette", family = CameraFamily.MEDIUM_INSTANT, lookManifestId = "toy_pincush", aspectRatio = AspectRatioSpec.RATIO_1_1, swatchPrimaryHex = 0xFFBA6E52, swatchSecondaryHex = 0xFF211817, swatchAccentHex = 0xFFEBC9B0),
        CameraProfile(id = "medium_66", displayName = "DQS", shortBadge = "DQS", tagline = "Square 120 medium-format negative with smooth tonal roll-off", family = CameraFamily.MEDIUM_INSTANT, lookManifestId = "medium_66", aspectRatio = AspectRatioSpec.RATIO_1_1, swatchPrimaryHex = 0xFFC29B6B, swatchSecondaryHex = 0xFF211E1A, swatchAccentHex = 0xFFEDE2D1),

        // Half-Frame Diptych
        CameraProfile(id = "half_frame", displayName = "D Half", shortBadge = "Half", tagline = "Captures two sequential frames and stitches them side by side", family = CameraFamily.HALF_FRAME, lookManifestId = "half_frame", aspectRatio = AspectRatioSpec.RATIO_4_3, shootingMode = ShootingMode.HALF_FRAME_DIPTYCH, swatchPrimaryHex = 0xFFD98445, swatchSecondaryHex = 0xFF1F1C19, swatchAccentHex = 0xFFF5D8B3),

        // Glow & Mist
        CameraProfile(id = "glow_400", displayName = "Glow 400", shortBadge = "GLOW", tagline = "Warm 400 stock paired with Black Pro-Mist 1/4 bloom and halation", family = CameraFamily.GLOW_DREAM, lookManifestId = "glow_400", aspectRatio = AspectRatioSpec.RATIO_3_2, swatchPrimaryHex = 0xFFF2AD52, swatchSecondaryHex = 0xFF281F18, swatchAccentHex = 0xFFFFE7C2),
        CameraProfile(id = "mist_portra", displayName = "Mist P", shortBadge = "MIST", tagline = "Soft portrait negative with White Mist diffusion", family = CameraFamily.GLOW_DREAM, lookManifestId = "mist_portra", aspectRatio = AspectRatioSpec.RATIO_3_2, swatchPrimaryHex = 0xFFE8B4A0, swatchSecondaryHex = 0xFF292220, swatchAccentHex = 0xFFFDF0EA),
        CameraProfile(id = "neon_mist", displayName = "Neon Mist", shortBadge = "NEON", tagline = "Night-street stock with Black Mist 1/2 glow and red streetlight halation", family = CameraFamily.GLOW_DREAM, lookManifestId = "neon_mist", aspectRatio = AspectRatioSpec.RATIO_3_2, swatchPrimaryHex = 0xFFFF4D3D, swatchSecondaryHex = 0xFF101F28, swatchAccentHex = 0xFF7AD6E6),
        CameraProfile(id = "kfsf_fade", displayName = "KFS", shortBadge = "KFS", tagline = "Muted green film fade with matte blacks, light mist, and dust", family = CameraFamily.GLOW_DREAM, lookManifestId = "kfsf_fade", aspectRatio = AspectRatioSpec.RATIO_3_2, swatchPrimaryHex = 0xFF7BA38E, swatchSecondaryHex = 0xFF1D2421, swatchAccentHex = 0xFFE3E8DF),
        CameraProfile(id = "velvet_dream", displayName = "Dream", shortBadge = "DRM", tagline = "Soft Orton highlight glow with warm rose tint and lifted shadows", family = CameraFamily.GLOW_DREAM, lookManifestId = "velvet_dream", aspectRatio = AspectRatioSpec.RATIO_3_2, swatchPrimaryHex = 0xFFE697A8, swatchSecondaryHex = 0xFF261E22, swatchAccentHex = 0xFFFBE6EC),
        CameraProfile(id = "noir_mist", displayName = "Noir Mist", shortBadge = "NOIR", tagline = "Black-and-white stock with Black Mist 1/2 highlight halos", family = CameraFamily.GLOW_DREAM, lookManifestId = "noir_mist", aspectRatio = AspectRatioSpec.RATIO_3_2, swatchPrimaryHex = 0xFFE4E4E8, swatchSecondaryHex = 0xFF141416, swatchAccentHex = 0xFF9C9CA4)
    )

    fun lookFor(profile: CameraProfile): LookManifest =
        looks[profile.lookManifestId] ?: looks.values.first()

    fun cameraById(id: String): CameraProfile =
        cameras.firstOrNull { it.id == id } ?: cameras.first()
}
