package com.shigarui.sorted.storage

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest

/**
 * Files of any type with identical contents (Find duplicates). Scanning only reads: size first, then a quick look at
 * big files, then SHA-256 of the whole file. [remove] compares every byte again with a copy that stays.
 */
object Duplicates {
    /**
     * [careful] says why this copy is never ticked along with the others. With [needed] something may look for it in
     * that folder, so it is also the one to keep. A backup or an app's copy is left alone but never replaces the original.
     */
    data class Copy(val path: String, val size: Long, val modified: Long, val careful: String? = null, val needed: Boolean = false) {
        val name: String get() = path.substringAfterLast('/').substringAfterLast('\\')
        val folder: String get() = path.dropLast(name.length + 1)
    }

    /** Identical files. The copy to keep comes first, and [reason] says why. */
    data class Group(val copies: List<Copy>, val reason: String) {
        val size: Long get() = copies.first().size
        val extra: Long get() = size * (copies.size - 1)
    }

    data class Report(val groups: List<Group>, val files: Int, val unreadable: Int)

    /** [bytesTotal] is 0 while files are only being listed. */
    data class Progress(val label: String, val files: Int = 0, val bytesDone: Long = 0, val bytesTotal: Long = 0)

    private const val BUFFER = 1 shl 18
    private const val EDGE = 64 * 1024
    private const val QUICK_FROM = 1L shl 20 // files at least this big get the quick look first

    private val systemFolders = setOf("\$recycle.bin", "system volume information", "lost.dir")
    private val appFolders = setOf("bios", "system", "firmware", "cores", "config", "saves", "states", "savestates", "memcards", "nand", "sdmc")
    private val discParts = setOf("bin", "img", "iso", "wav", "raw", "cue", "gdi", "ccd", "sub", "sbi", "m3u")
    private val projectMarks = listOf(".git", "package.json", "pyproject.toml", "build.gradle", "build.gradle.kts", "settings.gradle.kts")

    private val copyName = Regex("""(\s*\(\d{1,2}\)|\s*-\s*copy(\s*\(\d+\))?|[ _-]copy\d*|^copy (\(\d+\) )?of .*)$""", RegexOption.IGNORE_CASE)
    private val passing = setOf("download", "downloads", "temp", "tmp", "cache", "bluetooth", "quick share")
    private val oldFolder = Regex("""backup|archive|\bold\b""", RegexOption.IGNORE_CASE)

    /** The chosen folders without repeats, and without folders inside another chosen one. */
    fun cleanRoots(paths: Collection<String>): List<String> {
        val real = paths.map { File(it).toPath().toRealPath() }.distinct()
        return real.filter { p -> real.none { it != p && p.startsWith(it) } }.map { it.toString() }
    }

    /** Looks through [roots]. [skip] holds folders to leave out, such as each drive's Android/data. */
    suspend fun scan(roots: Collection<String>, skip: Collection<String> = emptyList(), progress: (Progress) -> Unit = {}): Report {
        val context = currentCoroutineContext()
        val bySize = HashMap<Long, MutableList<String>>()
        val left = skip.map { it.trimEnd('/').lowercase() }.toSet()
        var files = 0
        var unreadable = 0

        for (root in cleanRoots(roots)) {
            val top = File(root).toPath()
            Files.walkFileTree(top, object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    context.ensureActive()
                    val name = dir.fileName?.toString().orEmpty()
                    val out = dir.toString().lowercase() in left || dir != top && (name.startsWith('.') || name.lowercase() in systemFolders)
                    return if (out) FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    context.ensureActive()
                    // Links are never followed, so a file can't be mistaken for a copy of itself.
                    if (!attrs.isRegularFile || attrs.size() <= 0 || file.fileName.toString().startsWith('.')) return FileVisitResult.CONTINUE
                    bySize.getOrPut(attrs.size()) { ArrayList(1) } += file.toString()
                    if (++files % 500 == 0) progress(Progress("Looking through folders", files))
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                    context.ensureActive()
                    if (file == top) throw exc
                    // A folder Android won't open (Android/data) ends up here before preVisitDirectory can skip it.
                    if (file.toString().lowercase() !in left) unreadable++
                    return FileVisitResult.CONTINUE
                }

                override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                    if (exc != null) unreadable++
                    return FileVisitResult.CONTINUE
                }
            })
        }

        /** Splits same-size files further by [key]. A file that can't be read, or changes meanwhile, drops out. */
        fun split(groups: List<List<String>>, key: (File) -> String): List<List<String>> = groups.flatMap { group ->
            group.mapNotNull { path ->
                context.ensureActive()
                try {
                    val file = File(path)
                    val before = stamp(file)
                    val value = key(file)
                    if (stamp(file) == before) value to path else null
                } catch (_: IOException) {
                    unreadable++
                    null
                }
            }.groupBy({ it.first }, { it.second }).values.filter { it.size > 1 }
        }

        // Two names for one file on disk: removing one would free nothing, so only one of them is listed.
        var groups = bySize.values.filter { it.size > 1 }.map { paths ->
            val seen = HashSet<Any>()
            paths.filter { path -> runCatching { attributes(File(path)).fileKey() }.getOrNull()?.let(seen::add) ?: true }
        }.filter { it.size > 1 }
        bySize.clear()

        val (big, small) = groups.partition { File(it.first()).length() >= QUICK_FROM }
        var looked = 0
        val same = split(big) { f -> progress(Progress("Checking big files", ++looked)); quick(f) }
        groups = small + same
        val total = groups.sumOf { g -> File(g.first()).length() * g.size }
        var done = 0L
        val identical = split(groups) { f ->
            sha256(f) { n -> context.ensureActive(); done += n; progress(Progress(f.name, files, done, total)) }
        }

        val folders = HashMap<String, Set<String>>()
        val projects = HashMap<String, Boolean>()
        return Report(identical.map { paths ->
            context.ensureActive()
            suggest(paths.map { path ->
                val f = File(path)
                val careful = careful(f, folders, projects)
                Copy(path, f.length(), f.lastModified(), careful?.first, careful?.second == true)
            })
        }.sortedByDescending { it.extra }, files, unreadable)
    }

    /** Puts the copy that looks like the original first. */
    fun suggest(copies: List<Copy>): Group {
        fun marks(c: Copy): List<Int> {
            val parts = c.folder.split('/', '\\')
            return listOf(
                if (c.needed) 0 else 1,
                if (c.careful != null && !c.needed) 1 else 0,
                if (copyName.containsMatchIn(c.name.substringBeforeLast('.'))) 1 else 0,
                parts.count { it.lowercase() in passing },
                if (parts.any(oldFolder::containsMatchIn)) 1 else 0,
            )
        }
        val reasons = listOf("an app, game or project may need it there", "it isn't an app's own copy or a backup", "its name doesn't look like a copy",
            "it isn't in Download or a temporary folder", "it isn't in a backup or archive folder")
        val ranked = copies.map { it to marks(it) }.sortedWith(
            compareBy<Pair<Copy, List<Int>>>({ it.second[0] }, { it.second[1] }, { it.second[2] }, { it.second[3] }, { it.second[4] }, { it.first.modified },
                { it.first.path.count { c -> c == '/' || c == '\\' } }, { it.first.path.length }, { it.first.path }))
        val (best, next) = ranked
        val different = reasons.indices.firstOrNull { best.second[it] != next.second[it] }
        val why = when {
            different != null -> reasons[different]
            best.first.modified != next.first.modified -> "it has the oldest date"
            else -> "nothing sets the copies apart, so this is a guess"
        }
        return Group(ranked.map { it.first }, why)
    }

    /** The reason to be careful with [file], and whether something may need it in this folder. */
    private fun careful(file: File, folders: MutableMap<String, Set<String>>, projects: MutableMap<String, Boolean>): Pair<String, Boolean>? {
        val folder = file.parentFile ?: return null
        val path = folder.path.replace('\\', '/').lowercase() + "/"
        val parts = path.split('/')
        if ("/android/media/" in path) return "an app's own files" to false
        if (parts.any { it in appFolders }) return "an emulator or app may need it in this folder" to true
        if (parts.any { "backup" in it }) return "in a backup folder" to false
        if ("node_modules" in parts) return "part of a code project" to true
        if (file.extension.lowercase() in discParts) {
            val kinds = folders.getOrPut(folder.path) { folder.list().orEmpty().mapTo(HashSet()) { it.substringAfterLast('.').lowercase() } }
            if ("cue" in kinds || "gdi" in kinds || "ccd" in kinds) return "part of a disc game" to true
        }
        var up: File? = folder
        while (up != null) {
            val here = up
            if (projects.getOrPut(here.path) { projectMarks.any { File(here, it).exists() } }) return "part of a code project" to true
            up = here.parentFile
        }
        return null
    }

    /**
     * Removes [doomed] with [act], but only after comparing it, byte for byte, with one of [keepers] just now.
     * Throws with a reason in plain words when it stays.
     */
    suspend fun remove(doomed: Copy, keepers: List<Copy>, progress: (Long) -> Unit = {}, act: suspend (File) -> Unit) {
        val context = currentCoroutineContext()
        val file = File(doomed.path)
        val before = try { stamp(file) } catch (_: IOException) { throw IOException("it is no longer there") }
        var reason = "no other copy is left to keep"
        for (keeper in keepers) {
            val kept = File(keeper.path)
            val other = try { stamp(kept) } catch (_: IOException) { reason = "the copy to keep is no longer there"; continue }
            if (sameFile(file, kept)) { reason = "both names lead to the same file"; continue }
            val equal = try {
                before.size == other.size && identical(file, kept) { context.ensureActive(); progress(it) }
            } catch (_: IOException) { reason = "one of the copies couldn't be read"; continue }
            // Android can't lock a file, so also check that neither changed during the comparison.
            if (!equal || runCatching { stamp(file) != before || stamp(kept) != other }.getOrDefault(true)) {
                reason = "the files are no longer identical"
                continue
            }
            withContext(NonCancellable) { act(file) }
            return
        }
        throw IOException(reason)
    }

    // Not the file key: FAT cards get a new one whenever Android forgets the file, so it changes for no reason.
    private data class Stamp(val size: Long, val modified: Long)

    private fun attributes(file: File): BasicFileAttributes =
        Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)

    private fun stamp(file: File): Stamp = attributes(file).let {
        if (!it.isRegularFile) throw IOException("not a file")
        Stamp(it.size(), it.lastModifiedTime().toMillis())
    }

    private fun sameFile(a: File, b: File): Boolean = a.toPath().toRealPath() == b.toPath().toRealPath() || Files.isSameFile(a.toPath(), b.toPath())

    /** Start, middle and end. Enough to tell most different videos apart without reading them. */
    private fun quick(file: File): String = RandomAccessFile(file, "r").use { f ->
        val md = MessageDigest.getInstance("SHA-256")
        val bytes = ByteArray(EDGE)
        for (at in listOf(0L, f.length() / 2, f.length() - EDGE)) {
            f.seek(at.coerceAtLeast(0))
            md.update(bytes, 0, fill(bytes) { off, n -> f.read(bytes, off, n) })
        }
        md.digest().toHex()
    }

    private fun sha256(file: File, read: (Int) -> Unit): String {
        val md = MessageDigest.getInstance("SHA-256")
        val bytes = ByteArray(BUFFER)
        file.inputStream().use { s ->
            while (true) {
                val n = s.read(bytes)
                if (n < 0) break
                md.update(bytes, 0, n)
                read(n)
            }
        }
        return md.digest().toHex()
    }

    private fun identical(a: File, b: File, read: (Long) -> Unit): Boolean {
        val one = ByteArray(BUFFER)
        val two = ByteArray(BUFFER)
        fun InputStream.next(into: ByteArray) = fill(into) { off, n -> read(into, off, n) }
        a.inputStream().use { x ->
            b.inputStream().use { y ->
                while (true) {
                    val n = x.next(one)
                    if (n != y.next(two)) return false
                    if (n == 0) return true
                    for (i in 0 until n) if (one[i] != two[i]) return false
                    read(n.toLong())
                }
            }
        }
    }

    private inline fun fill(bytes: ByteArray, read: (Int, Int) -> Int): Int {
        var n = 0
        while (n < bytes.size) {
            val got = read(n, bytes.size - n)
            if (got <= 0) break
            n += got
        }
        return n
    }

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
}

/** What is ticked in a list of duplicates. One copy in each group always stays unticked. */
object DuplicateTicks {
    /** Null when ticking [path] would leave no copy in [group]. */
    fun toggle(ticked: Set<String>, group: Duplicates.Group, path: String): Set<String>? = when {
        path in ticked -> ticked - path
        group.copies.all { it.path == path || it.path in ticked } -> null
        else -> ticked + path
    }

    /** Every copy except the suggested one and those that may be needed where they are. Earlier choices in a group stay. */
    fun suggested(ticked: Set<String>, groups: List<Duplicates.Group>): Set<String> = ticked + groups
        .filter { g -> g.copies.none { it.path in ticked } }
        .flatMap { g -> g.copies.drop(1).filter { it.careful == null }.map { it.path } }

    /** The list after [removed] are gone. A file with no copy left is no longer a duplicate. */
    fun without(groups: List<Duplicates.Group>, removed: Set<String>): List<Duplicates.Group> = groups.mapNotNull { g ->
        val left = g.copies.filter { it.path !in removed }
        when {
            left.size < 2 -> null
            left.size == g.copies.size -> g
            else -> Duplicates.suggest(left)
        }
    }
}
