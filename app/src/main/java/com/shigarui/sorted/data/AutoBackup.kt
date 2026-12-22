package com.shigarui.sorted.data

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.shigarui.sorted.App
import com.shigarui.sorted.AppLog
import com.shigarui.sorted.BuildConfig
import com.shigarui.sorted.Prefs
import com.shigarui.sorted.rules.SortScheduler
import com.shigarui.sorted.storage.FilePaths
import com.shigarui.sorted.ui.Slot
import com.shigarui.sorted.ui.ThemeStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Builds, writes and restores settings backups from the live app (the file format itself is [SettingsBackup]). */
object BackupManager {
    /** One backup at a time (the Back up now button, the schedule and the folder picker can overlap). */
    private val writeLock = Mutex()

    /** Largest backup file Sorted will read (they are normally a few KB). */
    const val MAX_IMPORT_BYTES = 8L * 1024 * 1024

    suspend fun snapshot(): BackupData {
        val watches = snapshotWatches(App.instance)
        return BackupData(
            appVersion = BuildConfig.VERSION_NAME,
            createdAt = System.currentTimeMillis(),
            prefs = App.prefs.backupPrefs(),
            theme = ThemeStore.snapshot().mapKeys { it.key.name },
            rules = App.repo.getRules(),
            folderConfigs = App.repo.getFolderConfigs(),
            bookmarks = App.repo.getBookmarks(),
            connections = App.connections.connections.value,
            watches = watches,
        )
    }

    private fun snapshotWatches(ctx: Context): List<WatchEntry> {
        val p = WatchChecks.prefs(ctx)
        val repos = p.getStringSet("repos", emptySet()).orEmpty()
        return repos.map { id ->
            WatchEntry(
                id = id,
                channel = p.getString("channel:$id", null) ?: "Stable",
                filter = p.getString("filter:$id", null),
                invert = p.getBoolean("invert:$id", false),
                pin = p.getString("pin:$id", null),
                skip = p.getString("skip:$id", null),
                minAgeDays = p.getInt("minAgeDays:$id", 0),
                importPkg = p.getString("importPkg:$id", null),
                archived = p.getBoolean("archived:$id", false),
            )
        }
    }

    suspend fun render(): String = SettingsBackup.render(snapshot())

    /** One line for the "Import?" dialog. */
    fun describe(d: BackupData): String = buildString {
        append("${d.rules.size} rule(s), ${d.folderConfigs.size} folder toggle(s), ${d.bookmarks.size} bookmark(s), ")
        append("${d.connections.size} connection(s), ${d.prefs.size} setting(s)")
        if (d.watches.isNotEmpty()) append(", ${d.watches.size} watched app(s)")
        if (d.theme.isNotEmpty()) append(" and your colors")
        append('.')
        if (d.createdAt > 0) append("\nMade ${FilePaths.formatDate(d.createdAt)}" + (if (d.appVersion.isNotBlank()) " by Sorted ${d.appVersion}." else "."))
        if (d.skippedRules > 0) append("\n${d.skippedRules} rule(s) in the file can't be used by this version and will be skipped.")
    }

    /**
     * Applies [d] to this device: settings and colors are set, rules / folder toggles / bookmarks / connections are
     * added (same id = replaced), nothing is deleted. Returns a summary for the user.
     */
    suspend fun restore(d: BackupData): String = withContext(Dispatchers.IO) {
        App.prefs.restorePrefs(d.prefs)
        val slots = d.theme.mapNotNull { (name, v) -> Slot.entries.firstOrNull { it.name == name }?.let { it to v } }.toMap()
        if (slots.isNotEmpty()) ThemeStore.applyColors(slots)
        val newBookmarks = App.repo.importBackup(d.rules, d.folderConfigs, d.bookmarks)
        val newConnections = App.connections.importFromBackup(d.connections)
        val newWatches = restoreWatches(App.instance, d.watches)
        SortScheduler.sync(App.instance, App.prefs)
        BackupScheduler.sync(App.instance, App.prefs)
        App.watcher.refreshAsync()
        val safRules = d.rules.count { it.srcStorage == StorageType.SAF || it.dstStorage == StorageType.SAF }
        AppLog.i("Backup", "Restored backup from ${d.appVersion}: ${d.rules.size} rules, $newConnections new connections, $newWatches new watches")
        buildString {
            append("Imported ${d.rules.size} rule(s), ${d.folderConfigs.size} folder toggle(s), $newBookmarks new bookmark(s), ")
            append("$newConnections new connection(s) and ${d.prefs.size} setting(s).")
            if (newWatches > 0) append(" Added $newWatches watched app(s).")
            if (newConnections > 0) append(" Enter the passwords for the imported connections again.")
            if (safRules > 0) append(" $safRules rule(s) use picked (SAF) folders: pick those folders again on this device.")
            if (d.connections.any { it.protocol.isCloud }) append(" Sign in to your cloud accounts again.")
            if (App.prefs.nasConfigured) append(" Re-enter the NAS password.")
        }
    }

    private fun restoreWatches(ctx: Context, watches: List<WatchEntry>): Int {
        if (watches.isEmpty()) return 0
        val p = WatchChecks.prefs(ctx)
        val existing = p.getStringSet("repos", emptySet()).orEmpty().toMutableSet()
        var added = 0
        val edit = p.edit()
        for (w in watches) {
            if (w.id in existing) continue
            existing.add(w.id)
            added++
            edit.putString("channel:${w.id}", w.channel)
            w.filter?.let { edit.putString("filter:${w.id}", it) }
            if (w.invert) edit.putBoolean("invert:${w.id}", true)
            w.pin?.let { edit.putString("pin:${w.id}", it) }
            w.skip?.let { edit.putString("skip:${w.id}", it) }
            if (w.minAgeDays > 0) edit.putInt("minAgeDays:${w.id}", w.minAgeDays)
            w.importPkg?.let { edit.putString("importPkg:${w.id}", it) }
            if (w.archived) edit.putBoolean("archived:${w.id}", true)
        }
        if (added > 0) edit.putStringSet("repos", existing)
        edit.apply()
        return added
    }

    /**
     * Writes a date-stamped backup into the folder [treeUri] and deletes the oldest ones beyond [keep].
     * Throws [IOException] with a readable reason on failure (a half-written file is removed).
     */
    suspend fun writeToFolder(ctx: Context, treeUri: String, keep: Int): String {
        return writeLock.withLock { writeToFolderLocked(ctx, treeUri, keep) }
    }

    private suspend fun writeToFolderLocked(ctx: Context, treeUri: String, keep: Int): String {
        val text = render()
        return withContext(Dispatchers.IO) {
            val tree = runCatching { DocumentFile.fromTreeUri(ctx, Uri.parse(treeUri)) }.getOrNull()
            if (tree == null || !tree.exists() || !tree.isDirectory) throw IOException("The backup folder can't be opened: pick it again")
            if (!tree.canWrite()) throw IOException("No permission to write to the backup folder: pick it again")
            val name = SettingsBackup.backupFileName(System.currentTimeMillis())
            val doc = tree.createFile("application/json", name) ?: throw IOException("Couldn't create $name in the backup folder")
            try {
                val bytes = text.toByteArray(Charsets.UTF_8)
                (ctx.contentResolver.openOutputStream(doc.uri, "wt") ?: throw IOException("Couldn't open $name for writing"))
                    .use { it.write(bytes) }
                if (doc.length() != bytes.size.toLong()) throw IOException("$name was not written completely")
            } catch (e: Exception) {
                runCatching { doc.delete() }
                throw if (e is IOException) e else IOException(e.message ?: "Backup failed", e)
            }
            val files = tree.listFiles().filter { it.isFile }.associateBy { it.name.orEmpty() }
            val removed = SettingsBackup.namesToDelete(files.keys.toList(), keep).count { files[it]?.delete() == true }
            AppLog.i("Backup", "Wrote $name, removed $removed old backup(s)")
            buildString {
                append("Saved $name")
                if (removed > 0) append(" (removed $removed old)")
            }
        }
    }

    /** Runs one backup into the saved folder and records the result for Settings. Never throws. */
    suspend fun runNow(ctx: Context, prefs: Prefs): Boolean {
        val uri = prefs.backupTreeUri
        if (uri.isBlank()) {
            prefs.lastBackupSummary = "Pick a backup folder first"
            return false
        }
        return try {
            val msg = writeToFolder(ctx, uri, prefs.backupKeep)
            prefs.lastBackupMs = System.currentTimeMillis()
            prefs.lastBackupSummary = msg
            true
        } catch (e: Exception) {
            AppLog.e("Backup", "Automatic backup failed", e)
            prefs.lastBackupSummary = "Backup failed: ${e.message ?: e.javaClass.simpleName}"
            false
        }
    }
}

/** WorkManager job for the automatic, date-stamped backup. */
class BackupWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        if (!App.prefs.backupEnabled) return Result.success()
        BackupManager.runNow(applicationContext, App.prefs)
        return Result.success() // the result (or the reason it failed) is shown in Settings; the next period tries again
    }
}

object BackupScheduler {
    private const val WORK_NAME = "sorted_periodic_backup"

    /**
     * Starts, changes or stops the periodic backup to match the settings. The schedule's first run is one interval
     * away: switching on (or choosing the folder) already makes a backup right then.
     */
    fun sync(ctx: Context, prefs: Prefs) {
        val wm = WorkManager.getInstance(ctx.applicationContext)
        if (!prefs.backupEnabled || prefs.backupTreeUri.isBlank()) {
            wm.cancelUniqueWork(WORK_NAME)
            return
        }
        val request = PeriodicWorkRequestBuilder<BackupWorker>(prefs.backupIntervalDays.toLong() * 24, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
            .setInitialDelay(prefs.backupIntervalDays.toLong() * 24, TimeUnit.HOURS)
            .build()
        wm.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
        AppLog.i("Backup", "Automatic backup every ${prefs.backupIntervalDays} day(s), keeping ${prefs.backupKeep}")
    }
}
