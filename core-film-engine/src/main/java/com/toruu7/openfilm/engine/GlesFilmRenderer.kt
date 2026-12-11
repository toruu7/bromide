package com.toruu7.openfilm.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.opengl.GLES30
import android.opengl.GLES32
import android.opengl.GLUtils
import android.os.SystemClock
import android.util.Log
import com.toruu7.openfilm.contract.CaptureOrientationMetadata
import com.toruu7.openfilm.contract.CapturedNegative
import com.toruu7.openfilm.contract.PixelBufferFormat
import com.toruu7.openfilm.filmpack.AccessoryState
import com.toruu7.openfilm.filmpack.AspectRatioSpec
import com.toruu7.openfilm.filmpack.BorderStyle
import com.toruu7.openfilm.filmpack.BuiltInCameraCatalog
import com.toruu7.openfilm.filmpack.CameraProfile
import com.toruu7.openfilm.filmpack.CubeLutParser
import com.toruu7.openfilm.filmpack.DarkroomAdjustments
import com.toruu7.openfilm.filmpack.DoubleExposureBlend
import com.toruu7.openfilm.filmpack.FisheyeMode
import com.toruu7.openfilm.filmpack.FlashGelColor
import com.toruu7.openfilm.filmpack.LookManifest
import com.toruu7.openfilm.filmpack.MistMode
import com.toruu7.openfilm.filmpack.ParsedLut3D
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.Calendar
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

data class FilmRenderOutput(
    val bitmap: Bitmap,
    val renderDurationMs: Long,
    val outputWidth: Int,
    val outputHeight: Int,
    /**
     * Optional Ultra HDR gain map (same aspect as [bitmap], lower resolution). Each channel holds
     * log2(gain) / log2([GlesFilmRenderer.GAIN_MAP_MAX_RATIO]); borders carry gain 1 (value 0).
     */
    val gainMap: Bitmap? = null
)

/**
 * Pure OpenGL ES 3.2 GPU film renderer with ZERO Camera2 or UI dependencies.
 * Executes all stages serially inside a single EGL context, managing pooled RGBA16F FBOs cleanly.
 */
class GlesFilmRenderer(
    private val context: Context
) : AutoCloseable {

    companion object {
        private const val TAG = "OpenFilmGles"
        private const val MAGIC_OF16 = 0x3631464F
        private const val MAGIC_OF08 = 0x3830464F
        const val MAX_OUTPUT_LONG_EDGE = 3600
        /** Pass as maxOutputLongEdge to render at the full sensor resolution (up to the GPU limit). */
        const val FULL_RESOLUTION = 0
        /** Highest highlight boost the gain map can encode, as a linear ratio over SDR. */
        const val GAIN_MAP_MAX_RATIO = 4f
        private const val GAIN_MAP_DOWNSCALE = 4
        private val UNIT_DOMAIN_MIN = floatArrayOf(0f, 0f, 0f)
        private val UNIT_DOMAIN_MAX = floatArrayOf(1f, 1f, 1f)
    }

    private val egl = EglOffscreenContext()
    private var initialized = false
    private var progIdt = 0
    private var progOptics = 0
    private var progBright = 0
    private var progKawaseDown = 0
    private var progKawaseUp = 0
    private var progStar = 0
    private var progFinish = 0
    private var dummyTex = 0
    private var dummy3dTex = 0
    private var dummyVao = 0

    private val lutCacheDir = File(context.cacheDir, "lut_bin_cache").apply { mkdirs() }
    private val lutMemCache = LinkedHashMap<String, ParsedLut3D>(10, 0.75f, true)
    private val uniformLocCache = HashMap<Int, HashMap<String, Int>>(8)

    // Reusable GPU caches for interactive Darkroom scrubbing (owned by this EGL context, freed in close())
    private var cachedSrcKey: String? = null
    private var cachedSrcTexId: Int = 0
    private var cachedLutRef: ParsedLut3D? = null
    private var cachedLutTexId: Int = 0
    private var cachedReadbackBuf: ByteBuffer? = null
    private data class TargetKey(val w: Int, val h: Int, val fp16: Boolean)
    private val targetPool = HashMap<TargetKey, ArrayDeque<RenderTarget>>()
    private var pooledTargetCount: Int = 0
    private val maxPooledTargets = 20
    private val maxPooledEdge = 1800

    fun ensureInitialized(): GpuCapabilityInfo {
        if (initialized) {
            egl.ensureCurrent()
            return egl.capabilities
        }
        val caps = egl.initialize()
        progIdt = linkProgram(GlslShaders.FULLSCREEN_VERT, GlslShaders.IDT_INGEST_FRAG)
        progOptics = linkProgram(GlslShaders.FULLSCREEN_VERT, GlslShaders.LINEAR_OPTICS_FRAG)
        progBright = linkProgram(GlslShaders.FULLSCREEN_VERT, GlslShaders.BRIGHT_EXTRACT_FRAG)
        progKawaseDown = linkProgram(GlslShaders.FULLSCREEN_VERT, GlslShaders.KAWASE_DOWN_FRAG)
        progKawaseUp = linkProgram(GlslShaders.FULLSCREEN_VERT, GlslShaders.KAWASE_UP_FRAG)
        progStar = linkProgram(GlslShaders.FULLSCREEN_VERT, GlslShaders.STAR_STREAKS_FRAG)
        progFinish = linkProgram(GlslShaders.FULLSCREEN_VERT, GlslShaders.SENSITOMETRY_AND_FINISH_FRAG)

        // 1x1 black dummy 2D + 1x1x1 dummy 3D textures to prevent Adreno unbound-sampler reads
        dummyTex = createDummy1x1Texture()
        dummy3dTex = createDummy1x1x1Texture3D()
        val vao = IntArray(1)
        GLES30.glGenVertexArrays(1, vao, 0)
        dummyVao = vao[0]
        initialized = true
        return caps
    }

    fun renderStill(
        primary: CapturedNegative,
        profile: CameraProfile,
        look: LookManifest,
        accessories: AccessoryState,
        secondExposure: CapturedNegative? = null,
        customLutPath: String? = null,
        maxOutputLongEdge: Int = MAX_OUTPUT_LONG_EDGE,
        wantGainMap: Boolean = false
    ): FilmRenderOutput {
        val t0 = SystemClock.elapsedRealtime()
        val caps = ensureInitialized()
        val normAcc = accessories.normalizedFor(profile)
        val maxEdge = if (maxOutputLongEdge <= 0) caps.maxTextureSize else min(caps.maxTextureSize, maxOutputLongEdge)

        // Load the LUT before any GPU texture so a bad LUT cannot leak the negatives' textures.
        // An imported .cube that fails to parse falls back to the camera's own look.
        val customLut = customLutPath?.let { File(it) }?.takeIf { it.exists() }?.let { loadCustomLut(it) }
        val lut = customLut ?: loadLut(look)
        val lutTex = acquireCachedLut3DTexture(lut)

        val src1 = loadStagingTexture(primary)
        val src2 = try {
            secondExposure?.let { loadStagingTexture(it) }
        } catch (t: Throwable) {
            deleteTexture(src1.texId)
            throw t
        }

        val (outW, outH, aspectCrop) = computeOutputDimensionsAndCrop(
            srcW = src1.width,
            srcH = src1.height,
            orientation = primary.orientation,
            aspectRatio = profile.aspectRatio,
            maxTex = maxEdge,
            digitalCropFactor = normAcc.digitalCropFactor
        )
        // Downscaling a 50 MP negative to 3600 px with plain bilinear sampling aliases fine detail
        enableMipmapsIfMinifying(src1, maxOf(outW, outH))
        src2?.let { enableMipmapsIfMinifying(it, maxOf(outW, outH)) }

        val useFp16 = caps.supportsRgba16fFbo
        val texA = acquireRenderTarget(outW, outH, useFp16)
        val texB = acquireRenderTarget(outW, outH, useFp16)
        val finalTarget = acquireRenderTarget(outW, outH, fp16 = false)
        val gainTarget = if (wantGainMap) acquireRenderTarget(outW, outH, fp16 = false) else null

        // Resolve combined Mist / Optical Glow (in-camera filter overrides look default)
        val effectiveMistMode = if (normAcc.mistMode != MistMode.NONE) normAcc.mistMode else look.defaultMistMode
        val effectiveGlowStrength = when {
            normAcc.mistMode != MistMode.NONE -> (normAcc.glowIntensity * 1.15f).coerceIn(0f, 1.35f)
            look.defaultMistMode != MistMode.NONE -> look.defaultGlowIntensity
            else -> 0f
        }
        val effectiveHalationStrength = (
            (if (look.halation.enabled) look.halation.strength else 0f) + normAcc.halationBoost
        ).coerceIn(0f, 1.5f)
        val effectiveDust = maxOf(look.defaultDustIntensity, normAcc.dustScratchesIntensity).coerceIn(0f, 1f)

        val starTarget = if (normAcc.starEnabled) {
            acquireRenderTarget(maxOf(16, outW / 4), maxOf(16, outH / 4), useFp16)
        } else null
        var halationResultTarget: RenderTarget? = null
        var glowResultTarget: RenderTarget? = null

        try {
            GLES30.glBindVertexArray(dummyVao)
            GLES30.glDisable(GLES30.GL_DEPTH_TEST)
            GLES30.glDisable(GLES30.GL_BLEND)

            // --- PASS 0: IDT Ingest + Orientation + Crop + Optional Double Exposure ---
            bindTarget(texA)
            GLES30.glUseProgram(progIdt)
            bindTex2D(0, src1.texId, progIdt, "uPrimaryTex")
            bindTex2D(1, src2?.texId ?: dummyTex, progIdt, "uSecondTex")
            setUniform1i(progIdt, "uIsDisplayReferred", if (primary.isDisplayReferred) 1 else 0)
            setUniform1i(progIdt, "uRotationQuad", ((primary.orientation.uprightRotationDegrees / 90) % 4 + 4) % 4)
            setUniform1i(progIdt, "uFrontMirror", if (primary.orientation.isFrontMirrored) 1 else 0)
            setUniform4f(
                progIdt, "uSensorCrop",
                primary.orientation.cropLeftNorm, primary.orientation.cropTopNorm,
                primary.orientation.cropRightNorm, primary.orientation.cropBottomNorm
            )
            setUniform4f(progIdt, "uAspectCrop", aspectCrop[0], aspectCrop[1], aspectCrop[2], aspectCrop[3])
            setUniform1f(progIdt, "uExposureScale", 1.0f)
            setUniform1f(progIdt, "uWarmthShift", look.warmthShift)
            setUniform1f(progIdt, "uTintShift", 0f)
            setUniform1f(progIdt, "uHighlights", 0f)
            setUniform1f(progIdt, "uShadows", 0f)
            setUniform1f(progIdt, "uSdrIdtMix", 1.0f)
            setUniform1i(progIdt, "uHasSecondFrame", if (src2 != null) 1 else 0)
            setUniform1i(
                progIdt, "uDoubleExpMode",
                when (normAcc.doubleExposureBlend) {
                    DoubleExposureBlend.SCREEN -> 0
                    DoubleExposureBlend.ADDITIVE -> 1
                    DoubleExposureBlend.LIGHTEN -> 2
                }
            )
            setUniform1i(progIdt, "uSecondDisplayReferred", if (secondExposure?.isDisplayReferred == true) 1 else 0)
            if (secondExposure != null && src2 != null) {
                val (_, _, secAspectCrop) = computeOutputDimensionsAndCrop(
                    srcW = src2.width,
                    srcH = src2.height,
                    orientation = secondExposure.orientation,
                    aspectRatio = profile.aspectRatio,
                    maxTex = maxEdge,
                    digitalCropFactor = normAcc.digitalCropFactor
                )
                setUniform1i(progIdt, "uSecondRotationQuad", ((secondExposure.orientation.uprightRotationDegrees / 90) % 4 + 4) % 4)
                setUniform1i(progIdt, "uSecondFrontMirror", if (secondExposure.orientation.isFrontMirrored) 1 else 0)
                setUniform4f(
                    progIdt, "uSecondSensorCrop",
                    secondExposure.orientation.cropLeftNorm, secondExposure.orientation.cropTopNorm,
                    secondExposure.orientation.cropRightNorm, secondExposure.orientation.cropBottomNorm
                )
                setUniform4f(progIdt, "uSecondAspectCrop", secAspectCrop[0], secAspectCrop[1], secAspectCrop[2], secAspectCrop[3])
            } else {
                setUniform1i(progIdt, "uSecondRotationQuad", 0)
                setUniform1i(progIdt, "uSecondFrontMirror", 0)
                setUniform4f(progIdt, "uSecondSensorCrop", 0f, 0f, 1f, 1f)
                setUniform4f(progIdt, "uSecondAspectCrop", 0f, 0f, 1f, 1f)
            }
            drawFullscreenTriangle()

            // --- PASS 1: Linear Optics (Fisheye / Pincushion / Edge Blur / Prism / Faux-IR / Vignette) ---
            bindTarget(texB)
            GLES30.glUseProgram(progOptics)
            bindTex2D(0, texA.texId, progOptics, "uLinearTex")
            setUniform2f(progOptics, "uResolution", outW.toFloat(), outH.toFloat())
            setUniform1i(
                progOptics, "uFisheyeMode",
                when (normAcc.fisheye) {
                    FisheyeMode.NONE -> 0
                    FisheyeMode.FULL_CIRCLE -> 1
                    FisheyeMode.WIDE_FULL -> 2
                }
            )
            setUniform1f(progOptics, "uPincushionK1", look.optics.pincushionK1)
            setUniform1f(progOptics, "uEdgeBlurStrength", look.optics.edgeBlurStrength)
            setUniform1i(progOptics, "uPrismEnabled", if (normAcc.prismEnabled) 1 else 0)
            setUniform1i(progOptics, "uFauxIrEnabled", if (look.optics.fauxIrFoliageSwap) 1 else 0)
            setUniform1f(progOptics, "uVignetteStrength", look.optics.vignetteStrength)
            setUniform1f(progOptics, "uVignetteMidpoint", look.optics.vignetteMidpoint)
            val clarity = when {
                look.optics.edgeBlurStrength >= 0.12f -> 0.0f
                look.optics.edgeBlurStrength >= 0.04f -> 0.12f
                else -> 0.26f
            }
            setUniform1f(progOptics, "uMicroClarity", clarity)
            drawFullscreenTriangle()

            // --- PASS 2a: Dual Kawase Cine Halation Mip Pyramid + Optional Star Diffraction ---
            if (effectiveHalationStrength > 0.001f || normAcc.starEnabled) {
                val halThreshold = if (normAcc.halationBoost > 0.05f) {
                    min(look.halation.linearThreshold, 0.76f)
                } else {
                    look.halation.linearThreshold
                }
                halationResultTarget = runKawasePyramid(
                    srcTexId = texB.texId,
                    baseW = outW,
                    baseH = outH,
                    threshold = halThreshold,
                    knee = 0.16f,
                    radiusScale = 1.05f,
                    levels = 5,
                    prevWeight = 0.36f,
                    upWeight = 0.78f,
                    chromaBoost = 1.15f,
                    useFp16 = useFp16,
                    starTarget = starTarget,
                    starRays = normAcc.starRays
                )
            }

            // --- PASS 2b: 6-Level Wide-Radius Optical Pro-Mist / Dream Glow Pyramid ---
            if (effectiveGlowStrength > 0.001f && effectiveMistMode != MistMode.NONE) {
                val (prevW, upW, radS, chromaB) = mistPyramidParams(effectiveMistMode)
                glowResultTarget = runKawasePyramid(
                    srcTexId = texB.texId,
                    baseW = outW,
                    baseH = outH,
                    threshold = effectiveMistMode.linearThreshold,
                    knee = effectiveMistMode.softKnee,
                    radiusScale = radS,
                    levels = 6,
                    prevWeight = prevW,
                    upWeight = upW,
                    chromaBoost = chromaB,
                    useFp16 = useFp16,
                    starTarget = null,
                    starRays = 4
                )
            }

            // --- PASS 3+4: Emulsion Composite (Glow + Halation + Star) -> Shaper -> 33³ 3D LUT -> Grain -> Dust -> Timestamp ---
            val seed = ((primary.captureTimestampMs % 100_000L) / 1000.0f) + 1.37f
            val leakStr = if (normAcc.lightLeakEnabled) maxOf(0.45f, look.defaultLightLeakStrength) else look.defaultLightLeakStrength
            val tsColor = runCatching { Color.parseColor(look.timestampDefaultHex) }.getOrDefault(0xFFFF6A1A.toInt())
            runFinishPass(
                finalTarget = finalTarget,
                linearTexId = texB.texId,
                halationTexId = if (effectiveHalationStrength > 0.001f) halationResultTarget?.texId ?: dummyTex else dummyTex,
                glowTexId = glowResultTarget?.texId ?: dummyTex,
                starTexId = starTarget?.texId ?: dummyTex,
                lutTexId = lutTex,
                lutSize = lut.size,
                hasLut = true,
                // Imported .cube files expect display sRGB input, built-in looks the OpenFilm shaper
                lutInputSrgb = customLut != null,
                lutDomainMin = lut.domainMin,
                lutDomainMax = lut.domainMax,
                filterIntensity = 1.0f,
                outW = outW,
                outH = outH,
                gainTarget = gainTarget,
                glowMode = effectiveMistMode.ordinal,
                glowStrength = effectiveGlowStrength,
                glowVeilLift = effectiveMistMode.veilLift,
                glowTintR = effectiveMistMode.tintR,
                glowTintG = effectiveMistMode.tintG,
                glowTintB = effectiveMistMode.tintB,
                halationStrength = effectiveHalationStrength,
                halationTintR = look.halation.tintR,
                halationTintG = look.halation.tintG,
                halationTintB = look.halation.tintB,
                starStrength = if (normAcc.starEnabled) 0.65f else 0f,
                lightLeakStrength = leakStr,
                seed = seed,
                flashGel = normAcc.flashGel,
                ndEnabled = normAcc.ndEnabled,
                contrast = look.contrast,
                saturation = look.saturation,
                shadowLift = look.shadowLift,
                fade = 0f,
                grainIntensity = look.grain.intensity,
                grainSizeNorm = look.grain.sizeNorm,
                grainShadowWeight = look.grain.shadowWeight,
                chromaGrain = look.grain.chromaGrain,
                dustIntensity = effectiveDust,
                jitterEnabled = normAcc.jitterEnabled,
                timestampEnabled = normAcc.timestampEnabled,
                timestampMs = primary.captureTimestampMs,
                timestampColorInt = tsColor
            )

            // Read back RGBA8 final image cleanly (respect user Polaroid / 135 frame toggle!)
            val rawBmp = readFramebufferToBitmap(finalTarget)
            val activeBorder = if (normAcc.borderEnabled) look.borderStyle else BorderStyle.NONE
            val bordered = applyProceduralBorder(rawBmp, activeBorder, profile.shortBadge)
            if (bordered !== rawBmp) rawBmp.recycle()
            val gainMap = gainTarget?.let { target ->
                runCatching { buildGainMapBitmap(target, activeBorder, bordered.width, bordered.height) }
                    .onFailure { Log.w(TAG, "Gain map readback failed; saving SDR only", it) }
                    .getOrNull()
            }

            val duration = SystemClock.elapsedRealtime() - t0
            return FilmRenderOutput(
                bitmap = bordered,
                renderDurationMs = duration,
                outputWidth = bordered.width,
                outputHeight = bordered.height,
                gainMap = gainMap
            )
        } finally {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glBindVertexArray(0)
            deleteTexture(src1.texId)
            src2?.let { deleteTexture(it.texId) }
            releaseRenderTarget(texA)
            releaseRenderTarget(texB)
            releaseRenderTarget(finalTarget)
            gainTarget?.let { releaseRenderTarget(it) }
            halationResultTarget?.let { releaseRenderTarget(it) }
            glowResultTarget?.let { releaseRenderTarget(it) }
            starTarget?.let { releaseRenderTarget(it) }
        }
    }

    /**
     * Reads the gain map written by the finish pass, places it where the photo sits inside the
     * border (the border itself gets gain 1) and downsamples it; gain maps are smooth by nature.
     */
    private fun buildGainMapBitmap(target: RenderTarget, border: BorderStyle, outW: Int, outH: Int): Bitmap {
        val raw = readFramebufferToBitmap(target)
        val placed = if (raw.width == outW && raw.height == outH) {
            raw
        } else {
            val (left, top) = borderImageOffset(border, raw.width, raw.height)
            Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888).also { padded ->
                val canvas = Canvas(padded)
                canvas.drawColor(Color.BLACK)
                canvas.drawBitmap(raw, left.toFloat(), top.toFloat(), null)
                raw.recycle()
            }
        }
        val scaled = Bitmap.createScaledBitmap(
            placed,
            maxOf(1, outW / GAIN_MAP_DOWNSCALE),
            maxOf(1, outH / GAIN_MAP_DOWNSCALE),
            true
        )
        if (scaled !== placed) placed.recycle()
        return scaled
    }

    private fun enableMipmapsIfMinifying(tex: LoadedTexture, outLongEdge: Int) {
        if (maxOf(tex.width, tex.height) < outLongEdge * 3 / 2) return
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex.texId)
        while (GLES30.glGetError() != GLES30.GL_NO_ERROR) { /* drain stale errors */ }
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        if (GLES30.glGetError() == GLES30.GL_NO_ERROR) {
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
        } else {
            Log.w(TAG, "Mipmap generation unsupported for ${tex.width}x${tex.height} negative; using bilinear")
        }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
    }

    /**
     * Liit-style interactive Darkroom renderer (used for both fast 1080p live preview scrubbing
     * and full-resolution export of Film Roll & imported Gallery photos).
     */
    fun renderDarkroom(
        sourceBitmap: Bitmap,
        adjustments: DarkroomAdjustments,
        badgeLabel: String = "OPENFILM",
        captureTimestampMs: Long? = null,
        reuseBitmap: Bitmap? = null,
        maxOutputLongEdge: Int = MAX_OUTPUT_LONG_EDGE
    ): FilmRenderOutput {
        val t0 = SystemClock.elapsedRealtime()
        val caps = ensureInitialized()
        val maxEdge = if (maxOutputLongEdge <= 0) caps.maxTextureSize else min(caps.maxTextureSize, maxOutputLongEdge)
        val scale = if (maxOf(sourceBitmap.width, sourceBitmap.height) > maxEdge) {
            maxEdge.toFloat() / maxOf(sourceBitmap.width, sourceBitmap.height).toFloat()
        } else 1f
        val outW = ((sourceBitmap.width * scale).roundToInt() and 1.inv()).coerceAtLeast(16)
        val outH = ((sourceBitmap.height * scale).roundToInt() and 1.inv()).coerceAtLeast(16)

        val srcTexId = acquireCachedDarkroomSourceTexture(sourceBitmap)
        val selectedLook = adjustments.filterId?.let { BuiltInCameraCatalog.looks[it] }
        val customLutFile = adjustments.customLutPath?.let { File(it) }?.takeIf { it.exists() }
        val parsedLut: ParsedLut3D? = when {
            customLutFile != null -> loadCustomLut(customLutFile)
            selectedLook != null -> loadLut(selectedLook)
            else -> null
        }
        val lutTexId = if (parsedLut != null) acquireCachedLut3DTexture(parsedLut) else 0
        val hasLut = parsedLut != null && adjustments.filterIntensity > 0.001f
        val isCustomLut = customLutFile != null && parsedLut != null

        val useFp16 = caps.supportsRgba16fFbo
        val texA = acquireRenderTarget(outW, outH, useFp16)
        val texB = acquireRenderTarget(outW, outH, useFp16)
        val finalTarget = acquireRenderTarget(outW, outH, fp16 = false)

        // Resolve Mist Glow (explicit mistMode, or default Black Mist 1/4 when Glow slider > 0, or selected look's default mist scaled by filterIntensity)
        val effectiveMist = when {
            adjustments.mistMode != MistMode.NONE -> adjustments.mistMode
            adjustments.glowIntensity > 0.01f -> MistMode.BLACK_MIST_14
            selectedLook != null && selectedLook.defaultMistMode != MistMode.NONE && adjustments.filterIntensity > 0.01f ->
                selectedLook.defaultMistMode
            else -> MistMode.NONE
        }
        val effectiveGlow = when {
            adjustments.glowIntensity > 0.01f -> (adjustments.glowIntensity * 1.25f).coerceIn(0f, 1.45f)
            adjustments.mistMode != MistMode.NONE -> adjustments.mistMode.defaultIntensity
            selectedLook != null && selectedLook.defaultGlowIntensity > 0.01f ->
                selectedLook.defaultGlowIntensity * adjustments.filterIntensity
            else -> 0f
        }
        val lookBaseHalation = if (selectedLook != null && selectedLook.halation.enabled) {
            selectedLook.halation.strength * adjustments.filterIntensity
        } else 0f
        val effectiveHalation = (lookBaseHalation + adjustments.halationStrength).coerceIn(0f, 1.6f)

        // Halation warmth tint: 0 = rose-pink, 0.5 = classic CineStill crimson-orange, 1.0 = warm amber gold
        val hw = adjustments.halationWarmth.coerceIn(0f, 1f)
        val haloTintR = 1.0f
        val haloTintG = if (hw < 0.5f) 0.36f - (0.5f - hw) * 0.24f else 0.24f + (hw - 0.5f) * 0.56f
        val haloTintB = if (hw < 0.5f) 0.12f + (0.5f - hw) * 0.62f else (0.12f - (hw - 0.5f) * 0.16f).coerceAtLeast(0.03f)

        var halationTarget: RenderTarget? = null
        var glowTarget: RenderTarget? = null

        try {
            GLES30.glBindVertexArray(dummyVao)
            GLES30.glDisable(GLES30.GL_DEPTH_TEST)
            GLES30.glDisable(GLES30.GL_BLEND)

            // PASS 0: Direct sRGB -> Linear + Exposure + Temp/Tint + Highlights/Shadows
            bindTarget(texA)
            GLES30.glUseProgram(progIdt)
            bindTex2D(0, srcTexId, progIdt, "uPrimaryTex")
            bindTex2D(1, dummyTex, progIdt, "uSecondTex")
            setUniform1i(progIdt, "uIsDisplayReferred", 1)
            setUniform1i(progIdt, "uRotationQuad", 0)
            setUniform1i(progIdt, "uFrontMirror", 0)
            setUniform4f(progIdt, "uSensorCrop", 0f, 0f, 1f, 1f)
            setUniform4f(progIdt, "uAspectCrop", 0f, 0f, 1f, 1f)
            setUniform1f(progIdt, "uExposureScale", 2.0.pow(adjustments.exposureEv.toDouble()).toFloat())
            val lookWarmth = (selectedLook?.warmthShift ?: 0f) * adjustments.filterIntensity
            setUniform1f(progIdt, "uWarmthShift", lookWarmth + adjustments.temperature * 0.55f)
            setUniform1f(progIdt, "uTintShift", adjustments.tint)
            setUniform1f(progIdt, "uHighlights", adjustments.highlights)
            setUniform1f(progIdt, "uShadows", adjustments.shadows)
            // Keep neutral Original 1:1 when no filter is active; smoothly blend scene headroom when a 3D LUT is active
            // Imported .cube LUTs take display sRGB, so they get the exact 1:1 inverse instead.
            setUniform1f(progIdt, "uSdrIdtMix", if (hasLut && !isCustomLut) adjustments.filterIntensity else 0f)
            setUniform1i(progIdt, "uHasSecondFrame", 0)
            setUniform1i(progIdt, "uDoubleExpMode", 0)
            setUniform1i(progIdt, "uSecondDisplayReferred", 0)
            setUniform1i(progIdt, "uSecondRotationQuad", 0)
            setUniform1i(progIdt, "uSecondFrontMirror", 0)
            setUniform4f(progIdt, "uSecondSensorCrop", 0f, 0f, 1f, 1f)
            setUniform4f(progIdt, "uSecondAspectCrop", 0f, 0f, 1f, 1f)
            drawFullscreenTriangle()

            // PASS 1: Linear Optics (Vignette, subtle look edge blur / faux-IR if selected)
            bindTarget(texB)
            GLES30.glUseProgram(progOptics)
            bindTex2D(0, texA.texId, progOptics, "uLinearTex")
            setUniform2f(progOptics, "uResolution", outW.toFloat(), outH.toFloat())
            setUniform1i(progOptics, "uFisheyeMode", 0)
            setUniform1f(progOptics, "uPincushionK1", (selectedLook?.optics?.pincushionK1 ?: 0f) * adjustments.filterIntensity)
            setUniform1f(progOptics, "uEdgeBlurStrength", (selectedLook?.optics?.edgeBlurStrength ?: 0f) * adjustments.filterIntensity)
            setUniform1i(progOptics, "uPrismEnabled", 0)
            setUniform1i(progOptics, "uFauxIrEnabled", if (selectedLook?.optics?.fauxIrFoliageSwap == true && adjustments.filterIntensity > 0.35f) 1 else 0)
            val baseVig = (selectedLook?.optics?.vignetteStrength ?: 0f) * adjustments.filterIntensity * 0.5f
            setUniform1f(progOptics, "uVignetteStrength", (baseVig + adjustments.vignetteIntensity * 0.85f).coerceIn(0f, 1.0f))
            setUniform1f(progOptics, "uVignetteMidpoint", 0.62f)
            setUniform1f(progOptics, "uMicroClarity", if (hasLut) 0.10f * adjustments.filterIntensity else 0.0f)
            drawFullscreenTriangle()

            // For SDR images without a film LUT active, peak white is 1.0 linear (not 2.4 HDR),
            // so gently adapt the bright threshold (0.86x) so highlights still bloom authentically while shadows remain 0.000!
            val sdrThreshScale = if (hasLut) 1.0f else 0.86f

            // PASS 2a: Cine Halation Pyramid
            if (effectiveHalation > 0.001f) {
                val baseHalThresh = if (adjustments.halationStrength > 0.05f) 0.68f else (selectedLook?.halation?.linearThreshold ?: 0.85f)
                halationTarget = runKawasePyramid(
                    srcTexId = texB.texId,
                    baseW = outW,
                    baseH = outH,
                    threshold = baseHalThresh * sdrThreshScale,
                    knee = 0.16f,
                    radiusScale = 1.05f,
                    levels = 5,
                    prevWeight = 0.36f,
                    upWeight = 0.78f,
                    chromaBoost = 1.15f,
                    useFp16 = useFp16,
                    starTarget = null,
                    starRays = 4
                )
            }

            // PASS 2b: Liit 6-Level Wide-Radius Optical Glow / Black & White Pro-Mist Pyramid
            if (effectiveGlow > 0.001f && effectiveMist != MistMode.NONE) {
                val (prevW, upW, baseRad, chromaB) = mistPyramidParams(effectiveMist)
                glowTarget = runKawasePyramid(
                    srcTexId = texB.texId,
                    baseW = outW,
                    baseH = outH,
                    threshold = effectiveMist.linearThreshold * sdrThreshScale,
                    knee = effectiveMist.softKnee,
                    radiusScale = (baseRad * adjustments.glowRadius.coerceIn(0.55f, 1.75f)).coerceIn(0.6f, 2.2f),
                    levels = 6,
                    prevWeight = prevW,
                    upWeight = upW,
                    chromaBoost = chromaB,
                    useFp16 = useFp16,
                    starTarget = null,
                    starRays = 4
                )
            }

            // PASS 3+4: Finish Composite
            val baseContrast = 1.0f + ((selectedLook?.contrast ?: 1.0f) - 1.0f) * adjustments.filterIntensity
            val baseSat = 1.0f + ((selectedLook?.saturation ?: 1.0f) - 1.0f) * adjustments.filterIntensity
            val baseLift = (selectedLook?.shadowLift ?: 0f) * adjustments.filterIntensity
            val baseGrain = (selectedLook?.grain?.intensity ?: 0f) * adjustments.filterIntensity * 0.45f
            val effectiveGrain = maxOf(baseGrain, adjustments.grainIntensity * 0.65f).coerceIn(0f, 0.85f)
            val effectiveDust = maxOf(
                (selectedLook?.defaultDustIntensity ?: 0f) * adjustments.filterIntensity,
                adjustments.dustIntensity
            ).coerceIn(0f, 1f)

            runFinishPass(
                finalTarget = finalTarget,
                linearTexId = texB.texId,
                halationTexId = halationTarget?.texId ?: dummyTex,
                glowTexId = glowTarget?.texId ?: dummyTex,
                starTexId = dummyTex,
                lutTexId = if (lutTexId != 0) lutTexId else dummy3dTex,
                lutSize = parsedLut?.size ?: 1,
                hasLut = hasLut,
                lutInputSrgb = isCustomLut,
                lutDomainMin = parsedLut?.domainMin ?: UNIT_DOMAIN_MIN,
                lutDomainMax = parsedLut?.domainMax ?: UNIT_DOMAIN_MAX,
                filterIntensity = adjustments.filterIntensity,
                outW = outW,
                outH = outH,
                glowMode = effectiveMist.ordinal,
                glowStrength = effectiveGlow,
                glowVeilLift = effectiveMist.veilLift,
                glowTintR = effectiveMist.tintR,
                glowTintG = effectiveMist.tintG,
                glowTintB = effectiveMist.tintB,
                halationStrength = effectiveHalation,
                halationTintR = if (adjustments.halationStrength > 0.05f) haloTintR else (selectedLook?.halation?.tintR ?: haloTintR),
                halationTintG = if (adjustments.halationStrength > 0.05f) haloTintG else (selectedLook?.halation?.tintG ?: haloTintG),
                halationTintB = if (adjustments.halationStrength > 0.05f) haloTintB else (selectedLook?.halation?.tintB ?: haloTintB),
                starStrength = 0f,
                lightLeakStrength = adjustments.lightLeakIntensity,
                seed = adjustments.seed,
                flashGel = FlashGelColor.NONE,
                ndEnabled = false,
                contrast = (baseContrast + adjustments.contrast).coerceIn(0.45f, 1.75f),
                saturation = (baseSat + adjustments.saturation).coerceIn(0f, 2.0f),
                shadowLift = baseLift,
                fade = adjustments.fade,
                grainIntensity = effectiveGrain,
                grainSizeNorm = selectedLook?.grain?.sizeNorm ?: 1.25f,
                grainShadowWeight = selectedLook?.grain?.shadowWeight ?: 0.72f,
                chromaGrain = selectedLook?.grain?.chromaGrain ?: 0.14f,
                dustIntensity = effectiveDust,
                jitterEnabled = false,
                timestampEnabled = adjustments.timestampEnabled,
                // Date stamp shows when the photo was taken, not when it was edited
                timestampMs = captureTimestampMs ?: System.currentTimeMillis(),
                timestampColorInt = 0xFFFF6A1A.toInt()
            )

            val rawBmp = readFramebufferToBitmap(finalTarget, reuseBitmap)
            val bordered = applyProceduralBorder(rawBmp, adjustments.borderStyle, badgeLabel)
            if (bordered !== rawBmp && rawBmp !== reuseBitmap) rawBmp.recycle()

            return FilmRenderOutput(
                bitmap = bordered,
                renderDurationMs = SystemClock.elapsedRealtime() - t0,
                outputWidth = bordered.width,
                outputHeight = bordered.height
            )
        } finally {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glBindVertexArray(0)
            releaseRenderTarget(texA)
            releaseRenderTarget(texB)
            releaseRenderTarget(finalTarget)
            halationTarget?.let { releaseRenderTarget(it) }
            glowTarget?.let { releaseRenderTarget(it) }
        }
    }

    private data class MistPyramidParams(
        val prevWeight: Float,
        val upWeight: Float,
        val radiusScale: Float,
        val chromaBoost: Float
    )

    private fun mistPyramidParams(mode: MistMode): MistPyramidParams = when (mode) {
        MistMode.BLACK_MIST_14 -> MistPyramidParams(prevWeight = 0.28f, upWeight = 0.80f, radiusScale = 1.15f, chromaBoost = 1.06f)
        MistMode.BLACK_MIST_12 -> MistPyramidParams(prevWeight = 0.22f, upWeight = 0.86f, radiusScale = 1.32f, chromaBoost = 1.10f)
        MistMode.WHITE_MIST -> MistPyramidParams(prevWeight = 0.20f, upWeight = 0.88f, radiusScale = 1.40f, chromaBoost = 0.96f)
        MistMode.DREAM_GLOW -> MistPyramidParams(prevWeight = 0.18f, upWeight = 0.90f, radiusScale = 1.48f, chromaBoost = 1.34f)
        MistMode.NONE -> MistPyramidParams(prevWeight = 0.28f, upWeight = 0.80f, radiusScale = 1.10f, chromaBoost = 1.0f)
    }

    /**
     * Reusable 5/6-level Peak-Aware Karis Dual Kawase mip pyramid returning a freshly allocated half-res RenderTarget
     * containing smooth wide-radius optical bloom (caller owns deletion of returned target).
     */
    private fun runKawasePyramid(
        srcTexId: Int,
        baseW: Int,
        baseH: Int,
        threshold: Float,
        knee: Float,
        radiusScale: Float,
        levels: Int,
        prevWeight: Float,
        upWeight: Float,
        chromaBoost: Float,
        useFp16: Boolean,
        starTarget: RenderTarget?,
        starRays: Int
    ): RenderTarget {
        val clampedLevels = levels.coerceIn(4, 6)
        val mipTargets = mutableListOf<RenderTarget>()
        var mw = maxOf(16, baseW / 2)
        var mh = maxOf(16, baseH / 2)
        for (i in 0 until clampedLevels) {
            mipTargets += acquireRenderTarget(mw, mh, useFp16)
            mw = maxOf(8, mw / 2)
            mh = maxOf(8, mh / 2)
        }
        val upTargets = List(mipTargets.size - 1) { idx ->
            acquireRenderTarget(mipTargets[idx].width, mipTargets[idx].height, useFp16)
        }
        try {
            // Bright extract -> mip[0]
            bindTarget(mipTargets[0])
            GLES30.glUseProgram(progBright)
            bindTex2D(0, srcTexId, progBright, "uLinearTex")
            setUniform1f(progBright, "uThreshold", threshold)
            setUniform1f(progBright, "uKnee", knee)
            setUniform1f(progBright, "uChromaBoost", chromaBoost)
            drawFullscreenTriangle()

            // Progressive downsample mip[0] -> mip[levels-1]
            GLES30.glUseProgram(progKawaseDown)
            for (i in 1 until mipTargets.size) {
                val prev = mipTargets[i - 1]
                val curr = mipTargets[i]
                bindTarget(curr)
                bindTex2D(0, prev.texId, progKawaseDown, "uSrcTex")
                setUniform2f(progKawaseDown, "uHalfPixel", (0.5f * radiusScale) / prev.width, (0.5f * radiusScale) / prev.height)
                drawFullscreenTriangle()
            }

            // Optional directional Star diffraction streaks from 1/4-res mip[1]
            if (starTarget != null) {
                bindTarget(starTarget)
                GLES30.glUseProgram(progStar)
                bindTex2D(0, mipTargets[1].texId, progStar, "uBrightTex")
                setUniform2f(progStar, "uTexelSize", 1.0f / mipTargets[1].width, 1.0f / mipTargets[1].height)
                setUniform1i(progStar, "uStarRays", starRays)
                drawFullscreenTriangle()
            }

            // Progressive energy-balanced upsample mip[levels-1] -> upTargets[0]
            GLES30.glUseProgram(progKawaseUp)
            var currentSrc = mipTargets.last()
            for (i in mipTargets.size - 2 downTo 0) {
                val dst = upTargets[i]
                bindTarget(dst)
                bindTex2D(0, currentSrc.texId, progKawaseUp, "uSrcTex")
                bindTex2D(1, mipTargets[i].texId, progKawaseUp, "uPrevMipTex")
                setUniform2f(progKawaseUp, "uHalfPixel", (0.5f * radiusScale) / currentSrc.width, (0.5f * radiusScale) / currentSrc.height)
                setUniform1f(progKawaseUp, "uPrevWeight", prevWeight)
                setUniform1f(progKawaseUp, "uUpWeight", upWeight)
                drawFullscreenTriangle()
                currentSrc = dst
            }

            // Return upTargets[0] to caller; release all intermediate targets back to pool
            for (i in 1 until upTargets.size) releaseRenderTarget(upTargets[i])
            return upTargets[0]
        } catch (t: Throwable) {
            upTargets.forEach { releaseRenderTarget(it) }
            throw t
        } finally {
            mipTargets.forEach { releaseRenderTarget(it) }
        }
    }

    private fun runFinishPass(
        finalTarget: RenderTarget,
        linearTexId: Int,
        halationTexId: Int,
        glowTexId: Int,
        starTexId: Int,
        lutTexId: Int,
        lutSize: Int,
        hasLut: Boolean,
        lutInputSrgb: Boolean,
        lutDomainMin: FloatArray,
        lutDomainMax: FloatArray,
        filterIntensity: Float,
        outW: Int,
        outH: Int,
        gainTarget: RenderTarget? = null,
        glowMode: Int,
        glowStrength: Float,
        glowVeilLift: Float,
        glowTintR: Float,
        glowTintG: Float,
        glowTintB: Float,
        halationStrength: Float,
        halationTintR: Float,
        halationTintG: Float,
        halationTintB: Float,
        starStrength: Float,
        lightLeakStrength: Float,
        seed: Float,
        flashGel: FlashGelColor,
        ndEnabled: Boolean,
        contrast: Float,
        saturation: Float,
        shadowLift: Float,
        fade: Float,
        grainIntensity: Float,
        grainSizeNorm: Float,
        grainShadowWeight: Float,
        chromaGrain: Float,
        dustIntensity: Float,
        jitterEnabled: Boolean,
        timestampEnabled: Boolean,
        timestampMs: Long,
        timestampColorInt: Int
    ) {
        bindTarget(finalTarget)
        if (gainTarget != null) {
            GLES30.glFramebufferTexture2D(
                GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT1, GLES30.GL_TEXTURE_2D, gainTarget.texId, 0
            )
            GLES30.glDrawBuffers(2, intArrayOf(GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_COLOR_ATTACHMENT1), 0)
        }
        GLES30.glUseProgram(progFinish)
        bindTex2D(0, linearTexId, progFinish, "uLinearTex")
        bindTex2D(1, halationTexId, progFinish, "uHalationTex")
        bindTex2D(2, starTexId, progFinish, "uStarTex")
        bindTex3D(3, lutTexId, progFinish, "uLutTex")
        bindTex2D(4, glowTexId, progFinish, "uGlowTex")

        setUniform2f(progFinish, "uResolution", outW.toFloat(), outH.toFloat())
        setUniform1i(progFinish, "uLutSize", lutSize)
        setUniform1i(progFinish, "uHasLut", if (hasLut) 1 else 0)
        setUniform1i(progFinish, "uLutInputSrgb", if (lutInputSrgb) 1 else 0)
        setUniform3f(progFinish, "uLutDomainMin", lutDomainMin[0], lutDomainMin[1], lutDomainMin[2])
        setUniform3f(progFinish, "uLutDomainMax", lutDomainMax[0], lutDomainMax[1], lutDomainMax[2])
        setUniform1f(progFinish, "uFilterIntensity", filterIntensity)

        setUniform1i(progFinish, "uGlowMode", glowMode)
        setUniform1f(progFinish, "uGlowStrength", glowStrength)
        setUniform1f(progFinish, "uGlowVeilLift", glowVeilLift)
        setUniform3f(progFinish, "uGlowTint", glowTintR, glowTintG, glowTintB)

        setUniform1f(progFinish, "uHalationStrength", halationStrength)
        setUniform3f(progFinish, "uHalationTint", halationTintR, halationTintG, halationTintB)
        setUniform1f(progFinish, "uStarStrength", starStrength)

        setUniform1f(progFinish, "uLightLeakStrength", lightLeakStrength)
        setUniform1f(progFinish, "uLightLeakSeed", seed)

        val gelActive = flashGel != FlashGelColor.NONE
        setUniform1i(progFinish, "uFlashGelEnabled", if (gelActive) 1 else 0)
        setUniform3f(progFinish, "uFlashGelRgb", flashGel.r, flashGel.g, flashGel.b)
        setUniform1i(progFinish, "uNdEnabled", if (ndEnabled) 1 else 0)

        setUniform1f(progFinish, "uContrast", contrast)
        setUniform1f(progFinish, "uSaturation", saturation)
        setUniform1f(progFinish, "uShadowLift", shadowLift)
        setUniform1f(progFinish, "uFade", fade)

        setUniform1f(progFinish, "uGrainIntensity", grainIntensity)
        setUniform1f(progFinish, "uGrainSizeNorm", grainSizeNorm)
        setUniform1f(progFinish, "uGrainShadowWeight", grainShadowWeight)
        setUniform1f(progFinish, "uChromaGrain", chromaGrain)
        setUniform1f(progFinish, "uGrainSeed", seed)
        setUniform1f(progFinish, "uDustIntensity", dustIntensity)
        setUniform1i(progFinish, "uJitterEnabled", if (jitterEnabled) 1 else 0)

        setUniform1i(progFinish, "uTimestampEnabled", if (timestampEnabled) 1 else 0)
        val cal = Calendar.getInstance().apply { timeInMillis = timestampMs }
        val yy = cal.get(Calendar.YEAR) % 100
        val mm = cal.get(Calendar.MONTH) + 1
        val dd = cal.get(Calendar.DAY_OF_MONTH)
        val digits = intArrayOf(yy / 10, yy % 10, mm / 10, mm % 10, dd / 10, dd % 10, 0, 0)
        val locDigits = GLES30.glGetUniformLocation(progFinish, "uDateDigits")
        if (locDigits >= 0) GLES30.glUniform1iv(locDigits, 8, digits, 0)
        setUniform3f(
            progFinish, "uTimestampColor",
            Color.red(timestampColorInt) / 255f,
            Color.green(timestampColorInt) / 255f,
            Color.blue(timestampColorInt) / 255f
        )

        drawFullscreenTriangle()
        if (gainTarget != null) {
            // Detach so the pooled final target goes back to a single colour attachment
            GLES30.glDrawBuffers(1, intArrayOf(GLES30.GL_COLOR_ATTACHMENT0), 0)
            GLES30.glFramebufferTexture2D(
                GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT1, GLES30.GL_TEXTURE_2D, 0, 0
            )
            // Make the gain texture readable through its own FBO
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, gainTarget.fboId)
        }
        GLES30.glFinish()
    }

    /**
     * Renders procedural instant paper borders & perforated 135 filmstrip borders with subtle paper texture
     * instead of bundling 50-150 MB of static 12MP RGBA PNGs.
     */
    /** Where the photo's top-left corner lands inside the bordered output. */
    private fun borderImageOffset(borderStyle: BorderStyle, w: Int, h: Int): Pair<Int, Int> = when (borderStyle) {
        BorderStyle.INSTANT_SQUARE_CREAM, BorderStyle.INSTANT_WIDE_WHITE ->
            (w * 0.068f).roundToInt() to (w * 0.072f).roundToInt()
        BorderStyle.FILMSTRIP_135_SPROCKETS -> 0 to (min(w, h) * 0.135f).roundToInt()
        BorderStyle.NONE -> 0 to 0
    }

    private fun applyProceduralBorder(src: Bitmap, borderStyle: BorderStyle, codeLabel: String): Bitmap {
        if (borderStyle == BorderStyle.NONE) return src
        val w = src.width
        val h = src.height
        return when (borderStyle) {
            BorderStyle.INSTANT_SQUARE_CREAM, BorderStyle.INSTANT_WIDE_WHITE -> {
                val (sidePad, topPad) = borderImageOffset(borderStyle, w, h)
                val bottomChin = if (borderStyle == BorderStyle.INSTANT_SQUARE_CREAM) {
                    (w * 0.24f).roundToInt()
                } else {
                    (w * 0.16f).roundToInt()
                }
                val outW = w + sidePad * 2
                val outH = h + topPad + bottomChin
                val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(out)
                val paperColor = if (borderStyle == BorderStyle.INSTANT_SQUARE_CREAM) 0xFFF4EFE4.toInt() else 0xFFF8F7F4.toInt()
                canvas.drawColor(paperColor)

                // Subtle recessed inner bevel shadow around photo window
                val frameRect = RectF(
                    sidePad.toFloat(),
                    topPad.toFloat(),
                    (sidePad + w).toFloat(),
                    (topPad + h).toFloat()
                )
                val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = 0x26000000
                    this.style = Paint.Style.STROKE
                    strokeWidth = maxOf(2f, w * 0.003f)
                }
                canvas.drawBitmap(src, sidePad.toFloat(), topPad.toFloat(), null)
                canvas.drawRect(frameRect, borderPaint)
                out
            }

            BorderStyle.FILMSTRIP_135_SPROCKETS -> {
                val stripPad = borderImageOffset(borderStyle, w, h).second
                val outW = w
                val outH = h + stripPad * 2
                val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(out)
                canvas.drawColor(0xFF100E0D.toInt())
                canvas.drawBitmap(src, 0f, stripPad.toFloat(), null)

                val holePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFEDE8DF.toInt() }
                val holeW = stripPad * 0.52f
                val holeH = stripPad * 0.36f
                val radius = holeH * 0.22f
                val step = holeW * 1.85f
                var x = step * 0.4f
                while (x + holeW < outW) {
                    val topY = stripPad * 0.24f
                    val botY = outH - stripPad + stripPad * 0.40f
                    canvas.drawRoundRect(RectF(x, topY, x + holeW, topY + holeH), radius, radius, holePaint)
                    canvas.drawRoundRect(RectF(x, botY, x + holeW, botY + holeH), radius, radius, holePaint)
                    x += step
                }

                // Authentic amber film-edge markings
                val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = 0xFFD98B3A.toInt()
                    textSize = stripPad * 0.22f
                    typeface = Typeface.MONOSPACE
                    letterSpacing = 0.14f
                }
                canvas.drawText("BROMIDE 400   $codeLabel   24A", outW * 0.06f, stripPad * 0.88f, textPaint)
                canvas.drawText("SAFETY FILM 135   ▲ 25", outW * 0.56f, outH - stripPad * 0.12f, textPaint)
                out
            }

            BorderStyle.NONE -> src
        }
    }

    private fun computeOutputDimensionsAndCrop(
        srcW: Int,
        srcH: Int,
        orientation: CaptureOrientationMetadata,
        aspectRatio: AspectRatioSpec,
        maxTex: Int,
        digitalCropFactor: Float = 1.0f
    ): Triple<Int, Int, FloatArray> {
        val rot = ((orientation.uprightRotationDegrees / 90) % 4 + 4) % 4
        val upW = if (rot == 1 || rot == 3) srcH else srcW
        val upH = if (rot == 1 || rot == 3) srcW else srcH

        // Match target aspect orientation (portrait vs landscape) to upright frame
        val isPortrait = upH >= upW
        val targetWOverH = if (isPortrait && aspectRatio.ratioWidthToHeight > 1f) {
            1f / aspectRatio.ratioWidthToHeight
        } else if (!isPortrait && aspectRatio.ratioWidthToHeight < 1f) {
            1f / aspectRatio.ratioWidthToHeight
        } else {
            aspectRatio.ratioWidthToHeight
        }

        val currentWOverH = upW.toFloat() / maxOf(1, upH).toFloat()
        var cL = 0f
        var cT = 0f
        var cR = 1f
        var cB = 1f
        var cropW = upW
        var cropH = upH

        if (abs(currentWOverH - targetWOverH) > 0.01f) {
            if (currentWOverH > targetWOverH) {
                val keepFrac = targetWOverH / currentWOverH
                val margin = (1f - keepFrac) * 0.5f
                cL = margin
                cR = 1f - margin
                cropW = (upW * keepFrac).roundToInt()
            } else {
                val keepFrac = currentWOverH / targetWOverH
                val margin = (1f - keepFrac) * 0.5f
                cT = margin
                cB = 1f - margin
                cropH = (upH * keepFrac).roundToInt()
            }
        }

        // Leica / Dazz rangefinder digital frame-line crop: crops true native sensor pixels inside the aspect frame
        val clampedZoom = digitalCropFactor.coerceIn(1.0f, 5.0f)
        if (clampedZoom > 1.005f) {
            val invZoom = 1f / clampedZoom
            val spanX = (cR - cL) * invZoom
            val spanY = (cB - cT) * invZoom
            val midX = (cL + cR) * 0.5f
            val midY = (cT + cB) * 0.5f
            cL = (midX - spanX * 0.5f).coerceIn(0f, 1f)
            cR = (midX + spanX * 0.5f).coerceIn(0f, 1f)
            cT = (midY - spanY * 0.5f).coerceIn(0f, 1f)
            cB = (midY + spanY * 0.5f).coerceIn(0f, 1f)
            cropW = (cropW * invZoom).roundToInt()
            cropH = (cropH * invZoom).roundToInt()
            // Keep a minimum 1080px long edge only on very deep digital crops so grain & timestamps stay clean
            val croppedLong = maxOf(cropW, cropH)
            if (croppedLong in 1 until 1080) {
                val upScale = 1080f / croppedLong.toFloat()
                cropW = (cropW * upScale).roundToInt()
                cropH = (cropH * upScale).roundToInt()
            }
        }

        // Bound output dimensions to maxTex while preserving exact aspect ratio
        val longEdge = maxOf(cropW, cropH)
        if (longEdge > maxTex) {
            val scale = maxTex.toFloat() / longEdge.toFloat()
            cropW = (cropW * scale).roundToInt()
            cropH = (cropH * scale).roundToInt()
        }
        cropW = (cropW and 1.inv()).coerceAtLeast(16)
        cropH = (cropH and 1.inv()).coerceAtLeast(16)

        return Triple(cropW, cropH, floatArrayOf(cL, cT, cR, cB))
    }

    private data class LoadedTexture(val texId: Int, val width: Int, val height: Int)
    private data class StagingPayload(val magic: Int, val width: Int, val height: Int, val data: ByteBuffer)

    private fun loadStagingTexture(neg: CapturedNegative): LoadedTexture {
        val file = File(neg.bufferFilePath)
        // Stream straight into one direct buffer: reading the whole file into a heap ByteArray first
        // doubled peak memory (a 12 MP RGBA16F negative is ~96 MB, so ~192 MB transient per shot).
        val (magic, w, h, pixelData) = FileInputStream(file).channel.use { ch ->
            val hdr = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            while (hdr.hasRemaining()) {
                require(ch.read(hdr) >= 0) { "Staging negative too small: ${file.name}" }
            }
            hdr.flip()
            val magic = hdr.int
            val w = hdr.int
            val h = hdr.int
            hdr.int // format tag
            val bytesPerPixel = when (magic) {
                MAGIC_OF16 -> 8
                MAGIC_OF08 -> 4
                else -> throw IllegalArgumentException("Unknown staging magic 0x${magic.toString(16)}")
            }
            require(w in 1..16384 && h in 1..16384) { "Staging negative ${file.name} has invalid size ${w}x$h" }
            val payloadBytes = w.toLong() * h * bytesPerPixel
            require(ch.size() - 16 >= payloadBytes) {
                "Staging negative ${file.name} truncated: ${ch.size() - 16} bytes for ${w}x$h"
            }
            val data = ByteBuffer.allocateDirect(payloadBytes.toInt()).order(ByteOrder.nativeOrder())
            while (data.hasRemaining()) {
                require(ch.read(data) >= 0) { "Unexpected end of staging negative ${file.name}" }
            }
            data.flip()
            StagingPayload(magic, w, h, data)
        }

        val tex = IntArray(1)
        GLES30.glGenTextures(1, tex, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[0])
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)

        if (magic == MAGIC_OF16 && neg.pixelFormat != PixelBufferFormat.RGBA8_DISPLAY_SRGB) {
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA16F, w, h, 0,
                GLES30.GL_RGBA, GLES30.GL_HALF_FLOAT, pixelData
            )
        } else {
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixelData
            )
        }
        return LoadedTexture(tex[0], w, h)
    }

    private fun loadLut(look: LookManifest): ParsedLut3D {
        lutMemCache[look.id]?.let { return it }
        val cacheKey = if (look.lutAssetPath.endsWith(".lut5", ignoreCase = true)) look.lutAssetPath else look.id
        val parsed = CubeLutParser.parseOrLoadCached(lutCacheDir, cacheKey) {
            context.assets.open(look.lutAssetPath)
        }
        if (lutMemCache.size >= 10) {
            val eldest = lutMemCache.keys.firstOrNull()
            if (eldest != null) lutMemCache.remove(eldest)
        }
        lutMemCache[look.id] = parsed
        return parsed
    }

    private fun loadCustomLut(file: File): ParsedLut3D? {
        val key = "custom:${file.absolutePath}:${file.lastModified()}"
        lutMemCache[key]?.let { return it }
        val parsed = runCatching {
            BufferedInputStream(FileInputStream(file)).use { CubeLutParser.parseStream(it, file.name) }
        }.onFailure { Log.w(TAG, "Failed to parse custom .cube LUT ${file.name}", it) }.getOrNull() ?: return null
        if (lutMemCache.size >= 10) {
            val eldest = lutMemCache.keys.firstOrNull()
            if (eldest != null) lutMemCache.remove(eldest)
        }
        lutMemCache[key] = parsed
        return parsed
    }

    private fun acquireCachedDarkroomSourceTexture(bitmap: Bitmap): Int {
        val key = "${System.identityHashCode(bitmap)}:${bitmap.generationId}:${bitmap.width}x${bitmap.height}"
        if (cachedSrcKey == key && cachedSrcTexId != 0) {
            return cachedSrcTexId
        }
        if (cachedSrcTexId != 0) {
            deleteTexture(cachedSrcTexId)
            cachedSrcTexId = 0
        }
        val uploaded = uploadBitmapTexture(bitmap)
        cachedSrcKey = key
        cachedSrcTexId = uploaded
        return uploaded
    }

    private fun acquireCachedLut3DTexture(lut: ParsedLut3D): Int {
        if (cachedLutRef === lut && cachedLutTexId != 0) {
            return cachedLutTexId
        }
        if (cachedLutTexId != 0) {
            deleteTexture(cachedLutTexId)
            cachedLutTexId = 0
        }
        val uploaded = uploadLut3DTexture(lut)
        cachedLutRef = lut
        cachedLutTexId = uploaded
        return uploaded
    }

    private fun uploadBitmapTexture(bitmap: Bitmap): Int {
        check(!bitmap.isRecycled) { "Cannot upload recycled bitmap to GLES" }
        val argb = if (bitmap.config == Bitmap.Config.ARGB_8888) {
            bitmap
        } else {
            bitmap.copy(Bitmap.Config.ARGB_8888, false)
                ?: throw IllegalStateException("Failed to convert bitmap (${bitmap.width}x${bitmap.height}) to ARGB_8888")
        }
        val tex = IntArray(1)
        GLES30.glGenTextures(1, tex, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[0])
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, argb, 0)
        if (argb !== bitmap) argb.recycle()
        return tex[0]
    }

    private fun uploadLut3DTexture(lut: ParsedLut3D): Int {
        val tex = IntArray(1)
        GLES30.glGenTextures(1, tex, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, tex[0])
        // Use GL_NEAREST because shader executes exact manual trilinear texelFetch (portable across all GPUs!)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)

        val buf: FloatBuffer = ByteBuffer.allocateDirect(lut.rgbaFloats.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .put(lut.rgbaFloats)
        buf.position(0)

        GLES30.glTexImage3D(
            GLES30.GL_TEXTURE_3D, 0, GLES30.GL_RGBA32F,
            lut.size, lut.size, lut.size, 0,
            GLES30.GL_RGBA, GLES30.GL_FLOAT, buf
        )
        return tex[0]
    }

    private data class RenderTarget(val fboId: Int, val texId: Int, val width: Int, val height: Int, val fp16: Boolean)

    private fun acquireRenderTarget(w: Int, h: Int, fp16: Boolean): RenderTarget {
        if (maxOf(w, h) <= maxPooledEdge) {
            val key = TargetKey(w, h, fp16)
            val bucket = targetPool[key]
            if (bucket != null && bucket.isNotEmpty()) {
                pooledTargetCount--
                return bucket.removeLast()
            }
        }
        return createRenderTarget(w, h, fp16)
    }

    private fun releaseRenderTarget(t: RenderTarget) {
        if (maxOf(t.width, t.height) <= maxPooledEdge && pooledTargetCount < maxPooledTargets) {
            val key = TargetKey(t.width, t.height, t.fp16)
            targetPool.getOrPut(key) { ArrayDeque() }.addLast(t)
            pooledTargetCount++
        } else {
            deleteRenderTarget(t)
        }
    }

    private fun clearRenderTargetPool() {
        for (bucket in targetPool.values) {
            while (bucket.isNotEmpty()) {
                deleteRenderTarget(bucket.removeLast())
            }
        }
        targetPool.clear()
        pooledTargetCount = 0
    }

    private fun createRenderTarget(w: Int, h: Int, fp16: Boolean): RenderTarget {
        val tex = IntArray(1)
        val fbo = IntArray(1)
        GLES30.glGenTextures(1, tex, 0)
        GLES30.glGenFramebuffers(1, fbo, 0)

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[0])
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        if (fp16) {
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA16F, w, h, 0,
                GLES30.GL_RGBA, GLES30.GL_HALF_FLOAT, null
            )
        } else {
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null
            )
        }

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[0])
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D, tex[0], 0
        )
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
            Log.e(TAG, "Incomplete FBO status=0x${status.toString(16)} (${w}x$h fp16=$fp16)")
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        return RenderTarget(fbo[0], tex[0], w, h, fp16)
    }

    private fun readFramebufferToBitmap(target: RenderTarget, reuse: Bitmap? = null): Bitmap {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.fboId)
        val rowBytes = target.width * 4
        val neededBytes = rowBytes * target.height
        val buf = if (maxOf(target.width, target.height) <= maxPooledEdge) {
            val existing = cachedReadbackBuf
            if (existing != null && existing.capacity() >= neededBytes) {
                existing.clear()
                existing.limit(neededBytes)
                existing
            } else {
                ByteBuffer.allocateDirect(neededBytes).order(ByteOrder.nativeOrder()).also {
                    cachedReadbackBuf = it
                }
            }
        } else {
            ByteBuffer.allocateDirect(neededBytes).order(ByteOrder.nativeOrder())
        }
        GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
        GLES30.glReadPixels(0, 0, target.width, target.height, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)

        // Flip Y IN-PLACE inside direct buffer (uses only 2 single-row scratch arrays ~28 KB instead of 78 MB Java heap!)
        val topRow = ByteArray(rowBytes)
        val botRow = ByteArray(rowBytes)
        val halfH = target.height / 2
        for (y in 0 until halfH) {
            val topOff = y * rowBytes
            val botOff = (target.height - 1 - y) * rowBytes
            buf.position(topOff)
            buf.get(topRow)
            buf.position(botOff)
            buf.get(botRow)
            buf.position(topOff)
            buf.put(botRow)
            buf.position(botOff)
            buf.put(topRow)
        }
        buf.position(0)

        val canReuse = reuse != null && !reuse.isRecycled && reuse.isMutable &&
            reuse.width == target.width && reuse.height == target.height && reuse.config == Bitmap.Config.ARGB_8888
        val bmp = if (canReuse) reuse!! else Bitmap.createBitmap(target.width, target.height, Bitmap.Config.ARGB_8888)
        bmp.copyPixelsFromBuffer(buf)
        return bmp
    }

    private fun createDummy1x1Texture(): Int {
        val tex = IntArray(1)
        GLES30.glGenTextures(1, tex, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[0])
        val black = ByteBuffer.allocateDirect(4).apply { put(byteArrayOf(0, 0, 0, 255.toByte())); position(0) }
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, 1, 1, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, black)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        return tex[0]
    }

    private fun createDummy1x1x1Texture3D(): Int {
        val tex = IntArray(1)
        GLES30.glGenTextures(1, tex, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, tex[0])
        val buf = ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(floatArrayOf(0f, 0f, 0f, 1f))
            position(0)
        }
        GLES30.glTexImage3D(GLES30.GL_TEXTURE_3D, 0, GLES30.GL_RGBA32F, 1, 1, 1, 0, GLES30.GL_RGBA, GLES30.GL_FLOAT, buf)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        return tex[0]
    }

    private fun bindTarget(t: RenderTarget) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, t.fboId)
        GLES30.glViewport(0, 0, t.width, t.height)
    }

    private fun drawFullscreenTriangle() {
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
    }

    private fun getUniformLoc(prog: Int, name: String): Int {
        val map = uniformLocCache.getOrPut(prog) { HashMap(32) }
        return map.getOrPut(name) { GLES30.glGetUniformLocation(prog, name) }
    }

    private fun bindTex2D(unit: Int, texId: Int, prog: Int, name: String) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texId)
        val loc = getUniformLoc(prog, name)
        if (loc >= 0) GLES30.glUniform1i(loc, unit)
    }

    private fun bindTex3D(unit: Int, texId: Int, prog: Int, name: String) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, texId)
        val loc = getUniformLoc(prog, name)
        if (loc >= 0) GLES30.glUniform1i(loc, unit)
    }

    private fun setUniform1i(prog: Int, name: String, v: Int) {
        val loc = getUniformLoc(prog, name)
        if (loc >= 0) GLES30.glUniform1i(loc, v)
    }

    private fun setUniform1f(prog: Int, name: String, v: Float) {
        val loc = getUniformLoc(prog, name)
        if (loc >= 0) GLES30.glUniform1f(loc, v)
    }

    private fun setUniform2f(prog: Int, name: String, a: Float, b: Float) {
        val loc = getUniformLoc(prog, name)
        if (loc >= 0) GLES30.glUniform2f(loc, a, b)
    }

    private fun setUniform3f(prog: Int, name: String, a: Float, b: Float, c: Float) {
        val loc = getUniformLoc(prog, name)
        if (loc >= 0) GLES30.glUniform3f(loc, a, b, c)
    }

    private fun setUniform4f(prog: Int, name: String, a: Float, b: Float, c: Float, d: Float) {
        val loc = getUniformLoc(prog, name)
        if (loc >= 0) GLES30.glUniform4f(loc, a, b, c, d)
    }

    private fun linkProgram(vertSrc: String, fragSrc: String): Int {
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, vertSrc)
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fragSrc)
        val prog = GLES30.glCreateProgram()
        GLES30.glAttachShader(prog, vs)
        GLES30.glAttachShader(prog, fs)
        GLES30.glLinkProgram(prog)
        val status = IntArray(1)
        GLES30.glGetProgramiv(prog, GLES30.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(prog)
            GLES30.glDeleteProgram(prog)
            throw IllegalStateException("GLSL link failed: $log")
        }
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        return prog
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, src)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(shader)
            GLES30.glDeleteShader(shader)
            throw IllegalStateException("GLSL compile failed (type=$type): $log")
        }
        return shader
    }

    private fun deleteRenderTarget(t: RenderTarget) {
        GLES30.glDeleteFramebuffers(1, intArrayOf(t.fboId), 0)
        GLES30.glDeleteTextures(1, intArrayOf(t.texId), 0)
    }

    private fun deleteTexture(id: Int) {
        if (id != 0) GLES30.glDeleteTextures(1, intArrayOf(id), 0)
    }

    override fun close() {
        if (initialized) {
            clearRenderTargetPool()
            if (cachedSrcTexId != 0) {
                deleteTexture(cachedSrcTexId)
                cachedSrcTexId = 0
                cachedSrcKey = null
            }
            if (cachedLutTexId != 0) {
                deleteTexture(cachedLutTexId)
                cachedLutTexId = 0
                cachedLutRef = null
            }
            cachedReadbackBuf = null
            uniformLocCache.clear()
            listOf(progIdt, progOptics, progBright, progKawaseDown, progKawaseUp, progStar, progFinish)
                .filter { it != 0 }.forEach { GLES30.glDeleteProgram(it) }
            deleteTexture(dummyTex)
            deleteTexture(dummy3dTex)
            if (dummyVao != 0) GLES30.glDeleteVertexArrays(1, intArrayOf(dummyVao), 0)
            initialized = false
        }
        egl.close()
    }
}
