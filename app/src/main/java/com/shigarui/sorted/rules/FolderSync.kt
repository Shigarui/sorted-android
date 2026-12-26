package com.shigarui.sorted.rules

import com.shigarui.sorted.data.AuditStatus
import com.shigarui.sorted.data.CopyReceipt
import com.shigarui.sorted.data.RuleAction
import com.shigarui.sorted.data.SortRuleEntity
import com.shigarui.sorted.storage.FileEntry
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Each direction considers only its own matching files. A shared receipt is the last agreed content,
 * not a timestamp: clocks on removable media can disagree and two edits can have the same size. */
internal object FolderSync {
    data class Result(val status: AuditStatus, val target: String, val detail: String = "",
                      val needsReverse: Boolean = false)

    fun overlap(a: String, b: String): Boolean {
        val left = File(a).normalize().invariantSeparatorsPath.trimEnd('/') + "/"
        val right = File(b).normalize().invariantSeparatorsPath.trimEnd('/') + "/"
        return left.startsWith(right, true) || right.startsWith(left, true)
    }

    suspend fun run(rule: SortRuleEntity, file: FileEntry, sink: ExecutionSink, preview: Boolean,
                    held: (String) -> Boolean): Result = withContext(Dispatchers.IO) {
        val from = File(rule.sourcePath).canonicalFile
        val to = File(rule.destPath).canonicalFile
        check(!overlap(from.path, to.path) && !RuleSafety.isStorageRoot(rule.srcStorage, from.path) &&
            !RuleSafety.isStorageRoot(rule.dstStorage, to.path)) { "Unsafe sync folders" }
        val relative = requireNotNull(RuleMatcher.relativePath(file, rule))
        check(relative.split('/').none { it.isEmpty() || it == "." || it == ".." })
        val src = File(from, relative)
        val dst = File(to, relative)
        check(File(file.path).canonicalFile == src && src.canonicalFile == src && dst.canonicalFile == dst && src.isFile &&
            !Files.isSymbolicLink(dst.toPath())) { "Missing file or linked sync path" }
        fun skip(reason: String = "") = Result(AuditStatus.SKIPPED, dst.path, reason)
        if (held(dst.path)) return@withContext skip()
        val move = rule.ruleAction == RuleAction.SYNC_MOVE
        if (dst.exists() && (move || !dst.isFile)) return@withContext skip("Destination occupied; kept both")

        val pair = if (rule.ruleAction == RuleAction.SYNC_TWO && src.path > dst.path)
            dst.path to src.path else src.path to dst.path
        val key = "sync:" + pair.first
        val last = if (move) null else sink.receipt(rule.id, key)?.takeIf { it.destination == pair.second }
        val hash = digest(src)
        suspend fun remember() {
            if (!preview && !move && last?.fingerprint != hash)
                sink.recordCopy(CopyReceipt(rule.id, key, hash, pair.second))
        }
        val old = if (dst.exists()) digest(dst) else null
        if (old == hash) {
            remember()
            return@withContext skip()
        }
        if (old != null && old != last?.fingerprint) {
            // The other direction handles its own edit, including its age and size filters.
            if (rule.ruleAction == RuleAction.SYNC_TWO && hash == last?.fingerprint)
                return@withContext skip().copy(needsReverse = true)
            return@withContext skip("Sync conflict: kept both versions")
        }
        if (preview) return@withContext Result(AuditStatus.DRY_RUN, dst.path,
            if (move) "Would move" else if (old == null) "Would copy" else "Would update")

        val parent = requireNotNull(dst.parentFile)
        check(parent.mkdirs() || parent.isDirectory) { "Cannot create sync folder" }
        check(dst.canonicalFile == dst)
        val temp = File.createTempFile(".sorted-sync-", ".part", parent)
        try {
            src.inputStream().use { input -> temp.outputStream().use { output ->
                check(streamHash(input, output) == hash) { "Source changed during sync" }
                output.fd.sync()
            } }
            check(digest(temp) == hash) { "Sync verification failed" }
            temp.setLastModified(src.lastModified())
            check(dst.canonicalFile == dst && !Files.isSymbolicLink(dst.toPath()))
            if (old == null) Files.move(temp.toPath(), dst.toPath())
            else {
                check(digest(dst) == old) { "Destination changed during sync" }
                Files.move(temp.toPath(), dst.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            temp.delete()
        }
        if (move) {
            check(src.canonicalFile == src && digest(dst) == hash && digest(src) == hash && src.delete()) {
                "Copied; source changed or could not be removed"
            }
            Result(AuditStatus.MOVED, dst.path, "Moved and verified")
        } else {
            remember()
            Result(AuditStatus.COPIED, dst.path, "Synced and verified")
        }
    }

    private suspend fun digest(f: File) = f.inputStream().use { streamHash(it, null) }

    private suspend fun streamHash(input: java.io.InputStream, output: java.io.OutputStream?): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(128 * 1024)
        val context = currentCoroutineContext()
        while (true) {
            context.ensureActive()
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
            output?.write(buffer, 0, n)
        }
        return java.util.Base64.getEncoder().encodeToString(digest.digest())
    }
}
