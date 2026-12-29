package com.shigarui.sorted.storage

import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Used and total space for the side menu. Finished answers are kept so opening the menu repeatedly doesn't ask a
 * server again, and a check outlives the menu being closed. Call from the main thread.
 */
class SpaceCounts(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private data class Count(val quota: StorageQuota?, val reason: String?, val at: Long)

    private val counts = mutableStateMapOf<String, Count>()
    private val checking = mutableSetOf<String>()

    /** The line for [key]. An older answer stays up while a newer one is on its way. */
    fun text(key: String): String {
        val count = counts[key] ?: return "Checking space…"
        return count.quota?.usedText ?: count.reason ?: "Space unavailable"
    }

    /** Reads [key] again unless its answer is younger than [keepMs] or a check is already running. */
    fun refresh(key: String, keepMs: Long = 0, read: suspend () -> StorageQuota?) {
        val last = counts[key]
        val keep = if (last?.quota == null) minOf(keepMs, RETRY_MS) else keepMs
        if (last != null && clock() - last.at < keep) return
        if (!checking.add(key)) return
        scope.launch {
            try {
                var reason: String? = null
                val quota = try {
                    withContext(io) { read() }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    reason = (e as? NoSpaceException)?.message // others may name servers or paths
                    null
                }
                counts[key] = Count(quota, reason, clock())
            } finally {
                checking.remove(key)
            }
        }
    }

    companion object {
        const val NETWORK_KEEP_MS = 10 * 60_000L
        const val RETRY_MS = 60_000L

        val shared by lazy { SpaceCounts() }

        fun key(conn: RemoteConnection) = "conn:${conn.id}:${conn.revision}"

        /** Why [conn] shouldn't be asked for its space from the menu, or null when it can be. */
        fun blocked(conn: RemoteConnection): String? = when {
            conn.protocol == RemoteProtocol.FTP || conn.protocol == RemoteProtocol.FTPS -> "Space not reported over FTP"
            // The first SFTP connection pins the server's key, so that has to be the user's own tap.
            conn.protocol == RemoteProtocol.SFTP && conn.hostKeyFingerprint.isBlank() -> "Open once to show space"
            else -> null
        }
    }
}
