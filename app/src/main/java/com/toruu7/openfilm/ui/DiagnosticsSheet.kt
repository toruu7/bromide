package com.toruu7.openfilm.ui

import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.toruu7.openfilm.contract.CaptureTrace
import com.toruu7.openfilm.contract.DeviceCapabilityReport
import com.toruu7.openfilm.ui.theme.OpenFilmColors
import com.toruu7.openfilm.ui.theme.OpenFilmShapes
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagnosticsSheet(
    report: DeviceCapabilityReport?,
    traces: List<CaptureTrace>,
    onExportBundle: () -> File,
    onResetCircuitBreakers: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        shape = OpenFilmShapes.SheetTop,
        containerColor = OpenFilmColors.DeckSurface,
        contentColor = OpenFilmColors.Ivory,
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(top = 12.dp, bottom = 8.dp)
                    .size(width = 36.dp, height = 5.dp)
                    .clip(androidx.compose.foundation.shape.CircleShape)
                    .background(OpenFilmColors.ActivePillFill)
            )
        }
    ) {
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
                Text(
                    text = "Hardware Probe & Traces",
                    style = MaterialTheme.typography.titleLarge,
                    color = OpenFilmColors.Ivory
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            val file = onExportBundle()
                            val uri = FileProvider.getUriForFile(
                                context,
                                "${context.packageName}.fileprovider",
                                file
                            )
                            val share = Intent(Intent.ACTION_SEND).apply {
                                type = "application/json"
                                putExtra(Intent.EXTRA_STREAM, uri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            runCatching { context.startActivity(Intent.createChooser(share, "Export Diagnostics")) }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = OpenFilmColors.MeterAmber)
                    ) {
                        Text("Export JSON", color = OpenFilmColors.PureBlack)
                    }
                    OutlinedButton(onClick = onResetCircuitBreakers) {
                        Text("Reset Tiers", color = OpenFilmColors.Ivory)
                    }
                }
            }

            if (report != null) {
                item {
                    Surface(
                        shape = OpenFilmShapes.Card,
                        color = OpenFilmColors.ElevatedCapsule,
                        border = BorderStroke(0.75.dp, OpenFilmColors.SubtleRim),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text("${report.manufacturer} ${report.model} · ${report.socModel}", style = MaterialTheme.typography.titleMedium)
                            Spacer(Modifier.height(2.dp))
                            Text(
                                "Android ${report.androidVersion} (SDK ${report.sdkInt}) · ${report.totalRamMb} MB RAM",
                                style = MaterialTheme.typography.labelSmall,
                                color = OpenFilmColors.EngravedSilver
                            )
                            Spacer(Modifier.height(8.dp))
                            report.lenses.forEach { lens ->
                                val idTag = if (lens.physicalCameraId != null) {
                                    "${lens.cameraId}/phys=${lens.physicalCameraId}"
                                } else {
                                    lens.cameraId
                                }
                                Text(
                                    "${lens.role.label} [id=$idTag · ${lens.equivalentFocalLengthMm}mm] ${lens.hardwareLevel} · RAW=${lens.supportsRawSensor} (${lens.maxRawWidth}×${lens.maxRawHeight}) · ${lens.defaultCaptureTier.displayBadge}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = OpenFilmColors.Ivory
                                )
                            }
                        }
                    }
                }
            }

            item {
                Text(
                    text = "Recent Captures (${traces.size})",
                    style = MaterialTheme.typography.labelMedium,
                    color = OpenFilmColors.EngravedSilver
                )
            }

            items(traces.take(15), key = { it.shotId }) { tr ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = OpenFilmColors.BodyMatte,
                    border = BorderStroke(1.dp, OpenFilmColors.Hairline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Text(
                            "${tr.cameraProfileId} · ${tr.resolvedTier.displayBadge} (${tr.mergedFrames}f) · ISO ${tr.iso}",
                            style = MaterialTheme.typography.labelMedium,
                            color = OpenFilmColors.Ivory
                        )
                        Text(
                            "cap ${tr.captureDurationMs}ms · merge ${tr.hdrMergeDurationMs}ms · gpu ${tr.filmRenderDurationMs}ms · enc ${tr.encodeDurationMs}ms · NaN ${tr.nanPixelCount}",
                            style = MaterialTheme.typography.labelSmall,
                            color = OpenFilmColors.EngravedSilver
                        )
                        if (tr.errorSummary != null) {
                            Text(tr.errorSummary!!, style = MaterialTheme.typography.labelSmall, color = OpenFilmColors.ShutterRed)
                        }
                    }
                }
            }
        }
    }
}
