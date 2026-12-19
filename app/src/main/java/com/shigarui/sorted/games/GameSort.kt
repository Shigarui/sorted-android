package com.shigarui.sorted.games

import com.shigarui.sorted.data.StorageType
import com.shigarui.sorted.storage.FileEntry
import com.shigarui.sorted.storage.FilePaths
import java.io.File

/**
 * "Sort games" rules: each game goes to `<destination>/<console folder>` (ES-DE style names: snes, psx, gba…).
 * Phone files are recognised by extension and, for .bin / .iso / .cue / zip / 7z, by looking inside;
 * NAS and connection files by extension only. A cue sheet moves with its track files, and a same-base-name
 * `.srm` save moves with its game.
 */
object GameSort {
    /** Console of [file], or null when it isn't a game Sorted recognises. */
    fun consoleFor(file: FileEntry): Console? {
        if (file.isDir) return null
        val ext = file.ext.lowercase()
        if (file.storage != StorageType.LOCAL) return Console.byExt(ext)
        val f = File(file.path)
        if (ext == "bin" && isTrackOfCue(f)) return null // moves with its .cue
        if (ext in Console.ARCHIVE_EXTS) {
            val inner = RomHash.source(f)?.innerName ?: return null
            return Console.byExt(inner.substringAfterLast('.', ""))
        }
        return Console.detect(f)
    }

    /** True when a .cue next to [bin] lists it (so the cue decides where it goes). */
    fun isTrackOfCue(bin: File): Boolean {
        val cues = bin.parentFile?.listFiles { x -> x.extension.equals("cue", true) } ?: return false
        return cues.any { cue -> CueSheet.files(cue).any { it.equals(bin.name, ignoreCase = true) } }
    }

    /** Files that travel with [file]: the tracks of a cue sheet (local only). */
    fun companions(file: FileEntry): List<FileEntry> {
        if (file.storage != StorageType.LOCAL || !file.ext.equals("cue", true)) return emptyList()
        val f = File(file.path)
        return CueSheet.files(f).mapNotNull { n ->
            val t = File(f.parentFile, n)
            if (t.exists()) FileEntry(StorageType.LOCAL, t.absolutePath, t.name, false, t.length(), t.lastModified()) else null
        }
    }

    /** Same-base-name `.srm` save files next to [file] that follow it when Sort games moves it (local only). */
    fun saves(file: FileEntry): List<FileEntry> {
        if (file.storage != StorageType.LOCAL || file.isDir) return emptyList()
        val f = File(file.path)
        val base = f.nameWithoutExtension
        if (base.isEmpty()) return emptyList()
        val siblings = f.parentFile?.listFiles { x ->
            x.isFile && x.extension.equals("srm", ignoreCase = true) && x.nameWithoutExtension.equals(base, ignoreCase = true)
        } ?: return emptyList()
        return siblings.map { s ->
            FileEntry(StorageType.LOCAL, s.absolutePath, s.name, false, s.length(), s.lastModified())
        }
    }

    fun destFolder(destPath: String, console: Console): String = FilePaths.join(destPath, console.folder)

    /** Already in its console folder under [destPath]? */
    fun alreadySorted(file: FileEntry, destPath: String, console: Console): Boolean =
        FilePaths.parent(file.path).trimEnd('/').equals(destFolder(destPath, console).trimEnd('/'), ignoreCase = true)
}
