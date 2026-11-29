package com.toruu7.openfilm.camera

import android.os.Build
import kotlinx.serialization.Serializable

@Serializable
data class DeviceCalibrationOverride(
    val schemaVersion: Int = 1,
    val modelPattern: String,
    val socPattern: String = "*",
    val maxApiLevel: Int = 99,
    val wienerTau: Float = 1.25f,
    val shadowBoost: Float = 0.38f,
    val chromaDenoise: Float = 0.35f,
    val wbRGainMult: Float = 1.0f,
    val wbGGainMult: Float = 1.0f,
    val wbBGainMult: Float = 1.0f,
    val preferredDaylightBurst: Int = 2,
    val preferredLowLightBurst: Int = 4
)

/**
 * Sparse override layer on top of runtime Camera2 CameraCharacteristics.
 * Uncalibrated phones run cleanly with defaults.
 */
object DeviceCalibrationStore {
    private val builtInOverrides = listOf(
        DeviceCalibrationOverride(
            modelPattern = "SM-S921", // Galaxy S24 family (SM-S921W/U/B/N)
            socPattern = "SM8650",
            wienerTau = 1.18f,
            shadowBoost = 0.42f,
            chromaDenoise = 0.32f,
            wbRGainMult = 1.0f,
            wbGGainMult = 0.99f,
            wbBGainMult = 1.01f,
            preferredDaylightBurst = 2,
            preferredLowLightBurst = 4
        )
    )

    fun resolveForCurrentDevice(): DeviceCalibrationOverride {
        val model = Build.MODEL ?: ""
        val soc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MODEL ?: "" else Build.HARDWARE ?: ""
        val api = Build.VERSION.SDK_INT
        return builtInOverrides.firstOrNull { ov ->
            api <= ov.maxApiLevel &&
                model.startsWith(ov.modelPattern, ignoreCase = true) &&
                (ov.socPattern == "*" || soc.contains(ov.socPattern, ignoreCase = true))
        } ?: DeviceCalibrationOverride(modelPattern = "default")
    }
}
