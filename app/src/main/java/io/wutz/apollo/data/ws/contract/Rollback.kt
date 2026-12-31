package io.wutz.apollo.data.ws.contract

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/**
 * `rollback.list`: the checkpoints of the session's working directory, newest first. The gateway answers
 * `enabled: false` (and no rows) when checkpointing is switched off. `profile` stays unset: the live session
 * already belongs to its profile.
 */
@Serializable
data class RollbackListParams(
    @SerialName("session_id") val sessionId: String,
)

@Serializable
data class RollbackCheckpointWire(
    @SerialName("hash") val hash: String = "",
    @SerialName("timestamp") val timestamp: String = "",
    @SerialName("message") val message: String = "",
)

@Serializable
data class RollbackListResult(
    @SerialName("enabled") val enabled: Boolean = false,
    @SerialName("checkpoints") val checkpoints: List<RollbackCheckpointWire> = emptyList(),
)

/** `rollback.diff`: checkpoint [hash] against the working tree. The gateway cuts `diff` at 4000 characters. */
@Serializable
data class RollbackDiffParams(
    @SerialName("session_id") val sessionId: String,
    @SerialName("hash") val hash: String,
)

@Serializable
data class RollbackDiffResult(
    @SerialName("stat") val stat: String = "",
    @SerialName("diff") val diff: String = "",
    @SerialName("rendered") val rendered: String? = null,
)

/**
 * `rollback.restore`: put the working tree (or only [filePath], relative to the session directory) back to
 * checkpoint [hash]. A full restore also rewinds the live transcript; the result then carries `history_removed`.
 */
@Serializable
data class RollbackRestoreParams(
    @SerialName("session_id") val sessionId: String,
    @SerialName("hash") val hash: String,
    @SerialName("file_path") val filePath: String? = null,
)

@Serializable
data class RollbackRestoreResult(
    @SerialName("success") val success: Boolean = false,
    @SerialName("restored_to") val restoredTo: String? = null,
    @SerialName("reason") val reason: String? = null,
    @SerialName("directory") val directory: String? = null,
    @SerialName("file") val file: String? = null,
    @SerialName("restored_files") val restoredFiles: List<String>? = null,
    @SerialName("skipped_user_edits") val skippedUserEdits: List<String>? = null,
    @SerialName("skipped_oversize") val skippedOversize: List<String>? = null,
    @SerialName("failed_deletes") val failedDeletes: List<String>? = null,
    @SerialName("history_removed") val historyRemoved: Int? = null,
    @SerialName("error") val error: String? = null,
    @SerialName("debug") val debug: JsonElement? = null,
)
