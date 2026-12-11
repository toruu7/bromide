package com.toruu7.openfilm.engine

import android.content.Context
import android.graphics.Bitmap
import com.toruu7.openfilm.filmpack.DarkroomAdjustments
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * Dedicated single-thread EGL worker for real-time Liit-style Darkroom editing & full-res export.
 * Keeps its own EGL context strictly pinned to one OS thread, completely isolated from the camera capture queue,
 * and drops stale preview requests automatically during rapid slider scrubbing.
 */
class DarkroomRenderEngine(
    context: Context
) : AutoCloseable {

    private val renderer = GlesFilmRenderer(context.applicationContext)
    private val glesExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "OpenFilmDarkroomGles").apply { isDaemon = true }
    }
    private val glesDispatcher = glesExecutor.asCoroutineDispatcher()
    private val latestPreviewGen = AtomicLong(0L)

    /**
     * Renders a live preview. [reuseBitmap] (a bitmap the caller is no longer displaying) is filled
     * in place when its size matches, so slider scrubbing does not allocate a new bitmap per frame.
     */
    suspend fun renderPreview(
        source: Bitmap,
        adjustments: DarkroomAdjustments,
        badgeLabel: String = "BROMIDE",
        captureTimestampMs: Long? = null,
        reuseBitmap: Bitmap? = null
    ): FilmRenderOutput? {
        val myGen = latestPreviewGen.incrementAndGet()
        return withContext(glesDispatcher) {
            if (myGen != latestPreviewGen.get() || source.isRecycled) {
                return@withContext null
            }
            renderer.renderDarkroom(source, adjustments, badgeLabel, captureTimestampMs, reuseBitmap)
        }
    }

    suspend fun render(
        source: Bitmap,
        adjustments: DarkroomAdjustments,
        badgeLabel: String = "BROMIDE",
        captureTimestampMs: Long? = null,
        maxOutputLongEdge: Int = GlesFilmRenderer.MAX_OUTPUT_LONG_EDGE
    ): FilmRenderOutput = withContext(glesDispatcher) {
        renderer.renderDarkroom(
            sourceBitmap = source,
            adjustments = adjustments,
            badgeLabel = badgeLabel,
            captureTimestampMs = captureTimestampMs,
            maxOutputLongEdge = maxOutputLongEdge
        )
    }

    override fun close() {
        latestPreviewGen.incrementAndGet()
        glesExecutor.execute { runCatching { renderer.close() } }
        glesExecutor.shutdown()
    }
}
