package com.toruu7.openfilm.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.toruu7.openfilm.contract.LensRole
import com.toruu7.openfilm.filmpack.MistMode
import com.toruu7.openfilm.ui.components.DoubleExposureIcon
import com.toruu7.openfilm.ui.components.FlashIcon
import com.toruu7.openfilm.ui.components.FlipCameraIcon
import com.toruu7.openfilm.ui.components.GridIcon
import com.toruu7.openfilm.ui.components.HorizonLevelIcon
import com.toruu7.openfilm.ui.components.ImportPhotoIcon
import com.toruu7.openfilm.ui.components.MachinedShutterButton
import com.toruu7.openfilm.ui.components.MiniatureCameraBody
import com.toruu7.openfilm.ui.components.MoreDotsIcon
import com.toruu7.openfilm.ui.components.OpticalWindowIcon
import com.toruu7.openfilm.ui.components.ManualDialState
import com.toruu7.openfilm.ui.components.PrecisionInstrumentDial
import com.toruu7.openfilm.ui.components.SelfTimerIcon
import com.toruu7.openfilm.ui.components.SunExposureIcon
import com.toruu7.openfilm.ui.components.ThermometerIcon
import com.toruu7.openfilm.ui.theme.OpenFilmColors
import com.toruu7.openfilm.ui.theme.OpenFilmMotion
import com.toruu7.openfilm.ui.theme.OpenFilmShapes
import com.toruu7.openfilm.ui.theme.appleClickable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs

private enum class UtilityStripMode {
    TOOLS,   // Default 5 borderless icons: Import, Double Exp, Timer, Flash, Flip (Ref 1 & Ref 2)
    LENSES,  // Circular physical lens selector: 13mm(0.6x) · 24mm(1x) · 70mm(3x) (Ref 3)
    DIAL     // Compact EV / WB precision rotary dial when tapping WB or EV pill
}

/**
 * Dazz Cam-inspired minimalist obsidian camera interface:
 * - Zero cluttered top bar: full focus on the continuous 20dp rounded viewfinder
 * - Floating bottom-of-viewfinder pill trio: WB [🌡] · Focal Length [24] · EV [☀ 0]
 * - Context-adaptive utility strip below viewfinder (5 crisp monochrome icons / physical lens circles / EV-WB dial)
 * - Iconic 3-element bottom deck: rounded Film Roll thumb · dead-center white ring shutter · miniature camera body + drawer bar
 */
@Composable
fun CameraScreen(
    viewModel: CameraViewModel,
    onFrontFlashBrightness: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val ui by viewModel.uiState.collectAsState()
    val engine by viewModel.engineState.collectAsState()
    val report by viewModel.capabilityReport.collectAsState()
    val pendingDraft by viewModel.pendingDraft.collectAsState()
    val filmRoll by viewModel.filmRoll.collectAsState()
    val savedGallery by viewModel.savedGallery.collectAsState()
    val pendingCount by viewModel.pendingQueueCount.collectAsState()
    val traces by viewModel.traces.collectAsState()

    var showCameraShelf by remember { mutableStateOf(false) }
    var showAccessoryDock by remember { mutableStateOf(false) }
    var showFilmRoll by remember { mutableStateOf(false) }
    var darkroomEditUri by remember { mutableStateOf<Uri?>(null) }
    var showOverflowMenu by remember { mutableStateOf(false) }
    var showDiagnostics by remember { mutableStateOf(false) }
    var stripMode by remember { mutableStateOf(UtilityStripMode.TOOLS) }
    val liveLook by viewModel.liveLook.collectAsState()
    val customLuts by viewModel.customLuts.collectAsState()
    val locationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        viewModel.setLocationTagging(grants.values.any { it })
    }

    val directGalleryPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { pickedUri ->
        if (pickedUri != null) {
            darkroomEditUri = pickedUri
        }
    }

    val latestLive = filmRoll.firstOrNull { it.error == null }
    val latestSaved = savedGallery.firstOrNull()
    val rollThumb by produceState<Bitmap?>(initialValue = null, latestLive?.savedUri, latestLive?.proxyPath, latestSaved?.uri) {
        val liveUri = latestLive?.savedUri
        val proxyPath = latestLive?.proxyPath
        value = when {
            liveUri != null -> loadDownsampledBitmap(context, liveUri, maxDim = 220)
                ?: latestSaved?.let { loadDownsampledBitmap(context, it.uri, maxDim = 220) }
            proxyPath != null && File(proxyPath).exists() -> withContext(Dispatchers.IO) {
                runCatching { BitmapFactory.decodeFile(proxyPath) }.getOrNull()
            }
            latestSaved != null -> loadDownsampledBitmap(context, latestSaved.uri, maxDim = 220)
            else -> null
        }
    }

    val displayedLensRole = ui.requestedLensRole ?: engine.activeLens?.role
    val displayedLens = remember(displayedLensRole, engine.availableLenses, engine.activeLens) {
        engine.availableLenses.firstOrNull { it.role == displayedLensRole } ?: engine.activeLens
    }
    val isFrontActive = displayedLensRole == LensRole.FRONT
    val focalOptions = remember(engine.availableLenses, isFrontActive) {
        viewModel.focalLengthOptions(engine.availableLenses, isFront = isFrontActive)
    }
    val hasFrontCamera = remember(engine.availableLenses) {
        engine.availableLenses.any { it.role == LensRole.FRONT }
    }
    val normalizedAcc = remember(ui.accessories, ui.selectedCamera) {
        ui.accessories.normalizedFor(ui.selectedCamera)
    }
    val selectedLookHasBorder = remember(ui.selectedCamera) {
        com.toruu7.openfilm.filmpack.BuiltInCameraCatalog.lookFor(ui.selectedCamera).borderStyle !=
            com.toruu7.openfilm.filmpack.BorderStyle.NONE
    }
    val hasOpticalOrGlow = remember(normalizedAcc) { normalizedAcc.hasOpticalOrGlowFilter() }
    val saveDngActive = ui.saveDngOverride ?: ui.selectedCamera.defaultSaveDng
    val overlayActive = showFilmRoll || darkroomEditUri != null

    // Release Camera2 while full-screen Film Roll / Darkroom overlays are open to unlock true 120 Hz & save battery
    LaunchedEffect(overlayActive) {
        viewModel.setCameraPausedForOverlay(overlayActive)
    }

    val evModified = abs(ui.evBias) > 0.05f
    val wbModified = ui.wbKelvin != null
    val evText = if (!evModified) "0" else {
        val rounded = if (abs(ui.evBias - ui.evBias.toInt()) < 0.05f) "${ui.evBias.toInt()}" else "%.1f".format(ui.evBias)
        if (ui.evBias > 0) "+$rounded" else rounded
    }
    val physicalFocalMm = displayedLens?.equivalentFocalLengthMm ?: 24
    val focalMm = ui.targetFocalMm ?: physicalFocalMm
    val liveDigitalCropFactor = (focalMm.toFloat() / physicalFocalMm.coerceAtLeast(1).toFloat()).coerceIn(1.0f, 5.0f)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(OpenFilmColors.PureBlack)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Spacer(Modifier.height(10.dp))

            // --- DOMINANT ROUNDED VIEWFINDER (20dp continuous corners, exact Ref 1/2/3 proportion) ---
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 12.dp)
                    .clip(RoundedCornerShape(20.dp))
            ) {
                // Keep TextureView mounted so Film Roll / Darkroom round-trips never tear down Camera2
                OpticalViewfinder(
                    aspectRatio = ui.selectedCamera.aspectRatio,
                    shootingMode = ui.selectedCamera.shootingMode,
                    accessories = normalizedAcc,
                    isCameraReady = engine.isReady,
                    previewBufferWidth = engine.previewBufferWidth,
                    previewBufferHeight = engine.previewBufferHeight,
                    lensSwitchSeq = ui.lensSwitchSeq,
                    targetFocalMm = focalMm,
                    digitalCropFactor = liveDigitalCropFactor,
                    showGrid = ui.showGrid,
                    showLevel = ui.showLevel,
                    horizonRollDeg = ui.horizonRollDeg,
                    opticalWindowMode = ui.opticalWindowMode,
                    timerCountdown = ui.timerCountdown,
                    pendingDraft = pendingDraft,
                    shutterFlashPulse = ui.shutterFlashPulse,
                    liveLook = liveLook,
                    onSurfaceReady = viewModel::onPreviewSurfaceReady,
                    onSurfaceDestroyed = viewModel::onPreviewSurfaceDestroyed,
                    onTapFocus = viewModel::triggerTapToFocus,
                    onPinchZoom = viewModel::onPinchFocalScale,
                    modifier = Modifier.fillMaxSize()
                )

                // Render HUD overlays ONLY when camera is visible (eliminates accessibility/touch bleed into Darkroom!)
                if (!overlayActive) {
                    // Top-left subtle camera badge (tap to switch camera) + instant Frame On/Off pill for Polaroid/135 cameras!
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(start = 12.dp, top = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(Color(0x66000000))
                                .appleClickable(pressedScale = 0.94f) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    showCameraShelf = true
                                }
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = ui.customLutName ?: ui.selectedCamera.displayName,
                                style = MaterialTheme.typography.labelMedium,
                                color = OpenFilmColors.Ivory
                            )
                            if (engine.activeTier.isSceneReferredLinear) {
                                Text(
                                    text = " · ${engine.activeTier.displayBadge}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = OpenFilmColors.MeterAmber
                                )
                            }
                        }

                        if (selectedLookHasBorder) {
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(
                                        if (normalizedAcc.borderEnabled) OpenFilmColors.MeterAmber
                                        else Color(0x7A000000)
                                    )
                                    .semantics {
                                        contentDescription = "Toggle Polaroid Frame"
                                        role = Role.Button
                                    }
                                    .appleClickable(pressedScale = 0.92f) {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        viewModel.toggleBorderEnabled()
                                    }
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            ) {
                                Text(
                                    text = if (normalizedAcc.borderEnabled) "Frame On" else "Frame Off",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (normalizedAcc.borderEnabled) OpenFilmColors.PureBlack else OpenFilmColors.Ivory
                                )
                            }
                        }
                    }

                    // Top-right subtle `...` overflow button inside viewfinder (Ref 2 & Ref 3!)
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(end = 8.dp, top = 6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .semantics {
                                    contentDescription = "Camera Settings & Diagnostics"
                                    role = Role.Button
                                }
                                .appleClickable(pressedScale = 0.88f) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    showOverflowMenu = true
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            MoreDotsIcon(tint = Color.White.copy(alpha = 0.92f), size = 18.dp)
                        }

                        DropdownMenu(
                            expanded = showOverflowMenu,
                            onDismissRequest = { showOverflowMenu = false },
                            shape = OpenFilmShapes.Card,
                            containerColor = OpenFilmColors.ElevatedCapsule
                        ) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        if (ui.showGrid) "Grid  ·  On" else "Grid  ·  Off",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = if (ui.showGrid) OpenFilmColors.MeterAmber else OpenFilmColors.Ivory
                                    )
                                },
                                leadingIcon = {
                                    GridIcon(if (ui.showGrid) OpenFilmColors.MeterAmber else OpenFilmColors.EngravedSilver)
                                },
                                onClick = {
                                    viewModel.toggleGrid()
                                    showOverflowMenu = false
                                }
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        if (ui.showLevel) "Horizon Level  ·  On" else "Horizon Level  ·  Off",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = if (ui.showLevel) OpenFilmColors.MeterAmber else OpenFilmColors.Ivory
                                    )
                                },
                                leadingIcon = {
                                    HorizonLevelIcon(if (ui.showLevel) OpenFilmColors.MeterAmber else OpenFilmColors.EngravedSilver)
                                },
                                onClick = {
                                    viewModel.toggleLevel()
                                    showOverflowMenu = false
                                }
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        if (saveDngActive) "Save RAW DNG  ·  On" else "Save RAW DNG  ·  Off",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = if (saveDngActive) OpenFilmColors.MeterAmber else OpenFilmColors.Ivory
                                    )
                                },
                                onClick = {
                                    viewModel.toggleSaveDngOverride()
                                    showOverflowMenu = false
                                }
                            )
                            SettingToggleItem(
                                label = "Live Film Look",
                                on = ui.liveLookEnabled,
                                onClick = { viewModel.toggleLiveLook() }
                            )
                            SettingToggleItem(
                                label = "Full-Resolution Export",
                                on = ui.fullResExport,
                                onClick = { viewModel.toggleFullResExport() }
                            )
                            SettingToggleItem(
                                label = "Ultra HDR",
                                on = ui.ultraHdrEnabled,
                                onClick = { viewModel.toggleUltraHdr() }
                            )
                            SettingToggleItem(
                                label = "Location Tags",
                                on = ui.locationTagging,
                                onClick = {
                                    when {
                                        ui.locationTagging -> viewModel.setLocationTagging(false)
                                        viewModel.hasLocationPermission() -> viewModel.setLocationTagging(true)
                                        else -> locationPermissionLauncher.launch(
                                            arrayOf(
                                                android.Manifest.permission.ACCESS_COARSE_LOCATION,
                                                android.Manifest.permission.ACCESS_FINE_LOCATION
                                            )
                                        )
                                    }
                                }
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        "Hardware Probe & Traces",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = OpenFilmColors.EngravedSilver
                                    )
                                },
                                onClick = {
                                    showOverflowMenu = false
                                    showDiagnostics = true
                                }
                            )
                        }
                    }

                    // Transient status toast
                    androidx.compose.animation.AnimatedVisibility(
                        visible = ui.statusBanner != null,
                        enter = fadeIn(tween(150, easing = OpenFilmMotion.EaseOutStrong)) +
                            scaleIn(initialScale = 0.94f, animationSpec = tween(180, easing = OpenFilmMotion.EaseOutStrong)),
                        exit = fadeOut(tween(130, easing = OpenFilmMotion.EaseOutStrong)) +
                            scaleOut(targetScale = 0.96f, animationSpec = tween(130, easing = OpenFilmMotion.EaseOutStrong)),
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 14.dp)
                    ) {
                        ui.statusBanner?.let { banner ->
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(OpenFilmColors.GlassBackdrop)
                                    .padding(horizontal = 14.dp, vertical = 6.dp)
                            ) {
                                Text(banner, style = MaterialTheme.typography.labelMedium, color = OpenFilmColors.Ivory)
                            }
                        }
                    }

                    // Discard Shot 1/2 chip when half-frame or double exposure is armed
                    if (pendingDraft != null) {
                        Surface(
                            shape = CircleShape,
                            color = OpenFilmColors.ShutterRed.copy(alpha = 0.90f),
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 66.dp)
                                .appleClickable(pressedScale = 0.94f) { viewModel.discardPendingShotOne() }
                        ) {
                            Text(
                                text = "Discard Shot 1/2",
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                            )
                        }
                    }

                    // --- FLOATING BOTTOM-OF-VIEWFINDER PILL ROW (EXACT Ref 1 & Ref 2!) ---
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 14.dp)
                    ) {
                        // Bottom-left: Optical Bright-Line Frame Toggle (Ref 1 & Ref 2!)
                        Box(
                            modifier = Modifier
                                .align(Alignment.CenterStart)
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(if (ui.opticalWindowMode) Color(0xE6FFFFFF) else Color(0x7A121214))
                                .semantics {
                                    contentDescription = "Optical Viewfinder Mode"
                                    role = Role.Button
                                }
                                .appleClickable(pressedScale = 0.90f) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    viewModel.toggleOpticalWindow()
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            OpticalWindowIcon(
                                compactMode = ui.opticalWindowMode,
                                tint = if (ui.opticalWindowMode) OpenFilmColors.PureBlack else OpenFilmColors.Ivory,
                                size = 17.dp
                            )
                        }

                        // Bottom-center trio: [🌡 WB]  [Focal mm / Lens]  [☀ EV] (exact Ref 1, 2, 3!)
                        Row(
                            modifier = Modifier.align(Alignment.Center),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val wbActive = wbModified || (stripMode == UtilityStripMode.DIAL && ui.activeDialMode == DialMode.TEMPERATURE)
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(if (wbActive) Color(0xEBF5F5F7) else Color(0x88141416))
                                    .semantics {
                                        contentDescription = "White Balance"
                                        role = Role.Button
                                    }
                                    .appleClickable(pressedScale = 0.90f) {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        if (stripMode == UtilityStripMode.DIAL && ui.activeDialMode == DialMode.TEMPERATURE) {
                                            stripMode = UtilityStripMode.TOOLS
                                        } else {
                                            viewModel.setDialMode(DialMode.TEMPERATURE)
                                            stripMode = UtilityStripMode.DIAL
                                        }
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                ThermometerIcon(
                                    tint = if (wbActive) OpenFilmColors.PureBlack else OpenFilmColors.Ivory,
                                    size = 17.dp
                                )
                            }

                            // Center focal-length circle (available on EVERY camera: rear & front! Shows exact mm e.g. 24, 35, 50, 85, 105)
                            if (focalOptions.isNotEmpty()) {
                                val lensOpen = stripMode == UtilityStripMode.LENSES
                                val isDigitalCropped = liveDigitalCropFactor > 1.02f
                                val pillBg = when {
                                    lensOpen -> Color(0xEBF5F5F7)
                                    isDigitalCropped -> OpenFilmColors.MeterAmber
                                    else -> Color(0x88141416)
                                }
                                val pillFg = if (lensOpen || isDigitalCropped) OpenFilmColors.PureBlack else OpenFilmColors.Ivory
                                Box(
                                    modifier = Modifier
                                        .height(36.dp)
                                        .clip(CircleShape)
                                        .background(pillBg)
                                        .semantics {
                                            contentDescription = "Focal Length Zoom"
                                            role = Role.Button
                                        }
                                        .appleClickable(pressedScale = 0.90f) {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            stripMode = if (lensOpen) UtilityStripMode.TOOLS else UtilityStripMode.LENSES
                                        }
                                        .padding(horizontal = 11.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "${focalMm}mm",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = pillFg
                                    )
                                }
                            }

                            // Right EV sun pill: [☀ 0] / [☀ -1] (exact Ref 1 & Ref 2!)
                            val evActive = evModified || (stripMode == UtilityStripMode.DIAL && ui.activeDialMode == DialMode.EXPOSURE)
                            Row(
                                modifier = Modifier
                                    .height(36.dp)
                                    .clip(CircleShape)
                                    .background(if (evActive) Color(0xEBF5F5F7) else Color(0x88141416))
                                    .semantics {
                                        contentDescription = "Exposure Compensation"
                                        role = Role.Button
                                    }
                                    .appleClickable(pressedScale = 0.90f) {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        if (stripMode == UtilityStripMode.DIAL && ui.activeDialMode == DialMode.EXPOSURE) {
                                            stripMode = UtilityStripMode.TOOLS
                                        } else {
                                            viewModel.setDialMode(DialMode.EXPOSURE)
                                            stripMode = UtilityStripMode.DIAL
                                        }
                                    }
                                    .padding(horizontal = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                SunExposureIcon(
                                    tint = if (evActive) OpenFilmColors.PureBlack else OpenFilmColors.Ivory,
                                    size = 15.dp
                                )
                                Text(
                                    text = evText,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (evActive) OpenFilmColors.PureBlack else OpenFilmColors.Ivory
                                )
                            }
                        }

                        // Bottom-right: subtle circular filter indicator dot (Ref 2! Taps straight to Glow & Optics)
                        Box(
                            modifier = Modifier
                                .align(Alignment.CenterEnd)
                                .size(34.dp)
                                .clip(CircleShape)
                                .semantics {
                                    contentDescription = "Optical Accessories"
                                    role = Role.Button
                                }
                                .appleClickable(pressedScale = 0.88f) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    showAccessoryDock = true
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(if (hasOpticalOrGlow) 11.dp else 9.dp)
                                    .clip(CircleShape)
                                    .background(if (hasOpticalOrGlow) OpenFilmColors.MeterAmber else Color.White.copy(alpha = 0.88f))
                            )
                        }
                    }
                }
            }

            // Render bottom camera chrome ONLY when Film Roll / Darkroom are closed
            if (!overlayActive) {
                // --- CONTEXTUAL UTILITY ROW ABOVE SHUTTER (EXACT Ref 1, 2, 3!) ---
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(74.dp),
                    contentAlignment = Alignment.Center
                ) {
                    AnimatedContent(
                        targetState = stripMode,
                        transitionSpec = {
                            fadeIn(tween(150, easing = OpenFilmMotion.EaseOutStrong)) togetherWith
                                fadeOut(tween(110, easing = OpenFilmMotion.EaseOutStrong))
                        },
                        label = "utilityStripSwap"
                    ) { mode ->
                        when (mode) {
                            UtilityStripMode.TOOLS -> {
                                // 5 crisp borderless monochrome icons: Import, Double Exp, Timer, Flash, Flip (Ref 1 & Ref 2!)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 24.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    MinimalStripIcon(
                                        description = "Import Photo to Darkroom",
                                        onClick = {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            directGalleryPicker.launch(
                                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                            )
                                        }
                                    ) {
                                        ImportPhotoIcon(tint = OpenFilmColors.Ivory.copy(alpha = 0.86f), size = 21.dp)
                                    }

                                    MinimalStripIcon(
                                        description = "Double Exposure",
                                        onClick = {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            viewModel.toggleDoubleExposure()
                                        }
                                    ) {
                                        DoubleExposureIcon(
                                            tint = if (normalizedAcc.doubleExposureEnabled) OpenFilmColors.MeterAmber else OpenFilmColors.Ivory.copy(alpha = 0.86f),
                                            size = 21.dp
                                        )
                                    }

                                    MinimalStripIcon(
                                        description = "Self Timer",
                                        onClick = {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            viewModel.cycleSelfTimer()
                                        }
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            SelfTimerIcon(
                                                tint = if (ui.timerSeconds > 0) OpenFilmColors.MeterAmber else OpenFilmColors.Ivory.copy(alpha = 0.86f),
                                                size = 21.dp
                                            )
                                            if (ui.timerSeconds > 0) {
                                                Text(
                                                    text = "${ui.timerSeconds}s",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = OpenFilmColors.MeterAmber,
                                                    modifier = Modifier
                                                        .align(Alignment.BottomEnd)
                                                        .padding(top = 18.dp, start = 14.dp)
                                                )
                                            }
                                        }
                                    }

                                    MinimalStripIcon(
                                        description = "Flash",
                                        onClick = {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            viewModel.toggleFlash()
                                        }
                                    ) {
                                        FlashIcon(
                                            enabled = ui.flashEnabled,
                                            tint = if (ui.flashEnabled) OpenFilmColors.MeterAmber else OpenFilmColors.Ivory.copy(alpha = 0.86f),
                                            size = 21.dp
                                        )
                                    }

                                    if (hasFrontCamera) {
                                        MinimalStripIcon(
                                            description = "Flip Camera",
                                            onClick = {
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                viewModel.flipFrontRearCamera()
                                            }
                                        ) {
                                            FlipCameraIcon(
                                                tint = if (displayedLensRole == LensRole.FRONT) OpenFilmColors.MeterAmber else OpenFilmColors.Ivory.copy(alpha = 0.86f),
                                                size = 22.dp
                                            )
                                        }
                                    }
                                }
                            }

                            UtilityStripMode.LENSES -> {
                                // Leica / Dazz focal-length prime selector (physical 0.6x/1x/3x sensors + crisp 28/35/50/85/105/135mm frame-line crops!)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState())
                                        .padding(horizontal = 18.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    focalOptions.forEach { opt ->
                                        val active = abs(focalMm - opt.focalMm) <= 2
                                        val bg by animateColorAsState(
                                            targetValue = when {
                                                active && !opt.isNativeOptical -> OpenFilmColors.MeterAmber
                                                active -> OpenFilmColors.Ivory
                                                else -> OpenFilmColors.DeckSurface
                                            },
                                            label = "lensCircleBg"
                                        )
                                        val fg by animateColorAsState(
                                            targetValue = if (active) OpenFilmColors.PureBlack else OpenFilmColors.Ivory,
                                            label = "lensCircleFg"
                                        )
                                        Column(
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            modifier = Modifier.appleClickable(pressedScale = 0.90f) {
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                viewModel.selectFocalLengthMm(opt.focalMm)
                                            }
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(44.dp)
                                                    .clip(CircleShape)
                                                    .background(bg),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    text = "${opt.focalMm}",
                                                    style = MaterialTheme.typography.labelLarge,
                                                    color = fg
                                                )
                                            }
                                            Spacer(Modifier.height(2.dp))
                                            Text(
                                                text = opt.subLabel,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (active) OpenFilmColors.Ivory else OpenFilmColors.DimMarking
                                            )
                                        }
                                    }
                                }
                            }

                            UtilityStripMode.DIAL -> {
                                val manualRange = engine.manualExposureRange
                                val manualState = remember(manualRange, engine.manualExposure, ui.activeDialMode) {
                                    manualRange?.let { range ->
                                        ManualDialState(
                                            shutterStopsNs = ManualExposureStops.shutterStopsNs(range),
                                            isoStops = ManualExposureStops.isoStops(range),
                                            active = engine.manualExposure,
                                            metered = viewModel.meteredExposure()
                                        )
                                    }
                                }
                                PrecisionInstrumentDial(
                                    dialMode = ui.activeDialMode,
                                    evBias = ui.evBias,
                                    wbKelvin = ui.wbKelvin,
                                    onModeChange = viewModel::setDialMode,
                                    onEvChange = viewModel::setEvBias,
                                    onWbChange = viewModel::setWbKelvin,
                                    manual = manualState,
                                    onShutterChange = viewModel::setManualShutter,
                                    onIsoChange = viewModel::setManualIso,
                                    onManualReset = viewModel::resetManualExposure
                                )
                            }
                        }
                    }
                }

                // --- ICONIC 3-ELEMENT BOTTOM DECK (EXACT Ref 1, Ref 2, Ref 3!) ---
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 28.dp)
                        .padding(top = 4.dp, bottom = 22.dp)
                ) {
                    // Far Left: Clean Borderless Rounded-Square Film Roll Thumbnail (48dp, 10dp corners)
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .size(48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(OpenFilmColors.DeckSurface)
                            .semantics {
                                contentDescription = "Open Film Roll"
                                role = Role.Button
                            }
                            .appleClickable(pressedScale = 0.92f) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                viewModel.refreshSavedRoll()
                                showFilmRoll = true
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        if (rollThumb != null) {
                            Image(
                                bitmap = rollThumb!!.asImageBitmap(),
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Text(
                                text = "%02d".format(savedGallery.size),
                                style = MaterialTheme.typography.labelMedium,
                                color = OpenFilmColors.EngravedSilver
                            )
                        }
                        if (pendingCount > 0) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Color.Black.copy(alpha = 0.45f)),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    color = OpenFilmColors.MeterAmber,
                                    strokeWidth = 2.dp
                                )
                            }
                        }
                    }

                    // Dead Center: Crisp White-Ring Shutter Button (76dp)
                    MachinedShutterButton(
                        enabled = engine.isReady,
                        isCapturing = engine.isCapturing,
                        isTimerActive = ui.timerCountdown > 0,
                        onTrigger = { viewModel.capturePhoto(onFrontFlashBrightness) },
                        modifier = Modifier.align(Alignment.Center)
                    )

                    // Far Right: Borderless Miniature Camera Body + Mini Filter/Settings Bar below (EXACT Ref 2 & Ref 3!)
                    Column(
                        modifier = Modifier.align(Alignment.CenterEnd),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            modifier = Modifier
                                .size(width = 64.dp, height = 46.dp)
                                .semantics {
                                    contentDescription = "Switch Camera"
                                    role = Role.Button
                                }
                                .appleClickable(pressedScale = 0.90f) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    showCameraShelf = true
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            MiniatureCameraBody(
                                profile = ui.selectedCamera,
                                modifier = Modifier.size(width = 56.dp, height = 40.dp)
                            )
                            if (hasOpticalOrGlow) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopCenter)
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(OpenFilmColors.ShutterRed)
                                )
                            }
                        }

                        Spacer(Modifier.height(4.dp))

                        // Iconic Dazz Cam little capsule bar right under camera body -> Opens Filters & Optics!
                        Box(
                            modifier = Modifier
                                .height(20.dp)
                                .width(34.dp)
                                .clip(CircleShape)
                                .background(if (hasOpticalOrGlow) OpenFilmColors.MeterAmber.copy(alpha = 0.24f) else OpenFilmColors.DeckSurface)
                                .semantics {
                                    contentDescription = "Filters and Optics"
                                    role = Role.Button
                                }
                                .appleClickable(pressedScale = 0.88f) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    showAccessoryDock = true
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(width = 12.dp, height = 2.dp)
                                    .clip(CircleShape)
                                    .background(if (hasOpticalOrGlow) OpenFilmColors.MeterAmber else OpenFilmColors.EngravedSilver)
                            )
                        }
                    }
                }
            }
        }

        // Front-Camera Flash C Colored Screen-Fill Overlay
        ui.frontScreenFlashColor?.let { hex ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .border(44.dp, Color(hex))
                    .background(Color(hex).copy(alpha = 0.35f))
            )
        }

        // Full-Screen Film Roll Contact Sheet + Lightbox Overlay + Gallery Import
        if (showFilmRoll && darkroomEditUri == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {}
            ) {
                FilmRollOverlay(
                    liveItems = filmRoll,
                    savedPhotos = savedGallery,
                    onDeletePhotos = viewModel::deleteSavedPhotos,
                    onRefreshRoll = viewModel::refreshSavedRoll,
                    onEditPhoto = { uri -> darkroomEditUri = uri },
                    onClose = { showFilmRoll = false },
                    onApplyEdit = viewModel::batchApplyDarkroom
                )
            }
        }

        // Full-Screen Liit-Style GPU Darkroom Editor Overlay (Ref 4!)
        darkroomEditUri?.let { editUri ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {}
            ) {
                DarkroomEditorOverlay(
                    sourceUri = editUri,
                    darkroomEngine = viewModel.darkroomEngine,
                    onImportCustomLut = viewModel::importCustomCubeLut,
                    onSaveBitmap = { bmp, tag -> viewModel.saveDarkroomEditedBitmap(bmp, tag, editUri) },
                    onSavedAndClose = {
                        darkroomEditUri = null
                        showFilmRoll = true
                        viewModel.refreshSavedRoll()
                    },
                    onClose = { darkroomEditUri = null },
                    loadCaptureTimestamp = viewModel::readCaptureTimestamp,
                    loadExportSource = viewModel::decodeDarkroomExportSource,
                    exportLongEdge = viewModel.darkroomExportLongEdge()
                )
            }
        }
    }

    if (showCameraShelf) {
        CameraShelfSheet(
            selected = ui.selectedCamera,
            accessories = normalizedAcc,
            onSelect = viewModel::selectCamera,
            onSetMistMode = viewModel::setMistMode,
            onSetFisheye = viewModel::setFisheye,
            onTogglePrism = viewModel::togglePrism,
            onCycleStar = viewModel::cycleStar,
            onToggleLightLeak = viewModel::toggleLightLeak,
            onToggleTimestamp = viewModel::toggleTimestamp,
            onToggleBorder = viewModel::toggleBorderEnabled,
            onOpenFullOptics = {
                showCameraShelf = false
                showAccessoryDock = true
            },
            onDismiss = { showCameraShelf = false },
            customLuts = customLuts,
            activeCustomLutPath = ui.customLutPath,
            onSelectCustomLut = viewModel::selectCustomLut,
            onDeleteCustomLut = viewModel::deleteCustomLut,
            onImportCustomLut = viewModel::importLutAsCameraLook
        )
    }

    if (showAccessoryDock) {
        AccessoryDockSheet(
            profile = ui.selectedCamera,
            accessories = normalizedAcc,
            onSetMistMode = viewModel::setMistMode,
            onSetGlowIntensity = viewModel::setGlowIntensity,
            onSetHalationBoost = viewModel::setHalationBoost,
            onSetDustIntensity = viewModel::setDustIntensity,
            onSetFisheye = viewModel::setFisheye,
            onTogglePrism = viewModel::togglePrism,
            onCycleStar = viewModel::cycleStar,
            onToggleNd = viewModel::toggleNd,
            onSetFlashGel = viewModel::setFlashGel,
            onToggleDoubleExp = viewModel::toggleDoubleExposure,
            onCycleDoubleExpBlend = viewModel::cycleDoubleExposureBlend,
            onToggleLightLeak = viewModel::toggleLightLeak,
            onToggleJitter = viewModel::toggleJitter,
            onToggleTimestamp = viewModel::toggleTimestamp,
            onToggleBorder = viewModel::toggleBorderEnabled,
            onResetAll = viewModel::resetAccessories,
            onDismiss = { showAccessoryDock = false }
        )
    }

    if (showDiagnostics) {
        DiagnosticsSheet(
            report = report,
            traces = traces,
            onExportBundle = viewModel::exportDiagnosticsFile,
            onResetCircuitBreakers = viewModel::resetCircuitBreakers,
            onDismiss = { showDiagnostics = false }
        )
    }
}

@Composable
private fun MinimalStripIcon(
    description: String,
    onClick: () -> Unit,
    content: @Composable () -> Unit
) {
    Box(
        modifier = Modifier
            .size(44.dp)
            .clip(CircleShape)
            .semantics {
                contentDescription = description
                role = Role.Button
            }
            .appleClickable(pressedScale = 0.86f, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

/** One on/off row in the camera's overflow settings menu. */
@Composable
private fun SettingToggleItem(label: String, on: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(
        text = {
            Text(
                if (on) "$label  ·  On" else "$label  ·  Off",
                style = MaterialTheme.typography.bodyMedium,
                color = if (on) OpenFilmColors.MeterAmber else OpenFilmColors.Ivory
            )
        },
        onClick = onClick
    )
}
