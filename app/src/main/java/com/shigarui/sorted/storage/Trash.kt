package com.shigarui.sorted.storage

import com.shigarui.sorted.AppLog
import java.io.File
import java.io.IOException

/**
 * Sorted's own trash for one volume: `/storage/emulated/0/.SortedTrash/<id>/<original name>` on phone storage, or
 * `/storage/<drive>/.SortedTrash/…` on an SD card or USB drive, with the original path and delete time in
 * `<id>/.origin`. Moving in and out is a rename on the same volume, so it's instant even for big folders. Items older
 * than [KEEP_DAYS] days are removed for good by [purgeExpired]. A `.nomedia` file keeps trashed photos and videos out
 * of the gallery.
 */
class Trash(rootPath: String) {
    data class Item(
        val id: String,
        val name: String,
        val originalPath: String,
        val deletedAtMs: Long,
        val isDir: Boolean,
        val size: Long,
        /** Where the item sits now, inside the trash. */
        val trashPath: String,
    )

    val root = rootPath.trimEnd('/')
    val dir = File(root, DIR_NAME)

    /** Only items on the same volume as the trash can be renamed into it (and never /Android/data or /Android/obb). */
    fun canTrash(path: String): Boolean {
        val p = path.trimEnd('/')
        if (!p.startsWith("$root/") || isInTrash(p)) return false
        val rel = p.removePrefix(root).lowercase()
        return !rel.startsWith("/android/data") && !rel.startsWith("/android/obb")
    }

    fun isInTrash(path: String): Boolean {
        val t = "$root/$DIR_NAME"
        return path == t || path.startsWith("$t/") || path == dir.absolutePath || path.startsWith(dir.absolutePath + File.separator)
    }

    /** Moves [path] into the trash and returns where it now lives. */
    fun moveToTrash(path: String, nowMs: Long = System.currentTimeMillis()): String {
        val src = File(path)
        if (!src.exists()) throw IOException("${src.name} no longer exists")
        ensureDir()
        val id = "$nowMs-" + (1000..9999).random()
        val box = File(dir, id)
        if (!box.mkdirs()) throw IOException("Could not create a trash folder")
        val dst = File(box, src.name)
        if (!src.renameTo(dst)) {
            box.delete()
            throw IOException("Could not move ${src.name} to the trash")
        }
        File(box, ORIGIN).writeText("${src.absolutePath}\n$nowMs\n")
        return dst.absolutePath
    }

    fun list(): List<Item> {
        val boxes = dir.listFiles { f -> f.isDirectory } ?: return emptyList()
        return boxes.mapNotNull { box -> itemFor(box) }.sortedByDescending { it.deletedAtMs }
    }

    private fun itemFor(box: File): Item? {
        val origin = File(box, ORIGIN)
        val lines = runCatching { origin.readLines() }.getOrNull() ?: return null
        val item = box.listFiles()?.firstOrNull { it.name != ORIGIN } ?: return null
        return Item(
            id = box.name,
            name = item.name,
            originalPath = lines.getOrNull(0).orEmpty(),
            deletedAtMs = lines.getOrNull(1)?.toLongOrNull() ?: box.lastModified(),
            isDir = item.isDirectory,
            size = if (item.isDirectory) item.walkBottomUp().filter { it.isFile }.sumOf { it.length() } else item.length(),
            trashPath = item.absolutePath,
        )
    }

    /** Finds the trash item that holds [trashPath] (as recorded in the Activity log). */
    fun findByTrashPath(trashPath: String): Item? {
        val box = File(trashPath).parentFile ?: return null
        if (box.parentFile?.absolutePath != dir.absolutePath) return null
        return itemFor(box)
    }

    /**
     * Puts an item back where it was. If something new took its place, the restored copy gets a ` (restored)` name.
     * Returns the path it was restored to.
     */
    fun restore(item: Item, beforeRestore: (String) -> Unit = {}): String {
        val src = File(item.trashPath)
        if (!src.exists()) throw IOException("${item.name} is no longer in the trash")
        val original = File(item.originalPath.ifBlank { File(root, "Restored/${item.name}").absolutePath })
        val parent = original.parentFile ?: throw IOException("No folder to restore into")
        if (!parent.exists() && !parent.mkdirs()) throw IOException("Could not recreate ${parent.absolutePath}")
        val target = if (!original.exists()) original else freeName(parent, original.name)
        beforeRestore(target.absolutePath)
        java.nio.file.Files.move(src.toPath(), target.toPath())
        File(src.parentFile, ORIGIN).delete()
        src.parentFile?.delete()
        return target.absolutePath
    }

    fun deleteForever(item: Item) {
        val box = File(item.trashPath).parentFile ?: return
        if (box.parentFile?.absolutePath != dir.absolutePath) return
        if (!box.deleteRecursively()) throw IOException("Could not delete ${item.name}")
    }

    fun empty(): Int = list().count { runCatching { deleteForever(it) }.isSuccess }

    fun purgeExpired(nowMs: Long = System.currentTimeMillis()): Int {
        val cutoff = nowMs - KEEP_DAYS * 86_400_000L
        val n = list().filter { it.deletedAtMs < cutoff }.count { runCatching { deleteForever(it) }.isSuccess }
        if (n > 0) AppLog.i("Trash", "Removed $n item(s) older than $KEEP_DAYS days")
        return n
    }

    private fun ensureDir() {
        if (!dir.exists() && !dir.mkdirs()) throw IOException("Could not create ${dir.absolutePath}")
        val nomedia = File(dir, ".nomedia")
        if (!nomedia.exists()) runCatching { nomedia.createNewFile() }
    }

    companion object {
        const val DIR_NAME = ".SortedTrash"
        const val ORIGIN = ".origin"
        const val KEEP_DAYS = 30

        /**
         * The volume root whose trash holds [path]: the SD card / USB drive it is on, else phone storage, else null.
         * A trash can only take items by rename, so each volume keeps its own `.SortedTrash` at its root.
         */
        fun rootOf(path: String, phoneRoot: String, driveRoots: List<String>): String? {
            val p = path.trimEnd('/')
            driveRoots.map { it.trimEnd('/') }.firstOrNull { p.startsWith("$it/") }?.let { return it }
            val phone = phoneRoot.trimEnd('/')
            return if (p.startsWith("$phone/")) phone else null
        }

        /** `report.pdf` -> `report (restored).pdf`, then `report (restored 2).pdf`, … */
        fun freeName(parent: File, name: String): File {
            val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
            val base = name.substring(0, dot)
            val ext = name.substring(dot)
            var n = 1
            while (true) {
                val candidate = File(parent, if (n == 1) "$base (restored)$ext" else "$base (restored $n)$ext")
                if (!candidate.exists()) return candidate
                n++
            }
        }
    }
}
