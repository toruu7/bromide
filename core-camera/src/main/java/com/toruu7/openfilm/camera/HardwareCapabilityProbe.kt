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
            // Probe all physical sub-cameras inside the logical rear camera (e.g. S24 camera 0 -> physicals 2=UW, 5=Main, 6=3x Tele).
            // Binding all rear physical lenses through the same logical cameraId keeps CameraDevice open across 0.6x / 1x / 3x!
            val physicalBackLenses = mutableListOf<LensDescriptor>()
            if (mainBack.isViaLogicalMultiCamera && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val mainChars = runCatching { manager.getCameraCharacteristics(mainBack.cameraId) }.getOrNull()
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
            // to the primary 1x sensor (e.g. physId=5 on S24) with full LEVEL_3 HDR_PLUS_RAW support while keeping
            // CameraDevice 0 open for fast in-place switches to physical 0.6x ("2") and physical 3x ("6").
            val physMain = physicalBackLenses
                .filter { it.equivalentFocalLengthMm in 20..36 }
                .minByOrNull { abs(it.equivalentFocalLengthMm - 24) }
            val resolvedMain = mainBack.copy(
                role = LensRole.MAIN_WIDE,
                physicalCameraId = null,
                zoomRatioForLogical = 1.0f
            )
            resolvedLenses += resolvedMain

            // Standalone rear auxiliary cameras (fallback for devices where UW/Tele aren't physical children of logical camera 0)
            val standaloneUw = backCandidates
                .filter { it.cameraId != mainBack.cameraId && it.equivalentFocalLengthMm <= 19 }
                .minByOrNull { it.equivalentFocalLengthMm }

            val standaloneTele = backCandidates
                .filter { it.cameraId != mainBack.cameraId && it.equivalentFocalLengthMm >= 48 }
                .minByOrNull { abs(it.equivalentFocalLengthMm - 70) }

            // 0.6x Ultrawide: prefer physical child inside logical camera 0 (keeps CameraDevice 0 open!), else standalone UW
            val physUw = physicalBackLenses
                .filter { it.physicalCameraId != physMain?.physicalCameraId && it.equivalentFocalLengthMm <= 19 }
                .minByOrNull { it.equivalentFocalLengthMm }
            val resolvedUw = (physUw ?: standaloneUw)?.copy(
                role = LensRole.ULTRAWIDE,
                zoomRatioForLogical = 1.0f
            )
            if (resolvedUw != null) {
                resolvedLenses += resolvedUw
            }

            // 3x Telephoto: ONLY bind a real optical telephoto sensor (physical child inside logical camera 0 or standalone).
            // Never fall back to digitally cropping the 1x main sensor!
            val physTele = physicalBackLenses
                .filter { it.physicalCameraId != physMain?.physicalCameraId && it.equivalentFocalLengthMm >= 48 }
                .minByOrNull { abs(it.equivalentFocalLengthMm - 70) }
            val resolvedTele = (physTele ?: standaloneTele)?.copy(
                role = LensRole.TELEPHOTO,
                zoomRatioForLogical = 1.0f
            )
            if (resolvedTele != null) {
                resolvedLenses += resolvedTele
            }
        }

        if (frontLens != null) {
            resolvedLenses += frontLens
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

    private fun hardwareLevelName(level: Int): String = when (level) {
        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> "EXTERNAL"
        else -> "UNKNOWN($level)"
    }
}
