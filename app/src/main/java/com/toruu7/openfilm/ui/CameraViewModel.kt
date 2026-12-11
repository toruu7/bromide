package com.toruu7.openfilm.ui

import android.app.Application
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.IntentSender
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.view.Surface
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.toruu7.openfilm.OpenFilmApp
import com.toruu7.openfilm.contract.CaptureEngineState
import com.toruu7.openfilm.contract.CaptureRequestSpec
import com.toruu7.openfilm.contract.CaptureTier
import com.toruu7.openfilm.contract.CaptureTrace
import com.toruu7.openfilm.contract.DeviceCapabilityReport
import com.toruu7.openfilm.contract.LensRole
import com.toruu7.openfilm.contract.ManualExposure
import com.toruu7.openfilm.engine.DarkroomRenderEngine
import com.toruu7.openfilm.engine.GlesFilmRenderer
import com.toruu7.openfilm.engine.LivePreviewLook
import com.toruu7.openfilm.filmpack.DarkroomAdjustments
import com.toruu7.openfilm.filmpack.AccessoryState
import com.toruu7.openfilm.filmpack.BuiltInCameraCatalog
import com.toruu7.openfilm.filmpack.CameraProfile
import com.toruu7.openfilm.filmpack.DoubleExposureBlend
import com.toruu7.openfilm.filmpack.FisheyeMode
import com.toruu7.openfilm.filmpack.FlashGelColor
import com.toruu7.openfilm.filmpack.MistMode
import com.toruu7.openfilm.filmpack.ShootingMode
import com.toruu7.openfilm.session.FilmRollItem
import com.toruu7.openfilm.session.PendingTwoShotDraft
import com.toruu7.openfilm.session.RenderJob
import com.toruu7.openfilm.session.RenderJobKind
import com.toruu7.openfilm.session.TwoShotMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

enum class DialMode {
    EXPOSURE,
    TEMPERATURE,
    SHUTTER,
    ISO
}

/** An imported .cube LUT stored in the app's private custom_luts folder. */
data class CustomLutEntry(val path: String, val name: String)

data class SavedMediaPhoto(
    val uri: Uri,
    val displayName: String,
    val dateTakenMs: Long,
    val width: Int,
    val height: Int
)

data class FocalLengthOption(
    val focalMm: Int,
    val physicalRole: LensRole,
    val physicalFocalMm: Int,
    val isNativeOptical: Boolean,
    val subLabel: String
) {
    val cropFactor: Float
        get() = (focalMm.toFloat() / physicalFocalMm.coerceAtLeast(1).toFloat()).coerceIn(1.0f, 5.0f)
}

data class CameraUiState(
    val selectedCamera: CameraProfile = BuiltInCameraCatalog.cameraById("solaris_35"),
    val accessories: AccessoryState = AccessoryState(timestampEnabled = true),
    val evBias: Float = 0f,
    val wbKelvin: Int? = null,
    val activeDialMode: DialMode = DialMode.EXPOSURE,
    val dialExpanded: Boolean = true,
    val flashEnabled: Boolean = false,
    val timerSeconds: Int = 0,          // 0, 3, 10 (exact Dazz Cam self-timer)
    val timerCountdown: Int = 0,        // >0 while counting down
    val showGrid: Boolean = true,       // # Composition grid toggle
    val showLevel: Boolean = false,     // + Live horizon level crosshair toggle
    val opticalWindowMode: Boolean = false, // Dazz Cam compact optical viewfinder window vs full viewfinder
    val saveDngOverride: Boolean? = null,
    val horizonRollDeg: Float = 0f,
    val frontScreenFlashColor: Long? = null,
    val shutterFlashPulse: Boolean = false,
    val statusBanner: String? = null,
    val deviceRotationDegrees: Int = 0,
    val requestedLensRole: LensRole? = null,
    val targetFocalMm: Int? = null,     // Exact desired 35mm-equivalent focal length (e.g. 24, 35, 50, 85, 105)
    val lensSwitchSeq: Int = 0,
    val liveLookEnabled: Boolean = true,      // Show the film look in the viewfinder
    val fullResExport: Boolean = false,       // Save at sensor resolution instead of 3600 px
    val ultraHdrEnabled: Boolean = true,      // Ultra HDR JPEGs on Android 14+
    val locationTagging: Boolean = false,     // Opt-in GPS EXIF
    val customLutPath: String? = null,        // Imported .cube used instead of the camera's look
    val customLutName: String? = null
)

class CameraViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as OpenFilmApp
    private val engine = app.captureEngine
    private val twoShotStore = app.twoShotStore
    private val renderQueue = app.renderQueue
    private val traceStore = app.traceStore
    val darkroomEngine: DarkroomRenderEngine = app.darkroomEngine

    private val stagingDir = File(application.filesDir, "negative_staging").apply { mkdirs() }
    private val prefs = application.getSharedPreferences("bromide_prefs", Context.MODE_PRIVATE)
    private val prefJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private var userExplicitTimestamp: Boolean = prefs.getBoolean(KEY_TIMESTAMP_USER_SET, false)
    private var savedLensRole: LensRole? = prefs.getString(KEY_LENS_ROLE, null)?.let { name ->
        runCatching { LensRole.valueOf(name) }.getOrNull()
    }

    private val _uiState = MutableStateFlow(loadPersistedUiState())
    val uiState: StateFlow<CameraUiState> = _uiState.asStateFlow()

    private val _savedGallery = MutableStateFlow<List<SavedMediaPhoto>>(emptyList())
    val savedGallery: StateFlow<List<SavedMediaPhoto>> = _savedGallery.asStateFlow()

    val engineState: StateFlow<CaptureEngineState> = engine.state
    val capabilityReport: StateFlow<DeviceCapabilityReport?> = engine.capabilityReport
    val pendingDraft: StateFlow<PendingTwoShotDraft?> = twoShotStore.pendingDraft
    val filmRoll: StateFlow<List<FilmRollItem>> = renderQueue.filmRoll
    val pendingQueueCount: StateFlow<Int> = renderQueue.pendingCount
    val traces: StateFlow<List<CaptureTrace>> = traceStore.traces

    private var initialized = false
    private var timerJob: Job? = null
    private var bannerJob: Job? = null
    private var pinchPhysicalSwitchJob: Job? = null
    private val lensSwitchChannel = Channel<LensRole>(Channel.CONFLATED)
    private val latestRequestedLensRole = AtomicReference<LensRole?>(null)
    private var lastBackLensRole: LensRole = savedLensRole?.takeIf { it != LensRole.FRONT } ?: LensRole.MAIN_WIDE
    private var lastRollUpdateMs: Long = 0L
    // Set synchronously on the main thread before the first suspension, so a double tap on the
    // shutter cannot start two captures before engine.state reports isCapturing.
    private val captureInFlight = AtomicBoolean(false)
    private val customLutDir = File(application.filesDir, "custom_luts").apply { mkdirs() }

    private val _liveLook = MutableStateFlow<LivePreviewLook?>(null)
    /** The film look the viewfinder should show, or null for the plain camera feed. */
    val liveLook: StateFlow<LivePreviewLook?> = _liveLook.asStateFlow()
    private var liveLookJob: Job? = null

    private val _customLuts = MutableStateFlow<List<CustomLutEntry>>(emptyList())
    val customLuts: StateFlow<List<CustomLutEntry>> = _customLuts.asStateFlow()

    companion object {
        private const val KEY_CAMERA_ID = "selected_camera_id"
        private const val KEY_ACCESSORIES_JSON = "accessories_json"
        private const val KEY_TIMESTAMP_USER_SET = "timestamp_user_set"
        private const val KEY_EV_BIAS = "ev_bias"
        private const val KEY_WB_KELVIN = "wb_kelvin"
        private const val KEY_FLASH_ENABLED = "flash_enabled"
        private const val KEY_TIMER_SECONDS = "timer_seconds"
        private const val KEY_SHOW_GRID = "show_grid"
        private const val KEY_SHOW_LEVEL = "show_level"
        private const val KEY_OPTICAL_WINDOW = "optical_window_mode"
        private const val KEY_SAVE_DNG = "save_dng_override"
        private const val KEY_LENS_ROLE = "lens_role"
        private const val KEY_TARGET_FOCAL_MM = "target_focal_mm"
        private const val KEY_LIVE_LOOK = "live_look"
        private const val KEY_FULL_RES = "full_res_export"
        private const val KEY_ULTRA_HDR = "ultra_hdr"
        private const val KEY_LOCATION = "location_tagging"
        private const val KEY_CUSTOM_LUT_PATH = "custom_lut_path"
        private const val KEY_CUSTOM_LUT_NAME = "custom_lut_name"
        /** Full-resolution darkroom exports decode the source at most this large. */
        const val FULL_RES_DECODE_LIMIT = 8192
    }

    private fun loadPersistedUiState(): CameraUiState {
        val camId = prefs.getString(KEY_CAMERA_ID, "solaris_35") ?: "solaris_35"
        val profile = BuiltInCameraCatalog.cameraById(camId)
        val rawAcc = prefs.getString(KEY_ACCESSORIES_JSON, null)
        val decodedAcc = if (!rawAcc.isNullOrBlank()) {
            runCatching { prefJson.decodeFromString<AccessoryState>(rawAcc) }.getOrNull()
        } else null
        val acc = (decodedAcc ?: AccessoryState(timestampEnabled = profile.defaultTimestampEnabled))
            .normalizedFor(profile)
        val ev = prefs.getFloat(KEY_EV_BIAS, 0f).coerceIn(-2.0f, 2.0f)
        val wbRaw = prefs.getInt(KEY_WB_KELVIN, -1)
        val wb = if (wbRaw in 2600..7800) wbRaw else null
        val flash = prefs.getBoolean(KEY_FLASH_ENABLED, false)
        val timer = prefs.getInt(KEY_TIMER_SECONDS, 0).let { if (it in listOf(0, 3, 10)) it else 0 }
        val grid = prefs.getBoolean(KEY_SHOW_GRID, true)
        val level = prefs.getBoolean(KEY_SHOW_LEVEL, false)
        val optWin = prefs.getBoolean(KEY_OPTICAL_WINDOW, false)
        val dngRaw = prefs.getInt(KEY_SAVE_DNG, -1)
        val dngOverride = when (dngRaw) {
            0 -> false
            1 -> true
            else -> null
        }
        val savedFocalRaw = prefs.getInt(KEY_TARGET_FOCAL_MM, -1)
        val savedFocal = if (savedFocalRaw in 10..240) savedFocalRaw else null
        val customLut = prefs.getString(KEY_CUSTOM_LUT_PATH, null)?.takeIf { File(it).exists() }
        return CameraUiState(
            selectedCamera = profile,
            accessories = acc,
            evBias = ev,
            wbKelvin = wb,
            flashEnabled = flash,
            timerSeconds = timer,
            showGrid = grid,
            showLevel = level,
            opticalWindowMode = optWin,
            saveDngOverride = dngOverride,
            targetFocalMm = savedFocal,
            liveLookEnabled = prefs.getBoolean(KEY_LIVE_LOOK, true),
            fullResExport = prefs.getBoolean(KEY_FULL_RES, false),
            ultraHdrEnabled = prefs.getBoolean(KEY_ULTRA_HDR, true),
            locationTagging = prefs.getBoolean(KEY_LOCATION, false) && hasLocationPermission(),
            customLutPath = customLut,
            customLutName = customLut?.let { prefs.getString(KEY_CUSTOM_LUT_NAME, null) ?: File(it).nameWithoutExtension }
        )
    }

    private fun persistSettings(state: CameraUiState = _uiState.value) {
        val accStr = runCatching { prefJson.encodeToString(state.accessories) }.getOrNull()
        prefs.edit().apply {
            putString(KEY_CAMERA_ID, state.selectedCamera.id)
            if (accStr != null) putString(KEY_ACCESSORIES_JSON, accStr)
            putBoolean(KEY_TIMESTAMP_USER_SET, userExplicitTimestamp)
            putFloat(KEY_EV_BIAS, state.evBias)
            putInt(KEY_WB_KELVIN, state.wbKelvin ?: -1)
            putBoolean(KEY_FLASH_ENABLED, state.flashEnabled)
            putInt(KEY_TIMER_SECONDS, state.timerSeconds)
            putBoolean(KEY_SHOW_GRID, state.showGrid)
            putBoolean(KEY_SHOW_LEVEL, state.showLevel)
            putBoolean(KEY_OPTICAL_WINDOW, state.opticalWindowMode)
            putInt(
                KEY_SAVE_DNG,
                when (state.saveDngOverride) {
                    true -> 1
                    false -> 0
                    null -> -1
                }
            )
            putInt(KEY_TARGET_FOCAL_MM, state.targetFocalMm ?: -1)
            putBoolean(KEY_LIVE_LOOK, state.liveLookEnabled)
            putBoolean(KEY_FULL_RES, state.fullResExport)
            putBoolean(KEY_ULTRA_HDR, state.ultraHdrEnabled)
            putBoolean(KEY_LOCATION, state.locationTagging)
            if (state.customLutPath != null) {
                putString(KEY_CUSTOM_LUT_PATH, state.customLutPath)
                putString(KEY_CUSTOM_LUT_NAME, state.customLutName)
            } else {
                remove(KEY_CUSTOM_LUT_PATH)
                remove(KEY_CUSTOM_LUT_NAME)
            }
            savedLensRole?.let { putString(KEY_LENS_ROLE, it.name) }
            apply()
        }
    }

    init {
        val restored = _uiState.value
        refreshLiveLook()
        refreshCustomLuts()
        // Staged negatives from crashed or force-stopped sessions are never cleaned up otherwise
        renderQueue.cleanOrphanedStagingFiles(stagingDir, twoShotKeepPaths())
        engine.setPreferredInitialLensRole(savedLensRole)
        engine.setExposureBias(restored.evBias)
        engine.setWhiteBalanceKelvin(restored.wbKelvin)
        engine.setFlashEnabled(restored.flashEnabled)
        renderQueue.prewarmLook(BuiltInCameraCatalog.lookFor(restored.selectedCamera))
        viewModelScope.launch {
            renderQueue.pendingCount.collect { count ->
                if (count == 0) refreshSavedRoll()
            }
        }
        // Single conflated lens-switch worker: zero dropped switches and automatic coalescing of rapid taps!
        viewModelScope.launch {
            for (targetRole in lensSwitchChannel) {
                engine.switchLens(targetRole)
                if (latestRequestedLensRole.compareAndSet(targetRole, null)) {
                    val actualLens = engineState.value.activeLens
                    val currentUi = _uiState.value
                    val syncedCrop = if (actualLens != null && currentUi.targetFocalMm != null) {
                        (currentUi.targetFocalMm.toFloat() / actualLens.equivalentFocalLengthMm.coerceAtLeast(1).toFloat())
                            .coerceIn(1.0f, 5.0f)
                    } else currentUi.accessories.digitalCropFactor
                    _uiState.value = currentUi.copy(
                        requestedLensRole = null,
                        accessories = currentUi.accessories.copy(digitalCropFactor = syncedCrop)
                    )
                }
            }
        }
    }

    private fun twoShotKeepPaths(): Set<String> {
        val draft = twoShotStore.pendingDraft.value ?: return emptySet()
        val neg = draft.firstShot
        return listOfNotNull(neg.bufferFilePath, neg.optionalDngPath, neg.proxyThumbnailPath).toSet()
    }

    private fun refreshLiveLook() {
        val ui = _uiState.value
        liveLookJob?.cancel()
        if (!ui.liveLookEnabled) {
            _liveLook.value = null
            return
        }
        val look = BuiltInCameraCatalog.lookFor(ui.selectedCamera)
        val lutPath = ui.customLutPath
        liveLookJob = viewModelScope.launch(Dispatchers.IO) {
            _liveLook.value = LivePreviewLook.load(app, look, lutPath)
        }
    }

    fun toggleLiveLook() {
        val next = _uiState.value.copy(liveLookEnabled = !_uiState.value.liveLookEnabled)
        _uiState.value = next
        persistSettings(next)
        refreshLiveLook()
    }

    fun toggleFullResExport() {
        val next = _uiState.value.copy(fullResExport = !_uiState.value.fullResExport)
        _uiState.value = next
        persistSettings(next)
        showBanner(if (next.fullResExport) "Saving at full sensor resolution" else "Saving at 3600 px")
    }

    fun toggleUltraHdr() {
        val next = _uiState.value.copy(ultraHdrEnabled = !_uiState.value.ultraHdrEnabled)
        _uiState.value = next
        persistSettings(next)
        if (next.ultraHdrEnabled && Build.VERSION.SDK_INT < 34) {
            showBanner("Ultra HDR needs Android 14; photos stay SDR on this phone")
        }
    }

    fun hasLocationPermission(): Boolean {
        val ctx = getApplication<Application>()
        return listOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION)
            .any { ctx.checkSelfPermission(it) == android.content.pm.PackageManager.PERMISSION_GRANTED }
    }

    /** Turns location tagging on or off. Turning it on only sticks once a location permission is granted. */
    fun setLocationTagging(enabled: Boolean) {
        val allowed = enabled && hasLocationPermission()
        val next = _uiState.value.copy(locationTagging = allowed)
        _uiState.value = next
        persistSettings(next)
        if (enabled && !allowed) showBanner("Location permission denied")
    }

    /** Most recent cached fix from any provider; never turns on GPS or waits for a new fix. */
    @android.annotation.SuppressLint("MissingPermission")
    private fun lastKnownLocation(): android.location.Location? {
        if (!_uiState.value.locationTagging || !hasLocationPermission()) return null
        val lm = getApplication<Application>().getSystemService(Context.LOCATION_SERVICE) as? android.location.LocationManager
            ?: return null
        return runCatching {
            lm.getProviders(true).mapNotNull { provider ->
                runCatching { lm.getLastKnownLocation(provider) }.getOrNull()
            }.maxByOrNull { it.time }
        }.getOrNull()?.takeIf { System.currentTimeMillis() - it.time < 30 * 60_000L }
    }

    // --- Imported .cube LUTs ---
    fun refreshCustomLuts() {
        viewModelScope.launch(Dispatchers.IO) {
            _customLuts.value = customLutDir.listFiles { f -> f.isFile && f.name.endsWith(".cube", ignoreCase = true) }
                .orEmpty()
                .sortedByDescending { it.lastModified() }
                .map { CustomLutEntry(it.absolutePath, displayNameForLut(it)) }
        }
    }

    private fun displayNameForLut(file: File): String =
        file.nameWithoutExtension.substringAfter('_', file.nameWithoutExtension)

    /** Uses an imported LUT as the in-camera look (live preview and new captures), or the camera's own look for null. */
    fun selectCustomLut(entry: CustomLutEntry?) {
        val next = _uiState.value.copy(customLutPath = entry?.path, customLutName = entry?.name)
        _uiState.value = next
        persistSettings(next)
        refreshLiveLook()
    }

    /** Imports a .cube file and immediately shoots with it. */
    fun importLutAsCameraLook(uri: Uri) {
        viewModelScope.launch {
            val imported = importCustomCubeLut(uri)
            if (imported == null) {
                showBanner("Could not read that .cube file")
            } else {
                selectCustomLut(CustomLutEntry(imported.first, imported.second))
                showBanner("Shooting with ${imported.second}")
            }
        }
    }

    fun deleteCustomLut(entry: CustomLutEntry) {
        viewModelScope.launch(Dispatchers.IO) {
            File(entry.path).delete()
            if (_uiState.value.customLutPath == entry.path) {
                withContext(Dispatchers.Main) { selectCustomLut(null) }
            }
            refreshCustomLuts()
        }
    }

    // --- Manual exposure (shutter / ISO) ---
    /** Sets a manual shutter time; ISO stays at its manual value or the current metered one. */
    fun setManualShutter(exposureNs: Long) {
        val current = engine.currentMeteredExposure() ?: return
        engine.setManualExposure(ManualExposure(current.iso, exposureNs))
    }

    /** Sets a manual ISO; the shutter stays at its manual value or the current metered one. */
    fun setManualIso(iso: Int) {
        val current = engine.currentMeteredExposure() ?: return
        engine.setManualExposure(ManualExposure(iso, current.exposureTimeNs))
    }

    fun resetManualExposure() {
        engine.setManualExposure(null)
    }

    fun meteredExposure(): ManualExposure? = engine.currentMeteredExposure()

    fun initializeCameraHardware() {
        if (initialized) return
        initialized = true
        viewModelScope.launch {
            engine.initialize()
        }
    }

    fun refreshSavedRoll() {
        viewModelScope.launch(Dispatchers.IO) {
            val photos = queryOpenFilmMediaStore()
            _savedGallery.value = photos
            if (photos.isNotEmpty() || renderQueue.pendingCount.value == 0) {
                renderQueue.pruneMissingSavedItems(photos.map { it.uri }.toSet())
            }
        }
    }

    private fun queryOpenFilmMediaStore(): List<SavedMediaPhoto> = runCatching {
        val list = mutableListOf<SavedMediaPhoto>()
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.DATE_ADDED,
            MediaStore.Images.Media.WIDTH,
            MediaStore.Images.Media.HEIGHT
        )
        val selection = "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?"
        val selectionArgs = arrayOf("%DCIM/OpenFilm%")
        val sort = "${MediaStore.Images.Media.DATE_ADDED} DESC"
        app.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            projection,
            selection,
            selectionArgs,
            sort
        )?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
            val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
            val wCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.WIDTH)
            val hCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.HEIGHT)
            var count = 0
            while (cursor.moveToNext() && count < 120) {
                val id = cursor.getLong(idCol)
                val name = cursor.getString(nameCol) ?: "OpenFilm"
                if (name.endsWith(".dng", ignoreCase = true)) continue
                val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                list += SavedMediaPhoto(
                    uri = uri,
                    displayName = name,
                    dateTakenMs = cursor.getLong(dateCol) * 1000L,
                    width = cursor.getInt(wCol),
                    height = cursor.getInt(hCol)
                )
                count++
            }
        }
        list
    }.getOrElse { emptyList() }

    /**
     * Deletes one or more photos from MediaStore AND evicts matching in-memory live FilmRollItems
     * so deleted images never remain as ghost entries. Returns an optional OS IntentSender if
     * Android Scoped Storage requires user confirmation for non-app-owned files.
     */
    suspend fun deleteSavedPhotos(uris: List<Uri>): IntentSender? = withContext(Dispatchers.IO) {
        if (uris.isEmpty()) return@withContext null
        val uriSet = uris.toSet()
        // Always evict matching live session items, proxy files, and Film Roll LruCache entries immediately
        FilmRollBitmapCache.evictUris(uriSet)
        renderQueue.removeItemsByUris(uriSet)

        val needsSystemConsent = mutableListOf<Uri>()
        for (uri in uris) {
            val deleted = runCatching {
                app.contentResolver.delete(uri, null, null)
            }.getOrDefault(-1)
            if (deleted <= 0) {
                // Verify whether the row still exists in MediaStore (e.g. owned by an earlier install UID)
                val stillExists = runCatching {
                    app.contentResolver.query(uri, arrayOf(MediaStore.Images.Media._ID), null, null, null)?.use { it.moveToFirst() } ?: false
                }.getOrDefault(false)
                if (stillExists) {
                    needsSystemConsent += uri
                }
            }
        }

        _savedGallery.value = queryOpenFilmMediaStore()

        if (needsSystemConsent.isNotEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                MediaStore.createDeleteRequest(app.contentResolver, needsSystemConsent).intentSender
            }.getOrNull()
        } else {
            null
        }
    }

    fun deleteSavedPhoto(uri: Uri) {
        viewModelScope.launch {
            deleteSavedPhotos(listOf(uri))
        }
    }

    suspend fun saveDarkroomEditedBitmap(
        bitmap: Bitmap,
        filterTag: String,
        sourceUri: Uri? = null,
        refreshGallery: Boolean = true
    ): Uri? = withContext(Dispatchers.IO) {
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
        val safeTag = filterTag.replace(Regex("[^A-Za-z0-9]"), "").ifEmpty { "Darkroom" }
        val fileName = "OF_${safeTag}_${stamp}_${UUID.randomUUID().toString().take(4)}.jpg"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/OpenFilm")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val resolver = app.contentResolver
        val tmp = File(app.cacheDir, "darkroom_${UUID.randomUUID()}.jpg")
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return@withContext null
        val ok = runCatching {
            tmp.outputStream().buffered().use { out -> check(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)) }
            // Keep the original's capture date, camera, exposure and GPS data; the pixels are already upright
            sourceUri?.let { src -> runCatching { DarkroomExif.copy(app, src, tmp, "Bromide ${com.toruu7.openfilm.BuildConfig.VERSION_NAME}") } }
            resolver.openOutputStream(uri)?.use { out -> tmp.inputStream().use { it.copyTo(out) } }
                ?: error("Cannot open MediaStore output stream")
        }.isSuccess
        tmp.delete()
        if (!ok) {
            runCatching { resolver.delete(uri, null, null) }
            return@withContext null
        }
        values.clear()
        values.put(MediaStore.Images.Media.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        if (refreshGallery) _savedGallery.value = queryOpenFilmMediaStore()
        uri
    }

    /** Capture time from the photo's EXIF, so the darkroom date stamp shows when it was taken. */
    suspend fun readCaptureTimestamp(uri: Uri): Long? = withContext(Dispatchers.IO) {
        DarkroomExif.captureTimestampMs(app, uri)
    }

    /**
     * Applies one darkroom edit to several photos and saves each as a new picture. Runs on the
     * darkroom GPU thread one photo at a time. Returns how many photos were saved.
     */
    suspend fun batchApplyDarkroom(uris: List<Uri>, adjustments: DarkroomAdjustments, filterTag: String): Int {
        var saved = 0
        val fullRes = _uiState.value.fullResExport
        val decodeLimit = if (fullRes) FULL_RES_DECODE_LIMIT else GlesFilmRenderer.MAX_OUTPUT_LONG_EDGE
        for ((index, uri) in uris.withIndex()) {
            showBanner("Developing ${index + 1} of ${uris.size}")
            val ok = runCatching {
                val src = decodeForExport(uri, decodeLimit) ?: return@runCatching false
                try {
                    val ts = readCaptureTimestamp(uri)
                    val out = darkroomEngine.render(
                        source = src,
                        adjustments = adjustments,
                        badgeLabel = "BROMIDE",
                        captureTimestampMs = ts,
                        maxOutputLongEdge = if (fullRes) GlesFilmRenderer.FULL_RESOLUTION else GlesFilmRenderer.MAX_OUTPUT_LONG_EDGE
                    )
                    try {
                        saveDarkroomEditedBitmap(out.bitmap, filterTag, uri, refreshGallery = false) != null
                    } finally {
                        out.bitmap.recycle()
                    }
                } finally {
                    src.recycle()
                }
            }.getOrDefault(false)
            if (ok) saved++
        }
        _savedGallery.value = withContext(Dispatchers.IO) { queryOpenFilmMediaStore() }
        showBanner(if (saved == uris.size) "Applied edit to $saved photos" else "Applied edit to $saved of ${uris.size} photos")
        return saved
    }

    /** Decodes an upright, software bitmap (never the shared thumbnail cache) for GPU export. */
    fun darkroomExportLongEdge(): Int =
        if (_uiState.value.fullResExport) GlesFilmRenderer.FULL_RESOLUTION else GlesFilmRenderer.MAX_OUTPUT_LONG_EDGE

    /** Uncached decode of a Darkroom source at the export size chosen in settings. */
    suspend fun decodeDarkroomExportSource(uri: Uri): Bitmap? =
        decodeForExport(uri, if (_uiState.value.fullResExport) FULL_RES_DECODE_LIMIT else GlesFilmRenderer.MAX_OUTPUT_LONG_EDGE)

    private suspend fun decodeForExport(uri: Uri, maxDim: Int): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            val source = android.graphics.ImageDecoder.createSource(app.contentResolver, uri)
            android.graphics.ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                val longEdge = maxOf(info.size.width, info.size.height).coerceAtLeast(1)
                if (longEdge > maxDim) {
                    val scale = maxDim.toFloat() / longEdge
                    decoder.setTargetSize(
                        (info.size.width * scale).toInt().coerceAtLeast(1),
                        (info.size.height * scale).toInt().coerceAtLeast(1)
                    )
                }
            }
        }.getOrNull()
    }

    suspend fun importCustomCubeLut(uri: Uri): Pair<String, String>? = withContext(Dispatchers.IO) {
        runCatching {
            val lutDir = File(app.filesDir, "custom_luts").apply { mkdirs() }
            val displayName = app.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            } ?: "Custom.cube"
            val cleanName = displayName.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val dest = File(lutDir, "${System.currentTimeMillis()}_$cleanName")
            app.contentResolver.openInputStream(uri)?.use { ins ->
                dest.outputStream().use { out -> ins.copyTo(out) }
            } ?: return@withContext null
            // Validate parse cleanly before returning
            val parsed = runCatching {
                dest.inputStream().buffered().use { com.toruu7.openfilm.filmpack.CubeLutParser.parseCube(it, cleanName) }
            }
            if (parsed.isFailure) {
                dest.delete()
                return@withContext null
            }
            refreshCustomLuts()
            dest.absolutePath to displayName.removeSuffix(".cube").removeSuffix(".CUBE")
        }.getOrNull()
    }

    fun onPreviewSurfaceReady(surfaceTexture: SurfaceTexture, surface: Surface) {
        viewModelScope.launch {
            if (!initialized) {
                initialized = true
                engine.initialize()
            }
            engine.attachPreviewSurface(surfaceTexture, surface)
        }
    }

    fun onPreviewSurfaceDestroyed() {
        viewModelScope.launch {
            engine.detachPreviewSurface()
        }
    }

    fun setCameraPausedForOverlay(paused: Boolean) {
        viewModelScope.launch {
            engine.setPreviewPaused(paused)
        }
    }

    fun onActivityResumed() {
        viewModelScope.launch {
            engine.setLifecyclePaused(false)
        }
    }

    fun onActivityPaused() {
        viewModelScope.launch {
            engine.setLifecyclePaused(true)
        }
    }

    fun updateDeviceRotation(degrees: Int) {
        val snapped = (((degrees + 45) / 90) * 90) % 360
        if (_uiState.value.deviceRotationDegrees != snapped) {
            _uiState.value = _uiState.value.copy(deviceRotationDegrees = snapped)
        }
    }

    fun updateHorizonRoll(rawDeg: Float) {
        if (!_uiState.value.showLevel) return
        val now = System.currentTimeMillis()
        if (now - lastRollUpdateMs < 40L) return
        lastRollUpdateMs = now
        val smoothed = _uiState.value.horizonRollDeg * 0.72f + rawDeg * 0.28f
        _uiState.value = _uiState.value.copy(horizonRollDeg = smoothed)
    }

    fun selectCamera(profile: CameraProfile) {
        val currentAcc = _uiState.value.accessories
            .let { acc ->
                // Respect user's explicit Date Stamp preference across camera switches & restarts!
                if (userExplicitTimestamp) acc else acc.copy(timestampEnabled = profile.defaultTimestampEnabled)
            }
            .normalizedFor(profile)
        val next = _uiState.value.copy(
            selectedCamera = profile,
            accessories = currentAcc,
            // Picking a camera means picking its look, so an imported LUT stops overriding it
            customLutPath = null,
            customLutName = null,
            statusBanner = "${profile.displayName} · ${profile.aspectRatio.label}"
        )
        _uiState.value = next
        persistSettings(next)
        // Pre-compile binary LUT cache in background so first shot with this camera renders fast
        renderQueue.prewarmLook(BuiltInCameraCatalog.lookFor(profile))
        clearBannerSoon()
        refreshLiveLook()
    }

    fun switchLens(role: LensRole) {
        val targetDesc = engineState.value.availableLenses.firstOrNull { it.role == role }
        val nativeMm = targetDesc?.equivalentFocalLengthMm
        switchLensInternal(role = role, desiredFocalMm = nativeMm)
    }

    /**
     * Selects ANY equivalent focal length in mm (e.g. 14, 24, 28, 35, 50, 69, 85, 105, 135).
     * Automatically binds the highest-focal physical sensor <= targetMm (zero digital blur!),
     * and applies a pure Leica/Dazz rangefinder frame-line crop for any focal length above that sensor!
     */
    fun selectFocalLengthMm(desiredMm: Int, fromPinch: Boolean = false) {
        val lenses = engineState.value.availableLenses
        if (lenses.isEmpty()) return
        val currentRole = _uiState.value.requestedLensRole ?: engineState.value.activeLens?.role
        val isFront = currentRole == LensRole.FRONT
        val pool = if (isFront) {
            lenses.filter { it.role == LensRole.FRONT }
        } else {
            lenses.filter { it.role != LensRole.FRONT }
        }.sortedBy { it.equivalentFocalLengthMm }
        if (pool.isEmpty()) return

        val minMm = pool.first().equivalentFocalLengthMm
        val maxOpticalMm = pool.last().equivalentFocalLengthMm
        val maxDigitalMm = if (isFront) (minMm * 2.2f).toInt().coerceAtLeast(50) else maxOf(135, (maxOpticalMm * 2.1f).toInt())
        val clampedMm = desiredMm.coerceIn(minMm, maxDigitalMm)

        // Pick the closest physical lens whose native focal length is <= clampedMm (with 2mm tolerance for e.g. 70 vs 69)
        val bestPhysical = pool.lastOrNull { it.equivalentFocalLengthMm <= clampedMm + 2 } ?: pool.first()
        val snappedMm = if (kotlin.math.abs(clampedMm - bestPhysical.equivalentFocalLengthMm) <= 2) {
            bestPhysical.equivalentFocalLengthMm
        } else {
            clampedMm
        }
        val activeDesc = pool.firstOrNull { it.role == currentRole } ?: bestPhysical
        val needsPhysicalSwitch = bestPhysical.role != currentRole || !engineState.value.isReady
        val displayHostFocal = if (fromPinch && bestPhysical.role != currentRole) {
            activeDesc.equivalentFocalLengthMm
        } else {
            bestPhysical.equivalentFocalLengthMm
        }
        val cropFactor = (snappedMm.toFloat() / displayHostFocal.coerceAtLeast(1).toFloat())
            .coerceIn(1.0f, 5.0f)

        val updatedAcc = _uiState.value.accessories.copy(digitalCropFactor = cropFactor)
        val nextUi = _uiState.value.copy(
            targetFocalMm = snappedMm,
            accessories = updatedAcc
        )
        _uiState.value = nextUi
        persistSettings(nextUi)

        if (needsPhysicalSwitch) {
            if (fromPinch) {
                // Brief debounce during continuous pinch-to-zoom so crossing 24mm/69mm boundaries never thrashes physical sensors
                pinchPhysicalSwitchJob?.cancel()
                pinchPhysicalSwitchJob = viewModelScope.launch {
                    delay(95L)
                    switchLensInternal(role = bestPhysical.role, desiredFocalMm = snappedMm)
                }
            } else {
                pinchPhysicalSwitchJob?.cancel()
                switchLensInternal(role = bestPhysical.role, desiredFocalMm = snappedMm)
            }
        } else {
            pinchPhysicalSwitchJob?.cancel()
        }
    }

    /**
     * Smooth pinch-to-zoom handler operating in real 35mm-equivalent focal length (mm).
     * Crosses smoothly across physical optical lenses and draws digital bright-line crops in between!
     */
    fun onPinchFocalScale(scaleDelta: Float) {
        if (!scaleDelta.isFinite() || scaleDelta <= 0f) return
        val lenses = engineState.value.availableLenses
        if (lenses.isEmpty()) return
        val currentRole = _uiState.value.requestedLensRole ?: engineState.value.activeLens?.role
        val activeDesc = lenses.firstOrNull { it.role == currentRole } ?: engineState.value.activeLens ?: return
        val currentMm = (_uiState.value.targetFocalMm ?: activeDesc.equivalentFocalLengthMm).toFloat()
        val nextMm = (currentMm * scaleDelta).let { kotlin.math.round(it).toInt() }
        if (nextMm != currentMm.toInt()) {
            selectFocalLengthMm(nextMm, fromPinch = true)
        }
    }

    /**
     * Builds the clean ordered prime focal-length stops for the active camera facing (Rear or Front),
     * combining real physical optical lenses (0.6x / 1x / 3x) with classic 35mm film prime crops (28, 35, 50, 85, 105, 135).
     */
    fun focalLengthOptions(
        availableLenses: List<com.toruu7.openfilm.contract.LensDescriptor>,
        isFront: Boolean
    ): List<FocalLengthOption> {
        val pool = if (isFront) {
            availableLenses.filter { it.role == LensRole.FRONT }
        } else {
            availableLenses.filter { it.role != LensRole.FRONT }
        }.sortedBy { it.equivalentFocalLengthMm }
        if (pool.isEmpty()) return emptyList()

        val minMm = pool.first().equivalentFocalLengthMm
        val maxOpticalMm = pool.last().equivalentFocalLengthMm
        val classicPrimes = if (isFront) {
            listOf(28, 35, 50)
        } else {
            listOf(28, 35, 50, 85, 105, 135, 200, 300)
        }

        val options = mutableListOf<FocalLengthOption>()
        // 1. Add all real physical optical lenses (dynamically labeled 0.5x / 0.6x / 1x / 2x / 3x / 5x / 10x)
        for (lens in pool) {
            options += FocalLengthOption(
                focalMm = lens.equivalentFocalLengthMm,
                physicalRole = lens.role,
                physicalFocalMm = lens.equivalentFocalLengthMm,
                isNativeOptical = true,
                subLabel = if (isFront) "1x" else lens.opticalZoomLabel
            )
        }
        // 2. Add classic prime digital frame-line crops (skip if within 3mm of a real optical lens)
        val maxAllowed = if (isFront) (minMm * 2.2f).toInt().coerceAtLeast(50) else maxOf(135, (maxOpticalMm * 2.1f).toInt())
        for (prime in classicPrimes) {
            if (prime < minMm + 3 || prime > maxAllowed) continue
            if (pool.any { kotlin.math.abs(it.equivalentFocalLengthMm - prime) <= 3 }) continue
            val hostLens = pool.lastOrNull { it.equivalentFocalLengthMm < prime } ?: pool.first()
            options += FocalLengthOption(
                focalMm = prime,
                physicalRole = hostLens.role,
                physicalFocalMm = hostLens.equivalentFocalLengthMm,
                isNativeOptical = false,
                subLabel = "mm"
            )
        }
        return options.sortedBy { it.focalMm }
    }

    private fun switchLensInternal(role: LensRole, desiredFocalMm: Int?) {
        val currentEffective = _uiState.value.requestedLensRole ?: engineState.value.activeLens?.role
        val targetDesc = engineState.value.availableLenses.firstOrNull { it.role == role }
        val resolvedFocal = desiredFocalMm ?: targetDesc?.equivalentFocalLengthMm
        val hostFocal = targetDesc?.equivalentFocalLengthMm ?: resolvedFocal ?: 24
        val cropFactor = if (resolvedFocal != null) {
            (resolvedFocal.toFloat() / hostFocal.coerceAtLeast(1).toFloat()).coerceIn(1.0f, 5.0f)
        } else 1.0f

        if (role != LensRole.FRONT) lastBackLensRole = role
        savedLensRole = role

        if (currentEffective == role && engineState.value.isReady && latestRequestedLensRole.get() == null) {
            val next = _uiState.value.copy(
                targetFocalMm = resolvedFocal,
                accessories = _uiState.value.accessories.copy(digitalCropFactor = cropFactor)
            )
            _uiState.value = next
            persistSettings(next)
            return
        }

        // Optimistic instant pill update + bump sequence so OpticalViewfinder snapshots the live frame at t=0ms
        val next = _uiState.value.copy(
            requestedLensRole = role,
            targetFocalMm = resolvedFocal,
            accessories = _uiState.value.accessories.copy(digitalCropFactor = cropFactor),
            lensSwitchSeq = _uiState.value.lensSwitchSeq + 1
        )
        _uiState.value = next
        persistSettings(next)
        latestRequestedLensRole.set(role)
        engine.preemptPendingSwitch()
        lensSwitchChannel.trySend(role)
    }

    fun flipFrontRearCamera() {
        pinchPhysicalSwitchJob?.cancel()
        val current = _uiState.value.requestedLensRole ?: engineState.value.activeLens?.role
        val target = if (current == LensRole.FRONT) lastBackLensRole else LensRole.FRONT
        val targetDesc = engineState.value.availableLenses.firstOrNull { it.role == target }
            ?: engineState.value.availableLenses.firstOrNull { it.role == LensRole.MAIN_WIDE }
        if (targetDesc != null) {
            switchLensInternal(role = targetDesc.role, desiredFocalMm = targetDesc.equivalentFocalLengthMm)
        }
    }

    fun setDialMode(mode: DialMode) {
        _uiState.value = _uiState.value.copy(activeDialMode = mode)
    }

    fun setEvBias(ev: Float) {
        val snapped = (Math.round(ev * 10f) / 10f).coerceIn(-2.0f, 2.0f)
        if (_uiState.value.evBias != snapped) {
            val next = _uiState.value.copy(evBias = snapped)
            _uiState.value = next
            engine.setExposureBias(snapped)
            persistSettings(next)
        }
    }

    fun setWbKelvin(kelvin: Int?) {
        val clamped = kelvin?.coerceIn(2600, 7800)
        if (_uiState.value.wbKelvin != clamped) {
            val next = _uiState.value.copy(wbKelvin = clamped)
            _uiState.value = next
            engine.setWhiteBalanceKelvin(clamped)
            persistSettings(next)
        }
    }

    fun toggleFlash() {
        val nextFlash = !_uiState.value.flashEnabled
        val next = _uiState.value.copy(flashEnabled = nextFlash)
        _uiState.value = next
        engine.setFlashEnabled(nextFlash)
        persistSettings(next)
    }

    fun cycleSelfTimer() {
        val nextSec = when (_uiState.value.timerSeconds) {
            0 -> 3
            3 -> 10
            else -> 0
        }
        val next = _uiState.value.copy(timerSeconds = nextSec)
        _uiState.value = next
        persistSettings(next)
    }

    fun toggleGrid() {
        val next = _uiState.value.copy(showGrid = !_uiState.value.showGrid)
        _uiState.value = next
        persistSettings(next)
    }

    fun toggleLevel() {
        val next = _uiState.value.copy(showLevel = !_uiState.value.showLevel)
        _uiState.value = next
        persistSettings(next)
    }

    fun toggleOpticalWindow() {
        val next = _uiState.value.copy(opticalWindowMode = !_uiState.value.opticalWindowMode)
        _uiState.value = next
        persistSettings(next)
    }

    fun toggleSaveDngOverride() {
        val cur = _uiState.value.saveDngOverride ?: _uiState.value.selectedCamera.defaultSaveDng
        val next = _uiState.value.copy(saveDngOverride = !cur)
        _uiState.value = next
        persistSettings(next)
    }

    fun triggerTapToFocus(normX: Float, normY: Float) {
        engine.triggerTapToFocus(normX, normY)
    }

    // --- Optical Accessories & Liit Glow / Mist / Dust Filters ---
    fun setMistMode(mode: MistMode) = updateAccessories {
        it.copy(
            mistMode = mode,
            glowIntensity = if (mode == MistMode.NONE) 0f else if (it.mistMode == MistMode.NONE) mode.defaultIntensity else it.glowIntensity.coerceAtLeast(0.25f)
        )
    }
    fun setGlowIntensity(v: Float) = updateAccessories { it.copy(glowIntensity = v.coerceIn(0f, 1f)) }
    fun setHalationBoost(v: Float) = updateAccessories { it.copy(halationBoost = v.coerceIn(0f, 1.1f)) }
    fun setDustIntensity(v: Float) = updateAccessories { it.copy(dustScratchesIntensity = v.coerceIn(0f, 1f)) }
    fun resetAccessories() = updateAccessories { cur ->
        AccessoryState(
            timestampEnabled = if (userExplicitTimestamp) cur.timestampEnabled else _uiState.value.selectedCamera.defaultTimestampEnabled,
            borderEnabled = cur.borderEnabled,
            digitalCropFactor = cur.digitalCropFactor
        )
    }

    fun setFisheye(mode: FisheyeMode) = updateAccessories { it.copy(fisheye = mode) }
    fun togglePrism() = updateAccessories { it.copy(prismEnabled = !it.prismEnabled) }
    fun cycleStar() = updateAccessories {
        when {
            !it.starEnabled -> it.copy(starEnabled = true, starRays = 4)
            it.starRays == 4 -> it.copy(starEnabled = true, starRays = 6)
            else -> it.copy(starEnabled = false, starRays = 4)
        }
    }
    fun toggleNd() = updateAccessories { it.copy(ndEnabled = !it.ndEnabled) }
    fun setFlashGel(color: FlashGelColor) {
        val enableFlash = color != FlashGelColor.NONE
        _uiState.value = _uiState.value.copy(flashEnabled = enableFlash || _uiState.value.flashEnabled)
        engine.setFlashEnabled(_uiState.value.flashEnabled)
        updateAccessories { it.copy(flashGel = color) }
    }
    fun toggleDoubleExposure() {
        val profile = _uiState.value.selectedCamera
        if (profile.shootingMode == ShootingMode.HALF_FRAME_DIPTYCH) {
            showBanner("Double Exposure unavailable in Half-Frame mode")
            return
        }
        updateAccessories { it.copy(doubleExposureEnabled = !it.doubleExposureEnabled) }
        if (!_uiState.value.accessories.doubleExposureEnabled &&
            twoShotStore.pendingDraft.value?.mode == TwoShotMode.DOUBLE_EXPOSURE
        ) {
            twoShotStore.discardPendingDraft()
        }
    }
    fun cycleDoubleExposureBlend() = updateAccessories {
        val next = when (it.doubleExposureBlend) {
            DoubleExposureBlend.SCREEN -> DoubleExposureBlend.ADDITIVE
            DoubleExposureBlend.ADDITIVE -> DoubleExposureBlend.LIGHTEN
            DoubleExposureBlend.LIGHTEN -> DoubleExposureBlend.SCREEN
        }
        it.copy(doubleExposureBlend = next)
    }
    fun toggleLightLeak() = updateAccessories { it.copy(lightLeakEnabled = !it.lightLeakEnabled) }
    fun toggleJitter() = updateAccessories { it.copy(jitterEnabled = !it.jitterEnabled) }
    fun toggleTimestamp() {
        userExplicitTimestamp = true
        updateAccessories { it.copy(timestampEnabled = !it.timestampEnabled) }
    }
    fun toggleBorderEnabled() = updateAccessories { it.copy(borderEnabled = !it.borderEnabled) }

    fun discardPendingShotOne() {
        twoShotStore.discardPendingDraft()
        showBanner("First exposure cleared")
    }

    private fun updateAccessories(transform: (AccessoryState) -> AccessoryState) {
        val profile = _uiState.value.selectedCamera
        val nextAcc = transform(_uiState.value.accessories).normalizedFor(profile)
        val next = _uiState.value.copy(accessories = nextAcc)
        _uiState.value = next
        persistSettings(next)
    }

    fun capturePhoto(onFrontFlashBrightness: (Boolean) -> Unit = {}) {
        if (_uiState.value.timerCountdown > 0) {
            // Cancel active countdown on second shutter press
            timerJob?.cancel()
            _uiState.value = _uiState.value.copy(timerCountdown = 0)
            return
        }
        if (engineState.value.isCapturing || captureInFlight.get() || timerJob?.isActive == true) return
        if (renderQueue.isQueueFull()) {
            showBanner("Developing queue full, wait a moment")
            return
        }

        val delaySec = _uiState.value.timerSeconds
        if (delaySec > 0) {
            timerJob = viewModelScope.launch {
                for (sec in delaySec downTo 1) {
                    _uiState.value = _uiState.value.copy(timerCountdown = sec)
                    delay(1000)
                }
                _uiState.value = _uiState.value.copy(timerCountdown = 0)
                executeImmediateCapture(onFrontFlashBrightness)
            }
        } else {
            viewModelScope.launch {
                executeImmediateCapture(onFrontFlashBrightness)
            }
        }
    }

    private suspend fun executeImmediateCapture(onFrontFlashBrightness: (Boolean) -> Unit) {
        if (!captureInFlight.compareAndSet(false, true)) return
        try {
            captureOnce(onFrontFlashBrightness)
        } finally {
            captureInFlight.set(false)
        }
    }

    private fun newRenderJob(
        jobId: String,
        kind: RenderJobKind,
        profile: CameraProfile,
        acc: AccessoryState,
        primary: com.toruu7.openfilm.contract.CapturedNegative,
        secondary: com.toruu7.openfilm.contract.CapturedNegative? = null
    ): RenderJob {
        val ui = _uiState.value
        val location = lastKnownLocation()
        return RenderJob(
            jobId = jobId,
            kind = kind,
            cameraProfileId = profile.id,
            accessories = acc,
            primary = primary,
            secondary = secondary,
            customLutPath = ui.customLutPath,
            maxOutputLongEdge = if (ui.fullResExport) GlesFilmRenderer.FULL_RESOLUTION else GlesFilmRenderer.MAX_OUTPUT_LONG_EDGE,
            ultraHdr = ui.ultraHdrEnabled,
            latitude = location?.latitude,
            longitude = location?.longitude
        )
    }

    private suspend fun captureOnce(onFrontFlashBrightness: (Boolean) -> Unit) {
        val ui = _uiState.value
        val profile = ui.selectedCamera
        val activeLens = engineState.value.activeLens
        val physFocalMm = activeLens?.equivalentFocalLengthMm ?: 24
        val liveCrop = ui.targetFocalMm?.let {
            (it.toFloat() / physFocalMm.coerceAtLeast(1).toFloat()).coerceIn(1.0f, 5.0f)
        } ?: 1.0f
        val acc = ui.accessories.copy(digitalCropFactor = liveCrop).normalizedFor(profile)
        val isFrontScreenFlash = activeLens?.role == LensRole.FRONT &&
            (ui.flashEnabled || acc.flashGel != FlashGelColor.NONE)

        try {
            if (isFrontScreenFlash) {
                val fillHex = if (acc.flashGel != FlashGelColor.NONE) acc.flashGel.argbHex else 0xFFFFF6E8L
                _uiState.value = _uiState.value.copy(frontScreenFlashColor = fillHex)
                onFrontFlashBrightness(true)
                delay(180)
            }

            _uiState.value = _uiState.value.copy(shutterFlashPulse = true)
            val shotId = UUID.randomUUID().toString().replace("-", "").take(12)

            val req = CaptureRequestSpec(
                shotId = shotId,
                cameraProfileId = profile.id,
                evBias = 0f,
                wbKelvin = ui.wbKelvin,
                requestFlash = ui.flashEnabled && !isFrontScreenFlash,
                flashGelColorRgb = acc.flashGel.takeIf { it != FlashGelColor.NONE }
                    ?.let { floatArrayOf(it.r, it.g, it.b) },
                ndStops = if (acc.ndEnabled) 1.5f else 0f,
                preferBurstHdr = profile.preferBurstHdr,
                saveOptionalDng = ui.saveDngOverride ?: profile.defaultSaveDng,
                maxBurstFrames = minOf(profile.defaultBurstFrames, 4),
                deviceRotationDegrees = ui.deviceRotationDegrees,
                stagingDirPath = stagingDir.absolutePath,
                onShutterReleased = {
                    // Release shutter pulse & front flash immediately after sensor burst (~180-250ms),
                    // before off-lock C++ HDR+ merge runs!
                    _uiState.value = _uiState.value.copy(shutterFlashPulse = false)
                    if (isFrontScreenFlash) {
                        _uiState.value = _uiState.value.copy(frontScreenFlashColor = null)
                        onFrontFlashBrightness(false)
                    }
                }
            )

            val captureResult = engine.captureStill(req)
            _uiState.value = _uiState.value.copy(shutterFlashPulse = false)

            val negative = captureResult.getOrElse { err ->
                showBanner("Capture failed: ${err.message ?: "Camera error"}")
                return
            }

            val twoShotMode = when {
                profile.shootingMode == ShootingMode.HALF_FRAME_DIPTYCH -> TwoShotMode.HALF_FRAME_DIPTYCH
                acc.doubleExposureEnabled -> TwoShotMode.DOUBLE_EXPOSURE
                else -> null
            }

            if (twoShotMode != null) {
                val existing = twoShotStore.pendingDraft.value
                if (existing == null || existing.mode != twoShotMode) {
                    twoShotStore.saveShotOne(
                        PendingTwoShotDraft(
                            mode = twoShotMode,
                            cameraProfileId = profile.id,
                            firstShot = negative,
                            accessoriesSnapshot = acc
                        )
                    )
                    showBanner(
                        if (twoShotMode == TwoShotMode.HALF_FRAME_DIPTYCH) "Frame 1 of 2 saved"
                        else "Exposure 1 of 2 saved"
                    )
                    return
                } else {
                    val consumed = twoShotStore.consumePendingDraft()!!
                    val kind = if (twoShotMode == TwoShotMode.HALF_FRAME_DIPTYCH) {
                        RenderJobKind.HALF_FRAME_DIPTYCH
                    } else {
                        RenderJobKind.DOUBLE_EXPOSURE
                    }
                    renderQueue.enqueue(newRenderJob(shotId, kind, profile, acc, negative, consumed.firstShot))
                    return
                }
            }

            renderQueue.enqueue(newRenderJob(shotId, RenderJobKind.SINGLE_STILL, profile, acc, negative))
        } finally {
            if (isFrontScreenFlash) {
                _uiState.value = _uiState.value.copy(frontScreenFlashColor = null)
                onFrontFlashBrightness(false)
            }
            _uiState.value = _uiState.value.copy(shutterFlashPulse = false)
        }
    }

    fun resetCircuitBreakers() {
        engine.resetCircuitBreakers()
        showBanner("Capture tiers reset")
    }

    fun exportDiagnosticsFile(): File {
        val gpu = renderQueue.gpuCapabilities.value
        val base = capabilityReport.value
        val enriched = if (base != null && gpu != null) {
            base.copy(
                glesRenderer = gpu.renderer,
                glesVersion = gpu.version,
                supportsRgba16fFbo = gpu.supportsRgba16fFbo,
                maxTextureSize = gpu.maxTextureSize
            )
        } else base
        return traceStore.exportDiagnosticsFile(enriched)
    }

    private fun showBanner(message: String) {
        _uiState.value = _uiState.value.copy(statusBanner = message)
        clearBannerSoon()
    }

    private fun clearBannerSoon() {
        // Restart the timer so an older banner's countdown can't clear a newer message early
        bannerJob?.cancel()
        bannerJob = viewModelScope.launch {
            delay(2200)
            _uiState.value = _uiState.value.copy(statusBanner = null)
        }
    }
}
