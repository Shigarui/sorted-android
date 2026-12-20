package com.shigarui.sorted.data

import android.content.Context
import com.shigarui.sorted.storage.LocalStorage
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.nio.file.Files
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

internal object BeforeUpdate {
    fun prefs(ctx: Context) = ctx.getSharedPreferences("before_updates", Context.MODE_PRIVATE)

    class AccessError : java.io.IOException("Allow All files access and check that Download is writable before backing up.")
    fun requireWritable(root: File, allowed: Boolean) {
        if (!allowed || (!root.isDirectory && !root.mkdirs()) || !root.canWrite()) throw AccessError()
    }
    suspend fun run(ctx: Context, id: String, pkg: String): String? {
        val p = prefs(ctx)
        val folders = p.getStringSet("paths:$id", emptySet()).orEmpty().sorted().map(::File)
        val data = p.getBoolean("data:$id", false)
        if (folders.isEmpty() && !data) return null
        val root = File(LocalStorage.defaultRoot(), "Download/Sorted Update Backups")
        requireWritable(root, android.os.Build.VERSION.SDK_INT < 30 || android.os.Environment.isExternalStorageManager())
        val name = "$pkg-${System.currentTimeMillis()}"
        if (folders.isNotEmpty()) pack(folders, File(root, "$name-folders.zip"))
        if (data) {
            val target = File(root, "$name-data.zip")
            verified(target) { tmp ->
                val count = tmp.outputStream().use { out ->
                    DataBackups.lock.withLock { DataArchive.export(DataBackups.tree(), setOf(pkg), out) {} }
                }
                check(count.files > 0 && count.skipped == 0 && count.unavailable.isEmpty())
            }
        }
        p.edit().putString("last:$id", name).apply()
        return name
    }

    suspend fun pack(folders: List<File>, target: File) {
        val sources = folders.map { it.canonicalFile }
        require(sources.isNotEmpty() && sources.all {
            it.isDirectory && it.parentFile != null && !target.canonicalFile.toPath().startsWith(it.toPath())
        })
        verified(target) { tmp ->
            val buffer = ByteArray(131072)
            ZipOutputStream(tmp.outputStream().buffered()).use { out ->
                out.setLevel(1)
                var entries = 0
                suspend fun add(file: File, path: String, depth: Int): Int {
                    currentCoroutineContext().ensureActive()
                    require(++entries <= 250000 && depth <= 100 && !Files.isSymbolicLink(file.toPath()))
                    require('\\' !in file.name && file.name != ".." && file.name != ".")
                    if (file.isDirectory) {
                        var total = 0
                        val children = checkNotNull(file.listFiles())
                        for (child in children) total += add(child, "$path/${child.name}", depth + 1)
                        return total
                    }
                    check(file.isFile)
                    val size = file.length()
                    val time = file.lastModified()
                    out.putNextEntry(ZipEntry(path).apply { this.time = time })
                    var bytes = 0L
                    file.inputStream().use { input ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            bytes += n
                        }
                    }
                    out.closeEntry()
                    check(bytes == size && size == file.length() && time == file.lastModified())
                    return 1
                }
                sources.forEachIndexed { i, dir -> check(add(dir, "${i + 1}-${dir.name}", 0) > 0) }
            }
        }
    }

    private suspend fun verified(target: File, write: suspend (File) -> Unit) {
        val parent = checkNotNull(target.parentFile)
        check(parent.isDirectory || parent.mkdirs())
        val tmp = File.createTempFile("backup-", ".partial", parent)
        try {
            write(tmp)
            val buf = ByteArray(131072)
            ZipFile(tmp).use { zip ->
                for (entry in zip.entries()) {
                    if (entry.isDirectory) continue
                    val crc = CRC32()
                    zip.getInputStream(entry).use { input ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buf)
                            if (count < 0) break
                            crc.update(buf, 0, count)
                        }
                    }
                    check(crc.value == entry.crc)
                }
            }
            currentCoroutineContext().ensureActive()
            check(!target.exists() && tmp.renameTo(target))
        } finally { tmp.delete() }
    }
}
