package com.shigarui.sorted.games

import java.io.File

/**
 * Finds games to remove from a folder (and its subfolders): exact duplicates (same content, any name) and,
 * for "one game, one ROM" (1G1R), the extra versions of each game, keeping the best one for the preferred
 * regions. Only plans; the UI sends what you keep ticked to Sorted's trash.
 */
object GameDupes {
    data class Group(
        val reason: String,
        val keep: File,
        val remove: List<File>,
    )

    /** Game files under [root] (cue sheets stand for their tracks; sidecars and playlists are ignored). */
    fun gameFiles(root: File, subfolders: Boolean): List<File> {
        val out = ArrayList<File>()
        fun walk(d: File, depth: Int) {
            val kids = d.listFiles() ?: return
            val cueTracks = kids.filter { it.extension.equals("cue", true) }.flatMap { CueSheet.files(it).map(String::lowercase) }.toSet()
            for (k in kids) {
                if (java.nio.file.Files.isSymbolicLink(k.toPath()) || k.name.startsWith(".")) continue
                if (k.isDirectory) { if (subfolders && depth < 4) walk(k, depth + 1); continue }
                if (k.name.lowercase() in cueTracks) continue
                val ext = k.extension.lowercase()
                if (ext == "md" && !Console.isGenesisDump(k)) continue
                if (Console.byExt(ext) != null || ext in Console.ARCHIVE_EXTS || ext in setOf("cue", "iso", "chd", "gdi", "cdi", "rvz", "wbfs", "pbp")) out += k
                // .bin is shared by Mega Drive, 32X, Atari 2600 and disc tracks: count it only when it's recognised
                else if (ext == "bin" && runCatching { Console.detect(k) }.getOrNull() != null) out += k
            }
        }
        walk(root, 0)
        return out
    }

    /**
     * Groups files with identical content (size first, then SHA-1). Keeps a properly named copy (one with a region
     * tag, not marked bad), then the one nearest the top of the folder tree. CHDs are matched on the SHA-1 of their
     * uncompressed data that the file header records, so one disc compressed two ways still counts as the same
     * (their sizes differ, so the size check would never pair them).
     */
    fun exactDuplicates(files: List<File>, progress: (Int, Int) -> Unit = { _, _ -> }, cancelled: () -> Boolean = { false }): List<Group> {
        val chdKeys = files.distinctBy { it.canonicalPath }.filter { !java.nio.file.Files.isSymbolicLink(it.toPath()) && it.extension.equals("chd", true) }.mapNotNull { f -> ChdFile.fingerprint(f)?.let { f to it } }
        val chdGroups = chdKeys.groupBy({ it.second }, { it.first }).values.filter { it.size > 1 }.map { group ->
            group.filter { f ->
                runCatching {
                    ChdFile.open(f, true).use { disc ->
                        val md = java.security.MessageDigest.getInstance("SHA-1")
                        var left = disc.logicalBytes
                        var i = 0
                        while (left > 0) {
                            if (cancelled()) return emptyList()
                            val n = minOf(left, disc.hunkBytes.toLong()).toInt()
                            md.update(disc.hunk(i++), 0, n)
                            left -= n
                        }
                        disc.logicalBytes > 0 && md.digest().joinToString("") { "%02x".format(it) }.equals(disc.rawSha1, true)
                    }
                }.getOrDefault(false)
            }
        }.filter { it.size > 1 }
        val plain = files.distinctBy { it.canonicalPath }.filterNot { it.extension.equals("chd", true) }
        val bySize = plain.groupBy { if (it.extension.equals("cue", true)) -1L else it.length() }.filter { it.value.size > 1 }
        val toHash = bySize.values.flatten()
        val hashes = HashMap<File, String>()
        toHash.forEachIndexed { i, f ->
            if (cancelled()) return emptyList()
            progress(i, toHash.size)
            hashes[f] = runCatching {
                val key = RomHash.hashFile(f, 0).sha1
                if (!f.extension.equals("cue", true)) key else {
                    val tracks = CueSheet.files(f)
                    require(tracks.isNotEmpty())
                    key + tracks.joinToString(":") { RomHash.hashFile(File(f.parent, it), 0).sha1 }
                }
            }.getOrNull() ?: return@forEachIndexed
        }
        val sameContent = toHash.filter { it in hashes }.groupBy { hashes[it]!! }.values.filter { it.size > 1 } + chdGroups
        return sameContent.map { same ->
            val keep = same.minWith(compareBy<File>(
                { if (GameNames.regions(it.nameWithoutExtension).isEmpty()) 1 else 0 },
                { if (GameNames.isBad(it.nameWithoutExtension)) 1 else 0 },
                { it.absolutePath.count { c -> c == '/' || c == '\\' } },
                { it.name.length },
            ))
            Group("Same content", keep, same - keep)
        }
    }

    /** Which console a file is for (inside zip/7z too, by the folder name if needed), so consoles never mix. */
    private fun consoleKey(f: File): String {
        val ext = f.extension.lowercase()
        if (ext in Console.ARCHIVE_EXTS) {
            val inner = runCatching { RomHash.source(f)?.innerName }.getOrNull()
            inner?.substringAfterLast('.', "")?.let { Console.byExt(it) }?.let { return it.name }
            return Console.byFolder(f.parentFile?.name ?: "")?.name ?: "archive"
        }
        return Console.byExt(ext)?.name ?: ext
    }

    /**
     * 1G1R: versions of one game share a title. ROM hacks, translations and patched versions (see
     * [GameNames.isModified]) are left out entirely, and any tag that isn't a standard release tag keeps a file
     * in its own group: only plain official releases are ever offered for removal. (`Sonic (USA)`, `Sonic (Europe) (Rev 1)`…). Grouped per folder, so
     * the same game for two consoles is never touched. A file already chosen as an exact duplicate is skipped.
     */
    fun oneGameOneRom(files: List<File>, preferredRegions: List<String>, exclude: Set<File> = emptySet()): List<Group> {
        val sortOnly = Console.entries.filter { it.sortOnly }.map { it.name }.toSet()
        return files.filter { it !in exclude && !GameNames.isModified(it.nameWithoutExtension) }
            // A Switch update or DLC file can share its game's title, so none of them count as spare versions
            .filter { consoleKey(it) !in sortOnly }
            .groupBy {
                val n = it.nameWithoutExtension
                // Unusual tags stay in the key, so "Game (USA) (Kaizo)" never groups with "Game (USA)"
                (it.parentFile?.absolutePath ?: "") + "|" + consoleKey(it) + "|" + GameNames.key(n) + "|" + discKey(n) + "|" + GameNames.unknownTags(n).sorted().joinToString(",")
            }
            .values.filter { it.size > 1 && GameNames.key(it.first().nameWithoutExtension).isNotEmpty() }
            .map { versions ->
                val keepName = GameNames.pickKeeper(versions.map { it.nameWithoutExtension }, preferredRegions)
                val keep = versions.first { it.nameWithoutExtension == keepName }
                Group("Other versions of ${GameNames.title(keep.nameWithoutExtension)}", keep, versions - keep)
            }
    }

    /** `(Disc 2)` stays apart from `(Disc 1)`: multi-disc games keep every disc. */
    private fun discKey(name: String): String = GameNames.tags(name).firstOrNull { it.lowercase().startsWith("disc") }?.lowercase() ?: ""
}
