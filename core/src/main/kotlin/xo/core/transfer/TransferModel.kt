package xo.core.transfer

import kotlinx.serialization.Serializable

enum class Direction { SEND, RECEIVE }

enum class TransferState {
    /** Sent to the other device; waiting for the user there to accept. */
    OFFERED,
    /** Received; waiting for the user here to accept or decline. */
    INCOMING,
    /** Accepted; waiting behind another transfer to the same device. */
    QUEUED,
    ACTIVE,
    PAUSED,
    /** The connection dropped; continues by itself when the device reconnects. */
    INTERRUPTED,
    COMPLETED,
    FAILED,
    CANCELLED,
    DECLINED;

    val finished get() = this == COMPLETED || this == FAILED || this == CANCELLED || this == DECLINED
}

/** One file in a transfer. [path] is relative to the transfer root, '/'-separated. */
@Serializable
data class TransferItem(
    val path: String,
    val size: Long,
    /** Sender only: where to read it (a file path, or a content URI on Android). */
    val source: String? = null,
    val done: Boolean = false,
    /** Receiver only: where the verified file was saved. */
    val savedAs: String? = null,
)

/** Everything needed to continue a transfer after a disconnect or an app restart. */
@Serializable
data class TransferManifest(
    val id: String,
    val peerId: String,
    val peerName: String,
    val direction: Direction,
    /** The file name (single file), the folder name (folder) or a summary ("3 files"). */
    val title: String,
    val isFolder: Boolean,
    val items: List<TransferItem>,
    val createdAt: Long,
    val state: TransferState,
    val error: String? = null,
    /** True once the receiving user accepted it (a reconnect then resumes without asking again). */
    val accepted: Boolean = false,
    /** Receiver only: the collision-free folder name chosen for a folder transfer. */
    val folderName: String? = null,
    val finishedAt: Long? = null,
) {
    val totalBytes get() = items.sumOf { it.size }
}

/** A snapshot of one transfer as the UI shows it. Every number is measured, not estimated. */
data class TransferView(
    val id: String,
    val peerId: String,
    val peerName: String,
    val direction: Direction,
    val title: String,
    val isFolder: Boolean,
    val fileCount: Int,
    val filesDone: Int,
    val totalBytes: Long,
    val doneBytes: Long,
    /** Bytes per second over the last few seconds; null when nothing is moving. */
    val speedBps: Long?,
    val state: TransferState,
    val error: String?,
    val currentFile: String?,
    val createdAt: Long,
    val finishedAt: Long?,
    /** Receiver: where the files went. */
    val savedTo: String?,
) {
    val progress: Float get() = if (totalBytes <= 0) (if (state == TransferState.COMPLETED) 1f else 0f) else doneBytes.toFloat() / totalBytes
    val canAccept get() = state == TransferState.INCOMING
    val canPause get() = state == TransferState.ACTIVE || state == TransferState.QUEUED
    val canResume get() = state == TransferState.PAUSED
    val canCancel get() = !state.finished
    val canRetry get() = direction == Direction.SEND && (state == TransferState.FAILED || state == TransferState.INTERRUPTED)
}

@Serializable
data class HistoryEntry(
    val id: String,
    val peerId: String,
    val peerName: String,
    val direction: Direction,
    val title: String,
    val fileCount: Int,
    val totalBytes: Long,
    val state: TransferState,
    val startedAt: Long,
    val finishedAt: Long,
    val savedTo: String? = null,
    val error: String? = null,
)

sealed class TransferEvent {
    data class Incoming(val id: String, val peerName: String, val title: String, val fileCount: Int, val totalBytes: Long) : TransferEvent()
    data class Finished(val id: String, val peerName: String, val title: String, val direction: Direction, val state: TransferState, val error: String?) : TransferEvent()
}

/** A file the user picked to send. */
data class OutgoingFile(val path: String, val size: Long, val source: String)

fun formatBytes(b: Long): String = when {
    b < 1024 -> "$b B"
    b < 1024L * 1024 -> String.format(java.util.Locale.ROOT, "%.1f KB", b / 1024.0)
    b < 1024L * 1024 * 1024 -> String.format(java.util.Locale.ROOT, "%.1f MB", b / 1048576.0)
    else -> String.format(java.util.Locale.ROOT, "%.2f GB", b / 1073741824.0)
}
