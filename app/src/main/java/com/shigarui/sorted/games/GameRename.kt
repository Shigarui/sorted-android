package com.shigarui.sorted.games

import com.shigarui.sorted.AppLog
import java.io.File
import java.io.IOException

/**
 * Renames games to their No-Intro (cartridges) or Redump (discs) names, matched by fingerprint, never by name.
 * [plan] only looks; [apply] renames what the user kept ticked. Nothing is ever written over: a name that's
 * taken is reported and skipped. CHD discs are read in place ([ChdFile]) and matched on their first track like a cue sheet.
 * Saves, save states and other files with the same base name next to the game,
 * and in RetroArch's `saves` / `states` folders, are renamed with it; `.m3u` playlists and cue sheets are
 * rewritten to the new names.
 */
object GameRename {
    enum class Status(val label: String) {
        RENAME("Rename"), SAME("Already named"), NO_MATCH("Not in the list"), NO_LIST("No list for this console"),
        TAKEN("New name already taken"), NOT_GAME("Not a game"), ERROR("Error"),
    }

    data class Move(val from: File, val to: File)

    data class Item(
        val file: File,
        val console: Console?,
        val status: Status,
        val newName: String? = null,
        val detail: String = "",
        /** Track files of a cue sheet, renamed with it. */
        val tracks: List<Move> = emptyList(),
        /** Saves / states / screenshots with the same base name. */
        val sidecars: List<Move> = emptyList(),
    )

    /** Same-base-name files that belong to a game (RetroArch and stand-alone emulators). */
    val SIDECAR_EXTS = setOf(
        "srm", "sav", "rtc", "eep", "fla", "sra", "mpk", "mcr", "ldci", "cht", "png", "state", "auto", "bps", "ips", "ups",
    )

    private fun isSidecar(name: String): Boolean {
        val lower = name.lowercase()
        val ext = lower.substringAfterLast('.', "")
        return ext in SIDECAR_EXTS || Regex("\\.state\\d+$").containsMatchIn(lower) || lower.endsWith(".state.auto")
    }

    /** Name with characters Android/FAT storage refuses replaced (No-Intro uses few of these, Redump a couple). */
    fun safe(name: String): String = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim()

    /** Plans renames for the games directly in [dir]. [progress] gets (done, total, current name). */
    fun plan(
        dir: File,
        dats: GameDats,
        retroArchDir: File?,
        progress: (Int, Int, String) -> Unit = { _, _, _ -> },
        cancelled: () -> Boolean = { false },
    ): List<Item> {
        val files = dir.listFiles()?.filter { it.isFile && !it.name.startsWith(".") }?.sortedBy { it.name.lowercase() } ?: return emptyList()
        val cueTracks = files.filter { it.extension.equals("cue", true) }
            .flatMap { CueSheet.files(it).map { n -> n.lowercase() } }.toSet()
        val candidates = files.filter { f ->
            !isSidecar(f.name) && f.extension.lowercase() !in setOf("m3u", "txt", "nfo", "xml", "json", "dat") && f.name.lowercase() !in cueTracks
        }
        val out = ArrayList<Item>()
        val claimed = HashSet<String>() // new names already planned in this folder
        candidates.forEachIndexed { i, f ->
            if (cancelled()) return out
            progress(i, candidates.size, f.name)
            val item = runCatching { planOne(f, dats) }.getOrElse { Item(f, null, Status.ERROR, detail = it.message ?: it.javaClass.simpleName) }
            val checked = if (item.status == Status.RENAME) {
                val target = File(f.parentFile, item.newName!!)
                val planned = item.copy(sidecars = sidecarsFor(f, item.newName, retroArchDir))
                val moves = planned.tracks + planned.sidecars + Move(f, target)
                val keys = moves.map { it.to.absolutePath.lowercase() }
                if (keys.distinct().size != keys.size || keys.any { it in claimed } ||
                    moves.any { it.to.exists() && !java.nio.file.Files.isSameFile(it.from.toPath(), it.to.toPath()) })
                    item.copy(status = Status.TAKEN)
                else planned.also { claimed.addAll(keys) }
            } else item
            out += checked
        }
        progress(candidates.size, candidates.size, "")
        return out
    }

    private fun planOne(f: File, dats: GameDats): Item {
        val ext = f.extension.lowercase()
        if (ext == "cue") return planCue(f, dats)
        if (ext == "chd") return planChd(f, dats)
        val src = RomHash.source(f) ?: return Item(f, null, Status.NOT_GAME)
        val console = if (src.innerName != null) Console.byExt(src.innerName.substringAfterLast('.', "")) else Console.detect(f)
        console ?: return Item(f, null, Status.NOT_GAME)
        if (console.listName == null) return Item(f, console, Status.NO_LIST)
        val dat = dats.get(console) ?: return Item(f, console, Status.NO_LIST)

        // Zips store each file's CRC: try that before unpacking anything
        var rom: DatRom? = null
        if (ext == "zip" && src.innerName != null) {
            RomHash.zipCrc(f, src.innerName)?.let { (size, crc) -> rom = dat.find(size, crc).firstOrNull() }
        }
        if (rom == null) rom = dat.match(RomHash.hashSource(src, console.headerBytes))
        val match = rom ?: return Item(f, console, Status.NO_MATCH)
        val base = safe(if (console.isDisc) match.gameName else match.romName.substringBeforeLast('.'))
        val newName = "$base.${f.extension}"
        return if (newName == f.name) Item(f, console, Status.SAME, newName)
        else Item(f, console, Status.RENAME, newName, detail = match.gameName)
    }

    /** A CHD disc: fingerprint what Redump lists (track 1 of a CD, the whole image of a DVD) and name the file after the game. */
    private fun planChd(f: File, dats: GameDats): Item {
        val chd = try { ChdFile.open(f) } catch (e: IOException) { return Item(f, null, Status.ERROR, detail = e.message ?: "Can't read the CHD") }
        chd.use {
            // What's on the disc tells the console; the folder name is the fallback (Dreamcast, PC Engine CD...)
            val console = runCatching { DiscHash.hash(DiscImage.ofChd(it))?.console }.getOrNull()
                ?: Console.byFolder(f.parentFile?.name ?: "")?.takeIf { c -> c.isDisc }
                ?: return Item(f, null, Status.NO_LIST, detail = "Console not recognised")
            val dat = dats.get(console) ?: return Item(f, console, Status.NO_LIST)
            val hashes = try { it.redumpStream().use { s -> RomHash.hashStream(s, 0) } } catch (e: IOException) {
                return Item(f, console, Status.ERROR, detail = e.message ?: "Can't read the CHD")
            }
            val match = dat.match(hashes) ?: return Item(f, console, Status.NO_MATCH)
            val newName = "${safe(match.gameName)}.${f.extension}"
            return if (newName == f.name) Item(f, console, Status.SAME, newName)
            else Item(f, console, Status.RENAME, newName, detail = match.gameName)
        }
    }

    /** A cue sheet: fingerprint its first track against Redump, then name the cue and every track after the game. */
    private fun planCue(cue: File, dats: GameDats): Item {
        val tracks = CueSheet.files(cue)
        if (tracks.isEmpty()) return Item(cue, null, Status.NOT_GAME, detail = "No FILE lines")
        val first = File(cue.parentFile, tracks.first())
        if (!first.exists()) return Item(cue, null, Status.ERROR, detail = "Missing ${tracks.first()}")
        val console = Console.detect(cue) ?: return Item(cue, null, Status.NO_LIST, detail = "Console not recognised")
        val dat = dats.get(console) ?: return Item(cue, console, Status.NO_LIST)
        val match = dat.match(RomHash.hashFile(first, 0)) ?: return Item(cue, console, Status.NO_MATCH)
        val game = safe(match.gameName)
        val moves = trackNames(game, tracks).mapNotNull { (old, new) ->
            if (old == new) null else Move(File(cue.parentFile, old), File(cue.parentFile, new))
        }
        val newCue = "$game.cue"
        if (newCue == cue.name && moves.isEmpty()) return Item(cue, console, Status.SAME, newCue)
        if (moves.any { it.to.exists() && !it.to.absolutePath.equals(it.from.absolutePath, true) }) return Item(cue, console, Status.TAKEN, newCue)
        return Item(cue, console, Status.RENAME, newCue, detail = match.gameName, tracks = moves)
    }

    /** Redump track names: `Game.bin` for one track, `Game (Track 1).bin`… (`Track 01` when there are 10 or more). */
    fun trackNames(game: String, tracks: List<String>): List<Pair<String, String>> {
        val pad = tracks.size >= 10
        return tracks.mapIndexed { i, old ->
            val ext = old.substringAfterLast('.', "bin")
            val n = if (pad) "%02d".format(i + 1) else "${i + 1}"
            old to if (tracks.size == 1) "$game.$ext" else "$game (Track $n).$ext"
        }
    }

    /** Files sharing [game]'s base name: next to it, and under RetroArch's saves / states folders. */
    fun sidecarsFor(game: File, newName: String, retroArchDir: File?): List<Move> {
        val oldBase = game.nameWithoutExtension
        val newBase = newName.substringBeforeLast('.')
        if (oldBase == newBase) return emptyList()
        val dirs = mutableListOf(game.parentFile!!)
        retroArchDir?.let { ra -> listOf("saves", "states", "screenshots").map { File(ra, it) }.filter { it.isDirectory }.forEach { d ->
            dirs += d
            d.listFiles { x -> x.isDirectory }?.let { dirs += it } // per-core subfolders
        } }
        val out = ArrayList<Move>()
        for (d in dirs.distinct()) {
            val kids = d.listFiles() ?: continue
            for (k in kids) {
                if (!k.isFile || k == game || !k.name.startsWith("$oldBase.")) continue
                if (!isSidecar(k.name)) continue
                val to = File(d, newBase + k.name.substring(oldBase.length))
                out += Move(k, to)
            }
        }
        return out
    }

    data class Result(val renamed: Int, val failed: List<String>)

    /** Renames the [items] (status RENAME), their tracks and sidecars, and fixes cue sheets and playlists. */
    @Synchronized
    fun apply(items: List<Item>, onRenamed: (File, File) -> Unit = { _, _ -> }): Result {
        var ok = 0
        val failed = ArrayList<String>()
        for (item in items.filter { it.status == Status.RENAME && it.newName != null }) {
            try {
                val dir = item.file.parentFile!!
                val target = File(dir, item.newName!!)
                val done = mutableListOf<Move>()
                val rewritten = if (item.tracks.isEmpty()) null else {
                    val current = CueSheet.files(item.file)
                    require(current.isNotEmpty() && item.tracks.all { it.from.name in current }) { "Track list changed" }
                    val shared = dir.listFiles()?.filter { it != item.file && it.extension.equals("cue", true) }
                        ?.flatMap { CueSheet.listed(it) }?.map { it.lowercase() }?.toSet() ?: throw IOException("Cannot check shared tracks")
                    require(item.tracks.none { it.from.name.lowercase() in shared }) { "Another cue uses these tracks" }
                    CueSheet.rewrite(item.file.readText(), item.tracks.associate { it.from.name to it.to.name })
                }
                try {
                    for (m in item.tracks + item.sidecars + Move(item.file, target)) {
                        if (m.from == m.to) continue
                        renameCaseSafe(m.from, m.to)
                        done.add(m)
                    }
                    if (rewritten != null) {
                        val tmp = File.createTempFile(".sorted-", ".cue.tmp", dir)
                        try {
                            tmp.writeText(rewritten)
                            java.nio.file.Files.move(tmp.toPath(), target.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
                        } finally { tmp.delete() }
                    }
                } catch (e: Exception) {
                    done.asReversed().forEach { m -> runCatching { renameCaseSafe(m.to, m.from) }.onFailure(e::addSuppressed) }
                    throw e
                }
                onRenamed(item.file, target)
                fixPlaylists(dir, buildMap {
                    put(item.file.name, target.name)
                    item.tracks.forEach { put(it.from.name, it.to.name) }
                })
                ok++
            } catch (e: Exception) {
                failed += "${item.file.name}: ${e.message}"
            }
        }
        AppLog.i("GameRename", "Renamed $ok game(s), ${failed.size} failed")
        return Result(ok, failed)
    }

    /** File systems that ignore case need a two-step rename for `game.nes` -> `Game.nes`. */
    private fun renameCaseSafe(from: File, to: File) {
        require(from.parentFile == to.parentFile && !java.nio.file.Files.isSymbolicLink(from.toPath()))
        if (from.name.equals(to.name, true) && from != to) {
            val mid = File(from.parent, ".sorted-" + java.util.UUID.randomUUID())
            java.nio.file.Files.move(from.toPath(), mid.toPath())
            try { java.nio.file.Files.move(mid.toPath(), to.toPath()) }
            catch (e: Exception) { java.nio.file.Files.move(mid.toPath(), from.toPath()); throw e }
        } else java.nio.file.Files.move(from.toPath(), to.toPath())
    }

    /** Rewrites `.m3u` lines in [dir] that name a renamed file. */
    fun fixPlaylists(dir: File, renames: Map<String, String>) {
        val m3us = dir.listFiles { f -> f.extension.equals("m3u", true) } ?: return
        for (m in m3us) {
            val lines = runCatching { m.readLines() }.getOrNull() ?: continue
            var changed = false
            val fixed = lines.map { line ->
                val t = line.trim()
                val name = t.substringAfterLast('/')
                val new = renames[name]
                if (new != null && !t.startsWith("#")) { changed = true; line.substringBeforeLast(name) + new + line.substringAfterLast(name) } else line
            }
            if (changed) m.writeText(fixed.joinToString("\n") + "\n")
        }
    }
}
