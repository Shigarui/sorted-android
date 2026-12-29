package com.shigarui.sorted.storage

import kotlinx.coroutines.CancellationException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import kotlin.math.abs

/** No figure to show, with a short reason fit for the side menu. */
class NoSpaceException(message: String) : IOException(message)

/**
 * The NAS's used and total space. WebDAV servers may leave their quota out, so a saved SFTP connection to the same
 * NAS is asked instead. Only connections the user already opened are used: nothing is guessed or trusted here.
 */
object NasSpace {
    const val ADD_SFTP = "Not reported. Add SFTP to show it"
    const val SFTP_FAILED = "Couldn’t read space over SFTP"

    /** Saved SFTP connections to the host of one of the NAS's [urls]. */
    fun sftpFor(urls: List<String>, connections: List<RemoteConnection>): List<RemoteConnection> {
        val hosts = urls.mapNotNull { it.trim().toHttpUrlOrNull()?.host }
        return connections.filter { c ->
            c.protocol == RemoteProtocol.SFTP && hosts.any { it.equals(c.host.trim().trim('[', ']'), ignoreCase = true) }
        }
    }

    /** [volumes] reads the space behind each server path it can, over one connection. */
    suspend fun read(
        sftp: List<RemoteConnection>,
        webDav: suspend () -> StorageQuota?,
        shares: suspend () -> List<String>,
        volumes: suspend (RemoteConnection, List<String>) -> List<StorageQuota>,
    ): StorageQuota {
        webDav()?.takeIf { it.total != 0L }?.let { return it }
        // Listing also proves the NAS answers and accepts the login; if it doesn't, SFTP isn't the advice to give.
        val folders = shares()
        if (sftp.isEmpty()) throw NoSpaceException(ADD_SFTP)
        val trusted = sftp.filter { it.hostKeyFingerprint.isNotBlank() }
        if (trusted.isEmpty()) throw NoSpaceException("Open ${sftp.first().name} once to show space")
        // The top of a NAS login can be a small system disk, so ask about the shared folders, never about "/".
        for (conn in trusted) {
            try {
                val start = RemotePaths.normalize(conn.rootPath)
                val found = volumes(conn, folders).ifEmpty { if (start == "/") emptyList() else volumes(conn, listOf(start)) }
                total(found)?.let { return it }
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                // Perhaps the LAN address while away from home; another connection may still answer.
            }
        }
        throw NoSpaceException(SFTP_FAILED)
    }

    /**
     * Adds up volumes, counting one once however many shares sit on it. File system ids can't tell: Btrfs gives each
     * share its own. Shares on one volume report the same size and, moments apart, nearly the same use.
     */
    fun total(found: List<StorageQuota>): StorageQuota? {
        val volumes = mutableListOf<StorageQuota>()
        for (q in found) if (volumes.none { it.total == q.total && abs(it.used - q.used) <= SAME_VOLUME_BYTES }) volumes += q
        if (volumes.isEmpty()) return null
        return StorageQuota(volumes.sumOf { it.used }, volumes.sumOf { it.total ?: 0L })
    }

    private const val SAME_VOLUME_BYTES = 256L * 1024 * 1024
}
