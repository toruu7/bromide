package com.toruu7.openfilm.camera

import java.nio.ByteBuffer

data class HdrPlusMergeOutput(
    val ok: Boolean,
    val anchorIndex: Int,
    val mergedFrames: Int,
    val alignmentRejectionRatio: Float,
    val nanPixelCount: Int,
    val meanLuminance: Float,
    val peakLuminance: Float,
    val clippedWhiteRatio: Float
)

object NativeHdrPlusBridge {
    @Volatile
    private var loaded = false

    fun ensureLoaded(): Boolean {
        if (loaded) return true
        return try {
            System.loadLibrary("openfilm_hdrplus")
            loaded = true
            true
        } catch (t: Throwable) {
            false
        }
    }

    fun mergeRawBurstToFile(
        frameBuffers: Array<ByteBuffer>,
        rowStridesBytes: IntArray,
        width: Int,
        height: Int,
        cfaPattern: Int,
        whiteLevel: Float,
        blackLevel: FloatArray,
        wbGains: FloatArray,
        ccm: FloatArray,
        lscMap: FloatArray?,
        lscWidth: Int,
        lscHeight: Int,
        noiseShotScale: Float,
        noiseReadVar: Float,
        exposureScale: Float,
        shadowBoost: Float,
        chromaDenoise: Float,
        targetEvBias: Float,
        outputPath: String
    ): HdrPlusMergeOutput {
        if (!ensureLoaded()) {
            return HdrPlusMergeOutput(false, 0, 0, 0f, 0, 0f, 0f, 0f)
        }
        val stats = nativeMergeRawBurstToFile(
            frameBuffers,
            rowStridesBytes,
            width,
            height,
            cfaPattern,
            whiteLevel,
            blackLevel,
            wbGains,
            ccm,
            lscMap,
            lscWidth,
            lscHeight,
            noiseShotScale,
            noiseReadVar,
            exposureScale,
            shadowBoost,
            chromaDenoise,
            targetEvBias,
            outputPath
        )
        return HdrPlusMergeOutput(
            ok = stats.getOrElse(0) { 0f } > 0.5f,
            anchorIndex = stats.getOrElse(1) { 0f }.toInt(),
            mergedFrames = stats.getOrElse(2) { 0f }.toInt(),
            alignmentRejectionRatio = stats.getOrElse(3) { 0f },
            nanPixelCount = stats.getOrElse(4) { 0f }.toInt(),
            meanLuminance = stats.getOrElse(5) { 0f },
            peakLuminance = stats.getOrElse(6) { 0f },
            clippedWhiteRatio = stats.getOrElse(7) { 0f }
        )
    }

    fun convertYuv420ToOf08File(
        yBuf: ByteBuffer,
        uBuf: ByteBuffer,
        vBuf: ByteBuffer,
        yRowStride: Int,
        uvRowStride: Int,
        uvPixelStride: Int,
        width: Int,
        height: Int,
        outputPath: String
    ): Float {
        if (!ensureLoaded()) return -1f
        return nativeConvertYuv420ToOf08File(
            yBuf, uBuf, vBuf, yRowStride, uvRowStride, uvPixelStride, width, height, outputPath
        )
    }

    private external fun nativeConvertYuv420ToOf08File(
        yBuf: ByteBuffer,
        uBuf: ByteBuffer,
        vBuf: ByteBuffer,
        yRowStride: Int,
        uvRowStride: Int,
        uvPixelStride: Int,
        width: Int,
        height: Int,
        outputPath: String
    ): Float

    private external fun nativeMergeRawBurstToFile(
        frameBuffers: Array<ByteBuffer>,
        rowStridesBytes: IntArray,
        width: Int,
        height: Int,
        cfaPattern: Int,
        whiteLevel: Float,
        blackLevel: FloatArray,
        wbGains: FloatArray,
        ccm: FloatArray,
        lscMap: FloatArray?,
        lscWidth: Int,
        lscHeight: Int,
        noiseShotScale: Float,
        noiseReadVar: Float,
        exposureScale: Float,
        shadowBoost: Float,
        chromaDenoise: Float,
        targetEvBias: Float,
        outputPath: String
    ): FloatArray
}
