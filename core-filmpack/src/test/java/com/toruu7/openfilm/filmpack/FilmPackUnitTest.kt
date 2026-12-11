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

    private fun identityCubeBody(): String = buildString {
        for (b in 0..1) for (g in 0..1) for (r in 0..1) appendLine("${r.toFloat()} ${g.toFloat()} ${b.toFloat()}")
    }

    @Test
    fun parseResolveCubeWithInputRangeBomAndComments() {
        val cube = "\uFEFFTITLE \"Resolve export\"\n" +
            "LUT_3D_SIZE 2\n" +
            "LUT_3D_INPUT_RANGE 0.0 1.0\n" +
            "LUT_1D_INPUT_RANGE 0.0 1.0\n" +
            "# full-line comment\n" +
            identityCubeBody().replaceFirst("\n", "  # trailing comment\n")
        val parsed = CubeLutParser.parseCube(ByteArrayInputStream(cube.toByteArray()), "resolve.cube")
        assertEquals(2, parsed.size)
        assertEquals(0f, parsed.domainMin[0], 0f)
        assertEquals(1f, parsed.domainMax[2], 0f)
    }

    @Test
    fun parseCubeKeepsNonUnitDomain() {
        val cube = "LUT_3D_SIZE 2\nLUT_3D_INPUT_RANGE -0.25 1.25\n" + identityCubeBody()
        val parsed = CubeLutParser.parseCube(ByteArrayInputStream(cube.toByteArray()), "wide.cube")
        assertEquals(-0.25f, parsed.domainMin[1], 1e-6f)
        assertEquals(1.25f, parsed.domainMax[1], 1e-6f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun parseCubeRejectsInvertedDomain() {
        val cube = "LUT_3D_SIZE 2\nDOMAIN_MIN 1 1 1\nDOMAIN_MAX 0 0 0\n" + identityCubeBody()
        CubeLutParser.parseCube(ByteArrayInputStream(cube.toByteArray()), "bad.cube")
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
