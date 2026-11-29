package com.toruu7.openfilm.session

import android.content.Context
import com.toruu7.openfilm.contract.CaptureTrace
import com.toruu7.openfilm.contract.DeviceCapabilityReport
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class DiagnosticsExportBundle(
    val schemaVersion: Int = 1,
    val exportedAtMs: Long,
    val deviceReport: DeviceCapabilityReport?,
    val recentTraces: List<CaptureTrace>
)

/**
 * Local zero-PII 50-shot rolling capture trace ring buffer + one-tap JSON diagnostics exporter.
 */
class CaptureTraceStore(private val context: Context) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    private val traceFile = File(context.noBackupFilesDir, "openfilm_capture_traces.json")
    private val maxTraces = 50

    private val _traces = MutableStateFlow<List<CaptureTrace>>(loadTraces())
    val traces: StateFlow<List<CaptureTrace>> = _traces.asStateFlow()

    private fun loadTraces(): List<CaptureTrace> = runCatching {
        if (!traceFile.exists()) return emptyList()
        json.decodeFromString<List<CaptureTrace>>(traceFile.readText())
    }.getOrElse { emptyList() }

    @Synchronized
    fun record(trace: CaptureTrace) {
        val updated = (listOf(trace) + _traces.value).take(maxTraces)
        _traces.value = updated
        runCatching {
            val tmp = File(traceFile.parentFile, "${traceFile.name}.tmp")
            tmp.writeText(json.encodeToString(updated))
            if (!tmp.renameTo(traceFile)) {
                traceFile.writeText(json.encodeToString(updated))
                tmp.delete()
            }
        }
    }

    fun exportDiagnosticsFile(report: DeviceCapabilityReport?): File {
        val diagDir = File(context.cacheDir, "diagnostics").apply { mkdirs() }
        val outFile = File(diagDir, "openfilm_diagnostics_${System.currentTimeMillis()}.json")
        val bundle = DiagnosticsExportBundle(
            exportedAtMs = System.currentTimeMillis(),
            deviceReport = report,
            recentTraces = _traces.value
        )
        outFile.writeText(json.encodeToString(bundle))
        return outFile
    }
}
