package com.shigarui.sorted.storage

import android.content.Context
import com.shigarui.sorted.AppLog
import com.shigarui.sorted.Prefs
import com.shigarui.sorted.data.StorageType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * Saved SFTP / FTP / FTPS / WebDAV connections and the virtual `REMOTE` storage built on them.
 * Stored as JSON in SharedPreferences; password, private key and passphrase are Keystore AES-GCM
 * encrypted inside that JSON and are never logged, exported or shown back in full.
 */
class ConnectionManager(private val prefs: Prefs, private val appContext: Context) {
    private val _connections = MutableStateFlow(load())
    val connections: StateFlow<List<RemoteConnection>> = _connections

    private val clients = ConcurrentHashMap<String, RemoteFs>()
    private val sources = ConcurrentHashMap<String, TokenSource>()
    @Synchronized private fun sharedSource(conn: RemoteConnection): TokenSource =
        sources.getOrPut(conn.id) { tokenSource(conn, { secretsFor(conn.id) }) { rememberRefreshToken(conn.id, it) } }

    // ------------------------------------------------------------------ saved connections

    fun get(id: String): RemoteConnection? = _connections.value.firstOrNull { it.id == id }

    fun firstConnectionOf(protocol: RemoteProtocol): RemoteConnection? =
        _connections.value.firstOrNull { it.protocol == protocol }

    /** Returns `(connection, freshAccessToken)` for a signed-in Google Drive, Dropbox, or OneDrive connection. */
    suspend fun freshAccessToken(protocol: RemoteProtocol): Pair<RemoteConnection, String>? {
        val conn = firstConnectionOf(protocol) ?: return null
        val src = sharedSource(conn)
        return conn to src.get()
    }

    fun newId(name: String): String = RemotePaths.makeId(name, _connections.value.map { it.id }.toSet())

    /**
     * Saves [conn]. A null secret keeps the stored one; an empty string clears it.
     * Changing address, port, user or protocol forgets the pinned SFTP key.
     */
    @Synchronized
    fun save(conn: RemoteConnection, password: String?, privateKey: String?, passphrase: String?) {
        val all = readRaw()
        val old = all.firstOrNull { it.optString("id") == conn.id }
        val sameServer = old != null && old.optString("host") == conn.host && old.optInt("port") == conn.port &&
            old.optString("username") == conn.username && old.optString("protocol") == conn.protocol.name
        val o = JSONObject()
            .put("id", conn.id)
            .put("revision", java.util.UUID.randomUUID().toString())
            .put("name", conn.name.trim())
            .put("protocol", conn.protocol.name)
            .put("host", conn.host.trim().let { if (conn.protocol == RemoteProtocol.WEBDAV) it.trimEnd('/') else it })
            .put("port", conn.port)
            .put("username", conn.username.trim())
            .put("rootPath", RemotePaths.normalize(conn.rootPath))
            .put("passive", conn.passive)
            .put("allowSelfSigned", conn.allowSelfSigned)
            .put("hostKey", if (old == null) conn.hostKeyFingerprint else if (sameServer) old.optString("hostKey").ifBlank { conn.hostKeyFingerprint } else "")
        fun secret(key: String, new: String?) {
            val v = when (new) {
                null -> old?.optString(key).orEmpty()
                "" -> ""
                else -> prefs.encryptSecret(new)
            }
            o.put(key, v)
        }
        secret("pass", password)
        secret("key", privateKey)
        secret("phrase", passphrase)
        val idx = all.indexOfFirst { it.optString("id") == conn.id }
        if (idx >= 0) all[idx] = o else all += o
        writeRaw(all)
        drop(conn.id)
        AppLog.i("Connections", "Saved ${conn.protocol.label} connection '${conn.id}'")
    }

    /**
     * Adds connections read from a settings backup (no passwords, keys or tokens: sign in / enter them again).
     * A connection whose id is already saved here is left as it is. Returns how many were added.
     */
    @Synchronized
    fun importFromBackup(list: List<RemoteConnection>): Int {
        var added = 0
        for (c in list) {
            if (get(c.id) != null || c.host.isBlank() && !c.protocol.isCloud) continue
            save(c, null, null, null)
            added++
        }
        return added
    }

    @Synchronized
    fun delete(id: String) {
        writeRaw(readRaw().filterNot { it.optString("id") == id })
        drop(id)
        AppLog.i("Connections", "Removed connection '$id'")
    }

    @Synchronized
    fun forgetHostKey(id: String) = updateField(id, "hostKey", "")

    @Synchronized
    private fun rememberHostKey(id: String, fp: String) = updateField(id, "hostKey", fp)

    /** Microsoft rotates refresh tokens; keep the newest one (encrypted). */
    @Synchronized
    private fun rememberRefreshToken(id: String, token: String) = updateField(id, "pass", prefs.encryptSecret(token))

    @Synchronized
    private fun updateField(id: String, key: String, value: String) {
        val all = readRaw()
        all.firstOrNull { it.optString("id") == id }?.put(key, value) ?: return
        writeRaw(all)
        if (key == "hostKey" && value.isEmpty()) drop(id)
    }

    private fun secretsFor(id: String): RemoteSecrets {
        val o = readRaw().firstOrNull { it.optString("id") == id } ?: return RemoteSecrets()
        return RemoteSecrets(
            password = prefs.decryptSecret(o.optString("pass")),
            privateKey = prefs.decryptSecret(o.optString("key")),
            passphrase = prefs.decryptSecret(o.optString("phrase")),
        )
    }

    private fun drop(id: String) {
        sources.remove(id)
        clients.remove(id)?.close()
        _connections.value = load()
    }

    @Synchronized
    fun closeAll() {
        clients.values.forEach { it.close() }
        clients.clear()
        sources.clear()
    }

    private fun readRaw(): MutableList<JSONObject> {
        val raw = prefs.remoteConnectionsJson
        if (raw.isBlank()) return mutableListOf()
        return try {
            val arr = JSONArray(raw)
            MutableList(arr.length()) { arr.getJSONObject(it) }
        } catch (e: Exception) {
            AppLog.e("Connections", "Saved connections unreadable", e)
            mutableListOf()
        }
    }

    private fun writeRaw(list: List<JSONObject>) {
        prefs.remoteConnectionsJson = JSONArray().apply { list.forEach { put(it) } }.toString()
    }

    private fun load(): List<RemoteConnection> = readRaw().map { o ->
        val protocol = RemoteProtocol.parse(o.optString("protocol"))
        RemoteConnection(
            id = o.optString("id"),
            revision = o.optString("revision"),
            name = o.optString("name"),
            protocol = protocol,
            host = o.optString("host"),
            port = o.optInt("port", protocol.defaultPort),
            username = o.optString("username"),
            rootPath = o.optString("rootPath", "/"),
            passive = o.optBoolean("passive", true),
            allowSelfSigned = o.optBoolean("allowSelfSigned", false),
            hostKeyFingerprint = o.optString("hostKey"),
            hasPassword = o.optString("pass").isNotEmpty(),
            hasPrivateKey = o.optString("key").isNotEmpty(),
        )
    }.sortedBy { it.name.lowercase() }

    // ------------------------------------------------------------------ clients

    private fun build(conn: RemoteConnection, secrets: () -> RemoteSecrets): RemoteFs = when (conn.protocol) {
        RemoteProtocol.SFTP -> SftpFs(conn, secrets) { fp -> rememberHostKey(conn.id, fp) }
        RemoteProtocol.FTP, RemoteProtocol.FTPS -> FtpFs(conn, secrets)
        RemoteProtocol.WEBDAV -> DavFs(conn, secrets)
        RemoteProtocol.GDRIVE, RemoteProtocol.DROPBOX, RemoteProtocol.ONEDRIVE ->
            cloudClient(conn, sharedSource(conn))
    }

    /** Access tokens for a cloud connection: refreshed from the stored refresh token (or Play Services for Google). */
    fun tokenSource(conn: RemoteConnection, secrets: () -> RemoteSecrets, onNewRefresh: (String) -> Unit): TokenSource {
        fun refresh() = secrets().password.ifEmpty { throw IOException("Not signed in to ${conn.protocol.label}: edit the connection and sign in") }
        return when (conn.protocol) {
            RemoteProtocol.DROPBOX -> TokenSource { OAuthTokens.dropboxRefresh(conn.host, refresh()) }
            RemoteProtocol.ONEDRIVE -> {
                var latest: String? = null
                TokenSource {
                    OAuthTokens.oneDriveRefresh(conn.host, latest ?: refresh()) { fresh ->
                        latest = fresh
                        onNewRefresh(fresh)
                    }
                }
            }
            RemoteProtocol.GDRIVE -> TokenSource({ GoogleDriveAuth.clearRejectedToken(appContext, it) }) {
                if (conn.username.isBlank()) throw IOException("Not signed in to Google Drive: edit the connection and sign in")
                GoogleDriveAuth.silentToken(appContext, conn.username)
            }
            else -> throw IllegalArgumentException("${conn.protocol} doesn't use tokens")
        }
    }

    private fun cloud(conn: RemoteConnection, secrets: () -> RemoteSecrets, onNewRefresh: (String) -> Unit): RemoteFs {
        return cloudClient(conn, tokenSource(conn, secrets, onNewRefresh))
    }

    private fun cloudClient(conn: RemoteConnection, tokens: TokenSource): RemoteFs {
        return when (conn.protocol) {
            RemoteProtocol.DROPBOX -> DropboxFs(tokens)
            RemoteProtocol.ONEDRIVE -> OneDriveFs(tokens)
            else -> GDriveFs(tokens)
        }
    }

    /** The swap steps of connection [id] (SFTP / FTP), for finishing an interrupted write; null if it's gone. */
    fun swapOpsFor(id: String): PartialWrite.Ops? = runCatching { fs(id) }.getOrNull()?.swapOps

    @Synchronized
    private fun fs(id: String): RemoteFs {
        clients[id]?.let { return it }
        val conn = get(id) ?: throw IOException("Connection '$id' was removed. Add it again in Settings → Connections.")
        return build(conn) { secretsFor(id) }.also { clients[id] = it }
    }

    /**
     * Tests unsaved form values. Null secrets fall back to what's stored for [conn]'s id.
     * Returns the result line and, for SFTP, the server key to pin when it's saved.
     */
    suspend fun test(conn: RemoteConnection, password: String?, privateKey: String?, passphrase: String?): Pair<String, String> =
        withContext(Dispatchers.IO) {
            val stored = secretsFor(conn.id)
            val s = RemoteSecrets(password ?: stored.password, privateKey ?: stored.privateKey, passphrase ?: stored.passphrase)
            var learned = conn.hostKeyFingerprint
            val client = when (conn.protocol) {
                RemoteProtocol.SFTP -> SftpFs(conn, { s }) { fp -> learned = fp }
                RemoteProtocol.FTP, RemoteProtocol.FTPS -> FtpFs(conn) { s }
                RemoteProtocol.WEBDAV -> DavFs(conn) { s }
                RemoteProtocol.GDRIVE, RemoteProtocol.DROPBOX, RemoteProtocol.ONEDRIVE -> cloud(conn, { s }) {}
            }
            try {
                client.test(conn.rootPath) to learned
            } finally {
                client.close()
            }
        }

    // ------------------------------------------------------------------ virtual REMOTE storage

    private fun resolve(virtualPath: String): Triple<RemoteConnection, RemoteFs, String> {
        val (id, inner) = RemotePaths.split(virtualPath)
        if (id.isEmpty()) throw IOException("Open a connection first")
        val conn = get(id) ?: throw IOException("Connection '$id' was removed. Add it again in Settings → Connections.")
        return Triple(conn, fs(id), RemotePaths.toServer(conn.rootPath, inner))
    }

    private fun toEntry(conn: RemoteConnection, item: RemoteItem): FileEntry {
        val root = RemotePaths.normalize(conn.rootPath)
        val inner = if (root == "/") item.path else RemotePaths.stripDavBase(root, item.path) ?: item.path
        return FileEntry(
            storage = StorageType.REMOTE,
            path = RemotePaths.virtual(conn.id, inner),
            name = item.name,
            isDir = item.isDir,
            size = item.size,
            modifiedMs = item.modifiedMs,
        )
    }

    suspend fun quota(virtualPath: String): StorageQuota? = withContext(Dispatchers.IO) {
        val (_, client, server) = resolve(virtualPath)
        client.quota(server)
    }

    fun nasSftp(): List<RemoteConnection> = NasSpace.sftpFor(listOf(prefs.nasLanUrl, prefs.nasRemoteUrl), _connections.value)

    /** The NAS's space from WebDAV, else from a saved SFTP connection to it. Throws [NoSpaceException] with the reason. */
    suspend fun nasQuota(nas: NasClient): StorageQuota = withContext(Dispatchers.IO) {
        NasSpace.read(
            nasSftp(),
            webDav = { nas.quota() },
            shares = { nas.list("/").filter { it.isDir }.map { it.path } },
            volumes = { conn, paths -> (fs(conn.id) as? SftpFs)?.volumes(paths).orEmpty() },
        )
    }

    suspend fun list(virtualPath: String): List<FileEntry> = withContext(Dispatchers.IO) {
        val (id, _) = RemotePaths.split(virtualPath)
        if (id.isEmpty()) {
            return@withContext _connections.value.map { c ->
                FileEntry(StorageType.REMOTE, "/${c.id}", c.name, isDir = true, mimeType = c.protocol.label)
            }
        }
        val (conn, client, server) = resolve(virtualPath)
        client.list(server).map { toEntry(conn, it) }
    }

    suspend fun stat(virtualPath: String): FileEntry? = withContext(Dispatchers.IO) {
        val (id, inner) = RemotePaths.split(virtualPath)
        if (id.isEmpty()) return@withContext FileEntry(StorageType.REMOTE, "/", "Connections", isDir = true)
        val (conn, client, server) = resolve(virtualPath)
        if (inner == "/") return@withContext FileEntry(StorageType.REMOTE, "/$id", conn.name, isDir = true)
        client.stat(server)?.let { toEntry(conn, it).copy(path = RemotePaths.virtual(id, inner)) }
    }

    suspend fun exists(virtualPath: String): Boolean = stat(virtualPath) != null

    suspend fun mkdir(virtualPath: String) = withContext(Dispatchers.IO) {
        val (_, client, server) = resolve(virtualPath)
        client.mkdir(server)
    }

    /** Creates [virtualPath] unless it already exists as a folder. */
    suspend fun mkdirIfMissing(virtualPath: String) {
        val (_, inner) = RemotePaths.split(virtualPath)
        if (inner == "/") return
        if (stat(virtualPath)?.isDir == true) return
        mkdir(virtualPath)
    }

    suspend fun delete(virtualPath: String, isDir: Boolean) = withContext(Dispatchers.IO) {
        val (_, inner) = RemotePaths.split(virtualPath)
        if (inner == "/") throw IOException("Remove a whole connection in Settings → Connections")
        val (_, client, server) = resolve(virtualPath)
        client.delete(server, isDir)
    }

    suspend fun rename(virtualPath: String, newVirtualPath: String) = withContext(Dispatchers.IO) {
        val (idA, _) = RemotePaths.split(virtualPath)
        val (idB, _) = RemotePaths.split(newVirtualPath)
        if (idA != idB) throw IOException("Can't rename across connections")
        val (_, client, from) = resolve(virtualPath)
        val (_, _, to) = resolve(newVirtualPath)
        client.rename(from, to)
    }

    suspend fun openRead(virtualPath: String): InputStream {
        val (_, client, server) = resolve(virtualPath)
        return client.openRead(server)
    }

    suspend fun write(virtualPath: String, size: Long, input: InputStream, onBytes: ((Long) -> Unit)? = null) {
        val (_, inner) = RemotePaths.split(virtualPath)
        if (inner == "/") throw IOException("Open a connection folder first")
        val (_, client, server) = resolve(virtualPath)
        if (client is DavFs) client.writeWithRetry(server, size, input, onBytes, null) else client.write(server, size, input, onBytes)
    }
    suspend fun writeStream(path: String, size: Long, open: suspend () -> InputStream, onBytes: (Long) -> Unit) {
        val (_, client, server) = resolve(path)
        if (server == "/") throw IOException("Open a connection folder first")
        open().use { input ->
            if (client is DavFs) client.writeWithRetry(server, size, input, onBytes, open)
            else client.write(server, size, input, onBytes)
        }
    }

    /** Saved hosts, user names, passwords and keys of every connection, so [com.shigarui.sorted.LogScrubber] can hide them. */
    fun privacyTerms(): List<String> = readRaw().flatMap { o ->
        val sec = secretsFor(o.optString("id"))
        listOf(o.optString("host"), o.optString("username"), sec.password, sec.privateKey, sec.passphrase)
    }.filter { it.isNotBlank() }

    /** Short, secret-free summary for Diagnostics. */
    fun diagnosticSummary(): String {
        val list = _connections.value
        if (list.isEmpty()) return "Connections: none"
        return "Connections: " + list.joinToString { c ->
            "${c.id} (${c.protocol.label}${if (c.protocol == RemoteProtocol.SFTP && c.hostKeyFingerprint.isNotEmpty()) ", key pinned" else ""})"
        }
    }
}
