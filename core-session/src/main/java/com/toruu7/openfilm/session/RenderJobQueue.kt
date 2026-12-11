package com.toruu7.openfilm.session

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import com.toruu7.openfilm.contract.CapturedNegative
import com.toruu7.openfilm.engine.DiptychStitcher
import com.toruu7.openfilm.engine.GlesFilmRenderer
import com.toruu7.openfilm.engine.GpuCapabilityInfo
import com.toruu7.openfilm.filmpack.AccessoryState
import com.toruu7.openfilm.filmpack.BuiltInCameraCatalog
import com.toruu7.openfilm.filmpack.CubeLutParser
import com.toruu7.openfilm.filmpack.LookManifest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

@Serializable
enum class RenderJobKind {
    SINGLE_STILL,
    DOUBLE_EXPOSURE,
    HALF_FRAME_DIPTYCH
}

@Serializable
data class RenderJob(
    val jobId: String,
    val kind: RenderJobKind,
    val cameraProfileId: String,
    val accessories: AccessoryState,
    val primary: CapturedNegative,
    val secondary: CapturedNegative? = null,
    /** Imported .cube LUT used instead of the camera's own look, if it still exists at render time. */
    val customLutPath: String? = null,
    /** Long edge of the saved photo in pixels; [GlesFilmRenderer.FULL_RESOLUTION] keeps the sensor size. */
    val maxOutputLongEdge: Int = GlesFilmRenderer.MAX_OUTPUT_LONG_EDGE,
    /** Save an Ultra HDR JPEG (SDR image plus gain map) on Android 14 and newer. */
    val ultraHdr: Boolean = false,
    val latitude: Double? = null,
    val longitude: Double? = null
)

data class FilmRollItem(
    val jobId: String,
    val cameraName: String,
    val captureTierBadge: String,
    val isDeveloping: Boolean,
    val proxyPath: String?,
    val savedUri: Uri?,
    val timestampMs: Long,
    val error: String? = null
)

/**
 * Bounded disk-backed serial GPU render queue pinned strictly to a SINGLE dedicated OS thread
 * so the headless EGL / OpenGL ES 3.2 context never migrates across coroutine worker threads.
 */
class RenderJobQueue(
    private val context: Context,
    private val traceStore: CaptureTraceStore,
    private val appVersionName: String = "dev"
) {
    companion object {
        private const val TAG = "OpenFilmQueue"
        private const val MAX_QUEUED_JOBS = 8
        // A job that has started rendering this many times without finishing is assumed to crash the
        // process (e.g. a GPU driver fault) and is dropped instead of being retried on every launch.
        private const val MAX_RENDER_ATTEMPTS = 2
        private const val ORPHAN_MIN_AGE_MS = 5 * 60_000L
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val queueDir = File(context.filesDir, "render_jobs").apply { mkdirs() }
    private val lutCacheDir = File(context.cacheDir, "lut_bin_cache").apply { mkdirs() }

    // CRITICAL: Single dedicated OS thread guarantees EGL context affinity across all renders!
    private val glDispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "OpenFilmGlesWorker").apply { priority = Thread.NORM_PRIORITY }
    }.asCoroutineDispatcher()
    private val glScope = CoroutineScope(SupervisorJob() + glDispatcher)
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobChannel = Channel<RenderJob>(capacity = Channel.UNLIMITED)

    private val _filmRoll = MutableStateFlow<List<FilmRollItem>>(emptyList())
    val filmRoll: StateFlow<List<FilmRollItem>> = _filmRoll.asStateFlow()

    private val _pendingCount = MutableStateFlow(0)
    val pendingCount: StateFlow<Int> = _pendingCount.asStateFlow()

    private val _gpuCapabilities = MutableStateFlow<GpuCapabilityInfo?>(null)
    val gpuCapabilities: StateFlow<GpuCapabilityInfo?> = _gpuCapabilities.asStateFlow()

    private var workerStarted = false

    @Synchronized
    fun startIfNeeded() {
        if (workerStarted) return
        workerStarted = true
        recoverPersistedJobs()
        glScope.launch {
            val renderer = GlesFilmRenderer(context)
            try {
                _gpuCapabilities.value = runCatching { renderer.ensureInitialized() }.getOrNull()
                // Pre-warm default camera's binary LUT cache off-path so shot 1 renders fast
                prewarmLook(BuiltInCameraCatalog.lookFor(BuiltInCameraCatalog.cameras.first()))
                for (job in jobChannel) {
                    processJobSerially(renderer, job)
                }
            } finally {
                renderer.close()
            }
        }
    }

    fun prewarmLook(look: LookManifest) {
        if (look.lutAssetPath.endsWith(".lut5", ignoreCase = true)) return
        ioScope.launch {
            runCatching {
                CubeLutParser.parseOrLoadCached(lutCacheDir, look.id) {
                    context.assets.open(look.lutAssetPath)
                }
            }
        }
    }

    fun isQueueFull(): Boolean = _pendingCount.value >= MAX_QUEUED_JOBS

    /**
     * Immediately removes deleted photos from the in-memory live film roll and cleans up
     * their cached proxy thumbnails so deleted shots never linger as empty ghost tiles.
     */
    fun removeItemsByUris(uris: Set<Uri>) {
        if (uris.isEmpty()) return
        var toRemove: List<FilmRollItem> = emptyList()
        _filmRoll.update { current ->
            toRemove = current.filter { it.savedUri != null && it.savedUri in uris }
            if (toRemove.isEmpty()) current else current - toRemove.toSet()
        }
        if (toRemove.isEmpty()) return
        ioScope.launch {
            toRemove.forEach { item ->
                item.proxyPath?.let { path -> runCatching { File(path).delete() } }
            }
        }
    }

    /**
     * Reconciles finished live items against MediaStore so photos deleted externally
     * (e.g. from the system Gallery) never remain as stale blank entries.
     */
    fun pruneMissingSavedItems(existingUris: Set<Uri>) {
        val now = System.currentTimeMillis()
        var stale: List<FilmRollItem> = emptyList()
        _filmRoll.update { current ->
            stale = current.filter { item ->
                !item.isDeveloping &&
                    item.savedUri != null &&
                    item.savedUri !in existingUris &&
                    (now - item.timestampMs) > 4_000L
            }
            if (stale.isEmpty()) current else current - stale.toSet()
        }
        if (stale.isEmpty()) return
        ioScope.launch {
            stale.forEach { item ->
                item.proxyPath?.let { path -> runCatching { File(path).delete() } }
            }
        }
    }

    fun enqueue(job: RenderJob): Boolean {
        if (isQueueFull()) return false
        startIfNeeded()
        persistJobManifest(job)

        val profile = BuiltInCameraCatalog.cameraById(job.cameraProfileId)
        val proxyPath = job.primary.proxyThumbnailPath
        val item = FilmRollItem(
            jobId = job.jobId,
            cameraName = profile.displayName,
            captureTierBadge = job.primary.captureTier.displayBadge,
            isDeveloping = true,
            proxyPath = proxyPath,
            savedUri = null,
            timestampMs = job.primary.captureTimestampMs
        )
        // enqueue() runs on the main thread while the GL worker updates the same flows when a job
        // finishes, so every read-modify-write goes through update {} to avoid lost updates.
        _filmRoll.update { (listOf(item) + it).take(60) }
        val pending = _pendingCount.updateAndGet { it + 1 }

        FilmDevelopmentService.startForActiveQueue(context, pending)
        jobChannel.trySend(job)
        return true
    }

    private fun recoverPersistedJobs() {
        val files = queueDir.listFiles { f -> f.extension == "json" }?.sortedBy { it.lastModified() }.orEmpty()
        for (file in files) {
            val job = runCatching { json.decodeFromString<RenderJob>(file.readText()) }.getOrNull()
            if (job == null || !File(job.primary.bufferFilePath).exists()) {
                file.delete()
                continue
            }
            if (readAttemptCount(job.jobId) >= MAX_RENDER_ATTEMPTS) {
                Log.e(TAG, "Dropping render job ${job.jobId}: it crashed the process $MAX_RENDER_ATTEMPTS times")
                discardJobFiles(job)
                continue
            }
            val profile = BuiltInCameraCatalog.cameraById(job.cameraProfileId)
            _filmRoll.update { it + FilmRollItem(
                jobId = job.jobId,
                cameraName = profile.displayName,
                captureTierBadge = job.primary.captureTier.displayBadge,
                isDeveloping = true,
                proxyPath = job.primary.proxyThumbnailPath,
                savedUri = null,
                timestampMs = job.primary.captureTimestampMs
            ) }
            _pendingCount.update { it + 1 }
            jobChannel.trySend(job)
        }
        // Recovered jobs need the foreground service too, or the process may be killed mid-render.
        // Starting it can be refused while the app is still in the background; ensureServiceForPendingJobs()
        // retries once an activity is visible.
        ensureServiceForPendingJobs()
    }

    /** Starts the development service if jobs are waiting. Safe to call repeatedly (e.g. from onStart). */
    fun ensureServiceForPendingJobs() {
        val pending = _pendingCount.value
        if (pending > 0) FilmDevelopmentService.startForActiveQueue(context, pending)
    }

    /**
     * Deletes staged negatives, proxies and DNGs that nothing refers to any more (left behind by a
     * crash, a force-stop or finished jobs from earlier sessions). Keeps everything referenced by a
     * queued job, by the film roll of this session and by [extraKeepPaths] (the two-shot draft), and
     * anything modified in the last few minutes so an in-flight capture is never touched.
     */
    fun cleanOrphanedStagingFiles(stagingDir: File, extraKeepPaths: Set<String>) {
        ioScope.launch {
            runCatching {
                val keep = HashSet<String>(extraKeepPaths)
                queueDir.listFiles { f -> f.extension == "json" }.orEmpty().forEach { file ->
                    val job = runCatching { json.decodeFromString<RenderJob>(file.readText()) }.getOrNull()
                        ?: return@forEach
                    for (neg in listOfNotNull(job.primary, job.secondary)) {
                        keep += neg.bufferFilePath
                        neg.optionalDngPath?.let { keep += it }
                        neg.proxyThumbnailPath?.let { keep += it }
                    }
                }
                _filmRoll.value.forEach { item -> item.proxyPath?.let { keep += it } }
                val cutoff = System.currentTimeMillis() - ORPHAN_MIN_AGE_MS
                val keepCanonical = keep.mapTo(HashSet()) { File(it).absolutePath }
                var removed = 0
                stagingDir.listFiles().orEmpty().forEach { f ->
                    if (f.isFile && f.absolutePath !in keepCanonical && f.lastModified() < cutoff && f.delete()) removed++
                }
                if (removed > 0) Log.i(TAG, "Removed $removed orphaned staging files")
            }.onFailure { Log.w(TAG, "Staging cleanup failed", it) }
        }
    }

    private fun processJobSerially(renderer: GlesFilmRenderer, job: RenderJob) {
        val profile = BuiltInCameraCatalog.cameraById(job.cameraProfileId)
        val look = BuiltInCameraCatalog.lookFor(profile)
        var savedUri: Uri? = null
        var errorMsg: String? = null
        var filmMs = 0L
        var encodeMs = 0L
        // Persist the attempt before touching the GPU: if the driver takes the process down, the
        // next launch sees the counter and gives up on this job instead of crash-looping.
        writeAttemptCount(job.jobId, readAttemptCount(job.jobId) + 1)

        var gainMap: Bitmap? = null
        // The diptych is stitched on the CPU from two renders, so it stays SDR
        val wantGainMap = job.ultraHdr && Build.VERSION.SDK_INT >= 34 && job.kind != RenderJobKind.HALF_FRAME_DIPTYCH

        try {
            val finalBitmap: Bitmap = when (job.kind) {
                RenderJobKind.SINGLE_STILL, RenderJobKind.DOUBLE_EXPOSURE -> {
                    val out = renderer.renderStill(
                        primary = job.primary,
                        profile = profile,
                        look = look,
                        accessories = job.accessories,
                        secondExposure = job.secondary.takeIf { job.kind == RenderJobKind.DOUBLE_EXPOSURE },
                        customLutPath = job.customLutPath,
                        maxOutputLongEdge = job.maxOutputLongEdge,
                        wantGainMap = wantGainMap
                    )
                    filmMs = out.renderDurationMs
                    gainMap = out.gainMap
                    out.bitmap
                }
                RenderJobKind.HALF_FRAME_DIPTYCH -> {
                    val left = renderer.renderStill(
                        primary = job.secondary ?: job.primary,
                        profile = profile,
                        look = look,
                        accessories = job.accessories,
                        customLutPath = job.customLutPath,
                        maxOutputLongEdge = job.maxOutputLongEdge
                    )
                    val right = renderer.renderStill(
                        primary = job.primary,
                        profile = profile,
                        look = look,
                        accessories = job.accessories,
                        customLutPath = job.customLutPath,
                        maxOutputLongEdge = job.maxOutputLongEdge
                    )
                    filmMs = left.renderDurationMs + right.renderDurationMs
                    val stitched = DiptychStitcher.stitchSideBySide(left.bitmap, right.bitmap)
                    left.bitmap.recycle()
                    right.bitmap.recycle()
                    stitched
                }
            }

            // Sanity verify: detect unexpected solid-black GPU render failure rather than saving garbage
            if (isBitmapCompletelyBlack(finalBitmap)) {
                finalBitmap.recycle()
                throw IllegalStateException("GPU renderer produced a solid-black frame; aborted save")
            }

            val tEnc0 = SystemClock.elapsedRealtime()
            gainMap?.let { gm ->
                if (Build.VERSION.SDK_INT >= 34) {
                    runCatching { UltraHdr.attachGainMap(finalBitmap, gm) }
                        .onFailure { Log.w(TAG, "Could not attach gain map; saving SDR JPEG", it) }
                }
            }
            savedUri = saveBitmapToMediaStore(finalBitmap, job, profile.displayName)
            finalBitmap.recycle()
            gainMap?.recycle()
            gainMap = null

            job.primary.optionalDngPath?.let { dngPath ->
                val dngFile = File(dngPath)
                if (dngFile.exists()) {
                    saveDngToMediaStore(dngFile, job.jobId)
                    dngFile.delete()
                }
            }
            encodeMs = SystemClock.elapsedRealtime() - tEnc0
        } catch (t: Throwable) {
            Log.e(TAG, "Render job ${job.jobId} failed", t)
            errorMsg = t.message ?: t::class.java.simpleName
            gainMap?.recycle()
        } finally {
            val finalTrace = job.primary.trace.copy(
                filmRenderDurationMs = filmMs,
                encodeDurationMs = encodeMs,
                errorSummary = errorMsg
            )
            traceStore.record(finalTrace)

            _filmRoll.update { items ->
                items.map { item ->
                    if (item.jobId == job.jobId) {
                        item.copy(isDeveloping = false, savedUri = savedUri, error = errorMsg)
                    } else item
                }
            }

            discardJobFiles(job)

            val remaining = _pendingCount.updateAndGet { (it - 1).coerceAtLeast(0) }
            if (remaining == 0) {
                FilmDevelopmentService.stopIfIdle(context)
            } else {
                FilmDevelopmentService.startForActiveQueue(context, remaining)
            }
        }
    }

    private fun attemptFile(jobId: String) = File(queueDir, "$jobId.attempts")

    private fun readAttemptCount(jobId: String): Int =
        runCatching { attemptFile(jobId).readText().trim().toInt() }.getOrDefault(0)

    private fun writeAttemptCount(jobId: String, count: Int) {
        runCatching { attemptFile(jobId).writeText(count.toString()) }
    }

    /** Deletes a job's manifest, attempt counter and staged buffers, including an unpublished DNG. */
    private fun discardJobFiles(job: RenderJob) {
        File(queueDir, "${job.jobId}.json").delete()
        attemptFile(job.jobId).delete()
        for (neg in listOfNotNull(job.primary, job.secondary)) {
            runCatching { File(neg.bufferFilePath).delete() }
            neg.optionalDngPath?.let { runCatching { File(it).delete() } }
        }
        // The secondary (first exposure / left half) proxy is never shown in the roll, so drop it too.
        job.secondary?.proxyThumbnailPath?.let { runCatching { File(it).delete() } }
    }

    private fun isBitmapCompletelyBlack(bmp: Bitmap): Boolean {
        val w = bmp.width
        val h = bmp.height
        if (w <= 0 || h <= 0) return true
        var nonZero = 0
        val stepX = maxOf(1, w / 12)
        val stepY = maxOf(1, h / 12)
        var y = stepY / 2
        while (y < h) {
            var x = stepX / 2
            while (x < w) {
                val px = bmp.getPixel(x, y)
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                if (r > 2 || g > 2 || b > 2) nonZero++
                x += stepX
            }
            y += stepY
        }
        return nonZero == 0
    }

    private fun saveBitmapToMediaStore(bitmap: Bitmap, job: RenderJob, cameraName: String): Uri {
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(job.primary.captureTimestampMs))
        val cleanCam = cameraName.replace(Regex("[^A-Za-z0-9]"), "")
        val displayName = "OF_${cleanCam}_${ts}_${job.jobId.takeLast(4)}.jpg"

        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/OpenFilm")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }

        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("MediaStore insert returned null")

        try {
            val tmpJpg = File(context.cacheDir, "${job.jobId}_out.jpg")
            tmpJpg.outputStream().buffered().use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 96, out)
            }

            runCatching {
                val exif = ExifInterface(tmpJpg.absolutePath)
                val exifDate = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US)
                    .format(Date(job.primary.captureTimestampMs))
                exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, exifDate)
                exif.setAttribute(ExifInterface.TAG_DATETIME, exifDate)
                exif.setAttribute(ExifInterface.TAG_MAKE, Build.MANUFACTURER)
                exif.setAttribute(ExifInterface.TAG_MODEL, Build.MODEL)
                exif.setAttribute(ExifInterface.TAG_SOFTWARE, "Bromide $appVersionName ($cameraName)")
                exif.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
                exif.setAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, job.primary.iso.toString())
                exif.setAttribute(
                    ExifInterface.TAG_EXPOSURE_TIME,
                    (job.primary.exposureTimeNs / 1_000_000_000.0).toString()
                )
                if (job.primary.aperture > 0f) {
                    exif.setAttribute(ExifInterface.TAG_F_NUMBER, "%.1f".format(Locale.US, job.primary.aperture))
                }
                if (job.primary.focalLengthMm > 0f) {
                    exif.setAttribute(
                        ExifInterface.TAG_FOCAL_LENGTH,
                        "${(job.primary.focalLengthMm * 1000f).toInt()}/1000"
                    )
                }
                if (job.latitude != null && job.longitude != null) {
                    exif.setLatLong(job.latitude, job.longitude)
                }
                // 0x1 = flash fired, 0x10 = compulsory flash suppression (flash did not fire)
                exif.setAttribute(ExifInterface.TAG_FLASH, if (job.primary.flashFired) "1" else "16")
                exif.setAttribute(
                    ExifInterface.TAG_USER_COMMENT,
                    "openfilm:v1 profile=${job.cameraProfileId} tier=${job.primary.captureTier.name} merged=${job.primary.mergedFrameCount}"
                )
                exif.saveAttributes()
            }

            resolver.openOutputStream(uri)?.use { os ->
                tmpJpg.inputStream().use { ins -> ins.copyTo(os) }
            } ?: throw IllegalStateException("Cannot open MediaStore output stream")
            tmpJpg.delete()

            val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
            return uri
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
    }

    private fun saveDngToMediaStore(dngFile: File, jobId: String) {
        runCatching {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "OF_RAW_${jobId}.dng")
                put(MediaStore.Images.Media.MIME_TYPE, "image/x-adobe-dng")
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/OpenFilm/RAW")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return
            resolver.openOutputStream(uri)?.use { os ->
                dngFile.inputStream().use { it.copyTo(os) }
            }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        }.onFailure { Log.w(TAG, "DNG publish failed", it) }
    }

    private fun persistJobManifest(job: RenderJob) {
        val file = File(queueDir, "${job.jobId}.json")
        val tmp = File(queueDir, "${job.jobId}.json.tmp")
        tmp.writeText(json.encodeToString(job))
        if (!tmp.renameTo(file)) {
            file.writeText(json.encodeToString(job))
            tmp.delete()
        }
    }
}
