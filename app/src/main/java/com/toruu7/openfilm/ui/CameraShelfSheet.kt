package com.toruu7.openfilm.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.toruu7.openfilm.filmpack.AccessoryState
import com.toruu7.openfilm.filmpack.BuiltInCameraCatalog
import com.toruu7.openfilm.filmpack.CameraFamily
import com.toruu7.openfilm.filmpack.CameraProfile
import com.toruu7.openfilm.filmpack.FisheyeMode
import com.toruu7.openfilm.filmpack.MistMode
import com.toruu7.openfilm.ui.components.ChevronDownIcon
import com.toruu7.openfilm.ui.components.FisheyeGlyph
import com.toruu7.openfilm.ui.components.MiniatureCameraBody
import com.toruu7.openfilm.ui.components.MistGlowIcon
import com.toruu7.openfilm.ui.components.PrismGlyph
import com.toruu7.openfilm.ui.components.StarFilterGlyph
import com.toruu7.openfilm.ui.components.ToneSlidersIcon
import com.toruu7.openfilm.ui.theme.OpenFilmColors
import com.toruu7.openfilm.ui.theme.OpenFilmShapes
import com.toruu7.openfilm.ui.theme.appleClickable

/**
 * Dazz Cam-inspired obsidian Camera & Optical Lens Drawer (Ref 3 middle panel!):
 * - Pure black surface with borderless 4-column miniature camera grid
 * - Category pills (All · 35mm · Digital R · Glow & Mist · Instant · Half)
 * - Signature bottom circular glass lens & accessory rail (Mist, Fisheye, Prism, Star, Light Leak orb, Date 31)
 * - Centered circular chevron-down dismiss button
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun CameraShelfSheet(
    selected: CameraProfile,
    accessories: AccessoryState,
    onSelect: (CameraProfile) -> Unit,
    onSetMistMode: (MistMode) -> Unit,
    onSetFisheye: (FisheyeMode) -> Unit,
    onTogglePrism: () -> Unit,
    onCycleStar: () -> Unit,
    onToggleLightLeak: () -> Unit,
    onToggleTimestamp: () -> Unit,
    onToggleBorder: () -> Unit,
    onOpenFullOptics: () -> Unit,
    onDismiss: () -> Unit,
    customLuts: List<CustomLutEntry> = emptyList(),
    activeCustomLutPath: String? = null,
    onSelectCustomLut: (CustomLutEntry?) -> Unit = {},
    onDeleteCustomLut: (CustomLutEntry) -> Unit = {},
    onImportCustomLut: (Uri) -> Unit = {}
) {
    val haptic = LocalHapticFeedback.current
    var selectedFamily by remember { mutableStateOf<CameraFamily?>(null) }
    var lutPendingDelete by remember { mutableStateOf<CustomLutEntry?>(null) }
    val lutPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onImportCustomLut(uri)
    }

    val visibleCameras = remember(selectedFamily) {
        if (selectedFamily == null) {
            BuiltInCameraCatalog.cameras
        } else {
            BuiltInCameraCatalog.cameras.filter { it.family == selectedFamily }
        }
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = OpenFilmShapes.SheetTop,
        containerColor = OpenFilmColors.PureBlack,
        contentColor = OpenFilmColors.Ivory,
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(top = 12.dp, bottom = 6.dp)
                    .size(width = 36.dp, height = 4.dp)
                    .clip(CircleShape)
                    .background(OpenFilmColors.ActivePillFill)
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
        ) {
            // Header: Selected camera name + aspect badge + full optics button
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = selected.displayName,
                            style = MaterialTheme.typography.titleLarge,
                            color = OpenFilmColors.Ivory
                        )
                        Text(
                            text = "${selected.aspectRatio.label}${if (selected.defaultSaveDng) " · DNG" else ""}",
                            style = MaterialTheme.typography.labelSmall,
                            color = OpenFilmColors.MeterAmber
                        )
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = selected.tagline,
                        style = MaterialTheme.typography.bodySmall,
                        color = OpenFilmColors.EngravedSilver,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(OpenFilmColors.DeckSurface)
                        .appleClickable(pressedScale = 0.90f) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onOpenFullOptics()
                        },
                    contentAlignment = Alignment.Center
                ) {
                    ToneSlidersIcon(tint = OpenFilmColors.Ivory, size = 16.dp)
                }
            }

            Spacer(Modifier.height(14.dp))

            // Clean capsule family filters
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FamilyFilterTab("All", selectedFamily == null) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    selectedFamily = null
                }
                CameraFamily.entries.forEach { fam ->
                    val shortName = when (fam) {
                        CameraFamily.FILM_35MM -> "35mm"
                        CameraFamily.DIGITAL_RAW_R -> "Digital R"
                        CameraFamily.GLOW_DREAM -> "Glow & Mist"
                        CameraFamily.MEDIUM_INSTANT -> "Instant & 120"
                        CameraFamily.HALF_FRAME -> "Half"
                    }
                    FamilyFilterTab(shortName, selectedFamily == fam) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        selectedFamily = fam
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            // 4-Column Borderless Dazz-Style Camera Grid Directly on Pure Black (Ref 3 middle panel!)
            LazyVerticalGrid(
                columns = GridCells.Fixed(4),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp),
                contentPadding = PaddingValues(vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                items(visibleCameras, key = { it.id }) { cam ->
                    val isSelected = cam.id == selected.id
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(OpenFilmShapes.Tile)
                            .background(if (isSelected) OpenFilmColors.DeckSurface else Color.Transparent)
                            .appleClickable(pressedScale = 0.92f) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSelect(cam)
                                onDismiss()
                            }
                            .padding(vertical = 8.dp, horizontal = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        MiniatureCameraBody(
                            profile = cam,
                            modifier = Modifier.size(width = 58.dp, height = 42.dp)
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = cam.displayName,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isSelected) OpenFilmColors.MeterAmber else OpenFilmColors.Ivory,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            // Imported .cube looks: tap to shoot with one instead of the camera's own look, tap
            // again to go back; long-press to delete. "+ .cube" imports a new one.
            Text(
                text = "My LUTs",
                style = MaterialTheme.typography.labelMedium,
                color = OpenFilmColors.EngravedSilver
            )
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FamilyFilterTab("+ .cube", false) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    lutPicker.launch(arrayOf("*/*"))
                }
                customLuts.forEach { entry ->
                    val active = entry.path == activeCustomLutPath
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (active) OpenFilmColors.MeterAmber else OpenFilmColors.DeckSurface)
                            .combinedClickable(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSelectCustomLut(if (active) null else entry)
                                },
                                onLongClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    lutPendingDelete = entry
                                }
                            )
                            .padding(horizontal = 12.dp, vertical = 7.dp)
                    ) {
                        Text(
                            text = entry.name,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (active) OpenFilmColors.PureBlack else OpenFilmColors.Ivory,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            // Bottom Circular Lens & Accessory Rail: Apple tonal circles, zero artificial outline borders!
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Mist Glow Glass lenses
                CircularGlassOrb(
                    label = "Mist",
                    active = accessories.mistMode != MistMode.NONE,
                    ringTint = Color(0xFFFFC58A),
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        val next = when (accessories.mistMode) {
                            MistMode.NONE -> MistMode.BLACK_MIST_14
                            MistMode.BLACK_MIST_14 -> MistMode.BLACK_MIST_12
                            MistMode.BLACK_MIST_12 -> MistMode.WHITE_MIST
                            MistMode.WHITE_MIST -> MistMode.DREAM_GLOW
                            MistMode.DREAM_GLOW -> MistMode.NONE
                        }
                        onSetMistMode(next)
                    }
                ) { tint -> MistGlowIcon(tint = tint, size = 20.dp) }

                CircularGlassOrb(
                    label = "Fish F",
                    active = accessories.fisheye == FisheyeMode.FULL_CIRCLE,
                    ringTint = Color(0xFF9E7BFF),
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSetFisheye(if (accessories.fisheye == FisheyeMode.FULL_CIRCLE) FisheyeMode.NONE else FisheyeMode.FULL_CIRCLE)
                    }
                ) { tint -> FisheyeGlyph(fullCircle = true, tint = tint, size = 19.dp) }

                CircularGlassOrb(
                    label = "Fish W",
                    active = accessories.fisheye == FisheyeMode.WIDE_FULL,
                    ringTint = Color(0xFF5AC8FA),
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSetFisheye(if (accessories.fisheye == FisheyeMode.WIDE_FULL) FisheyeMode.NONE else FisheyeMode.WIDE_FULL)
                    }
                ) { tint -> FisheyeGlyph(fullCircle = false, tint = tint, size = 19.dp) }

                CircularGlassOrb(
                    label = "Prism",
                    active = accessories.prismEnabled,
                    ringTint = Color(0xFF64D2FF),
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onTogglePrism()
                    }
                ) { tint -> PrismGlyph(tint = tint, size = 19.dp) }

                CircularGlassOrb(
                    label = if (accessories.starEnabled) "Star ${accessories.starRays}" else "Star",
                    active = accessories.starEnabled,
                    ringTint = Color(0xFFFFD60A),
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onCycleStar()
                    }
                ) { tint -> StarFilterGlyph(rays = accessories.starRays, tint = tint, size = 19.dp) }

                // Subtle divider dot matching Ref 3
                Box(
                    modifier = Modifier
                        .padding(bottom = 16.dp)
                        .size(4.dp)
                        .clip(CircleShape)
                        .background(OpenFilmColors.DimMarking)
                )

                // Warm Glowing Light Leak Orb (clean radial glow, zero outline stroke)
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.appleClickable(pressedScale = 0.90f) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onToggleLightLeak()
                    }
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(
                                if (accessories.lightLeakEnabled) {
                                    Brush.radialGradient(listOf(Color(0xFFFF8826), Color(0xFFB33B0A), Color(0xFF2B1006)))
                                } else {
                                    Brush.radialGradient(listOf(Color(0xFF28282C), Color(0xFF1A1A1D)))
                                }
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (accessories.lightLeakEnabled) "10" else "0",
                            style = MaterialTheme.typography.labelMedium,
                            color = OpenFilmColors.Ivory
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Leak",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (accessories.lightLeakEnabled) OpenFilmColors.MeterAmber else OpenFilmColors.DimMarking
                    )
                }

                // Vintage Date Stamp Circle "31"
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.appleClickable(pressedScale = 0.90f) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onToggleTimestamp()
                    }
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(if (accessories.timestampEnabled) OpenFilmColors.MeterAmber else OpenFilmColors.DeckSurface),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "31",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (accessories.timestampEnabled) OpenFilmColors.PureBlack else OpenFilmColors.EngravedSilver
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Date",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (accessories.timestampEnabled) OpenFilmColors.MeterAmber else OpenFilmColors.DimMarking
                    )
                }

                // Polaroid / 135 Filmstrip Frame On/Off Toggle Orb
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.appleClickable(pressedScale = 0.90f) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onToggleBorder()
                    }
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(if (accessories.borderEnabled) OpenFilmColors.MeterAmber else OpenFilmColors.DeckSurface),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(width = 16.dp, height = 20.dp)
                                .clip(androidx.compose.foundation.shape.RoundedCornerShape(3.dp))
                                .background(
                                    if (accessories.borderEnabled) OpenFilmColors.PureBlack.copy(alpha = 0.82f)
                                    else OpenFilmColors.EngravedSilver.copy(alpha = 0.45f)
                                )
                                .padding(top = 2.5.dp, start = 2.5.dp, end = 2.5.dp, bottom = 5.5.dp)
                                .background(
                                    if (accessories.borderEnabled) OpenFilmColors.MeterAmber
                                    else OpenFilmColors.DeckSurface
                                )
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = if (accessories.borderEnabled) "Frame" else "No Frame",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (accessories.borderEnabled) OpenFilmColors.MeterAmber else OpenFilmColors.DimMarking
                    )
                }
            }

            Spacer(Modifier.height(14.dp))

            // Centered Circular Down-Chevron Dismiss Button
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(OpenFilmColors.DeckSurface)
                        .appleClickable(pressedScale = 0.90f, onClick = onDismiss),
                    contentAlignment = Alignment.Center
                ) {
                    ChevronDownIcon(tint = OpenFilmColors.Ivory, size = 18.dp)
                }
            }
        }
    }

    lutPendingDelete?.let { entry ->
        AlertDialog(
            onDismissRequest = { lutPendingDelete = null },
            title = { Text("Delete ${entry.name}?") },
            text = { Text("The LUT file is removed from Bromide. Photos already taken with it are not affected.") },
            confirmButton = {
                TextButton(onClick = {
                    onDeleteCustomLut(entry)
                    lutPendingDelete = null
                }) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { lutPendingDelete = null }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun CircularGlassOrb(
    label: String,
    active: Boolean,
    ringTint: Color,
    onClick: () -> Unit,
    icon: @Composable (Color) -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.appleClickable(pressedScale = 0.90f, onClick = onClick)
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(
                    Brush.radialGradient(
                        if (active) listOf(ringTint.copy(alpha = 0.34f), ringTint.copy(alpha = 0.14f))
                        else listOf(Color(0xFF28282C), Color(0xFF1A1A1D))
                    )
                ),
            contentAlignment = Alignment.Center
        ) {
            icon(if (active) ringTint else OpenFilmColors.Ivory)
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (active) OpenFilmColors.MeterAmber else OpenFilmColors.DimMarking
        )
    }
}

@Composable
private fun FamilyFilterTab(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val bg by animateColorAsState(
        targetValue = if (selected) OpenFilmColors.Ivory else OpenFilmColors.DeckSurface,
        label = "famTabBg"
    )
    val fg by animateColorAsState(
        targetValue = if (selected) OpenFilmColors.PureBlack else OpenFilmColors.EngravedSilver,
        label = "famTabFg"
    )
    Surface(
        shape = CircleShape,
        color = bg,
        modifier = Modifier
            .height(32.dp)
            .appleClickable(pressedScale = 0.94f, onClick = onClick)
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 13.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = fg
            )
        }
    }
}
