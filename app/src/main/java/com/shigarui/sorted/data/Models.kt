package com.shigarui.sorted.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import java.util.UUID

enum class StorageType(val label: String) {
    LOCAL("Local"),
    SAF("SAF Folder"),
    NAS_WEBDAV("NAS WebDAV"),

    /** Saved SFTP / FTP / FTPS / WebDAV servers. Paths look like `/<connectionId>/folder/file`. */
    REMOTE("Connections");

    companion object {
        fun parse(raw: String): StorageType =
            entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: LOCAL
    }
}

enum class MatchMode(val label: String) {
    EXTENSIONS("Extensions"),
    MIME_GROUP("File Category"),
    NAME_GLOB("Name Pattern"),
    REGEX("Regex");

    companion object {
        /**
         * Match mode removed in 0.4.0 ("Delete empty folders"): on SAF / NAS / remote / protected paths the
         * emptiness check was only a listing and the delete was recursive, so a full folder could be wiped.
         * Saved rules that still use it are removed at startup and never run.
         */
        const val RETIRED_EMPTY_FOLDERS = "EMPTY_FOLDERS"

        fun parse(raw: String): MatchMode =
            entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: EXTENSIONS

        /** Like [parse], but null for a non-blank value that is not a current mode (e.g. a retired one). */
        fun parseOrNull(raw: String): MatchMode? {
            if (raw.isBlank()) return EXTENSIONS
            return entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
        }

        // Older apps skip unknown match modes but interpret unknown actions as MOVE.
        fun fromBackup(raw: String, action: RuleAction): MatchMode? =
            parseOrNull(if (action.isSync) raw.removePrefix("SYNC:") else raw)
    }
}

enum class RuleAction(val label: String) {
    MOVE("Move"),
    COPY("Copy"),

    /** Permanently deletes matching files (never folders). Destination is ignored. */
    DELETE("Delete"),

    /** Extracts matching archives into the destination (own subfolder per archive). Phone storage only. */
    EXTRACT("Extract"),

    /** Moves games into `destination/<console folder>` (snes, psx, gba…); a .cue moves with its tracks. */
    SORT_GAMES("Sort games"),
    SYNC_ONE("One-way sync"),
    SYNC_TWO("Two-way sync"),
    SYNC_MOVE("Move tree");

    val isSync: Boolean get() = this == SYNC_ONE || this == SYNC_TWO || this == SYNC_MOVE

    val needsDestination: Boolean get() = this != DELETE

    companion object {
        fun parse(raw: String): RuleAction =
            entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: MOVE
    }
}

enum class ConflictPolicy(val label: String) {
    RENAME("Rename (1)"),
    SKIP("Skip"),
    OVERWRITE("Overwrite");

    companion object {
        fun parse(raw: String): ConflictPolicy =
            entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: RENAME
    }
}

enum class TriggerMode(val label: String) {
    INSTANT("Instant"),
    SCHEDULED("Scheduled"),
    MANUAL("Manual");

    companion object {
        fun parse(raw: String): TriggerMode =
            entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: SCHEDULED
    }
}

enum class AuditStatus(val label: String) {
    MOVED("Moved"),
    COPIED("Copied"),
    SKIPPED("Skipped"),
    DRY_RUN("Dry Run"),
    FAILED("Failed"),
    DELETED("Deleted"),
    EXTRACTED("Extracted"),
    UNDONE("Undone");
}

enum class QueueStatus(val label: String) {
    QUEUED("Queued"),
    RETRYING("Retrying"),
    RESOLVED("Resolved");
}

@Entity(tableName = "sort_rules")
data class SortRuleEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val name: String,
    val priority: Int = 100,
    val enabled: Boolean = true,
    val sourceType: String = StorageType.LOCAL.name,
    val sourcePath: String,
    val sourceLabel: String = "",
    val includeSubfolders: Boolean = false,
    val matchMode: String = MatchMode.EXTENSIONS.name,
    val matchPattern: String,
    val minSizeBytes: Long = 0L,
    val maxSizeBytes: Long = 0L, // 0 = no upper limit
    val action: String = RuleAction.MOVE.name,
    val destType: String = StorageType.LOCAL.name,
    val destPath: String,
    val destLabel: String = "",
    val conflictPolicy: String = ConflictPolicy.RENAME.name,
    val triggerMode: String = TriggerMode.INSTANT.name,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val lastRunAt: Long = 0L,
    val totalMoved: Int = 0,
    /** Only act on items whose last-modified time is at least this many hours ago (0 = any age). */
    @ColumnInfo(defaultValue = "0") val olderThanHours: Int = 0,
    /** EXTRACT only: delete the archive after a successful extraction. */
    @ColumnInfo(defaultValue = "0") val deleteAfterExtract: Boolean = false,
    /** SCHEDULED only: `every 6h` or `daily 02:00` (see RuleSchedule); blank follows the folder, then the app-wide interval. */
    @ColumnInfo(defaultValue = "") val schedule: String = "",
) {
    val srcStorage: StorageType get() = StorageType.parse(sourceType)
    val dstStorage: StorageType get() = StorageType.parse(destType)
    val mode: MatchMode get() = MatchMode.parse(matchMode)

    /** False for rules saved with a match mode that no longer exists (they must never run). */
    val hasSupportedMode: Boolean get() = MatchMode.parseOrNull(matchMode) != null
    val ruleAction: RuleAction get() = RuleAction.parse(action)
    fun backupMatchMode() = if (ruleAction.isSync) "SYNC:$matchMode" else matchMode
    val conflict: ConflictPolicy get() = ConflictPolicy.parse(conflictPolicy)
    val trigger: TriggerMode get() = TriggerMode.parse(triggerMode)

    fun folderKey(): String = folderKeyOf(srcStorage, sourcePath)

    companion object {
        fun folderKeyOf(type: StorageType, path: String): String =
            "${type.name}:${normalizeKeyPath(type, path)}"

        fun normalizeKeyPath(type: StorageType, path: String): String {
            val trimmed = path.trim()
            return when (type) {
                StorageType.SAF -> trimmed
                StorageType.NAS_WEBDAV, StorageType.REMOTE -> "/" + trimmed.trim('/')
                StorageType.LOCAL -> if (trimmed == "/") "/" else trimmed.trimEnd('/')
            }
        }
    }
}

@Entity(tableName = "folder_sort_configs")
data class FolderSortConfigEntity(
    @PrimaryKey val folderKey: String,
    val folderType: String,
    val folderPath: String,
    val folderLabel: String,
    val autoSortEnabled: Boolean = true,
    val watchInstant: Boolean = true,
    val updatedAt: Long = System.currentTimeMillis(),
    /** For this folder's Scheduled rules that have no schedule of their own; blank follows the app-wide interval. */
    @ColumnInfo(defaultValue = "") val schedule: String = "",
) {
    val storage: StorageType get() = StorageType.parse(folderType)
}

@Entity(tableName = "audit_logs")
data class AuditLogEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val timestamp: Long = System.currentTimeMillis(),
    val ruleId: String,
    val ruleName: String,
    val sourcePath: String,
    val destPath: String,
    val fileName: String,
    val fileSize: Long = 0L,
    val action: String = RuleAction.MOVE.name,
    val status: String = AuditStatus.MOVED.name,
    val detail: String = "",
)

@Entity(tableName = "failed_transfers")
data class FailedTransferEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val createdAt: Long = System.currentTimeMillis(),
    val ruleId: String,
    val ruleName: String,
    val sourceType: String,
    val sourcePath: String,
    val destType: String,
    val destPath: String,
    val fileName: String,
    val fileSize: Long = 0L,
    val action: String = RuleAction.MOVE.name,
    val conflictPolicy: String = ConflictPolicy.RENAME.name,
    val errorMessage: String,
    val retryCount: Int = 0,
    val lastAttemptAt: Long = System.currentTimeMillis(),
    val status: String = QueueStatus.QUEUED.name,
)

@Entity(tableName = "bookmarks")
data class BookmarkEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val label: String,
    val storageType: String,
    val path: String,
    val iconName: String = "folder",
    val orderIndex: Int = 0,
) {
    val storage: StorageType get() = StorageType.parse(storageType)
}
