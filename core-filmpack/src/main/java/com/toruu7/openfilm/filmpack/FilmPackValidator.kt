package com.toruu7.openfilm.filmpack

import java.io.File
import java.util.zip.ZipInputStream

/**
 * Validates LookManifest, CameraProfile, and external .filmpack zip archives (zip-slip & size caps).
 */
object FilmPackValidator {
    const val SUPPORTED_SCHEMA_VERSION = 1
    const val MAX_UNCOMPRESSED_PACK_BYTES = 25L * 1024L * 1024L

    fun validateLook(manifest: LookManifest): List<ValidationIssue> = buildList {
        if (manifest.schemaVersion != SUPPORTED_SCHEMA_VERSION) {
            add(ValidationIssue(manifest.id, "schemaVersion", "$SUPPORTED_SCHEMA_VERSION", "${manifest.schemaVersion}"))
        }
        if (manifest.id.isBlank()) {
            add(ValidationIssue("unknown", "id", "non-blank", "blank"))
        }
        if (manifest.contrast !in 0.5f..2.0f) {
            add(ValidationIssue(manifest.id, "contrast", "[0.5..2.0]", "${manifest.contrast}"))
        }
        if (manifest.saturation !in 0.0f..2.5f) {
            add(ValidationIssue(manifest.id, "saturation", "[0.0..2.5]", "${manifest.saturation}"))
        }
        if (manifest.halation.strength !in 0.0f..1.5f) {
            add(ValidationIssue(manifest.id, "halation.strength", "[0.0..1.5]", "${manifest.halation.strength}"))
        }
        if (manifest.grain.intensity !in 0.0f..1.0f) {
            add(ValidationIssue(manifest.id, "grain.intensity", "[0.0..1.0]", "${manifest.grain.intensity}"))
        }
    }

    fun safeExtractFilmPack(zipFile: File, targetDir: File): Result<File> = runCatching {
        val canonicalTarget = targetDir.canonicalFile
        canonicalTarget.mkdirs()
        var totalBytes = 0L
        val buffer = ByteArray(8192)

        ZipInputStream(zipFile.inputStream().buffered()).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                val dest = File(canonicalTarget, entry.name).canonicalFile
                if (!dest.path.startsWith(canonicalTarget.path + File.separator)) {
                    throw SecurityException("Zip-slip attempt blocked: ${entry.name}")
                }
                if (entry.isDirectory) {
                    dest.mkdirs()
                } else {
                    dest.parentFile?.mkdirs()
                    dest.outputStream().buffered().use { out ->
                        while (true) {
                            val n = zis.read(buffer)
                            if (n <= 0) break
                            totalBytes += n
                            if (totalBytes > MAX_UNCOMPRESSED_PACK_BYTES) {
                                throw IllegalArgumentException(".filmpack exceeds $MAX_UNCOMPRESSED_PACK_BYTES byte limit")
                            }
                            out.write(buffer, 0, n)
                        }
                    }
                }
                zis.closeEntry()
            }
        }
        canonicalTarget
    }
}
