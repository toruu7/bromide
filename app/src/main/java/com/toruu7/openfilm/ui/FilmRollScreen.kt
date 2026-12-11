package com.toruu7.openfilm.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.net.Uri
import android.util.LruCache
import android.util.Size
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.exifinterface.media.ExifInterface
import com.toruu7.openfilm.session.FilmRollItem
import com.toruu7.openfilm.ui.components.CheckmarkIcon
import com.toruu7.openfilm.ui.components.ImportPhotoIcon
import com.toruu7.openfilm.ui.components.MistGlowIcon
import com.toruu7.openfilm.ui.theme.OpenFilmColors
import com.toruu7.openfilm.ui.theme.OpenFilmMotion
import com.toruu7.openfilm.ui.theme.OpenFilmShapes
import com.toruu7.openfilm.ui.theme.appleClickable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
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
 * Apple Photos-inspired 3-column Film Roll Contact Sheet with Multi-Select (tap Select or long-press tile),
 * batch Delete / Share, Darkroom Lightbox, and Gallery Import.
 */
@Composable
fun FilmRollOverlay(
    liveItems: List<FilmRollItem>,
    savedPhotos: List<SavedMediaPhoto>,
    onDeletePhotos: suspend (List<Uri>) -> IntentSender?,
    onRefreshRoll: () -> Unit,
    onEditPhoto: (Uri) -> Unit,
    onClose: () -> Unit,
    onApplyEdit: (suspend (List<Uri>, com.toruu7.openfilm.filmpack.DarkroomAdjustments, String) -> Int)? = null
) {
    var lightboxOpenUri by remember { mutableStateOf<Uri?>(null) }
    var isSelectionMode by remember { mutableStateOf(false) }
    var selectedUris by remember { mutableStateOf<Set<Uri>>(emptySet()) }
    var confirmDeleteUris by remember { mutableStateOf<List<Uri>?>(null) }
    var applyingEdit by remember { mutableStateOf(false) }

    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    val galleryPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { pickedUri ->
        if (pickedUri != null) {
            onEditPhoto(pickedUri)
        }
    }

    // Android 11+ Scoped Storage consent fallback for deleting older non-app-owned MediaStore files
    val deleteConsentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            selectedUris = emptySet()
            isSelectionMode = false
        }
        onRefreshRoll()
    }

    BackHandler {
        when {
            lightboxOpenUri != null -> lightboxOpenUri = null
            isSelectionMode -> {
                isSelectionMode = false
                selectedUris = emptySet()
            }
            else -> onClose()
        }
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

    val viewableEntries = remember(entries) {
        entries.filter { !it.isDeveloping && it.uri != null }
    }
    val selectableUris = remember(viewableEntries) {
        viewableEntries.mapNotNull { it.uri }
    }

    fun executeBatchDelete(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val uriSet = uris.toSet()
        // If deleting current lightbox photo, smoothly advance to the adjacent remaining photo (or close if none left)
        if (lightboxOpenUri in uriSet) {
            val curIdx = viewableEntries.indexOfFirst { it.uri == lightboxOpenUri }
            val remaining = viewableEntries.filter { it.uri !in uriSet }
            lightboxOpenUri = if (remaining.isEmpty()) {
                null
            } else {
                remaining[curIdx.coerceIn(0, remaining.lastIndex)].uri
            }
        }
        selectedUris = selectedUris - uriSet
        if (selectedUris.isEmpty()) {
            isSelectionMode = false
        }
        scope.launch {
            val consentSender = onDeletePhotos(uris)
            if (consentSender != null) {
                runCatching {
                    deleteConsentLauncher.launch(IntentSenderRequest.Builder(consentSender).build())
                }
            }
        }
    }

    fun shareUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val intent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).apply {
                type = "image/jpeg"
                putExtra(Intent.EXTRA_STREAM, uris.first())
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "image/jpeg"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        runCatching {
            context.startActivity(
                Intent.createChooser(intent, if (uris.size == 1) "Share Photo" else "Share ${uris.size} Photos")
            )
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(OpenFilmColors.PureBlack)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        val openUri = lightboxOpenUri
        if (openUri != null && viewableEntries.isNotEmpty()) {
            // --- APPLE PHOTOS HORIZONTAL-SWIPE LIGHTBOX ---
            val initialIdx = remember(openUri, viewableEntries.size) {
                viewableEntries.indexOfFirst { it.uri == openUri }.coerceAtLeast(0)
            }
            val pagerState = rememberPagerState(
                initialPage = initialIdx,
                pageCount = { viewableEntries.size }
            )
            // Keep lightboxOpenUri synchronized as user swipes left/right
            LaunchedEffect(pagerState.currentPage, viewableEntries) {
                val cur = viewableEntries.getOrNull(pagerState.currentPage)?.uri
                if (cur != null && cur != lightboxOpenUri) {
                    lightboxOpenUri = cur
                }
            }
            val active = viewableEntries.getOrNull(pagerState.currentPage) ?: viewableEntries.first()
            val activeUri = active.uri!!
            val dateText = remember(active.timestampMs, pagerState.currentPage, viewableEntries.size) {
                val d = SimpleDateFormat("MMM d · HH:mm", Locale.US).format(Date(active.timestampMs))
                if (viewableEntries.size > 1) "${pagerState.currentPage + 1} of ${viewableEntries.size}  ·  $d" else d
            }

            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    CircleNavButton(onClick = { lightboxOpenUri = null }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = OpenFilmColors.Ivory, modifier = Modifier.size(20.dp))
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(active.label, style = MaterialTheme.typography.labelLarge, color = OpenFilmColors.Ivory)
                        Text(dateText, style = MaterialTheme.typography.labelSmall, color = OpenFilmColors.EngravedSilver)
                    }
                    CircleNavButton(onClick = { confirmDeleteUris = listOf(activeUri) }) {
                        Icon(Icons.Default.Delete, contentDescription = "Delete", tint = OpenFilmColors.EngravedSilver, modifier = Modifier.size(20.dp))
                    }
                }

                HorizontalPager(
                    state = pagerState,
                    beyondViewportPageCount = 1,
                    pageSpacing = 12.dp,
                    key = { idx -> viewableEntries.getOrNull(idx)?.id ?: idx },
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                ) { page ->
                    val pageEntry = viewableEntries.getOrNull(page)
                    val pageUri = pageEntry?.uri
                    val fullBmp by produceState<Bitmap?>(initialValue = null, pageUri) {
                        value = pageUri?.let { loadDownsampledBitmap(context, it, maxDim = 2048) }
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 12.dp, vertical = 4.dp)
                            .clip(OpenFilmShapes.Card),
                        contentAlignment = Alignment.Center
                    ) {
                        if (fullBmp != null) {
                            Image(
                                bitmap = fullBmp!!.asImageBitmap(),
                                contentDescription = pageEntry?.label ?: "Photo",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(OpenFilmShapes.Card)
                            )
                        } else {
                            CircularProgressIndicator(color = OpenFilmColors.MeterAmber, strokeWidth = 2.dp)
                        }
                    }
                }

                // Floating Apple Capsule Action Bar: Edit (Liit Darkroom), Share, Open: pure tonal chrome, zero AI borders!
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
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier
                                .height(42.dp)
                                .clip(CircleShape)
                                .background(OpenFilmColors.MeterAmber)
                                .appleClickable(pressedScale = 0.94f) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onEditPhoto(activeUri)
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
                            onClick = { shareUris(listOf(activeUri)) }
                        ) {
                            Icon(Icons.Default.Share, contentDescription = "Share", tint = OpenFilmColors.Ivory, modifier = Modifier.size(19.dp))
                        }

                        CircleNavButton(
                            bg = OpenFilmColors.ElevatedCapsule,
                            onClick = {
                                val open = Intent(Intent.ACTION_VIEW).apply {
                                    setDataAndType(activeUri, "image/jpeg")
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
            // --- APPLE-ROUNDED 3-COLUMN CONTACT SHEET WITH MULTI-SELECT ---
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    if (isSelectionMode) {
                        val allSelected = selectableUris.isNotEmpty() && selectedUris.size == selectableUris.size
                        HeaderActionPill(
                            label = if (allSelected) "Deselect" else "Select All",
                            accent = false,
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                selectedUris = if (allSelected) emptySet() else selectableUris.toSet()
                            }
                        )
                        Text(
                            text = if (selectedUris.isEmpty()) "Select Items" else "${selectedUris.size} Selected",
                            style = MaterialTheme.typography.titleMedium,
                            color = OpenFilmColors.Ivory
                        )
                        HeaderActionPill(
                            label = "Cancel",
                            accent = false,
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                isSelectionMode = false
                                selectedUris = emptySet()
                            }
                        )
                    } else {
                        CircleNavButton(onClick = onClose) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close Roll", tint = OpenFilmColors.Ivory, modifier = Modifier.size(20.dp))
                        }
                        Text(
                            text = "Film Roll (${entries.size})",
                            style = MaterialTheme.typography.titleMedium,
                            color = OpenFilmColors.Ivory
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (selectableUris.isNotEmpty()) {
                                HeaderActionPill(
                                    label = "Select",
                                    accent = false,
                                    onClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        isSelectionMode = true
                                        selectedUris = emptySet()
                                    }
                                )
                            }
                            Row(
                                modifier = Modifier
                                    .height(38.dp)
                                    .clip(CircleShape)
                                    .background(OpenFilmColors.DeckSurface)
                                    .semantics {
                                        contentDescription = "Import Photo"
                                        role = Role.Button
                                    }
                                    .appleClickable(pressedScale = 0.93f) {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        galleryPicker.launch(
                                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                        )
                                    }
                                    .padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                ImportPhotoIcon(tint = OpenFilmColors.MeterAmber, size = 16.dp)
                                Text("Import", style = MaterialTheme.typography.labelMedium, color = OpenFilmColors.Ivory)
                            }
                        }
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
                        contentPadding = PaddingValues(
                            start = 10.dp,
                            end = 10.dp,
                            top = 6.dp,
                            bottom = if (isSelectionMode) 96.dp else 18.dp
                        ),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(entries, key = { it.id }) { entry ->
                            val isSelected = entry.uri != null && entry.uri in selectedUris
                            ContactSheetTile(
                                entry = entry,
                                selectionMode = isSelectionMode,
                                isSelected = isSelected,
                                onClick = {
                                    val uri = entry.uri ?: return@ContactSheetTile
                                    if (entry.isDeveloping) return@ContactSheetTile
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    if (isSelectionMode) {
                                        selectedUris = if (uri in selectedUris) selectedUris - uri else selectedUris + uri
                                    } else {
                                        lightboxOpenUri = uri
                                    }
                                },
                                onLongClick = {
                                    val uri = entry.uri ?: return@ContactSheetTile
                                    if (entry.isDeveloping) return@ContactSheetTile
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    if (!isSelectionMode) {
                                        isSelectionMode = true
                                        selectedUris = setOf(uri)
                                    } else {
                                        selectedUris = if (uri in selectedUris) selectedUris - uri else selectedUris + uri
                                    }
                                }
                            )
                        }
                    }
                }
            }

            // Floating Apple Capsule Multi-Select Action Bar (Share · Edit · Delete)
            AnimatedVisibility(
                visible = isSelectionMode,
                enter = fadeIn(tween(150, easing = OpenFilmMotion.EaseOutStrong)) +
                    slideInVertically(tween(200, easing = OpenFilmMotion.EaseOutStrong)) { it / 2 },
                exit = fadeOut(tween(120, easing = OpenFilmMotion.EaseOutStrong)) +
                    slideOutVertically(tween(150, easing = OpenFilmMotion.EaseOutStrong)) { it / 2 },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 18.dp)
            ) {
                val hasSelection = selectedUris.isNotEmpty()
                val singleSelected = if (selectedUris.size == 1) selectedUris.first() else null
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(OpenFilmColors.GlassBackdrop)
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Batch Share
                    CircleNavButton(
                        bg = OpenFilmColors.ElevatedCapsule,
                        enabled = hasSelection,
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            shareUris(selectedUris.toList())
                        }
                    ) {
                        Icon(
                            Icons.Default.Share,
                            contentDescription = "Share Selected",
                            tint = if (hasSelection) OpenFilmColors.Ivory else OpenFilmColors.DimMarking,
                            modifier = Modifier.size(19.dp)
                        )
                    }

                    // Quick Edit in Darkroom (enabled when 1 photo is selected)
                    if (singleSelected != null) {
                        Row(
                            modifier = Modifier
                                .height(42.dp)
                                .clip(CircleShape)
                                .background(OpenFilmColors.MeterAmber)
                                .appleClickable(pressedScale = 0.94f) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    isSelectionMode = false
                                    selectedUris = emptySet()
                                    onEditPhoto(singleSelected)
                                }
                                .padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            MistGlowIcon(tint = OpenFilmColors.PureBlack, size = 17.dp)
                            Text("Edit", style = MaterialTheme.typography.labelLarge, color = OpenFilmColors.PureBlack)
                        }
                    }

                    // Paste the edit copied in the Darkroom onto every selected photo (saved as new copies)
                    val copiedEdit = DarkroomClipboard.adjustments
                    if (onApplyEdit != null && copiedEdit != null && hasSelection) {
                        Row(
                            modifier = Modifier
                                .height(42.dp)
                                .clip(CircleShape)
                                .background(OpenFilmColors.ElevatedCapsule)
                                .appleClickable(enabled = !applyingEdit, pressedScale = 0.94f) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    val targets = selectedUris.toList()
                                    val tag = DarkroomClipboard.tag
                                    applyingEdit = true
                                    scope.launch {
                                        try {
                                            onApplyEdit(targets, copiedEdit, tag)
                                        } finally {
                                            applyingEdit = false
                                            isSelectionMode = false
                                            selectedUris = emptySet()
                                            onRefreshRoll()
                                        }
                                    }
                                }
                                .padding(horizontal = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (applyingEdit) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(15.dp),
                                    color = OpenFilmColors.MeterAmber,
                                    strokeWidth = 2.dp
                                )
                            } else {
                                MistGlowIcon(tint = OpenFilmColors.Ivory, size = 17.dp)
                            }
                            Text("Paste Edit", style = MaterialTheme.typography.labelLarge, color = OpenFilmColors.Ivory)
                        }
                    }

                    // Batch Delete Pill: tonal red fill, zero AI stroke
                    Row(
                        modifier = Modifier
                            .height(42.dp)
                            .clip(CircleShape)
                            .background(if (hasSelection) OpenFilmColors.ShutterRed.copy(alpha = 0.22f) else OpenFilmColors.ElevatedCapsule)
                            .semantics {
                                contentDescription = "Delete Selected"
                                role = Role.Button
                            }
                            .appleClickable(enabled = hasSelection, pressedScale = 0.94f) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                confirmDeleteUris = selectedUris.toList()
                            }
                            .padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            Icons.Default.Delete,
                            contentDescription = null,
                            tint = if (hasSelection) OpenFilmColors.ShutterRed else OpenFilmColors.DimMarking,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = if (hasSelection) "Delete (${selectedUris.size})" else "Delete",
                            style = MaterialTheme.typography.labelLarge,
                            color = if (hasSelection) OpenFilmColors.ShutterRed else OpenFilmColors.DimMarking
                        )
                    }
                }
            }
        }

        val pendingDeletes = confirmDeleteUris
        if (!pendingDeletes.isNullOrEmpty()) {
            val count = pendingDeletes.size
            AlertDialog(
                onDismissRequest = { confirmDeleteUris = null },
                shape = OpenFilmShapes.Viewfinder,
                containerColor = OpenFilmColors.DeckSurface,
                titleContentColor = OpenFilmColors.Ivory,
                textContentColor = OpenFilmColors.EngravedSilver,
                title = { Text(if (count == 1) "Delete photo?" else "Delete $count photos?") },
                text = {
                    Text(
                        if (count == 1) "This removes the photo permanently from your Bromide film roll."
                        else "This removes $count selected photos permanently from your Bromide film roll."
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        val targets = pendingDeletes
                        confirmDeleteUris = null
                        executeBatchDelete(targets)
                    }) {
                        Text(if (count == 1) "Delete" else "Delete $count", color = OpenFilmColors.ShutterRed)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { confirmDeleteUris = null }) {
                        Text("Cancel", color = OpenFilmColors.Ivory)
                    }
                }
            )
        }
    }
}

@Composable
private fun HeaderActionPill(
    label: String,
    accent: Boolean,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .height(38.dp)
            .clip(CircleShape)
            .background(if (accent) OpenFilmColors.MeterAmber else OpenFilmColors.DeckSurface)
            .appleClickable(pressedScale = 0.93f, onClick = onClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (accent) OpenFilmColors.PureBlack else OpenFilmColors.Ivory
        )
    }
}

@Composable
private fun CircleNavButton(
    bg: Color = OpenFilmColors.DeckSurface,
    enabled: Boolean = true,
    onClick: () -> Unit,
    content: @Composable () -> Unit
) {
    Box(
        modifier = Modifier
            .size(42.dp)
            .clip(CircleShape)
            .background(bg)
            .appleClickable(enabled = enabled, pressedScale = 0.90f, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ContactSheetTile(
    entry: ContactSheetEntry,
    selectionMode: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit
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

    val tileScale by animateFloatAsState(
        targetValue = if (isSelected) 0.92f else 1f,
        animationSpec = OpenFilmMotion.snappySpring(),
        label = "rollTileSelectScale"
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .graphicsLayer {
                scaleX = tileScale
                scaleY = tileScale
            }
            .clip(OpenFilmShapes.PhotoCell)
            .background(OpenFilmColors.DeckSurface)
            .combinedClickable(
                enabled = !entry.isDeveloping && entry.uri != null,
                onClick = onClick,
                onLongClick = onLongClick
            ),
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

        if (isSelected) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.28f))
            )
        }

        if (selectionMode && !entry.isDeveloping && entry.uri != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(7.dp)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(if (isSelected) OpenFilmColors.MeterAmber else Color(0x881C1C1E)),
                contentAlignment = Alignment.Center
            ) {
                if (isSelected) {
                    CheckmarkIcon(tint = OpenFilmColors.PureBlack, size = 14.dp)
                }
            }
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

/**
 * Bounded process-wide thumbnail/preview LruCache so 120 Hz Film Roll scrolling & Lightbox swiping
 * hit memory in 0 ms without re-decoding MediaStore streams as tiles recycle off-screen.
 */
object FilmRollBitmapCache {
    private val maxKb: Int = minOf(
        28 * 1024,
        (Runtime.getRuntime().maxMemory() / 1024L / 8L).toInt()
    ).coerceAtLeast(8 * 1024)

    private val cache = object : LruCache<String, Bitmap>(maxKb) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.allocationByteCount / 1024).coerceAtLeast(1)
    }

    fun get(uri: Uri, maxDim: Int): Bitmap? {
        val key = "$uri@$maxDim"
        val bmp = cache.get(key)
        if (bmp != null && bmp.isRecycled) {
            cache.remove(key)
            return null
        }
        return bmp
    }

    fun put(uri: Uri, maxDim: Int, bitmap: Bitmap) {
        if (!bitmap.isRecycled) {
            cache.put("$uri@$maxDim", bitmap)
        }
    }

    fun evictUris(uris: Collection<Uri>) {
        if (uris.isEmpty()) return
        val prefixes = uris.map { "$it@" }
        val keys = cache.snapshot().keys
        for (k in keys) {
            if (prefixes.any { k.startsWith(it) }) {
                cache.remove(k)
            }
        }
    }
}

suspend fun loadDownsampledBitmap(context: Context, uri: Uri, maxDim: Int): Bitmap? =
    withContext(Dispatchers.IO) {
        FilmRollBitmapCache.get(uri, maxDim)?.let { return@withContext it }

        val decoded = runCatching {
            // Fast OS-accelerated thumbnail path for grid & deck thumbnails (<= 420px)
            if (maxDim <= 420) {
                runCatching {
                    context.contentResolver.loadThumbnail(uri, Size(maxDim, maxDim), null)
                }.getOrNull()?.takeIf { !it.isRecycled }?.let { return@runCatching it }
            }

            // Single-pass ImageDecoder (minSdk = 30): automatic EXIF rotation + exact target sizing + software ARGB_8888 for GLES!
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val srcW = info.size.width.coerceAtLeast(1)
                val srcH = info.size.height.coerceAtLeast(1)
                val longEdge = maxOf(srcW, srcH)
                if (longEdge > maxDim) {
                    val scale = maxDim.toFloat() / longEdge.toFloat()
                    decoder.setTargetSize(
                        (srcW * scale).toInt().coerceAtLeast(1),
                        (srcH * scale).toInt().coerceAtLeast(1)
                    )
                }
            }
        }.getOrNull() ?: runCatching {
            // Legacy fallback if a 3rd-party content provider fails ImageDecoder
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            val maxSrc = maxOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
            var sample = 1
            while (maxSrc / (sample * 2) >= maxDim) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val raw = context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            } ?: return@runCatching null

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

        if (decoded != null && !decoded.isRecycled) {
            FilmRollBitmapCache.put(uri, maxDim, decoded)
        }
        decoded
    }
