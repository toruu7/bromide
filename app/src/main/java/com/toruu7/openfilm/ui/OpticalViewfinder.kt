package com.toruu7.openfilm.ui

import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.os.SystemClock
import android.view.Surface
import android.view.TextureView
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import com.toruu7.openfilm.engine.LivePreviewLook
import com.toruu7.openfilm.engine.LivePreviewRenderer
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.toruu7.openfilm.filmpack.AccessoryState
import com.toruu7.openfilm.filmpack.AspectRatioSpec
import com.toruu7.openfilm.filmpack.FisheyeMode
import com.toruu7.openfilm.filmpack.ShootingMode
import com.toruu7.openfilm.session.PendingTwoShotDraft
import com.toruu7.openfilm.session.TwoShotMode
import com.toruu7.openfilm.ui.theme.OpenFilmColors
import kotlinx.coroutines.delay
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/**
 * Framing-accurate Dazz Cam-inspired optical viewfinder:
 * - Center-cropped hardware TextureView (zero stretching)
 * - Exact aspect-ratio matte with precision corner optical brackets
 * - Optional Rule-of-Thirds grid (#) and live accelerometer Horizon Level (+)
 * - Compact Optical Window vs Full Viewfinder framing mode
 * - Double Exposure Shot-1 ghost overlay, Half-Frame 1/2 badge, self-timer countdown, and spring tap-to-focus
 */
@Composable
fun OpticalViewfinder(
    aspectRatio: AspectRatioSpec,
    shootingMode: ShootingMode,
    accessories: AccessoryState,
    isCameraReady: Boolean,
    previewBufferWidth: Int,
    previewBufferHeight: Int,
    lensSwitchSeq: Int,
    targetFocalMm: Int,
    digitalCropFactor: Float,
    showGrid: Boolean,
    showLevel: Boolean,
    horizonRollDeg: Float,
    opticalWindowMode: Boolean,
    timerCountdown: Int,
    pendingDraft: PendingTwoShotDraft?,
    shutterFlashPulse: Boolean,
    liveLook: LivePreviewLook? = null,
    onSurfaceReady: (SurfaceTexture, Surface) -> Unit,
    onSurfaceDestroyed: () -> Unit,
    onTapFocus: (Float, Float) -> Unit,
    onPinchZoom: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    var focusPoint by remember { mutableStateOf<Offset?>(null) }
    var focusTriggerId by remember { mutableIntStateOf(0) }
    // GL pass between camera and TextureView that draws the film look (or a plain copy when null)
    val liveRendererHolder = remember { java.util.concurrent.atomic.AtomicReference<LivePreviewRenderer?>(null) }
    val latestLiveLook by rememberUpdatedState(liveLook)
    SideEffect { liveRendererHolder.get()?.setLook(liveLook) }
    DisposableEffect(Unit) {
        onDispose { liveRendererHolder.getAndSet(null)?.release() }
    }

    // Smooth optical frozen-frame crossfade state for physical lens switches (0.6x / 1x / 3x / Front)
    var textureViewRef by remember { mutableStateOf<TextureView?>(null) }
    var frozenFrame by remember { mutableStateOf<ImageBitmap?>(null) }
    var showingFrozen by remember { mutableStateOf(false) }
    var glideTargetScale by remember { mutableStateOf(1f) }
    var lastFocalMm by remember { mutableIntStateOf(targetFocalMm) }
    var switchStartedAtMs by remember { mutableLongStateOf(0L) }
    var framesAtSwitchStart by remember { mutableLongStateOf(0L) }
    var sawCameraNotReady by remember { mutableStateOf(false) }
    val liveFrameCount = remember { AtomicLong(0L) }

    val latestCameraReady by rememberUpdatedState(isCameraReady)
    val latestShowingFrozen by rememberUpdatedState(showingFrozen)
    val latestSawNotReady by rememberUpdatedState(sawCameraNotReady)
    val latestSwitchStartMs by rememberUpdatedState(switchStartedAtMs)
    val latestFramesAtSwitchStart by rememberUpdatedState(framesAtSwitchStart)

    LaunchedEffect(isCameraReady) {
        if (!isCameraReady && showingFrozen) {
            sawCameraNotReady = true
        } else if (isCameraReady && showingFrozen) {
            // Fallback dismissal in case the new lens frame arrived right before isCameraReady flipped
            delay(160L)
            if (showingFrozen) {
                showingFrozen = false
            }
        }
    }

    LaunchedEffect(lensSwitchSeq) {
        if (lensSwitchSeq <= 0) return@LaunchedEffect
        glideTargetScale = when {
            targetFocalMm > lastFocalMm -> 1.055f
            targetFocalMm < lastFocalMm -> 0.955f
            else -> 1.0f
        }
        lastFocalMm = targetFocalMm
        // Only snapshot TextureView when NOT already showing a frozen crossfade (prevents capturing blank/stale buffer on rapid taps!)
        if (!showingFrozen && isCameraReady) {
            val snap = runCatching { textureViewRef?.getBitmap(360, 480) }.getOrNull()
            if (snap != null) {
                frozenFrame = snap.asImageBitmap()
            }
        }
        if (frozenFrame != null) {
            switchStartedAtMs = SystemClock.elapsedRealtime()
            framesAtSwitchStart = liveFrameCount.get()
            sawCameraNotReady = !isCameraReady
            showingFrozen = true
            // Hard safety ceiling so blurred crossfade can never stick on rapid chained switches
            delay(1100L)
            if (showingFrozen) {
                showingFrozen = false
            }
        }
    }

    val frozenAlpha by animateFloatAsState(
        targetValue = if (showingFrozen) 1f else 0f,
        animationSpec = if (showingFrozen) snap() else tween(durationMillis = 150, easing = FastOutSlowInEasing),
        label = "lensFrozenAlpha"
    )
    val frozenScale by animateFloatAsState(
        targetValue = if (showingFrozen) glideTargetScale else 1f,
        animationSpec = tween(durationMillis = 170, easing = FastOutSlowInEasing),
        label = "lensFrozenScale"
    )
    LaunchedEffect(showingFrozen, frozenAlpha) {
        if (!showingFrozen && frozenAlpha <= 0.01f && frozenFrame != null) {
            frozenFrame = null
        }
    }

    val targetAspectRaw = when (aspectRatio) {
        AspectRatioSpec.RATIO_3_2 -> 2f / 3f
        AspectRatioSpec.RATIO_4_3 -> 3f / 4f
        AspectRatioSpec.RATIO_1_1 -> 1f
        AspectRatioSpec.RATIO_6_7 -> 6f / 7f
    }
    val animatedPortraitAspect by animateFloatAsState(
        targetValue = targetAspectRaw,
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "aspectMatteAnim"
    )
    // Only dim on cold camera startup before any frame exists; physical lens switches use blurred frozenFrame crossfade!
    val coldStartupScrimAlpha by animateFloatAsState(
        targetValue = if (isCameraReady || frozenFrame != null) 0f else 0.72f,
        animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
        label = "coldStartScrim"
    )

    val focusScale by animateFloatAsState(
        targetValue = if (focusPoint != null) 1.0f else 1.35f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium),
        label = "focusReticleScale"
    )
    val flashAlpha by animateFloatAsState(
        targetValue = if (shutterFlashPulse) 0.72f else 0f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessHigh),
        label = "shutterPulse"
    )
    val windowInsetScale by animateFloatAsState(
        targetValue = if (opticalWindowMode) 0.78f else 1.0f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "opticalWindowScale"
    )
    val animatedCropFactor by animateFloatAsState(
        targetValue = digitalCropFactor.coerceIn(1.0f, 5.0f),
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 520f),
        label = "digitalCropFrameAnim"
    )
    val latestOnPinchZoom by rememberUpdatedState(onPinchZoom)
    val latestBufW by rememberUpdatedState(previewBufferWidth.coerceAtLeast(16))
    val latestBufH by rememberUpdatedState(previewBufferHeight.coerceAtLeast(16))
    val isDigitallyCropped = animatedCropFactor > 1.02f

    LaunchedEffect(focusTriggerId) {
        if (focusPoint != null) {
            delay(1000)
            focusPoint = null
        }
    }

    val ghostBitmap = remember(pendingDraft?.firstShot?.proxyThumbnailPath) {
        val path = pendingDraft?.firstShot?.proxyThumbnailPath
        if (path != null && File(path).exists()) {
            runCatching { BitmapFactory.decodeFile(path)?.asImageBitmap() }.getOrNull()
        } else null
    }

    BoxWithConstraints(
        modifier = modifier
            .clipToBounds()
            .background(OpenFilmColors.PureBlack)
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    focusPoint = offset
                    focusTriggerId++
                    // The TextureView center-crops the preview buffer (see applyCenterCropTransform), so
                    // convert the tap from view space into normalized coordinates of the full preview frame.
                    val viewW = size.width.coerceAtLeast(1).toFloat()
                    val viewH = size.height.coerceAtLeast(1).toFloat()
                    val bufferAspectPortrait = minOf(latestBufW, latestBufH).toFloat() / maxOf(latestBufW, latestBufH).toFloat()
                    val viewAspect = viewW / viewH
                    val cropScaleX = if (viewAspect > bufferAspectPortrait) 1f else bufferAspectPortrait / viewAspect
                    val cropScaleY = if (viewAspect > bufferAspectPortrait) viewAspect / bufferAspectPortrait else 1f
                    val nx = (0.5f + (offset.x / viewW - 0.5f) / cropScaleX).coerceIn(0f, 1f)
                    val ny = (0.5f + (offset.y / viewH - 0.5f) / cropScaleY).coerceIn(0f, 1f)
                    onTapFocus(nx, ny)
                }
            }
            .pointerInput(Unit) {
                // Dedicated two-finger pinch-to-zoom recognizer (leaves 1-finger tap-to-focus instantaneous!)
                awaitPointerEventScope {
                    var accumZoom = 1f
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressedCount = event.changes.count { it.pressed }
                        if (pressedCount >= 2) {
                            val zoomChange = event.calculateZoom()
                            if (zoomChange.isFinite() && zoomChange > 0f) {
                                accumZoom *= zoomChange
                                if (accumZoom > 1.045f || accumZoom < 0.955f) {
                                    latestOnPinchZoom(accumZoom)
                                    accumZoom = 1f
                                }
                            }
                            event.changes.forEach { it.consume() }
                        } else {
                            accumZoom = 1f
                        }
                    }
                }
            }
    ) {
        fun applyCenterCropTransform(tv: TextureView, viewW: Int, viewH: Int, bufW: Int, bufH: Int) {
            if (viewW <= 0 || viewH <= 0 || bufW <= 0 || bufH <= 0) return
            // Camera2 landscape sensor buffers (e.g. 1440x1080) rotate 90 deg in portrait -> portrait aspect is short/long (0.75)
            val bufferAspectPortrait = minOf(bufW, bufH).toFloat() / maxOf(bufW, bufH).toFloat()
            val viewAspect = viewW.toFloat() / viewH.toFloat()
            var scaleX = 1f
            var scaleY = 1f
            if (viewAspect > bufferAspectPortrait) {
                scaleY = viewAspect / bufferAspectPortrait
            } else {
                scaleX = bufferAspectPortrait / viewAspect
            }
            val matrix = Matrix().apply {
                setScale(scaleX, scaleY, viewW * 0.5f, viewH * 0.5f)
            }
            tv.setTransform(matrix)
        }

        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                TextureView(ctx).apply {
                    textureViewRef = this
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        private var activeSurface: Surface? = null
                        override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                            st.setDefaultBufferSize(latestBufW, latestBufH)
                            applyCenterCropTransform(this@apply, w, h, latestBufW, latestBufH)
                            post { applyCenterCropTransform(this@apply, width, height, latestBufW, latestBufH) }

                            // Camera -> GL look pass -> this TextureView. If GL cannot start, the camera
                            // draws into the TextureView directly, exactly as before.
                            val renderer = LivePreviewRenderer()
                            renderer.setLook(latestLiveLook)
                            liveRendererHolder.getAndSet(renderer)?.release()
                            renderer.start(
                                output = st,
                                onInputReady = { inputTexture, inputSurface ->
                                    post {
                                        if (liveRendererHolder.get() === renderer) onSurfaceReady(inputTexture, inputSurface)
                                    }
                                },
                                onError = {
                                    post {
                                        if (liveRendererHolder.compareAndSet(renderer, null)) {
                                            renderer.release()
                                            connectDirect(st)
                                        }
                                    }
                                }
                            )
                        }

                        private fun connectDirect(st: SurfaceTexture) {
                            val surf = Surface(st)
                            // Prevent 30/60fps camera preview stream from down-voting the 120Hz UI display
                            runCatching {
                                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                                    surf.setFrameRate(0f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT, Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS)
                                } else {
                                    surf.setFrameRate(0f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
                                }
                            }
                            activeSurface = surf
                            onSurfaceReady(st, surf)
                        }

                        override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                            // TextureView.onSizeChanged resets SurfaceTexture buffer size to (w, h); immediately restore
                            // sensor-matched preview buffer dims so Camera2 never snaps to a square 1088x1088 stream!
                            st.setDefaultBufferSize(latestBufW, latestBufH)
                            applyCenterCropTransform(this@apply, w, h, latestBufW, latestBufH)
                            post { applyCenterCropTransform(this@apply, width, height, latestBufW, latestBufH) }
                        }

                        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                            onSurfaceDestroyed()
                            activeSurface?.release()
                            activeSurface = null
                            liveRendererHolder.getAndSet(null)?.release()
                            return true
                        }

                        override fun onSurfaceTextureUpdated(st: SurfaceTexture) {
                            val frameNum = liveFrameCount.incrementAndGet()
                            if (latestShowingFrozen && latestCameraReady && frameNum > latestFramesAtSwitchStart) {
                                val elapsed = SystemClock.elapsedRealtime() - latestSwitchStartMs
                                // Ignore trailing frames from the previous lens before the new session starts streaming
                                if (latestSawNotReady || elapsed >= 120L) {
                                    showingFrozen = false
                                }
                            }
                        }
                    }
                }
            },
            update = { tv ->
                if (tv.width > 0 && tv.height > 0) {
                    tv.surfaceTexture?.setDefaultBufferSize(latestBufW, latestBufH)
                    applyCenterCropTransform(tv, tv.width, tv.height, latestBufW, latestBufH)
                }
            }
        )

        // Butter-smooth blurred optical frozen-frame crossfade during physical lens switching
        val snapImg = frozenFrame
        if (snapImg != null && frozenAlpha > 0.01f) {
            Image(
                bitmap = snapImg,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        alpha = frozenAlpha
                        scaleX = frozenScale
                        scaleY = frozenScale
                    }
                    .blur(10.dp)
            )
        }

        // Double Exposure Shot-1 live onion-skin alignment preview
        if (pendingDraft?.mode == TwoShotMode.DOUBLE_EXPOSURE && ghostBitmap != null) {
            Image(
                bitmap = ghostBitmap,
                contentDescription = "First exposure alignment overlay",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .alpha(0.42f)
            )
        }

        // Compute exact bright-line crop geometry once so Canvas and floating "${targetFocalMm}mm" label lock together 1:1
        val density = LocalDensity.current
        val viewWPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
        val viewHPx = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
        val availW = viewWPx * windowInsetScale
        val availH = viewHPx * windowInsetScale
        val availAspect = availW / availH.coerceAtLeast(1f)
        val baseFrameW: Float
        val baseFrameH: Float
        if (availAspect > animatedPortraitAspect) {
            baseFrameH = availH
            baseFrameW = availH * animatedPortraitAspect
        } else {
            baseFrameW = availW
            baseFrameH = availW / animatedPortraitAspect
        }
        val cropFrameW = (baseFrameW / animatedCropFactor).coerceAtLeast(48f)
        val cropFrameH = (baseFrameH / animatedCropFactor).coerceAtLeast(48f)
        val cropLeft = (viewWPx - cropFrameW) * 0.5f
        val cropTop = (viewHPx - cropFrameH) * 0.5f
        val showRangefinderFrame = opticalWindowMode || isDigitallyCropped

        // Precision Matte Framing, Leica Bright-Line Digital Crop Frame, Grid (#), Live Horizon Level (+), Fisheye/Prism Guides
        Canvas(modifier = Modifier.fillMaxSize()) {
            val viewW = size.width
            val viewH = size.height
            val left = cropLeft
            val top = cropTop
            val frameW = cropFrameW
            val frameH = cropFrameH
            val matteColor = if (opticalWindowMode) Color(0xF5000000) else Color(0xCC000000)

            // Leica / Dazz bright-line rounded white crop frame whenever digitally zoomed (e.g. 35mm, 50mm, 85mm, 105mm) or Optical Window is on!
            if (showRangefinderFrame) {
                val veil = Color(0x73000000)
                if (top > 0.5f) {
                    drawRect(veil, Offset.Zero, Size(viewW, top))
                    drawRect(veil, Offset(0f, top + frameH), Size(viewW, viewH - (top + frameH)))
                }
                if (left > 0.5f) {
                    drawRect(veil, Offset(0f, top), Size(left, frameH))
                    drawRect(veil, Offset(left + frameW, top), Size(viewW - (left + frameW), frameH))
                }
                // Crisp Leica / Dazz bright-line rounded white frameline (exact Ref 1 `35mm` & Ref 2 `85mm`!)
                drawRoundRect(
                    color = Color.White.copy(alpha = 0.94f),
                    topLeft = Offset(left, top),
                    size = Size(frameW.coerceAtLeast(1f), frameH.coerceAtLeast(1f)),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(10.dp.toPx()),
                    style = Stroke(width = 1.6.dp.toPx())
                )
            } else {
                // Full viewfinder mode at 1.0x optical sensor: subtle matte only if aspect ratio leaves bars
                if (top > 2f) {
                    drawRect(matteColor, Offset.Zero, Size(viewW, top))
                    drawRect(matteColor, Offset(0f, top + frameH), Size(viewW, viewH - (top + frameH)))
                    drawLine(Color.White.copy(alpha = 0.14f), Offset(left, top), Offset(left + frameW, top), 1f)
                    drawLine(Color.White.copy(alpha = 0.14f), Offset(left, top + frameH), Offset(left + frameW, top + frameH), 1f)
                }
                if (left > 2f) {
                    drawRect(matteColor, Offset(0f, top), Size(left, frameH))
                    drawRect(matteColor, Offset(left + frameW, top), Size(viewW - (left + frameW), frameH))
                    drawLine(Color.White.copy(alpha = 0.14f), Offset(left, top), Offset(left, top + frameH), 1f)
                    drawLine(Color.White.copy(alpha = 0.14f), Offset(left + frameW, top), Offset(left + frameW, top + frameH), 1f)
                }
            }

            // Toggleable Rule-of-Thirds Grid (#)
            if (showGrid) {
                val gridColor = Color.White.copy(alpha = 0.15f)
                for (i in 1..2) {
                    val gx = left + frameW * (i / 3f)
                    val gy = top + frameH * (i / 3f)
                    drawLine(gridColor, Offset(gx, top), Offset(gx, top + frameH), strokeWidth = 1f)
                    drawLine(gridColor, Offset(left, gy), Offset(left + frameW, gy), strokeWidth = 1f)
                }
            }

            // Live Accelerometer Horizon Level Crosshair (+): Dazz Cam signature tool
            if (showLevel) {
                val cx = left + frameW * 0.5f
                val cy = top + frameH * 0.5f
                val isLevel = abs(horizonRollDeg) < 1.6f
                val fixedColor = Color.White.copy(alpha = 0.45f)
                val barColor = if (isLevel) OpenFilmColors.MeterAmber else Color.White.copy(alpha = 0.85f)
                // Fixed outer horizon reference notches
                drawLine(fixedColor, Offset(cx - 56f, cy), Offset(cx - 34f, cy), 1.5f, StrokeCap.Round)
                drawLine(fixedColor, Offset(cx + 34f, cy), Offset(cx + 56f, cy), 1.5f, StrokeCap.Round)
                // Rotating live spirit-level crosshair
                rotate(degrees = -horizonRollDeg.coerceIn(-45f, 45f), pivot = Offset(cx, cy)) {
                    drawLine(barColor, Offset(cx - 26f, cy), Offset(cx + 26f, cy), 2.2f, StrokeCap.Round)
                    drawLine(barColor, Offset(cx, cy - 10f), Offset(cx, cy + 10f), 1.8f, StrokeCap.Round)
                }
            }

            // Fisheye F circular mask ring
            if (accessories.fisheye == FisheyeMode.FULL_CIRCLE) {
                val radius = minOf(frameW, frameH) * 0.48f
                drawCircle(
                    color = OpenFilmColors.MeterAmber.copy(alpha = 0.72f),
                    radius = radius,
                    center = Offset(left + frameW * 0.5f, top + frameH * 0.5f),
                    style = Stroke(width = 1.6.dp.toPx())
                )
            }

            // Prism optical refraction split ticks
            if (accessories.prismEnabled) {
                val cx = left + frameW * 0.5f
                drawLine(Color(0x665AC8FA), Offset(cx - 10f, top + 20f), Offset(cx - 10f, top + frameH - 20f), 1.2f)
                drawLine(Color(0x66FF453A), Offset(cx + 10f, top + 20f), Offset(cx + 10f, top + frameH - 20f), 1.2f)
            }

            // Animated spring tap-to-focus bracket reticle
            focusPoint?.let { pt ->
                val r = 28.dp.toPx() * focusScale
                val c = OpenFilmColors.MeterAmber
                drawRect(
                    color = c,
                    topLeft = Offset(pt.x - r, pt.y - r),
                    size = Size(r * 2f, r * 2f),
                    style = Stroke(width = 1.5.dp.toPx())
                )
                drawCircle(color = c, radius = 2.dp.toPx(), center = pt)
            }
        }

        // Rangefinder focal-length label ("35mm", "50mm", "85mm", "105mm") anchored directly above the bright-line crop box!
        if (showRangefinderFrame) {
            val labelOffsetY = (cropTop - with(density) { 24.dp.toPx() })
                .coerceAtLeast(with(density) { 46.dp.toPx() })
                .toInt()
            Text(
                text = "${targetFocalMm}mm",
                style = MaterialTheme.typography.labelLarge,
                color = Color.White.copy(alpha = 0.95f),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .offset { IntOffset(0, labelOffsetY) }
            )
        }

        // Half-Frame Diptych quiet step indicator
        if (shootingMode == ShootingMode.HALF_FRAME_DIPTYCH) {
            val stepLabel = if (pendingDraft?.mode == TwoShotMode.HALF_FRAME_DIPTYCH) {
                "HALF 2/2"
            } else {
                "HALF 1/2"
            }
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 12.dp, end = 12.dp)
                    .background(Color(0xB3000000), RoundedCornerShape(4.dp))
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            ) {
                Text(
                    text = stepLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = OpenFilmColors.MeterAmber
                )
            }
        }

        // Live Self-Timer Countdown Overlay (3, 2, 1)
        if (timerCountdown > 0) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = timerCountdown.toString(),
                    color = OpenFilmColors.Ivory.copy(alpha = 0.92f),
                    fontSize = 72.sp,
                    fontWeight = FontWeight.Light
                )
            }
        }

        // Cold startup veil only before the very first camera frame appears
        if (coldStartupScrimAlpha > 0.02f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = coldStartupScrimAlpha))
            )
        }

        // Mechanical focal-plane shutter blackout pulse
        if (flashAlpha > 0.01f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = flashAlpha))
            )
        }
    }
}
