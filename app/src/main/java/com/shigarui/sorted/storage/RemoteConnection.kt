package com.shigarui.sorted.storage

import java.util.Locale

enum class RemoteProtocol(val label: String, val defaultPort: Int, val hint: String) {
    SFTP("SFTP", 22, "SSH file transfer (Synology, Linux, Raspberry Pi, any SSH server)"),
    FTP("FTP", 21, "Plain FTP (unencrypted: home network only)"),
    FTPS("FTPS", 21, "FTP over TLS (explicit)"),
    WEBDAV("WebDAV", 443, "Nextcloud, ownCloud, pCloud, Koofr, Box, Yandex, any WebDAV URL"),
    GDRIVE("Google Drive", 443, "Your Google Drive (My Drive). Signs in with the Google account on this phone"),
    DROPBOX("Dropbox", 443, "Your Dropbox. Needs the App key from your Dropbox app (one-time setup)"),
    ONEDRIVE("OneDrive", 443, "OneDrive personal or work. Needs the Application (client) ID from your Azure app (one-time setup)");

    /** Signs in through the provider's OAuth instead of a server address and password. */
    val isCloud: Boolean get() = this == GDRIVE || this == DROPBOX || this == ONEDRIVE

    /** Where this service keeps items Sorted deletes, or null when Sorted can't promise they're recoverable. */
    val trashName: String?
        get() = when (this) {
            GDRIVE -> "Google Drive's trash"
            ONEDRIVE -> "OneDrive's recycle bin"
            else -> null
        }

    companion object {
        fun parse(raw: String): RemoteProtocol =
            entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: SFTP
    }
}

/**
 * One saved server. Secrets (password, private key, key passphrase) are NOT held here:
 * [ConnectionManager] keeps them Keystore-encrypted and hands them to the client at connect time.
 */
data class RemoteConnection(
    val id: String,
    val name: String,
    val protocol: RemoteProtocol,
    /**
     * Host name or IP; for WebDAV the full base URL (https://cloud.example.com/remote.php/dav/files/me);
     * for Dropbox the App key and for OneDrive the Application (client) ID; unused for Google Drive.
     */
    val host: String,
    val port: Int = protocol.defaultPort,
    val username: String = "",
    /** Folder on the server that this connection opens at (its "/"). */
    val rootPath: String = "/",
    /** FTP/FTPS: passive mode (works through phone NAT); off = active. */
    val passive: Boolean = true,
    /** FTPS / WebDAV over https: accept a self-signed certificate (home NAS). */
    val allowSelfSigned: Boolean = false,
    /** SFTP: server host-key fingerprint pinned on first connect (trust on first use). */
    val hostKeyFingerprint: String = "",
    val hasPassword: Boolean = false,
    val hasPrivateKey: Boolean = false,
    /** Device-local. Re-saving a connection requires confirming its backup destination again. */
    val revision: String = "",
) {
    val subtitle: String
        get() = when {
            protocol.isCloud -> protocol.label + (if (username.isNotBlank()) " · $username" else "") +
                (if (RemotePaths.normalize(rootPath) != "/") " · ${RemotePaths.normalize(rootPath)}" else "")
            protocol == RemoteProtocol.WEBDAV -> host
            else -> buildString {
                append(protocol.label.lowercase(Locale.US)).append("://")
                if (username.isNotBlank()) append(username).append('@')
                append(host)
                if (port != protocol.defaultPort) append(':').append(port)
                if (RemotePaths.normalize(rootPath) != "/") append(RemotePaths.normalize(rootPath))
            }
        }
}

data class RemoteSecrets(val password: String = "", val privateKey: String = "", val passphrase: String = "")

/** A file or folder as a server reports it (server-absolute [path]). */
data class RemoteItem(
    val name: String,
    val path: String,
    val isDir: Boolean,
    val size: Long = 0L,
    val modifiedMs: Long = 0L,
)

/**
 * Pure path helpers for the virtual `REMOTE` storage:
 *   `/`                      -> list of saved connections
 *   `/<id>`                  -> that connection's root folder
 *   `/<id>/Photos/a.jpg`     -> `<rootPath>/Photos/a.jpg` on that server
 */
object RemotePaths {
    fun normalize(path: String): String {
        val segs = path.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." }
        require(".." !in segs) { "Invalid remote path" }
        return "/" + segs.joinToString("/")
    }

    /** Splits a virtual path into (connectionId, path inside the connection). Root -> ("", "/"). */
    fun split(virtualPath: String): Pair<String, String> {
        val segs = FilePaths.segments(virtualPath.replace('\\', '/'))
        if (segs.isEmpty()) return "" to "/"
        return segs[0] to "/" + segs.drop(1).joinToString("/")
    }

    fun virtual(connectionId: String, inner: String): String {
        val n = normalize(inner)
        return if (n == "/") "/$connectionId" else "/$connectionId$n"
    }

    /** Maps a path inside a connection to the server path under its [rootPath]. */
    fun toServer(rootPath: String, inner: String): String {
        val root = normalize(rootPath)
        val rel = normalize(inner)
        return when {
            rel == "/" -> root
            root == "/" -> rel
            else -> root + rel
        }
    }

    /** Readable, stable id from a connection name ("Home SFTP" -> "home-sftp"), unique among [taken]. */
    fun makeId(name: String, taken: Set<String>): String {
        val base = name.lowercase(Locale.US)
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
            .take(24)
            .ifEmpty { "server" }
        if (base !in taken) return base
        var n = 2
        while ("$base-$n" in taken) n++
        return "$base-$n"
    }

    /**
     * WebDAV hrefs are server-absolute (`/remote.php/dav/files/me/Photos`); strip the connection's
     * base URL path so the rest of the app sees `/Photos`. Returns null for hrefs outside the base.
     */
    fun stripDavBase(basePath: String, fullPath: String): String? {
        val base = normalize(basePath)
        val full = normalize(fullPath)
        if (base == "/") return full
        if (full == base) return "/"
        if (!full.startsWith("$base/")) return null
        return full.substring(base.length)
    }

    /** Validates a connection form; returns a plain-words problem or null when it can be saved. */
    fun validate(protocol: RemoteProtocol, name: String, host: String, port: Int): String? = when {
        name.isBlank() -> "Give the connection a name"
        protocol == RemoteProtocol.GDRIVE -> null
        protocol == RemoteProtocol.DROPBOX && host.isBlank() -> "Enter your Dropbox App key"
        protocol == RemoteProtocol.ONEDRIVE && host.isBlank() -> "Enter your Application (client) ID"
        protocol.isCloud -> null
        host.isBlank() -> if (protocol == RemoteProtocol.WEBDAV) "Enter the WebDAV URL" else "Enter the server address"
        protocol == RemoteProtocol.WEBDAV &&
            !(host.trim().startsWith("http://", true) || host.trim().startsWith("https://", true)) ->
            "WebDAV URL must start with http:// or https://"
        protocol != RemoteProtocol.WEBDAV && (host.contains("://") || host.contains('/')) ->
            "Enter just the server name or IP (no ${protocol.label.lowercase(Locale.US)}:// or folders)"
        protocol != RemoteProtocol.WEBDAV && port !in 1..65535 -> "Port must be 1–65535"
        else -> null
    }
}
