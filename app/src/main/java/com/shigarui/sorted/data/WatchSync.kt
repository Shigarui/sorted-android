package com.shigarui.sorted.data

import android.content.Context
import com.shigarui.sorted.App
import com.shigarui.sorted.games.AppFeeds
import com.shigarui.sorted.games.WatchTools
import com.shigarui.sorted.storage.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal object WatchSync {
    const val FILE = "sorted-apps.json"
    private val lock = Mutex()
    data class Folder(val type: StorageType, val path: String) {
        fun supported() = when (type) {
            StorageType.NAS_WEBDAV -> true
            StorageType.REMOTE -> App.connections.get(RemotePaths.split(path).first)?.protocol in
                setOf(RemoteProtocol.GDRIVE, RemoteProtocol.WEBDAV, RemoteProtocol.SFTP, RemoteProtocol.FTPS)
            else -> false
        }
    }

    suspend fun read(folder: Folder): Map<String, AppFeeds.Channel>? {
        require(folder.supported())
        val matches = App.storage.list(folder.type, folder.path).filter { it.name.equals(FILE, true) }
        if (matches.isEmpty()) return null
        val entry = matches.single()
        check(entry.name == FILE && !entry.isDir && entry.size <= 1048576)
        return WatchTools.decode(App.storage.readerStream(entry).use(AppFeeds::readBounded))
    }

    suspend fun publish(ctx: Context, folder: Folder, previous: Map<String, AppFeeds.Channel>?,
        desired: Map<String, AppFeeds.Channel>) = lock.withLock {
        check(read(folder) == previous) { "List changed" }
        if (previous != desired) {
            val dir = File(ctx.cacheDir, "watch-" + UUID.randomUUID())
            check(dir.mkdir())
            val file = File(dir, FILE)
            try {
                file.writeText(WatchTools.encode(desired))
                val outcome = App.storage.transferFile(StorageType.LOCAL, file.path, folder.type,
                    folder.path, RuleAction.COPY, if (previous == null) ConflictPolicy.SKIP else ConflictPolicy.OVERWRITE)
                check(outcome is TransferOutcome.Completed && read(folder) == desired)
            } finally {
                file.delete()
                dir.delete()
            }
        }
    }
}
