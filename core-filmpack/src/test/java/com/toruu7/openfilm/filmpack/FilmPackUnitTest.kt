package com.toruu7.openfilm.filmpack

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class FilmPackUnitTest {

    @Test
    fun parseValidSmallCubeLut() {
        val cube = buildString {
            appendLine("# Test cube")
            appendLine("LUT_3D_SIZE 2")
            appendLine("DOMAIN_MIN 0.0 0.0 0.0")
            appendLine("DOMAIN_MAX 1.0 1.0 1.0")
            for (b in 0..1) {
                for (g in 0..1) {
                    for (r in 0..1) {
                        appendLine("${r.toFloat()} ${g.toFloat()} ${b.toFloat()}")
                    }
                }
            }
        }
        val parsed = CubeLutParser.parseCube(ByteArrayInputStream(cube.toByteArray()), "test.cube")
        assertEquals(2, parsed.size)
        assertEquals(2 * 2 * 2 * 4, parsed.rgbaFloats.size)
        assertEquals(1.0f, parsed.rgbaFloats[parsed.rgbaFloats.size - 2], 1e-5f)

        val lut5Bytes = CubeLutParser.encodeBinaryLut5(parsed)
        val decoded = CubeLutParser.parseStream(ByteArrayInputStream(lut5Bytes), "test.lut5")
        assertEquals(parsed.size, decoded.size)
        for (i in parsed.rgbaFloats.indices) {
            assertEquals(parsed.rgbaFloats[i], decoded.rgbaFloats[i], 1e-4f)
        }
    }

    @Test
    fun allBuiltInCamerasResolveValidLooks() {
        assertEquals(30, BuiltInCameraCatalog.cameras.size)
        for (cam in BuiltInCameraCatalog.cameras) {
            val look = BuiltInCameraCatalog.lookFor(cam)
            assertEquals(cam.lookManifestId, look.id)
            val issues = FilmPackValidator.validateLook(look)
            assertTrue("Look ${look.id} had issues: $issues", issues.isEmpty())
        }
    }

    @Test
    fun darkroomAdjustmentsTrackActiveLayers() {
        assertEquals(0, DarkroomAdjustments.NEUTRAL.activeLayerCount())
        val edited = DarkroomAdjustments(
            filterId = "glow_400",
            mistMode = MistMode.BLACK_MIST_12,
            glowIntensity = 0.65f,
            halationStrength = 0.4f,
            dustIntensity = 0.25f,
            exposureEv = 0.3f
        )
        assertEquals(5, edited.activeLayerCount())
    }

    @Test
    fun halfFrameDisablesDoubleExposure() {
        val half = BuiltInCameraCatalog.cameraById("half_frame")
        val normalized = AccessoryState(doubleExposureEnabled = true).normalizedFor(half)
        assertFalse(normalized.doubleExposureEnabled)
    }
}
