package com.toruu7.openfilm.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.exifinterface.media.ExifInterface
import com.toruu7.openfilm.session.FilmRollItem
import com.toruu7.openfilm.ui.components.ImportPhotoIcon
import com.toruu7.openfilm.ui.components.MistGlowIcon
import com.toruu7.openfilm.ui.theme.OpenFilmColors
import com.toruu7.openfilm.ui.theme.OpenFilmShapes
import com.toruu7.openfilm.ui.theme.appleClickable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class ContactSheetEntry(
    val id: String,
    val uri: Uri?,
    val proxyPath: String?,
    val label: String,
    val timestampMs: Long,
    val isDeveloping: Boolean
)

/**
 * Apple Photos-inspired 3-column Film Roll Contact Sheet + Darkroom Lightbox + Gallery Import.
 */
@Composable
fun FilmRollOverlay(
    liveItems: List<FilmRollItem>,
    savedPhotos: List<SavedMediaPhoto>,
    onDeletePhoto: (Uri) -> Unit,
    onEditPhoto: (Uri) -> Unit,
    onClose: () -> Unit
) {
    var selectedPhoto by remember { mutableStateOf<ContactSheetEntry?>(null) }
    var confirmDeleteUri by remember { mutableStateOf<Uri?>(null) }
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current

    val galleryPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { pickedUri ->
        if (pickedUri != null) {
            onEditPhoto(pickedUri)
        }
    }

    BackHandler {
        if (selectedPhoto != null) selectedPhoto = null else onClose()
    }

    val entries = remember(liveItems, savedPhotos) {
        val seenUris = HashSet<Uri>()
        val liveEntries = liveItems.mapNotNull { item ->
            if (item.error != null) return@mapNotNull null
            item.savedUri?.let { seenUris.add(it) }
            ContactSheetEntry(
                id = "live_${item.jobId}",
                uri = item.savedUri,
                proxyPath = item.proxyPath,
                label = "${item.cameraName} · ${item.captureTierBadge}",
                timestampMs = item.timestampMs,
                isDeveloping = item.isDeveloping
            )
        }
        val persisted = savedPhotos.mapNotNull { sp ->
            if (seenUris.contains(sp.uri)) return@mapNotNull null
            ContactSheetEntry(
                id = "ms_${sp.uri}",
                uri = sp.uri,
                proxyPath = null,
                label = sp.displayName.removePrefix("OF_").removeSuffix(".jpg"),
                timestampMs = sp.dateTakenMs,
                isDeveloping = false
            )
        }
        liveEntries + persisted
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(OpenFilmColors.PureBlack)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        val active = selectedPhoto
        if (active != null && active.uri != null) {
            // --- APPLE-ROUNDED DARKROOM LIGHTBOX ---
            val fullBmp by produceState<Bitmap?>(initialValue = null, active.uri) {
                value = loadDownsampledBitmap(context, active.uri, maxDim = 2048)
            }
            val dateText = remember(active.timestampMs) {
                SimpleDateFormat("yyyy-MM-dd  HH:mm", Locale.US).format(Date(active.timestampMs))
            }

            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    CircleNavButton(
                        onClick = { selectedPhoto = null }
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = OpenFilmColors.Ivory, modifier = Modifier.size(20.dp))
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(active.label, style = MaterialTheme.typography.labelLarge, color = OpenFilmColors.Ivory)
                        Text(dateText, style = MaterialTheme.typography.labelSmall, color = OpenFilmColors.EngravedSilver)
                    }
                    CircleNavButton(
                        onClick = { confirmDeleteUri = active.uri }
                    ) {
                        Icon(Icons.Default.Delete, contentDescription = "Delete", tint = OpenFilmColors.EngravedSilver, modifier = Modifier.size(20.dp))
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                        .clip(OpenFilmShapes.Card),
                    contentAlignment = Alignment.Center
                ) {
                    if (fullBmp != null) {
                        Image(
                            bitmap = fullBmp!!.asImageBitmap(),
                            contentDescription = active.label,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(OpenFilmShapes.Card)
                        )
                    } else {
                        CircularProgressIndicator(color = OpenFilmColors.MeterAmber, strokeWidth = 2.dp)
                    }
                }

                // Floating Apple Capsule Action Bar: Edit (Liit Darkroom), Share, Open
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 14.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(OpenFilmColors.DeckSurface)
                            .border(0.75.dp, OpenFilmColors.SubtleRim, CircleShape)
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Primary Edit Pill -> Liit Darkroom Studio
                        Row(
                            modifier = Modifier
                                .height(42.dp)
                                .clip(CircleShape)
                                .background(OpenFilmColors.MeterAmber)
                                .appleClickable(pressedScale = 0.94f) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onEditPhoto(active.uri)
                                }
                                .padding(horizontal = 18.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            MistGlowIcon(tint = OpenFilmColors.PureBlack, size = 18.dp)
                            Text("Edit & Glow", style = MaterialTheme.typography.labelLarge, color = OpenFilmColors.PureBlack)
                        }

                        CircleNavButton(
                            bg = OpenFilmColors.ElevatedCapsule,
                            onClick = {
                                val share = Intent(Intent.ACTION_SEND).apply {
                                    type = "image/jpeg"
                                    putExtra(Intent.EXTRA_STREAM, active.uri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                runCatching { context.startActivity(Intent.createChooser(share, "Share Photo")) }
                            }
                        ) {
                            Icon(Icons.Default.Share, contentDescription = "Share", tint = OpenFilmColors.Ivory, modifier = Modifier.size(19.dp))
                        }

                        CircleNavButton(
                            bg = OpenFilmColors.ElevatedCapsule,
                            onClick = {
                                val open = Intent(Intent.ACTION_VIEW).apply {
                                    setDataAndType(active.uri, "image/jpeg")
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                runCatching { context.startActivity(open) }
                            }
                        ) {
                            Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = "Open in Gallery", tint = OpenFilmColors.Ivory, modifier = Modifier.size(19.dp))
                        }
                    }
                }
            }
        } else {
            // --- APPLE-ROUNDED 3-COLUMN CONTACT SHEET ---
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    CircleNavButton(onClick = onClose) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close Roll", tint = OpenFilmColors.Ivory, modifier = Modifier.size(20.dp))
                    }
                    Text(
                        text = "Film Roll (${entries.size})",
                        style = MaterialTheme.typography.titleMedium,
                        color = OpenFilmColors.Ivory
                    )
                    // Import any gallery photo straight into the Liit Darkroom Editor
                    Row(
                        modifier = Modifier
                            .height(40.dp)
                            .clip(CircleShape)
                            .background(OpenFilmColors.DeckSurface)
                            .border(0.75.dp, OpenFilmColors.SubtleRim, CircleShape)
                            .appleClickable(pressedScale = 0.93f) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                galleryPicker.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            }
                            .padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ImportPhotoIcon(tint = OpenFilmColors.MeterAmber, size = 18.dp)
                        Text("Import", style = MaterialTheme.typography.labelLarge, color = OpenFilmColors.Ivory)
                    }
                }

                if (entries.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("No photos exposed yet", style = MaterialTheme.typography.titleMedium, color = OpenFilmColors.Ivory)
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "Shoot a frame or import from Gallery to apply Glow & film looks.",
                                style = MaterialTheme.typography.bodySmall,
                                color = OpenFilmColors.EngravedSilver
                            )
                            Spacer(Modifier.height(18.dp))
                            Row(
                                modifier = Modifier
                                    .height(44.dp)
                                    .clip(CircleShape)
                                    .background(OpenFilmColors.MeterAmber)
                                    .appleClickable(pressedScale = 0.94f) {
                                        galleryPicker.launch(
                                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                        )
                                    }
                                    .padding(horizontal = 20.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                ImportPhotoIcon(tint = OpenFilmColors.PureBlack, size = 18.dp)
                                Text("Import Photo to Edit", style = MaterialTheme.typography.labelLarge, color = OpenFilmColors.PureBlack)
                            }
                        }
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(3),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(entries, key = { it.id }) { entry ->
                            ContactSheetTile(
                                entry = entry,
                                onClick = {
                                    if (!entry.isDeveloping && entry.uri != null) {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        selectedPhoto = entry
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }

        if (confirmDeleteUri != null) {
            AlertDialog(
                onDismissRequest = { confirmDeleteUri = null },
                shape = OpenFilmShapes.Viewfinder,
                containerColor = OpenFilmColors.DeckSurface,
                titleContentColor = OpenFilmColors.Ivory,
                textContentColor = OpenFilmColors.EngravedSilver,
                title = { Text("Delete photo?") },
                text = { Text("This removes the photo permanently from your Bromide film roll.") },
                confirmButton = {
                    TextButton(onClick = {
                        val target = confirmDeleteUri!!
                        confirmDeleteUri = null
                        selectedPhoto = null
                        onDeletePhoto(target)
                    }) {
                        Text("Delete", color = OpenFilmColors.ShutterRed)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { confirmDeleteUri = null }) {
                        Text("Cancel", color = OpenFilmColors.Ivory)
                    }
                }
            )
        }
    }
}

@Composable
private fun CircleNavButton(
    bg: Color = OpenFilmColors.DeckSurface,
    onClick: () -> Unit,
    content: @Composable () -> Unit
) {
    Box(
        modifier = Modifier
            .size(42.dp)
            .clip(CircleShape)
            .background(bg)
            .border(0.75.dp, OpenFilmColors.SubtleRim, CircleShape)
            .appleClickable(pressedScale = 0.90f, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

@Composable
private fun ContactSheetTile(
    entry: ContactSheetEntry,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val thumb by produceState<Bitmap?>(initialValue = null, entry.uri, entry.proxyPath) {
        value = when {
            entry.uri != null -> loadDownsampledBitmap(context, entry.uri, maxDim = 380)
            entry.proxyPath != null && File(entry.proxyPath).exists() -> withContext(Dispatchers.IO) {
                runCatching { BitmapFactory.decodeFile(entry.proxyPath) }.getOrNull()
            }
            else -> null
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(OpenFilmShapes.PhotoCell)
            .background(OpenFilmColors.RecessedWell)
            .then(
                if (entry.isDeveloping) Modifier.border(1.5.dp, OpenFilmColors.MeterAmber, OpenFilmShapes.PhotoCell)
                else Modifier.border(0.5.dp, OpenFilmColors.SubtleRim, OpenFilmShapes.PhotoCell)
            )
            .appleClickable(enabled = !entry.isDeveloping && entry.uri != null, pressedScale = 0.95f, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        if (thumb != null) {
            Image(
                bitmap = thumb!!.asImageBitmap(),
                contentDescription = entry.label,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
        if (entry.isDeveloping) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.45f)),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    color = OpenFilmColors.MeterAmber,
                    strokeWidth = 2.dp
                )
            }
        }
    }
}

suspend fun loadDownsampledBitmap(context: Context, uri: Uri, maxDim: Int): Bitmap? =
    withContext(Dispatchers.IO) {
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            val maxSrc = maxOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
            var sample = 1
            while (maxSrc / (sample * 2) >= maxDim) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val raw = context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            } ?: return@runCatching null

            // Honor EXIF orientation so imported Gallery photos open upright in Darkroom & Lightbox
            val orientation = context.contentResolver.openInputStream(uri)?.use { ins ->
                runCatching {
                    ExifInterface(ins).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL
                    )
                }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
            } ?: ExifInterface.ORIENTATION_NORMAL

            val matrix = Matrix()
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.postRotate(90f); matrix.postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.postRotate(270f); matrix.postScale(-1f, 1f) }
            }
            if (matrix.isIdentity) {
                raw
            } else {
                val oriented = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
                if (oriented !== raw) raw.recycle()
                oriented
            }
        }.getOrNull()
    }
