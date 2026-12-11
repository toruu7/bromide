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
    private const val BINARY_CACHE_MAGIC = 0x3454554C // "LUT4" (legacy float32 disk cache)
    private const val BINARY_LUT5_MAGIC = 0x3554554C  // "LUT5" (compact 16-bit fixed-point RGB in [0..2.0], ~4x smaller & instant load)
    private const val LUT5_MAX_VALUE = 2.0f

    fun parseOrLoadCached(
        cacheDir: File,
        cacheKey: String,
        streamProvider: () -> InputStream
    ): ParsedLut3D {
        // Fast path for pre-compiled binary .lut5 assets: direct ~1 ms decode with zero disk cache duplication!
        if (cacheKey.endsWith(".lut5", ignoreCase = true)) {
            return streamProvider().use { parseStream(it, cacheKey) }
        }
        val safeKey = cacheKey.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val cacheFile = File(cacheDir, "$safeKey.lut3bin")
        if (cacheFile.exists() && cacheFile.length() > 16) {
            readBinaryCache(cacheFile)?.let { return it }
        }
        val parsed = streamProvider().use { parseStream(it, cacheKey) }
        runCatching { writeBinaryCache(cacheFile, parsed) }
        return parsed
    }

    /**
     * Auto-detects compact binary LUT5 vs ASCII .cube streams.
     */
    fun parseStream(input: InputStream, sourceName: String): ParsedLut3D {
        val bis = if (input is BufferedInputStream) input else BufferedInputStream(input, 16 * 1024)
        bis.mark(8)
        val hdr = ByteArray(4)
        val read = bis.read(hdr)
        bis.reset()
        if (read == 4) {
            val magic = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN).int
            if (magic == BINARY_LUT5_MAGIC) {
                return parseBinaryLut5(bis, sourceName)
            }
        }
        return parseCube(bis, sourceName)
    }

    fun encodeBinaryLut5(lut: ParsedLut3D): ByteArray {
        val entries = lut.size * lut.size * lut.size
        val bb = ByteBuffer.allocate(16 + entries * 6).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(BINARY_LUT5_MAGIC)
        bb.putInt(lut.size)
        bb.putFloat(lut.domainMin[0])
        bb.putFloat(lut.domainMax[0])
        val scale = 65535.0f / LUT5_MAX_VALUE
        var idx = 0
        for (i in 0 until entries) {
            val r = (lut.rgbaFloats[idx].coerceIn(0f, LUT5_MAX_VALUE) * scale + 0.5f).toInt().coerceIn(0, 65535)
            val g = (lut.rgbaFloats[idx + 1].coerceIn(0f, LUT5_MAX_VALUE) * scale + 0.5f).toInt().coerceIn(0, 65535)
            val b = (lut.rgbaFloats[idx + 2].coerceIn(0f, LUT5_MAX_VALUE) * scale + 0.5f).toInt().coerceIn(0, 65535)
            idx += 4
            bb.putShort(r.toShort())
            bb.putShort(g.toShort())
            bb.putShort(b.toShort())
        }
        return bb.array()
    }

    private fun parseBinaryLut5(input: InputStream, sourceName: String): ParsedLut3D {
        val bytes = input.readBytes()
        require(bytes.size >= 16) { "$sourceName truncated LUT5 header" }
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val magic = bb.int
        require(magic == BINARY_LUT5_MAGIC) { "$sourceName invalid LUT5 magic" }
        val size = bb.int
        require(size in 2..MAX_LUT_SIZE) { "$sourceName LUT5 size=$size out of range [2..$MAX_LUT_SIZE]" }
        val dMin = bb.float
        val dMax = bb.float
        val entries = size * size * size
        require(bytes.size == 16 + entries * 6) {
            "$sourceName LUT5 length mismatch: expected ${16 + entries * 6}, got ${bytes.size}"
        }
        val invScale = LUT5_MAX_VALUE / 65535.0f
        val floats = FloatArray(entries * 4)
        var outIdx = 0
        for (i in 0 until entries) {
            val r = bb.short.toInt() and 0xFFFF
            val g = bb.short.toInt() and 0xFFFF
            val b = bb.short.toInt() and 0xFFFF
            floats[outIdx++] = r * invScale
            floats[outIdx++] = g * invScale
            floats[outIdx++] = b * invScale
            floats[outIdx++] = 1.0f
        }
        return ParsedLut3D(
            size = size,
            domainMin = floatArrayOf(dMin, dMin, dMin),
            domainMax = floatArrayOf(dMax, dMax, dMax),
            rgbaFloats = floats
        )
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
                // Drop a UTF-8 byte-order mark (common in Windows-exported LUTs) and trailing comments
                val line = rawLine.removePrefix("\uFEFF").substringBefore('#').trim()
                if (line.isEmpty()) continue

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
                    line.startsWith("LUT_3D_INPUT_RANGE", ignoreCase = true) -> {
                        // DaVinci Resolve form: "LUT_3D_INPUT_RANGE <min> <max>", same range on all channels
                        val parts = line.split(Regex("\\s+"))
                        val lo = parts.getOrNull(1)?.toFloatOrNull()
                        val hi = parts.getOrNull(2)?.toFloatOrNull()
                        if (lo == null || hi == null || !lo.isFinite() || !hi.isFinite() || hi <= lo) {
                            throw IllegalArgumentException("$sourceName:$lineNo invalid LUT_3D_INPUT_RANGE: $line")
                        }
                        domainMin = floatArrayOf(lo, lo, lo)
                        domainMax = floatArrayOf(hi, hi, hi)
                    }
                    line[0].isLetter() -> {
                        // Unknown keyword (e.g. LUT_1D_INPUT_RANGE, vendor metadata): ignore rather than
                        // misreading it as an RGB row and rejecting an otherwise valid file
                        continue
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
        for (c in 0 until 3) {
            if (domainMax[c] <= domainMin[c]) {
                throw IllegalArgumentException(
                    "$sourceName DOMAIN_MAX must be greater than DOMAIN_MIN (channel $c: ${domainMin[c]} .. ${domainMax[c]})"
                )
            }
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
