package com.shigarui.sorted.storage

import androidx.annotation.Keep
import com.shigarui.sorted.data.ConflictPolicy
import com.shigarui.sorted.data.StorageType
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Standalone UID 2000 loopback file server launched via Android's `app_process` over built-in Wireless ADB:
 * `SORTED_SHELL_TOKEN=<hex> setsid app_process / com.shigarui.sorted.storage.LocalShellServer <port>`
 *
 * Uses pure Java I/O (no hidden Android APIs or Binder dependencies) so it works across Android 11-17+
 * and can be tested directly on the JVM. Listens strictly on 127.0.0.1 and requires a constant-time
 * 256-bit token match on every connection.
 */
@Keep
class LocalShellServer(
    private val port: Int,
    private val token: String,
    private val exitOnShutdown: Boolean = false,
) {
    private val running = AtomicBoolean(false)
    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile var boundPort: Int = port
        private set
    private val pool = java.util.concurrent.ThreadPoolExecutor(0, 8, 30, java.util.concurrent.TimeUnit.SECONDS,
        java.util.concurrent.SynchronousQueue<Runnable>())
    private fun dispatch(client: Socket) {
        try { pool.execute { handleClient(client) } }
        catch (_: java.util.concurrent.RejectedExecutionException) { client.close() }
    }

    fun startBlocking() {
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 32)
        serverSocket = ss
        boundPort = ss.localPort
        running.set(true)
        try {
            while (running.get()) {
                val client = try {
                    ss.accept()
                } catch (_: IOException) {
                    break
                }
                dispatch(client)
            }
        } finally {
            stop()
        }
    }

    /** Starts the server in a background daemon thread (used by JVM unit tests). */
    fun startAsync(): Int {
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 32)
        serverSocket = ss
        boundPort = ss.localPort
        running.set(true)
        Thread({
            try {
                while (running.get()) {
                    val client = try {
                        ss.accept()
                    } catch (_: IOException) {
                        break
                    }
                dispatch(client)
                }
            } finally {
                stop()
            }
        }, "sorted-shell-accept").apply { isDaemon = true }.start()
        return boundPort
    }

    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        pool.shutdownNow()
    }

    private fun handleClient(socket: Socket) {
        try {
            socket.tcpNoDelay = true
            socket.soTimeout = 3000
            val inp = DataInputStream(BufferedInputStream(socket.getInputStream(), 64 * 1024))
            val out = DataOutputStream(BufferedOutputStream(socket.getOutputStream(), 64 * 1024))

            val clientToken = readFramedString(inp, 512)
            socket.soTimeout = 60000
            if (!constantTimeEquals(clientToken, token)) {
                out.writeByte(STATUS_ERR)
                writeFramedString(out, "Unauthorized")
                out.flush()
                return
            }

            val cmd = readFramedString(inp)
            when (cmd) {
                CMD_PING -> {
                    out.writeByte(STATUS_OK)
                    out.writeLong(currentPid())
                    out.flush()
                }
                CMD_SHUTDOWN -> {
                    out.writeByte(STATUS_OK)
                    out.flush()
                    running.set(false)
                    runCatching { serverSocket?.close() }
                    if (exitOnShutdown) {
                        Thread {
                            Thread.sleep(50)
                            kotlin.system.exitProcess(0)
                        }.start()
                    }
                }
                CMD_LIST -> {
                    val path = readFramedString(inp)
                    val listing = listDirTsv(path)
                    out.writeByte(if (listing == null) STATUS_ERR else STATUS_OK)
                    writeFramedString(out, listing ?: "Cannot read folder")
                    out.flush()
                }
                CMD_EXISTS -> {
                    val path = readFramedString(inp)
                    out.writeByte(STATUS_OK)
                    out.writeBoolean(File(path).exists())
                    out.flush()
                }
                CMD_ISDIR -> {
                    val path = readFramedString(inp)
                    out.writeByte(STATUS_OK)
                    out.writeBoolean(File(path).isDirectory)
                    out.flush()
                }
                CMD_LEN -> {
                    val path = readFramedString(inp)
                    val f = File(path)
                    out.writeByte(STATUS_OK)
                    out.writeLong(if (f.isDirectory) 0L else f.length())
                    out.flush()
                }
                CMD_MKDIR -> {
                    val path = readFramedString(inp)
                    val target = File(path)
                    val ok = target.exists() || target.mkdirs()
                    out.writeByte(STATUS_OK)
                    out.writeBoolean(ok)
                    out.flush()
                }
                CMD_CREATE -> {
                    val path = readFramedString(inp)
                    val target = File(path)
                    target.parentFile?.mkdirs()
                    val ok = runCatching { target.createNewFile() }.getOrDefault(false)
                    out.writeByte(STATUS_OK)
                    out.writeBoolean(ok)
                    out.flush()
                }
                CMD_RENAME -> {
                    val src = File(readFramedString(inp))
                    val dst = File(readFramedString(inp))
                    val ok = src.exists() && !dst.exists() && src.renameTo(dst)
                    out.writeByte(STATUS_OK)
                    out.writeBoolean(ok)
                    out.flush()
                }
                CMD_DELETE -> {
                    val f = File(readFramedString(inp))
                    val ok = if (!f.exists()) true else if (f.isDirectory) f.deleteRecursively() else f.delete()
                    out.writeByte(STATUS_OK)
                    out.writeBoolean(ok)
                    out.flush()
                }
                CMD_COPY -> {
                    val src = readFramedString(inp)
                    val dst = readFramedString(inp)
                    val overwrite = inp.readBoolean()
                    val ok = runCatching { copyPath(src, dst, overwrite) }.getOrElse { e ->
                        out.writeByte(STATUS_ERR)
                        writeFramedString(out, e.message ?: "Copy failed")
                        out.flush()
                        return
                    }
                    out.writeByte(STATUS_OK)
                    out.writeBoolean(ok)
                    out.flush()
                }
                CMD_MOVE -> {
                    val src = readFramedString(inp)
                    val dst = readFramedString(inp)
                    val overwrite = inp.readBoolean()
                    val ok = runCatching { movePath(src, dst, overwrite) }.getOrElse { e ->
                        out.writeByte(STATUS_ERR)
                        writeFramedString(out, e.message ?: "Move failed")
                        out.flush()
                        return
                    }
                    out.writeByte(STATUS_OK)
                    out.writeBoolean(ok)
                    out.flush()
                }
                CMD_STAT -> {
                    val path = readFramedString(inp)
                    val (count, bytes) = statSummary(path)
                    out.writeByte(STATUS_OK)
                    out.writeInt(count)
                    out.writeLong(bytes)
                    out.flush()
                }
                CMD_SEARCH -> {
                    val root = readFramedString(inp)
                    val query = readFramedString(inp)
                    val maxResults = inp.readInt().coerceIn(1, 2000)
                    val listing = searchDirTsv(root, query, maxResults)
                    out.writeByte(STATUS_OK)
                    writeFramedString(out, listing)
                    out.flush()
                }
                CMD_READ -> {
                    val path = readFramedString(inp)
                    val f = File(path)
                    if (!f.exists() || f.isDirectory) {
                        out.writeByte(STATUS_ERR)
                        writeFramedString(out, "Not a readable file: $path")
                        out.flush()
                        return
                    }
                    socket.soTimeout = 0
                    val len = f.length()
                    out.writeByte(STATUS_OK)
                    out.writeLong(len)
                    f.inputStream().use { fis ->
                        val buf = ByteArray(128 * 1024)
                        while (true) {
                            val r = fis.read(buf)
                            if (r <= 0) break
                            out.write(buf, 0, r)
                        }
                    }
                    out.flush()
                }
                CMD_WRITE -> {
                    val path = readFramedString(inp)
                    val f = File(path)
                    f.parentFile?.mkdirs()
                    val tmp = File.createTempFile(".sorted-write-", ".tmp", f.parentFile)
                    try {
                        tmp.outputStream().use { fos ->
                            out.writeByte(STATUS_OK)
                            out.flush()
                            val buf = ByteArray(128 * 1024)
                            while (true) {
                                val chunkLen = inp.readInt()
                                if (chunkLen == 0) break
                                if (chunkLen < 0 || chunkLen > MAX_CHUNK_BYTES) {
                                    throw IOException("Invalid chunk size: $chunkLen")
                                }
                                var remaining = chunkLen
                                while (remaining > 0) {
                                    val take = minOf(remaining, buf.size)
                                    inp.readFully(buf, 0, take)
                                    fos.write(buf, 0, take)
                                    remaining -= take
                                }
                            }
                            fos.flush()
                        }
                        if (!tmp.renameTo(f)) throw IOException("Cannot commit write")
                        out.writeByte(STATUS_OK)
                        out.flush()
                    } catch (e: Exception) {
                        runCatching {
                            out.writeByte(STATUS_ERR)
                            writeFramedString(out, e.message ?: "Write failed")
                            out.flush()
                        }
                    } finally { tmp.delete() }
                }
                else -> {
                    out.writeByte(STATUS_ERR)
                    writeFramedString(out, "Unknown command: $cmd")
                    out.flush()
                }
            }
        } catch (_: Exception) {
            // Connection dropped or timed out
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun listDirTsv(path: String): String? {
        val children = File(path).listFiles() ?: return null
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
        return sb.toString()
    }

    private fun copyPath(srcPath: String, dstPath: String, overwrite: Boolean): Boolean {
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

    private fun copyDir(srcDir: File, dstDir: File): Boolean {
        if (!dstDir.exists() && !dstDir.mkdirs()) return false
        srcDir.listFiles()?.forEach { child ->
            val out = File(dstDir, child.name)
            if (child.isDirectory) {
                if (!copyDir(child, out)) return false
            } else {
                child.inputStream().use { inp -> out.outputStream().use { o -> inp.copyTo(o, 128 * 1024) } }
                out.setLastModified(child.lastModified())
            }
        }
        return true
    }

    private fun movePath(srcPath: String, dstPath: String, overwrite: Boolean): Boolean {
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
        return if (src.isDirectory) src.deleteRecursively() else src.delete()
    }

    private fun statSummary(path: String): Pair<Int, Long> {
        val root = File(path)
        if (!root.exists()) return 0 to 0L
        if (!root.isDirectory) return 1 to root.length()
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
        return count to bytes
    }

    private fun searchDirTsv(rootPath: String, query: String, maxResults: Int): String {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return ""
        val sb = StringBuilder()
        var found = 0
        fun walk(d: File, depth: Int) {
            if (depth > 6 || found >= maxResults) return
            val children = d.listFiles() ?: return
            for (f in children) {
                if (found >= maxResults) return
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
        return sb.toString()
    }

    private fun currentPid(): Long = runCatching {
        File("/proc/self").canonicalFile.name.toLong()
    }.getOrDefault(0L)

    companion object {
        const val ENV_TOKEN = "SORTED_SHELL_TOKEN"

        internal const val STATUS_OK = 1
        internal const val STATUS_ERR = 0
        internal const val MAX_STRING_BYTES = 32 * 1024 * 1024
        internal const val MAX_CHUNK_BYTES = 1024 * 1024

        internal const val CMD_PING = "PING"
        internal const val CMD_SHUTDOWN = "SHUTDOWN"
        internal const val CMD_LIST = "LIST"
        internal const val CMD_EXISTS = "EXISTS"
        internal const val CMD_ISDIR = "ISDIR"
        internal const val CMD_LEN = "LEN"
        internal const val CMD_MKDIR = "MKDIR"
        internal const val CMD_CREATE = "CREATE"
        internal const val CMD_RENAME = "RENAME"
        internal const val CMD_DELETE = "DELETE"
        internal const val CMD_COPY = "COPY"
        internal const val CMD_MOVE = "MOVE"
        internal const val CMD_STAT = "STAT"
        internal const val CMD_SEARCH = "SEARCH"
        internal const val CMD_READ = "READ"
        internal const val CMD_WRITE = "WRITE"

        internal fun writeFramedString(out: DataOutputStream, value: String) {
            val bytes = value.toByteArray(Charsets.UTF_8)
            out.writeInt(bytes.size)
            if (bytes.isNotEmpty()) out.write(bytes)
        }

        internal fun readFramedString(inp: DataInputStream, limit: Int = MAX_STRING_BYTES): String {
            val len = inp.readInt()
            if (len < 0 || len > limit) throw IOException("Invalid frame length: $len")
            if (len == 0) return ""
            val bytes = ByteArray(len)
            inp.readFully(bytes)
            return String(bytes, Charsets.UTF_8)
        }

        internal fun constantTimeEquals(a: String, b: String): Boolean {
            val ab = a.toByteArray(Charsets.UTF_8)
            val bb = b.toByteArray(Charsets.UTF_8)
            return ab.isNotEmpty() && MessageDigest.isEqual(ab, bb)
        }

        @Keep
        @JvmStatic
        fun main(args: Array<String>) {
            val port = args.getOrNull(0)?.toIntOrNull() ?: return
            val token = System.getenv(ENV_TOKEN)?.takeIf { it.isNotBlank() }
                ?: args.getOrNull(1)?.takeIf { it.isNotBlank() }
                ?: return
            LocalShellServer(port = port, token = token, exitOnShutdown = true).startBlocking()
        }
    }
}

internal abstract class ShellOutput : OutputStream() {
    abstract fun abort()
}

internal inline fun <T> OutputStream.commitOnSuccess(write: (OutputStream) -> T): T = use {
    try { write(it) } catch (e: Throwable) {
        (it as? ShellOutput)?.abort()
        throw e
    }
}

/**
 * Client for [LocalShellServer] over loopback TCP (`127.0.0.1`).
 */
class LocalShellClient(
    val port: Int,
    private val token: String,
    private val host: String = "127.0.0.1",
) {
    private fun openSocket(connectTimeoutMs: Int = 2_000, readTimeoutMs: Int = 30_000): Socket {
        val s = Socket()
        s.tcpNoDelay = true
        s.connect(InetSocketAddress(host, port), connectTimeoutMs)
        s.soTimeout = readTimeoutMs
        return s
    }

    private inline fun <T> call(
        cmd: String,
        connectTimeoutMs: Int = 2_000,
        readTimeoutMs: Int = 30_000,
        writeArgs: (DataOutputStream) -> Unit = {},
        readResp: (DataInputStream) -> T,
    ): T {
        openSocket(connectTimeoutMs, readTimeoutMs).use { sock ->
            val out = DataOutputStream(BufferedOutputStream(sock.getOutputStream(), 16 * 1024))
            val inp = DataInputStream(BufferedInputStream(sock.getInputStream(), 64 * 1024))
            LocalShellServer.writeFramedString(out, token)
            LocalShellServer.writeFramedString(out, cmd)
            writeArgs(out)
            out.flush()
            val status = inp.readUnsignedByte()
            if (status != LocalShellServer.STATUS_OK) {
                val msg = runCatching { LocalShellServer.readFramedString(inp) }.getOrDefault("Shell daemon error")
                throw IOException(msg)
            }
            return readResp(inp)
        }
    }

    fun ping(timeoutMs: Int = 800): Boolean = runCatching {
        call(LocalShellServer.CMD_PING, connectTimeoutMs = timeoutMs, readTimeoutMs = timeoutMs) { it.readLong() }
        true
    }.getOrDefault(false)

    fun shutdown() {
        runCatching {
            call(LocalShellServer.CMD_SHUTDOWN, connectTimeoutMs = 800, readTimeoutMs = 800) { Unit }
        }
    }

    fun listDir(path: String): List<FileEntry> {
        val raw = call(LocalShellServer.CMD_LIST, writeArgs = { LocalShellServer.writeFramedString(it, path) }) {
            LocalShellServer.readFramedString(it)
        }
        return parseListingLines(raw)
    }

    fun listRecursive(path: String, maxDepth: Int = 5): List<FileEntry> {
        val out = mutableListOf<FileEntry>()
        fun walk(dir: String, depth: Int) {
            if (depth > maxDepth) return
            for (item in listDir(dir)) {
                if (item.isDir) walk(item.path, depth + 1) else out += item
            }
        }
        walk(path, 0)
        return out
    }

    fun exists(path: String): Boolean =
        call(LocalShellServer.CMD_EXISTS, writeArgs = { LocalShellServer.writeFramedString(it, path) }) { it.readBoolean() }

    fun isDirectory(path: String): Boolean =
        call(LocalShellServer.CMD_ISDIR, writeArgs = { LocalShellServer.writeFramedString(it, path) }) { it.readBoolean() }

    fun fileLength(path: String): Long =
        call(LocalShellServer.CMD_LEN, writeArgs = { LocalShellServer.writeFramedString(it, path) }) { it.readLong() }

    fun mkdir(parentPath: String, name: String) {
        val clean = FilePaths.safeName(name)
        val target = FilePaths.join(parentPath, clean)
        val ok = call(LocalShellServer.CMD_MKDIR, writeArgs = { LocalShellServer.writeFramedString(it, target) }) { it.readBoolean() }
        if (!ok) throw IOException("Could not create folder $clean")
    }

    fun mkdirRaw(dirPath: String): Boolean =
        call(LocalShellServer.CMD_MKDIR, writeArgs = { LocalShellServer.writeFramedString(it, dirPath) }) { it.readBoolean() }

    fun createFile(parentPath: String, name: String) {
        val clean = FilePaths.safeName(name)
        val target = FilePaths.join(parentPath, clean)
        val ok = call(LocalShellServer.CMD_CREATE, writeArgs = { LocalShellServer.writeFramedString(it, target) }) { it.readBoolean() }
        if (!ok) throw IOException("Could not create file $clean")
    }

    fun rename(srcPath: String, newName: String) {
        val clean = FilePaths.safeName(newName)
        val dst = FilePaths.join(FilePaths.parent(srcPath), clean)
        val ok = call(LocalShellServer.CMD_RENAME, writeArgs = {
            LocalShellServer.writeFramedString(it, srcPath)
            LocalShellServer.writeFramedString(it, dst)
        }) { it.readBoolean() }
        if (!ok) throw IOException("Could not rename to $clean")
    }

    fun delete(path: String) {
        val ok = call(LocalShellServer.CMD_DELETE, writeArgs = { LocalShellServer.writeFramedString(it, path) }) { it.readBoolean() }
        if (!ok) throw IOException("Could not delete ${FilePaths.name(path)}")
    }

    fun resolveDestination(destDirPath: String, fileName: String, conflict: ConflictPolicy): String? {
        mkdirRaw(destDirPath)
        val direct = FilePaths.join(destDirPath, fileName)
        if (!exists(direct)) return direct
        return when (conflict) {
            ConflictPolicy.SKIP -> null
            ConflictPolicy.OVERWRITE -> direct
            ConflictPolicy.RENAME -> {
                val chosen = FilePaths.nextAvailableName(fileName) { exists(FilePaths.join(destDirPath, it)) }
                FilePaths.join(destDirPath, chosen)
            }
        }
    }

    fun copyLocal(srcPath: String, destDirPath: String, conflict: ConflictPolicy): String? {
        val dst = resolveDestination(destDirPath, FilePaths.name(srcPath), conflict) ?: return null
        val ok = call(
            LocalShellServer.CMD_COPY,
            readTimeoutMs = 0,
            writeArgs = {
                LocalShellServer.writeFramedString(it, srcPath)
                LocalShellServer.writeFramedString(it, dst)
                it.writeBoolean(conflict == ConflictPolicy.OVERWRITE)
            },
        ) { it.readBoolean() }
        if (!ok) throw IOException("Copy failed for ${FilePaths.name(srcPath)}")
        return dst
    }

    fun moveLocal(srcPath: String, destDirPath: String, conflict: ConflictPolicy): String? {
        val dst = resolveDestination(destDirPath, FilePaths.name(srcPath), conflict) ?: return null
        val ok = call(
            LocalShellServer.CMD_MOVE,
            readTimeoutMs = 0,
            writeArgs = {
                LocalShellServer.writeFramedString(it, srcPath)
                LocalShellServer.writeFramedString(it, dst)
                it.writeBoolean(conflict == ConflictPolicy.OVERWRITE)
            },
        ) { it.readBoolean() }
        if (!ok) throw IOException("Move failed for ${FilePaths.name(srcPath)}")
        return dst
    }

    fun statSummary(path: String): Pair<Int, Long> =
        call(LocalShellServer.CMD_STAT, readTimeoutMs = 60_000, writeArgs = { LocalShellServer.writeFramedString(it, path) }) {
            it.readInt() to it.readLong()
        }

    fun search(rootPath: String, query: String, maxResults: Int = 200): List<FileEntry> {
        val raw = call(LocalShellServer.CMD_SEARCH, readTimeoutMs = 60_000, writeArgs = {
            LocalShellServer.writeFramedString(it, rootPath)
            LocalShellServer.writeFramedString(it, query)
            it.writeInt(maxResults)
        }) { LocalShellServer.readFramedString(it) }
        return parseListingLines(raw)
    }

    fun openInputStream(path: String): InputStream {
        val sock = openSocket(connectTimeoutMs = 2_000, readTimeoutMs = 0)
        try {
            val out = DataOutputStream(BufferedOutputStream(sock.getOutputStream(), 4 * 1024))
            val inp = DataInputStream(BufferedInputStream(sock.getInputStream(), 128 * 1024))
            LocalShellServer.writeFramedString(out, token)
            LocalShellServer.writeFramedString(out, LocalShellServer.CMD_READ)
            LocalShellServer.writeFramedString(out, path)
            out.flush()
            val status = inp.readUnsignedByte()
            if (status != LocalShellServer.STATUS_OK) {
                val msg = runCatching { LocalShellServer.readFramedString(inp) }.getOrDefault("Could not read $path")
                throw IOException(msg)
            }
            val expectedLen = inp.readLong()
            return object : InputStream() {
                private var remaining = expectedLen
                private var closed = false

                override fun read(): Int {
                    if (remaining <= 0L) return -1
                    val b = inp.read()
                    if (b >= 0) remaining--
                    return b
                }

                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (remaining <= 0L) return -1
                    val take = minOf(len.toLong(), remaining).toInt()
                    val r = inp.read(b, off, take)
                    if (r < 0) throw EOFException("Unexpected EOF reading $path")
                    remaining -= r
                    return r
                }

                override fun close() {
                    if (closed) return
                    closed = true
                    runCatching { sock.close() }
                }
            }
        } catch (e: Exception) {
            runCatching { sock.close() }
            throw e
        }
    }

    fun openOutputStream(path: String): OutputStream {
        val sock = openSocket(connectTimeoutMs = 2_000, readTimeoutMs = 60000)
        try {
            val out = DataOutputStream(BufferedOutputStream(sock.getOutputStream(), 128 * 1024))
            val inp = DataInputStream(BufferedInputStream(sock.getInputStream(), 4 * 1024))
            LocalShellServer.writeFramedString(out, token)
            LocalShellServer.writeFramedString(out, LocalShellServer.CMD_WRITE)
            LocalShellServer.writeFramedString(out, path)
            out.flush()
            val status = inp.readUnsignedByte()
            if (status != LocalShellServer.STATUS_OK) {
                val msg = runCatching { LocalShellServer.readFramedString(inp) }.getOrDefault("Could not open $path for writing")
                throw IOException(msg)
            }
            return object : ShellOutput() {
                override fun abort() { closed = true; runCatching { sock.close() } }
                private val single = ByteArray(1)
                private var closed = false

                override fun write(b: Int) {
                    single[0] = b.toByte()
                    write(single, 0, 1)
                }

                override fun write(b: ByteArray, off: Int, len: Int) {
                    if (closed) throw IOException("Stream closed")
                    try {
                        var pos = off
                        var left = len
                        while (left > 0) {
                            val chunk = minOf(left, 64 * 1024)
                            out.writeInt(chunk)
                            out.write(b, pos, chunk)
                            pos += chunk
                            left -= chunk
                        }
                    } catch (e: Exception) { abort(); throw e }
                }

                override fun flush() {
                    if (!closed) try { out.flush() } catch (e: Exception) { abort(); throw e }
                }

                override fun close() {
                    if (closed) return
                    closed = true
                    try {
                        out.writeInt(0)
                        out.flush()
                        val finalStatus = inp.readUnsignedByte()
                        if (finalStatus != LocalShellServer.STATUS_OK) {
                            val msg = runCatching { LocalShellServer.readFramedString(inp) }.getOrDefault("Write failed")
                            throw IOException(msg)
                        }
                    } finally {
                        runCatching { sock.close() }
                    }
                }
            }
        } catch (e: Exception) {
            runCatching { sock.close() }
            throw e
        }
    }

    private fun parseListingLines(raw: String): List<FileEntry> {
        if (raw.isBlank()) return emptyList()
        val out = mutableListOf<FileEntry>()
        for (line in raw.lineSequence()) {
            if (line.isBlank()) continue
            val parts = line.split('\t')
            if (parts.size < 5) continue
            val isDir = parts[0] == "1"
            val size = parts[1].toLongOrNull() ?: 0L
            val mod = parts[2].toLongOrNull() ?: 0L
            val name = parts[3]
            val path = parts[4]
            out += FileEntry(
                storage = StorageType.LOCAL,
                path = path,
                name = name,
                isDir = isDir,
                size = if (isDir) 0L else size,
                modifiedMs = mod,
            )
        }
        return out
    }
}
