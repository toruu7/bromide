package com.toruu7.openfilm.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.toruu7.openfilm.contract.ManualExposure
import com.toruu7.openfilm.ui.DialMode
import com.toruu7.openfilm.ui.ManualExposureStops
import com.toruu7.openfilm.ui.theme.OpenFilmColors
import com.toruu7.openfilm.ui.theme.OpenFilmMotion
import com.toruu7.openfilm.ui.theme.appleClickable
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Apple-inspired rounded tactile rotary EV / WB instrument dial.
 * Tracks horizontal finger drag 1:1 with discrete haptic tick detents and tap-to-reset.
 */
@Composable
fun PrecisionInstrumentDial(
    dialMode: DialMode,
    evBias: Float,
    wbKelvin: Int?,
    onModeChange: (DialMode) -> Unit,
    onEvChange: (Float) -> Unit,
    onWbChange: (Int?) -> Unit,
    modifier: Modifier = Modifier,
    manual: ManualDialState? = null,
    onShutterChange: (Long) -> Unit = {},
    onIsoChange: (Int) -> Unit = {},
    onManualReset: () -> Unit = {}
) {
    val haptic = LocalHapticFeedback.current
    // Shutter / ISO tabs only exist on lenses with manual sensor control
    val mode = if (manual == null && (dialMode == DialMode.SHUTTER || dialMode == DialMode.ISO)) DialMode.EXPOSURE else dialMode
    val manualStopCount = when (mode) {
        DialMode.SHUTTER -> manual?.shutterStopsNs?.size ?: 0
        DialMode.ISO -> manual?.isoStops?.size ?: 0
        else -> 0
    }
    val manualIndex = when (mode) {
        DialMode.SHUTTER -> manual?.shutterIndex() ?: 0
        DialMode.ISO -> manual?.isoIndex() ?: 0
        else -> 0
    }
    var dragAccumEv by remember(evBias) { mutableFloatStateOf(evBias) }
    var dragAccumWb by remember(wbKelvin) { mutableFloatStateOf((wbKelvin ?: 5500).toFloat()) }
    var dragAccumIdx by remember(mode, manualIndex) { mutableFloatStateOf(manualIndex.toFloat()) }
    var lastHapticNotch by remember { mutableIntStateOf(0) }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Apple-style full-pill segmented EV / WB toggle: pure tonal well, zero outline stroke
        Row(
            modifier = Modifier
                .clip(CircleShape)
                .background(OpenFilmColors.RecessedWell)
                .padding(3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            DialModeTab(
                label = "EV",
                selected = mode == DialMode.EXPOSURE,
                hasNonDefault = abs(evBias) > 0.05f,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onModeChange(DialMode.EXPOSURE)
                }
            )
            DialModeTab(
                label = "WB",
                selected = mode == DialMode.TEMPERATURE,
                hasNonDefault = wbKelvin != null,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onModeChange(DialMode.TEMPERATURE)
                }
            )
            if (manual != null) {
                DialModeTab(
                    label = "S",
                    selected = mode == DialMode.SHUTTER,
                    hasNonDefault = manual.active != null,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onModeChange(DialMode.SHUTTER)
                    }
                )
                DialModeTab(
                    label = "ISO",
                    selected = mode == DialMode.ISO,
                    hasNonDefault = manual.active != null,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onModeChange(DialMode.ISO)
                    }
                )
            }
        }

        // Precision Knurled Tick Ruler inside continuous rounded capsule
        Box(
            modifier = Modifier
                .weight(1f)
                .height(38.dp)
                .clip(CircleShape)
                .background(OpenFilmColors.DeckSurface)
                .pointerInput(mode, manualIndex, manualStopCount) {
                    detectHorizontalDragGestures(
                        onDragStart = {
                            dragAccumEv = evBias
                            dragAccumWb = (wbKelvin ?: 5500).toFloat()
                            dragAccumIdx = manualIndex.toFloat()
                            lastHapticNotch = when (mode) {
                                DialMode.EXPOSURE -> (evBias * 5f).roundToInt()
                                DialMode.TEMPERATURE -> ((wbKelvin ?: 5500) / 250)
                                else -> manualIndex
                            }
                        },
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            val pxPerUnit = size.width.coerceAtLeast(120).toFloat()
                            if ((mode == DialMode.SHUTTER || mode == DialMode.ISO) && manual != null && manualStopCount > 0) {
                                // Drag right = brighter, like the EV dial: longer shutter / higher ISO
                                dragAccumIdx = (dragAccumIdx + (dragAmount / pxPerUnit) * 14f)
                                    .coerceIn(0f, (manualStopCount - 1).toFloat())
                                val idx = dragAccumIdx.roundToInt()
                                if (idx != lastHapticNotch) {
                                    lastHapticNotch = idx
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    if (mode == DialMode.SHUTTER) onShutterChange(manual.shutterStopsNs[idx])
                                    else onIsoChange(manual.isoStops[idx])
                                }
                            } else if (mode == DialMode.EXPOSURE) {
                                dragAccumEv = (dragAccumEv + (dragAmount / pxPerUnit) * 3.4f).coerceIn(-2.0f, 2.0f)
                                val snapped = (dragAccumEv * 10f).roundToInt() / 10f
                                val notch = (snapped * 5f).roundToInt()
                                if (notch != lastHapticNotch) {
                                    lastHapticNotch = notch
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                                onEvChange(snapped)
                            } else {
                                dragAccumWb = (dragAccumWb + (dragAmount / pxPerUnit) * 4200f).coerceIn(2600f, 7800f)
                                val snappedK = ((dragAccumWb / 100f).roundToInt() * 100).coerceIn(2600, 7800)
                                val notch = snappedK / 250
                                if (notch != lastHapticNotch) {
                                    lastHapticNotch = notch
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                                onWbChange(snappedK)
                            }
                        }
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                val cx = w * 0.5f
                val normalizedOffset = when (mode) {
                    DialMode.EXPOSURE -> evBias / 2.0f
                    DialMode.TEMPERATURE -> ((wbKelvin ?: 5500) - 5500f) / 2600f
                    else -> {
                        val half = ((manualStopCount - 1) / 2f).coerceAtLeast(1f)
                        (manualIndex - half) / half
                    }
                }

                val tickSpacing = w / 22f
                val shiftPx = -normalizedOffset * (tickSpacing * 9f)
                for (i in -18..18) {
                    val x = cx + i * tickSpacing + shiftPx
                    if (x < 10f || x > w - 10f) continue
                    val distFrac = (abs(x - cx) / (w * 0.48f)).coerceIn(0f, 1f)
                    val alpha = (1f - distFrac * distFrac).coerceIn(0.08f, 1f)
                    val isMajor = (i % 3 == 0)
                    val tickH = if (isMajor) h * 0.42f else h * 0.22f
                    val color = if (i == 0) OpenFilmColors.Ivory.copy(alpha = alpha)
                    else OpenFilmColors.EngravedSilver.copy(alpha = alpha * 0.72f)
                    drawLine(
                        color = color,
                        start = Offset(x, h * 0.5f - tickH * 0.5f),
                        end = Offset(x, h * 0.5f + tickH * 0.5f),
                        strokeWidth = if (isMajor) 2.2f else 1.3f,
                        cap = StrokeCap.Round
                    )
                }

                // Fixed center amber index needle
                drawLine(
                    color = OpenFilmColors.MeterAmber,
                    start = Offset(cx, h * 0.16f),
                    end = Offset(cx, h * 0.84f),
                    strokeWidth = 2.6f,
                    cap = StrokeCap.Round
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.horizontalGradient(
                            0.0f to OpenFilmColors.DeckSurface,
                            0.14f to Color.Transparent,
                            0.86f to Color.Transparent,
                            1.0f to OpenFilmColors.DeckSurface
                        )
                    )
            )
        }

        // Tabular Live Value Pill: tap to reset to 0.0 / AUTO
        val readout = when (mode) {
            DialMode.EXPOSURE ->
                if (abs(evBias) < 0.05f) "0.0" else "${if (evBias > 0) "+" else ""}${"%.1f".format(evBias)}"
            DialMode.TEMPERATURE -> wbKelvin?.let { "${it}K" } ?: "AUTO"
            DialMode.SHUTTER -> manual?.active?.let { ManualExposureStops.formatShutter(it.exposureTimeNs) } ?: "AUTO"
            DialMode.ISO -> manual?.active?.iso?.toString() ?: "AUTO"
        }
        val isModified = when (mode) {
            DialMode.EXPOSURE -> abs(evBias) > 0.05f
            DialMode.TEMPERATURE -> wbKelvin != null
            else -> manual?.active != null
        }
        val pillBg by animateColorAsState(
            targetValue = if (isModified) OpenFilmColors.MeterAmber.copy(alpha = 0.18f) else OpenFilmColors.RecessedWell,
            label = "evReadoutBg"
        )
        val pillFg by animateColorAsState(
            targetValue = if (isModified) OpenFilmColors.MeterAmber else OpenFilmColors.EngravedSilver,
            label = "evReadoutFg"
        )

        Box(
            modifier = Modifier
                .width(58.dp)
                .height(36.dp)
                .clip(CircleShape)
                .background(pillBg)
                .appleClickable(pressedScale = 0.92f) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    when (mode) {
                        DialMode.EXPOSURE -> onEvChange(0f)
                        DialMode.TEMPERATURE -> onWbChange(null)
                        else -> onManualReset()
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = readout,
                style = MaterialTheme.typography.labelMedium,
                color = pillFg,
                textAlign = TextAlign.Center,
                maxLines = 1
            )
        }
    }
}

/** Shutter / ISO scales and values for the dial's manual exposure tabs. */
data class ManualDialState(
    val shutterStopsNs: List<Long>,
    val isoStops: List<Int>,
    /** The manual exposure in force, or null while auto-exposure runs. */
    val active: ManualExposure?,
    /** What auto-exposure is using right now; positions the scales while in auto. */
    val metered: ManualExposure?
) {
    private val reference: ManualExposure? get() = active ?: metered
    fun shutterIndex(): Int = reference?.let { ManualExposureStops.nearestIndex(shutterStopsNs, it.exposureTimeNs.toDouble()) }
        ?: (shutterStopsNs.size / 2)
    fun isoIndex(): Int = reference?.let { ManualExposureStops.nearestIndex(isoStops, it.iso.toDouble()) }
        ?: (isoStops.size / 2)
}

@Composable
private fun DialModeTab(
    label: String,
    selected: Boolean,
    hasNonDefault: Boolean,
    onClick: () -> Unit
) {
    val bg by animateColorAsState(
        targetValue = if (selected) OpenFilmColors.ActivePillFill else Color.Transparent,
        label = "dialTabBg"
    )
    val fg by animateColorAsState(
        targetValue = when {
            selected -> OpenFilmColors.Ivory
            hasNonDefault -> OpenFilmColors.MeterAmber
            else -> OpenFilmColors.DimMarking
        },
        label = "dialTabFg"
    )
    Box(
        modifier = Modifier
            .height(30.dp)
            .clip(CircleShape)
            .background(bg)
            .appleClickable(pressedScale = 0.94f, onClick = onClick)
            .padding(horizontal = 11.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = fg
        )
    }
}

/**
 * Apple Photos / Liit-grade 1:1 precision scrub slider.
 * Supports unipolar (0..1) and bipolar (-1..+1) ranges with magnetic center-zero haptic detent,
 * spring-expanding thumb on grab, and tap-readout-to-reset.
 */
@Composable
fun ApplePrecisionSlider(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    defaultValue: Float = 0f,
    valueFormatter: (Float) -> String = { "${(it * 100f).roundToInt()}" },
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    var isDragging by remember { mutableStateOf(false) }
    var lastDetentBucket by remember { mutableIntStateOf(Int.MIN_VALUE) }

    val minV = valueRange.start
    val maxV = valueRange.endInclusive
    val span = (maxV - minV).coerceAtLeast(1e-4f)
    val norm = ((value - minV) / span).coerceIn(0f, 1f)
    val defaultNorm = ((defaultValue - minV) / span).coerceIn(0f, 1f)
    val isModified = abs(value - defaultValue) > span * 0.01f

    val thumbScale by animateFloatAsState(
        targetValue = if (isDragging) 1.18f else 1.0f,
        animationSpec = OpenFilmMotion.snappySpring(),
        label = "sliderThumbScale"
    )

    fun updateFromFraction(frac: Float) {
        val clamped = frac.coerceIn(0f, 1f)
        var next = minV + clamped * span
        // Subtle magnetic snap to center/default when passing right over it
        if (abs(next - defaultValue) < span * 0.025f) {
            next = defaultValue
        }
        val bucket = (clamped * 24f).roundToInt()
        if (bucket != lastDetentBucket) {
            lastDetentBucket = bucket
            if (next == defaultValue && abs(value - defaultValue) > 1e-4f) {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            } else {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }
        }
        onValueChange(next)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = if (isModified) OpenFilmColors.Ivory else OpenFilmColors.EngravedSilver
            )
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(if (isModified) OpenFilmColors.MeterAmber.copy(alpha = 0.16f) else OpenFilmColors.RecessedWell)
                    .appleClickable(pressedScale = 0.92f) {
                        if (isModified) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onValueChange(defaultValue)
                        }
                    }
                    .padding(horizontal = 10.dp, vertical = 3.dp)
            ) {
                Text(
                    text = valueFormatter(value),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (isModified) OpenFilmColors.MeterAmber else OpenFilmColors.EngravedSilver
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp)
                .pointerInput(minV, maxV, defaultValue) {
                    // Single unified press-and-scrub gesture: immediate jump on touch-down + 1:1 drag with zero arena fights!
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        isDragging = true
                        val pad = 12.dp.toPx()
                        val usable = (size.width - pad * 2f).coerceAtLeast(1f)
                        updateFromFraction((down.position.x - pad) / usable)
                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (change.changedToUpIgnoreConsumed() || !change.pressed) {
                                    change.consume()
                                    break
                                }
                                change.consume()
                                updateFromFraction((change.position.x - pad) / usable)
                            }
                        } finally {
                            isDragging = false
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val pad = 12.dp.toPx()
                val trackW = (size.width - pad * 2f).coerceAtLeast(1f)
                val cy = size.height * 0.5f
                val trackH = 4.dp.toPx()
                val thumbX = pad + norm * trackW
                val anchorX = pad + defaultNorm * trackW

                // Base recessed track
                drawRoundRect(
                    color = OpenFilmColors.Hairline,
                    topLeft = Offset(pad, cy - trackH * 0.5f),
                    size = Size(trackW, trackH),
                    cornerRadius = CornerRadius(trackH * 0.5f)
                )

                // Active amber segment from default anchor to current thumb
                val segL = minOf(anchorX, thumbX)
                val segW = abs(thumbX - anchorX)
                if (segW > 1f) {
                    drawRoundRect(
                        color = OpenFilmColors.MeterAmber,
                        topLeft = Offset(segL, cy - trackH * 0.5f),
                        size = Size(segW, trackH),
                        cornerRadius = CornerRadius(trackH * 0.5f)
                    )
                }

                // Subtle center-zero tick mark for bipolar sliders
                if (defaultNorm > 0.05f && defaultNorm < 0.95f) {
                    drawCircle(
                        color = OpenFilmColors.EngravedSilver.copy(alpha = 0.65f),
                        radius = 2.dp.toPx(),
                        center = Offset(anchorX, cy)
                    )
                }

                // Apple crisp white circular thumb with subtle dark rim
                val r = 10.dp.toPx() * thumbScale
                drawCircle(
                    color = Color.Black.copy(alpha = 0.45f),
                    radius = r + 1.5.dp.toPx(),
                    center = Offset(thumbX, cy + 1.dp.toPx())
                )
                drawCircle(
                    color = OpenFilmColors.Ivory,
                    radius = r,
                    center = Offset(thumbX, cy)
                )
            }
        }
    }
}

/**
 * Apple Camera-inspired machined two-piece shutter release button with instant touch-down
 * compression and critically damped spring release.
 */
@Composable
fun MachinedShutterButton(
    enabled: Boolean,
    isCapturing: Boolean,
    isTimerActive: Boolean,
    onTrigger: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    var pressed by remember { mutableStateOf(false) }

    val plungerScale by animateFloatAsState(
        targetValue = when {
            pressed -> 0.87f
            isCapturing -> 0.92f
            else -> 1.0f
        },
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = 780f
        ),
        label = "shutterScale"
    )

    Box(
        modifier = modifier
            .size(76.dp)
            .semantics {
                contentDescription = if (isTimerActive) "Cancel countdown" else "Take photo"
                role = Role.Button
            }
            .pointerInput(enabled, isCapturing, isTimerActive) {
                while (true) {
                    awaitPointerEventScope {
                        awaitFirstDown(requireUnconsumed = false)
                        if (enabled && (!isCapturing || isTimerActive)) {
                            pressed = true
                            val up = waitForUpOrCancellation()
                            pressed = false
                            if (up != null) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onTrigger()
                            }
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val c = Offset(size.width * 0.5f, size.height * 0.5f)
            val outerR = size.minDimension * 0.47f

            // Outer fixed Apple-style crisp white collar ring
            drawCircle(
                color = if (isTimerActive) OpenFilmColors.ShutterRed else OpenFilmColors.Ivory,
                radius = outerR,
                center = c,
                style = Stroke(width = 3.2.dp.toPx())
            )

            // Recessed black trench
            drawCircle(
                color = OpenFilmColors.PureBlack,
                radius = outerR - 3.2.dp.toPx(),
                center = c
            )

            // Inner plunger compresses independently inside the fixed outer ring (authentic Apple Camera feel!)
            val innerR = (outerR - 5.6.dp.toPx()) * plungerScale
            val plungerColor = when {
                isTimerActive -> OpenFilmColors.ShutterRed
                isCapturing -> OpenFilmColors.MeterAmber
                !enabled -> OpenFilmColors.RecessedWell
                else -> OpenFilmColors.Ivory
            }
            drawCircle(color = plungerColor, radius = innerR, center = c)
        }
    }
}
