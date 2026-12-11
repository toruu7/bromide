package com.toruu7.openfilm.camera

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.DngCreator
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.view.Surface
import com.toruu7.openfilm.contract.CaptureEngine
import com.toruu7.openfilm.contract.CaptureEngineState
import com.toruu7.openfilm.contract.CaptureOrientationMetadata
import com.toruu7.openfilm.contract.CaptureRequestSpec
import com.toruu7.openfilm.contract.CaptureTier
import com.toruu7.openfilm.contract.CaptureTrace
import com.toruu7.openfilm.contract.CapturedNegative
import com.toruu7.openfilm.contract.DeviceCapabilityReport
import com.toruu7.openfilm.contract.FallbackReason
import com.toruu7.openfilm.contract.LensDescriptor
import com.toruu7.openfilm.contract.LensRole
import com.toruu7.openfilm.contract.ManualExposure
import com.toruu7.openfilm.contract.ManualExposureRange
import com.toruu7.openfilm.contract.PixelBufferFormat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.pow
import kotlin.math.roundToInt

class Camera2CaptureEngine(
    private val context: Context,
    private val appVersion: String
) : CaptureEngine {

    companion object {
        private const val TAG = "OpenFilmCam2"
        private const val CAPTURE_TIMEOUT_MS = 10_000L
        private const val FLASH_PRECAPTURE_TIMEOUT_MS = 1_500L
        // Longest shutter the locked burst may stretch to on its own (about 1/15 s, still hand-holdable)
        private const val BURST_MAX_SHUTTER_NS = 66_000_000L
    }

    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    private val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    private val circuitBreaker = TierCircuitBreaker(context, appVersion)
    private val deviceOverride = DeviceCalibrationStore.resolveForCurrentDevice()

    private val cameraThread = HandlerThread("OpenFilmCamera2").apply { start() }
    private val cameraHandler = Handler(cameraThread.looper)
    private val sessionExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "OpenFilmCam2Session") }
    private val cameraOpsExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "OpenFilmCam2Ops") }
    private val cameraOpsDispatcher = cameraOpsExecutor.asCoroutineDispatcher()
    private val sessionMutex = Mutex()
    private val developMutex = Mutex()
    private val switchGeneration = AtomicLong(0L)
    private val previewFrameCounter = AtomicLong(0L)

    private val _state = MutableStateFlow(CaptureEngineState())
    override val state: StateFlow<CaptureEngineState> = _state.asStateFlow()

    private val _capabilityReport = MutableStateFlow<DeviceCapabilityReport?>(null)
    override val capabilityReport: StateFlow<DeviceCapabilityReport?> = _capabilityReport.asStateFlow()

    @Volatile private var cameraDevice: CameraDevice? = null
    @Volatile private var openCameraId: String? = null
    @Volatile private var openPhysicalCameraId: String? = null
    @Volatile private var captureSession: CameraCaptureSession? = null
    @Volatile private var rawImageReader: ImageReader? = null
    @Volatile private var yuvImageReader: ImageReader? = null
    @Volatile private var activeCharacteristics: CameraCharacteristics? = null
    @Volatile private var logicalCharacteristics: CameraCharacteristics? = null
    private val characteristicsCache = java.util.concurrent.ConcurrentHashMap<String, CameraCharacteristics>()
    @Volatile private var previewSurface: Surface? = null
    @Volatile private var previewSurfaceTexture: SurfaceTexture? = null
    @Volatile private var activePreviewWidth: Int = 1440
    @Volatile private var activePreviewHeight: Int = 1080

    private fun cachedCharacteristics(id: String): CameraCharacteristics? =
        characteristicsCache[id] ?: runCatching { cameraManager.getCameraCharacteristics(id) }.getOrNull()?.also {
            characteristicsCache[id] = it
        }

    @Volatile private var currentEvBias: Float = 0f
    @Volatile private var currentWbKelvin: Int? = null
    @Volatile private var currentFlashEnabled: Boolean = false
    @Volatile private var lastPreviewIso: Int = 100
    @Volatile private var lastPreviewExposureNs: Long = 10_000_000L
    @Volatile private var manualExposure: ManualExposure? = null
    // Tap-to-meter regions, kept across preview rebuilds and used for captures until the lens changes.
    @Volatile private var meteringRegions: Array<MeteringRectangle>? = null
    @Volatile private var meteringCharacteristics: CameraCharacteristics? = null
    // Observes preview results (frame number, AE state) while a flash precapture sequence runs.
    @Volatile private var aeStateObserver: ((Long, Int?) -> Unit)? = null

    @Volatile private var activeLens: LensDescriptor? = null
    @Volatile private var preferredInitialLensRole: LensRole? = null
    private var activeTier: CaptureTier = CaptureTier.OEM_YUV
    private var activeFallbackReason: FallbackReason = FallbackReason.NONE
    private val recoveryScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + Dispatchers.Default
    )
    @Volatile private var recoveryJob: kotlinx.coroutines.Job? = null
    @Volatile private var watchdogJob: kotlinx.coroutines.Job? = null

    fun setPreferredInitialLensRole(role: LensRole?) {
        preferredInitialLensRole = role
    }

    override suspend fun initialize(): DeviceCapabilityReport = withContext(Dispatchers.Default) {
        NativeHdrPlusBridge.ensureLoaded()
        val report = HardwareCapabilityProbe.probe(context, appVersion)
        _capabilityReport.value = report
        val defaultLens = preferredInitialLensRole?.let { pref -> report.lenses.firstOrNull { it.role == pref } }
            ?: report.lenses.firstOrNull { it.role == LensRole.MAIN_WIDE }
            ?: report.lenses.firstOrNull()
        _state.value = _state.value.copy(
            availableLenses = report.lenses,
            activeLens = defaultLens
        )
        if (defaultLens != null && previewSurface?.isValid == true && !isPaused) {
            openLensWithRetry(defaultLens, expectedGen = switchGeneration.get())
        }
        report
    }

    @Volatile private var previewPausedForOverlay: Boolean = false
    @Volatile private var pausedForLifecycle: Boolean = false

    private val isPaused: Boolean
        get() = previewPausedForOverlay || pausedForLifecycle

    suspend fun attachPreviewSurface(surfaceTexture: SurfaceTexture, surface: Surface) = withContext(cameraOpsDispatcher) {
        previewSurfaceTexture = surfaceTexture
        previewSurface = surface
        if (isPaused) return@withContext
        val targetLens = activeLens
            ?: _state.value.activeLens
            ?: _capabilityReport.value?.lenses?.firstOrNull { it.role == LensRole.MAIN_WIDE }
            ?: _capabilityReport.value?.lenses?.firstOrNull()
        if (targetLens != null) {
            openLensWithRetry(targetLens, expectedGen = switchGeneration.get())
        }
    }

    suspend fun attachPreviewSurface(surface: Surface) = withContext(cameraOpsDispatcher) {
        previewSurface = surface
        if (isPaused) return@withContext
        val targetLens = activeLens
            ?: _state.value.activeLens
            ?: _capabilityReport.value?.lenses?.firstOrNull { it.role == LensRole.MAIN_WIDE }
            ?: _capabilityReport.value?.lenses?.firstOrNull()
        if (targetLens != null) {
            openLensWithRetry(targetLens, expectedGen = switchGeneration.get())
        }
    }

    suspend fun detachPreviewSurface() = withContext(cameraOpsDispatcher) {
        watchdogJob?.cancel()
        sessionMutex.withLock {
            previewSurface = null
            previewSurfaceTexture = null
            closeCameraLocked()
            _state.value = _state.value.copy(isReady = false, isCapturing = false)
        }
    }

    /**
     * Releases the active Camera2 hardware session while full-screen overlays (Film Roll / Darkroom)
     * are open so OEMs (e.g. Samsung One UI) immediately unlock 120 Hz display rendering and stop
     * sensor power/heat draw, then resumes seamlessly on the saved surface upon returning.
     */
    suspend fun setPreviewPaused(paused: Boolean) {
        if (previewPausedForOverlay == paused && (!paused || cameraDevice == null)) return
        previewPausedForOverlay = paused
        reconcileCameraPauseState()
    }

    /**
     * Releases Camera2 cleanly on Activity.onPause (preventing Android CameraService from blocking
     * or evicting a backgrounded handle with ERROR_CAMERA_DISABLED) and re-opens smoothly onResume.
     */
    suspend fun setLifecyclePaused(paused: Boolean) {
        pausedForLifecycle = paused
        reconcileCameraPauseState()
    }

    private suspend fun reconcileCameraPauseState() = withContext(cameraOpsDispatcher) {
        if (isPaused) {
            watchdogJob?.cancel()
            recoveryJob?.cancel()
            sessionMutex.withLock {
                closeCameraLocked()
                _state.value = _state.value.copy(isReady = false, isCapturing = false)
            }
        } else {
            val surface = previewSurface?.takeIf { it.isValid } ?: return@withContext
            val targetLens = activeLens
                ?: _state.value.activeLens
                ?: _capabilityReport.value?.lenses?.firstOrNull { it.role == LensRole.MAIN_WIDE }
                ?: _capabilityReport.value?.lenses?.firstOrNull()
                ?: return@withContext
            openLensWithRetry(targetLens, expectedGen = switchGeneration.get())
        }
    }

    private fun isSuperseded(expectedGen: Long?): Boolean =
        expectedGen != null && switchGeneration.get() != expectedGen

    /**
     * Opens the lens off the main thread with automatic short retries (handles brief ERROR_CAMERA_IN_USE /
     * ERROR_CAMERA_DISABLED / HAL drain windows on unlock, app switch, or rapid front<->rear lens flips).
     * Forces a clean fresh CameraDevice reopen on retry attempts so wedged multi-camera sessions never stick.
     */
    private suspend fun openLensWithRetry(
        lens: LensDescriptor,
        expectedGen: Long? = null,
        maxAttempts: Int = 4,
        forceFreshFirstAttempt: Boolean = false
    ) = withContext(cameraOpsDispatcher) {
        for (attempt in 0 until maxAttempts) {
            if (isPaused || isSuperseded(expectedGen)) return@withContext
            openLensInternal(
                lens = lens,
                expectedGen = expectedGen,
                forceFreshReopen = forceFreshFirstAttempt || attempt > 0
            )
            if (_state.value.isReady && cameraDevice != null && captureSession != null) return@withContext
            if (isPaused || isSuperseded(expectedGen)) return@withContext
            if (attempt < maxAttempts - 1) {
                kotlinx.coroutines.delay(220L * (attempt + 1))
            }
        }
    }

    /**
     * Signals any in-flight retry or tier step-down on a previous lens to yield immediately
     * when the user has already tapped a newer lens.
     */
    fun preemptPendingSwitch() {
        switchGeneration.incrementAndGet()
    }

    override suspend fun switchLens(role: LensRole) {
        val target = _state.value.availableLenses.firstOrNull { it.role == role } ?: return
        // Metering regions are in the old sensor's coordinates and the scene framing changes anyway
        meteringRegions = null
        meteringCharacteristics = null
        // Bump generation immediately BEFORE entering cameraOpsDispatcher so any superseded retry/step-down exits early!
        val gen = switchGeneration.incrementAndGet()
        withContext(cameraOpsDispatcher) {
            openLensWithRetry(target, expectedGen = gen, maxAttempts = 3)
            // Safety net: if an auxiliary sensor still failed all retries and user hasn't switched away,
            // recover cleanly onto 1x Main Wide instead of leaving the viewfinder stuck black!
            if (!isPaused && !isSuperseded(gen) &&
                !(_state.value.isReady && cameraDevice != null && captureSession != null) &&
                target.role != LensRole.MAIN_WIDE
            ) {
                val mainFallback = _state.value.availableLenses.firstOrNull { it.role == LensRole.MAIN_WIDE }
                if (mainFallback != null) {
                    Log.w(TAG, "Lens ${target.role.label} failed after retries; recovering onto 1x Main Wide")
                    openLensWithRetry(mainFallback, expectedGen = gen, maxAttempts = 2, forceFreshFirstAttempt = true)
                }
            }
        }
    }

    override fun setExposureBias(ev: Float) {
        currentEvBias = ev.coerceIn(-3.0f, 3.0f)
        cameraHandler.post { updateRepeatingPreview() }
    }

    override fun setWhiteBalanceKelvin(kelvin: Int?) {
        currentWbKelvin = kelvin?.coerceIn(2400, 8500)
    }

    override fun setFlashEnabled(enabled: Boolean) {
        currentFlashEnabled = enabled
    }

    override fun setManualExposure(exposure: ManualExposure?) {
        manualExposure = exposure
        _state.value = _state.value.copy(manualExposure = exposure.takeIf { _state.value.manualExposureRange != null })
        cameraHandler.post { updateRepeatingPreview() }
    }

    override fun currentMeteredExposure(): ManualExposure? =
        manualExposure ?: ManualExposure(lastPreviewIso, lastPreviewExposureNs)

    private fun manualRangeOf(chars: CameraCharacteristics?): ManualExposureRange? {
        chars ?: return null
        val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: return null
        if (CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR !in caps) return null
        val iso = chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE) ?: return null
        val exp = chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE) ?: return null
        return ManualExposureRange(iso.lower, iso.upper, exp.lower, exp.upper)
    }

    private fun publishManualExposureRange() {
        val range = manualRangeOf(activeCharacteristics)
        _state.value = _state.value.copy(
            manualExposureRange = range,
            manualExposure = manualExposure.takeIf { range != null }
        )
    }

    /** Fixed sensor exposure for a request. Returns false (and changes nothing) without MANUAL_SENSOR. */
    private fun applySensorExposure(builder: CaptureRequest.Builder, chars: CameraCharacteristics, exposure: SensorExposure): Boolean {
        val range = manualRangeOf(chars) ?: return false
        val iso = exposure.iso.coerceIn(range.isoMin, range.isoMax)
        val exp = exposure.exposureNs.coerceIn(range.exposureMinNs, range.exposureMaxNs)
        builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
        builder.set(CaptureRequest.SENSOR_SENSITIVITY, iso)
        builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, exp)
        // The HAL raises this to the stream's minimum frame duration where needed
        builder.set(CaptureRequest.SENSOR_FRAME_DURATION, exp)
        return true
    }

    private fun applyMeteringRegions(builder: CaptureRequest.Builder, chars: CameraCharacteristics) {
        val regions = meteringRegions ?: return
        if (meteringCharacteristics !== chars) return
        if ((chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0) > 0) {
            builder.set(CaptureRequest.CONTROL_AF_REGIONS, regions)
        }
        if ((chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0) > 0) {
            builder.set(CaptureRequest.CONTROL_AE_REGIONS, regions)
        }
    }

    override fun triggerTapToFocus(normX: Float, normY: Float) {
        cameraHandler.post {
            val session = captureSession ?: return@post
            val device = cameraDevice ?: return@post
            val chars = activeCharacteristics ?: return@post
            val surface = previewSurface?.takeIf { it.isValid } ?: return@post
            val activeArray = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return@post

            // normX/normY are in the upright (portrait) preview frame, but metering regions live in the
            // landscape sensor active-array space: undo the preview mirror and sensor rotation first.
            val (sensorX, sensorY) = uprightPreviewToSensorNorm(normX, normY, chars)
            val cx = (sensorX.coerceIn(0.05f, 0.95f) * activeArray.width()).roundToInt()
            val cy = (sensorY.coerceIn(0.05f, 0.95f) * activeArray.height()).roundToInt()
            val half = (minOf(activeArray.width(), activeArray.height()) * 0.08f).roundToInt()
            val rect = Rect(
                (cx - half).coerceIn(0, activeArray.width() - 1),
                (cy - half).coerceIn(0, activeArray.height() - 1),
                (cx + half).coerceIn(1, activeArray.width()),
                (cy + half).coerceIn(1, activeArray.height())
            )
            meteringRegions = arrayOf(MeteringRectangle(rect, MeteringRectangle.METERING_WEIGHT_MAX - 100))
            meteringCharacteristics = chars

            runCatching {
                // buildPreviewRequest applies the stored regions to both the trigger and the repeating request
                val builder = buildPreviewRequest(device, surface, chars)
                if ((chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0) > 0) {
                    builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
                    builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
                }
                session.capture(builder.build(), null, cameraHandler)
                session.setRepeatingRequest(buildPreviewRequest(device, surface, chars).build(), previewCallback, cameraHandler)
            }
        }
    }

    /**
     * Maps a normalized point in the upright portrait preview to normalized sensor (active array)
     * coordinates. Uses the same mirror-then-rotate convention as the IDT shader, so a tap lands on
     * the same scene point that ends up at that position in the developed photo.
     */
    private fun uprightPreviewToSensorNorm(normX: Float, normY: Float, chars: CameraCharacteristics): Pair<Float, Float> {
        val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val isFront = chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
        val u = if (isFront) 1f - normX else normX
        val v = normY
        return when (((sensorOrientation / 90) % 4 + 4) % 4) {
            1 -> v to (1f - u)
            2 -> (1f - u) to (1f - v)
            3 -> (1f - v) to u
            else -> u to v
        }
    }

    override fun setTierOverride(cameraId: String, tier: CaptureTier?) {
        circuitBreaker.setManualOverride(cameraId, tier)
    }

    override fun resetCircuitBreakers() {
        circuitBreaker.resetAll()
    }

    fun snapshotDemotedTiers(): Map<String, CaptureTier> = circuitBreaker.snapshotDemotedTiers()

    private fun LensDescriptor.tierKey(): String =
        if (physicalCameraId != null) "$cameraId:$physicalCameraId" else cameraId

    private suspend fun openLensInternal(
        lens: LensDescriptor,
        expectedGen: Long? = null,
        forceFreshReopen: Boolean = false
    ) = sessionMutex.withLock {
        watchdogJob?.cancel()
        if (isPaused || isSuperseded(expectedGen)) {
            if (isPaused) {
                activeLens = lens
                _state.value = _state.value.copy(activeLens = lens, isReady = false)
            }
            return
        }
        val surface = previewSurface?.takeIf { it.isValid } ?: run {
            activeLens = lens
            _state.value = _state.value.copy(activeLens = lens, isReady = false)
            return
        }

        val (resolvedTier, reason) = circuitBreaker.resolveTier(lens.tierKey(), lens.defaultCaptureTier)

        // FAST PATH 1: Already on this exact cameraId + physicalCameraId with valid reader & live session
        val needsRaw = resolvedTier == CaptureTier.HDR_PLUS_RAW || resolvedTier == CaptureTier.SINGLE_RAW
        val hasNeededReader = if (needsRaw) rawImageReader != null else yuvImageReader != null
        if (!forceFreshReopen && cameraDevice != null && captureSession != null &&
            openCameraId == lens.cameraId && openPhysicalCameraId == lens.physicalCameraId && hasNeededReader
        ) {
            activeLens = lens
            activeTier = resolvedTier
            activeFallbackReason = reason
            if (updateRepeatingPreview()) {
                _state.value = _state.value.copy(
                    isReady = true,
                    activeLens = lens,
                    activeTier = resolvedTier,
                    lastFallbackReason = reason,
                    lastError = null
                )
                schedulePreviewWatchdog(lens, expectedGen)
                return
            }
            // Session/device died silently: purge zombie handles and fall through to clean reopen!
            Log.w(TAG, "Fast-path preview failed on ${lens.role.label}; purging stale camera handles and reopening")
            closeCameraLocked()
        }

        val switchStartMs = SystemClock.elapsedRealtime()
        var targetLens = lens
        activeLens = targetLens
        activeTier = resolvedTier
        activeFallbackReason = reason

        val reuseOpenDevice = !forceFreshReopen && cameraDevice != null && openCameraId == targetLens.cameraId
        _state.value = _state.value.copy(
            isReady = false,
            activeLens = targetLens,
            activeTier = resolvedTier,
            lastFallbackReason = reason,
            lastError = null
        )

        val logChars = cachedCharacteristics(targetLens.cameraId)
        val physChars = targetLens.physicalCameraId?.let { pid -> cachedCharacteristics(pid) }
        if (logChars == null) {
            _state.value = _state.value.copy(lastError = "Unable to inspect camera ${targetLens.cameraId}")
            return
        }
        logicalCharacteristics = logChars
        activeCharacteristics = physChars ?: logChars
        publishManualExposureRange()

        // FAST PATH 2: Same logical CameraDevice (e.g. S24 cameraId="0" switching physical 2 <-> 5 <-> 6).
        // Keep CameraDevice OPEN, stop repeating cleanly, and replace CaptureSession in-place!
        var device = if (reuseOpenDevice) {
            runCatching { captureSession?.stopRepeating() }
            cameraDevice!!
        } else {
            closeCameraLocked()
            val opened = openCameraDevice(targetLens.cameraId)
            if (opened == null) {
                _state.value = _state.value.copy(lastError = "Failed to open camera ${targetLens.cameraId}")
                return
            }
            cameraDevice = opened
            openCameraId = targetLens.cameraId
            if (isPaused || isSuperseded(expectedGen) || previewSurface?.isValid != true) {
                if (isPaused || previewSurface?.isValid != true) closeCameraLocked()
                return
            }
            opened
        }

        var configuredResult = configureWithTierStepDownLocked(device, targetLens, surface, resolvedTier, reason, expectedGen)
        // Self-healing fallback: if reusing an open device failed (e.g. HAL died, wedged waitUntilIdle, or evicted mid-switch),
        // close cleanly, open a fresh CameraDevice, and retry configuration once!
        if (configuredResult == null && reuseOpenDevice && !isPaused && !isSuperseded(expectedGen)) {
            Log.w(TAG, "Reused CameraDevice failed to reconfigure; closing and reopening camera ${targetLens.cameraId}")
            closeCameraLocked()
            val fresh = openCameraDevice(targetLens.cameraId)
            if (fresh != null) {
                device = fresh
                cameraDevice = fresh
                openCameraId = targetLens.cameraId
                if (isPaused || isSuperseded(expectedGen) || previewSurface?.isValid != true) {
                    if (isPaused || previewSurface?.isValid != true) closeCameraLocked()
                    return
                }
                configuredResult = configureWithTierStepDownLocked(fresh, targetLens, surface, resolvedTier, reason, expectedGen)
            }
        }
        if (isPaused) {
            closeCameraLocked()
            return
        }
        if (isSuperseded(expectedGen)) {
            return
        }
        if (configuredResult != null) {
            activeLens = targetLens
            openPhysicalCameraId = targetLens.physicalCameraId
            activeTier = configuredResult.first
            activeFallbackReason = configuredResult.second
            if (updateRepeatingPreview()) {
                val elapsed = SystemClock.elapsedRealtime() - switchStartMs
                Log.i(
                    TAG,
                    "Lens ready: role=${targetLens.role.label} id=${targetLens.cameraId} phys=${targetLens.physicalCameraId} " +
                        "tier=$activeTier preview=${activePreviewWidth}x${activePreviewHeight} reuseDevice=$reuseOpenDevice in ${elapsed}ms"
                )
                _state.value = _state.value.copy(
                    isReady = true,
                    activeLens = targetLens,
                    activeTier = activeTier,
                    lastFallbackReason = activeFallbackReason,
                    lastError = null
                )
                schedulePreviewWatchdog(targetLens, expectedGen)
                return
            }
            Log.w(TAG, "Repeating preview failed right after configure on ${targetLens.role.label}; closing stale handle")
            closeCameraLocked()
            _state.value = _state.value.copy(isReady = false, lastError = "Preview failed to start on ${targetLens.role.label}")
            return
        }

        // FALLBACK A: If explicit physicalId on MAIN_WIDE failed (OEM quirk), fall back to logical default (still 1x main, no crop)
        if (targetLens.physicalCameraId != null && targetLens.role == LensRole.MAIN_WIDE && !isSuperseded(expectedGen)) {
            val logicalMain = targetLens.copy(physicalCameraId = null)
            activeCharacteristics = logChars
            publishManualExposureRange()
            val mainFallback = configureWithTierStepDownLocked(device, logicalMain, surface, resolvedTier, reason, expectedGen)
            if (mainFallback != null) {
                activeLens = logicalMain
                openPhysicalCameraId = null
                activeTier = mainFallback.first
                activeFallbackReason = mainFallback.second
                if (updateRepeatingPreview()) {
                    _state.value = _state.value.copy(
                        isReady = true,
                        activeLens = logicalMain,
                        activeTier = activeTier,
                        lastFallbackReason = activeFallbackReason,
                        lastError = null
                    )
                    schedulePreviewWatchdog(logicalMain, expectedGen)
                    return
                }
            }
        }

        // FALLBACK B: If physicalId (e.g. "2" ultrawide) is also exposed as a public standalone camera ID, open it directly!
        val pid = targetLens.physicalCameraId
        val publicIds = runCatching { cameraManager.cameraIdList.toList() }.getOrElse { emptyList() }
        if (pid != null && pid != targetLens.cameraId && publicIds.contains(pid) && !isSuperseded(expectedGen)) {
            Log.w(TAG, "Physical session ${targetLens.cameraId}/$pid failed; falling back to standalone camera $pid")
            closeCameraLocked()
            val standaloneChars = runCatching { cameraManager.getCameraCharacteristics(pid) }.getOrNull()
            val standaloneDevice = openCameraDevice(pid)
            if (standaloneChars != null && standaloneDevice != null) {
                val standaloneLens = targetLens.copy(cameraId = pid, physicalCameraId = null, isViaLogicalMultiCamera = false)
                cameraDevice = standaloneDevice
                openCameraId = pid
                openPhysicalCameraId = null
                logicalCharacteristics = standaloneChars
                activeCharacteristics = standaloneChars
                publishManualExposureRange()
                val fb = configureWithTierStepDownLocked(standaloneDevice, standaloneLens, surface, resolvedTier, reason, expectedGen)
                if (fb != null) {
                    activeLens = standaloneLens
                    activeTier = fb.first
                    activeFallbackReason = fb.second
                    if (updateRepeatingPreview()) {
                        _state.value = _state.value.copy(
                            isReady = true,
                            activeLens = standaloneLens,
                            activeTier = activeTier,
                            lastFallbackReason = activeFallbackReason,
                            lastError = null
                        )
                        schedulePreviewWatchdog(standaloneLens, expectedGen)
                        return
                    }
                }
            }
        }

        closeCameraLocked()
        _state.value = _state.value.copy(
            isReady = false,
            lastError = "Camera session could not be configured on lens ${lens.role.label}"
        )
    }

    /**
     * Verifies that Camera2 preview frames are genuinely arriving after a lens switch.
     * If an OEM HAL silently stalls after onConfigured without throwing onError, forces a clean fresh reopen!
     */
    private fun schedulePreviewWatchdog(lens: LensDescriptor, expectedGen: Long?) {
        val baselineFrames = previewFrameCounter.get()
        watchdogJob?.cancel()
        watchdogJob = recoveryScope.launch {
            kotlinx.coroutines.delay(1_800L)
            if (isPaused || isSuperseded(expectedGen) || _state.value.isCapturing) return@launch
            if (cameraDevice != null && activeLens?.role == lens.role && previewFrameCounter.get() == baselineFrames) {
                Log.w(TAG, "Preview watchdog: 0 frames after 1800ms on ${lens.role.label}; forcing clean fresh reopen")
                openLensWithRetry(lens, expectedGen = expectedGen, maxAttempts = 2, forceFreshFirstAttempt = true)
            }
        }
    }

    private suspend fun configureWithTierStepDownLocked(
        device: CameraDevice,
        lens: LensDescriptor,
        surface: Surface,
        startTier: CaptureTier,
        startReason: FallbackReason,
        expectedGen: Long? = null
    ): Pair<CaptureTier, FallbackReason>? {
        var tryTier = startTier
        var tryReason = startReason
        while (true) {
            if (isPaused || isSuperseded(expectedGen) || cameraDevice !== device || !surface.isValid) {
                return null
            }
            val ok = configureSessionLocked(device, lens, surface, tryTier)
            if (ok) return tryTier to tryReason
            if (isPaused || isSuperseded(expectedGen) || cameraDevice !== device || !surface.isValid) {
                return null
            }
            Log.w(TAG, "Session configure failed for camera=${lens.cameraId} phys=${lens.physicalCameraId} tier=$tryTier; stepping down")
            tryReason = FallbackReason.CAPTURE_SESSION_FAILED
            tryTier = when (tryTier) {
                CaptureTier.HDR_PLUS_RAW -> CaptureTier.SINGLE_RAW
                CaptureTier.SINGLE_RAW -> CaptureTier.OEM_YUV
                CaptureTier.TEN_BIT_YUV -> CaptureTier.OEM_YUV
                CaptureTier.OEM_YUV -> CaptureTier.SAFE_OEM_YUV
                CaptureTier.SAFE_OEM_YUV -> return null
            }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun openCameraDevice(cameraId: String): CameraDevice? {
        val deferred = CompletableDeferred<CameraDevice?>()
        runCatching {
            cameraManager.openCamera(
                cameraId,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        if (!deferred.isCompleted) deferred.complete(camera)
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        Log.w(TAG, "Camera $cameraId disconnected by OS/policy; clearing handle")
                        runCatching { camera.close() }
                        clearDeadCameraReference(camera, scheduleForegroundRecovery = false)
                        if (!deferred.isCompleted) deferred.complete(null)
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        Log.e(TAG, "Camera $cameraId error=$error; clearing handle")
                        runCatching { camera.close() }
                        val transientHardwareError =
                            error == CameraDevice.StateCallback.ERROR_CAMERA_DEVICE ||
                            error == CameraDevice.StateCallback.ERROR_CAMERA_SERVICE
                        clearDeadCameraReference(camera, scheduleForegroundRecovery = transientHardwareError)
                        if (!deferred.isCompleted) deferred.complete(null)
                    }

                    override fun onClosed(camera: CameraDevice) {
                        clearDeadCameraReference(camera, scheduleForegroundRecovery = false)
                    }
                },
                cameraHandler
            )
        }.onFailure {
            Log.e(TAG, "openCamera exception", it)
            if (!deferred.isCompleted) deferred.complete(null)
        }
        return withTimeoutOrNull(6_000L) { deferred.await() }
    }

    /**
     * Immediately purges zombie CameraDevice / CaptureSession references whenever Android disconnects
     * or errors a camera handle asynchronously, so future opens/resumes never try to reuse a dead handle!
     */
    private fun clearDeadCameraReference(deadCamera: CameraDevice, scheduleForegroundRecovery: Boolean) {
        if (cameraDevice === deadCamera) {
            cameraDevice = null
            captureSession = null
            openCameraId = null
            openPhysicalCameraId = null
            runCatching { rawImageReader?.close() }
            rawImageReader = null
            runCatching { yuvImageReader?.close() }
            yuvImageReader = null
            _state.value = _state.value.copy(isReady = false, isCapturing = false)
            if (scheduleForegroundRecovery && !isPaused && previewSurface?.isValid == true) {
                val lensToRecover = activeLens
                if (lensToRecover != null) {
                    recoveryJob?.cancel()
                    recoveryJob = recoveryScope.launch {
                        kotlinx.coroutines.delay(380L)
                        if (!isPaused && cameraDevice == null && previewSurface?.isValid == true) {
                            Log.i(TAG, "Auto-recovering camera session on ${lensToRecover.role.label} after transient error")
                            openLensWithRetry(lensToRecover)
                        }
                    }
                }
            }
        }
    }

    private fun selectOptimalPreviewSize(lens: LensDescriptor, chars: CameraCharacteristics?): android.util.Size {
        val targetAspect = when {
            lens.maxRawWidth > 0 && lens.maxRawHeight > 0 ->
                maxOf(lens.maxRawWidth, lens.maxRawHeight).toFloat() / minOf(lens.maxRawWidth, lens.maxRawHeight).toFloat()
            lens.maxYuvWidth > 0 && lens.maxYuvHeight > 0 ->
                maxOf(lens.maxYuvWidth, lens.maxYuvHeight).toFloat() / minOf(lens.maxYuvWidth, lens.maxYuvHeight).toFloat()
            else -> 4f / 3f
        }
        val map = chars?.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?: logicalCharacteristics?.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val sizes = map?.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty()
        if (sizes.isEmpty()) return android.util.Size(1440, 1080)

        val aspectMatched = sizes.filter { s ->
            val longEdge = maxOf(s.width, s.height)
            val shortEdge = minOf(s.width, s.height)
            longEdge in 960..1920 && shortEdge >= 720 &&
                kotlin.math.abs((longEdge.toFloat() / shortEdge.toFloat()) - targetAspect) <= 0.04f
        }
        if (aspectMatched.isNotEmpty()) {
            return aspectMatched.minByOrNull { kotlin.math.abs(maxOf(it.width, it.height) - 1440) }!!
        }
        val bounded = sizes.filter { maxOf(it.width, it.height) in 960..1920 }
        val pool = if (bounded.isNotEmpty()) bounded else sizes
        return pool.minByOrNull { s ->
            val longEdge = maxOf(s.width, s.height).toFloat()
            val shortEdge = minOf(s.width, s.height).coerceAtLeast(1).toFloat()
            kotlin.math.abs((longEdge / shortEdge) - targetAspect)
        } ?: android.util.Size(1440, 1080)
    }

    private suspend fun configureSessionLocked(
        device: CameraDevice,
        lens: LensDescriptor,
        preview: Surface,
        tier: CaptureTier
    ): Boolean {
        // Defer closing previous ImageReaders until AFTER the new CaptureSession finishes configuring
        // so the Camera2 HAL can pipeline session replacement cleanly without stalling in-flight buffers!
        if (!preview.isValid) {
            Log.w(TAG, "Preview surface invalid before configureSessionLocked; aborting session configure")
            return false
        }
        // Re-lock SurfaceTexture to an exact sensor-matched preview stream size (e.g. 1440x1080 4:3)
        // right before createCaptureSession so TextureView resizes never cause Camera2 to snap to 1088x1088 (1:1)!
        val chosenPreview = selectOptimalPreviewSize(lens, activeCharacteristics)
        activePreviewWidth = chosenPreview.width
        activePreviewHeight = chosenPreview.height
        runCatching { previewSurfaceTexture?.setDefaultBufferSize(chosenPreview.width, chosenPreview.height) }
        if (_state.value.previewBufferWidth != chosenPreview.width || _state.value.previewBufferHeight != chosenPreview.height) {
            _state.value = _state.value.copy(
                previewBufferWidth = chosenPreview.width,
                previewBufferHeight = chosenPreview.height
            )
        }

        val oldRaw = rawImageReader
        val oldYuv = yuvImageReader
        val physId = lens.physicalCameraId

        // Lightweight 2-surface session bound to the exact physical sensor (PREVIEW + RAW or PREVIEW + YUV)
        val useRaw = (tier == CaptureTier.HDR_PLUS_RAW || tier == CaptureTier.SINGLE_RAW) &&
            lens.supportsRawSensor && lens.maxRawWidth > 0
        if (useRaw) {
            val rawR = ImageReader.newInstance(
                lens.maxRawWidth, lens.maxRawHeight, ImageFormat.RAW_SENSOR,
                if (tier == CaptureTier.HDR_PLUS_RAW) 5 else 2
            )
            val session = createSession(device, listOf(preview, rawR.surface), physId)
            if (session != null) {
                rawImageReader = rawR
                yuvImageReader = null
                captureSession = session
                openPhysicalCameraId = physId
                runCatching { oldRaw?.close() }
                runCatching { oldYuv?.close() }
                return true
            }
            rawR.close()
            return false
        } else {
            val yuvW = lens.maxYuvWidth.coerceAtLeast(1920)
            val yuvH = lens.maxYuvHeight.coerceAtLeast(1080)
            val yuvR = ImageReader.newInstance(yuvW, yuvH, ImageFormat.YUV_420_888, 2)
            val session = createSession(device, listOf(preview, yuvR.surface), physId)
            if (session != null) {
                rawImageReader = null
                yuvImageReader = yuvR
                captureSession = session
                openPhysicalCameraId = physId
                runCatching { oldRaw?.close() }
                runCatching { oldYuv?.close() }
                return true
            }
            yuvR.close()
            return false
        }
    }

    private suspend fun createSession(
        device: CameraDevice,
        surfaces: List<Surface>,
        physicalCameraId: String?
    ): CameraCaptureSession? {
        val deferred = CompletableDeferred<CameraCaptureSession?>()
        val configs = surfaces.map { surf ->
            OutputConfiguration(surf).apply {
                if (physicalCameraId != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    setPhysicalCameraId(physicalCameraId)
                }
            }
        }
        val sessionConfig = SessionConfiguration(
            SessionConfiguration.SESSION_REGULAR,
            configs,
            sessionExecutor,
            object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    if (!deferred.isCompleted) deferred.complete(session)
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    if (!deferred.isCompleted) deferred.complete(null)
                }

                override fun onClosed(session: CameraCaptureSession) {
                    if (captureSession === session) {
                        captureSession = null
                    }
                }
            }
        )
        runCatching { device.createCaptureSession(sessionConfig) }.onFailure {
            Log.e(TAG, "createCaptureSession threw (phys=$physicalCameraId)", it)
            if (!deferred.isCompleted) deferred.complete(null)
        }
        return withTimeoutOrNull(4_000L) { deferred.await() }
    }

    private fun buildPreviewRequest(
        device: CameraDevice,
        surface: Surface,
        chars: CameraCharacteristics
    ): CaptureRequest.Builder {
        val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
        builder.addTarget(surface)
        builder.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
        builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
        builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
        builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)

        // Prefer adaptive 60fps viewfinder preview when supported (low-end <= 24fps keeps night framing bright!)
        val fpsRanges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
        val adaptive60 = fpsRanges
            ?.filter { it.upper >= 60 && it.lower <= 24 }
            ?.minByOrNull { it.lower }
        if (adaptive60 != null) {
            builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, adaptive60)
        }

        applyExposureCompensation(builder, chars, currentEvBias)
        manualExposure?.let { applySensorExposure(builder, chars, SensorExposure(it.iso, it.exposureTimeNs)) }
        applyMeteringRegions(builder, chars)
        if (activeLens?.physicalCameraId == null) {
            applyZoomRatio(builder, chars, activeLens?.zoomRatioForLogical ?: 1.0f)
        }
        return builder
    }

    private fun updateRepeatingPreview(): Boolean {
        val session = captureSession ?: return false
        val device = cameraDevice ?: return false
        val surface = previewSurface?.takeIf { it.isValid } ?: return false
        val chars = activeCharacteristics ?: return false
        return runCatching {
            val req = buildPreviewRequest(device, surface, chars).build()
            session.setRepeatingRequest(req, previewCallback, cameraHandler)
            true
        }.onFailure { err ->
            Log.w(TAG, "updateRepeatingPreview failed (${err.javaClass.simpleName}); marking session stale")
            captureSession = null
            _state.value = _state.value.copy(isReady = false)
        }.getOrDefault(false)
    }

    private fun resolvePhysicalResult(res: TotalCaptureResult, physId: String?): CaptureResult? {
        if (physId == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            res.physicalCameraTotalResults[physId]
        } else {
            @Suppress("DEPRECATION")
            res.physicalCameraResults[physId]
        }
    }

    private fun <T> getMeta(res: TotalCaptureResult, physRes: CaptureResult?, key: CaptureResult.Key<T>): T? =
        physRes?.get(key) ?: res.get(key)

    private val previewCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult
        ) {
            previewFrameCounter.incrementAndGet()
            val physRes = resolvePhysicalResult(result, activeLens?.physicalCameraId)
            getMeta(result, physRes, CaptureResult.SENSOR_SENSITIVITY)?.let { lastPreviewIso = it }
            getMeta(result, physRes, CaptureResult.SENSOR_EXPOSURE_TIME)?.let { lastPreviewExposureNs = it }
            aeStateObserver?.invoke(result.frameNumber, result.get(CaptureResult.CONTROL_AE_STATE))
        }
    }

    /**
     * Decoupled capture: acquires sensor frames inside sessionMutex (~150-300ms), immediately unlocks
     * the shutter button and resumes live preview via onShutterReleased, then executes native C++20
     * HDR+ merge or native YUV conversion off-lock on Dispatchers.Default!
     */
    override suspend fun captureStill(request: CaptureRequestSpec): Result<CapturedNegative> =
        withContext(Dispatchers.Default) {
            val stagingDir = File(request.stagingDirPath).apply { mkdirs() }
            val captureStartMs = SystemClock.elapsedRealtime()
            watchdogJob?.cancel()

            // Self-heal if user taps shutter right after a transient disconnect while foregrounded
            if ((cameraDevice == null || captureSession == null) && !isPaused && previewSurface?.isValid == true) {
                activeLens?.let { openLensWithRetry(it, expectedGen = switchGeneration.get()) }
            }

            // Phase A (SHORT LOCK): grab raw/YUV buffers from Camera2 sensor & release camera immediately!
            val acquired = sessionMutex.withLock {
                val device = cameraDevice ?: return@withLock Result.failure(CameraNotReadyException("Camera not open"))
                val session = captureSession ?: return@withLock Result.failure(CameraNotReadyException("Session not configured"))
                val chars = activeCharacteristics ?: return@withLock Result.failure(CameraNotReadyException("No characteristics"))
                val lens = activeLens ?: return@withLock Result.failure(CameraNotReadyException("No active lens"))

                _state.value = _state.value.copy(isCapturing = true)
                try {
                    val useRawPath = (activeTier == CaptureTier.HDR_PLUS_RAW || activeTier == CaptureTier.SINGLE_RAW) &&
                        rawImageReader != null
                    val thermalStatus = powerManager.currentThermalStatus
                    val memInfo = ActivityManager.MemoryInfo()
                    activityManager.getMemoryInfo(memInfo)
                    val availMb = memInfo.availMem / (1024L * 1024L)
                    val flashRequested = request.requestFlash || currentFlashEnabled

                    var effectiveTier = activeTier
                    var fallbackReason = activeFallbackReason
                    var burstCount = 1

                    if (useRawPath && effectiveTier == CaptureTier.HDR_PLUS_RAW && request.preferBurstHdr) {
                        when {
                            flashRequested -> {
                                burstCount = 1
                                effectiveTier = CaptureTier.SINGLE_RAW
                                fallbackReason = FallbackReason.FLASH_BYPASS_ZSL
                            }
                            thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE -> {
                                burstCount = 1
                                effectiveTier = CaptureTier.SINGLE_RAW
                                fallbackReason = FallbackReason.THERMAL_THROTTLE
                            }
                            memInfo.lowMemory || availMb < 1000L -> {
                                burstCount = 1
                                effectiveTier = CaptureTier.SINGLE_RAW
                                fallbackReason = FallbackReason.LOW_MEMORY_BACKPRESSURE
                            }
                            thermalStatus == PowerManager.THERMAL_STATUS_MODERATE || lastPreviewIso <= 160 -> {
                                burstCount = minOf(deviceOverride.preferredDaylightBurst, request.maxBurstFrames)
                            }
                            else -> {
                                burstCount = minOf(deviceOverride.preferredLowLightBurst, request.maxBurstFrames)
                            }
                        }
                    }

                    val hasFlashUnit = (logicalCharacteristics ?: chars).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                    val rearFlash = flashRequested && hasFlashUnit && lens.role != LensRole.FRONT
                    if (rearFlash) {
                        runFlashAePrecapture(session, device, chars)
                    }

                    circuitBreaker.armSentinel(lens.tierKey(), effectiveTier)

                    if (useRawPath) {
                        acquireRawBurstLocked(
                            device = device,
                            session = session,
                            chars = chars,
                            lens = lens,
                            reader = rawImageReader!!,
                            request = request,
                            stagingDir = stagingDir,
                            effectiveTier = effectiveTier,
                            fallbackReason = fallbackReason,
                            burstCount = burstCount,
                            flashRequested = rearFlash,
                            thermalStatus = thermalStatus,
                            captureStartMs = captureStartMs
                        )
                    } else {
                        val yuvR = yuvImageReader
                            ?: return@withLock Result.failure(ReaderMismatchException("No YUV ImageReader available"))
                        acquireYuvLocked(
                            device = device,
                            session = session,
                            chars = chars,
                            lens = lens,
                            reader = yuvR,
                            request = request,
                            stagingDir = stagingDir,
                            effectiveTier = effectiveTier,
                            fallbackReason = fallbackReason,
                            flashRequested = rearFlash,
                            thermalStatus = thermalStatus,
                            captureStartMs = captureStartMs
                        )
                    }
                } finally {
                    // UNLOCK SHUTTER & RESUME PREVIEW IMMEDIATELY BEFORE HEAVY C++ MERGE!
                    updateRepeatingPreview()
                    _state.value = _state.value.copy(isCapturing = false)
                }
            }

            // Notify UI immediately that sensor burst is done (shutter ready for next frame!)
            request.onShutterReleased?.invoke()

            val payload = acquired.getOrElse { err ->
                // A camera that is still (re)opening is not a capture-path fault: counting it would let two quick
                // taps during a lens switch permanently demote the lens from RAW until the next app update.
                when (err) {
                    // Tier says YUV but the live session only has a RAW reader: rebuild it so the next shot works.
                    is ReaderMismatchException -> activeLens?.let { applyCircuitBreakerTier(it, forceReconfigure = true) }
                    is CameraNotReadyException -> Unit
                    else -> activeLens?.let { lens ->
                        circuitBreaker.recordCaptureFailure(lens.tierKey(), activeTier)
                        applyCircuitBreakerTier(lens)
                    }
                }
                return@withContext Result.failure(err)
            }

            // Phase B (OFF-LOCK COMPUTE): Run native C++20 HDR+ merge or native fast YUV conversion.
            // Serialized: a 12 MP merge peaks at several hundred MB of native heap, so two overlapping
            // merges from quick consecutive shots could get the process killed by the low-memory killer.
            val developed = developMutex.withLock {
                when (payload) {
                    is AcquiredRawBurst -> developRawBurstOffLock(payload, request, stagingDir)
                    is AcquiredYuvFrame -> developYuvOffLock(payload, request, stagingDir)
                }
            }

            if (developed.isSuccess) {
                circuitBreaker.disarmSentinelSuccess(payload.lens.tierKey())
            } else {
                circuitBreaker.recordCaptureFailure(payload.lens.tierKey(), payload.effectiveTier)
                applyCircuitBreakerTier(payload.lens)
            }
            developed
        }

    /** The camera was not ready to capture (closed, reopening or mid-switch); not a tier fault. */
    private open class CameraNotReadyException(message: String) : IllegalStateException(message)

    /** The session was configured for a different tier's ImageReader than the one now requested. */
    private class ReaderMismatchException(message: String) : CameraNotReadyException(message)

    /**
     * Re-reads the circuit breaker after a recorded failure. If the lens was demoted to a tier whose
     * ImageReader differs from the live session (RAW -> YUV), the session is rebuilt; otherwise the
     * next capture would keep failing with "No YUV ImageReader available" until the user switched lens.
     */
    private fun applyCircuitBreakerTier(lens: LensDescriptor, forceReconfigure: Boolean = false) {
        if (activeLens?.tierKey() != lens.tierKey()) return
        val (resolved, reason) = circuitBreaker.resolveTier(lens.tierKey(), lens.defaultCaptureTier)
        if (resolved == activeTier && !forceReconfigure) return
        activeTier = resolved
        activeFallbackReason = reason
        _state.value = _state.value.copy(activeTier = resolved, lastFallbackReason = reason)
        val needsRaw = resolved == CaptureTier.HDR_PLUS_RAW || resolved == CaptureTier.SINGLE_RAW
        val readerMatches = if (needsRaw) rawImageReader != null else yuvImageReader != null
        if ((!readerMatches || forceReconfigure) && !isPaused) {
            recoveryScope.launch { openLensWithRetry(lens, expectedGen = switchGeneration.get()) }
        }
    }

    private sealed interface AcquiredPayload {
        val lens: LensDescriptor
        val effectiveTier: CaptureTier
    }

    private data class AcquiredRawBurst(
        override val lens: LensDescriptor,
        override val effectiveTier: CaptureTier,
        val fallbackReason: FallbackReason,
        val requestedBurstCount: Int,
        val width: Int,
        val height: Int,
        val frameBuffers: Array<ByteBuffer>,
        val rowStrides: IntArray,
        val cfaPattern: Int,
        val whiteLevel: Float,
        val blackLevels: FloatArray,
        val wbGains: FloatArray,
        val ccm: FloatArray,
        val lscArray: FloatArray?,
        val lscWidth: Int,
        val lscHeight: Int,
        val noiseShot: Float,
        val noiseRead: Float,
        val hdrUnderexposeEv: Float,
        val userEvBias: Float,
        val optionalDngPath: String?,
        val orientation: CaptureOrientationMetadata,
        val iso: Int,
        val exposureTimeNs: Long,
        val aperture: Float,
        val flashFired: Boolean,
        val activePhysicalId: String?,
        val thermalStatus: Int,
        val captureDurationMs: Long
    ) : AcquiredPayload

    private data class AcquiredYuvFrame(
        override val lens: LensDescriptor,
        override val effectiveTier: CaptureTier,
        val fallbackReason: FallbackReason,
        val width: Int,
        val height: Int,
        val yBuf: ByteBuffer,
        val uBuf: ByteBuffer,
        val vBuf: ByteBuffer,
        val yRowStride: Int,
        val uvRowStride: Int,
        val uvPixelStride: Int,
        val orientation: CaptureOrientationMetadata,
        val reqEdgeOff: Boolean,
        val actualEdge: Int,
        val reqNrOff: Boolean,
        val actualNr: Int,
        val iso: Int,
        val exposureTimeNs: Long,
        val aperture: Float,
        val flashFired: Boolean,
        val activePhysicalId: String?,
        val thermalStatus: Int,
        val captureDurationMs: Long
    ) : AcquiredPayload

    private suspend fun runFlashAePrecapture(
        session: CameraCaptureSession,
        device: CameraDevice,
        chars: CameraCharacteristics
    ) {
        val surface = previewSurface ?: return
        // The trigger result only says the sequence started; the flash metering is done once the
        // repeating preview reports an AE state other than PRECAPTURE for a later frame.
        val triggerFrame = java.util.concurrent.atomic.AtomicLong(Long.MAX_VALUE)
        val converged = CompletableDeferred<Unit>()
        aeStateObserver = { frameNumber, aeState ->
            if (frameNumber > triggerFrame.get() && aeState != null &&
                aeState != CaptureResult.CONTROL_AE_STATE_PRECAPTURE &&
                aeState != CaptureResult.CONTROL_AE_STATE_SEARCHING
            ) {
                converged.complete(Unit)
            }
        }
        try {
            val started = runCatching {
                val builder = buildPreviewRequest(device, surface, chars)
                // Flash shots always meter automatically, even in manual exposure mode
                builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH)
                builder.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_START)
                session.capture(
                    builder.build(),
                    object : CameraCaptureSession.CaptureCallback() {
                        override fun onCaptureCompleted(s: CameraCaptureSession, req: CaptureRequest, res: TotalCaptureResult) {
                            triggerFrame.set(res.frameNumber)
                        }

                        override fun onCaptureFailed(s: CameraCaptureSession, req: CaptureRequest, f: CaptureFailure) {
                            converged.complete(Unit)
                        }
                    },
                    cameraHandler
                )
            }.isSuccess
            if (started) {
                withTimeoutOrNull(FLASH_PRECAPTURE_TIMEOUT_MS) { converged.await() }
            }
        } finally {
            aeStateObserver = null
        }
    }

    private suspend fun acquireRawBurstLocked(
        device: CameraDevice,
        session: CameraCaptureSession,
        chars: CameraCharacteristics,
        lens: LensDescriptor,
        reader: ImageReader,
        request: CaptureRequestSpec,
        stagingDir: File,
        effectiveTier: CaptureTier,
        fallbackReason: FallbackReason,
        burstCount: Int,
        flashRequested: Boolean,
        thermalStatus: Int,
        captureStartMs: Long
    ): Result<AcquiredPayload> {
        val manual = manualExposure
        val canLockSensor = !flashRequested && manualRangeOf(chars) != null
        // Without manual sensor control the burst can only lock AE at the preview's exposure, so the
        // deliberate HDR+ underexposure and the per-shot bias cannot be applied at capture time.
        val aeLockOnly = !flashRequested && !canLockSensor
        val hdrUnderexposeEv = if (burstCount > 1 && !aeLockOnly) -0.65f else 0.0f
        val userEvBias = when {
            manual != null && canLockSensor -> 0f
            aeLockOnly -> currentEvBias.coerceIn(-3.0f, 3.0f)
            else -> (currentEvBias + request.evBias - request.ndStops).coerceIn(-3.0f, 3.0f)
        }
        val totalEv = (userEvBias + hdrUnderexposeEv).coerceIn(-3.0f, 3.0f)
        // Every frame of the burst gets the same fixed exposure, so the merge never mixes brightnesses.
        // The preview already includes the EV dial (currentEvBias), so only the per-shot extras are added.
        val lockedExposure: SensorExposure? = if (canLockSensor) {
            val range = manualRangeOf(chars)!!
            val base = manual?.let { SensorExposure(it.iso, it.exposureTimeNs) }
                ?: SensorExposure(lastPreviewIso, lastPreviewExposureNs)
            val delta = if (manual != null) hdrUnderexposeEv else (request.evBias - request.ndStops + hdrUnderexposeEv)
            shiftExposure(
                base = base,
                evDelta = delta.coerceIn(-4f, 4f),
                isoRange = range.isoMin..range.isoMax,
                exposureRange = range.exposureMinNs..range.exposureMaxNs,
                maxShutterNs = BURST_MAX_SHUTTER_NS
            )
        } else null

        val requests = List(burstCount) {
            device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(reader.surface)
                set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
                set(CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE, CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE_ON)
                if (flashRequested) {
                    set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH)
                    set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_SINGLE)
                } else {
                    set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                    set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
                }
                applyExposureCompensation(this, chars, totalEv)
                when {
                    lockedExposure != null -> applySensorExposure(this, chars, lockedExposure)
                    aeLockOnly -> set(CaptureRequest.CONTROL_AE_LOCK, true)
                }
                applyMeteringRegions(this, chars)
                if (lens.zoomRatioForLogical != 1.0f) {
                    applyZoomRatio(this, chars, lens.zoomRatioForLogical)
                }
            }.build()
        }

        val acquiredImages = mutableListOf<Image>()
        val acquiredResults = mutableListOf<TotalCaptureResult>()
        val burstDone = CompletableDeferred<Unit>()
        var expectedRemaining = burstCount

        reader.setOnImageAvailableListener({ r ->
            val img = r.acquireNextImage()
            if (img != null) {
                synchronized(acquiredImages) {
                    acquiredImages.add(img)
                    if (acquiredImages.size >= burstCount && acquiredResults.size >= expectedRemaining) {
                        if (!burstDone.isCompleted) burstDone.complete(Unit)
                    }
                }
            }
        }, cameraHandler)

        val callback = object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(s: CameraCaptureSession, req: CaptureRequest, res: TotalCaptureResult) {
                synchronized(acquiredImages) {
                    acquiredResults.add(res)
                    if (acquiredImages.size >= acquiredResults.size && acquiredResults.size >= expectedRemaining) {
                        if (!burstDone.isCompleted) burstDone.complete(Unit)
                    }
                }
            }

            override fun onCaptureFailed(s: CameraCaptureSession, req: CaptureRequest, f: CaptureFailure) {
                synchronized(acquiredImages) {
                    expectedRemaining = (expectedRemaining - 1).coerceAtLeast(0)
                    if (expectedRemaining == 0 || (acquiredResults.size >= expectedRemaining && acquiredImages.size >= expectedRemaining)) {
                        if (!burstDone.isCompleted) burstDone.complete(Unit)
                    }
                }
            }
        }

        try {
            if (burstCount == 1) {
                session.capture(requests.first(), callback, cameraHandler)
            } else {
                session.captureBurst(requests, callback, cameraHandler)
            }
            withTimeout(CAPTURE_TIMEOUT_MS) { burstDone.await() }
        } catch (t: Throwable) {
            Log.w(TAG, "RAW burst timed out with ${acquiredImages.size} images", t)
        } finally {
            reader.setOnImageAvailableListener(null, null)
        }

        val capturedCount = acquiredImages.size
        if (capturedCount == 0 || acquiredResults.isEmpty()) {
            acquiredImages.forEach { runCatching { it.close() } }
            return Result.failure(IllegalStateException("Zero RAW frames captured"))
        }

        try {
            val captureDoneMs = SystemClock.elapsedRealtime()
            val refResult = acquiredResults.first()
            val width = acquiredImages.first().width
            val height = acquiredImages.first().height

            // Copy direct ByteBuffers quickly so Camera2 ImageReader slots release immediately!
            val copiedBufs = Array(capturedCount) { idx ->
                val src = acquiredImages[idx].planes[0].buffer
                src.rewind()
                ByteBuffer.allocateDirect(src.remaining()).apply {
                    put(src)
                    flip()
                }
            }
            val strides = IntArray(capturedCount) { idx -> acquiredImages[idx].planes[0].rowStride }

            val physRes = resolvePhysicalResult(refResult, lens.physicalCameraId)
            val dngResult: CaptureResult = physRes ?: refResult
            var dngPath: String? = null
            if (request.saveOptionalDng) {
                val dngFile = File(stagingDir, "${request.shotId}.dng")
                runCatching {
                    DngCreator(chars, dngResult).use { dng ->
                        FileOutputStream(dngFile).use { fos -> dng.writeImage(fos, acquiredImages.first()) }
                    }
                    dngPath = dngFile.absolutePath
                }.onFailure { Log.w(TAG, "Optional DNG write failed", it) }
            }

            val cfa = chars.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT)
                ?: CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_RGGB
            val whiteLevel = (chars.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL) ?: 1023).toFloat()
            val (lscArray, lscW, lscH) = extractLensShadingMap(refResult, physRes)
            val (noiseShot, noiseRead) = extractNoiseProfile(refResult, physRes)
            val activePhysId = lens.physicalCameraId ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                refResult.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)
            } else null

            return Result.success(
                AcquiredRawBurst(
                    lens = lens,
                    effectiveTier = effectiveTier,
                    fallbackReason = fallbackReason,
                    requestedBurstCount = burstCount,
                    width = width,
                    height = height,
                    frameBuffers = copiedBufs,
                    rowStrides = strides,
                    cfaPattern = cfa,
                    whiteLevel = whiteLevel,
                    blackLevels = extractBlackLevels(chars, refResult, physRes, cfa),
                    wbGains = extractWbGains(refResult, physRes, request.wbKelvin ?: currentWbKelvin),
                    ccm = extractLinearSrgbCcm(chars, refResult, physRes),
                    lscArray = lscArray,
                    lscWidth = lscW,
                    lscHeight = lscH,
                    noiseShot = noiseShot,
                    noiseRead = noiseRead,
                    hdrUnderexposeEv = hdrUnderexposeEv,
                    userEvBias = userEvBias,
                    optionalDngPath = dngPath,
                    orientation = buildOrientationMetadata(chars, refResult, physRes, lens, request.deviceRotationDegrees),
                    iso = getMeta(refResult, physRes, CaptureResult.SENSOR_SENSITIVITY) ?: lastPreviewIso,
                    exposureTimeNs = getMeta(refResult, physRes, CaptureResult.SENSOR_EXPOSURE_TIME) ?: lastPreviewExposureNs,
                    aperture = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)?.firstOrNull() ?: 1.8f,
                    flashFired = (getMeta(refResult, physRes, CaptureResult.FLASH_STATE) == CaptureResult.FLASH_STATE_FIRED),
                    activePhysicalId = activePhysId,
                    thermalStatus = thermalStatus,
                    captureDurationMs = captureDoneMs - captureStartMs
                )
            )
        } finally {
            acquiredImages.forEach { runCatching { it.close() } }
        }
    }

    private suspend fun acquireYuvLocked(
        device: CameraDevice,
        session: CameraCaptureSession,
        chars: CameraCharacteristics,
        lens: LensDescriptor,
        reader: ImageReader,
        request: CaptureRequestSpec,
        stagingDir: File,
        effectiveTier: CaptureTier,
        fallbackReason: FallbackReason,
        flashRequested: Boolean,
        thermalStatus: Int,
        captureStartMs: Long
    ): Result<AcquiredPayload> {
        val totalEv = (currentEvBias + request.evBias - request.ndStops).coerceIn(-3.0f, 3.0f)
        val manual = manualExposure.takeIf { !flashRequested }
        val reqEdgeOff = effectiveTier != CaptureTier.SAFE_OEM_YUV && lens.supportsEdgeModeOff
        val reqNrOff = effectiveTier != CaptureTier.SAFE_OEM_YUV && lens.supportsNoiseReductionOff

        val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
            addTarget(reader.surface)
            set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
            if (reqEdgeOff) set(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_OFF)
            if (reqNrOff) set(CaptureRequest.NOISE_REDUCTION_MODE, CameraMetadata.NOISE_REDUCTION_MODE_OFF)
            if (flashRequested) {
                set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH)
                set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_SINGLE)
            } else {
                set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
            }
            applyExposureCompensation(this, chars, totalEv)
            manual?.let { applySensorExposure(this, chars, SensorExposure(it.iso, it.exposureTimeNs)) }
            applyMeteringRegions(this, chars)
            if (lens.zoomRatioForLogical != 1.0f) {
                applyZoomRatio(this, chars, lens.zoomRatioForLogical)
            }
        }

        val imageDef = CompletableDeferred<Image?>()
        val resultDef = CompletableDeferred<TotalCaptureResult?>()

        reader.setOnImageAvailableListener({ r ->
            val img = r.acquireLatestImage()
            if (!imageDef.isCompleted) imageDef.complete(img) else img?.close()
        }, cameraHandler)

        val img: Image?
        val res: TotalCaptureResult?
        try {
            session.capture(
                builder.build(),
                object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(s: CameraCaptureSession, req: CaptureRequest, r: TotalCaptureResult) {
                        if (!resultDef.isCompleted) resultDef.complete(r)
                    }

                    override fun onCaptureFailed(s: CameraCaptureSession, req: CaptureRequest, f: CaptureFailure) {
                        if (!resultDef.isCompleted) resultDef.complete(null)
                    }
                },
                cameraHandler
            )
            img = withTimeoutOrNull(CAPTURE_TIMEOUT_MS) { imageDef.await() }
            res = withTimeoutOrNull(CAPTURE_TIMEOUT_MS) { resultDef.await() }
        } catch (t: Throwable) {
            Log.w(TAG, "YUV capture failed", t)
            reader.setOnImageAvailableListener(null, null)
            return Result.failure(t)
        }
        reader.setOnImageAvailableListener(null, null)

        if (img == null || res == null) {
            img?.close()
            return Result.failure(IllegalStateException("YUV capture timed out or failed"))
        }

        try {
            val captureDoneMs = SystemClock.elapsedRealtime()
            val yPlane = img.planes[0]
            val uPlane = img.planes[1]
            val vPlane = img.planes[2]

            fun copyPlane(buf: ByteBuffer): ByteBuffer {
                buf.rewind()
                return ByteBuffer.allocateDirect(buf.remaining()).apply { put(buf); flip() }
            }

            val physRes = resolvePhysicalResult(res, lens.physicalCameraId)
            val activePhysId = lens.physicalCameraId ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                res.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)
            } else null

            return Result.success(
                AcquiredYuvFrame(
                    lens = lens,
                    effectiveTier = if (effectiveTier == CaptureTier.TEN_BIT_YUV) CaptureTier.OEM_YUV else effectiveTier,
                    fallbackReason = fallbackReason,
                    width = img.width,
                    height = img.height,
                    yBuf = copyPlane(yPlane.buffer),
                    uBuf = copyPlane(uPlane.buffer),
                    vBuf = copyPlane(vPlane.buffer),
                    yRowStride = yPlane.rowStride,
                    uvRowStride = uPlane.rowStride,
                    uvPixelStride = uPlane.pixelStride,
                    orientation = buildOrientationMetadata(chars, res, physRes, lens, request.deviceRotationDegrees),
                    reqEdgeOff = reqEdgeOff,
                    actualEdge = getMeta(res, physRes, CaptureResult.EDGE_MODE) ?: -1,
                    reqNrOff = reqNrOff,
                    actualNr = getMeta(res, physRes, CaptureResult.NOISE_REDUCTION_MODE) ?: -1,
                    iso = getMeta(res, physRes, CaptureResult.SENSOR_SENSITIVITY) ?: lastPreviewIso,
                    exposureTimeNs = getMeta(res, physRes, CaptureResult.SENSOR_EXPOSURE_TIME) ?: lastPreviewExposureNs,
                    aperture = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)?.firstOrNull() ?: 2.2f,
                    flashFired = (getMeta(res, physRes, CaptureResult.FLASH_STATE) == CaptureResult.FLASH_STATE_FIRED),
                    activePhysicalId = activePhysId,
                    thermalStatus = thermalStatus,
                    captureDurationMs = captureDoneMs - captureStartMs
                )
            )
        } finally {
            img.close()
        }
    }

    private fun developRawBurstOffLock(
        raw: AcquiredRawBurst,
        request: CaptureRequestSpec,
        stagingDir: File
    ): Result<CapturedNegative> {
        val exposureScale = 2.0.pow((-raw.hdrUnderexposeEv).toDouble()).toFloat()
        val outNegFile = File(stagingDir, "${request.shotId}.of16")
        val mergeStartMs = SystemClock.elapsedRealtime()
        val mergeOut = NativeHdrPlusBridge.mergeRawBurstToFile(
            frameBuffers = raw.frameBuffers,
            rowStridesBytes = raw.rowStrides,
            width = raw.width,
            height = raw.height,
            cfaPattern = raw.cfaPattern,
            whiteLevel = raw.whiteLevel,
            blackLevel = raw.blackLevels,
            wbGains = raw.wbGains,
            ccm = raw.ccm,
            lscMap = raw.lscArray,
            lscWidth = raw.lscWidth,
            lscHeight = raw.lscHeight,
            noiseShotScale = raw.noiseShot,
            noiseReadVar = raw.noiseRead,
            exposureScale = exposureScale,
            shadowBoost = deviceOverride.shadowBoost,
            chromaDenoise = deviceOverride.chromaDenoise,
            targetEvBias = raw.userEvBias,
            outputPath = outNegFile.absolutePath
        )
        val mergeEndMs = SystemClock.elapsedRealtime()

        if (!mergeOut.ok || !outNegFile.exists()) {
            return Result.failure(IllegalStateException("Native HDR+ RAW merge failed"))
        }

        val proxyFile = File(stagingDir, "${request.shotId}_proxy.jpg")
        // The native merge crops odd dimensions to even before writing the .of16 buffer
        generateProxyFromOf16(outNegFile, raw.width and 1.inv(), raw.height and 1.inv(), raw.orientation, proxyFile)

        val resolvedTier = if (mergeOut.mergedFrames > 1) CaptureTier.HDR_PLUS_RAW else CaptureTier.SINGLE_RAW
        val trace = CaptureTrace(
            shotId = request.shotId,
            timestampMs = System.currentTimeMillis(),
            cameraId = raw.lens.cameraId,
            activePhysicalId = raw.activePhysicalId,
            hardwareLevel = raw.lens.hardwareLevel,
            requestedTier = raw.effectiveTier,
            resolvedTier = resolvedTier,
            fallbackReason = raw.fallbackReason,
            requestedBurstFrames = raw.requestedBurstCount,
            capturedBurstFrames = raw.frameBuffers.size,
            mergedFrames = mergeOut.mergedFrames,
            alignmentRejectionRatio = mergeOut.alignmentRejectionRatio,
            flashFired = raw.flashFired,
            iso = raw.iso,
            exposureTimeNs = raw.exposureTimeNs,
            thermalStatus = raw.thermalStatus,
            peakNativeRssMb = Debug.getNativeHeapAllocatedSize() / (1024L * 1024L),
            captureDurationMs = raw.captureDurationMs,
            hdrMergeDurationMs = mergeEndMs - mergeStartMs,
            nanPixelCount = mergeOut.nanPixelCount,
            clippedWhiteRatio = mergeOut.clippedWhiteRatio,
            meanLuminance = mergeOut.meanLuminance,
            cameraProfileId = request.cameraProfileId
        )

        return Result.success(
            CapturedNegative(
                shotId = request.shotId,
                captureTimestampMs = trace.timestampMs,
                width = raw.width and 1.inv(),
                height = raw.height and 1.inv(),
                pixelFormat = PixelBufferFormat.RGBA16F_LINEAR_SRGB,
                captureTier = resolvedTier,
                lensRole = raw.lens.role,
                cameraId = raw.lens.cameraId,
                activePhysicalId = raw.activePhysicalId,
                bufferFilePath = outNegFile.absolutePath,
                optionalDngPath = raw.optionalDngPath,
                proxyThumbnailPath = proxyFile.takeIf { it.exists() }?.absolutePath,
                orientation = raw.orientation,
                isDisplayReferred = false,
                middleGreyAnchor = 0.18f,
                estimatedPeakLuminance = mergeOut.peakLuminance,
                estimatedNoiseFloor = raw.noiseRead,
                wbTempKelvin = request.wbKelvin ?: currentWbKelvin ?: 5500,
                exposureBiasEv = currentEvBias + request.evBias,
                flashFired = raw.flashFired,
                iso = raw.iso,
                exposureTimeNs = raw.exposureTimeNs,
                focalLengthMm = raw.lens.focalLengthMm,
                aperture = raw.aperture,
                mergedFrameCount = mergeOut.mergedFrames,
                trace = trace
            )
        )
    }

    private fun developYuvOffLock(
        yuv: AcquiredYuvFrame,
        request: CaptureRequestSpec,
        stagingDir: File
    ): Result<CapturedNegative> {
        val outFile = File(stagingDir, "${request.shotId}.of08")
        val convStart = SystemClock.elapsedRealtime()
        val meanLum = NativeHdrPlusBridge.convertYuv420ToOf08File(
            yBuf = yuv.yBuf,
            uBuf = yuv.uBuf,
            vBuf = yuv.vBuf,
            yRowStride = yuv.yRowStride,
            uvRowStride = yuv.uvRowStride,
            uvPixelStride = yuv.uvPixelStride,
            width = yuv.width,
            height = yuv.height,
            outputPath = outFile.absolutePath
        )
        val convMs = SystemClock.elapsedRealtime() - convStart
        if (meanLum < 0f || !outFile.exists()) {
            return Result.failure(IllegalStateException("Native YUV conversion failed"))
        }

        val proxyFile = File(stagingDir, "${request.shotId}_proxy.jpg")
        generateProxyFromOf08(outFile, yuv.width, yuv.height, yuv.orientation, proxyFile)

        val trace = CaptureTrace(
            shotId = request.shotId,
            timestampMs = System.currentTimeMillis(),
            cameraId = yuv.lens.cameraId,
            activePhysicalId = yuv.activePhysicalId,
            hardwareLevel = yuv.lens.hardwareLevel,
            requestedTier = yuv.effectiveTier,
            resolvedTier = yuv.effectiveTier,
            fallbackReason = yuv.fallbackReason,
            requestedBurstFrames = 1,
            capturedBurstFrames = 1,
            mergedFrames = 1,
            requestedEdgeOff = yuv.reqEdgeOff,
            actualEdgeMode = yuv.actualEdge,
            requestedNrOff = yuv.reqNrOff,
            actualNrMode = yuv.actualNr,
            flashFired = yuv.flashFired,
            iso = yuv.iso,
            exposureTimeNs = yuv.exposureTimeNs,
            thermalStatus = yuv.thermalStatus,
            peakNativeRssMb = Debug.getNativeHeapAllocatedSize() / (1024L * 1024L),
            captureDurationMs = yuv.captureDurationMs,
            hdrMergeDurationMs = convMs,
            meanLuminance = meanLum,
            cameraProfileId = request.cameraProfileId
        )

        return Result.success(
            CapturedNegative(
                shotId = request.shotId,
                captureTimestampMs = trace.timestampMs,
                width = yuv.width,
                height = yuv.height,
                pixelFormat = PixelBufferFormat.RGBA8_DISPLAY_SRGB,
                captureTier = yuv.effectiveTier,
                lensRole = yuv.lens.role,
                cameraId = yuv.lens.cameraId,
                activePhysicalId = yuv.activePhysicalId,
                bufferFilePath = outFile.absolutePath,
                proxyThumbnailPath = proxyFile.takeIf { it.exists() }?.absolutePath,
                orientation = yuv.orientation,
                isDisplayReferred = true,
                middleGreyAnchor = 0.18f,
                estimatedPeakLuminance = 1.0f,
                estimatedNoiseFloor = 0.008f,
                wbTempKelvin = request.wbKelvin ?: currentWbKelvin ?: 5500,
                exposureBiasEv = currentEvBias + request.evBias,
                flashFired = yuv.flashFired,
                iso = yuv.iso,
                exposureTimeNs = yuv.exposureTimeNs,
                focalLengthMm = yuv.lens.focalLengthMm,
                aperture = yuv.aperture,
                mergedFrameCount = 1,
                trace = trace
            )
        )
    }

    private fun generateProxyFromOf08(
        of08File: File,
        w: Int,
        h: Int,
        orientation: CaptureOrientationMetadata,
        proxyFile: File
    ) {
        runCatching {
            val step = maxOf(1, maxOf(w, h) / 420)
            val pw = w / step
            val ph = h / step
            val pixels = IntArray(pw * ph)
            val rowBytes = ByteArray(w * 4)

            of08File.inputStream().buffered().use { ins ->
                var skip = 16L
                while (skip > 0) skip -= ins.skip(skip)
                var curRow = 0
                for (py in 0 until ph) {
                    val targetRow = py * step
                    val skipRows = targetRow - curRow
                    if (skipRows > 0) {
                        var bSkip = skipRows.toLong() * w * 4L
                        while (bSkip > 0) bSkip -= ins.skip(bSkip)
                        curRow = targetRow
                    }
                    var read = 0
                    while (read < rowBytes.size) {
                        val n = ins.read(rowBytes, read, rowBytes.size - read)
                        if (n <= 0) break
                        read += n
                    }
                    curRow++
                    for (px in 0 until pw) {
                        val base = (px * step) * 4
                        val r = rowBytes[base].toInt() and 0xFF
                        val g = rowBytes[base + 1].toInt() and 0xFF
                        val b = rowBytes[base + 2].toInt() and 0xFF
                        pixels[py * pw + px] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                    }
                }
            }
            val rawBmp = Bitmap.createBitmap(pixels, pw, ph, Bitmap.Config.ARGB_8888)
            val rotated = orientProxyBitmap(rawBmp, orientation)
            FileOutputStream(proxyFile).use { rotated.compress(Bitmap.CompressFormat.JPEG, 80, it) }
            if (rotated !== rawBmp) rotated.recycle()
            rawBmp.recycle()
        }
    }

    private fun generateProxyFromOf16(
        of16File: File,
        w: Int,
        h: Int,
        orientation: CaptureOrientationMetadata,
        proxyFile: File
    ) {
        runCatching {
            val step = maxOf(1, maxOf(w, h) / 420)
            val pw = w / step
            val ph = h / step
            val pixels = IntArray(pw * ph)
            val rowBytes = ByteArray(w * 8)

            of16File.inputStream().buffered().use { ins ->
                var skip = 16L
                while (skip > 0) skip -= ins.skip(skip)

                var currentRow = 0
                for (py in 0 until ph) {
                    val targetRow = py * step
                    val skipRows = targetRow - currentRow
                    if (skipRows > 0) {
                        var bytesToSkip = skipRows.toLong() * w * 8L
                        while (bytesToSkip > 0) bytesToSkip -= ins.skip(bytesToSkip)
                        currentRow = targetRow
                    }
                    var read = 0
                    while (read < rowBytes.size) {
                        val n = ins.read(rowBytes, read, rowBytes.size - read)
                        if (n <= 0) break
                        read += n
                    }
                    currentRow++
                    val bb = ByteBuffer.wrap(rowBytes).order(ByteOrder.LITTLE_ENDIAN)
                    for (px in 0 until pw) {
                        val sx = px * step
                        val base = sx * 8
                        val rLin = halfBitsToFloat(bb.getShort(base).toInt() and 0xFFFF)
                        val gLin = halfBitsToFloat(bb.getShort(base + 2).toInt() and 0xFFFF)
                        val bLin = halfBitsToFloat(bb.getShort(base + 4).toInt() and 0xFFFF)
                        val r = (linearToSrgb(rLin / (1f + rLin)) * 255f).roundToInt().coerceIn(0, 255)
                        val g = (linearToSrgb(gLin / (1f + gLin)) * 255f).roundToInt().coerceIn(0, 255)
                        val b = (linearToSrgb(bLin / (1f + bLin)) * 255f).roundToInt().coerceIn(0, 255)
                        pixels[py * pw + px] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                    }
                }
            }
            val rawBmp = Bitmap.createBitmap(pixels, pw, ph, Bitmap.Config.ARGB_8888)
            val rotated = orientProxyBitmap(rawBmp, orientation)
            FileOutputStream(proxyFile).use { rotated.compress(Bitmap.CompressFormat.JPEG, 80, it) }
            if (rotated !== rawBmp) rotated.recycle()
            rawBmp.recycle()
        }
    }

    private fun orientProxyBitmap(src: Bitmap, orientation: CaptureOrientationMetadata): Bitmap {
        val matrix = Matrix()
        val rot = orientation.uprightRotationDegrees
        if (rot != 0) matrix.postRotate(rot.toFloat())
        if (orientation.isFrontMirrored) matrix.postScale(-1f, 1f)
        if (matrix.isIdentity) return src
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
    }

    private fun buildOrientationMetadata(
        chars: CameraCharacteristics,
        res: TotalCaptureResult,
        physRes: CaptureResult?,
        lens: LensDescriptor,
        deviceRotDeg: Int
    ): CaptureOrientationMetadata {
        val sensorOrient = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val activeArr = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        // When explicitly targeting a physical sensor at 1.0x, only trust that physical sensor's crop rect
        // (never apply the logical camera's active array rect to a smaller physical sensor like 3x telephoto!).
        val cropRect = if (lens.physicalCameraId != null) {
            physRes?.get(CaptureResult.SCALER_CROP_REGION)
        } else {
            res.get(CaptureResult.SCALER_CROP_REGION)
        }

        var cL = 0f
        var cT = 0f
        var cR = 1f
        var cB = 1f
        if (activeArr != null && cropRect != null && activeArr.width() > 0 && activeArr.height() > 0 &&
            cropRect.right <= activeArr.right && cropRect.bottom <= activeArr.bottom
        ) {
            cL = ((cropRect.left - activeArr.left).toFloat() / activeArr.width()).coerceIn(0f, 0.45f)
            cT = ((cropRect.top - activeArr.top).toFloat() / activeArr.height()).coerceIn(0f, 0.45f)
            cR = ((cropRect.right - activeArr.left).toFloat() / activeArr.width()).coerceIn(cL + 0.1f, 1f)
            cB = ((cropRect.bottom - activeArr.top).toFloat() / activeArr.height()).coerceIn(cT + 0.1f, 1f)
        }

        return CaptureOrientationMetadata(
            sensorOrientationDegrees = sensorOrient,
            deviceRotationDegrees = deviceRotDeg,
            isFrontMirrored = lens.role == LensRole.FRONT,
            cropLeftNorm = cL,
            cropTopNorm = cT,
            cropRightNorm = cR,
            cropBottomNorm = cB
        )
    }

    /**
     * Returns black levels ordered (R, Gr, Gb, B) as the native merge expects. Camera2 reports both
     * SENSOR_DYNAMIC_BLACK_LEVEL and SENSOR_BLACK_LEVEL_PATTERN in 2x2 CFA *position* order
     * (row-major: (0,0), (1,0), (0,1), (1,1)), which only matches channel order on RGGB sensors.
     */
    private fun extractBlackLevels(
        chars: CameraCharacteristics,
        res: TotalCaptureResult,
        physRes: CaptureResult?,
        cfaPattern: Int
    ): FloatArray {
        val positional: FloatArray = getMeta(res, physRes, CaptureResult.SENSOR_DYNAMIC_BLACK_LEVEL)
            ?.takeIf { it.size >= 4 }
            ?.let { floatArrayOf(it[0], it[1], it[2], it[3]) }
            ?: chars.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN)?.let { pattern ->
                val out = IntArray(4)
                pattern.copyTo(out, 0)
                floatArrayOf(out[0].toFloat(), out[1].toFloat(), out[2].toFloat(), out[3].toFloat())
            }
            ?: return floatArrayOf(64f, 64f, 64f, 64f)
        return positionalBlackLevelsToChannelOrder(positional, cfaPattern)
    }

    private fun extractWbGains(res: TotalCaptureResult, physRes: CaptureResult?, manualKelvin: Int?): FloatArray {
        var r = 1.8f
        var g = 1.0f
        var b = 1.5f
        val neutral = getMeta(res, physRes, CaptureResult.SENSOR_NEUTRAL_COLOR_POINT)
        if (neutral != null && neutral.size >= 3) {
            val nr = neutral[0].toFloat().coerceAtLeast(0.05f)
            val ng = neutral[1].toFloat().coerceAtLeast(0.05f)
            val nb = neutral[2].toFloat().coerceAtLeast(0.05f)
            r = ng / nr
            g = 1.0f
            b = ng / nb
        } else {
            val gains = getMeta(res, physRes, CaptureResult.COLOR_CORRECTION_GAINS)
            if (gains != null) {
                val gAvg = 0.5f * (gains.greenEven + gains.greenOdd).coerceAtLeast(0.1f)
                r = (gains.red / gAvg).coerceIn(0.4f, 6.0f)
                g = 1.0f
                b = (gains.blue / gAvg).coerceIn(0.4f, 6.0f)
            }
        }
        if (manualKelvin != null) {
            val ratio = (manualKelvin.toFloat() / 5500f).coerceIn(0.45f, 1.6f)
            val warmShift = (ratio - 1.0f) * 0.45f
            r *= (1.0f + warmShift).coerceIn(0.55f, 1.8f)
            b *= (1.0f - warmShift).coerceIn(0.55f, 1.8f)
        }
        return floatArrayOf(r * deviceOverride.wbRGainMult, g * deviceOverride.wbGGainMult, b * deviceOverride.wbBGainMult)
    }

    private fun extractLinearSrgbCcm(chars: CameraCharacteristics, res: TotalCaptureResult, physRes: CaptureResult?): FloatArray {
        // 1. Prefer live ISP scene-illuminant-interpolated sensor-to-linear-sRGB matrix (already matched to room/daylight/tungsten!)
        val ccmRes = getMeta(res, physRes, CaptureResult.COLOR_CORRECTION_TRANSFORM)
        if (ccmRes != null) {
            val m = colorTransformToFloat9(ccmRes)
            if (isValidCcm(m)) return normalizeCcmRows(m)
        }

        // 2. Fallback: DNG ForwardMatrix1/2 (White-Balanced Camera RGB -> XYZ D50 -> Bradford Linear sRGB D65),
        // selecting or interpolating the daylight D65 matrix instead of forcing tungsten Standard-A on daylight shots!
        val xyzD50ToLinearSrgb = floatArrayOf(
            3.1338561f, -1.6168667f, -0.4906146f,
            -0.9787684f, 1.9161415f, 0.0334540f,
            0.0719453f, -0.2289914f, 1.4052427f
        )
        val fm1Raw = chars.get(CameraCharacteristics.SENSOR_FORWARD_MATRIX1)?.let { multiply3x3(xyzD50ToLinearSrgb, colorTransformToFloat9(it)) }?.takeIf { isValidCcm(it) }
        val fm2Raw = chars.get(CameraCharacteristics.SENSOR_FORWARD_MATRIX2)?.let { multiply3x3(xyzD50ToLinearSrgb, colorTransformToFloat9(it)) }?.takeIf { isValidCcm(it) }
        val ill1 = chars.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1) ?: CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_STANDARD_A
        val ill2 = chars.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT2)?.toInt() ?: CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_D65

        if (fm1Raw != null && fm2Raw != null) {
            val isIll2Daylight = ill2 == CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_D65 ||
                ill2 == CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_D55 ||
                ill2 == CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_D50 ||
                ill2 == CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_DAYLIGHT
            val isIll1Daylight = ill1 == CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_D65 ||
                ill1 == CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_D55 ||
                ill1 == CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_D50 ||
                ill1 == CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_DAYLIGHT

            val daylightMat = when {
                isIll2Daylight -> fm2Raw
                isIll1Daylight -> fm1Raw
                else -> fm2Raw
            }
            val tungstenMat = if (daylightMat === fm2Raw) fm1Raw else fm2Raw

            // Estimate daylight weight [0..1] from neutral color point (high B/R = tungsten, balanced/low B/R = daylight)
            val neutral = getMeta(res, physRes, CaptureResult.SENSOR_NEUTRAL_COLOR_POINT)
            val daylightWeight = if (neutral != null && neutral.size >= 3) {
                val nr = neutral[0].toFloat().coerceAtLeast(0.05f)
                val nb = neutral[2].toFloat().coerceAtLeast(0.05f)
                val rbRatio = nr / nb // ~0.55 under 2850K tungsten, ~1.25+ under 6500K daylight
                ((rbRatio - 0.58f) / 0.65f).coerceIn(0f, 1f)
            } else {
                0.85f
            }
            val blended = FloatArray(9) { i ->
                tungstenMat[i] * (1f - daylightWeight) + daylightMat[i] * daylightWeight
            }
            return normalizeCcmRows(blended)
        }
        if (fm2Raw != null) return normalizeCcmRows(fm2Raw)
        if (fm1Raw != null) return normalizeCcmRows(fm1Raw)

        return floatArrayOf(1.35f, -0.28f, -0.07f, -0.18f, 1.32f, -0.14f, 0.02f, -0.34f, 1.32f)
    }

    private fun normalizeCcmRows(m: FloatArray): FloatArray {
        val out = m.copyOf()
        for (row in 0 until 3) {
            val s = out[row * 3] + out[row * 3 + 1] + out[row * 3 + 2]
            if (s in 0.72f..1.38f) {
                out[row * 3] /= s
                out[row * 3 + 1] /= s
                out[row * 3 + 2] /= s
            }
        }
        return out
    }

    private fun extractLensShadingMap(res: TotalCaptureResult, physRes: CaptureResult?): Triple<FloatArray?, Int, Int> {
        val map = getMeta(res, physRes, CaptureResult.STATISTICS_LENS_SHADING_CORRECTION_MAP) ?: return Triple(null, 0, 0)
        val w = map.columnCount
        val h = map.rowCount
        if (w <= 0 || h <= 0) return Triple(null, 0, 0)
        val arr = FloatArray(w * h * 4)
        map.copyGainFactors(arr, 0)
        return Triple(arr, w, h)
    }

    private fun extractNoiseProfile(res: TotalCaptureResult, physRes: CaptureResult?): Pair<Float, Float> {
        val np = getMeta(res, physRes, CaptureResult.SENSOR_NOISE_PROFILE)
        if (np != null && np.isNotEmpty()) {
            val s = np.map { it.first }.average().toFloat().coerceIn(1e-5f, 0.05f)
            val o = np.map { it.second }.average().toFloat().coerceIn(1e-7f, 0.01f)
            return s to o
        }
        val isoScale = (lastPreviewIso / 100.0f).coerceIn(0.5f, 64.0f)
        return (0.0005f * isoScale) to (0.00001f * isoScale * isoScale)
    }

    private fun applyExposureCompensation(builder: CaptureRequest.Builder, chars: CameraCharacteristics, ev: Float) {
        val range = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
            ?: logicalCharacteristics?.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
            ?: return
        val step = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)
            ?: logicalCharacteristics?.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)
            ?: return
        val stepFloat = step.toFloat()
        if (stepFloat <= 0f) return
        val index = (ev / stepFloat).roundToInt().coerceIn(range.lower, range.upper)
        builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, index)
    }

    private fun applyZoomRatio(builder: CaptureRequest.Builder, chars: CameraCharacteristics, ratio: Float) {
        val range: Range<Float>? = chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
        if (range != null) {
            builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, ratio.coerceIn(range.lower, range.upper))
        }
    }

    private fun colorTransformToFloat9(ct: ColorSpaceTransform): FloatArray {
        val m = FloatArray(9)
        for (row in 0 until 3) {
            for (col in 0 until 3) {
                val r = ct.getElement(col, row)
                m[row * 3 + col] = if (r.denominator != 0) r.toFloat() else 0f
            }
        }
        return m
    }

    private fun multiply3x3(a: FloatArray, b: FloatArray): FloatArray {
        val out = FloatArray(9)
        for (r in 0 until 3) {
            for (c in 0 until 3) {
                out[r * 3 + c] =
                    a[r * 3 + 0] * b[0 * 3 + c] +
                    a[r * 3 + 1] * b[1 * 3 + c] +
                    a[r * 3 + 2] * b[2 * 3 + c]
            }
        }
        return out
    }

    private fun isValidCcm(m: FloatArray): Boolean {
        if (m.any { !it.isFinite() }) return false
        val trace = m[0] + m[4] + m[8]
        if (trace !in 1.4f..8.5f) return false
        for (row in 0 until 3) {
            val rowSum = m[row * 3] + m[row * 3 + 1] + m[row * 3 + 2]
            if (rowSum !in 0.72f..1.38f) return false
        }
        return true
    }

    private fun halfBitsToFloat(h: Int): Float {
        val sign = (h and 0x8000) shl 16
        val exp = (h ushr 10) and 0x1F
        val mant = h and 0x03FF
        val bits = when (exp) {
            0 -> if (mant == 0) sign else {
                var m = mant
                var e = -14
                while ((m and 0x0400) == 0) { m = m shl 1; e-- }
                sign or ((e + 127) shl 23) or ((m and 0x03FF) shl 13)
            }
            31 -> sign or 0x7F800000 or (mant shl 13)
            else -> sign or ((exp + 112) shl 23) or (mant shl 13)
        }
        return java.lang.Float.intBitsToFloat(bits)
    }

    private fun linearToSrgb(x: Float): Float {
        val c = x.coerceIn(0f, 1f)
        return if (c <= 0.0031308f) c * 12.92f else 1.055f * c.pow(1f / 2.4f) - 0.055f
    }

    private fun closeCameraLocked() {
        runCatching { captureSession?.close() }
        captureSession = null
        runCatching { cameraDevice?.close() }
        cameraDevice = null
        openCameraId = null
        openPhysicalCameraId = null
        logicalCharacteristics = null
        runCatching { rawImageReader?.close() }
        rawImageReader = null
        runCatching { yuvImageReader?.close() }
        yuvImageReader = null
    }

    override fun release() {
        watchdogJob?.cancel()
        recoveryJob?.cancel()
        closeCameraLocked()
        sessionExecutor.shutdown()
        cameraOpsExecutor.shutdown()
        cameraThread.quitSafely()
    }
}
