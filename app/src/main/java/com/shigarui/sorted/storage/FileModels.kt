package com.shigarui.sorted.storage

import com.shigarui.sorted.data.StorageType
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class FileKind(val label: String) {
    FOLDER("Folder"),
    IMAGE("Images"),
    VIDEO("Videos"),
    AUDIO("Audio"),
    DOC("Documents"),
    ARCHIVE("Archives"),
    APK("APKs"),
    CODE("Code"),
    OTHER("Other");

    companion object {
        val AUDIO_EXT = setOf("mp3", "flac", "m4a", "aac", "ogg", "oga", "opus", "wav", "alac", "aiff", "aif", "wma", "mka")
        val VIDEO_EXT = setOf("mkv", "mp4", "m4v", "avi", "mov", "webm", "ts", "m2ts", "wmv", "mpg", "mpeg", "3gp", "flv")
        val IMAGE_EXT = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "svg", "tiff", "raw", "dng")
        val DOC_EXT = setOf("pdf", "txt", "md", "doc", "docx", "xls", "xlsx", "csv", "ppt", "pptx", "rtf", "epub", "odt", "ods", "log")
        val ARCHIVE_EXT = setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz", "iso", "tgz", "tar.gz", "tar.bz2", "tar.xz", "tbz2", "txz", "lzma", "zst")
        val BROWSABLE_ARCHIVE_EXT = setOf("zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "tar.gz", "tar.bz2", "tar.xz", "tbz2", "txz")
        val APK_EXT = setOf("apk", "apks", "xapk", "aab")
        val CODE_EXT = setOf("kt", "kts", "java", "py", "js", "ts", "tsx", "jsx", "json", "xml", "yaml", "yml", "toml", "sh", "ps1", "sql", "html", "css", "c", "cpp", "h", "rs", "go")

        fun ofName(name: String, isDir: Boolean = false): FileKind {
            if (isDir) return FOLDER
            return when (FilePaths.ext(name)) {
                in IMAGE_EXT -> IMAGE
                in VIDEO_EXT -> VIDEO
                in AUDIO_EXT -> AUDIO
                in DOC_EXT -> DOC
                in ARCHIVE_EXT -> ARCHIVE
                in APK_EXT -> APK
                in CODE_EXT -> CODE
                else -> OTHER
            }
        }

        fun mimeFromName(name: String, fallback: String? = null): String {
            return when (FilePaths.ext(name)) {
                "pdf" -> "application/pdf"
                "txt", "log" -> "text/plain"
                "md" -> "text/markdown"
                "csv" -> "text/csv"
                "json" -> "application/json"
                "xml" -> "application/xml"
                "html", "htm" -> "text/html"
                "jpg", "jpeg" -> "image/jpeg"
                "png" -> "image/png"
                "gif" -> "image/gif"
                "webp" -> "image/webp"
                "heic" -> "image/heic"
                "mp4", "m4v" -> "video/mp4"
                "mkv" -> "video/x-matroska"
                "mov" -> "video/quicktime"
                "webm" -> "video/webm"
                "mp3" -> "audio/mpeg"
                "flac" -> "audio/flac"
                "wav" -> "audio/wav"
                "m4a" -> "audio/mp4"
                "ogg", "oga" -> "audio/ogg"
                "opus" -> "audio/opus"
                "zip" -> "application/zip"
                "apk" -> "application/vnd.android.package-archive"
                "doc" -> "application/msword"
                "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                "xls" -> "application/vnd.ms-excel"
                "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                else -> fallback?.substringBefore(';')?.takeIf { it.contains('/') && it != "httpd/unix-directory" }
                    ?: "application/octet-stream"
            }
        }
    }
}

data class FileEntry(
    val storage: StorageType,
    val path: String,
    val name: String,
    val isDir: Boolean,
    val size: Long = 0L,
    val modifiedMs: Long = 0L,
    val mimeType: String? = null,
    val uriString: String? = null,
) {
    val ext: String get() = if (isDir) "" else FilePaths.ext(name)
    val kind: FileKind get() = FileKind.ofName(name, isDir)
    val mime: String get() = if (isDir) "vnd.android.document/directory" else FileKind.mimeFromName(name, mimeType)
    val isHidden: Boolean get() = name.startsWith(".")
    val parentPath: String get() = FilePaths.parent(path)
}

enum class BrowserSort(val index: Int, val label: String) {
    NAME_ASC(0, "Name A–Z"),
    NAME_DESC(1, "Name Z–A"),
    NEWEST(2, "Newest first"),
    LARGEST(3, "Largest first"),
    TYPE(4, "File type");

    companion object {
        fun of(index: Int): BrowserSort = entries.firstOrNull { it.index == index } ?: NAME_ASC
    }
}

object FilePaths {
    fun name(path: String): String {
        val clean = path.trimEnd('/')
        return if (clean.isEmpty() || clean == "/") "/" else clean.substringAfterLast('/')
    }

    fun parent(path: String): String {
        val clean = path.trimEnd('/')
        val idx = clean.lastIndexOf('/')
        return if (idx <= 0) "/" else clean.substring(0, idx)
    }

    fun join(dir: String, child: String): String {
        val cleanChild = child.trimStart('/')
        return when {
            dir.isEmpty() || dir == "/" -> "/$cleanChild"
            else -> "${dir.trimEnd('/')}/$cleanChild"
        }
    }

    fun ext(pathOrName: String): String {
        val n = name(pathOrName)
        val dot = n.lastIndexOf('.')
        if (dot <= 0 || dot == n.lastIndex) return ""
        return n.substring(dot + 1).lowercase(Locale.US)
    }

    fun baseName(pathOrName: String): String {
        val n = name(pathOrName)
        val dot = n.lastIndexOf('.')
        return if (dot <= 0) n else n.substring(0, dot)
    }

    fun normalizeDav(path: String): String {
        val p = "/" + path.trim().trim('/')
        return if (p == "/") "/" else p
    }

    fun segments(path: String): List<String> =
        path.trim('/').split('/').filter { it.isNotEmpty() }

    /**
     * Hidden sibling name used while a file is being written (`.photo.jpg.1a2b3c4d.sorted.part`), then renamed over
     * the real one. [op] is the writing operation's own code, so two jobs never share a temporary file. The `.part`
     * extension keeps the sort rules from touching it. Very long names are shortened to fit.
     */
    fun partName(name: String, op: String = TargetLocks.newOpId()): String = ".${shortened(name)}.$op.sorted.part"

    /** Hidden name the old file is parked under while a finished `.part` is swapped in (also ignored by the rules). */
    fun backupName(name: String, op: String = TargetLocks.newOpId()): String = ".${shortened(name)}.$op.sorted.old.part"

    private fun shortened(name: String) =
        if (name.length > 150) name.take(150) + "-" + Integer.toHexString(name.hashCode()) else name

    /**
     * "Keep both" name for [desired], which is known to be taken: never [desired] itself, nor anything in [taken], even
     * when the listing behind [taken] came back short. Callers still confirm the result is free before writing.
     */
    fun keepBothName(desired: String, taken: Set<String>): String =
        nextAvailableName(desired) { it.equals(desired, ignoreCase = true) || it in taken }

    /**
     * True when [path] is [folder] itself or anything inside it. Copying or moving a folder there would put it inside
     * itself, which used to end with both copies deleted. [ignoreCase] for phone storage and FAT/exFAT drives.
     */
    fun isSameOrInside(path: String, folder: String, ignoreCase: Boolean = true): Boolean {
        fun norm(p: String) = p.replace('\\', '/').trimEnd('/')
        val p = norm(path)
        val f = norm(folder)
        return p.equals(f, ignoreCase) || p.startsWith("$f/", ignoreCase)
    }

    /**
     * Comparable form of a picked-folder (SAF) path: its provider plus document ID ("primary:Games/ROMs"), so two
     * URIs for the same storage compare as paths. Other paths come back unchanged.
     */
    fun nestingKey(path: String): String {
        if (!path.startsWith("content://")) return path
        val authority = path.removePrefix("content://").substringBefore('/')
        val doc = path.substringAfterLast("/document/", path.substringAfterLast("/tree/", ""))
        val id = runCatching { java.net.URLDecoder.decode(doc.replace("+", "%2B"), "UTF-8") }.getOrDefault(doc)
        return "$authority/$id"
    }

    fun safeName(name: String): String =
        name.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifEmpty { "unnamed" }.let { if (it == "." || it == "..") "unnamed" else it }

    /**
     * Generates a non-colliding filename using `base (1).ext`, `base (2).ext`, etc.
     * Pure helper so JVM tests can verify collision handling deterministically.
     */
    fun nextAvailableName(desiredName: String, exists: (String) -> Boolean): String {
        if (!exists(desiredName)) return desiredName
        val base = baseName(desiredName)
        val ext = ext(desiredName)
        val suffix = if (ext.isEmpty()) "" else ".$ext"
        var n = 1
        while (n < 10_000) {
            val candidate = "$base ($n)$suffix"
            if (!exists(candidate)) return candidate
            n++
        }
        return "${base}_${System.currentTimeMillis()}$suffix"
    }

    fun sortEntries(
        items: List<FileEntry>,
        sort: BrowserSort,
        showHidden: Boolean,
        folderSizes: Map<String, Long> = emptyMap(),
        foldersFirst: Boolean = true,
    ): List<FileEntry> {
        val filtered = if (showHidden) items else items.filterNot { it.isHidden }
        val baseCmp: Comparator<FileEntry> = when (sort) {
            BrowserSort.NAME_ASC -> compareBy { it.name.lowercase(Locale.US) }
            BrowserSort.NAME_DESC -> compareByDescending { it.name.lowercase(Locale.US) }
            BrowserSort.NEWEST -> compareByDescending<FileEntry> { it.modifiedMs }.thenBy { it.name.lowercase(Locale.US) }
            BrowserSort.LARGEST -> compareByDescending<FileEntry> { e ->
                if (e.isDir) folderSizes[FolderSizeIndex.keyOf(e.storage, e.path)] ?: -1L else e.size
            }.thenBy { it.name.lowercase(Locale.US) }
            BrowserSort.TYPE -> compareBy<FileEntry>({ it.ext }, { it.name.lowercase(Locale.US) })
        }
        val cmp = if (foldersFirst) compareBy<FileEntry> { !it.isDir }.then(baseCmp) else baseCmp
        return filtered.sortedWith(cmp)
    }

    fun humanSize(bytes: Long): String {
        if (bytes < 0) return "?"
        if (bytes < 1024) return "$bytes B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var v = bytes / 1024.0
        var i = 0
        while (v >= 1024 && i < units.size - 1) {
            v /= 1024
            i++
        }
        return String.format(Locale.US, if (v >= 100) "%.0f %s" else "%.1f %s", v, units[i])
    }

    fun humanSpeed(bytesPerSec: Double): String = when {
        bytesPerSec <= 0.0 -> ""
        bytesPerSec >= 1024.0 * 1024.0 -> String.format(Locale.US, "%.1f MB/s", bytesPerSec / 1_048_576.0)
        bytesPerSec >= 1024.0 -> String.format(Locale.US, "%.0f KB/s", bytesPerSec / 1024.0)
        else -> String.format(Locale.US, "%.0f B/s", bytesPerSec)
    }

    fun formatDate(ms: Long): String {
        if (ms <= 0L) return ""
        return SimpleDateFormat("MMM d, HH:mm", Locale.US).format(Date(ms))
    }
}
