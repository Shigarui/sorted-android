package com.shigarui.sorted.storage

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import com.shigarui.sorted.AppLog
import com.shigarui.sorted.Prefs
import com.shigarui.sorted.data.ConflictPolicy
import com.shigarui.sorted.data.StorageType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale

data class SafAndroidGrant(
    val localPath: String,
    val treeUri: String,
    val label: String,
    val addedMs: Long = System.currentTimeMillis(),
)

/**
 * Pure path & codec helpers for [SafAndroidOverrides] (100% JVM unit-testable without Android framework).
 */
object SafOverridePaths {
    const val DEFAULT_STORAGE_ROOT = "/storage/emulated/0"
    const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"

    fun normalizePath(path: String): String {
        val clean = path.replace('\\', '/').replace(Regex("/+"), "/")
        return if (clean.length > 1) clean.trimEnd('/') else clean
    }

    /** Converts `primary:Android/data/com.example` into `/storage/emulated/0/Android/data/com.example`. */
    fun extractExternalStorageLocalPath(treeDocId: String, storageRoot: String = DEFAULT_STORAGE_ROOT): String? {
        val root = normalizePath(storageRoot)
        val idx = treeDocId.indexOf(':')
        if (idx <= 0) return null
        val volume = treeDocId.substring(0, idx)
        val rel = treeDocId.substring(idx + 1).trim('/')
        if (!volume.equals("primary", ignoreCase = true)) return null
        if (rel.isEmpty()) return root
        return normalizePath("$root/$rel")
    }

    /** Converts `/storage/emulated/0/Android/data/com.example` into `primary:Android/data/com.example`. */
    fun toExternalStorageDocId(localPath: String, storageRoot: String = DEFAULT_STORAGE_ROOT): String? {
        val norm = normalizePath(localPath)
        val root = normalizePath(storageRoot)
        return when {
            norm.equals(root, ignoreCase = true) -> "primary:"
            norm.lowercase(Locale.US).startsWith("${root.lowercase(Locale.US)}/") -> {
                val rel = norm.substring(root.length + 1)
                "primary:$rel"
            }
            else -> null
        }
    }

    /** Finds the longest matching SAF grant prefix for [localPath], returning `(grant, relativeSegments)`. */
    fun findBestGrant(grants: List<SafAndroidGrant>, localPath: String): Pair<SafAndroidGrant, List<String>>? {
        val normTarget = normalizePath(localPath)
        val lowerTarget = normTarget.lowercase(Locale.US)
        var best: SafAndroidGrant? = null
        var bestLen = -1
        for (g in grants) {
            val normGrant = normalizePath(g.localPath)
            val lowerGrant = normGrant.lowercase(Locale.US)
            val exact = lowerTarget == lowerGrant
            val child = lowerTarget.startsWith("$lowerGrant/")
            if ((exact || child) && normGrant.length > bestLen) {
                best = g
                bestLen = normGrant.length
            }
        }
        val matched = best ?: return null
        val normMatched = normalizePath(matched.localPath)
        val rel = if (normTarget.length <= normMatched.length) {
            emptyList()
        } else {
            normTarget.substring(normMatched.length + 1).split('/').filter { it.isNotEmpty() }
        }
        return matched to rel
    }

    /** Pure TSV codec so grants persist cleanly without Android org.json stubs. */
    fun encode(grants: List<SafAndroidGrant>): String =
        grants.joinToString("\n") { g ->
            val p = normalizePath(g.localPath).replace('\t', ' ').replace('\n', ' ')
            val u = g.treeUri.replace('\t', ' ').replace('\n', ' ')
            val l = g.label.replace('\t', ' ').replace('\n', ' ')
            "$p\t$u\t$l\t${g.addedMs}"
        }

    fun decode(raw: String): List<SafAndroidGrant> {
        if (raw.isBlank()) return emptyList()
        val out = mutableListOf<SafAndroidGrant>()
        for (line in raw.lineSequence()) {
            if (line.isBlank()) continue
            val parts = line.split('\t')
            if (parts.size < 3) continue
            val path = normalizePath(parts[0])
            val uri = parts[1].trim()
            val label = parts[2].trim().ifEmpty { FilePaths.name(path) }
            val added = parts.getOrNull(3)?.toLongOrNull() ?: 0L
            if (path.isNotBlank() && uri.isNotBlank()) {
                out += SafAndroidGrant(path, uri, label, added)
            }
        }
        return out
    }
}

/**
 * Manages permanent per-folder SAF tree URI grants mapped to `/Android/data/...` and `/Android/obb/...`.
 * Survives reboots with zero ADB or Shizuku for any folder/provider where Android grants a SAF tree URI
 * (including apps exposing their own `DocumentsProvider` such as Termux, Obsidian, or emulators).
 */
object SafAndroidOverrides {
    private const val TAG = "SafOverrides"

    private var appCtx: Context? = null
    private var prefs: Prefs? = null

    private val _grants = MutableStateFlow<List<SafAndroidGrant>>(emptyList())
    val grants: StateFlow<List<SafAndroidGrant>> = _grants

    fun init(ctx: Context, prefs: Prefs) {
        this.appCtx = ctx.applicationContext
        this.prefs = prefs
        reloadAndPrune()
    }

    fun reloadAndPrune() {
        val ctx = appCtx ?: return
        val p = prefs ?: return
        val persistedUris = runCatching {
            ctx.contentResolver.persistedUriPermissions
                .filter { it.isReadPermission }
                .map { it.uri.toString() }
                .toSet()
        }.getOrDefault(emptySet())

        val decoded = SafOverridePaths.decode(p.safAndroidGrantsJson)
        val valid = decoded.filter { it.treeUri in persistedUris }
        if (valid.size != decoded.size) {
            p.safAndroidGrantsJson = SafOverridePaths.encode(valid)
        }
        _grants.value = valid
    }

    fun hasGrantFor(localPath: String): Boolean =
        SafOverridePaths.findBestGrant(_grants.value, localPath) != null

    /**
     * Builds an `ACTION_OPEN_DOCUMENT_TREE` intent pre-pointed at [localPath] (e.g., `/storage/emulated/0/Android/data/com.foo`)
     * so the user can grant permanent SAF access to that folder or pick an app's DocumentsProvider.
     */
    fun buildGrantIntent(localPath: String): Intent {
        val storageRoot = runCatching { Environment.getExternalStorageDirectory().absolutePath }
            .getOrDefault(SafOverridePaths.DEFAULT_STORAGE_ROOT)
        val docId = SafOverridePaths.toExternalStorageDocId(localPath, storageRoot) ?: "primary:Android/data"
        val initialUri = DocumentsContract.buildDocumentUri(SafOverridePaths.EXTERNAL_STORAGE_AUTHORITY, docId)
        return Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
            )
            if (Build.VERSION.SDK_INT >= 26) {
                putExtra(DocumentsContract.EXTRA_INITIAL_URI, initialUri)
            }
        }
    }

    /**
     * Persists a user-picked SAF tree URI as a permanent override.
     * If the URI is from `com.android.externalstorage.documents`, its exact `/storage/emulated/0/...` path
     * is inferred automatically; otherwise [preferredLocalPath] is used (allowing custom `DocumentsProvider` bindings).
     */
    fun addGrant(treeUri: Uri, preferredLocalPath: String? = null): Result<SafAndroidGrant> {
        val ctx = appCtx ?: return Result.failure(IOException("Not initialized"))
        val p = prefs ?: return Result.failure(IOException("Not initialized"))

        return runCatching {
            val takeFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            runCatching { ctx.contentResolver.takePersistableUriPermission(treeUri, takeFlags) }
                .onFailure {
                    // Some providers are read-only; fall back to READ permission
                    ctx.contentResolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }

            val storageRoot = runCatching { Environment.getExternalStorageDirectory().absolutePath }
                .getOrDefault(SafOverridePaths.DEFAULT_STORAGE_ROOT)

            val inferredPath = if (treeUri.authority == SafOverridePaths.EXTERNAL_STORAGE_AUTHORITY) {
                runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()?.let { docId ->
                    SafOverridePaths.extractExternalStorageLocalPath(docId, storageRoot)
                }
            } else {
                null
            }

            val localPath = inferredPath
                ?: preferredLocalPath?.takeIf { it.isNotBlank() }?.let { SafOverridePaths.normalizePath(it) }
                ?: throw IOException("Could not determine target folder path for picked SAF URI.")

            val docName = runCatching { DocumentFile.fromTreeUri(ctx, treeUri)?.name }.getOrNull()
            val label = docName?.takeIf { it.isNotBlank() } ?: FilePaths.name(localPath)
            val grant = SafAndroidGrant(
                localPath = SafOverridePaths.normalizePath(localPath),
                treeUri = treeUri.toString(),
                label = label,
                addedMs = System.currentTimeMillis(),
            )
            val updated = _grants.value.filterNot { it.localPath.equals(grant.localPath, ignoreCase = true) } + grant
            p.safAndroidGrantsJson = SafOverridePaths.encode(updated)
            _grants.value = updated
            AppLog.i(TAG, "Saved permanent SAF override: ${grant.localPath} -> ${grant.label}")
            ShizukuBridge.notifyBackendChanged()
            grant
        }
    }

    fun removeGrant(localPath: String) {
        val p = prefs ?: return
        val norm = SafOverridePaths.normalizePath(localPath)
        val updated = _grants.value.filterNot { it.localPath.equals(norm, ignoreCase = true) }
        _grants.value.filter { old -> updated.none { it.treeUri == old.treeUri } }.forEach {
            runCatching { appCtx?.contentResolver?.releasePersistableUriPermission(Uri.parse(it.treeUri), 3) }
        }
        p.safAndroidGrantsJson = SafOverridePaths.encode(updated)
        _grants.value = updated
        ShizukuBridge.notifyBackendChanged()
    }

    /**
     * When browsing `/Android/data` or `/Android/obb` root without a running shell daemon, returns
     * any permanently SAF-granted subfolders (plus Sorted's own folder if present) so the user can
     * tap directly into them without ADB or Shizuku.
     */
    fun syntheticEntriesUnder(dirPath: String): List<FileEntry> {
        val normDir = SafOverridePaths.normalizePath(dirPath)
        val lowerPrefix = "${normDir.lowercase(Locale.US)}/"
        val seen = linkedMapOf<String, FileEntry>()

        // 1. Persisted SAF grants inside this folder
        for (g in _grants.value) {
            val gNorm = SafOverridePaths.normalizePath(g.localPath)
            if (!gNorm.lowercase(Locale.US).startsWith(lowerPrefix)) continue
            val rest = gNorm.substring(lowerPrefix.length)
            val firstSeg = rest.substringBefore('/')
            if (firstSeg.isEmpty()) continue
            val childPath = "$normDir/$firstSeg"
            seen.putIfAbsent(
                childPath.lowercase(Locale.US),
                FileEntry(
                    storage = StorageType.LOCAL,
                    path = childPath,
                    name = firstSeg,
                    isDir = true,
                    size = 0L,
                    modifiedMs = g.addedMs,
                ),
            )
        }

        // 2. Sorted's own app folder (always accessible natively without elevation)
        val ownPkg = appCtx?.packageName
        if (!ownPkg.isNullOrBlank()) {
            val ownDir = File(normDir, ownPkg)
            if (ownDir.exists() && ownDir.isDirectory) {
                val p = SafOverridePaths.normalizePath(ownDir.absolutePath)
                seen.putIfAbsent(
                    p.lowercase(Locale.US),
                    FileEntry(
                        storage = StorageType.LOCAL,
                        path = p,
                        name = ownPkg,
                        isDir = true,
                        size = 0L,
                        modifiedMs = ownDir.lastModified(),
                    ),
                )
            }
        }
        return seen.values.toList()
    }

    // --- File operations routed through a matching persisted SAF tree URI ---

    private fun resolveDocument(localPath: String, createParents: Boolean = false): DocumentFile? {
        val ctx = appCtx ?: return null
        val (grant, segments) = SafOverridePaths.findBestGrant(_grants.value, localPath) ?: return null
        if (!createParents && segments.isNotEmpty() && segments.none { it.isEmpty() || it == "." || it == ".." }) {
            val tree = Uri.parse(grant.treeUri)
            if (tree.authority == "com.android.externalstorage.documents") {
                val id = android.provider.DocumentsContract.getTreeDocumentId(tree).trimEnd('/') + "/" + segments.joinToString("/")
                val uri = android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, id)
                DocumentFile.fromSingleUri(ctx, uri)?.takeIf { it.exists() && it.isFile }?.let { return it }
            }
        }
        var cur = DocumentFile.fromTreeUri(ctx, Uri.parse(grant.treeUri)) ?: return null
        for (seg in segments) {
            val next = cur.findFile(seg) ?: if (createParents) cur.createDirectory(seg) else null
            cur = next ?: return null
        }
        return cur
    }

    private fun resolveParent(localPath: String, createParents: Boolean = false): Pair<DocumentFile, String>? {
        val norm = SafOverridePaths.normalizePath(localPath)
        val parentPath = FilePaths.parent(norm)
        val name = FilePaths.name(norm)
        val parentDoc = resolveDocument(parentPath, createParents = createParents) ?: return null
        return parentDoc to name
    }

    fun listDir(localPath: String): List<FileEntry> {
        val ctx = appCtx ?: throw IOException("SAF unavailable")
        val norm = SafOverridePaths.normalizePath(localPath)
        val doc = resolveDocument(norm) ?: throw IOException("SAF folder unavailable for $norm")
        return LocalStorage.listSaf(ctx, doc.uri.toString(), localParent = norm)
    }

    fun listRecursive(localPath: String, maxDepth: Int = 5): List<FileEntry> {
        val out = mutableListOf<FileEntry>()
        fun walk(dir: String, depth: Int) {
            if (depth > maxDepth) return
            for (item in listDir(dir)) {
                if (item.isDir) walk(item.path, depth + 1) else out += item
            }
        }
        walk(localPath, 0)
        return out
    }

    fun exists(localPath: String): Boolean = resolveDocument(localPath)?.exists() == true

    fun isDirectory(localPath: String): Boolean = resolveDocument(localPath)?.isDirectory == true

    fun fileLength(localPath: String): Long = resolveDocument(localPath)?.let { if (it.isDirectory) 0L else it.length() } ?: 0L

    fun mkdir(parentPath: String, name: String) {
        val clean = FilePaths.safeName(name)
        val parent = resolveDocument(parentPath, createParents = true)
            ?: throw IOException("SAF parent unavailable: $parentPath")
        if (parent.findFile(clean) == null) {
            parent.createDirectory(clean) ?: throw IOException("Could not create folder $clean")
        }
    }

    fun createFile(parentPath: String, name: String) {
        val clean = FilePaths.safeName(name)
        val parent = resolveDocument(parentPath, createParents = true)
            ?: throw IOException("SAF parent unavailable: $parentPath")
        parent.createFile(FileKind.mimeFromName(clean), clean)
            ?: throw IOException("Could not create file $clean")
    }

    fun rename(srcPath: String, newName: String) {
        val clean = FilePaths.safeName(newName)
        val doc = resolveDocument(srcPath) ?: throw IOException("File not found: $srcPath")
        if (!doc.renameTo(clean)) throw IOException("Could not rename to $clean")
    }

    fun delete(localPath: String) {
        val doc = resolveDocument(localPath) ?: return
        if (!doc.delete()) throw IOException("Could not delete ${FilePaths.name(localPath)}")
    }

    fun resolveDestination(destDirPath: String, fileName: String, conflict: ConflictPolicy): String? {
        val normDir = SafOverridePaths.normalizePath(destDirPath)
        val parent = resolveDocument(normDir, createParents = true)
            ?: throw IOException("SAF destination unavailable: $normDir")
        val existing = parent.findFile(fileName)
        if (existing == null) return "$normDir/$fileName"
        return when (conflict) {
            ConflictPolicy.SKIP -> null
            ConflictPolicy.OVERWRITE -> "$normDir/$fileName"
            ConflictPolicy.RENAME -> {
                val chosen = FilePaths.nextAvailableName(fileName) { parent.findFile(it) != null }
                "$normDir/$chosen"
            }
        }
    }

    fun openInputStream(localPath: String): InputStream {
        val ctx = appCtx ?: throw IOException("Not initialized")
        val doc = resolveDocument(localPath) ?: throw IOException("SAF file not found: $localPath")
        return ctx.contentResolver.openInputStream(doc.uri) ?: throw IOException("Could not open $localPath")
    }

    fun openOutputStream(localPath: String): OutputStream {
        val ctx = appCtx ?: throw IOException("Not initialized")
        val (parent, name) = resolveParent(localPath, createParents = true)
            ?: throw IOException("SAF destination unavailable: $localPath")
        parent.findFile(name)?.delete()
        val created = parent.createFile(FileKind.mimeFromName(name), name)
            ?: throw IOException("Could not create $name in SAF folder")
        return ctx.contentResolver.openOutputStream(created.uri, "wt")
            ?: ctx.contentResolver.openOutputStream(created.uri)
            ?: throw IOException("Could not open $name for writing")
    }

    fun statSummary(localPath: String): Pair<Int, Long> {
        val doc = resolveDocument(localPath) ?: return 0 to 0L
        if (!doc.isDirectory) return 1 to doc.length()
        var count = 0
        var bytes = 0L
        fun walk(d: DocumentFile, depth: Int) {
            if (depth > 8) return
            for (c in d.listFiles()) {
                if (c.isDirectory) walk(c, depth + 1) else {
                    count++
                    bytes += c.length()
                }
            }
        }
        walk(doc, 0)
        return count to bytes
    }

    fun search(rootPath: String, query: String, maxResults: Int = 200): List<FileEntry> {
        val q = query.trim().lowercase(Locale.US)
        if (q.isEmpty()) return emptyList()
        val out = mutableListOf<FileEntry>()
        fun walk(dir: String, depth: Int) {
            if (depth > 6 || out.size >= maxResults) return
            val children = runCatching { listDir(dir) }.getOrDefault(emptyList())
            for (c in children) {
                if (out.size >= maxResults) return
                if (c.name.lowercase(Locale.US).contains(q)) out += c
                if (c.isDir && !c.name.startsWith(".")) walk(c.path, depth + 1)
            }
        }
        walk(rootPath, 0)
        return out
    }

    fun diagnosticSummary(): String = "grants=${_grants.value.size}"
}
