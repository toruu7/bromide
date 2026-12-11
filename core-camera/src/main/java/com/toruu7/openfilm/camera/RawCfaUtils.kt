package com.toruu7.openfilm.camera

/**
 * Channel index (0 = R, 1 = Gr, 2 = Gb, 3 = B) found at each 2x2 CFA position, indexed
 * [cfaPattern][position] with position = (y & 1) * 2 + (x & 1). Mirrors `cfaChannelAt` in
 * hdrplus_core.cpp; cfaPattern uses the CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT values.
 */
private val CFA_POSITION_TO_CHANNEL = arrayOf(
    intArrayOf(0, 1, 2, 3), // RGGB
    intArrayOf(1, 0, 3, 2), // GRBG
    intArrayOf(2, 3, 0, 1), // GBRG
    intArrayOf(3, 2, 1, 0)  // BGGR
)

/**
 * Reorders per-position black levels (Camera2 order: (0,0), (1,0), (0,1), (1,1)) into the
 * (R, Gr, Gb, B) channel order used by the native HDR+ merge. Non-Bayer arrangements
 * (RGB, MONO, NIR) are returned unchanged.
 */
internal fun positionalBlackLevelsToChannelOrder(positional: FloatArray, cfaPattern: Int): FloatArray {
    require(positional.size >= 4) { "Expected 4 black levels, got ${positional.size}" }
    if (cfaPattern !in 0..3) return positional.copyOf(4)
    val lut = CFA_POSITION_TO_CHANNEL[cfaPattern]
    val out = FloatArray(4)
    for (pos in 0 until 4) out[lut[pos]] = positional[pos]
    return out
}
