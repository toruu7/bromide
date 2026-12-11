package com.toruu7.openfilm.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.toruu7.openfilm.engine.DarkroomRenderEngine
import com.toruu7.openfilm.filmpack.BorderStyle
import com.toruu7.openfilm.filmpack.BuiltInCameraCatalog
import com.toruu7.openfilm.filmpack.DarkroomAdjustments
import com.toruu7.openfilm.filmpack.MistMode
import com.toruu7.openfilm.ui.components.ApplePrecisionSlider
import com.toruu7.openfilm.ui.components.CheckmarkIcon
import com.toruu7.openfilm.ui.components.CloseXIcon
import com.toruu7.openfilm.ui.components.CompareSplitIcon
import com.toruu7.openfilm.ui.components.DustTextureIcon
import com.toruu7.openfilm.ui.components.FrameBorderIcon
import com.toruu7.openfilm.ui.components.GrainGridIcon
import com.toruu7.openfilm.ui.components.HistoryArrowIcon
import com.toruu7.openfilm.ui.components.HalationRingIcon
import com.toruu7.openfilm.ui.components.LayersStackIcon
import com.toruu7.openfilm.ui.components.LensAttachmentIcon
import com.toruu7.openfilm.ui.components.LightLeakIcon
import com.toruu7.openfilm.ui.components.LutCubeIcon
import com.toruu7.openfilm.ui.components.MistGlowIcon
import com.toruu7.openfilm.ui.components.SunExposureIcon
import com.toruu7.openfilm.ui.components.ThermometerIcon
import com.toruu7.openfilm.ui.components.ToneCircleIcon
import com.toruu7.openfilm.ui.components.VibranceArcIcon
import com.toruu7.openfilm.ui.components.VignetteIcon
import com.toruu7.openfilm.ui.theme.OpenFilmColors
import com.toruu7.openfilm.ui.theme.OpenFilmMotion
import com.toruu7.openfilm.ui.theme.OpenFilmShapes
import com.toruu7.openfilm.ui.theme.appleClickable
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class LiitTool(val label: String) {
    FILTERS("Filters"),
    GLOW("Glow"),
    HALATION("Halation"),
    LIGHTNESS("Lightness"),
    CONTRAST("Contrast"),
    TONE("Tone"),
    FADE("Fade"),
    COLOR("Color"),
    VIBRANCE("Vibrance"),
    GRAIN("Grain"),
    DUST("Dust"),
    LEAK("Leak"),
    VIGNETTE("Vignette"),
    FRAME("Frame"),
    CUBE(".cube")
}

private enum class GlowSubParam(val label: String) {
    STRENGTH("Strength"),
    RADIUS("Spread")
}

private enum class HalationSubParam(val label: String) {
    STRENGTH("Halation"),
    TINT("Tint")
}

private enum class ToneSubParam(val label: String) {
    HIGHLIGHTS("Highlights"),
    SHADOWS("Shadows")
}

private enum class ColorSubParam(val label: String) {
    WARMTH("Warmth"),
    TINT("Tint")
}

/** In-memory edit clipboard shared by the Darkroom and the Film Roll batch action. */
object DarkroomClipboard {
    var adjustments by mutableStateOf<DarkroomAdjustments?>(null)
        private set
    var tag by mutableStateOf("Edit")
        private set

    fun copy(adj: DarkroomAdjustments, filterTag: String) {
        adjustments = adj
        tag = filterTag
    }
}

internal fun darkroomTagFor(adj: DarkroomAdjustments): String =
    adj.customLutName
        ?: BuiltInCameraCatalog.cameras.firstOrNull { it.lookManifestId == adj.filterId }?.shortBadge
        ?: if (adj.mistMode != MistMode.NONE) adj.mistMode.shortBadge else "Edit"

private const val HISTORY_DEBOUNCE_MS = 450L
private const val HISTORY_LIMIT = 60

/**
 * Full-screen Liit-inspired GPU Darkroom Studio (exact Reference Image 4 layout!):
 * - Massive edge-to-edge live GLES 3.2 photo canvas (~74% of viewport)
 * - Floating bottom-left original-photo compare thumbnail & bottom-right stacked edit-layers badge
 * - Pure black bottom deck with horizontal 60x60dp rounded-square dark tool tiles
 * - Clean drill-down tool sliders with bottom bar `✕  Tool / Darkroom  ✓`
 */
@Composable
fun DarkroomEditorOverlay(
    sourceUri: Uri,
    darkroomEngine: DarkroomRenderEngine,
    onImportCustomLut: suspend (Uri) -> Pair<String, String>?,
    onSaveBitmap: suspend (Bitmap, String) -> Uri?,
    onSavedAndClose: () -> Unit,
    onClose: () -> Unit,
    loadCaptureTimestamp: suspend (Uri) -> Long? = { null },
    loadExportSource: suspend (Uri) -> Bitmap? = { null },
    exportLongEdge: Int = com.toruu7.openfilm.engine.GlesFilmRenderer.MAX_OUTPUT_LONG_EDGE
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    var sourcePreview by remember(sourceUri) { mutableStateOf<Bitmap?>(null) }
    var renderedPreview by remember(sourceUri) { mutableStateOf<Bitmap?>(null) }
    var adjustments by remember(sourceUri) { mutableStateOf(DarkroomAdjustments.NEUTRAL) }
    var toolSnapshot by remember { mutableStateOf<DarkroomAdjustments?>(null) }

    var activeTool by remember { mutableStateOf<LiitTool?>(null) }
    var glowSub by remember { mutableStateOf(GlowSubParam.STRENGTH) }
    var halationSub by remember { mutableStateOf(HalationSubParam.STRENGTH) }
    var toneSub by remember { mutableStateOf(ToneSubParam.HIGHLIGHTS) }
    var colorSub by remember { mutableStateOf(ColorSubParam.WARMTH) }

    var holdingOriginal by remember { mutableStateOf(false) }
    var showLayersDrawer by remember { mutableStateOf(false) }
    var isSaving by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var captureTimestampMs by remember(sourceUri) { mutableStateOf<Long?>(null) }

    // Undo / redo: settled states are committed after a short pause so one slider drag is one step
    val undoStack = remember(sourceUri) { mutableStateListOf<DarkroomAdjustments>() }
    val redoStack = remember(sourceUri) { mutableStateListOf<DarkroomAdjustments>() }
    var committed by remember(sourceUri) { mutableStateOf(DarkroomAdjustments.NEUTRAL) }

    fun flushPending() {
        if (adjustments != committed) {
            undoStack.add(committed)
            if (undoStack.size > HISTORY_LIMIT) undoStack.removeAt(0)
            redoStack.clear()
            committed = adjustments
        }
    }

    fun undo() {
        flushPending()
        val prev = undoStack.removeLastOrNull() ?: return
        redoStack.add(committed)
        committed = prev
        adjustments = prev
    }

    fun redo() {
        flushPending()
        val next = redoStack.removeLastOrNull() ?: return
        undoStack.add(committed)
        committed = next
        adjustments = next
    }

    LaunchedEffect(sourceUri) {
        snapshotFlow { adjustments }.collectLatest { adj ->
            if (adj == committed) return@collectLatest
            kotlinx.coroutines.delay(HISTORY_DEBOUNCE_MS)
            flushPending()
        }
    }

    val lutPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { pickedUri ->
        if (pickedUri != null) {
            scope.launch {
                val imported = onImportCustomLut(pickedUri)
                if (imported != null) {
                    adjustments = adjustments.copy(
                        filterId = null,
                        customLutPath = imported.first,
                        customLutName = imported.second,
                        filterIntensity = 0.90f
                    )
                    statusMessage = "Loaded ${imported.second}.cube"
                } else {
                    statusMessage = "Could not parse .cube LUT file"
                }
            }
        }
    }

    BackHandler(enabled = !isSaving) {
        when {
            showLayersDrawer -> showLayersDrawer = false
            activeTool != null -> {
                toolSnapshot?.let { adjustments = it }
                toolSnapshot = null
                activeTool = null
            }
            else -> onClose()
        }
    }

    // Load crisp 960px EXIF-upright preview source bitmap once (~15-20ms GPU scrubs on Adreno!)
    LaunchedEffect(sourceUri) {
        sourcePreview = loadDownsampledBitmap(context, sourceUri, maxDim = 960)
    }
    LaunchedEffect(sourceUri) {
        captureTimestampMs = runCatching { loadCaptureTimestamp(sourceUri) }.getOrNull()
    }

    // Rendered previews, newest last. The newest is on screen and the one before may still be in
    // the RenderThread's display list, so only a bitmap at least two frames old is overwritten.
    val previewPool = remember(sourceUri) { ArrayDeque<Bitmap>() }

    // Release preview references cleanly when exiting Darkroom
    DisposableEffect(sourceUri) {
        onDispose {
            renderedPreview = null
            sourcePreview = null
            previewPool.clear()
        }
    }

    // Conflated real-time GLES 3.2 preview loop (skips superseded scrub frames automatically)
    LaunchedEffect(sourcePreview, captureTimestampMs) {
        val src = sourcePreview ?: return@LaunchedEffect
        snapshotFlow { adjustments }.collectLatest { adj ->
            if (!adj.isModified()) {
                renderedPreview = src
            } else {
                val reuse = if (previewPool.size >= 3) previewPool.removeFirst() else null
                val out = runCatching {
                    darkroomEngine.renderPreview(
                        src, adj,
                        badgeLabel = "BROMIDE",
                        captureTimestampMs = captureTimestampMs,
                        reuseBitmap = reuse
                    )
                }.getOrNull()
                if (out != null) {
                    previewPool.remove(out.bitmap)
                    previewPool.addLast(out.bitmap)
                    renderedPreview = out.bitmap
                } else if (reuse != null) {
                    previewPool.addFirst(reuse)
                }
            }
        }
    }

    LaunchedEffect(statusMessage) {
        if (statusMessage != null) {
            kotlinx.coroutines.delay(2000L)
            statusMessage = null
        }
    }

    val layerCount = remember(adjustments) { adjustments.activeLayerCount() }
    val displayBmp = if (holdingOriginal) sourcePreview else (renderedPreview ?: sourcePreview)

    fun saveAndExit() {
        if (isSaving || sourcePreview == null) return
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        isSaving = true
        val adj = adjustments
        scope.launch {
            var saved: Uri? = null
            try {
                val exportSrc = runCatching { loadExportSource(sourceUri) }.getOrNull()
                val fullSrc = exportSrc ?: sourcePreview ?: return@launch
                try {
                    val out = runCatching {
                        darkroomEngine.render(
                            fullSrc, adj,
                            badgeLabel = "BROMIDE",
                            captureTimestampMs = captureTimestampMs,
                            maxOutputLongEdge = exportLongEdge
                        )
                    }.getOrNull()
                    if (out == null) {
                        statusMessage = "GPU render failed"
                        return@launch
                    }
                    try {
                        saved = runCatching { onSaveBitmap(out.bitmap, darkroomTagFor(adj)) }.getOrNull()
                    } finally {
                        out.bitmap.recycle()
                    }
                } finally {
                    if (exportSrc != null) exportSrc.recycle()
                }
                if (saved == null) statusMessage = "Failed to save edited photo"
            } finally {
                isSaving = false
            }
            if (saved != null) onSavedAndClose()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(OpenFilmColors.PureBlack)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // --- MASSIVE EDGE-TO-EDGE LIVE GPU PHOTO CANVAS (Ref 4!) ---
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(OpenFilmColors.PureBlack)
                .pointerInput(Unit) {
                    while (true) {
                        awaitPointerEventScope {
                            awaitFirstDown(requireUnconsumed = false)
                            holdingOriginal = true
                            waitForUpOrCancellation()
                            holdingOriginal = false
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            if (displayBmp != null) {
                Image(
                    bitmap = displayBmp.asImageBitmap(),
                    contentDescription = "Darkroom live preview",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                CircularProgressIndicator(color = OpenFilmColors.MeterAmber, strokeWidth = 2.dp)
            }

            // Frosted "ORIGINAL" pill while pressing photo or compare thumb
            androidx.compose.animation.AnimatedVisibility(
                visible = holdingOriginal,
                enter = fadeIn(tween(110, easing = OpenFilmMotion.EaseOutStrong)),
                exit = fadeOut(tween(130, easing = OpenFilmMotion.EaseOutStrong)),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 16.dp)
            ) {
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(OpenFilmColors.GlassBackdrop)
                        .padding(horizontal = 14.dp, vertical = 5.dp)
                ) {
                    Text("ORIGINAL", style = MaterialTheme.typography.labelSmall, color = OpenFilmColors.Ivory)
                }
            }

            // Transient status toast
            androidx.compose.animation.AnimatedVisibility(
                visible = statusMessage != null && !holdingOriginal,
                enter = fadeIn(tween(140)),
                exit = fadeOut(tween(140)),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 16.dp)
            ) {
                statusMessage?.let { msg ->
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(OpenFilmColors.GlassBackdrop)
                            .padding(horizontal = 14.dp, vertical = 6.dp)
                    ) {
                        Text(msg, style = MaterialTheme.typography.labelMedium, color = OpenFilmColors.Ivory)
                    }
                }
            }

            // Floating Bottom-Left: Small Rounded Original Thumbnail (Hold to Compare: pure borderless crop!)
            sourcePreview?.let { orig ->
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 16.dp, bottom = 14.dp)
                        .size(40.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .pointerInput(Unit) {
                            while (true) {
                                awaitPointerEventScope {
                                    awaitFirstDown(requireUnconsumed = false)
                                    holdingOriginal = true
                                    waitForUpOrCancellation()
                                    holdingOriginal = false
                                }
                            }
                        }
                ) {
                    Image(
                        bitmap = orig.asImageBitmap(),
                        contentDescription = "Hold to compare original",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }

            // Floating Bottom-Right: Liit Edit Layers Stack + Count Badge
            Row(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 16.dp, bottom = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                androidx.compose.animation.AnimatedVisibility(
                    visible = showLayersDrawer,
                    enter = fadeIn(tween(130)),
                    exit = fadeOut(tween(110))
                ) {
                  Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (layerCount > 0) {
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(OpenFilmColors.GlassBackdrop)
                                .appleClickable(pressedScale = 0.92f) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    DarkroomClipboard.copy(adjustments, darkroomTagFor(adjustments))
                                    showLayersDrawer = false
                                    statusMessage = "Edit copied"
                                }
                                .padding(horizontal = 12.dp, vertical = 7.dp)
                        ) {
                            Text("Copy", style = MaterialTheme.typography.labelSmall, color = OpenFilmColors.Ivory)
                        }
                    }
                    DarkroomClipboard.adjustments?.let { copied ->
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(OpenFilmColors.GlassBackdrop)
                                .appleClickable(pressedScale = 0.92f) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    adjustments = copied
                                    showLayersDrawer = false
                                    statusMessage = "Edit pasted"
                                }
                                .padding(horizontal = 12.dp, vertical = 7.dp)
                        ) {
                            Text("Paste", style = MaterialTheme.typography.labelSmall, color = OpenFilmColors.Ivory)
                        }
                    }
                    if (layerCount > 0) Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(OpenFilmColors.GlassBackdrop)
                            .appleClickable(pressedScale = 0.92f) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                adjustments = DarkroomAdjustments.NEUTRAL
                                showLayersDrawer = false
                                statusMessage = "All edits reset"
                            }
                            .padding(horizontal = 12.dp, vertical = 7.dp)
                    ) {
                        Text("Reset All", style = MaterialTheme.typography.labelSmall, color = OpenFilmColors.Ivory)
                    }
                  }
                }

                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(if (showLayersDrawer) OpenFilmColors.GlassBackdrop else Color(0x66000000))
                        .appleClickable(pressedScale = 0.90f) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            if (layerCount > 0 || DarkroomClipboard.adjustments != null) showLayersDrawer = !showLayersDrawer
                        },
                    contentAlignment = Alignment.Center
                ) {
                    LayersStackIcon(tint = OpenFilmColors.Ivory, size = 21.dp)
                    if (layerCount > 0) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .offset(x = (-3).dp, y = (-3).dp)
                                .size(16.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF38BDF8)),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = layerCount.toString(),
                                color = OpenFilmColors.PureBlack,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }

        // --- BOTTOM LIIT CONTROL DECK ON PURE BLACK (EXACT Ref 4!) ---
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(OpenFilmColors.PureBlack)
                .padding(top = 12.dp, bottom = 10.dp)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(114.dp),
                contentAlignment = Alignment.Center
            ) {
                AnimatedContent(
                    targetState = activeTool,
                    transitionSpec = {
                        fadeIn(tween(150, easing = OpenFilmMotion.EaseOutStrong)) togetherWith
                            fadeOut(tween(100, easing = OpenFilmMotion.EaseOutStrong))
                    },
                    label = "liitToolArea"
                ) { tool ->
                    if (tool == null) {
                        // TOP-LEVEL HORIZONTAL 60x60dp ROUNDED-SQUARE TOOL TILES (EXACT Ref 4!)
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            items(LiitTool.entries, key = { it.name }) { item ->
                                val isActive = isToolModified(item, adjustments)
                                LiitSquareToolTile(
                                    label = item.label,
                                    active = isActive,
                                    onClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        if (item == LiitTool.CUBE) {
                                            lutPicker.launch(arrayOf("*/*"))
                                        } else {
                                            toolSnapshot = adjustments
                                            activeTool = item
                                        }
                                    }
                                ) { tint ->
                                    when (item) {
                                        LiitTool.FILTERS -> LensAttachmentIcon(tint = tint, size = 23.dp)
                                        LiitTool.GLOW -> MistGlowIcon(tint = tint, size = 23.dp)
                                        LiitTool.HALATION -> HalationRingIcon(tint = tint, size = 23.dp)
                                        LiitTool.LIGHTNESS -> SunExposureIcon(tint = tint, size = 22.dp)
                                        LiitTool.CONTRAST -> CompareSplitIcon(tint = tint, size = 22.dp)
                                        LiitTool.TONE -> ToneCircleIcon(tint = tint, size = 22.dp)
                                        LiitTool.FADE -> Text("F", style = MaterialTheme.typography.titleMedium, color = tint)
                                        LiitTool.COLOR -> ThermometerIcon(tint = tint, size = 22.dp)
                                        LiitTool.VIBRANCE -> VibranceArcIcon(tint = tint, size = 22.dp)
                                        LiitTool.GRAIN -> GrainGridIcon(tint = tint, size = 22.dp)
                                        LiitTool.DUST -> DustTextureIcon(tint = tint, size = 22.dp)
                                        LiitTool.LEAK -> LightLeakIcon(tint = tint, size = 22.dp)
                                        LiitTool.VIGNETTE -> VignetteIcon(tint = tint, size = 22.dp)
                                        LiitTool.FRAME -> FrameBorderIcon(tint = tint, size = 22.dp)
                                        LiitTool.CUBE -> LutCubeIcon(tint = tint, size = 21.dp)
                                    }
                                }
                            }
                        }
                    } else {
                        // FOCUSED SUB-TOOL PANEL
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            when (tool) {
                                LiitTool.FILTERS -> {
                                    Column(modifier = Modifier.fillMaxWidth()) {
                                        val hasFilter = adjustments.filterId != null || adjustments.customLutPath != null
                                        if (hasFilter) {
                                            ApplePrecisionSlider(
                                                label = adjustments.customLutName
                                                    ?: BuiltInCameraCatalog.cameras.firstOrNull { it.lookManifestId == adjustments.filterId }?.displayName
                                                    ?: "Intensity",
                                                value = adjustments.filterIntensity,
                                                valueRange = 0f..1f,
                                                defaultValue = 0.85f,
                                                valueFormatter = { "${(it * 100f).roundToInt()}%" },
                                                onValueChange = { v -> adjustments = adjustments.copy(filterIntensity = v) }
                                            )
                                        }
                                        LazyRow(
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            contentPadding = PaddingValues(horizontal = 2.dp)
                                        ) {
                                            item {
                                                CompactFilterChip(
                                                    title = "Original",
                                                    primary = OpenFilmColors.RecessedWell,
                                                    secondary = OpenFilmColors.BodyMatte,
                                                    selected = adjustments.filterId == null && adjustments.customLutPath == null,
                                                    onClick = {
                                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                        adjustments = adjustments.copy(filterId = null, customLutPath = null, customLutName = null)
                                                    }
                                                )
                                            }
                                            items(BuiltInCameraCatalog.cameras, key = { it.id }) { cam ->
                                                val sel = adjustments.filterId == cam.lookManifestId && adjustments.customLutPath == null
                                                CompactFilterChip(
                                                    title = cam.displayName,
                                                    primary = Color(cam.swatchPrimaryHex),
                                                    secondary = Color(cam.swatchSecondaryHex),
                                                    selected = sel,
                                                    onClick = {
                                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                        adjustments = adjustments.copy(
                                                            filterId = cam.lookManifestId,
                                                            customLutPath = null,
                                                            customLutName = null,
                                                            filterIntensity = if (adjustments.filterId == null) 0.88f else adjustments.filterIntensity
                                                        )
                                                    }
                                                )
                                            }
                                        }
                                    }
                                }

                                LiitTool.GLOW -> {
                                    Column(modifier = Modifier.fillMaxWidth()) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .horizontalScroll(rememberScrollState()),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            MistMode.entries.forEach { mode ->
                                                val presetLabel = when (mode) {
                                                    MistMode.NONE -> "Off"
                                                    MistMode.DREAM_GLOW -> "Dream"
                                                    else -> mode.shortBadge
                                                }
                                                DarkroomOptionPill(
                                                    label = presetLabel,
                                                    selected = adjustments.mistMode == mode,
                                                    hasDot = false,
                                                    onClick = {
                                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                        adjustments = adjustments.copy(
                                                            mistMode = mode,
                                                            glowIntensity = if (mode == MistMode.NONE) 0f
                                                            else if (adjustments.glowIntensity < 0.08f) mode.defaultIntensity
                                                            else adjustments.glowIntensity
                                                        )
                                                    }
                                                )
                                            }
                                            Spacer(Modifier.width(4.dp))
                                            GlowSubParam.entries.forEach { sub ->
                                                DarkroomOptionPill(
                                                    label = sub.label,
                                                    selected = glowSub == sub,
                                                    hasDot = false,
                                                    onClick = { glowSub = sub }
                                                )
                                            }
                                        }
                                        Spacer(Modifier.height(6.dp))
                                        when (glowSub) {
                                            GlowSubParam.STRENGTH -> ApplePrecisionSlider(
                                                label = "Glow Strength",
                                                value = adjustments.glowIntensity,
                                                valueRange = 0f..1f,
                                                defaultValue = 0f,
                                                valueFormatter = { "${(it * 100f).roundToInt()}%" },
                                                onValueChange = { v ->
                                                    val nextMist = when {
                                                        v > 0.02f && adjustments.mistMode == MistMode.NONE -> MistMode.BLACK_MIST_14
                                                        v <= 0.01f -> MistMode.NONE
                                                        else -> adjustments.mistMode
                                                    }
                                                    adjustments = adjustments.copy(mistMode = nextMist, glowIntensity = v)
                                                }
                                            )
                                            GlowSubParam.RADIUS -> ApplePrecisionSlider(
                                                label = "Diffusion Radius",
                                                value = adjustments.glowRadius,
                                                valueRange = 0.5f..1.8f,
                                                defaultValue = 1.0f,
                                                valueFormatter = { "${"%.2f".format(it)}x" },
                                                onValueChange = { v -> adjustments = adjustments.copy(glowRadius = v) }
                                            )
                                        }
                                    }
                                }

                                LiitTool.HALATION -> {
                                    Column(modifier = Modifier.fillMaxWidth()) {
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            HalationSubParam.entries.forEach { sub ->
                                                DarkroomOptionPill(
                                                    label = sub.label,
                                                    selected = halationSub == sub,
                                                    hasDot = false,
                                                    onClick = { halationSub = sub }
                                                )
                                            }
                                        }
                                        Spacer(Modifier.height(6.dp))
                                        when (halationSub) {
                                            HalationSubParam.STRENGTH -> ApplePrecisionSlider(
                                                label = "Cine Halation",
                                                value = adjustments.halationStrength,
                                                valueRange = 0f..1.3f,
                                                defaultValue = 0f,
                                                valueFormatter = { "${(it / 1.3f * 100f).roundToInt()}%" },
                                                onValueChange = { v -> adjustments = adjustments.copy(halationStrength = v) }
                                            )
                                            HalationSubParam.TINT -> ApplePrecisionSlider(
                                                label = "Halo Tint",
                                                value = adjustments.halationWarmth,
                                                valueRange = 0f..1f,
                                                defaultValue = 0.5f,
                                                valueFormatter = {
                                                    when {
                                                        it < 0.35f -> "Rose"
                                                        it > 0.65f -> "Amber"
                                                        else -> "Crimson"
                                                    }
                                                },
                                                onValueChange = { v -> adjustments = adjustments.copy(halationWarmth = v) }
                                            )
                                        }
                                    }
                                }

                                LiitTool.LIGHTNESS -> ApplePrecisionSlider(
                                    label = "Lightness (EV)",
                                    value = adjustments.exposureEv,
                                    valueRange = -2.0f..2.0f,
                                    defaultValue = 0f,
                                    valueFormatter = { "${if (it > 0.01f) "+" else ""}${"%.2f".format(it)} EV" },
                                    onValueChange = { v -> adjustments = adjustments.copy(exposureEv = v) }
                                )

                                LiitTool.CONTRAST -> ApplePrecisionSlider(
                                    label = "Contrast",
                                    value = adjustments.contrast,
                                    valueRange = -0.45f..0.45f,
                                    defaultValue = 0f,
                                    valueFormatter = { "${if (it > 0.01f) "+" else ""}${(it / 0.45f * 100f).roundToInt()}" },
                                    onValueChange = { v -> adjustments = adjustments.copy(contrast = v) }
                                )

                                LiitTool.TONE -> {
                                    Column(modifier = Modifier.fillMaxWidth()) {
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            ToneSubParam.entries.forEach { sub ->
                                                DarkroomOptionPill(
                                                    label = sub.label,
                                                    selected = toneSub == sub,
                                                    hasDot = if (sub == ToneSubParam.HIGHLIGHTS) abs(adjustments.highlights) > 0.02f else abs(adjustments.shadows) > 0.02f,
                                                    onClick = { toneSub = sub }
                                                )
                                            }
                                        }
                                        Spacer(Modifier.height(6.dp))
                                        when (toneSub) {
                                            ToneSubParam.HIGHLIGHTS -> ApplePrecisionSlider(
                                                label = "Highlights",
                                                value = adjustments.highlights,
                                                valueRange = -1f..1f,
                                                defaultValue = 0f,
                                                valueFormatter = { "${if (it > 0.01f) "+" else ""}${(it * 100f).roundToInt()}" },
                                                onValueChange = { v -> adjustments = adjustments.copy(highlights = v) }
                                            )
                                            ToneSubParam.SHADOWS -> ApplePrecisionSlider(
                                                label = "Shadows",
                                                value = adjustments.shadows,
                                                valueRange = -1f..1f,
                                                defaultValue = 0f,
                                                valueFormatter = { "${if (it > 0.01f) "+" else ""}${(it * 100f).roundToInt()}" },
                                                onValueChange = { v -> adjustments = adjustments.copy(shadows = v) }
                                            )
                                        }
                                    }
                                }

                                LiitTool.FADE -> ApplePrecisionSlider(
                                    label = "Analog Matte Fade",
                                    value = adjustments.fade,
                                    valueRange = 0f..0.38f,
                                    defaultValue = 0f,
                                    valueFormatter = { "${(it / 0.38f * 100f).roundToInt()}%" },
                                    onValueChange = { v -> adjustments = adjustments.copy(fade = v) }
                                )

                                LiitTool.COLOR -> {
                                    Column(modifier = Modifier.fillMaxWidth()) {
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            ColorSubParam.entries.forEach { sub ->
                                                DarkroomOptionPill(
                                                    label = sub.label,
                                                    selected = colorSub == sub,
                                                    hasDot = if (sub == ColorSubParam.WARMTH) abs(adjustments.temperature) > 0.02f else abs(adjustments.tint) > 0.02f,
                                                    onClick = { colorSub = sub }
                                                )
                                            }
                                        }
                                        Spacer(Modifier.height(6.dp))
                                        when (colorSub) {
                                            ColorSubParam.WARMTH -> ApplePrecisionSlider(
                                                label = "Temperature",
                                                value = adjustments.temperature,
                                                valueRange = -1f..1f,
                                                defaultValue = 0f,
                                                valueFormatter = { "${if (it > 0.01f) "+" else ""}${(it * 100f).roundToInt()}" },
                                                onValueChange = { v -> adjustments = adjustments.copy(temperature = v) }
                                            )
                                            ColorSubParam.TINT -> ApplePrecisionSlider(
                                                label = "Tint (Green ↔ Magenta)",
                                                value = adjustments.tint,
                                                valueRange = -1f..1f,
                                                defaultValue = 0f,
                                                valueFormatter = { "${if (it > 0.01f) "+" else ""}${(it * 100f).roundToInt()}" },
                                                onValueChange = { v -> adjustments = adjustments.copy(tint = v) }
                                            )
                                        }
                                    }
                                }

                                LiitTool.VIBRANCE -> ApplePrecisionSlider(
                                    label = "Vibrance / Saturation",
                                    value = adjustments.saturation,
                                    valueRange = -1f..1f,
                                    defaultValue = 0f,
                                    valueFormatter = { "${if (it > 0.01f) "+" else ""}${(it * 100f).roundToInt()}" },
                                    onValueChange = { v -> adjustments = adjustments.copy(saturation = v) }
                                )

                                LiitTool.GRAIN -> ApplePrecisionSlider(
                                    label = "Silver Film Grain",
                                    value = adjustments.grainIntensity,
                                    valueRange = 0f..1f,
                                    defaultValue = 0f,
                                    valueFormatter = { "${(it * 100f).roundToInt()}%" },
                                    onValueChange = { v -> adjustments = adjustments.copy(grainIntensity = v) }
                                )

                                LiitTool.DUST -> ApplePrecisionSlider(
                                    label = "Dust & Hairline Scratches",
                                    value = adjustments.dustIntensity,
                                    valueRange = 0f..1f,
                                    defaultValue = 0f,
                                    valueFormatter = { "${(it * 100f).roundToInt()}%" },
                                    onValueChange = { v -> adjustments = adjustments.copy(dustIntensity = v) }
                                )

                                LiitTool.LEAK -> ApplePrecisionSlider(
                                    label = "Warm Edge Light Leak",
                                    value = adjustments.lightLeakIntensity,
                                    valueRange = 0f..1f,
                                    defaultValue = 0f,
                                    valueFormatter = { "${(it * 100f).roundToInt()}%" },
                                    onValueChange = { v -> adjustments = adjustments.copy(lightLeakIntensity = v) }
                                )

                                LiitTool.VIGNETTE -> ApplePrecisionSlider(
                                    label = "Optical Lens Vignette",
                                    value = adjustments.vignetteIntensity,
                                    valueRange = 0f..1f,
                                    defaultValue = 0f,
                                    valueFormatter = { "${(it * 100f).roundToInt()}%" },
                                    onValueChange = { v -> adjustments = adjustments.copy(vignetteIntensity = v) }
                                )

                                LiitTool.FRAME -> {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        DarkroomOptionPill(
                                            label = "Date Stamp",
                                            selected = adjustments.timestampEnabled,
                                            hasDot = adjustments.timestampEnabled,
                                            onClick = {
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                adjustments = adjustments.copy(timestampEnabled = !adjustments.timestampEnabled)
                                            }
                                        )
                                        val borders = listOf(
                                            BorderStyle.NONE to "No Frame",
                                            BorderStyle.INSTANT_SQUARE_CREAM to "Inst SQC",
                                            BorderStyle.INSTANT_WIDE_WHITE to "Inst C",
                                            BorderStyle.FILMSTRIP_135_SPROCKETS to "135 NE"
                                        )
                                        borders.forEach { (style, label) ->
                                            DarkroomOptionPill(
                                                label = label,
                                                selected = adjustments.borderStyle == style,
                                                hasDot = false,
                                                onClick = {
                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    adjustments = adjustments.copy(borderStyle = style)
                                                }
                                            )
                                        }
                                    }
                                }

                                LiitTool.CUBE -> Unit
                            }
                        }
                    }
                }
            }

            // --- ICONIC LIIT BOTTOM BAR: ✕   Adjust / Tool   ✓ (EXACT Ref 4!) ---
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .padding(horizontal = 18.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .semantics {
                            contentDescription = if (activeTool != null) "Revert tool" else "Cancel"
                            role = Role.Button
                        }
                        .appleClickable(enabled = !isSaving, pressedScale = 0.88f) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            if (activeTool != null) {
                                toolSnapshot?.let { adjustments = it }
                                toolSnapshot = null
                                activeTool = null
                            } else {
                                onClose()
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    CloseXIcon(tint = OpenFilmColors.Ivory, size = 20.dp)
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    val historyVisible = activeTool == null
                    val canUndo = historyVisible && !isSaving && (undoStack.isNotEmpty() || adjustments != committed)
                    val canRedo = historyVisible && !isSaving && redoStack.isNotEmpty() && adjustments == committed
                    if (historyVisible) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .semantics { contentDescription = "Undo"; role = Role.Button }
                                .appleClickable(enabled = canUndo, pressedScale = 0.88f) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    undo()
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            HistoryArrowIcon(
                                tint = if (canUndo) OpenFilmColors.Ivory else OpenFilmColors.Ivory.copy(alpha = 0.3f),
                                size = 20.dp
                            )
                        }
                    }
                    Text(
                        text = activeTool?.label ?: "Adjust",
                        style = MaterialTheme.typography.titleMedium,
                        color = OpenFilmColors.Ivory
                    )
                    if (historyVisible) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .semantics { contentDescription = "Redo"; role = Role.Button }
                                .appleClickable(enabled = canRedo, pressedScale = 0.88f) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    redo()
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            HistoryArrowIcon(
                                tint = if (canRedo) OpenFilmColors.Ivory else OpenFilmColors.Ivory.copy(alpha = 0.3f),
                                size = 20.dp,
                                redo = true
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .semantics {
                            contentDescription = if (activeTool != null) "Apply tool" else "Save photo"
                            role = Role.Button
                        }
                        .appleClickable(enabled = !isSaving && sourcePreview != null, pressedScale = 0.88f) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            if (activeTool != null) {
                                toolSnapshot = null
                                activeTool = null
                            } else {
                                saveAndExit()
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    if (isSaving) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            color = OpenFilmColors.MeterAmber,
                            strokeWidth = 2.dp
                        )
                    } else {
                        CheckmarkIcon(
                            tint = if (activeTool == null && layerCount > 0) OpenFilmColors.MeterAmber else OpenFilmColors.Ivory,
                            size = 21.dp
                        )
                    }
                }
            }
        }
    }
}

private fun isToolModified(tool: LiitTool, adj: DarkroomAdjustments): Boolean = when (tool) {
    LiitTool.FILTERS -> (adj.filterId != null || adj.customLutPath != null) && adj.filterIntensity > 0.01f
    LiitTool.GLOW -> adj.mistMode != MistMode.NONE || adj.glowIntensity > 0.01f
    LiitTool.HALATION -> adj.halationStrength > 0.01f
    LiitTool.LIGHTNESS -> abs(adj.exposureEv) > 0.02f
    LiitTool.CONTRAST -> abs(adj.contrast) > 0.01f
    LiitTool.TONE -> abs(adj.highlights) > 0.02f || abs(adj.shadows) > 0.02f
    LiitTool.FADE -> adj.fade > 0.01f
    LiitTool.COLOR -> abs(adj.temperature) > 0.02f || abs(adj.tint) > 0.02f
    LiitTool.VIBRANCE -> abs(adj.saturation) > 0.02f
    LiitTool.GRAIN -> adj.grainIntensity > 0.01f
    LiitTool.DUST -> adj.dustIntensity > 0.01f
    LiitTool.LEAK -> adj.lightLeakIntensity > 0.01f
    LiitTool.VIGNETTE -> adj.vignetteIntensity > 0.01f
    LiitTool.FRAME -> adj.borderStyle != BorderStyle.NONE || adj.timestampEnabled
    LiitTool.CUBE -> adj.customLutPath != null
}

@Composable
private fun LiitSquareToolTile(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
    icon: @Composable (Color) -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(64.dp)
            .appleClickable(pressedScale = 0.92f, onClick = onClick)
    ) {
        Box(
            modifier = Modifier
                .size(60.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(if (active) OpenFilmColors.ElevatedCapsule else Color(0xFF18181A)),
            contentAlignment = Alignment.Center
        ) {
            icon(if (active) OpenFilmColors.MeterAmber else OpenFilmColors.Ivory)
            if (active) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .size(5.dp)
                        .clip(CircleShape)
                        .background(OpenFilmColors.MeterAmber)
                )
            }
        }
        Spacer(Modifier.height(7.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (active) OpenFilmColors.Ivory else OpenFilmColors.EngravedSilver,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun CompactFilterChip(
    title: String,
    primary: Color,
    secondary: Color,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .height(36.dp)
            .clip(CircleShape)
            .background(if (selected) OpenFilmColors.Ivory else OpenFilmColors.DeckSurface)
            .appleClickable(pressedScale = 0.94f, onClick = onClick)
            .padding(start = 6.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(Brush.linearGradient(listOf(primary, secondary)))
        )
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) OpenFilmColors.PureBlack else OpenFilmColors.Ivory,
            maxLines = 1
        )
    }
}

@Composable
private fun DarkroomOptionPill(
    label: String,
    selected: Boolean,
    hasDot: Boolean,
    onClick: () -> Unit
) {
    val bg by animateColorAsState(
        targetValue = if (selected) OpenFilmColors.Ivory else OpenFilmColors.DeckSurface,
        label = "drOptBg"
    )
    val fg by animateColorAsState(
        targetValue = if (selected) OpenFilmColors.PureBlack else OpenFilmColors.Ivory,
        label = "drOptFg"
    )
    Row(
        modifier = Modifier
            .height(32.dp)
            .clip(CircleShape)
            .background(bg)
            .appleClickable(pressedScale = 0.93f, onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Text(text = label, style = MaterialTheme.typography.labelMedium, color = fg, maxLines = 1)
        if (hasDot) {
            Box(
                modifier = Modifier
                    .size(5.dp)
                    .clip(CircleShape)
                    .background(if (selected) OpenFilmColors.PureBlack else OpenFilmColors.MeterAmber)
            )
        }
    }
}
