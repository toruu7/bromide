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

    suspend fun renderPreview(
        source: Bitmap,
        adjustments: DarkroomAdjustments,
        badgeLabel: String = "BROMIDE"
    ): FilmRenderOutput? {
        val myGen = latestPreviewGen.incrementAndGet()
        return withContext(glesDispatcher) {
            if (myGen != latestPreviewGen.get() || source.isRecycled) {
                return@withContext null
            }
            renderer.renderDarkroom(source, adjustments, badgeLabel)
        }
    }

    suspend fun render(
        source: Bitmap,
        adjustments: DarkroomAdjustments,
        badgeLabel: String = "BROMIDE"
    ): FilmRenderOutput = withContext(glesDispatcher) {
        renderer.renderDarkroom(source, adjustments, badgeLabel)
    }

    override fun close() {
        latestPreviewGen.incrementAndGet()
        glesExecutor.execute { runCatching { renderer.close() } }
        glesExecutor.shutdown()
    }
}
