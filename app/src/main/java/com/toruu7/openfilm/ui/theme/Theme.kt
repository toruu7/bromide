package com.toruu7.openfilm.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Apple-inspired darkroom palette: obsidian ground, elevated translucent dark materials,
 * subtle specular edge rims, crisp warm ivory type, and a single light-meter amber accent.
 */
object OpenFilmColors {
    val PureBlack = Color(0xFF000000)
    val BodyMatte = Color(0xFF0B0B0D)
    val DeckSurface = Color(0xFF161618)
    val RecessedWell = Color(0xFF1F1F23)
    val ElevatedCapsule = Color(0xFF26262B)
    val ActivePillFill = Color(0xFF3A3A40)
    val GlassBackdrop = Color(0xC4161619)
    val GlassRim = Color(0x26FFFFFF)
    val SubtleRim = Color(0x16FFFFFF)
    val Hairline = Color(0xFF2E2E34)
    val MeterAmber = Color(0xFFFFB300)
    val LedOrange = Color(0xFFFF6B1A)
    val Ivory = Color(0xFFF5F5F7)
    val EngravedSilver = Color(0xFFA1A1AA)
    val DimMarking = Color(0xFF6B6B73)
    val LevelGreen = Color(0xFF30D158)
    val ShutterRed = Color(0xFFFF453A)
}

/**
 * Continuous Apple-style rounded corner scale across every screen and control.
 */
object OpenFilmShapes {
    val Viewfinder = RoundedCornerShape(28.dp)
    val SheetTop = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)
    val Card = RoundedCornerShape(20.dp)
    val Tile = RoundedCornerShape(16.dp)
    val PhotoCell = RoundedCornerShape(12.dp)
    val Capsule = CircleShape
}

/**
 * Motion tokens calibrated from Apple Fluid Interfaces & Emil Kowalski's easing curves:
 * - Critically damped springs by default (damping = 1.0, no gratuitous bounce)
 * - Strong custom ease-out for entrances/exits, iOS drawer curve for sheets
 * - Instant pointer-down scale feedback on every tappable control
 */
object OpenFilmMotion {
    val EaseOutStrong = CubicBezierEasing(0.23f, 1.0f, 0.32f, 1.0f)
    val EaseInOutStrong = CubicBezierEasing(0.77f, 0.0f, 0.175f, 1.0f)
    val EaseDrawer = CubicBezierEasing(0.32f, 0.72f, 0.0f, 1.0f)

    fun <T> uiSpring() = spring<T>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = 460f
    )

    fun <T> snappySpring() = spring<T>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = 780f
    )
}

/**
 * Instant pointer-down press compression (scale 0.94..0.97) with critically damped spring release.
 */
fun Modifier.appleClickable(
    enabled: Boolean = true,
    pressedScale: Float = 0.94f,
    role: Role? = null,
    onClick: () -> Unit
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) pressedScale else 1f,
        animationSpec = OpenFilmMotion.snappySpring(),
        label = "applePressScale"
    )
    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .clickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled,
            role = role,
            onClick = onClick
        )
}

private val CameraDarkScheme = darkColorScheme(
    primary = OpenFilmColors.MeterAmber,
    onPrimary = OpenFilmColors.PureBlack,
    secondary = OpenFilmColors.LedOrange,
    onSecondary = OpenFilmColors.PureBlack,
    background = OpenFilmColors.PureBlack,
    onBackground = OpenFilmColors.Ivory,
    surface = OpenFilmColors.DeckSurface,
    onSurface = OpenFilmColors.Ivory,
    surfaceVariant = OpenFilmColors.RecessedWell,
    onSurfaceVariant = OpenFilmColors.EngravedSilver,
    outline = OpenFilmColors.Hairline,
    error = OpenFilmColors.ShutterRed
)

private val CameraShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(28.dp),
    extraLarge = RoundedCornerShape(32.dp)
)

private val CameraTypography = Typography(
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 19.sp,
        lineHeight = 23.sp,
        letterSpacing = (-0.35).sp
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        letterSpacing = (-0.15).sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 19.sp,
        letterSpacing = 0.sp
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.05.sp
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.sp
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 15.sp,
        letterSpacing = 0.1.sp,
        fontFeatureSettings = "tnum"
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 13.sp,
        letterSpacing = 0.2.sp,
        fontFeatureSettings = "tnum"
    )
)

@Composable
fun OpenFilmTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = CameraDarkScheme,
        typography = CameraTypography,
        shapes = CameraShapes,
        content = content
    )
}
