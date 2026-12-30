package com.shigarui.sorted.storage

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/** Provider quotas can cover more than the folder the user can browse. */
data class StorageQuota(val used: Long, val total: Long?, val trash: Long? = null) {
    /** "12.3 GB used of 59.5 GB", or just the used part when the account has no limit. */
    val usedText: String
        get() = FilePaths.humanSize(used) + " used" +
            (total?.takeIf { it > 0 }?.let { " of " + FilePaths.humanSize(it) } ?: "")

    companion object {
        fun fromAvailable(used: Long, available: Long): StorageQuota? {
            if (used < 0 || available < 0 || available > Long.MAX_VALUE - used) return null
            return StorageQuota(used, used + available)
        }

        fun mounted(spaces: List<DriveSpace>): StorageQuota? {
            if (spaces.isEmpty()) return null
            val total = spaces.sumOf { it.total }
            return StorageQuota(total - spaces.sumOf { it.free.coerceIn(0L, it.total) }, total)
        }
    }
}

/** Logical file sizes. System storage, reserved space and allocation overhead are measured separately. */
data class FileUsage(
    val categories: Map<FileKind, Long>,
    val trash: Long,
    val partial: Boolean,
) {
    val bytes = categories.values.sum() + trash

    /** The same totals once [removed] bytes of [kind] have been deleted. */
    fun without(kind: FileKind, removed: Long): FileUsage {
        val left = (categories[kind] ?: 0L) - removed
        return copy(categories = if (left > 0) categories + (kind to left) else categories - kind)
    }

    companion object {
        fun combine(results: List<FileUsage>) = FileUsage(
            results.flatMap { it.categories.keys }.distinct().associateWith { kind ->
                results.sumOf { it.categories[kind] ?: 0L }
            },
            results.sumOf { it.trash },
            results.any { it.partial },
        )
    }
}

object StorageUsage {
    private class Counter {
        val categories = mutableMapOf<FileKind, Long>()
        var trash = 0L
        var partial = false

        /** The category [bytes] went to, or null when the size is unknown and the file isn't counted. */
        fun add(name: String, bytes: Long): FileKind? {
            if (bytes < 0) {
                partial = true
                return null
            }
            val kind = FileKind.ofName(name)
            categories[kind] = (categories[kind] ?: 0L) + bytes
            return kind
        }

        fun result() = FileUsage(categories, trash, partial)
    }

    // Android's MediaStore may expose pending deletions under these temporary names.
    private val mediaTrash = Regex("""\.trashed-\d+-.*""", RegexOption.IGNORE_CASE)

    /**
     * One metadata pass, no symlink traversal, no dependency on the age or size cap of the search index.
     * [onFile] gets every file that counts toward a category (never trash), so a list always matches the totals.
     */
    suspend fun local(root: Path, onFile: ((Path, BasicFileAttributes, FileKind) -> Unit)? = null): FileUsage {
        val context = currentCoroutineContext()
        val counter = Counter()
        val trash = root.resolve(Trash.DIR_NAME)
        val data = root.resolve("Android/data")
        val obb = root.resolve("Android/obb")
        Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                context.ensureActive()
                if (dir == data || dir == obb) return FileVisitResult.SKIP_SUBTREE
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                context.ensureActive()
                if (!attrs.isRegularFile) return FileVisitResult.CONTINUE
                val name = file.fileName.toString()
                if (file.startsWith(trash)) {
                    // Ignore Sorted's .nomedia and per-item restore records, including for trashed folders.
                    if (file.parent != trash && !(file.parent.parent == trash && name == Trash.ORIGIN)) {
                        counter.trash += attrs.size()
                    }
                } else if (name.startsWith('.') && mediaTrash.matches(name)) {
                    counter.trash += attrs.size()
                } else {
                    counter.add(name, attrs.size())?.let { onFile?.invoke(file, attrs, it) }
                }
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                context.ensureActive()
                if (file == root) throw exc
                counter.partial = true
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult =
                if (exc == null) FileVisitResult.CONTINUE else visitFileFailed(dir, exc)
        })
        return counter.result()
    }

    suspend fun folder(
        root: String,
        onFile: ((FileEntry, FileKind) -> Unit)? = null,
        list: suspend (String) -> List<FileEntry>,
    ): FileUsage {
        val counter = Counter()
        val complete = RecursiveWalk.visitFiles(root, listOne = list) { e ->
            counter.add(e.name, e.size)?.let { onFile?.invoke(e, it) }
        }
        if (!complete) counter.partial = true
        return counter.result()
    }
}
