package com.toruu7.openfilm

import android.app.Application
import com.toruu7.openfilm.camera.Camera2CaptureEngine
import com.toruu7.openfilm.engine.DarkroomRenderEngine
import com.toruu7.openfilm.session.CaptureTraceStore
import com.toruu7.openfilm.session.RenderJobQueue
import com.toruu7.openfilm.session.TwoShotSessionStore

class OpenFilmApp : Application() {
    lateinit var captureEngine: Camera2CaptureEngine
        private set
    lateinit var traceStore: CaptureTraceStore
        private set
    lateinit var twoShotStore: TwoShotSessionStore
        private set
    lateinit var renderQueue: RenderJobQueue
        private set
    lateinit var darkroomEngine: DarkroomRenderEngine
        private set

    override fun onCreate() {
        super.onCreate()
        traceStore = CaptureTraceStore(this)
        twoShotStore = TwoShotSessionStore(this)
        renderQueue = RenderJobQueue(this, traceStore, BuildConfig.VERSION_NAME)
        darkroomEngine = DarkroomRenderEngine(this)
        captureEngine = Camera2CaptureEngine(this, BuildConfig.VERSION_NAME)
        renderQueue.startIfNeeded()
    }
}
