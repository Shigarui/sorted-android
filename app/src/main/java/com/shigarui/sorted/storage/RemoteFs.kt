package com.shigarui.sorted.storage

import com.shigarui.sorted.AppLog
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import com.jcraft.jsch.SftpException
import com.jcraft.jsch.UIKeyboardInteractive
import com.jcraft.jsch.UserInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import okio.source
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPFile
import org.apache.commons.net.ftp.FTPReply
import org.apache.commons.net.ftp.FTPSClient
import org.apache.commons.net.util.TrustManagerUtils
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.time.Duration
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/** One server's file operations. All paths are server-absolute. Implementations are thread-safe. */
interface RemoteFs {
    suspend fun quota(rootPath: String): StorageQuota? = null
    suspend fun list(dir: String): List<RemoteItem>
    suspend fun stat(path: String): RemoteItem?
    suspend fun mkdir(path: String)
    /** Deletes a file, or a folder with everything inside it. */
    suspend fun delete(path: String, isDir: Boolean)
    suspend fun rename(from: String, to: String)
    /** Caller must close the stream; closing it releases the server-side transfer. */
    suspend fun openRead(path: String): InputStream
    suspend fun write(path: String, size: Long, input: InputStream, onBytes: ((Long) -> Unit)? = null)
    /** Connects, lists the root folder, and returns a short plain-words result. */
    suspend fun test(rootPath: String): String
    fun close()
    /** How this server swaps a finished temporary file in, when it can't replace a file in one step (for recovery). */
    val swapOps: PartialWrite.Ops? get() = null
}

private fun parentOf(path: String): String = FilePaths.parent(RemotePaths.normalize(path))

/** Recursive delete shared by servers without a one-call folder delete (SFTP, FTP). */
private suspend fun RemoteFs.deleteTree(path: String, deleteFile: suspend (String) -> Unit, deleteDir: suspend (String) -> Unit) {
    for (child in list(path)) {
        if (child.isDir) deleteTree(child.path, deleteFile, deleteDir) else deleteFile(child.path)
    }
    deleteDir(path)
}

/** Wraps a stream so close() also releases whatever produced it (channel, FTP data connection, HTTP response). */
private class ReleasingInputStream(inner: InputStream, private val release: () -> Unit) : FilterInputStream(inner) {
    private var closed = false
    override fun close() {
        if (closed) return
        closed = true
        try {
            super.close()
        } finally {
            runCatching { release() }
        }
    }
}

// ---------------------------------------------------------------------------------------------- SFTP

/**
 * SFTP over one shared SSH session (JSch); every operation opens its own channel, so listings,
 * downloads and uploads can run at the same time. The server's host key is pinned on first connect.
 */
class SftpFs(
    private val conn: RemoteConnection,
    private val secrets: () -> RemoteSecrets,
    private val onHostKeyLearned: (String) -> Unit,
) : RemoteFs {
    private val lock = Mutex()
    @Volatile private var session: Session? = null
    @Volatile private var pinned: String = conn.hostKeyFingerprint

    private suspend fun session(): Session = lock.withLock {
        session?.takeIf { it.isConnected } ?: connect().also { session = it }
    }

    private fun connect(): Session {
        val s = secrets()
        val jsch = JSch()
        if (s.privateKey.isNotBlank()) {
            jsch.addIdentity(
                conn.name,
                s.privateKey.trim().toByteArray(Charsets.UTF_8),
                null,
                s.passphrase.takeIf { it.isNotEmpty() }?.toByteArray(Charsets.UTF_8),
            )
        }
        // The server proves its key during the handshake, before any password or key is sent: a changed key stops
        // the connection there. The first key seen is pinned only once the whole connection worked.
        val trust = PinnedHostKeyRepository(jsch) { pinned }
        jsch.hostKeyRepository = trust
        val ses = jsch.getSession(conn.username.ifBlank { null }, conn.host.trim(), conn.port)
        if (s.password.isNotEmpty()) ses.setPassword(s.password.toByteArray(Charsets.UTF_8))
        ses.userInfo = PasswordAnswerer(s.password)
        ses.setConfig("StrictHostKeyChecking", "yes")
        ses.setConfig("PreferredAuthentications", "publickey,keyboard-interactive,password")
        ses.serverAliveInterval = 20_000
        ses.serverAliveCountMax = 3
        try {
            ses.connect(15_000)
        } catch (e: JSchException) {
            if (trust.changed) throw IOException(changedKeyMessage(pinned, trust.seen), e)
            throw IOException(sshMessage(e), e)
        }
        val fp = ses.hostKey.getFingerPrint(jsch)
        val known = pinned
        if (known.isBlank()) {
            pinned = fp
            onHostKeyLearned(fp)
            AppLog.i("Sftp", "${conn.id}: pinned server key $fp")
        } else if (!known.equals(fp, ignoreCase = true)) {
            ses.disconnect()
            throw IOException(changedKeyMessage(known, fp))
        }
        return ses
    }

    private fun changedKeyMessage(known: String, now: String) =
        "Server identity changed for ${conn.host} (was $known, now $now), so Sorted didn't log in. " +
            "If you reinstalled or replaced the server, clear the saved key in the connection's settings."

    private fun sshMessage(e: JSchException): String {
        val m = e.message.orEmpty()
        return when {
            m.contains("Auth fail", true) || m.contains("Auth cancel", true) -> "Server refused the username, password or key"
            m.contains("timeout", true) -> "Server didn't answer (check the address, port and that you're on the right network)"
            m.contains("UnknownHost", true) || e.cause is java.net.UnknownHostException -> "Can't find server ${conn.host}"
            e.cause is java.net.ConnectException -> "Connection refused on port ${conn.port}"
            m.contains("invalid privatekey", true) -> "That private key format isn't supported (use an RSA or ECDSA key in PEM or OpenSSH format)"
            else -> "SSH: ${m.ifBlank { e.javaClass.simpleName }}"
        }
    }

    private class PasswordAnswerer(private val password: String) : UserInfo, UIKeyboardInteractive {
        override fun getPassphrase(): String? = null
        override fun getPassword(): String = password
        override fun promptPassword(message: String?): Boolean = password.isNotEmpty()
        override fun promptPassphrase(message: String?): Boolean = false
        override fun promptYesNo(message: String?): Boolean = false
        override fun showMessage(message: String?) {}
        override fun promptKeyboardInteractive(
            destination: String?, name: String?, instruction: String?, prompt: Array<out String>?, echo: BooleanArray?,
        ): Array<String>? = if (password.isEmpty()) null else Array(prompt?.size ?: 0) { password }
    }

    private suspend fun openChannel(): ChannelSftp {
        var last: Exception? = null
        for (attempt in 0..1) {
            val ses = session()
            try {
                return (ses.openChannel("sftp") as ChannelSftp).also { it.connect(10_000) }
            } catch (e: JSchException) {
                // Dead session (phone slept, Wi-Fi changed): reconnect once.
                last = e
                lock.withLock { if (session === ses) { runCatching { ses.disconnect() }; session = null } }
            }
        }
        throw IOException("SFTP connection lost: ${last?.message}", last)
    }

    /** [abortable]: Cancel closes the channel at once, so a stalled upload stops instead of waiting for the server. */
    private suspend fun <T> withChannel(abortable: Boolean = false, block: (ChannelSftp) -> T): T = withContext(Dispatchers.IO) {
        val ch = openChannel()
        try {
            if (abortable) abortOnCancel({ ch.disconnect() }) { block(ch) } else block(ch)
        } catch (e: SftpException) {
            throw IOException(sftpMessage(e), e)
        } finally {
            ch.disconnect()
        }
    }

    /** Uploads go to a hidden `.part` file that replaces the real name only once complete (see [PartialWrite]). */
    private val partialOps = PartialWrite.Ops(
        rename = { from, to -> rename(from, to) },
        isDirOrNull = { stat(it)?.isDir },
        remove = { p -> withChannel { it.rm(p) } },
        owner = "remote:${conn.id}",
    )
    override val swapOps: PartialWrite.Ops get() = partialOps

    private fun sftpMessage(e: SftpException): String = when (e.id) {
        ChannelSftp.SSH_FX_NO_SUCH_FILE -> "Not found on server"
        ChannelSftp.SSH_FX_PERMISSION_DENIED -> "Permission denied on server"
        ChannelSftp.SSH_FX_FAILURE -> "Server refused (${e.message})"
        else -> "SFTP: ${e.message}"
    }

    override suspend fun quota(rootPath: String): StorageQuota? = withChannel { space(it, rootPath) }

    /** The space behind each of [paths] that exists and can be read, over one channel. */
    suspend fun volumes(paths: List<String>): List<StorageQuota> = withChannel { ch ->
        paths.mapNotNull { path ->
            try {
                space(ch, RemotePaths.normalize(path))
            } catch (_: SftpException) {
                null
            }
        }
    }

    private fun space(ch: ChannelSftp, path: String): StorageQuota? {
        val stat = ch.statVFS(path)
        val unit = stat.fragmentSize.takeIf { it > 0 } ?: return null
        if (stat.blocks !in 1..(Long.MAX_VALUE / unit) || stat.availBlocks !in 0..stat.blocks) return null
        return StorageQuota((stat.blocks - stat.availBlocks) * unit, stat.blocks * unit)
    }

    override suspend fun list(dir: String): List<RemoteItem> = withChannel { ch ->
        val base = RemotePaths.normalize(dir)
        @Suppress("UNCHECKED_CAST")
        val rows = ch.ls(base) as java.util.Vector<ChannelSftp.LsEntry>
        rows.filter { it.filename != "." && it.filename != ".." }.map { e ->
            val path = FilePaths.join(base, e.filename)
            var attrs = e.attrs
            if (attrs.isLink) attrs = runCatching { ch.stat(path) }.getOrDefault(attrs)
            RemoteItem(e.filename, path, attrs.isDir, if (attrs.isDir) 0L else attrs.size, attrs.mTime * 1000L)
        }
    }

    override suspend fun stat(path: String): RemoteItem? {
        val norm = RemotePaths.normalize(path)
        // "Not found" is answered inside the channel block: exceptions crossing coroutine
        // boundaries can be re-wrapped, so their cause can't be relied on out here.
        return withChannel { ch ->
            val a = try {
                ch.stat(norm)
            } catch (e: SftpException) {
                if (e.id == ChannelSftp.SSH_FX_NO_SUCH_FILE) return@withChannel null else throw e
            }
            RemoteItem(FilePaths.name(norm), norm, a.isDir, if (a.isDir) 0L else a.size, a.mTime * 1000L)
        }
    }

    override suspend fun mkdir(path: String) = withChannel { ch -> ch.mkdir(RemotePaths.normalize(path)) }

    override suspend fun delete(path: String, isDir: Boolean) {
        val norm = RemotePaths.normalize(path)
        if (!isDir) withChannel { it.rm(norm) }
        else deleteTree(norm, { p -> withChannel { it.rm(p) } }, { p -> withChannel { it.rmdir(p) } })
    }

    override suspend fun rename(from: String, to: String) =
        withChannel { it.rename(RemotePaths.normalize(from), RemotePaths.normalize(to)) }

    override suspend fun openRead(path: String): InputStream = withContext(Dispatchers.IO) {
        val ch = openChannel()
        try {
            ReleasingInputStream(ch.get(RemotePaths.normalize(path))) { ch.disconnect() }
        } catch (e: SftpException) {
            ch.disconnect()
            throw IOException(sftpMessage(e), e)
        }
    }

    override suspend fun write(path: String, size: Long, input: InputStream, onBytes: ((Long) -> Unit)?) =
        PartialWrite.viaPartial(RemotePaths.normalize(path), partialOps) { partial ->
            withChannel(abortable = true) { ch ->
                var sent = 0L
                ch.put(partial, ChannelSftp.OVERWRITE).use { out ->
                    LocalStorage.copyStreamWithProgress(input, out) { delta ->
                        sent += delta
                        onBytes?.invoke(sent)
                    }
                }
            }
        }

    override suspend fun test(rootPath: String): String {
        val n = list(RemotePaths.normalize(rootPath)).size
        return "Connected · $n item(s) in ${RemotePaths.normalize(rootPath)} · key ${pinned.take(24)}…"
    }

    override fun close() {
        runCatching { session?.disconnect() }
        session = null
    }
}

// ----------------------------------------------------------------------------------------- FTP / FTPS

/**
 * FTP and explicit FTPS (Apache Commons Net). One control connection under a lock serves listings and
 * small commands; each download/upload gets its own connection so transfers can overlap with browsing.
 */
class FtpFs(
    private val conn: RemoteConnection,
    private val secrets: () -> RemoteSecrets,
) : RemoteFs {
    private val secure = conn.protocol == RemoteProtocol.FTPS
    private val lock = Mutex()
    private var control: FTPClient? = null
    @Volatile private var mlsd: Boolean? = null

    private fun open(): FTPClient {
        val c: FTPClient = if (secure) {
            FTPSClient("TLS", false).apply {
                if (conn.allowSelfSigned) trustManager = TrustManagerUtils.getAcceptAllTrustManager()
                else {
                    trustManager = TrustManagerUtils.getDefaultTrustManager(null)
                    isEndpointCheckingEnabled = true
                }
            }
        } else {
            FTPClient()
        }
        c.connectTimeout = 15_000
        c.defaultTimeout = 30_000
        c.setDataTimeout(java.time.Duration.ofSeconds(60))
        c.controlEncoding = "UTF-8"
        c.setControlKeepAliveTimeout(Duration.ofSeconds(20))
        try {
            c.connect(conn.host.trim(), conn.port)
            if (!FTPReply.isPositiveCompletion(c.replyCode)) throw IOException("Server said no: ${c.replyString.trim()}")
            if (c is FTPSClient) {
                c.execPBSZ(0)
                c.execPROT("P")
            }
            val s = secrets()
            val user = conn.username.ifBlank { "anonymous" }
            val pass = if (conn.username.isBlank() && s.password.isEmpty()) "sorted@" else s.password
            if (!c.login(user, pass)) throw IOException("Server refused the username or password")
            runCatching { c.sendCommand("OPTS UTF8 ON") }
            if (conn.passive) c.enterLocalPassiveMode() else c.enterLocalActiveMode()
            c.setFileType(FTP.BINARY_FILE_TYPE)
            c.soTimeout = 60_000
            return c
        } catch (e: Exception) {
            runCatching { if (c.isConnected) c.disconnect() }
            throw when (e) {
                is java.net.UnknownHostException -> IOException("Can't find server ${conn.host}", e)
                is java.net.ConnectException -> IOException("Connection refused on port ${conn.port}", e)
                is java.net.SocketTimeoutException -> IOException("Server didn't answer (check the address and network)", e)
                is javax.net.ssl.SSLException -> IOException(
                    "TLS failed: ${e.message}" + if (!conn.allowSelfSigned) " (turn on \"Allow self-signed certificate\" for a home server)" else "",
                    e,
                )
                is IOException -> e
                else -> IOException(e.message, e)
            }
        }
    }

    private fun quietClose(c: FTPClient) {
        runCatching { if (c.isConnected) { c.logout(); c.disconnect() } }
    }

    private suspend fun <T> withControl(block: (FTPClient) -> T): T = withContext(Dispatchers.IO) {
        lock.withLock {
            var last: IOException? = null
            for (attempt in 0..1) {
                val c = control?.takeIf { it.isConnected && runCatching { it.sendNoOp() }.getOrDefault(false) }
                    ?: run {
                        control?.let { quietClose(it) }
                        open().also { control = it }
                    }
                try {
                    return@withContext block(c)
                } catch (e: FtpRefused) {
                    throw e
                } catch (e: IOException) {
                    last = e
                    quietClose(c)
                    control = null
                }
            }
            throw last ?: IOException("FTP connection lost")
        }
    }

    private class FtpRefused(msg: String) : IOException(msg)

    private fun refuse(c: FTPClient, what: String): Nothing =
        throw FtpRefused("$what: ${c.replyString?.trim().orEmpty().ifEmpty { "server refused" }}")

    private fun toItem(dir: String, f: FTPFile, c: FTPClient): RemoteItem {
        val path = FilePaths.join(dir, f.name)
        val isDir = f.isDirectory || (f.isSymbolicLink && runCatching {
            val here = c.printWorkingDirectory()
            c.changeWorkingDirectory(path).also { if (it) c.changeWorkingDirectory(here) }
        }.getOrDefault(false))
        return RemoteItem(f.name, path, isDir, if (isDir) 0L else f.size.coerceAtLeast(0L), f.timestamp?.timeInMillis ?: 0L)
    }

    private fun usesMlsd(c: FTPClient): Boolean =
        mlsd ?: runCatching { c.hasFeature("MLSD") }.getOrDefault(false).also { mlsd = it }

    override suspend fun list(dir: String): List<RemoteItem> = withControl { c ->
        val base = RemotePaths.normalize(dir)
        val files = if (usesMlsd(c)) c.mlistDir(base) else c.listFiles(base)
        if (files == null) refuse(c, "List $base")
        files.filterNotNull().filter { it.name != "." && it.name != ".." && it.name.isNotEmpty() }.map { toItem(base, it, c) }
    }

    override suspend fun stat(path: String): RemoteItem? {
        val norm = RemotePaths.normalize(path)
        if (norm == "/") return RemoteItem("/", "/", true)
        val parent = parentOf(norm)
        val name = FilePaths.name(norm)
        withControl { c -> if (c.hasFeature("MLST")) c.mlistFile(norm)?.let { it.name = name; toItem(parent, it, c) } else null }?.let { return it }
        return list(parent).firstOrNull { it.name == name }
    }

    override suspend fun mkdir(path: String) = withControl { c ->
        if (!c.makeDirectory(RemotePaths.normalize(path))) refuse(c, "Create folder ${FilePaths.name(path)}")
    }

    override suspend fun delete(path: String, isDir: Boolean) {
        val norm = RemotePaths.normalize(path)
        val delFile: suspend (String) -> Unit = { p -> withControl { c -> if (!c.deleteFile(p)) refuse(c, "Delete ${FilePaths.name(p)}") } }
        val delDir: suspend (String) -> Unit = { p -> withControl { c -> if (!c.removeDirectory(p)) refuse(c, "Delete folder ${FilePaths.name(p)}") } }
        if (isDir) deleteTree(norm, delFile, delDir) else delFile(norm)
    }

    override suspend fun rename(from: String, to: String) = withControl { c ->
        if (!c.rename(RemotePaths.normalize(from), RemotePaths.normalize(to))) refuse(c, "Rename ${FilePaths.name(from)}")
    }

    override suspend fun openRead(path: String): InputStream = withContext(Dispatchers.IO) {
        val c = open()
        val stream = c.retrieveFileStream(RemotePaths.normalize(path))
        if (stream == null) {
            val why = c.replyString?.trim().orEmpty()
            quietClose(c)
            throw IOException("Download ${FilePaths.name(path)}: ${why.ifEmpty { "server refused" }}")
        }
        ReleasingInputStream(stream) {
            runCatching { c.completePendingCommand() }
            quietClose(c)
        }
    }

    /** Uploads go to a hidden `.part` file that replaces the real name only once complete (see [PartialWrite]). */
    private val partialOps = PartialWrite.Ops(
        rename = { from, to -> rename(from, to) },
        isDirOrNull = { stat(it)?.isDir },
        remove = { p -> withControl { c -> if (!c.deleteFile(p)) refuse(c, "Delete ${FilePaths.name(p)}") } },
        owner = "remote:${conn.id}",
    )
    override val swapOps: PartialWrite.Ops get() = partialOps

    override suspend fun write(path: String, size: Long, input: InputStream, onBytes: ((Long) -> Unit)?) =
        PartialWrite.viaPartial(RemotePaths.normalize(path), partialOps) { partial -> store(partial, input, onBytes) }

    private suspend fun store(path: String, input: InputStream, onBytes: ((Long) -> Unit)?) = withContext(Dispatchers.IO) {
        val c = open()
        val data = java.util.concurrent.atomic.AtomicReference<java.io.OutputStream?>(null)
        try {
            // Cancel drops both connections, so a stalled upload or a slow final reply stops at once.
            abortOnCancel({
                runCatching { c.disconnect() }
                runCatching { data.get()?.close() }
            }) {
                val out = c.storeFileStream(path) ?: refuse(c, "Upload ${FilePaths.name(path)}")
                data.set(out)
                var sent = 0L
                out.use {
                    LocalStorage.copyStreamWithProgress(input, it) { delta ->
                        sent += delta
                        onBytes?.invoke(sent)
                    }
                }
                if (!c.completePendingCommand()) refuse(c, "Upload ${FilePaths.name(path)}")
            }
        } finally {
            quietClose(c)
        }
    }

    override suspend fun test(rootPath: String): String {
        val n = list(RemotePaths.normalize(rootPath)).size
        return "Connected · $n item(s) in ${RemotePaths.normalize(rootPath)}" + if (secure) " · TLS" else " · not encrypted"
    }

    override fun close() {
        control?.let { c -> Thread { quietClose(c) }.start() }
        control = null
    }
}

// --------------------------------------------------------------------------------------------- WebDAV

/** Any WebDAV server by URL (Basic + Digest auth), sharing the NAS client's PROPFIND parser. */
class DavFs(
    private val conn: RemoteConnection,
    private val secrets: () -> RemoteSecrets,
) : RemoteFs {
    private val base: HttpUrl = conn.host.trim().trimEnd('/').toHttpUrlOrNull()
        ?: throw IOException("Not a valid WebDAV URL: ${conn.host}")
    private val basePath: String = RemotePaths.normalize(android.net.Uri.decode(base.encodedPath))
    private val auth = DavAuthInterceptor { conn.username to secrets().password }
    @Volatile private var authSettled = false

    private val http: OkHttpClient by lazy {
        val b = OkHttpClient.Builder()
            .addInterceptor(auth)
            .connectionPool(ConnectionPool(6, 45, TimeUnit.SECONDS))
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
        if (conn.allowSelfSigned && base.isHttps) {
            val trustAll = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustAll), SecureRandom()) }
            val host = base.host
            b.sslSocketFactory(ssl.socketFactory, trustAll)
            // Only skip the name check for this connection's own host.
            b.hostnameVerifier { h, _ -> h.equals(host, ignoreCase = true) }
        }
        b.build()
    }

    private fun url(path: String, dir: Boolean = false): HttpUrl {
        val b = base.newBuilder()
        for (seg in FilePaths.segments(path)) b.addPathSegment(seg)
        if (dir && FilePaths.segments(path).isNotEmpty()) b.addPathSegment("")
        return b.build()
    }

    private fun check(res: Response, what: String) {
        if (res.isSuccessful || res.code == 207) return
        if (res.code == 401) throw IOException("Server refused the username or password")
        throw NasDavException(res.code, what)
    }

    private fun toItems(input: InputStream): List<RemoteItem> =
        NasClient.parsePropfind(input).mapNotNull { e ->
            val rel = RemotePaths.stripDavBase(basePath, e.path) ?: return@mapNotNull null
            RemoteItem(FilePaths.name(rel), rel, e.isDir, e.size, e.modifiedMs)
        }

    override suspend fun quota(rootPath: String): StorageQuota? = withContext(Dispatchers.IO) {
        NasClient.readQuota(http, url(rootPath, dir = true))
    }

    override suspend fun list(dir: String): List<RemoteItem> = withContext(Dispatchers.IO) {
        val norm = RemotePaths.normalize(dir)
        http.newCall(NasClient.propfindRequest(url(norm, dir = true), "1")).executeCancellable().use { res ->
            check(res, "List $norm")
            authSettled = true
            toItems(res.body!!.byteStream()).filter { it.path != norm && parentOf(it.path) == norm }
        }
    }

    override suspend fun stat(path: String): RemoteItem? = withContext(Dispatchers.IO) {
        val norm = RemotePaths.normalize(path)
        http.newCall(NasClient.propfindRequest(url(norm), "0")).executeCancellable().use { res ->
            if (res.code == 404) return@use null
            check(res, "Check ${FilePaths.name(norm)}")
            toItems(res.body!!.byteStream()).firstOrNull { it.path == norm }
        }
    }

    private suspend fun simple(method: String, path: String, what: String, dir: Boolean = false) = withContext(Dispatchers.IO) {
        http.newCall(Request.Builder().url(url(path, dir)).method(method, null).build()).executeCancellable().use { check(it, what) }
    }

    override suspend fun mkdir(path: String) = simple("MKCOL", path, "Create folder ${FilePaths.name(path)}", dir = true)

    override suspend fun delete(path: String, isDir: Boolean) = simple("DELETE", path, "Delete ${FilePaths.name(path)}")

    override suspend fun rename(from: String, to: String) = move(from, to, overwrite = false)

    private suspend fun move(from: String, to: String, overwrite: Boolean) = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(url(from)).method("MOVE", null)
            .header("Destination", url(to).toString())
            .header("Overwrite", if (overwrite) "T" else "F")
            .build()
        http.newCall(req).executeCancellable().use { check(it, "Rename ${FilePaths.name(from)}") }
    }

    override suspend fun openRead(path: String): InputStream = withContext(Dispatchers.IO) {
        val res = http.newCall(Request.Builder().url(url(path)).get().header("Accept-Encoding", "identity").build()).executeCancellable()
        if (!res.isSuccessful) {
            res.use { check(it, "Download ${FilePaths.name(path)}") }
        }
        ReleasingInputStream(res.body!!.byteStream()) { res.close() }
    }

    /**
     * Uploads to a hidden `.part` file and MOVEs it over the real name once complete, like the NAS, so a cancel or a
     * dropped connection never leaves a half file under the real name; the `.part` is deleted on failure.
     */
    override suspend fun write(path: String, size: Long, input: InputStream, onBytes: ((Long) -> Unit)?) {
        writeWithRetry(path, size, input, onBytes, null)
    }

    internal suspend fun writeWithRetry(path: String, size: Long, input: InputStream, onBytes: ((Long) -> Unit)?, reopen: (suspend () -> InputStream)?) {
        val norm = RemotePaths.normalize(path)
        // Settle Basic vs Digest with a repeatable request first: the upload body can only be sent once.
        if (!authSettled) runCatching { list(parentOf(norm)) }
        DavUpload.viaPartial(
            norm,
            put = { partial ->
                val mime = FileKind.mimeFromName(FilePaths.name(norm))
                try { put(partial, mime, size, input, onBytes) }
                catch (e: ExpiredDigest) {
                    if (reopen == null) throw e
                    reopen().use { put(partial, mime, size, it, onBytes) }
                }
            },
            move = { from, to, overwrite -> move(from, to, overwrite) },
            isFolder = { stat(it)?.isDir == true },
            remove = { delete(it, isDir = false) },
        )
    }

    private class ExpiredDigest : IOException("WebDAV authorization expired")
    private suspend fun put(path: String, mime: String, size: Long, input: InputStream, onBytes: ((Long) -> Unit)?) = withContext(Dispatchers.IO) {
        val body = object : RequestBody() {
            override fun contentType(): MediaType = mime.toMediaType()
            override fun contentLength(): Long = if (size >= 0L) size else -1L
            override fun isOneShot(): Boolean = true
            override fun writeTo(sink: BufferedSink) {
                var sent = 0L
                val buf = okio.Buffer()
                val src = input.source()
                while (true) {
                    val n = src.read(buf, 128 * 1024)
                    if (n == -1L) break
                    sink.write(buf, n)
                    sent += n
                    onBytes?.invoke(sent)
                }
            }
        }
        http.newCall(Request.Builder().url(url(path)).put(body).build()).executeCancellable().use {
            if (it.code == 401) throw ExpiredDigest()
            check(it, "Upload ${FilePaths.name(path)}")
        }
    }

    override suspend fun test(rootPath: String): String {
        val n = list(RemotePaths.normalize(rootPath)).size
        return "Connected · $n item(s) in ${RemotePaths.normalize(rootPath)}" + if (base.isHttps) " · https" else " · not encrypted"
    }

    override fun close() {
        runCatching { http.connectionPool.evictAll() }
    }
}

/**
 * SFTP server-key check that JSch runs during the handshake, before authentication. An empty pin accepts the key
 * (trust on first use; the caller pins [seen] after a successful connect); a different key is refused.
 */
internal class PinnedHostKeyRepository(private val jsch: JSch, private val pinned: () -> String) : HostKeyRepository {
    @Volatile var seen: String = ""
        private set
    @Volatile var changed = false
        private set

    override fun check(host: String?, key: ByteArray?): Int {
        val fp = runCatching { HostKey(host ?: "", key).getFingerPrint(jsch) }.getOrNull() ?: return HostKeyRepository.CHANGED
        seen = fp
        val known = pinned()
        return when {
            known.isBlank() || known.equals(fp, ignoreCase = true) -> HostKeyRepository.OK
            else -> { changed = true; HostKeyRepository.CHANGED }
        }
    }

    override fun add(hostkey: HostKey?, ui: UserInfo?) {}
    override fun remove(host: String?, type: String?) {}
    override fun remove(host: String?, type: String?, key: ByteArray?) {}
    override fun getKnownHostsRepositoryID(): String = "sorted-pinned"
    override fun getHostKey(): Array<HostKey> = emptyArray()
    override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
}
