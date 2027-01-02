package com.shigarui.sorted

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import com.shigarui.sorted.data.AuditLogEntity
import com.shigarui.sorted.data.CloudSyncManager
import com.shigarui.sorted.data.FailedTransferEntity
import com.shigarui.sorted.data.FolderSortConfigEntity
import com.shigarui.sorted.data.SortRuleEntity
import com.shigarui.sorted.data.SortedDb
import com.shigarui.sorted.data.SortedRepo
import com.shigarui.sorted.rules.ExecutionSink
import com.shigarui.sorted.rules.InstantFolderWatcher
import com.shigarui.sorted.rules.RuleExecutor
import com.shigarui.sorted.rules.SortScheduler
import com.shigarui.sorted.storage.BuiltInAdbManager
import com.shigarui.sorted.storage.ConnectionManager
import com.shigarui.sorted.storage.FileIndex
import com.shigarui.sorted.storage.FolderSizeIndex
import com.shigarui.sorted.storage.LocalStorage
import com.shigarui.sorted.storage.NasClient
import com.shigarui.sorted.storage.SafAndroidOverrides
import com.shigarui.sorted.storage.ShizukuBridge
import com.shigarui.sorted.storage.StorageRouter
import com.shigarui.sorted.data.StorageType
import com.shigarui.sorted.ui.PaneState
import com.shigarui.sorted.ui.ThemeStore
import org.conscrypt.Conscrypt
import java.io.File
import kotlinx.coroutines.launch
import java.security.Security
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        com.shigarui.sorted.games.AppFeeds.cacheDir = java.io.File(cacheDir, "github-pages")
        instance = this
        // Register Conscrypt first so TLS 1.3 + RFC 5705 keying-material export works for Wireless ADB pairing
        runCatching {
            if (Security.getProvider("Conscrypt") == null) {
                Security.insertProviderAt(Conscrypt.newProvider(), 1)
            }
        }
        AppLog.init(this)
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val name = "crash-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".txt"
                File(AppLog.dir(), name).writeText(LogScrubber.scrub("Thread ${t.name}\n" + android.util.Log.getStackTraceString(e)))
            } catch (_: Throwable) {
                // Never let the crash report itself (or a broken privacy filter) stop Android's own crash handling.
            }
            prev?.uncaughtException(t, e)
        }
        prefs = Prefs(this)
        ThemeStore.init(this)
        com.shigarui.sorted.games.AppFeeds.gate = githubGate()
        com.shigarui.sorted.games.AppFeeds.feed = com.shigarui.sorted.games.ReleaseFeed(githubStore("release_feeds"))
        createNotificationChannels()
        SafAndroidOverrides.init(this, prefs)
        BuiltInAdbManager.init(this, prefs)
        ShizukuBridge.init(this)
        db = SortedDb.build(this)
        nas = NasClient(prefs).also { it.registerNetworkWatcher(this) }
        connections = ConnectionManager(prefs, this)
        cloudSync = CloudSyncManager(this, prefs, nas, connections)
        repo = SortedRepo(this, db, prefs, cloudSync)
        com.shigarui.sorted.storage.SwapJournal.init(File(filesDir, "swap-journal.txt"))
        storage = StorageRouter(this, nas, connections)
        com.shigarui.sorted.storage.SwapJournal.onRecovered = { e, r -> storage.logRecovery(e, r) }
        // Finish overwrites a kill interrupted; give the Android/data helper a moment to come up first
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO).launch {
            kotlinx.coroutines.delay(8_000)
            runCatching { storage.recoverInterruptedWrites() }
        }
        folderIndex = FolderSizeIndex(this, nas, connections).also { it.loadAsync() }
        com.shigarui.sorted.storage.StorageVolumes.init(this) // before the index, which also scans plugged-in drives
        fileIndex = FileIndex(this).also {
            it.startAsync { android.os.Build.VERSION.SDK_INT < 30 || android.os.Environment.isExternalStorageManager() }
        }
        Thread { runCatching { storage.purgeExpiredTrash() } }.start()
        val started = System.currentTimeMillis()
        Thread { runCatching { com.shigarui.sorted.storage.AppUpdates.sweepStaged(File(cacheDir, "app-updates"), started) } }.start()
        seedSelfWatch()
        gameDats = com.shigarui.sorted.games.GameDats(File(filesDir, "gamedats"))
        retroAchievements = com.shigarui.sorted.games.RetroAchievements(File(filesDir, "ra"), { prefs.raUser }, { prefs.raKey })
        initBrowserPanes()
        com.shigarui.sorted.storage.StorageVolumes.onChanged = { vols ->
            leavePulledOutDrives(vols.map { it.path })
            runCatching { fileIndex.volumesChanged() } // search covers a drive that arrived, forgets one that left
            // A drive that just arrived may hold folders with instant rules; one that left must stop being watched.
            runCatching { watcher.refreshAsync() } // not built yet if a drive event beats startup
            Thread { runCatching { storage.purgeExpiredTrash() } }.start()
        }
        executor = RuleExecutor(
            backend = storage,
            sink = object : ExecutionSink {
                override suspend fun getRules(): List<SortRuleEntity> = repo.getRules()
                override suspend fun getFolderConfigs(): List<FolderSortConfigEntity> = repo.getFolderConfigs()
                override suspend fun logAudit(entry: AuditLogEntity) {
                    repo.logAudit(entry)
                    fileIndex.touch(entry.sourcePath)
                    fileIndex.touch(entry.destPath)
                }
                override suspend fun logBatch(entries: List<AuditLogEntity>) {
                    db.auditLogs().insertBatch(entries)
                    entries.forEach { fileIndex.touch(it.sourcePath); fileIndex.touch(it.destPath) }
                }
                override suspend fun receipt(rule: String, path: String) = db.auditLogs().receipt(rule, path)
                override suspend fun recordCopy(entry: com.shigarui.sorted.data.CopyReceipt) = db.auditLogs().recordCopy(entry)
                override suspend fun recordRuleRun(ruleId: String, movedDelta: Int) = repo.recordRuleRun(ruleId, movedDelta)
                override suspend fun enqueueFailure(item: FailedTransferEntity) = repo.enqueueFailure(item)
                override suspend fun getPendingFailures(): List<FailedTransferEntity> = repo.getPendingFailures()
                override suspend fun resolveFailure(id: String) = repo.resolveFailure(id)
                override suspend fun pruneOldAuditLogs() { repo.pruneOldAuditLogs() }
            },
            isHeldBack = { path -> prefs.isHeldFromRules(path) },
            driveGone = { storage, path ->
                storage == StorageType.LOCAL && com.shigarui.sorted.storage.StorageVolumes.isGone(path)
            },
        )
        watcher = InstantFolderWatcher(repo, executor, prefs)
        repo.onRulesChanged = { watcher.refreshAsync(); SortScheduler.syncRuleTimes(this) }
        repo.initAsync()
        watcher.refreshAsync()
        SortScheduler.sync(this, prefs)
        com.shigarui.sorted.data.BackupScheduler.sync(this, prefs)
        AppLog.i("App", "Started Sorted ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
    }

    private fun githubStore(name: String): com.shigarui.sorted.games.GithubGate.Store {
        val p = getSharedPreferences(name, MODE_PRIVATE)
        return object : com.shigarui.sorted.games.GithubGate.Store {
            override fun get(key: String) = p.getString(key, null)
            override fun put(key: String, value: String) { p.edit().putString(key, value).apply() }
        }
    }

    private fun githubGate(): com.shigarui.sorted.games.GithubGate {
        val connectivity = getSystemService(android.net.ConnectivityManager::class.java)
        return com.shigarui.sorted.games.GithubGate(
            githubStore("github_gate"),
            network = { runCatching { connectivity.activeNetwork?.networkHandle?.toString() }.getOrNull().orEmpty() },
            token = { prefs.githubKey },
        )
    }

    private fun seedSelfWatch() {
        val p = getSharedPreferences("app_watches", MODE_PRIVATE)
        val id = "shigarui/sorted-android"
        com.shigarui.sorted.data.WatchStore.recase(this, "Shigarui/sorted-android", id) // as 1.0.36 and 1.0.37 saved it
        if (!p.getBoolean("seeded", false)) {
            val repos = p.getStringSet("repos", emptySet()).orEmpty().toMutableSet()
            if (repos.add(id)) {
                p.edit().putStringSet("repos", repos).putString("channel:$id", "Stable").putBoolean("seeded", true).apply()
            } else {
                p.edit().putBoolean("seeded", true).apply()
            }
        }
    }

    private fun createNotificationChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_TRANSFERS, "File Transfers", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Ongoing file and folder copies or moves"
                setShowBadge(false)
            }
        )
    }

    private fun initBrowserPanes() {
        val defaultRoot = LocalStorage.defaultRoot()
        val leftInit = prefs.leftPanePath.takeIf { it.isNotBlank() && File(it).exists() }
            ?: File(defaultRoot, "Download").takeIf { it.exists() }?.absolutePath
            ?: defaultRoot
        val rightInit = prefs.rightPanePath.takeIf { it.isNotBlank() && File(it).exists() }
            ?: File(defaultRoot, "Documents").takeIf { it.exists() }?.absolutePath
            ?: defaultRoot
        leftPane = PaneState(0, StorageType.LOCAL, leftInit)
        rightPane = PaneState(1, StorageType.LOCAL, rightInit)
    }

    /** A pane showing a USB drive / SD card that was just ejected or pulled out goes back to phone storage. */
    private fun leavePulledOutDrives(volumePaths: List<String>) {
        val root = LocalStorage.defaultRoot()
        for (pane in listOf(leftPane, rightPane)) {
            if (pane.storage == StorageType.LOCAL &&
                com.shigarui.sorted.storage.StorageVolumes.isOnMissingDrive(pane.path, root, volumePaths)
            ) {
                AppLog.i("Volumes", "Drive for ${pane.path} is gone; pane ${pane.id + 1} back to phone storage")
                pane.navigate(StorageType.LOCAL, root)
            }
        }
    }

    companion object {
        const val CH_TRANSFERS = "sorted_transfers"

        lateinit var instance: App
            private set
        lateinit var prefs: Prefs
            private set
        lateinit var db: SortedDb
            private set
        lateinit var repo: SortedRepo
            private set
        lateinit var cloudSync: CloudSyncManager
            private set
        lateinit var nas: NasClient
            private set
        lateinit var connections: ConnectionManager
            private set
        lateinit var storage: StorageRouter
            private set
        lateinit var folderIndex: FolderSizeIndex
            private set
        lateinit var fileIndex: FileIndex
            private set
        lateinit var gameDats: com.shigarui.sorted.games.GameDats
            private set
        lateinit var retroAchievements: com.shigarui.sorted.games.RetroAchievements
            private set
        lateinit var executor: RuleExecutor
            private set
        lateinit var watcher: InstantFolderWatcher
            private set
        lateinit var leftPane: PaneState
            private set
        lateinit var rightPane: PaneState
            private set
    }
}
