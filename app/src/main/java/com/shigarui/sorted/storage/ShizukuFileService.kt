package com.shigarui.sorted.storage

import android.content.Context
import android.os.ParcelFileDescriptor
import androidx.annotation.Keep
import com.shigarui.sorted.shizuku.IShizukuFileService
import java.io.File
import kotlin.system.exitProcess

/**
 * Privileged Shizuku UserService running under ADB shell (UID 2000) so Sorted can browse,
 * copy, move, rename, delete, search, and auto-sort inside `/Android/data` and `/Android/obb`.
 */
@Keep
class ShizukuFileService : IShizukuFileService.Stub {

    @Keep
    constructor() : super()

    @Keep
    constructor(@Suppress("UNUSED_PARAMETER") context: Context) : super()

    override fun destroy() {
        exitProcess(0)
    }

    private fun pipe(text: String): ParcelFileDescriptor {
        val ends = ParcelFileDescriptor.createPipe()
        kotlin.concurrent.thread(isDaemon = true) {
            runCatching {
                ParcelFileDescriptor.AutoCloseOutputStream(ends[1]).bufferedWriter().use { it.write(text) }
            }
        }
        return ends[0]
    }
    override fun listDir(path: String): ParcelFileDescriptor {
        val children = File(path).listFiles() ?: error("Cannot read folder")
        val sb = StringBuilder()
        for (f in children) {
            val isDir = if (f.isDirectory) "1" else "0"
            val size = if (f.isDirectory) 0L else f.length()
            val mod = f.lastModified()
            val cleanName = f.name.replace('\t', ' ').replace('\n', ' ')
            val cleanPath = f.absolutePath.replace('\t', ' ').replace('\n', ' ')
            sb.append(isDir).append('\t')
                .append(size).append('\t')
                .append(mod).append('\t')
                .append(cleanName).append('\t')
                .append(cleanPath).append('\n')
        }
        return pipe(sb.toString())
    }

    override fun exists(path: String): Boolean = File(path).exists()

    override fun isDirectory(path: String): Boolean = File(path).isDirectory

    override fun fileLength(path: String): Long = File(path).let { if (it.isDirectory) 0L else it.length() }

    override fun mkdir(path: String): Boolean {
        val target = File(path)
        return target.exists() || target.mkdirs()
    }

    override fun createFile(path: String): Boolean {
        val target = File(path)
        target.parentFile?.mkdirs()
        return target.createNewFile()
    }

    override fun renamePath(srcPath: String, dstPath: String): Boolean {
        val src = File(srcPath)
        val dst = File(dstPath)
        if (!src.exists() || dst.exists()) return false
        return src.renameTo(dst)
    }

    override fun deletePath(path: String): Boolean {
        val f = File(path)
        if (!f.exists()) return true
        return if (f.isDirectory) f.deleteRecursively() else f.delete()
    }

    override fun copyPath(srcPath: String, dstPath: String, overwrite: Boolean): Boolean {
        val src = File(srcPath)
        val dst = File(dstPath)
        if (!src.exists()) return false
        if (src.absolutePath == dst.absolutePath) return true
        if (dst.exists()) {
            if (!overwrite) return false
            if (dst.isDirectory) dst.deleteRecursively() else dst.delete()
        }
        dst.parentFile?.mkdirs()
        return if (src.isDirectory) {
            copyDir(src, dst)
        } else {
            src.inputStream().use { inp ->
                dst.outputStream().use { out -> inp.copyTo(out, 128 * 1024) }
            }
            dst.setLastModified(src.lastModified())
            true
        }
    }

    override fun movePath(srcPath: String, dstPath: String, overwrite: Boolean): Boolean {
        val src = File(srcPath)
        val dst = File(dstPath)
        if (!src.exists()) return false
        if (src.absolutePath == dst.absolutePath) return true
        if (dst.exists()) {
            if (!overwrite) return false
            if (dst.isDirectory) dst.deleteRecursively() else dst.delete()
        }
        dst.parentFile?.mkdirs()
        if (src.renameTo(dst)) return true
        if (!copyPath(srcPath, dstPath, overwrite)) return false
        return deletePath(srcPath)
    }

    override fun openFile(path: String, mode: String): ParcelFileDescriptor {
        val f = File(path)
        val flags = when (mode) {
            "w", "wt" -> {
                f.parentFile?.mkdirs()
                ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE
            }
            "rw" -> {
                f.parentFile?.mkdirs()
                ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE
            }
            else -> ParcelFileDescriptor.MODE_READ_ONLY
        }
        return ParcelFileDescriptor.open(f, flags)
    }

    override fun statSummary(path: String): String {
        val root = File(path)
        if (!root.exists()) return "0\t0"
        if (!root.isDirectory) return "1\t${root.length()}"
        var count = 0
        var bytes = 0L
        fun walk(d: File, depth: Int) {
            if (depth > 10) return
            d.listFiles()?.forEach { f ->
                if (f.isDirectory) walk(f, depth + 1) else {
                    count++
                    bytes += f.length()
                }
            }
        }
        walk(root, 0)
        return "$count\t$bytes"
    }

    override fun searchDir(rootPath: String, query: String, maxResults: Int): ParcelFileDescriptor {
        val limit = maxResults.coerceIn(0, 5000)
        val q = query.trim().lowercase()
        if (q.isEmpty()) return pipe("")
        val sb = StringBuilder()
        var found = 0
        fun walk(d: File, depth: Int) {
            if (depth > 6 || found >= limit) return
            val children = d.listFiles() ?: return
            for (f in children) {
                if (found >= limit) return
                if (f.name.lowercase().contains(q)) {
                    val isDir = if (f.isDirectory) "1" else "0"
                    val size = if (f.isDirectory) 0L else f.length()
                    val mod = f.lastModified()
                    val cleanName = f.name.replace('\t', ' ').replace('\n', ' ')
                    val cleanPath = f.absolutePath.replace('\t', ' ').replace('\n', ' ')
                    sb.append(isDir).append('\t')
                        .append(size).append('\t')
                        .append(mod).append('\t')
                        .append(cleanName).append('\t')
                        .append(cleanPath).append('\n')
                    found++
                }
                if (f.isDirectory && !f.name.startsWith(".")) walk(f, depth + 1)
            }
        }
        walk(File(rootPath), 0)
        return pipe(sb.toString())
    }

    private fun copyDir(srcDir: File, dstDir: File): Boolean {
        if (!dstDir.exists() && !dstDir.mkdirs()) return false
        srcDir.listFiles()?.forEach { child ->
            val out = File(dstDir, child.name)
            if (child.isDirectory) {
                if (!copyDir(child, out)) return false
            } else {
                child.inputStream().use { inp -> out.outputStream().use { o -> inp.copyTo(o, 128 * 1024) } }
            }
        }
        return true
    }
}
