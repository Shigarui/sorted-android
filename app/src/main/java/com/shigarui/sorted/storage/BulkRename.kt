package com.shigarui.sorted.storage

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.BasicFileAttributes
import java.util.Locale

/** User input is always quoted, even when it contains regex or replacement syntax. */
object BulkRename {
    enum class Match(val label: String) {
        EXACT("Exact text"), DIGITS("Vary numbers"), ROUND("Any (tag)"), SQUARE("Any [tag]"),
        LEADING("Starting numbers"), TRAILING("Ending numbers"), SEPARATORS("Dots & underscores"),
        REGEX("Regex")
    }

    private val digits = Regex("[0-9]+")
    private val spaces = Regex(" {2,}")
    private val beforeDot = Regex(" +(?=\\.)")
    private val parts = Regex("""\([^()]+\)|\[[^\[\]]+\]|[0-9]+[ ._-]+|[._]+|[^\p{L}\p{N}\s]+""")
    private val compound = listOf(".tar.gz", ".tar.bz2", ".tar.xz", ".tar.zst", ".state.auto")
    private val bad = Regex("""[\\/:*?"<>|\p{Cntrl}]""")
    private fun key(name: String) = name.lowercase(Locale.ROOT)

    data class Rule(
        val find: String = "", val replace: String = "", val match: Match = Match.EXACT,
        val caseSensitive: Boolean = false, val tidy: Boolean = true, val firstOnly: Boolean = false,
        val prefix: String = "", val suffix: String = "", val number: Boolean = false,
    ) {
        val pattern: String get() = when (match) {
            Match.EXACT -> if (find.isEmpty()) "" else Regex.escape(find)
            Match.DIGITS -> if (!digits.containsMatchIn(find)) "" else
                digits.split(find).joinToString("[0-9]+") { if (it.isEmpty()) "" else Regex.escape(it) }
            Match.ROUND -> """\([^()]+\)"""
            Match.SQUARE -> """\[[^\[\]]+\]"""
            Match.LEADING -> "^[0-9]+[ ._-]*"
            Match.TRAILING -> "[ ._-]*[0-9]+$"
            Match.SEPARATORS -> "[._]+"
            Match.REGEX -> find
        }

        fun compile(): Regex? = pattern.takeIf { it.isNotEmpty() }?.let {
            Regex(it, if (caseSensitive) emptySet() else setOf(RegexOption.IGNORE_CASE))
        }

        fun rename(item: Item, index: Int, regex: Regex?): String {
            val stem = item.stem
            val changed = when {
                regex == null -> stem
                match == Match.REGEX -> if (firstOnly) regex.replaceFirst(stem, replace) else regex.replace(stem, replace)
                firstOnly -> regex.replaceFirst(stem, Regex.escapeReplacement(replace))
                else -> regex.replace(stem) { replace }
            }
            val clean = if (tidy && changed != stem) beforeDot.replace(spaces.replace(changed, " "), "").trim() else changed
            val counter = if (number) index.toString().padStart(2, '0') + " - " else ""
            return counter + prefix + clean + suffix + item.extension
        }
    }

    data class Stamp(val id: Any?, val size: Long, val modified: Long, val directory: Boolean)
    data class Item(val file: File, val stamp: Stamp?, val protected: String? = null) {
        val name = file.name
        val extension = if (stamp?.directory == true) "" else {
            val length = compound.firstOrNull { name.length > it.length && name.endsWith(it, true) }?.length
            if (length != null) name.takeLast(length)
            else name.lastIndexOf('.').takeIf { it > 0 }?.let { name.substring(it) }.orEmpty()
        }
        val stem = name.dropLast(extension.length)
    }
    data class Batch(val items: List<Item>, val names: Map<File, Set<String>>,
                     val exactNames: Map<File, Set<String>>, val examples: List<String>)
    data class Row(val item: Item, val proposed: String, val excluded: Boolean, val issue: String?) {
        val changes get() = !excluded && proposed != item.name
        val target get() = File(item.file.parentFile, proposed)
    }
    data class Result(val undo: List<Row>, val error: String? = null)

    private fun stamp(file: File): Stamp? = runCatching {
        val a = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        if (!a.isRegularFile && !a.isDirectory) null
        else Stamp(a.fileKey(), a.size(), a.lastModifiedTime().toMillis(), a.isDirectory)
    }.getOrNull()

    private val cueFile = Regex("""^\s*FILE\s+(?:"([^"]+)"|(\S+))""", RegexOption.IGNORE_CASE)

    /** Leave linked media to Game Tools. A simple rename must not strand a local CUE or playlist. */
    private fun referenced(folder: File, names: List<String>): Set<String> = buildSet {
        for (name in names) {
            val ext = key(name.substringAfterLast('.', ""))
            if (ext !in setOf("cue", "m3u", "m3u8")) continue
            val f = File(folder, name)
            if (f.isDirectory) continue
            require(f.length() <= 1048576 && !Files.isSymbolicLink(f.toPath())) { "Cannot safely check links in $name" }
            f.forEachLine { raw ->
                val line = raw.removePrefix("\uFEFF").trim()
                val ref = if (ext == "cue") {
                    val m = cueFile.find(line) ?: return@forEachLine
                    m.groupValues[1].ifEmpty { m.groupValues[2] }
                } else line.takeUnless { it.isBlank() || it.startsWith('#') } ?: return@forEachLine
                add(key(ref.replace('\\', '/').substringAfterLast('/')))
            }
        }
    }

    fun scan(files: List<File>): Batch {
        require(files.isNotEmpty()) { "Mark files first" }
        val selected = files.distinct().toSet()
        val links = mutableMapOf<File, Set<String>>()
        val exact = mutableMapOf<File, Set<String>>()
        val names = files.map { requireNotNull(it.parentFile) }.distinct().associateWith { dir ->
            val list = dir.list()?.toList() ?: error("Cannot read " + dir.name)
            links[dir] = referenced(dir, list)
            exact[dir] = list.toSet()
            list.mapTo(hashSetOf(), ::key)
        }
        val items = selected.map { f ->
            val state = stamp(f)
            val reason = when {
                state == null -> "Unavailable or a link"
                f.name.startsWith(".sorted-") || f.name.endsWith(".sorted.part") || f.name.endsWith(".sorted.old.part") ->
                    "Reserved for a file operation"
                key(f.name) in links.getValue(f.parentFile!!) -> "Used by a CUE or playlist"
                generateSequence(f.parentFile) { it.parentFile }.any { it in selected } -> "Parent also marked"
                else -> null
            }
            Item(f, state, reason)
        }
        val examples = items.asSequence().take(500).flatMap { item ->
            parts.findAll(item.stem).map { it.value }.distinct()
        }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(12).map { it.key }
        return Batch(items, names, exact, examples)
    }

    fun preview(batch: Batch, rule: Rule, excluded: Set<File> = emptySet()): List<Row> {
        val regex = rule.compile()
        var n = 0
        val rows = batch.items.map { item ->
            val skip = item.file in excluded
            if (!skip) n++
            val output = if (skip) item.name else rule.rename(item, n, regex)
            Row(item, output, skip, null)
        }
        val counts = rows.filter { it.changes }.groupingBy { it.item.file.parentFile to key(it.proposed) }.eachCount()
        return rows.map { row ->
            if (!row.changes) return@map row
            val item = row.item
            val name = row.proposed
            val parent = item.file.parentFile!!
            val issue = item.protected ?: when {
                name.dropLast(item.extension.length).isBlank() -> "Empty name"
                name == "." || name == ".." || bad.containsMatchIn(name) ||
                    name.endsWith('.') || name != name.trim() -> "Invalid name"
                name.toByteArray().size > 255 -> "Name too long"
                name.startsWith('.') && !item.name.startsWith('.') -> "Would hide this item"
                counts[parent to key(name)] != 1 -> "Duplicate result"
                key(name) in batch.names.getValue(parent) && key(name) != key(item.name) -> "Name already taken"
                key(name) == key(item.name) && name in batch.exactNames.getValue(parent) -> "Name already taken"
                else -> null
            }
            row.copy(issue = issue)
        }
    }

    /** Apply only the reviewed list. Never request replacement, including on undo. */
    @Synchronized
    fun apply(rows: List<Row>): Result {
        val pending = rows.filter { it.changes }
        val done = mutableListOf<Row>()
        try {
            require(pending.isNotEmpty()) { "Nothing to rename" }
            val current = scan(pending.map { it.item.file })
            for ((i, row) in pending.withIndex()) {
                val now = current.items[i]
                require(row.issue == null && now.protected == null && now.stamp != null && now.stamp == row.item.stamp) {
                    now.name + " changed or is protected. Review again."
                }
                require(row.target.parentFile == now.file.parentFile && row.target.name == row.proposed &&
                    row.proposed !in setOf(".", "..")) { "Invalid destination" }
                require(!Files.exists(row.target.toPath(), NOFOLLOW_LINKS) || (key(row.proposed) == key(now.name) && Files.isSameFile(now.file.toPath(), row.target.toPath()))) { row.proposed + " already exists" }
                require(key(row.proposed) == key(now.name) ||
                    key(row.proposed) !in current.names.getValue(now.file.parentFile!!)) { row.proposed + " already exists" }
            }
            for (row in pending) {
                val src = row.item.file
                val dst = row.target
                TargetLocks.withTargetBlocking("local:" + dst.absolutePath) {
                    require(stamp(src) == row.item.stamp) { src.name + " changed. Stopped." }
                    if (key(src.name) == key(dst.name)) {
                        val mid = File(src.parent, ".sorted-" + java.util.UUID.randomUUID())
                        Files.move(src.toPath(), mid.toPath())
                        try { Files.move(mid.toPath(), dst.toPath()) }
                        catch (e: Exception) { Files.move(mid.toPath(), src.toPath()); throw e }
                    } else Files.move(src.toPath(), dst.toPath())
                    done += Row(Item(dst, stamp(dst)), src.name, false, null)
                }
            }
        } catch (e: Exception) {
            return Result(done.asReversed(), e.message ?: "Rename failed")
        }
        return Result(done.asReversed())
    }
}
