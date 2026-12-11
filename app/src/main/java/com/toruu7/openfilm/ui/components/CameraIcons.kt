package com.toruu7.openfilm.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.sin

/**
 * Crisp 1.6dp uniform-stroke geometric optical & darkroom icons drawn directly on Canvas.
 * Matches the clean minimal iconography of Dazz Cam & Liit with zero generic Material bloat.
 */
@Composable
fun FlashIcon(enabled: Boolean, tint: Color, size: Dp = 20.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = Stroke(width = w * 0.08f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val bolt = Path().apply {
            moveTo(w * 0.56f, h * 0.12f)
            lineTo(w * 0.27f, h * 0.54f)
            lineTo(w * 0.50f, h * 0.54f)
            lineTo(w * 0.44f, h * 0.88f)
            lineTo(w * 0.73f, h * 0.46f)
            lineTo(w * 0.50f, h * 0.46f)
            close()
        }
        if (enabled) {
            drawPath(bolt, color = tint)
        } else {
            drawPath(bolt, color = tint, style = stroke)
        }
    }
}

@Composable
fun DoubleExposureIcon(tint: Color, size: Dp = 20.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = w * 0.08f
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        // Two overlapping rounded frames matching Ref 1 & Ref 2
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.16f, h * 0.16f),
            size = Size(w * 0.48f, h * 0.48f),
            cornerRadius = CornerRadius(w * 0.10f),
            style = stroke
        )
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.36f, h * 0.36f),
            size = Size(w * 0.48f, h * 0.48f),
            cornerRadius = CornerRadius(w * 0.10f),
            style = stroke
        )
    }
}

@Composable
fun SelfTimerIcon(tint: Color, size: Dp = 20.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = w * 0.08f
        val stroke = Stroke(width = sw, cap = StrokeCap.Round)
        drawCircle(color = tint, radius = w * 0.33f, center = Offset(w * 0.50f, h * 0.56f), style = stroke)
        drawLine(tint, Offset(w * 0.41f, h * 0.14f), Offset(w * 0.59f, h * 0.14f), strokeWidth = sw, cap = StrokeCap.Round)
        drawLine(tint, Offset(w * 0.50f, h * 0.56f), Offset(w * 0.50f, h * 0.36f), strokeWidth = sw, cap = StrokeCap.Round)
    }
}

@Composable
fun OpticalWindowIcon(compactMode: Boolean, tint: Color, size: Dp = 18.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = w * 0.085f
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.14f, h * 0.18f),
            size = Size(w * 0.72f, h * 0.64f),
            cornerRadius = CornerRadius(w * 0.12f),
            style = stroke
        )
        if (compactMode) {
            drawRoundRect(
                color = tint,
                topLeft = Offset(w * 0.31f, h * 0.33f),
                size = Size(w * 0.38f, h * 0.34f),
                cornerRadius = CornerRadius(w * 0.06f),
                style = stroke
            )
        } else {
            drawLine(tint, Offset(w * 0.22f, h * 0.76f), Offset(w * 0.78f, h * 0.24f), sw, StrokeCap.Round)
        }
    }
}

@Composable
fun FlipCameraIcon(tint: Color, size: Dp = 21.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = w * 0.075f
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        // Compact camera silhouette with central flip arc (matching Ref 1 & Ref 2!)
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.12f, h * 0.26f),
            size = Size(w * 0.76f, h * 0.54f),
            cornerRadius = CornerRadius(w * 0.12f),
            style = stroke
        )
        val topBridge = Path().apply {
            moveTo(w * 0.34f, h * 0.26f)
            lineTo(w * 0.40f, h * 0.16f)
            lineTo(w * 0.60f, h * 0.16f)
            lineTo(w * 0.66f, h * 0.26f)
        }
        drawPath(topBridge, tint, style = stroke)
        drawArc(
            color = tint,
            startAngle = 200f,
            sweepAngle = 140f,
            useCenter = false,
            topLeft = Offset(w * 0.34f, h * 0.37f),
            size = Size(w * 0.32f, h * 0.32f),
            style = stroke
        )
        drawArc(
            color = tint,
            startAngle = 20f,
            sweepAngle = 140f,
            useCenter = false,
            topLeft = Offset(w * 0.34f, h * 0.37f),
            size = Size(w * 0.32f, h * 0.32f),
            style = stroke
        )
    }
}

@Composable
fun ThermometerIcon(tint: Color, size: Dp = 17.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = w * 0.095f
        val stroke = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.39f, h * 0.12f),
            size = Size(w * 0.22f, h * 0.52f),
            cornerRadius = CornerRadius(w * 0.11f),
            style = stroke
        )
        drawCircle(tint, w * 0.18f, Offset(w * 0.50f, h * 0.72f))
        drawLine(tint, Offset(w * 0.50f, h * 0.38f), Offset(w * 0.50f, h * 0.70f), sw, StrokeCap.Round)
    }
}

@Composable
fun SunExposureIcon(tint: Color, size: Dp = 16.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val c = Offset(w * 0.5f, this.size.height * 0.5f)
        val sw = w * 0.09f
        drawCircle(tint, w * 0.18f, c, style = Stroke(sw))
        for (i in 0 until 8) {
            val a = i * (Math.PI / 4.0)
            val r0 = w * 0.29f
            val r1 = w * 0.41f
            drawLine(
                color = tint,
                start = Offset(c.x + (r0 * cos(a)).toFloat(), c.y + (r0 * sin(a)).toFloat()),
                end = Offset(c.x + (r1 * cos(a)).toFloat(), c.y + (r1 * sin(a)).toFloat()),
                strokeWidth = sw,
                cap = StrokeCap.Round
            )
        }
    }
}

@Composable
fun MoreDotsIcon(tint: Color, size: Dp = 18.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val r = w * 0.078f
        drawCircle(tint, r, Offset(w * 0.24f, h * 0.50f))
        drawCircle(tint, r, Offset(w * 0.50f, h * 0.50f))
        drawCircle(tint, r, Offset(w * 0.76f, h * 0.50f))
    }
}

@Composable
fun ChevronDownIcon(tint: Color, size: Dp = 18.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = w * 0.10f
        val p = Path().apply {
            moveTo(w * 0.24f, h * 0.38f)
            lineTo(w * 0.50f, h * 0.64f)
            lineTo(w * 0.76f, h * 0.38f)
        }
        drawPath(p, tint, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
fun CloseXIcon(tint: Color, size: Dp = 20.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = w * 0.09f
        drawLine(tint, Offset(w * 0.24f, h * 0.24f), Offset(w * 0.76f, h * 0.76f), sw, StrokeCap.Round)
        drawLine(tint, Offset(w * 0.76f, h * 0.24f), Offset(w * 0.24f, h * 0.76f), sw, StrokeCap.Round)
    }
}

@Composable
fun CheckmarkIcon(tint: Color, size: Dp = 20.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = w * 0.09f
        val p = Path().apply {
            moveTo(w * 0.20f, h * 0.52f)
            lineTo(w * 0.42f, h * 0.74f)
            lineTo(w * 0.80f, h * 0.28f)
        }
        drawPath(p, tint, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
fun LayersStackIcon(tint: Color, size: Dp = 20.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = w * 0.08f
        val stroke = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val top = Path().apply {
            moveTo(w * 0.50f, h * 0.16f)
            lineTo(w * 0.84f, h * 0.36f)
            lineTo(w * 0.50f, h * 0.56f)
            lineTo(w * 0.16f, h * 0.36f)
            close()
        }
        drawPath(top, tint, style = stroke)
        val mid = Path().apply {
            moveTo(w * 0.16f, h * 0.54f)
            lineTo(w * 0.50f, h * 0.74f)
            lineTo(w * 0.84f, h * 0.54f)
        }
        drawPath(mid, tint, style = stroke)
        val bot = Path().apply {
            moveTo(w * 0.16f, h * 0.68f)
            lineTo(w * 0.50f, h * 0.88f)
            lineTo(w * 0.84f, h * 0.68f)
        }
        drawPath(bot, tint, style = stroke)
    }
}

@Composable
fun LensAttachmentIcon(tint: Color, size: Dp = 22.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val c = Offset(w * 0.5f, h * 0.5f)
        val sw = w * 0.075f
        drawCircle(tint, w * 0.38f, c, style = Stroke(sw))
        drawCircle(tint.copy(alpha = 0.72f), w * 0.23f, c, style = Stroke(sw * 0.85f))
        drawCircle(tint.copy(alpha = 0.45f), w * 0.09f, c, style = Stroke(sw * 0.7f))
        for (i in 0 until 4) {
            val a = i * (Math.PI / 2.0) + Math.PI / 4.0
            val p0 = Offset(c.x + (w * 0.38f * cos(a)).toFloat(), c.y + (w * 0.38f * sin(a)).toFloat())
            val p1 = Offset(c.x + (w * 0.46f * cos(a)).toFloat(), c.y + (w * 0.46f * sin(a)).toFloat())
            drawLine(tint, p0, p1, strokeWidth = sw, cap = StrokeCap.Round)
        }
    }
}

@Composable
fun GridIcon(tint: Color, size: Dp = 18.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = w * 0.085f
        drawLine(tint, Offset(w * 0.35f, h * 0.14f), Offset(w * 0.35f, h * 0.86f), sw, StrokeCap.Round)
        drawLine(tint, Offset(w * 0.65f, h * 0.14f), Offset(w * 0.65f, h * 0.86f), sw, StrokeCap.Round)
        drawLine(tint, Offset(w * 0.14f, h * 0.35f), Offset(w * 0.86f, h * 0.35f), sw, StrokeCap.Round)
        drawLine(tint, Offset(w * 0.14f, h * 0.65f), Offset(w * 0.86f, h * 0.65f), sw, StrokeCap.Round)
    }
}

@Composable
fun HorizonLevelIcon(tint: Color, size: Dp = 18.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = w * 0.085f
        drawLine(tint, Offset(w * 0.12f, h * 0.50f), Offset(w * 0.36f, h * 0.50f), sw, StrokeCap.Round)
        drawLine(tint, Offset(w * 0.64f, h * 0.50f), Offset(w * 0.88f, h * 0.50f), sw, StrokeCap.Round)
        drawCircle(tint, w * 0.10f, Offset(w * 0.50f, h * 0.50f), style = Stroke(sw))
    }
}

@Composable
fun StarFilterGlyph(rays: Int, tint: Color, size: Dp = 20.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val c = Offset(this.size.width * 0.5f, this.size.height * 0.5f)
        val r = this.size.width * 0.38f
        val sw = this.size.width * 0.075f
        val axes = if (rays >= 6) 3 else 2
        for (i in 0 until axes) {
            val angle = if (axes == 2) (Math.PI / 4.0 + i * Math.PI / 2.0) else (i * Math.PI / 3.0)
            val dx = (r * cos(angle)).toFloat()
            val dy = (r * sin(angle)).toFloat()
            drawLine(tint, Offset(c.x - dx, c.y - dy), Offset(c.x + dx, c.y + dy), sw, StrokeCap.Round)
        }
        drawCircle(tint, this.size.width * 0.08f, c)
    }
}

@Composable
fun PrismGlyph(tint: Color, size: Dp = 20.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = w * 0.08f
        val tri = Path().apply {
            moveTo(w * 0.50f, h * 0.18f)
            lineTo(w * 0.84f, h * 0.78f)
            lineTo(w * 0.16f, h * 0.78f)
            close()
        }
        drawPath(tri, tint, style = Stroke(sw, join = StrokeJoin.Round))
    }
}

@Composable
fun FisheyeGlyph(fullCircle: Boolean, tint: Color, size: Dp = 20.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = w * 0.08f
        if (fullCircle) {
            drawCircle(tint, w * 0.36f, Offset(w * 0.5f, h * 0.5f), style = Stroke(sw))
            drawCircle(tint.copy(alpha = 0.5f), w * 0.16f, Offset(w * 0.5f, h * 0.5f), style = Stroke(sw * 0.8f))
        } else {
            drawRoundRect(
                color = tint,
                topLeft = Offset(w * 0.14f, h * 0.22f),
                size = Size(w * 0.72f, h * 0.56f),
                cornerRadius = CornerRadius(w * 0.24f),
                style = Stroke(sw)
            )
            drawCircle(tint.copy(alpha = 0.55f), w * 0.14f, Offset(w * 0.5f, h * 0.5f), style = Stroke(sw * 0.8f))
        }
    }
}

@Composable
fun MistGlowIcon(tint: Color, size: Dp = 20.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val c = Offset(this.size.width * 0.5f, this.size.height * 0.5f)
        val w = this.size.width
        val sw = w * 0.08f
        drawCircle(tint.copy(alpha = 0.24f), w * 0.42f, c)
        drawCircle(tint.copy(alpha = 0.65f), w * 0.28f, c, style = Stroke(sw))
        drawCircle(tint, w * 0.13f, c)
    }
}

@Composable
fun HalationRingIcon(tint: Color, size: Dp = 20.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val c = Offset(this.size.width * 0.5f, this.size.height * 0.5f)
        val w = this.size.width
        val sw = w * 0.075f
        drawCircle(tint.copy(alpha = 0.35f), w * 0.38f, c, style = Stroke(sw * 1.6f))
        drawCircle(tint, w * 0.22f, c, style = Stroke(sw))
        drawCircle(tint, w * 0.08f, c)
    }
}

@Composable
fun DustTextureIcon(tint: Color, size: Dp = 20.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = w * 0.075f
        drawCircle(tint, w * 0.07f, Offset(w * 0.26f, h * 0.28f))
        drawCircle(tint.copy(alpha = 0.7f), w * 0.055f, Offset(w * 0.72f, h * 0.26f))
        drawCircle(tint, w * 0.08f, Offset(w * 0.54f, h * 0.56f))
        drawCircle(tint.copy(alpha = 0.65f), w * 0.05f, Offset(w * 0.28f, h * 0.74f))
        drawCircle(tint.copy(alpha = 0.85f), w * 0.06f, Offset(w * 0.76f, h * 0.72f))
        drawLine(tint.copy(alpha = 0.55f), Offset(w * 0.40f, h * 0.18f), Offset(w * 0.40f, h * 0.44f), sw, StrokeCap.Round)
    }
}

@Composable
fun ToneSlidersIcon(tint: Color, size: Dp = 20.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = w * 0.08f
        val r = w * 0.095f
        val rows = listOf(0.26f to 0.36f, 0.50f to 0.68f, 0.74f to 0.44f)
        rows.forEach { (yFrac, knobX) ->
            val y = h * yFrac
            val kx = w * knobX
            drawLine(tint.copy(alpha = 0.55f), Offset(w * 0.14f, y), Offset(kx - r, y), sw, StrokeCap.Round)
            drawLine(tint.copy(alpha = 0.55f), Offset(kx + r, y), Offset(w * 0.86f, y), sw, StrokeCap.Round)
            drawCircle(tint, r, Offset(kx, y), style = Stroke(sw))
        }
    }
}

@Composable
fun ToneCircleIcon(tint: Color, size: Dp = 20.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val c = Offset(w * 0.5f, this.size.height * 0.5f)
        val sw = w * 0.08f
        drawCircle(tint, w * 0.36f, c, style = Stroke(sw))
        for (i in -2..2) {
            val y = c.y + i * w * 0.11f
            drawLine(tint, Offset(c.x, y), Offset(c.x + w * 0.28f, y), sw * 0.8f, StrokeCap.Round)
        }
    }
}

@Composable
fun VibranceArcIcon(tint: Color, size: Dp = 20.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = w * 0.085f
        val stroke = Stroke(sw, cap = StrokeCap.Round)
        drawArc(tint, 180f, 180f, false, Offset(w * 0.14f, h * 0.24f), Size(w * 0.72f, h * 0.72f), style = stroke)
        drawArc(tint, 180f, 180f, false, Offset(w * 0.28f, h * 0.38f), Size(w * 0.44f, h * 0.44f), style = stroke)
    }
}

@Composable
fun GrainGridIcon(tint: Color, size: Dp = 20.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val r = w * 0.055f
        for (gx in 0..2) {
            for (gy in 0..2) {
                val x = w * (0.24f + gx * 0.26f)
                val y = h * (0.24f + gy * 0.26f)
                drawCircle(tint.copy(alpha = if ((gx + gy) % 2 == 0) 1f else 0.55f), r, Offset(x, y))
            }
        }
    }
}

@Composable
fun VignetteIcon(tint: Color, size: Dp = 20.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = w * 0.08f
        drawRoundRect(tint, Offset(w * 0.16f, h * 0.16f), Size(w * 0.68f, h * 0.68f), CornerRadius(w * 0.14f), style = Stroke(sw))
        drawCircle(tint.copy(alpha = 0.65f), w * 0.21f, Offset(w * 0.5f, h * 0.5f), style = Stroke(sw * 0.85f))
    }
}

@Composable
fun LightLeakIcon(tint: Color, size: Dp = 20.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = w * 0.08f
        drawRoundRect(tint, Offset(w * 0.16f, h * 0.16f), Size(w * 0.68f, h * 0.68f), CornerRadius(w * 0.14f), style = Stroke(sw))
        drawArc(tint.copy(alpha = 0.45f), 270f, 180f, true, Offset(w * 0.16f, h * 0.20f), Size(w * 0.46f, h * 0.60f))
    }
}

@Composable
fun FrameBorderIcon(tint: Color, size: Dp = 20.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = w * 0.08f
        drawRoundRect(tint, Offset(w * 0.18f, h * 0.12f), Size(w * 0.64f, h * 0.76f), CornerRadius(w * 0.08f), style = Stroke(sw))
        drawRect(tint.copy(alpha = 0.7f), Offset(w * 0.28f, h * 0.22f), Size(w * 0.44f, h * 0.44f), style = Stroke(sw * 0.8f))
    }
}

@Composable
fun ImportPhotoIcon(tint: Color, size: Dp = 20.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = w * 0.08f
        val stroke = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        // Minimal photo frame with mountain line + bottom-right '+' (matching Ref 1 & Ref 2!)
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.14f, h * 0.18f),
            size = Size(w * 0.72f, h * 0.60f),
            cornerRadius = CornerRadius(w * 0.12f),
            style = stroke
        )
        val mountain = Path().apply {
            moveTo(w * 0.22f, h * 0.66f)
            lineTo(w * 0.42f, h * 0.46f)
            lineTo(w * 0.58f, h * 0.62f)
            lineTo(w * 0.70f, h * 0.52f)
            lineTo(w * 0.80f, h * 0.66f)
        }
        drawPath(mountain, tint, style = stroke)
        drawCircle(tint, w * 0.055f, Offset(w * 0.66f, h * 0.34f))
    }
}

@Composable
fun CompareSplitIcon(tint: Color, size: Dp = 18.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = w * 0.085f
        drawCircle(tint, w * 0.36f, Offset(w * 0.5f, h * 0.5f), style = Stroke(sw))
        drawArc(
            color = tint,
            startAngle = 90f,
            sweepAngle = 180f,
            useCenter = true,
            topLeft = Offset(w * 0.14f, h * 0.14f),
            size = Size(w * 0.72f, h * 0.72f)
        )
    }
}

@Composable
fun LutCubeIcon(tint: Color, size: Dp = 18.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = w * 0.085f
        val stroke = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val hex = Path().apply {
            moveTo(w * 0.50f, h * 0.12f)
            lineTo(w * 0.84f, h * 0.30f)
            lineTo(w * 0.84f, h * 0.70f)
            lineTo(w * 0.50f, h * 0.88f)
            lineTo(w * 0.16f, h * 0.70f)
            lineTo(w * 0.16f, h * 0.30f)
            close()
        }
        drawPath(hex, tint, style = stroke)
        drawLine(tint, Offset(w * 0.50f, h * 0.50f), Offset(w * 0.50f, h * 0.88f), sw, StrokeCap.Round)
        drawLine(tint, Offset(w * 0.50f, h * 0.50f), Offset(w * 0.84f, h * 0.30f), sw, StrokeCap.Round)
        drawLine(tint, Offset(w * 0.50f, h * 0.50f), Offset(w * 0.16f, h * 0.30f), sw, StrokeCap.Round)
    }
}

/** Curved history arrow; [redo] mirrors it horizontally. */
@Composable
fun HistoryArrowIcon(tint: Color, size: Dp = 20.dp, redo: Boolean = false) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = w * 0.09f
        fun x(v: Float) = if (redo) w - v * w else v * w
        val arc = Path().apply {
            moveTo(x(0.26f), h * 0.42f)
            lineTo(x(0.62f), h * 0.42f)
            cubicTo(x(0.86f), h * 0.42f, x(0.86f), h * 0.78f, x(0.62f), h * 0.78f)
            lineTo(x(0.40f), h * 0.78f)
        }
        drawPath(arc, tint, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
        val head = Path().apply {
            moveTo(x(0.40f), h * 0.26f)
            lineTo(x(0.24f), h * 0.42f)
            lineTo(x(0.40f), h * 0.58f)
        }
        drawPath(head, tint, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}
