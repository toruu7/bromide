package com.toruu7.openfilm.filmpack

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class ParsedLut3D(
    val size: Int,
    val domainMin: FloatArray,
    val domainMax: FloatArray,
    /**
     * Packed RGBA float32 [size * size * size * 4] ready for GL_RGB16F/RGBA16F or RGBA32F upload.
     * Index order matches standard .cube (R varies fastest, then G, then B).
     */
    val rgbaFloats: FloatArray
)

data class ValidationIssue(
    val source: String,
    val field: String,
    val expected: String,
    val actual: String
)

/**
 * Hardened .cube 3D LUT parser with strict bounds validation and binary disk caching
 * to avoid 50-250 ms ASCII parse stutters when switching cameras.
 */
object CubeLutParser {
    private const val MAX_LUT_SIZE = 65
    private const val BINARY_CACHE_MAGIC = 0x3454554C // "LUT4" (bumped after v2 filmic dye-matrix LUT upgrade)

    fun parseOrLoadCached(
        cacheDir: File,
        cacheKey: String,
        streamProvider: () -> InputStream
    ): ParsedLut3D {
        val safeKey = cacheKey.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val cacheFile = File(cacheDir, "$safeKey.lut3bin")
        if (cacheFile.exists() && cacheFile.length() > 16) {
            readBinaryCache(cacheFile)?.let { return it }
        }
        val parsed = streamProvider().use { parseCube(it, cacheKey) }
        runCatching { writeBinaryCache(cacheFile, parsed) }
        return parsed
    }

    fun parseCube(input: InputStream, sourceName: String): ParsedLut3D {
        var size = -1
        var domainMin = floatArrayOf(0f, 0f, 0f)
        var domainMax = floatArrayOf(1f, 1f, 1f)
        var out: FloatArray? = null
        var cursor = 0
        var lineNo = 0

        input.bufferedReader().useLines { lines ->
            for (rawLine in lines) {
                lineNo++
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("#")) continue

                when {
                    line.startsWith("TITLE", ignoreCase = true) -> continue
                    line.startsWith("LUT_3D_SIZE", ignoreCase = true) -> {
                        val parts = line.split(Regex("\\s+"))
                        val parsedSize = parts.getOrNull(1)?.toIntOrNull()
                            ?: throw IllegalArgumentException("$sourceName:$lineNo invalid LUT_3D_SIZE: $line")
                        if (parsedSize !in 2..MAX_LUT_SIZE) {
                            throw IllegalArgumentException(
                                "$sourceName:$lineNo LUT_3D_SIZE=$parsedSize out of range [2..$MAX_LUT_SIZE]"
                            )
                        }
                        size = parsedSize
                        out = FloatArray(size * size * size * 4)
                    }
                    line.startsWith("DOMAIN_MIN", ignoreCase = true) -> {
                        domainMin = parseTriplet(line.substringAfter("DOMAIN_MIN").trim(), sourceName, lineNo)
                    }
                    line.startsWith("DOMAIN_MAX", ignoreCase = true) -> {
                        domainMax = parseTriplet(line.substringAfter("DOMAIN_MAX").trim(), sourceName, lineNo)
                    }
                    line.startsWith("LUT_1D_SIZE", ignoreCase = true) -> {
                        throw IllegalArgumentException("$sourceName:$lineNo 1D LUTs are not supported; expected LUT_3D_SIZE")
                    }
                    else -> {
                        val arr = out ?: throw IllegalArgumentException(
                            "$sourceName:$lineNo encountered RGB data before LUT_3D_SIZE header"
                        )
                        val expectedTotal = size * size * size * 4
                        if (cursor + 4 > expectedTotal) {
                            throw IllegalArgumentException("$sourceName:$lineNo extra entries beyond ${size}x${size}x${size}")
                        }
                        val rgb = parseTriplet(line, sourceName, lineNo)
                        arr[cursor++] = rgb[0].coerceIn(0f, 2f)
                        arr[cursor++] = rgb[1].coerceIn(0f, 2f)
                        arr[cursor++] = rgb[2].coerceIn(0f, 2f)
                        arr[cursor++] = 1f
                    }
                }
            }
        }

        val finalArr = out ?: throw IllegalArgumentException("$sourceName missing LUT_3D_SIZE")
        val expectedEntries = size * size * size
        val actualEntries = cursor / 4
        if (actualEntries != expectedEntries) {
            throw IllegalArgumentException(
                "$sourceName incomplete LUT: expected $expectedEntries entries, got $actualEntries"
            )
        }
        return ParsedLut3D(size = size, domainMin = domainMin, domainMax = domainMax, rgbaFloats = finalArr)
    }

    private fun parseTriplet(text: String, source: String, lineNo: Int): FloatArray {
        val parts = text.split(Regex("\\s+"))
        if (parts.size < 3) {
            throw IllegalArgumentException("$source:$lineNo expected 3 floats, got '$text'")
        }
        val r = parts[0].toFloatOrNull()
        val g = parts[1].toFloatOrNull()
        val b = parts[2].toFloatOrNull()
        if (r == null || g == null || b == null || !r.isFinite() || !g.isFinite() || !b.isFinite()) {
            throw IllegalArgumentException("$source:$lineNo non-finite float in '$text'")
        }
        return floatArrayOf(r, g, b)
    }

    private fun writeBinaryCache(file: File, lut: ParsedLut3D) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        val bb = ByteBuffer.allocate(16 + lut.rgbaFloats.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(BINARY_CACHE_MAGIC)
        bb.putInt(lut.size)
        bb.putFloat(lut.domainMin[0])
        bb.putFloat(lut.domainMax[0])
        for (v in lut.rgbaFloats) bb.putFloat(v)
        BufferedOutputStream(FileOutputStream(tmp)).use { it.write(bb.array()) }
        if (!tmp.renameTo(file)) {
            file.writeBytes(bb.array())
            tmp.delete()
        }
    }

    private fun readBinaryCache(file: File): ParsedLut3D? = runCatching {
        val bytes = BufferedInputStream(FileInputStream(file)).use { it.readBytes() }
        if (bytes.size < 16) return null
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (bb.int != BINARY_CACHE_MAGIC) return null
        val size = bb.int
        if (size !in 2..MAX_LUT_SIZE) return null
        val dMin = bb.float
        val dMax = bb.float
        val count = size * size * size * 4
        if (bytes.size != 16 + count * 4) return null
        val floats = FloatArray(count) { bb.float }
        ParsedLut3D(
            size = size,
            domainMin = floatArrayOf(dMin, dMin, dMin),
            domainMax = floatArrayOf(dMax, dMax, dMax),
            rgbaFloats = floats
        )
    }.getOrNull()
}
