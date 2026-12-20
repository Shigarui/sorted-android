package com.shigarui.sorted.storage

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import com.shigarui.sorted.AppLog
import com.shigarui.sorted.BuildConfig
import com.shigarui.sorted.data.ConflictPolicy
import com.shigarui.sorted.data.StorageType
import com.shigarui.sorted.shizuku.IShizukuFileService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale

enum class ShizukuStatus(val label: String) {
    NOT_INSTALLED("Not Installed"),
    NOT_RUNNING("Not Running"),
    PERMISSION_NEEDED("Permission Needed"),
    CONNECTING("Connecting…"),
    READY("Connected"),
}

enum class PrivilegedBackend(val label: String) {
    BUILTIN_ADB("Built-in Helper"),
    SHIZUKU("Shizuku"),
    SAF_ONLY("Per-Folder SAF"),
    NONE("Not Connected"),
}

class ShizukuAccessException(
    val status: ShizukuStatus,
    message: String,
) : IOException(message)

/**
 * Unified deep-access router for `/Android/data` and `/Android/obb` on Android 11–17+.
 *
 * Resolution priority:
 * 1. **Per-folder persisted SAF overrides** ([SafAndroidOverrides]) — permanent across reboots, zero ADB/Shizuku.
 * 2. **Built-in Wireless ADB UID 2000 daemon** ([BuiltInAdbManager] / [LocalShellServer]) — self-contained, no Shizuku app.
 * 3. **Shizuku** (`IShizukuFileService`) — optional fallback if already installed & running.
 *
 * Sorted's own `/Android/data/com.shigarui.sorted` and `/Android/obb/com.shigarui.sorted` directories are
 * exempted from protected escalation and accessed directly as normal local storage.
 */
object ShizukuBridge {
    private const val SHIZUKU_PKG = "moe.shizuku.privileged.api"
    private const val PERMISSION_REQ_CODE = 4201

    private var appCtx: Context? = null
    private val _status = MutableStateFlow(ShizukuStatus.NOT_INSTALLED)
    val status: StateFlow<ShizukuStatus> = _status

    private val _shizukuOnlyStatus = MutableStateFlow(ShizukuStatus.NOT_INSTALLED)
    val shizukuOnlyStatus: StateFlow<ShizukuStatus> = _shizukuOnlyStatus

    @Volatile private var service: IShizukuFileService? = null
    @Volatile private var binding = false
    private val bindLock = Any()
    private val waiters = mutableListOf<CompletableDeferred<IShizukuFileService>>()

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(BuildConfig.APPLICATION_ID, ShizukuFileService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("shizuku_fs")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val svc = if (binder != null && binder.pingBinder()) IShizukuFileService.Stub.asInterface(binder) else null
            synchronized(bindLock) {
                binding = false
                service = svc
                if (svc != null) {
                    _shizukuOnlyStatus.value = ShizukuStatus.READY
                    updateUnifiedStatusLocked()
                    waiters.forEach { it.complete(svc) }
                } else {
                    refreshStatusLocked()
                    waiters.forEach { it.completeExceptionally(IOException("Shizuku service returned dead binder")) }
                }
                waiters.clear()
            }
            AppLog.i("Shizuku", if (svc != null) "ShizukuFileService bound and ready" else "ShizukuFileService binder dead")
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            synchronized(bindLock) {
                service = null
                binding = false
                refreshStatusLocked()
            }
            AppLog.w("Shizuku", "ShizukuFileService disconnected")
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        AppLog.i("Shizuku", "Shizuku binder received")
        refreshStatus()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        AppLog.w("Shizuku", "Shizuku binder died")
        synchronized(bindLock) {
            service = null
            binding = false
            refreshStatusLocked()
            waiters.forEach { it.completeExceptionally(ShizukuAccessException(ShizukuStatus.NOT_RUNNING, "Shizuku service stopped")) }
            waiters.clear()
        }
    }

    private val permissionListener = Shizuku.OnRequestPermissionResultListener { reqCode, grantResult ->
        if (reqCode != PERMISSION_REQ_CODE) return@OnRequestPermissionResultListener
        val granted = grantResult == PackageManager.PERMISSION_GRANTED
        AppLog.i("Shizuku", "Shizuku permission result: granted=$granted")
        refreshStatus()
    }

    fun init(ctx: Context) {
        appCtx = ctx.applicationContext
        runCatching {
            Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
            Shizuku.addBinderDeadListener(binderDeadListener)
            Shizuku.addRequestPermissionResultListener(permissionListener)
        }.onFailure {
            AppLog.w("Shizuku", "Could not register Shizuku listeners: ${it.message}")
        }
        refreshStatus()
    }

    fun isInstalled(ctx: Context): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= 33) {
                ctx.packageManager.getPackageInfo(SHIZUKU_PKG, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                ctx.packageManager.getPackageInfo(SHIZUKU_PKG, 0)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun isBinderAlive(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    fun hasPermission(): Boolean = runCatching {
        isBinderAlive() && !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    fun isServiceBound(): Boolean = service?.asBinder()?.isBinderAlive == true

    /** Returns true if any deep-access backend (SAF grant, built-in daemon, or Shizuku) can handle [path] right now without blocking. */
    fun isReadyFor(path: String): Boolean {
        if (SafAndroidOverrides.hasGrantFor(path)) return true
        if (BuiltInAdbManager.isConnectedFast()) return true
        return isBinderAlive() && hasPermission()
    }

    fun activeBackend(): PrivilegedBackend = when {
        BuiltInAdbManager.isConnectedFast() -> PrivilegedBackend.BUILTIN_ADB
        isServiceBound() || (isBinderAlive() && hasPermission()) -> PrivilegedBackend.SHIZUKU
        SafAndroidOverrides.grants.value.isNotEmpty() -> PrivilegedBackend.SAF_ONLY
        else -> PrivilegedBackend.NONE
    }

    fun notifyBackendChanged() {
        synchronized(bindLock) {
            updateUnifiedStatusLocked()
        }
    }

    fun refreshStatus() {
        synchronized(bindLock) {
            refreshStatusLocked()
        }
    }

    private fun refreshStatusLocked() {
        val ctx = appCtx
        if (ctx == null || !isInstalled(ctx)) {
            _shizukuOnlyStatus.value = ShizukuStatus.NOT_INSTALLED
            updateUnifiedStatusLocked()
            return
        }
        if (!isBinderAlive()) {
            service = null
            binding = false
            _shizukuOnlyStatus.value = ShizukuStatus.NOT_RUNNING
            updateUnifiedStatusLocked()
            return
        }
        if (!hasPermission()) {
            _shizukuOnlyStatus.value = ShizukuStatus.PERMISSION_NEEDED
            updateUnifiedStatusLocked()
            return
        }
        if (isServiceBound()) {
            _shizukuOnlyStatus.value = ShizukuStatus.READY
            updateUnifiedStatusLocked()
            return
        }
        _shizukuOnlyStatus.value = ShizukuStatus.CONNECTING
        updateUnifiedStatusLocked()
        if (!binding) {
            binding = true
            runCatching {
                Shizuku.bindUserService(userServiceArgs, serviceConnection)
            }.onFailure { e ->
                binding = false
                AppLog.e("Shizuku", "bindUserService failed", e)
                _shizukuOnlyStatus.value = ShizukuStatus.NOT_RUNNING
                updateUnifiedStatusLocked()
            }
        }
    }

    private fun updateUnifiedStatusLocked() {
        _status.value = when {
            BuiltInAdbManager.isConnectedFast() -> ShizukuStatus.READY
            BuiltInAdbManager.status.value == BuiltInAdbStatus.CONNECTING -> ShizukuStatus.CONNECTING
            else -> _shizukuOnlyStatus.value
        }
    }

    /** Triggers the Shizuku authorization prompt, or binds immediately if already granted. */
    fun requestPermission(): Boolean {
        refreshStatus()
        if (!isBinderAlive()) return false
        if (hasPermission()) {
            refreshStatus()
            return true
        }
        return runCatching {
            Shizuku.requestPermission(PERMISSION_REQ_CODE)
            true
        }.onFailure {
            AppLog.e("Shizuku", "requestPermission failed", it)
        }.getOrDefault(false)
    }

    fun openShizukuApp(ctx: Context): Boolean {
        val launch = ctx.packageManager.getLaunchIntentForPackage(SHIZUKU_PKG) ?: return false
        ctx.startActivity(launch)
        return true
    }

    fun isProtectedAndroidDir(path: String): Boolean {
        val norm = path.replace('\\', '/').trimEnd('/').lowercase(Locale.US)
        val ownPkg = BuildConfig.APPLICATION_ID.lowercase(Locale.US)
        // Sorted can always read/write its own /Android/data/<ownPkg> and /Android/obb/<ownPkg> directly
        if (norm.endsWith("/android/data/$ownPkg") ||
            norm.contains("/android/data/$ownPkg/") ||
            norm.endsWith("/android/obb/$ownPkg") ||
            norm.contains("/android/obb/$ownPkg/")
        ) {
            return false
        }
        return norm.endsWith("/android/data") ||
            norm.contains("/android/data/") ||
            norm.endsWith("/android/obb") ||
            norm.contains("/android/obb/")
    }

    private fun isProtectedRootDir(path: String): Boolean {
        val norm = path.replace('\\', '/').trimEnd('/').lowercase(Locale.US)
        return norm.endsWith("/android/data") || norm.endsWith("/android/obb")
    }

    fun diagnosticSummary(ctx: Context): String =
        "backend=${activeBackend().name}, builtIn=(${BuiltInAdbManager.diagnosticSummary()}), saf=(${SafAndroidOverrides.diagnosticSummary()}), shizuku=(installed=${isInstalled(ctx)}, binderAlive=${isBinderAlive()}, permission=${hasPermission()}, serviceBound=${isServiceBound()})"

    private suspend fun ensureShizukuServiceOrNull(timeoutMs: Long = 5_000L): IShizukuFileService? = withContext(Dispatchers.IO) {
        val existing = service
        if (existing != null && existing.asBinder().isBinderAlive) return@withContext existing

        val ctx = appCtx ?: return@withContext null
        if (!isInstalled(ctx) || !isBinderAlive() || !hasPermission()) return@withContext null

        val deferred = CompletableDeferred<IShizukuFileService>()
        synchronized(bindLock) {
            val again = service
            if (again != null && again.asBinder().isBinderAlive) return@withContext again
            waiters += deferred
            refreshStatusLocked()
        }
        try { withTimeoutOrNull(timeoutMs) { deferred.await() } }
        finally {
            synchronized(bindLock) {
                waiters.remove(deferred)
                if (waiters.isEmpty() && service == null) binding = false
            }
        }
    }

    private fun buildAccessDeniedException(): ShizukuAccessException {
        val builtInStatus = BuiltInAdbManager.status.value
        val builtInErr = BuiltInAdbManager.lastError.value
        val shiz = _shizukuOnlyStatus.value

        if (shiz == ShizukuStatus.PERMISSION_NEEDED) {
            return ShizukuAccessException(
                ShizukuStatus.PERMISSION_NEEDED,
                "Grant Shizuku permission, or pair Sorted's built-in Wireless Debugging helper (no Shizuku needed).",
            )
        }
        if (BuiltInAdbManager.isPaired()) {
            val detail = builtInErr?.takeIf { it.isNotBlank() }
                ?: "Sorted's built-in helper is on standby. Tap Connect (with Wi-Fi / Wireless Debugging on) or grant a folder via SAF."
            return ShizukuAccessException(
                if (builtInStatus == BuiltInAdbStatus.CONNECTING) ShizukuStatus.CONNECTING else ShizukuStatus.NOT_RUNNING,
                detail,
            )
        }
        if (shiz == ShizukuStatus.NOT_RUNNING) {
            return ShizukuAccessException(
                ShizukuStatus.NOT_RUNNING,
                "Pair Sorted's built-in Wireless Debugging once (no Shizuku needed), grant a folder via SAF, or start Shizuku.",
            )
        }
        return ShizukuAccessException(
            ShizukuStatus.NOT_INSTALLED,
            "Pair Sorted's built-in Wireless Debugging once (no Shizuku app needed), or grant a specific folder via SAF.",
        )
    }

    /** Resolves an active privileged shell backend: Built-in Wireless ADB daemon first, Shizuku second. */
    private suspend fun <T> withShellBackend(
        onBuiltIn: (LocalShellClient) -> T,
        onShizuku: (IShizukuFileService) -> T,
    ): T = withContext(Dispatchers.IO) {
        // 1. Built-in Wireless ADB UID 2000 daemon
        val builtIn = BuiltInAdbManager.ensureClient(allowAutoConnect = true)
        if (builtIn != null) {
            try {
                return@withContext onBuiltIn(builtIn)
            } catch (e: IOException) {
                // If daemon died mid-call, retry once after probing/reconnecting before falling back
                if (!builtIn.ping(timeoutMs = 300)) {
                    BuiltInAdbManager.ensureClient(allowAutoConnect = true)?.let { fresh ->
                        return@withContext onBuiltIn(fresh)
                    }
                } else {
                    throw e
                }
            }
        }
        // 2. Optional Shizuku fallback
        val shizuku = ensureShizukuServiceOrNull()
        if (shizuku != null) {
            return@withContext onShizuku(shizuku)
        }
        throw buildAccessDeniedException()
    }

    private fun listing(fd: android.os.ParcelFileDescriptor) =
        parseListingLines(android.os.ParcelFileDescriptor.AutoCloseInputStream(fd).bufferedReader().use { it.readText() })

    suspend fun listDir(path: String): List<FileEntry> = withContext(Dispatchers.IO) {
        // Priority 1: Per-folder persisted SAF grant
        if (SafAndroidOverrides.hasGrantFor(path)) {
            return@withContext SafAndroidOverrides.listDir(path)
        }
        // Priority 2 & 3: Built-in UID 2000 daemon -> Shizuku
        try {
            return@withContext withShellBackend(
                onBuiltIn = { it.listDir(path) },
                onShizuku = { listing(it.listDir(path)) },
            )
        } catch (e: ShizukuAccessException) {
            // Priority 4: At /Android/data or /Android/obb root, surface permanently SAF-granted subfolders if any exist
            if (isProtectedRootDir(path) && SafAndroidOverrides.grants.value.isNotEmpty()) {
                val grantedChildren = SafAndroidOverrides.syntheticEntriesUnder(path)
                if (grantedChildren.isNotEmpty()) return@withContext grantedChildren
            }
            throw e
        }
    }

    suspend fun listRecursive(path: String, maxDepth: Int = 5): List<FileEntry> = withContext(Dispatchers.IO) {
        if (SafAndroidOverrides.hasGrantFor(path)) {
            return@withContext SafAndroidOverrides.listRecursive(path, maxDepth)
        }
        withShellBackend(
            onBuiltIn = { it.listRecursive(path, maxDepth) },
            onShizuku = { svc ->
                val out = mutableListOf<FileEntry>()
                fun walk(dir: String, depth: Int) {
                    if (depth > maxDepth) return
                    for (item in listing(svc.listDir(dir))) {
                        if (item.isDir) walk(item.path, depth + 1) else out += item
                    }
                }
                walk(path, 0)
                out
            },
        )
    }

    suspend fun exists(path: String): Boolean = withContext(Dispatchers.IO) {
        if (SafAndroidOverrides.hasGrantFor(path)) return@withContext SafAndroidOverrides.exists(path)
        withShellBackend(onBuiltIn = { it.exists(path) }, onShizuku = { it.exists(path) })
    }

    suspend fun isDirectory(path: String): Boolean = withContext(Dispatchers.IO) {
        if (SafAndroidOverrides.hasGrantFor(path)) return@withContext SafAndroidOverrides.isDirectory(path)
        withShellBackend(onBuiltIn = { it.isDirectory(path) }, onShizuku = { it.isDirectory(path) })
    }

    suspend fun fileLength(path: String): Long = withContext(Dispatchers.IO) {
        if (SafAndroidOverrides.hasGrantFor(path)) return@withContext SafAndroidOverrides.fileLength(path)
        withShellBackend(onBuiltIn = { it.fileLength(path) }, onShizuku = { it.fileLength(path) })
    }

    suspend fun mkdir(parentPath: String, name: String) = withContext(Dispatchers.IO) {
        if (SafAndroidOverrides.hasGrantFor(parentPath)) {
            SafAndroidOverrides.mkdir(parentPath, name)
            return@withContext
        }
        val clean = FilePaths.safeName(name)
        val target = FilePaths.join(parentPath, clean)
        withShellBackend(
            onBuiltIn = { it.mkdir(parentPath, clean) },
            onShizuku = { if (!it.mkdir(target)) throw IOException("Could not create folder $clean") },
        )
    }

    suspend fun createFile(parentPath: String, name: String) = withContext(Dispatchers.IO) {
        if (SafAndroidOverrides.hasGrantFor(parentPath)) {
            SafAndroidOverrides.createFile(parentPath, name)
            return@withContext
        }
        val clean = FilePaths.safeName(name)
        val target = FilePaths.join(parentPath, clean)
        withShellBackend(
            onBuiltIn = { it.createFile(parentPath, clean) },
            onShizuku = { if (!it.createFile(target)) throw IOException("Could not create file $clean") },
        )
    }

    suspend fun rename(srcPath: String, newName: String) = withContext(Dispatchers.IO) {
        if (SafAndroidOverrides.hasGrantFor(srcPath)) {
            SafAndroidOverrides.rename(srcPath, newName)
            return@withContext
        }
        val clean = FilePaths.safeName(newName)
        val dst = FilePaths.join(FilePaths.parent(srcPath), clean)
        withShellBackend(
            onBuiltIn = { it.rename(srcPath, clean) },
            onShizuku = { if (!it.renamePath(srcPath, dst)) throw IOException("Could not rename to $clean") },
        )
    }

    suspend fun delete(path: String) = withContext(Dispatchers.IO) {
        if (SafAndroidOverrides.hasGrantFor(path)) {
            SafAndroidOverrides.delete(path)
            return@withContext
        }
        withShellBackend(
            onBuiltIn = { it.delete(path) },
            onShizuku = { if (!it.deletePath(path)) throw IOException("Could not delete ${FilePaths.name(path)}") },
        )
    }

    private fun resolveShizukuDest(svc: IShizukuFileService, destDirPath: String, fileName: String, conflict: ConflictPolicy): String? {
        svc.mkdir(destDirPath)
        val direct = FilePaths.join(destDirPath, fileName)
        if (!svc.exists(direct)) return direct
        return when (conflict) {
            ConflictPolicy.SKIP -> null
            ConflictPolicy.OVERWRITE -> direct
            ConflictPolicy.RENAME -> {
                val chosen = FilePaths.nextAvailableName(fileName) { svc.exists(FilePaths.join(destDirPath, it)) }
                FilePaths.join(destDirPath, chosen)
            }
        }
    }

    suspend fun resolveDestination(destDirPath: String, fileName: String, conflict: ConflictPolicy): String? =
        withContext(Dispatchers.IO) {
            if (SafAndroidOverrides.hasGrantFor(destDirPath)) {
                return@withContext SafAndroidOverrides.resolveDestination(destDirPath, fileName, conflict)
            }
            withShellBackend(
                onBuiltIn = { it.resolveDestination(destDirPath, fileName, conflict) },
                onShizuku = { svc -> resolveShizukuDest(svc, destDirPath, fileName, conflict) },
            )
        }

    suspend fun copyLocal(srcPath: String, destDirPath: String, conflict: ConflictPolicy): String? =
        withContext(Dispatchers.IO) {
            if (SafAndroidOverrides.hasGrantFor(srcPath) || SafAndroidOverrides.hasGrantFor(destDirPath)) {
                return@withContext copyViaStreams(srcPath, destDirPath, conflict, deleteSrc = false)
            }
            withShellBackend(
                onBuiltIn = { it.copyLocal(srcPath, destDirPath, conflict) },
                onShizuku = { svc ->
                    val dst = resolveShizukuDest(svc, destDirPath, FilePaths.name(srcPath), conflict) ?: return@withShellBackend null
                    if (!svc.copyPath(srcPath, dst, conflict == ConflictPolicy.OVERWRITE)) {
                        throw IOException("Shizuku copy failed for ${FilePaths.name(srcPath)}")
                    }
                    dst
                },
            )
        }

    suspend fun moveLocal(srcPath: String, destDirPath: String, conflict: ConflictPolicy): String? =
        withContext(Dispatchers.IO) {
            if (SafAndroidOverrides.hasGrantFor(srcPath) || SafAndroidOverrides.hasGrantFor(destDirPath)) {
                return@withContext copyViaStreams(srcPath, destDirPath, conflict, deleteSrc = true)
            }
            withShellBackend(
                onBuiltIn = { it.moveLocal(srcPath, destDirPath, conflict) },
                onShizuku = { svc ->
                    val dst = resolveShizukuDest(svc, destDirPath, FilePaths.name(srcPath), conflict) ?: return@withShellBackend null
                    if (!svc.movePath(srcPath, dst, conflict == ConflictPolicy.OVERWRITE)) {
                        throw IOException("Shizuku move failed for ${FilePaths.name(srcPath)}")
                    }
                    dst
                },
            )
        }

    private suspend fun copyViaStreams(
        srcPath: String,
        destDirPath: String,
        conflict: ConflictPolicy,
        deleteSrc: Boolean,
    ): String? {
        val srcIsSaf = SafAndroidOverrides.hasGrantFor(srcPath)
        val dstIsSaf = SafAndroidOverrides.hasGrantFor(destDirPath)
        val srcIsDir = if (srcIsSaf) SafAndroidOverrides.isDirectory(srcPath)
        else if (isProtectedAndroidDir(srcPath)) isDirectory(srcPath)
        else File(srcPath).isDirectory

        val name = FilePaths.name(srcPath)
        val dstPath: String = when {
            dstIsSaf -> SafAndroidOverrides.resolveDestination(destDirPath, name, conflict)
            isProtectedAndroidDir(destDirPath) -> resolveDestination(destDirPath, name, conflict)
            else -> LocalStorage.resolveLocalDestination(File(destDirPath), name, conflict)?.absolutePath
        } ?: return null

        if (srcIsDir) {
            if (dstIsSaf) SafAndroidOverrides.mkdir(FilePaths.parent(dstPath), FilePaths.name(dstPath))
            else if (isProtectedAndroidDir(dstPath)) mkdir(FilePaths.parent(dstPath), FilePaths.name(dstPath))
            else File(dstPath).mkdirs()

            val children = if (srcIsSaf) SafAndroidOverrides.listDir(srcPath)
            else if (isProtectedAndroidDir(srcPath)) listDir(srcPath)
            else LocalStorage.listLocal(srcPath)
            for (c in children) {
                copyViaStreams(c.path, dstPath, conflict, deleteSrc = false)
            }
        } else {
            val inp = if (srcIsSaf) SafAndroidOverrides.openInputStream(srcPath)
            else if (isProtectedAndroidDir(srcPath)) openInputStream(srcPath)
            else File(srcPath).inputStream()
            val out = if (dstIsSaf) SafAndroidOverrides.openOutputStream(dstPath)
            else if (isProtectedAndroidDir(dstPath)) openOutputStream(dstPath)
            else File(dstPath).apply { parentFile?.mkdirs() }.outputStream()
            inp.use { i -> out.commitOnSuccess { o -> i.copyTo(o, 128 * 1024) } }
        }
        if (deleteSrc) {
            if (srcIsSaf) SafAndroidOverrides.delete(srcPath)
            else if (isProtectedAndroidDir(srcPath)) delete(srcPath)
            else LocalStorage.deleteLocal(srcPath)
        }
        return dstPath
    }

    suspend fun openInputStream(path: String): InputStream = withContext(Dispatchers.IO) {
        if (SafAndroidOverrides.hasGrantFor(path)) return@withContext SafAndroidOverrides.openInputStream(path)
        withShellBackend(
            onBuiltIn = { it.openInputStream(path) },
            onShizuku = { svc ->
                val pfd = svc.openFile(path, "r") ?: throw IOException("Could not open $path")
                ParcelFileDescriptor.AutoCloseInputStream(pfd)
            },
        )
    }

    suspend fun openOutputStream(path: String): OutputStream = withContext(Dispatchers.IO) {
        if (SafAndroidOverrides.hasGrantFor(path)) return@withContext SafAndroidOverrides.openOutputStream(path)
        withShellBackend(
            onBuiltIn = { it.openOutputStream(path) },
            onShizuku = { svc ->
                val pfd = svc.openFile(path, "wt") ?: throw IOException("Could not open $path for writing")
                ParcelFileDescriptor.AutoCloseOutputStream(pfd)
            },
        )
    }

    suspend fun statSummary(path: String): Pair<Int, Long> = withContext(Dispatchers.IO) {
        if (SafAndroidOverrides.hasGrantFor(path)) return@withContext SafAndroidOverrides.statSummary(path)
        withShellBackend(
            onBuiltIn = { it.statSummary(path) },
            onShizuku = { svc ->
                val raw = svc.statSummary(path) ?: return@withShellBackend 0 to 0L
                val parts = raw.split('\t')
                (parts.getOrNull(0)?.toIntOrNull() ?: 0) to (parts.getOrNull(1)?.toLongOrNull() ?: 0L)
            },
        )
    }

    suspend fun search(rootPath: String, query: String, maxResults: Int = 200): List<FileEntry> =
        withContext(Dispatchers.IO) {
            if (SafAndroidOverrides.hasGrantFor(rootPath)) {
                return@withContext SafAndroidOverrides.search(rootPath, query, maxResults)
            }
            withShellBackend(
                onBuiltIn = { it.search(rootPath, query, maxResults) },
                onShizuku = { svc -> listing(svc.searchDir(rootPath, query, maxResults)) },
            )
        }

    /** Copies a protected file into app cache so Android FileProvider can open or share it. */
    suspend fun stageForOpenOrShare(ctx: Context, entry: FileEntry): File = withContext(Dispatchers.IO) {
        val dir = File(ctx.cacheDir, "shizuku_open").apply { mkdirs() }
        val out = File(dir, FilePaths.safeName(entry.name))
        openInputStream(entry.path).use { inp ->
            out.outputStream().use { o -> inp.copyTo(o, 128 * 1024) }
        }
        out
    }

    /** Pure parser for TSV rows emitted by [ShizukuFileService.listDir] / `searchDir`. */
    fun parseListingLines(raw: String): List<FileEntry> {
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
