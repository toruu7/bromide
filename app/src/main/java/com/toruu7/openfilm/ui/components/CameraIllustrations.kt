package com.toruu7.openfilm.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import com.toruu7.openfilm.filmpack.BorderStyle
import com.toruu7.openfilm.filmpack.BuiltInCameraCatalog
import com.toruu7.openfilm.filmpack.CameraFamily
import com.toruu7.openfilm.filmpack.CameraProfile
import com.toruu7.openfilm.filmpack.ShootingMode

/**
 * Clean-room miniature retro camera body illustrations rendered per camera family and palette.
 * Used both in the bottom-right active camera button and across the 3-column Dazz-style Camera Drawer.
 */
@Composable
fun MiniatureCameraBody(
    profile: CameraProfile,
    modifier: Modifier = Modifier
) {
    val look = BuiltInCameraCatalog.lookFor(profile)
    val accent = Color(profile.swatchPrimaryHex)
    val bodyDark = Color(profile.swatchSecondaryHex)
    val metalLight = Color(profile.swatchAccentHex)

    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height

        when {
            // 0. Liit-inspired Glow & Mist Optical Camera (sleek matte cinema rangefinder with glowing multi-coated glass rim)
            profile.family == CameraFamily.GLOW_DREAM -> {
                val padX = w * 0.08f
                val padY = h * 0.16f
                val bw = w - padX * 2f
                val bh = h - padY * 2f

                // Rounded top titanium plate
                drawRoundRect(
                    color = Color(0xFF2B2B30),
                    topLeft = Offset(padX, padY),
                    size = Size(bw, bh),
                    cornerRadius = CornerRadius(w * 0.16f)
                )
                // Matte obsidian leatherette wrap
                drawRoundRect(
                    color = bodyDark,
                    topLeft = Offset(padX, padY + bh * 0.28f),
                    size = Size(bw, bh * 0.72f),
                    cornerRadius = CornerRadius(w * 0.14f)
                )
                // Luminous optical mist filter ring (signature halo)
                val lc = Offset(w * 0.56f, padY + bh * 0.56f)
                drawCircle(accent.copy(alpha = 0.28f), radius = bh * 0.38f, center = lc)
                drawCircle(Color(0xFF141417), radius = bh * 0.30f, center = lc)
                drawCircle(accent, radius = bh * 0.26f, center = lc, style = Stroke(w * 0.03f))
                drawCircle(Color(0xFF0A0C10), radius = bh * 0.16f, center = lc)
                drawCircle(metalLight.copy(alpha = 0.85f), radius = bh * 0.055f, center = Offset(lc.x - bh * 0.06f, lc.y - bh * 0.06f))
                // Top optical rangefinder window
                drawRoundRect(
                    color = Color(0xFF141416),
                    topLeft = Offset(padX + bw * 0.14f, padY + bh * 0.10f),
                    size = Size(bw * 0.22f, bh * 0.13f),
                    cornerRadius = CornerRadius(w * 0.05f)
                )
                drawCircle(accent, radius = w * 0.032f, center = Offset(padX + bw * 0.80f, padY + bh * 0.16f))
            }

            // 1. Instant Camera (cream / white boxy chassis with rainbow/accent stripe + ejection slot)
            look.borderStyle == BorderStyle.INSTANT_SQUARE_CREAM ||
                look.borderStyle == BorderStyle.INSTANT_WIDE_WHITE -> {
                val chassis = if (look.borderStyle == BorderStyle.INSTANT_SQUARE_CREAM) {
                    Color(0xFFEBE4D6)
                } else {
                    Color(0xFFF0F0EE)
                }
                val padX = w * 0.12f
                val padY = h * 0.10f
                val bw = w - padX * 2f
                val bh = h - padY * 2f

                // Outer instant body
                drawRoundRect(
                    color = chassis,
                    topLeft = Offset(padX, padY),
                    size = Size(bw, bh),
                    cornerRadius = CornerRadius(w * 0.12f)
                )
                // Signature thin vertical color stripe on left
                drawRect(
                    color = accent,
                    topLeft = Offset(padX + bw * 0.17f, padY + bh * 0.42f),
                    size = Size(bw * 0.08f, bh * 0.36f)
                )
                drawRect(
                    color = metalLight,
                    topLeft = Offset(padX + bw * 0.25f, padY + bh * 0.42f),
                    size = Size(bw * 0.06f, bh * 0.36f)
                )
                // Top flash & optical viewfinder windows
                drawRoundRect(
                    color = Color(0xFF202022),
                    topLeft = Offset(padX + bw * 0.14f, padY + bh * 0.14f),
                    size = Size(bw * 0.18f, bh * 0.18f),
                    cornerRadius = CornerRadius(w * 0.03f)
                )
                drawRoundRect(
                    color = Color(0xFFC8CDD4),
                    topLeft = Offset(padX + bw * 0.64f, padY + bh * 0.14f),
                    size = Size(bw * 0.22f, bh * 0.14f),
                    cornerRadius = CornerRadius(w * 0.03f)
                )
                // Centered dark instant lens barrel
                val lc = Offset(w * 0.52f, padY + bh * 0.48f)
                drawCircle(Color(0xFF1A1A1D), radius = bw * 0.22f, center = lc)
                drawCircle(Color(0xFF3A3A40), radius = bw * 0.15f, center = lc, style = Stroke(w * 0.025f))
                drawCircle(Color(0xFF0A0C10), radius = bw * 0.10f, center = lc)
                drawCircle(Color(0x88FFFFFF), radius = bw * 0.03f, center = Offset(lc.x - bw * 0.04f, lc.y - bw * 0.04f))
                // Bottom film ejection slot
                drawRoundRect(
                    color = Color(0xFF1C1C1E),
                    topLeft = Offset(padX + bw * 0.16f, padY + bh * 0.82f),
                    size = Size(bw * 0.68f, bh * 0.08f),
                    cornerRadius = CornerRadius(w * 0.02f)
                )
            }

            // 2. Medium Format 120 (boxy taller chassis, top finder hood, prominent centered aperture lens)
            profile.family == CameraFamily.MEDIUM_INSTANT -> {
                val padX = w * 0.14f
                val padY = h * 0.12f
                val bw = w - padX * 2f
                val bh = h - padY * 2f

                // Top waist-level finder hood
                drawRoundRect(
                    color = Color(0xFF2E2E32),
                    topLeft = Offset(padX + bw * 0.16f, padY - h * 0.05f),
                    size = Size(bw * 0.68f, bh * 0.16f),
                    cornerRadius = CornerRadius(w * 0.04f)
                )
                // Main square medium-format body
                drawRoundRect(
                    color = Color(0xFF1C1C1F),
                    topLeft = Offset(padX, padY + bh * 0.04f),
                    size = Size(bw, bh * 0.94f),
                    cornerRadius = CornerRadius(w * 0.08f)
                )
                // Accent top trim strip
                drawRect(
                    color = accent,
                    topLeft = Offset(padX, padY + bh * 0.18f),
                    size = Size(bw, bh * 0.06f)
                )
                // Large centered lens barrel
                val lc = Offset(w * 0.50f, padY + bh * 0.56f)
                drawCircle(Color(0xFF38383D), radius = bw * 0.30f, center = lc)
                drawCircle(Color(0xFF101012), radius = bw * 0.24f, center = lc)
                drawCircle(accent.copy(alpha = 0.85f), radius = bw * 0.18f, center = lc, style = Stroke(w * 0.02f))
                drawCircle(Color(0xFF06090F), radius = bw * 0.13f, center = lc)
                drawCircle(Color(0x99FFFFFF), radius = bw * 0.035f, center = Offset(lc.x - bw * 0.05f, lc.y - bw * 0.05f))
            }

            // 3. Half-Frame Vertical Twin-Window Body
            profile.shootingMode == ShootingMode.HALF_FRAME_DIPTYCH -> {
                val padX = w * 0.10f
                val padY = h * 0.18f
                val bw = w - padX * 2f
                val bh = h - padY * 2f

                // Brushed aluminum top plate
                drawRoundRect(
                    color = Color(0xFFD6D2CA),
                    topLeft = Offset(padX, padY),
                    size = Size(bw, bh * 0.34f),
                    cornerRadius = CornerRadius(w * 0.07f)
                )
                // Matte black leatherette lower body
                drawRoundRect(
                    color = Color(0xFF1A1A1C),
                    topLeft = Offset(padX, padY + bh * 0.26f),
                    size = Size(bw, bh * 0.74f),
                    cornerRadius = CornerRadius(w * 0.07f)
                )
                // Dual half-frame portrait optical windows in top plate
                drawRect(Color(0xFF18181A), Offset(padX + bw * 0.14f, padY + bh * 0.08f), Size(bw * 0.10f, bh * 0.14f))
                drawRect(Color(0xFF18181A), Offset(padX + bw * 0.27f, padY + bh * 0.08f), Size(bw * 0.10f, bh * 0.14f))
                // Shutter nub
                drawRoundRect(accent, Offset(padX + bw * 0.74f, padY - h * 0.05f), Size(bw * 0.14f, h * 0.06f), CornerRadius(w * 0.02f))
                // Offset lens barrel
                val lc = Offset(padX + bw * 0.56f, padY + bh * 0.62f)
                drawCircle(Color(0xFFBDB9B2), radius = bh * 0.31f, center = lc)
                drawCircle(Color(0xFF121214), radius = bh * 0.24f, center = lc)
                drawCircle(accent, radius = bh * 0.16f, center = lc, style = Stroke(w * 0.022f))
                drawCircle(Color(0x88FFFFFF), radius = bh * 0.04f, center = Offset(lc.x - bh * 0.07f, lc.y - bh * 0.07f))
            }

            // 4. Digital & RAW "R" Sleek Magnesium-Alloy Compact
            profile.family == CameraFamily.DIGITAL_RAW_R -> {
                val padX = w * 0.09f
                val padY = h * 0.18f
                val bw = w - padX * 2f
                val bh = h - padY * 2f

                // Chamfered matte charcoal alloy body
                drawRoundRect(
                    color = Color(0xFF222326),
                    topLeft = Offset(padX, padY),
                    size = Size(bw, bh),
                    cornerRadius = CornerRadius(w * 0.09f)
                )
                // Right ergonomic textured grip bar
                drawRoundRect(
                    color = Color(0xFF141517),
                    topLeft = Offset(padX + bw * 0.78f, padY + bh * 0.08f),
                    size = Size(bw * 0.20f, bh * 0.84f),
                    cornerRadius = CornerRadius(w * 0.06f)
                )
                // Top shutter dial
                drawRoundRect(
                    color = Color(0xFF48494F),
                    topLeft = Offset(padX + bw * 0.72f, padY - h * 0.05f),
                    size = Size(bw * 0.16f, h * 0.06f),
                    cornerRadius = CornerRadius(w * 0.02f)
                )
                // Subtle flash / AF assist lamp
                drawRoundRect(
                    color = metalLight.copy(alpha = 0.85f),
                    topLeft = Offset(padX + bw * 0.12f, padY + bh * 0.16f),
                    size = Size(bw * 0.16f, bh * 0.12f),
                    cornerRadius = CornerRadius(w * 0.025f)
                )
                // Precision concentric lens barrel with signature colored ring
                val lc = Offset(padX + bw * 0.45f, padY + bh * 0.56f)
                drawCircle(Color(0xFF121316), radius = bh * 0.36f, center = lc)
                drawCircle(accent, radius = bh * 0.29f, center = lc, style = Stroke(w * 0.03f))
                drawCircle(Color(0xFF0A0D14), radius = bh * 0.21f, center = lc)
                drawCircle(Color(0x99FFFFFF), radius = bh * 0.045f, center = Offset(lc.x - bh * 0.08f, lc.y - bh * 0.08f))
            }

            // 5. Classic 35mm Rangefinder & Disposable
            else -> {
                val padX = w * 0.09f
                val padY = h * 0.18f
                val bw = w - padX * 2f
                val bh = h - padY * 2f
                val isDisposable = profile.id == "pocket_fun"

                // Top deck (brushed silver for classic 35mm, colored shell for disposable)
                drawRoundRect(
                    color = if (isDisposable) accent else Color(0xFFD2CEC6),
                    topLeft = Offset(padX, padY),
                    size = Size(bw, bh * 0.36f),
                    cornerRadius = CornerRadius(w * 0.08f)
                )
                // Lower leatherette grip body
                drawRoundRect(
                    color = if (isDisposable) Color(0xFF1E1F22) else bodyDark,
                    topLeft = Offset(padX, padY + bh * 0.28f),
                    size = Size(bw, bh * 0.72f),
                    cornerRadius = CornerRadius(w * 0.08f)
                )
                // Signature thin band across camera waist
                drawRect(
                    color = accent,
                    topLeft = Offset(padX, padY + bh * 0.26f),
                    size = Size(bw, bh * 0.07f)
                )
                // Rangefinder viewfinder window & flash lamp
                drawRoundRect(
                    color = Color(0xFF171719),
                    topLeft = Offset(padX + bw * 0.12f, padY + bh * 0.07f),
                    size = Size(bw * 0.16f, bh * 0.14f),
                    cornerRadius = CornerRadius(w * 0.025f)
                )
                drawRoundRect(
                    color = Color(0xFFECEAE4),
                    topLeft = Offset(padX + bw * 0.68f, padY + bh * 0.07f),
                    size = Size(bw * 0.18f, bh * 0.14f),
                    cornerRadius = CornerRadius(w * 0.025f)
                )
                // Mechanical top shutter button
                drawRoundRect(
                    color = Color(0xFFECEAE4),
                    topLeft = Offset(padX + bw * 0.74f, padY - h * 0.055f),
                    size = Size(bw * 0.13f, h * 0.06f),
                    cornerRadius = CornerRadius(w * 0.025f)
                )
                // Stepped 35mm optical lens barrel
                val lc = Offset(padX + bw * 0.50f, padY + bh * 0.62f)
                drawCircle(Color(0xFFC4C0B8), radius = bh * 0.33f, center = lc)
                drawCircle(Color(0xFF161618), radius = bh * 0.27f, center = lc)
                drawCircle(Color(0xFF3A3A3F), radius = bh * 0.19f, center = lc, style = Stroke(w * 0.02f))
                drawCircle(Color(0xFF090C12), radius = bh * 0.15f, center = lc)
                drawCircle(Color(0x99FFFFFF), radius = bh * 0.04f, center = Offset(lc.x - bh * 0.06f, lc.y - bh * 0.06f))
            }
        }
    }
}
