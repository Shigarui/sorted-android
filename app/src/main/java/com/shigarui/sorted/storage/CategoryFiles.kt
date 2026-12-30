package com.shigarui.sorted.storage

import com.shigarui.sorted.data.StorageType
import kotlinx.coroutines.CancellationException
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.util.PriorityQueue

/** The files behind one Storage overview category. [count] and [bytes] cover all of them, [files] the largest ones. */
data class CategoryFiles(val files: List<FileEntry>, val count: Int, val bytes: Long, val partial: Boolean = false) {
    /** Some files were left out of the list to save memory. */
    val capped get() = files.size < count

    fun without(gone: Set<String>): CategoryFiles {
        val (removed, left) = files.partition { it.path in gone }
        return copy(files = left, count = count - removed.size, bytes = bytes - removed.sumOf { it.size })
    }

    /** Keeps the largest [limit] files and counts the rest, so a huge share can't fill the memory. */
    class Collector(private val limit: Int) {
        private val smallestFirst = PriorityQueue<FileEntry>(compareBy { it.size })
        private var count = 0
        private var bytes = 0L

        fun add(size: Long, entry: () -> FileEntry) {
            count++
            bytes += size
            if (smallestFirst.size >= limit) {
                if (size <= smallestFirst.peek()!!.size) return
                smallestFirst.poll()
            }
            smallestFirst += entry()
        }

        fun result(partial: Boolean = false) = CategoryFiles(smallestFirst.toList(), count, bytes, partial)
    }

    enum class Order(val label: String, val comparator: Comparator<FileEntry>) {
        LARGEST("Largest", compareByDescending<FileEntry> { it.size }.thenBy { it.path }),
        // Some servers give no date. Those files go last, so they never pass for the oldest.
        OLDEST("Oldest", compareBy<FileEntry> { it.modifiedMs <= 0 }.thenBy { it.modifiedMs }.thenBy { it.path }),
        NEWEST("Newest", compareByDescending<FileEntry> { it.modifiedMs }.thenBy { it.path }),
        NAME("Name", compareBy<FileEntry, String>(String.CASE_INSENSITIVE_ORDER) { it.name }.thenBy { it.path }),
    }

    companion object {
        /** Phone and drives: one category at a time. */
        const val LOCAL_LIMIT = 20_000

        /** Network and picked folders: every category is kept, so opening one doesn't scan the network again. */
        const val REMOTE_LIMIT = 2_000

        /** Reads [roots] again for the files of one [kind]. Fails only when none of them can be read. */
        suspend fun local(roots: List<Path>, kind: FileKind, limit: Int = LOCAL_LIMIT): CategoryFiles {
            val found = Collector(limit)
            var partial = false
            var failure: Exception? = null
            var read = 0
            for (root in roots) try {
                val usage = StorageUsage.local(root) { file, attrs, k ->
                    if (k == kind) found.add(attrs.size()) {
                        FileEntry(StorageType.LOCAL, file.toString(), file.fileName.toString(), false, attrs.size(), attrs.lastModifiedTime().toMillis())
                    }
                }
                read++
                partial = partial || usage.partial
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                partial = true
                failure = e
            }
            if (read == 0) throw failure ?: IOException("Nothing to read")
            return found.result(partial)
        }

        /** Why a phone or drive file from an older list must be left alone, or null when it's still the same file. */
        fun changed(entry: FileEntry): String? {
            val now = try {
                Files.readAttributes(java.io.File(entry.path).toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            } catch (_: NoSuchFileException) {
                return "it's no longer there"
            } catch (_: IOException) {
                return "it can't be read any more"
            }
            return if (now.isRegularFile && now.size() == entry.size && now.lastModifiedTime().toMillis() == entry.modifiedMs) null
            else "it changed after the scan"
        }
    }
}
