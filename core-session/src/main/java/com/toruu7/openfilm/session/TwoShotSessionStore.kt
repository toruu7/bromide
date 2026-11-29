package com.toruu7.openfilm.session

import android.content.Context
import com.toruu7.openfilm.contract.CapturedNegative
import com.toruu7.openfilm.filmpack.AccessoryState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
enum class TwoShotMode {
    HALF_FRAME_DIPTYCH,
    DOUBLE_EXPOSURE
}

@Serializable
data class PendingTwoShotDraft(
    val draftSchemaVersion: Int = 1,
    val mode: TwoShotMode,
    val cameraProfileId: String,
    val firstShot: CapturedNegative,
    val accessoriesSnapshot: AccessoryState
)

/**
 * Crash-safe disk-persisted Two-Shot Session FSM for Half-Frame Diptych and Double Exposure.
 * Shot 1 staging files survive backgrounding, Android process death, and reboots until completed or discarded.
 */
class TwoShotSessionStore(context: Context) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    private val manifestFile = File(context.filesDir, "two_shot_pending_draft.json")

    private val _pendingDraft = MutableStateFlow<PendingTwoShotDraft?>(loadFromDisk())
    val pendingDraft: StateFlow<PendingTwoShotDraft?> = _pendingDraft.asStateFlow()

    private fun loadFromDisk(): PendingTwoShotDraft? = runCatching {
        if (!manifestFile.exists()) return null
        val draft = json.decodeFromString<PendingTwoShotDraft>(manifestFile.readText())
        if (draft.draftSchemaVersion != 1 || !File(draft.firstShot.bufferFilePath).exists()) {
            manifestFile.delete()
            return null
        }
        draft
    }.getOrNull()

    @Synchronized
    fun saveShotOne(draft: PendingTwoShotDraft) {
        // Clean up any previous abandoned draft first
        _pendingDraft.value?.let { old ->
            if (old.firstShot.shotId != draft.firstShot.shotId) {
                deleteStagingFiles(old.firstShot)
            }
        }
        val tmp = File(manifestFile.parentFile, "${manifestFile.name}.tmp")
        tmp.writeText(json.encodeToString(draft))
        if (!tmp.renameTo(manifestFile)) {
            manifestFile.writeText(json.encodeToString(draft))
            tmp.delete()
        }
        _pendingDraft.value = draft
    }

    @Synchronized
    fun consumePendingDraft(): PendingTwoShotDraft? {
        val current = _pendingDraft.value ?: return null
        manifestFile.delete()
        _pendingDraft.value = null
        return current
    }

    @Synchronized
    fun discardPendingDraft() {
        val current = _pendingDraft.value
        manifestFile.delete()
        _pendingDraft.value = null
        if (current != null) {
            deleteStagingFiles(current.firstShot)
        }
    }

    private fun deleteStagingFiles(neg: CapturedNegative) {
        runCatching { File(neg.bufferFilePath).delete() }
        neg.proxyThumbnailPath?.let { runCatching { File(it).delete() } }
    }
}
