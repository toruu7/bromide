package com.toruu7.openfilm.ui

import android.content.Context
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

/** EXIF helpers for darkroom exports: keep the original photo's metadata on the edited copy. */
object DarkroomExif {
    private val COPIED_TAGS = listOf(
        ExifInterface.TAG_DATETIME_ORIGINAL,
        ExifInterface.TAG_DATETIME_DIGITIZED,
        ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
        ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,
        ExifInterface.TAG_MAKE,
        ExifInterface.TAG_MODEL,
        ExifInterface.TAG_LENS_MAKE,
        ExifInterface.TAG_LENS_MODEL,
        ExifInterface.TAG_F_NUMBER,
        ExifInterface.TAG_EXPOSURE_TIME,
        ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
        ExifInterface.TAG_FOCAL_LENGTH,
        ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
        ExifInterface.TAG_FLASH,
        ExifInterface.TAG_WHITE_BALANCE,
        ExifInterface.TAG_EXPOSURE_BIAS_VALUE,
        ExifInterface.TAG_ARTIST,
        ExifInterface.TAG_COPYRIGHT,
        ExifInterface.TAG_IMAGE_DESCRIPTION,
        ExifInterface.TAG_GPS_LATITUDE,
        ExifInterface.TAG_GPS_LATITUDE_REF,
        ExifInterface.TAG_GPS_LONGITUDE,
        ExifInterface.TAG_GPS_LONGITUDE_REF,
        ExifInterface.TAG_GPS_ALTITUDE,
        ExifInterface.TAG_GPS_ALTITUDE_REF,
        ExifInterface.TAG_GPS_TIMESTAMP,
        ExifInterface.TAG_GPS_DATESTAMP
    )

    /**
     * Copies capture metadata from [source] onto the JPEG at [target]. Orientation is reset to
     * normal because darkroom renders are already upright, and Software names this app.
     */
    fun copy(context: Context, source: Uri, target: File, software: String) {
        val src = context.contentResolver.openInputStream(source)?.use { ExifInterface(it) } ?: return
        val dst = ExifInterface(target.absolutePath)
        for (tag in COPIED_TAGS) {
            src.getAttribute(tag)?.let { dst.setAttribute(tag, it) }
        }
        val dateOriginal = src.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
        if (dateOriginal != null) dst.setAttribute(ExifInterface.TAG_DATETIME, dateOriginal)
        dst.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
        dst.setAttribute(ExifInterface.TAG_SOFTWARE, software)
        dst.saveAttributes()
    }

    /** When the photo was taken (EXIF DateTimeOriginal, then DateTime), in local time, or null. */
    fun captureTimestampMs(context: Context, uri: Uri): Long? = runCatching {
        val exif = context.contentResolver.openInputStream(uri)?.use { ExifInterface(it) } ?: return@runCatching null
        val raw = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
            ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
            ?: return@runCatching null
        SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).parse(raw.trim())?.time
    }.getOrNull()
}
