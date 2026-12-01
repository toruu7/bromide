package com.toruu7.openfilm.camera

import android.app.ActivityManager
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.os.Build
import android.util.Size
import com.toruu7.openfilm.contract.CaptureTier
import com.toruu7.openfilm.contract.DeviceCapabilityReport
import com.toruu7.openfilm.contract.LensDescriptor
import com.toruu7.openfilm.contract.LensRole
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Runtime Camera2 capability probe across all public logical & physical lenses.
 * Never assumes hardcoded camera IDs; adapts cleanly to Samsung (SM-S921W), Pixel, Xiaomi, and LIMITED OEMs.
 */
object HardwareCapabilityProbe {

    private const val MAX_PREFERRED_LONG_EDGE = 4200

    fun probe(context: Context, appVersion: String): DeviceCapabilityReport {
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)

        val cameraIds = runCatching { manager.cameraIdList.toList() }.getOrElse { emptyList() }
        val notes = mutableListOf<String>()
        val backCandidates = mutableListOf<LensDescriptor>()
        var frontLens: LensDescriptor? = null
        var logicalBackMain: LensDescriptor? = null

        for (id in cameraIds) {
            val chars = runCatching { manager.getCameraCharacteristics(id) }.getOrNull() ?: continue
            val facing = chars.get(CameraCharacteristics.LENS_FACING) ?: continue
            val descriptor = buildLensDescriptor(
                cameraId = id,
                physicalCameraId = null,
                isViaLogical = false,
                chars = chars,
                defaultRole = if (facing == CameraCharacteristics.LENS_FACING_FRONT) LensRole.FRONT else LensRole.MAIN_WIDE
            )

            val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
            val supportsLogical = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA)
            val physicalIds = if (supportsLogical) {
                runCatching { chars.physicalCameraIds.toList() }.getOrElse { emptyList() }
            } else emptyList()

            if (physicalIds.isNotEmpty()) {
                notes += "Logical camera $id exposes physicalIds=$physicalIds (level=${descriptor.hardwareLevel}, raw=${descriptor.supportsRawSensor}, 10bit=${descriptor.supportsTenBitDynamicRange})"
            }

            if (facing == CameraCharacteristics.LENS_FACING_FRONT) {
                if (frontLens == null || (descriptor.supportsRawSensor && !frontLens.supportsRawSensor)) {
                    frontLens = descriptor
                }
            } else if (facing == CameraCharacteristics.LENS_FACING_BACK) {
                backCandidates += descriptor
                if (supportsLogical && logicalBackMain == null) {
                    logicalBackMain = descriptor.copy(isViaLogicalMultiCamera = true)
                }
            }
        }

        // Classify rear lenses into MAIN_WIDE, ULTRAWIDE, TELEPHOTO using EXACT physical sensors only (zero 1x digital cropping!)
        val resolvedLenses = mutableListOf<LensDescriptor>()
        val mainBack = logicalBackMain
            ?: backCandidates.firstOrNull { it.supportsRawSensor && it.equivalentFocalLengthMm in 21..32 }
            ?: backCandidates.firstOrNull()

        if (mainBack != null) {
            val mainChars = runCatching { manager.getCameraCharacteristics(mainBack.cameraId) }.getOrNull()
            // Probe all physical sub-cameras inside the logical rear camera (e.g. S24 camera 0 -> physicals 2=UW, 5=Main, 6=3x Tele,
            // or Galaxy Ultra / Xiaomi Ultra / Pixel Pro with additional 5x/10x periscope sensors).
            // Binding rear physical lenses through the same logical cameraId keeps CameraDevice open across rear switches!
            val physicalBackLenses = mutableListOf<LensDescriptor>()
            if (mainBack.isViaLogicalMultiCamera && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val physIds = runCatching { mainChars?.physicalCameraIds?.toList() }.getOrNull().orEmpty()
                for (physId in physIds) {
                    val pChars = runCatching { manager.getCameraCharacteristics(physId) }.getOrNull() ?: continue
                    val pFacing = pChars.get(CameraCharacteristics.LENS_FACING)
                    if (pFacing != null && pFacing != CameraCharacteristics.LENS_FACING_BACK) continue
                    val pDesc = buildLensDescriptor(
                        cameraId = mainBack.cameraId,
                        physicalCameraId = physId,
                        isViaLogical = true,
                        chars = pChars,
                        defaultRole = LensRole.MAIN_WIDE
                    )
                    physicalBackLenses += pDesc
                    notes += "Physical sensor ${mainBack.cameraId}/$physId: ${"%.1f".format(pDesc.focalLengthMm)}mm (${pDesc.equivalentFocalLengthMm}mm eq), ${pDesc.hardwareLevel}, RAW=${pDesc.supportsRawSensor} (${pDesc.maxRawWidth}x${pDesc.maxRawHeight}), tier=${pDesc.defaultCaptureTier}"
                }
            }

            // 1x Main Wide: use logical camera 0 default (physicalCameraId = null, zoom = 1.0f) which natively maps
            // to the primary 1x sensor with full HDR_PLUS_RAW support while keeping CameraDevice open for rear sub-cameras.
            val physMain = physicalBackLenses
                .filter { it.equivalentFocalLengthMm in 20..36 }
                .minByOrNull { abs(it.equivalentFocalLengthMm - 24) }
            val mainEqFocalMm = mainBack.equivalentFocalLengthMm.coerceAtLeast(18)
            val resolvedMain = mainBack.copy(
                role = LensRole.MAIN_WIDE,
                physicalCameraId = null,
                zoomRatioForLogical = 1.0f,
                opticalZoomLabel = "1x"
            )
            resolvedLenses += resolvedMain

            // Standalone rear auxiliary cameras (fallback for devices where UW/Tele aren't physical children of logical camera 0)
            val standaloneUw = backCandidates
                .filter { it.cameraId != mainBack.cameraId && it.equivalentFocalLengthMm <= 19 }
                .minByOrNull { it.equivalentFocalLengthMm }

            // 0.5x / 0.6x Ultrawide:
            //   1. Physical child inside logical camera 0
            //   2. Standalone public rear UW camera
            //   3. Logical CONTROL_ZOOM_RATIO < 1.0x fallback (for Pixel/OnePlus/Moto OEMs hiding physical UW IDs)
            val physUw = physicalBackLenses
                .filter { it.physicalCameraId != physMain?.physicalCameraId && it.equivalentFocalLengthMm <= 19 }
                .minByOrNull { it.equivalentFocalLengthMm }
            val logicalZoomRange = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                mainChars?.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
            } else null
            val logicalUwFallback = if (physUw == null && standaloneUw == null && logicalZoomRange != null && logicalZoomRange.lower <= 0.72f) {
                val minZ = logicalZoomRange.lower.coerceIn(0.45f, 0.72f)
                val uwEqMm = (mainEqFocalMm * minZ).roundToInt().coerceIn(11, 19)
                notes += "Synthesized logical UW via CONTROL_ZOOM_RATIO=${"%.2f".format(minZ)} (~${uwEqMm}mm eq)"
                mainBack.copy(
                    role = LensRole.ULTRAWIDE,
                    physicalCameraId = null,
                    equivalentFocalLengthMm = uwEqMm,
                    zoomRatioForLogical = minZ,
                    opticalZoomLabel = formatOpticalZoomLabel(uwEqMm, mainEqFocalMm, explicitRatio = minZ)
                )
            } else null

            val resolvedUw = (physUw ?: standaloneUw)?.let { uw ->
                uw.copy(
                    role = LensRole.ULTRAWIDE,
                    zoomRatioForLogical = 1.0f,
                    opticalZoomLabel = formatOpticalZoomLabel(uw.equivalentFocalLengthMm, mainEqFocalMm)
                )
            } ?: logicalUwFallback
            if (resolvedUw != null) {
                resolvedLenses += resolvedUw
            }

            // Optical Telephoto & Super-Telephoto (supports 2x, 3x, 3.2x, 5x, and 10x multi-telephoto flagships like Ultra/Pro!)
            // Prefer physical children inside logical camera 0, deduplicating standalone sensors within +/-10mm.
            val teleThresholdMm = (mainEqFocalMm * 1.75f).roundToInt().coerceAtLeast(44)
            val physTeles = physicalBackLenses
                .filter { it.physicalCameraId != physMain?.physicalCameraId && it.equivalentFocalLengthMm >= teleThresholdMm }
                .sortedBy { it.equivalentFocalLengthMm }
            val standaloneTeles = backCandidates
                .filter { cand ->
                    cand.cameraId != mainBack.cameraId &&
                        cand.equivalentFocalLengthMm >= teleThresholdMm &&
                        physTeles.none { p -> abs(p.equivalentFocalLengthMm - cand.equivalentFocalLengthMm) <= 10 }
                }
                .sortedBy { it.equivalentFocalLengthMm }
            val allTeles = (physTeles + standaloneTeles).sortedBy { it.equivalentFocalLengthMm }

            val primaryTele = allTeles.firstOrNull()
            if (primaryTele != null) {
                resolvedLenses += primaryTele.copy(
                    role = LensRole.TELEPHOTO,
                    zoomRatioForLogical = 1.0f,
                    opticalZoomLabel = formatOpticalZoomLabel(primaryTele.equivalentFocalLengthMm, mainEqFocalMm)
                )
                // If device has a second distinct longer periscope (e.g. 5x ~115-120mm or 10x ~230mm alongside 3x), bind it too!
                val superTele = allTeles
                    .filter { it.equivalentFocalLengthMm >= primaryTele.equivalentFocalLengthMm + 25 }
                    .maxByOrNull { it.equivalentFocalLengthMm }
                if (superTele != null) {
                    resolvedLenses += superTele.copy(
                        role = LensRole.SUPER_TELEPHOTO,
                        zoomRatioForLogical = 1.0f,
                        opticalZoomLabel = formatOpticalZoomLabel(superTele.equivalentFocalLengthMm, mainEqFocalMm)
                    )
                }
            }
        }

        if (frontLens != null) {
            resolvedLenses += frontLens.copy(opticalZoomLabel = "1x")
        }

        val socModel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Build.SOC_MODEL ?: Build.HARDWARE
        } else {
            Build.HARDWARE
        }

        return DeviceCapabilityReport(
            generatedAtMs = System.currentTimeMillis(),
            manufacturer = Build.MANUFACTURER ?: "unknown",
            model = Build.MODEL ?: "unknown",
            device = Build.DEVICE ?: "unknown",
            socModel = socModel ?: "unknown",
            androidVersion = Build.VERSION.RELEASE ?: "unknown",
            sdkInt = Build.VERSION.SDK_INT,
            buildFingerprint = Build.FINGERPRINT ?: "unknown",
            appVersion = appVersion,
            totalRamMb = memInfo.totalMem / (1024L * 1024L),
            lenses = resolvedLenses.sortedBy { it.role.sortOrder },
            rawCameraIdList = cameraIds,
            notes = notes
        )
    }

    private fun buildLensDescriptor(
        cameraId: String,
        physicalCameraId: String?,
        isViaLogical: Boolean,
        chars: CameraCharacteristics,
        defaultRole: LensRole
    ): LensDescriptor {
        val focalLengths = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
        val focalMm = focalLengths?.firstOrNull() ?: 4.5f
        val sensorSize = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        val eqFocalMm = if (sensorSize != null && sensorSize.width > 0.5f) {
            (focalMm * (36.0f / sensorSize.width)).roundToInt().coerceIn(10, 240)
        } else {
            (focalMm * 4.5f).roundToInt().coerceIn(12, 120)
        }

        val hwLevelInt = chars.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)
            ?: CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY
        val hwLevelStr = hardwareLevelName(hwLevelInt)

        val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
        val supportsRawCap = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW)
        val supportsBurst = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_BURST_CAPTURE)
        val supportsTenBit = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_DYNAMIC_RANGE_TEN_BIT)

        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val rawSizes = map?.getOutputSizes(ImageFormat.RAW_SENSOR)?.toList().orEmpty()
        val bestRaw = pickBoundedSize(rawSizes)
        val yuvSizes = map?.getOutputSizes(ImageFormat.YUV_420_888)?.toList().orEmpty()
        val bestYuv = pickBoundedSize(yuvSizes)
        val hasRaw = supportsRawCap && bestRaw != null

        val edgeModes = chars.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES) ?: IntArray(0)
        val nrModes = chars.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES) ?: IntArray(0)
        val supportsEdgeOff = edgeModes.contains(CameraMetadata.EDGE_MODE_OFF)
        val supportsNrOff = nrModes.contains(CameraMetadata.NOISE_REDUCTION_MODE_OFF)

        val defaultTier = when {
            hasRaw && supportsBurst && hwLevelInt != CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED ->
                CaptureTier.HDR_PLUS_RAW
            hasRaw -> CaptureTier.SINGLE_RAW
            supportsTenBit -> CaptureTier.TEN_BIT_YUV
            else -> CaptureTier.OEM_YUV
        }

        return LensDescriptor(
            role = defaultRole,
            cameraId = cameraId,
            physicalCameraId = physicalCameraId,
            isViaLogicalMultiCamera = isViaLogical,
            focalLengthMm = focalMm,
            equivalentFocalLengthMm = eqFocalMm,
            hardwareLevel = hwLevelStr,
            supportsRawSensor = hasRaw,
            supportsBurstCapture = supportsBurst,
            supportsTenBitDynamicRange = supportsTenBit,
            supportsEdgeModeOff = supportsEdgeOff,
            supportsNoiseReductionOff = supportsNrOff,
            maxRawWidth = bestRaw?.width ?: 0,
            maxRawHeight = bestRaw?.height ?: 0,
            maxYuvWidth = bestYuv?.width ?: 0,
            maxYuvHeight = bestYuv?.height ?: 0,
            defaultCaptureTier = defaultTier,
            zoomRatioForLogical = 1.0f
        )
    }

    private fun pickBoundedSize(sizes: List<Size>): Size? {
        if (sizes.isEmpty()) return null
        val bounded = sizes.filter { maxOf(it.width, it.height) <= MAX_PREFERRED_LONG_EDGE }
        val pool = if (bounded.isNotEmpty()) bounded else sizes
        return pool.maxByOrNull { it.width.toLong() * it.height.toLong() }
    }

    private fun formatOpticalZoomLabel(eqFocalMm: Int, mainEqFocalMm: Int, explicitRatio: Float? = null): String {
        val ratio = explicitRatio ?: (eqFocalMm.toFloat() / mainEqFocalMm.coerceAtLeast(1).toFloat())
        return when {
            ratio < 0.92f -> String.format(java.util.Locale.US, "%.1fx", ratio)
            ratio <= 1.25f -> "1x"
            ratio >= 4.4f || abs(ratio - ratio.roundToInt()) <= 0.22f -> "${ratio.roundToInt()}x"
            else -> String.format(java.util.Locale.US, "%.1fx", ratio)
        }
    }

    private fun hardwareLevelName(level: Int): String = when (level) {
        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> "EXTERNAL"
        else -> "UNKNOWN($level)"
    }
}
