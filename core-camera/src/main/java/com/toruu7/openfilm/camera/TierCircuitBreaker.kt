package com.toruu7.openfilm.camera

import android.content.Context
import android.os.Build
import com.toruu7.openfilm.contract.CaptureTier
import com.toruu7.openfilm.contract.FallbackReason
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
private data class CircuitBreakerState(
    val appVersion: String,
    val osBuildFingerprint: String,
    val demotedTiers: MutableMap<String, CaptureTier> = mutableMapOf(),
    val consecutiveFailures: MutableMap<String, Int> = mutableMapOf(),
    val manualOverrides: MutableMap<String, CaptureTier> = mutableMapOf(),
    val armedSentinelCameraId: String? = null,
    val armedSentinelTier: CaptureTier? = null
)

/**
 * Offline crash-loop circuit breaker persisted per (appVersion, osBuildFingerprint, cameraId).
 * If native HDR+ or GPU processing crashes while the sentinel is armed, the next launch automatically
 * steps that lens down one tier. Auto-resets on app update or Android OTA update.
 */
class TierCircuitBreaker(
    context: Context,
    private val appVersion: String
) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    private val stateFile = File(context.noBackupFilesDir, "openfilm_tier_circuit_breaker.json")
    private val osFingerprint = Build.FINGERPRINT ?: "unknown"
    private var state: CircuitBreakerState = loadAndRecover()

    @Synchronized
    private fun loadAndRecover(): CircuitBreakerState {
        val loaded = runCatching {
            if (stateFile.exists()) {
                json.decodeFromString<CircuitBreakerState>(stateFile.readText())
            } else null
        }.getOrNull()

        if (loaded == null || loaded.appVersion != appVersion || loaded.osBuildFingerprint != osFingerprint) {
            val fresh = CircuitBreakerState(appVersion = appVersion, osBuildFingerprint = osFingerprint)
            persist(fresh)
            return fresh
        }

        // If process died while sentinel was armed, automatically step down that lens tier
        val crashedCamera = loaded.armedSentinelCameraId
        val crashedTier = loaded.armedSentinelTier
        if (crashedCamera != null && crashedTier != null) {
            val steppedDown = nextSaferTier(crashedTier)
            loaded.demotedTiers[crashedCamera] = steppedDown
            val recovered = loaded.copy(armedSentinelCameraId = null, armedSentinelTier = null)
            persist(recovered)
            return recovered
        }
        return loaded
    }

    @Synchronized
    fun resolveTier(cameraId: String, defaultTier: CaptureTier): Pair<CaptureTier, FallbackReason> {
        state.manualOverrides[cameraId]?.let { overrideTier ->
            return overrideTier to FallbackReason.USER_OVERRIDE
        }
        state.demotedTiers[cameraId]?.let { demoted ->
            if (demoted.ordinal > defaultTier.ordinal) {
                return demoted to FallbackReason.CIRCUIT_BREAKER_TRIPPED
            }
        }
        return defaultTier to FallbackReason.NONE
    }

    @Synchronized
    fun armSentinel(cameraId: String, tier: CaptureTier) {
        state = state.copy(armedSentinelCameraId = cameraId, armedSentinelTier = tier)
        persist(state)
    }

    @Synchronized
    fun disarmSentinelSuccess(cameraId: String) {
        state.consecutiveFailures[cameraId] = 0
        state = state.copy(armedSentinelCameraId = null, armedSentinelTier = null)
        persist(state)
    }

    @Synchronized
    fun recordCaptureFailure(cameraId: String, attemptedTier: CaptureTier): CaptureTier {
        val count = (state.consecutiveFailures[cameraId] ?: 0) + 1
        state.consecutiveFailures[cameraId] = count
        var resultingTier = attemptedTier
        if (count >= 2) {
            resultingTier = nextSaferTier(attemptedTier)
            state.demotedTiers[cameraId] = resultingTier
            state.consecutiveFailures[cameraId] = 0
        }
        state = state.copy(armedSentinelCameraId = null, armedSentinelTier = null)
        persist(state)
        return resultingTier
    }

    @Synchronized
    fun setManualOverride(cameraId: String, tier: CaptureTier?) {
        if (tier == null) {
            state.manualOverrides.remove(cameraId)
        } else {
            state.manualOverrides[cameraId] = tier
        }
        persist(state)
    }

    @Synchronized
    fun resetAll() {
        state = CircuitBreakerState(appVersion = appVersion, osBuildFingerprint = osFingerprint)
        persist(state)
    }

    @Synchronized
    fun snapshotDemotedTiers(): Map<String, CaptureTier> = state.demotedTiers.toMap()

    private fun nextSaferTier(current: CaptureTier): CaptureTier = when (current) {
        CaptureTier.HDR_PLUS_RAW -> CaptureTier.SINGLE_RAW
        CaptureTier.SINGLE_RAW -> CaptureTier.TEN_BIT_YUV
        CaptureTier.TEN_BIT_YUV -> CaptureTier.OEM_YUV
        CaptureTier.OEM_YUV -> CaptureTier.SAFE_OEM_YUV
        CaptureTier.SAFE_OEM_YUV -> CaptureTier.SAFE_OEM_YUV
    }

    private fun persist(target: CircuitBreakerState) {
        runCatching {
            val tmp = File(stateFile.parentFile, "${stateFile.name}.tmp")
            tmp.writeText(json.encodeToString(target))
            if (!tmp.renameTo(stateFile)) {
                stateFile.writeText(json.encodeToString(target))
                tmp.delete()
            }
        }
    }
}
