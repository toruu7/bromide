package com.toruu7.openfilm.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.toruu7.openfilm.filmpack.AccessoryState
import com.toruu7.openfilm.filmpack.CameraProfile
import com.toruu7.openfilm.filmpack.FisheyeMode
import com.toruu7.openfilm.filmpack.FlashGelColor
import com.toruu7.openfilm.filmpack.MistMode
import com.toruu7.openfilm.filmpack.ShootingMode
import com.toruu7.openfilm.ui.components.ApplePrecisionSlider
import com.toruu7.openfilm.ui.components.DoubleExposureIcon
import com.toruu7.openfilm.ui.components.FisheyeGlyph
import com.toruu7.openfilm.ui.components.MistGlowIcon
import com.toruu7.openfilm.ui.components.PrismGlyph
import com.toruu7.openfilm.ui.components.StarFilterGlyph
import com.toruu7.openfilm.ui.theme.OpenFilmColors
import com.toruu7.openfilm.ui.theme.OpenFilmShapes
import com.toruu7.openfilm.ui.theme.appleClickable
import kotlin.math.roundToInt

/**
 * Apple-styled rounded Filters & Optics bottom sheet combining Liit-grade Glow / Pro-Mist / Halation / Dust
 * with mountable optical lenses (Fisheye, Prism, Star, Flash C Gels, Double Exposure, Date Stamp).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AccessoryDockSheet(
    profile: CameraProfile,
    accessories: AccessoryState,
    onSetMistMode: (MistMode) -> Unit,
    onSetGlowIntensity: (Float) -> Unit,
    onSetHalationBoost: (Float) -> Unit,
    onSetDustIntensity: (Float) -> Unit,
    onSetFisheye: (FisheyeMode) -> Unit,
    onTogglePrism: () -> Unit,
    onCycleStar: () -> Unit,
    onToggleNd: () -> Unit,
    onSetFlashGel: (FlashGelColor) -> Unit,
    onToggleDoubleExp: () -> Unit,
    onCycleDoubleExpBlend: () -> Unit,
    onToggleLightLeak: () -> Unit,
    onToggleJitter: () -> Unit,
    onToggleTimestamp: () -> Unit,
    onToggleBorder: () -> Unit,
    onResetAll: () -> Unit,
    onDismiss: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val halfFrameLock = profile.shootingMode == ShootingMode.HALF_FRAME_DIPTYCH
    var activeTab by remember { mutableIntStateOf(0) } // 0 = Glow & Mist, 1 = Optics & Film

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = OpenFilmShapes.SheetTop,
        containerColor = OpenFilmColors.DeckSurface,
        contentColor = OpenFilmColors.Ivory,
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(top = 12.dp, bottom = 8.dp)
                    .size(width = 36.dp, height = 5.dp)
                    .clip(CircleShape)
                    .background(OpenFilmColors.ActivePillFill)
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(start = 18.dp, end = 18.dp, bottom = 44.dp)
        ) {
            // Sheet Title + Reset Pill
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Filters & Optics",
                    style = MaterialTheme.typography.titleLarge,
                    color = OpenFilmColors.Ivory
                )
                if (accessories.hasOpticalOrGlowFilter()) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(OpenFilmColors.ElevatedCapsule)
                            .border(0.75.dp, OpenFilmColors.SubtleRim, CircleShape)
                            .appleClickable(pressedScale = 0.93f) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onResetAll()
                            }
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text("Reset", style = MaterialTheme.typography.labelMedium, color = OpenFilmColors.MeterAmber)
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            // Apple Segmented Pill Switcher: Glow & Mist | Optics & Film
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(CircleShape)
                    .background(OpenFilmColors.RecessedWell)
                    .border(0.75.dp, OpenFilmColors.SubtleRim, CircleShape)
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                SheetSegmentButton(
                    label = "Glow & Mist",
                    selected = activeTab == 0,
                    hasIndicator = accessories.mistMode != MistMode.NONE || accessories.halationBoost > 0.05f || accessories.dustScratchesIntensity > 0.05f,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        activeTab = 0
                    }
                )
                SheetSegmentButton(
                    label = "Optics & Film",
                    selected = activeTab == 1,
                    hasIndicator = accessories.fisheye != FisheyeMode.NONE || accessories.prismEnabled || accessories.starEnabled || accessories.flashGel != FlashGelColor.NONE || accessories.lightLeakEnabled || accessories.ndEnabled,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        activeTab = 1
                    }
                )
            }

            Spacer(Modifier.height(18.dp))

            if (activeTab == 0) {
                // --- LIIT-STYLE IN-CAMERA OPTICAL GLOW & PRO-MIST FILTERS ---
                Text("Diffusion Glass", style = MaterialTheme.typography.labelMedium, color = OpenFilmColors.EngravedSilver)
                Spacer(Modifier.height(10.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    MistMode.entries.forEach { mode ->
                        val selected = accessories.mistMode == mode
                        val tileBg by animateColorAsState(
                            targetValue = if (selected) OpenFilmColors.MeterAmber.copy(alpha = 0.16f) else OpenFilmColors.ElevatedCapsule,
                            label = "mistTileBg"
                        )
                        val borderCol by animateColorAsState(
                            targetValue = if (selected) OpenFilmColors.MeterAmber else OpenFilmColors.SubtleRim,
                            label = "mistTileBorder"
                        )
                        Column(
                            modifier = Modifier
                                .width(84.dp)
                                .clip(OpenFilmShapes.Card)
                                .background(tileBg)
                                .border(if (selected) 1.3.dp else 0.75.dp, borderCol, OpenFilmShapes.Card)
                                .appleClickable(pressedScale = 0.94f) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSetMistMode(mode)
                                }
                                .padding(vertical = 12.dp, horizontal = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            MistGlowIcon(
                                tint = when {
                                    mode == MistMode.NONE && !selected -> OpenFilmColors.DimMarking
                                    selected -> OpenFilmColors.MeterAmber
                                    mode == MistMode.WHITE_MIST -> OpenFilmColors.Ivory
                                    mode == MistMode.DREAM_GLOW -> Color(0xFFFFC5A8)
                                    else -> OpenFilmColors.EngravedSilver
                                },
                                size = 24.dp
                            )
                            Spacer(Modifier.height(7.dp))
                            Text(
                                text = if (mode == MistMode.NONE) "Off" else mode.shortBadge,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (selected) OpenFilmColors.MeterAmber else OpenFilmColors.Ivory,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                Spacer(Modifier.height(18.dp))

                ApplePrecisionSlider(
                    label = "Glow Strength",
                    value = if (accessories.mistMode == MistMode.NONE) 0f else accessories.glowIntensity,
                    valueRange = 0f..1f,
                    defaultValue = 0f,
                    valueFormatter = { "${(it * 100f).roundToInt()}%" },
                    onValueChange = { v ->
                        if (v > 0.02f && accessories.mistMode == MistMode.NONE) {
                            onSetMistMode(MistMode.BLACK_MIST_14)
                        } else if (v <= 0.01f && accessories.mistMode != MistMode.NONE) {
                            onSetMistMode(MistMode.NONE)
                        }
                        onSetGlowIntensity(v)
                    }
                )

                Spacer(Modifier.height(8.dp))

                ApplePrecisionSlider(
                    label = "Cine Halation Boost",
                    value = accessories.halationBoost,
                    valueRange = 0f..1.1f,
                    defaultValue = 0f,
                    valueFormatter = { "${(it / 1.1f * 100f).roundToInt()}%" },
                    onValueChange = onSetHalationBoost
                )

                Spacer(Modifier.height(8.dp))

                ApplePrecisionSlider(
                    label = "Analog Dust & Scratches",
                    value = accessories.dustScratchesIntensity,
                    valueRange = 0f..1f,
                    defaultValue = 0f,
                    valueFormatter = { "${(it * 100f).roundToInt()}%" },
                    onValueChange = onSetDustIntensity
                )
            } else {
                // --- MOUNTABLE OPTICAL LENSES, FLASH GELS & FILM CHAMBER ---
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OpticTile(
                        label = "Fisheye F",
                        active = accessories.fisheye == FisheyeMode.FULL_CIRCLE,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSetFisheye(if (accessories.fisheye == FisheyeMode.FULL_CIRCLE) FisheyeMode.NONE else FisheyeMode.FULL_CIRCLE)
                        }
                    ) { tint -> FisheyeGlyph(fullCircle = true, tint = tint) }

                    OpticTile(
                        label = "Fisheye W",
                        active = accessories.fisheye == FisheyeMode.WIDE_FULL,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSetFisheye(if (accessories.fisheye == FisheyeMode.WIDE_FULL) FisheyeMode.NONE else FisheyeMode.WIDE_FULL)
                        }
                    ) { tint -> FisheyeGlyph(fullCircle = false, tint = tint) }

                    OpticTile(
                        label = "Prism",
                        active = accessories.prismEnabled,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onTogglePrism()
                        }
                    ) { tint -> PrismGlyph(tint = tint) }

                    OpticTile(
                        label = if (accessories.starEnabled) "Star ${accessories.starRays}" else "Star",
                        active = accessories.starEnabled,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onCycleStar()
                        }
                    ) { tint -> StarFilterGlyph(rays = accessories.starRays, tint = tint) }
                }

                Spacer(Modifier.height(18.dp))

                Text("Flash Color Gel", style = MaterialTheme.typography.labelMedium, color = OpenFilmColors.EngravedSilver)
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FlashGelColor.entries.forEach { gel ->
                        val selected = accessories.flashGel == gel
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .weight(1f)
                                .clip(OpenFilmShapes.Tile)
                                .appleClickable(pressedScale = 0.92f) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSetFlashGel(gel)
                                }
                                .padding(vertical = 6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (gel == FlashGelColor.NONE) OpenFilmColors.ElevatedCapsule
                                        else Color(gel.argbHex)
                                    )
                                    .border(
                                        width = if (selected) 2.2.dp else 1.dp,
                                        color = if (selected) OpenFilmColors.Ivory else OpenFilmColors.SubtleRim,
                                        shape = CircleShape
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                if (gel == FlashGelColor.NONE) {
                                    Text("—", style = MaterialTheme.typography.labelMedium, color = OpenFilmColors.EngravedSilver)
                                }
                            }
                            Spacer(Modifier.height(5.dp))
                            Text(
                                text = gel.label.replace(" Gel", ""),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (selected) OpenFilmColors.Ivory else OpenFilmColors.DimMarking,
                                maxLines = 1
                            )
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))

                Text("Film & Exposure", style = MaterialTheme.typography.labelMedium, color = OpenFilmColors.EngravedSilver)
                Spacer(Modifier.height(10.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AccessoryTogglePill(
                        label = "ND -1.5 EV",
                        active = accessories.ndEnabled,
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onToggleNd()
                        }
                    )
                    AccessoryTogglePill(
                        label = if (halfFrameLock) "Double Exp (off)" else "Double Exposure",
                        active = accessories.doubleExposureEnabled,
                        enabled = !halfFrameLock,
                        leading = { tint -> DoubleExposureIcon(tint = tint, size = 16.dp) },
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onToggleDoubleExp()
                        }
                    )
                    if (accessories.doubleExposureEnabled) {
                        AccessoryTogglePill(
                            label = "Blend: ${accessories.doubleExposureBlend.name.lowercase().replaceFirstChar { it.uppercase() }}",
                            active = true,
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onCycleDoubleExpBlend()
                            }
                        )
                    }
                    AccessoryTogglePill(
                        label = "Light Leaks",
                        active = accessories.lightLeakEnabled,
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onToggleLightLeak()
                        }
                    )
                    AccessoryTogglePill(
                        label = "Gate Jitter",
                        active = accessories.jitterEnabled,
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onToggleJitter()
                        }
                    )
                    AccessoryTogglePill(
                        label = "Date Stamp",
                        active = accessories.timestampEnabled,
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onToggleTimestamp()
                        }
                    )
                    AccessoryTogglePill(
                        label = if (accessories.borderEnabled) "Polaroid / Film Frame: On" else "Polaroid / Film Frame: Off",
                        active = accessories.borderEnabled,
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onToggleBorder()
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun SheetSegmentButton(
    label: String,
    selected: Boolean,
    hasIndicator: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val bg by animateColorAsState(
        targetValue = if (selected) OpenFilmColors.ActivePillFill else Color.Transparent,
        label = "sheetSegBg"
    )
    Box(
        modifier = modifier
            .height(36.dp)
            .clip(CircleShape)
            .background(bg)
            .appleClickable(pressedScale = 0.96f, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = if (selected) OpenFilmColors.Ivory else OpenFilmColors.EngravedSilver
            )
            if (hasIndicator) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(OpenFilmColors.MeterAmber)
                )
            }
        }
    }
}

@Composable
private fun OpticTile(
    label: String,
    active: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    icon: @Composable (Color) -> Unit
) {
    val tint = if (active) OpenFilmColors.MeterAmber else OpenFilmColors.Ivory
    Surface(
        shape = OpenFilmShapes.Card,
        color = if (active) OpenFilmColors.MeterAmber.copy(alpha = 0.16f) else OpenFilmColors.ElevatedCapsule,
        border = BorderStroke(if (active) 1.25.dp else 0.75.dp, if (active) OpenFilmColors.MeterAmber else OpenFilmColors.SubtleRim),
        modifier = modifier
            .height(72.dp)
            .appleClickable(pressedScale = 0.94f, onClick = onClick)
    ) {
        Column(
            modifier = Modifier.padding(6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            icon(tint)
            Spacer(Modifier.height(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = if (active) OpenFilmColors.MeterAmber else OpenFilmColors.EngravedSilver,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun AccessoryTogglePill(
    label: String,
    active: Boolean,
    enabled: Boolean = true,
    leading: (@Composable (Color) -> Unit)? = null,
    onClick: () -> Unit
) {
    val fg = when {
        !enabled -> OpenFilmColors.DimMarking
        active -> OpenFilmColors.MeterAmber
        else -> OpenFilmColors.Ivory
    }
    Surface(
        shape = CircleShape,
        color = when {
            !enabled -> OpenFilmColors.RecessedWell.copy(alpha = 0.5f)
            active -> OpenFilmColors.MeterAmber.copy(alpha = 0.16f)
            else -> OpenFilmColors.ElevatedCapsule
        },
        border = BorderStroke(if (active) 1.25.dp else 0.75.dp, if (active) OpenFilmColors.MeterAmber else OpenFilmColors.SubtleRim),
        modifier = Modifier
            .height(42.dp)
            .appleClickable(enabled = enabled, pressedScale = 0.94f, onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (leading != null) {
                leading(fg)
                Spacer(Modifier.width(6.dp))
            }
            Text(text = label, style = MaterialTheme.typography.labelMedium, color = fg)
        }
    }
}
