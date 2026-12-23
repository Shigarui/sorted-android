package com.shigarui.sorted.games

import java.io.File
import java.io.RandomAccessFile

/**
 * Consoles Sorted knows. [folder] is the ES-DE style folder name used by "Sort games" rules and the collection
 * report; [noIntro] / [redump] name the libretro-database list; [raId] is the RetroAchievements console id
 * (0 when Sorted can't check it); [headerBytes] is a copier/emulator header that some lists and RetroAchievements
 * leave out of the hash. [sortOnly] games are recognised and moved, never compressed, converted or thinned out.
 */
enum class Console(
    val label: String,
    val folder: String,
    val exts: Set<String>,
    val noIntro: String? = null,
    val redump: String? = null,
    val raId: Int = 0,
    val headerBytes: Int = 0,
    val isDisc: Boolean = false,
    val sortOnly: Boolean = false,
) {
    NES("NES / Famicom", "nes", setOf("nes", "unh", "unf"), "Nintendo - Nintendo Entertainment System", raId = 7, headerBytes = 16),
    FDS("Famicom Disk System", "fds", setOf("fds"), "Nintendo - Family Computer Disk System", raId = 81, headerBytes = 16),
    SNES("Super Nintendo", "snes", setOf("sfc", "smc", "swc", "fig"), "Nintendo - Super Nintendo Entertainment System", raId = 3, headerBytes = 512),
    N64("Nintendo 64", "n64", setOf("n64", "z64", "v64"), "Nintendo - Nintendo 64", raId = 2),
    GB("Game Boy", "gb", setOf("gb"), "Nintendo - Game Boy", raId = 4),
    GBC("Game Boy Color", "gbc", setOf("gbc"), "Nintendo - Game Boy Color", raId = 6),
    GBA("Game Boy Advance", "gba", setOf("gba"), "Nintendo - Game Boy Advance", raId = 5),
    NDS("Nintendo DS", "nds", setOf("nds", "dsi"), "Nintendo - Nintendo DS", raId = 18),
    VB("Virtual Boy", "virtualboy", setOf("vb", "vboy"), "Nintendo - Virtual Boy", raId = 28),
    POKEMINI("Pokémon Mini", "pokemini", setOf("min"), "Nintendo - Pokemon Mini", raId = 24),
    MD("Mega Drive / Genesis", "megadrive", setOf("md", "gen", "smd"), "Sega - Mega Drive - Genesis", raId = 1),
    SMS("Master System", "mastersystem", setOf("sms"), "Sega - Master System - Mark III", raId = 11),
    GG("Game Gear", "gamegear", setOf("gg"), "Sega - Game Gear", raId = 15),
    SG1000("SG-1000", "sg-1000", setOf("sg"), "Sega - SG-1000", raId = 33),
    S32X("32X", "sega32x", setOf("32x"), "Sega - 32X", raId = 10),
    PCE("PC Engine / TurboGrafx-16", "pcengine", setOf("pce"), "NEC - PC Engine - TurboGrafx 16", raId = 8, headerBytes = 512),
    A2600("Atari 2600", "atari2600", setOf("a26"), "Atari - 2600", raId = 25),
    A7800("Atari 7800", "atari7800", setOf("a78"), "Atari - 7800", raId = 51, headerBytes = 128),
    LYNX("Atari Lynx", "atarilynx", setOf("lnx"), "Atari - Lynx", raId = 13, headerBytes = 64),
    JAGUAR("Atari Jaguar", "atarijaguar", setOf("j64", "jag"), "Atari - Jaguar", raId = 17),
    COLECO("ColecoVision", "colecovision", setOf("col"), "Coleco - ColecoVision", raId = 44),
    NGP("Neo Geo Pocket", "ngp", setOf("ngp"), "SNK - Neo Geo Pocket", raId = 14),
    NGPC("Neo Geo Pocket Color", "ngpc", setOf("ngc"), "SNK - Neo Geo Pocket Color", raId = 14),
    WS("WonderSwan", "wonderswan", setOf("ws"), "Bandai - WonderSwan", raId = 53),
    WSC("WonderSwan Color", "wonderswancolor", setOf("wsc"), "Bandai - WonderSwan Color", raId = 53),
    PSX("PlayStation", "psx", setOf("pbp"), redump = "Sony - PlayStation", raId = 12, isDisc = true),
    PS2("PlayStation 2", "ps2", emptySet(), redump = "Sony - PlayStation 2", raId = 21, isDisc = true),
    PSP("PlayStation Portable", "psp", setOf("cso"), redump = "Sony - PlayStation Portable", raId = 41, isDisc = true),
    SATURN("Saturn", "saturn", emptySet(), redump = "Sega - Saturn", raId = 39, isDisc = true),
    SEGACD("Mega-CD / Sega CD", "segacd", emptySet(), redump = "Sega - Mega-CD - Sega CD", raId = 9, isDisc = true),
    DC("Dreamcast", "dreamcast", setOf("gdi", "cdi"), redump = "Sega - Dreamcast", raId = 40, isDisc = true),
    GC("GameCube", "gc", setOf("gcm", "rvz"), redump = "Nintendo - GameCube", raId = 16, isDisc = true),
    WII("Wii", "wii", setOf("wbfs"), redump = "Nintendo - Wii", isDisc = true),
    PCECD("PC Engine CD", "pcenginecd", emptySet(), redump = "NEC - PC Engine CD - TurboGrafx-CD", raId = 76, isDisc = true),
    SWITCH("Nintendo Switch", "switch", setOf("nsp", "nsz", "xci", "xcz"), sortOnly = true);

    val listName: String? get() = noIntro ?: redump

    companion object {
        /** Extensions that say "a game, console unknown until we look inside": cue/bin/iso/chd, archives. */
        val DISC_EXTS = setOf("cue", "bin", "iso", "chd", "img", "ccd", "m3u")
        val ARCHIVE_EXTS = setOf("zip", "7z")

        fun byExt(ext: String): Console? {
            val e = ext.lowercase()
            return entries.firstOrNull { e in it.exts }
        }

        fun byFolder(name: String): Console? {
            val n = name.lowercase().trim()
            return entries.firstOrNull { it.folder == n || it.label.lowercase() == n || it.name.lowercase() == n } ?: ALIASES[n]
        }

        private val ALIASES = mapOf(
            "genesis" to MD, "megadrive" to MD, "mega drive" to MD, "famicom" to NES, "sfc" to SNES, "superfamicom" to SNES,
            "ps1" to PSX, "playstation" to PSX, "gamecube" to GC, "ngc" to GC, "pce" to PCE, "tg16" to PCE,
            "sms" to SMS, "gg" to GG, "32x" to S32X, "lynx" to LYNX, "segasaturn" to SATURN, "megacd" to SEGACD,
        )

        // .md is shared with Markdown. Homebrew dumps may not carry the SEGA header.
        internal fun isGenesisDump(file: File): Boolean {
            val sample = readAt(file, 0L, 512) ?: return false
            if (sample[0] == 0xff.toByte() && sample[1] == 0xfe.toByte() ||
                sample[0] == 0xfe.toByte() && sample[1] == 0xff.toByte()) return false
            val binary = sample.count { (it.toInt() and 255) in 0..8 } >= 4
            val header = sample.copyOfRange(256, 260).contentEquals("SEGA".toByteArray())
            return binary || (header && sample.any { it == 0.toByte() })
        }

        /** Detects the console of a local file: by extension, then by looking at its header for ambiguous types. */
        fun detect(file: File): Console? {
            val ext = file.extension.lowercase()
            if (ext == "md" && !isGenesisDump(file)) return null
            byExt(ext)?.let { return it }
            return when (ext) {
                "bin" -> sniffBin(file)
                "iso", "img" -> sniffIso(file)
                "cue" -> sniffCue(file)
                else -> null
            }
        }

        /** A .bin is a Mega Drive ROM ("SEGA" at 0x100), an Atari 2600 ROM (small), or a disc track. */
        fun sniffBin(f: File): Console? {
            val h = readAt(f, 0x100, 16) ?: return null
            val s = String(h, Charsets.ISO_8859_1)
            if (s.startsWith("SEGA")) return if (s.contains("32X")) S32X else MD
            if (f.length() in 2048..32768 && f.length() % 2048 == 0L) return A2600
            return discFromSector(f)
        }

        fun sniffIso(f: File): Console? {
            readAt(f, 0x1C, 4)?.let { if (it.be32() == 0xC2339F3D.toInt()) return GC }
            readAt(f, 0x18, 4)?.let { if (it.be32() == 0x5D1C9EA3) return WII }
            readAt(f, 0x8000, 64)?.let { pvd ->
                val sys = String(pvd, 8, 32, Charsets.ISO_8859_1).trim()
                if (sys.startsWith("PSP GAME")) return PSP
                if (sys.startsWith("PLAYSTATION")) return if (f.length() > 1_000_000_000L) PS2 else PSX
            }
            readAt(f, 0, 16)?.let { if (String(it, Charsets.ISO_8859_1).startsWith("SEGA SEGASATURN")) return SATURN }
            readAt(f, 0, 16)?.let { if (String(it, Charsets.ISO_8859_1).startsWith("SEGADISCSYSTEM")) return SEGACD }
            return null
        }

        /** Raw 2352-byte sector images: system id after the sync + header. */
        private fun discFromSector(f: File): Console? {
            readAt(f, 0x10, 16)?.let { s ->
                val t = String(s, Charsets.ISO_8859_1)
                if (t.startsWith("SEGA SEGASATURN")) return SATURN
                if (t.startsWith("SEGADISCSYSTEM")) return SEGACD
            }
            readAt(f, 0x9318, 64)?.let { pvd -> // sector 16 of a MODE2/2352 track
                if (String(pvd, 8, 32, Charsets.ISO_8859_1).trim().startsWith("PLAYSTATION")) return PSX
            }
            readAt(f, 0x9310, 64)?.let { pvd -> // MODE1/2352
                if (String(pvd, 8, 32, Charsets.ISO_8859_1).trim().startsWith("PLAYSTATION")) return PSX
            }
            return null
        }

        private fun sniffCue(f: File): Console? {
            val first = CueSheet.files(f).firstOrNull() ?: return null
            val track = File(f.parentFile, first)
            return if (track.exists()) discFromSector(track) ?: sniffIso(track) else null
        }

        internal fun readAt(f: File, offset: Long, len: Int): ByteArray? = runCatching {
            if (f.length() < offset + len) return null
            RandomAccessFile(f, "r").use { raf ->
                raf.seek(offset)
                ByteArray(len).also { raf.readFully(it) }
            }
        }.getOrNull()

        private fun readAt(f: File, offset: Int, len: Int) = readAt(f, offset.toLong(), len)
    }
}

internal fun ByteArray.be32(at: Int = 0): Int =
    ((this[at].toInt() and 0xFF) shl 24) or ((this[at + 1].toInt() and 0xFF) shl 16) or
        ((this[at + 2].toInt() and 0xFF) shl 8) or (this[at + 3].toInt() and 0xFF)

/** Minimal CUE parsing: the FILE lines, in order. */
object CueSheet {
    private val FILE_LINE = Regex("^\\s*FILE\\s+\"?(.+?)\"?\\s+(BINARY|MOTOROLA|WAVE|MP3|AIFF)\\s*$", RegexOption.IGNORE_CASE)

    fun listed(cue: File): List<String> = runCatching {
        require(cue.length() <= 1048576 && !java.nio.file.Files.isSymbolicLink(cue.toPath()))
        files(cue.readText())
    }.getOrDefault(emptyList())

    fun resolveTrack(dir: File?, name: String): File? {
        if (dir == null || name.any { it in "/\\:\"\u0000" }) return null
        val file = File(dir, name)
        if (file.extension.lowercase() !in setOf("bin","iso","img","wav","wave","mp3","aiff","flac","raw","ogg")) return null
        return file.takeIf { it.isFile && !java.nio.file.Files.isSymbolicLink(it.toPath()) && it.canonicalFile.parentFile == dir.canonicalFile }
    }

    fun files(cue: File): List<String> = runCatching {
        require(cue.length() <= 1048576 && !java.nio.file.Files.isSymbolicLink(cue.toPath()))
        val text = cue.readText()
        files(text).also { names ->
            require(names.size == text.lineSequence().count { it.trimStart().startsWith("FILE", true) })
            require(names.all { resolveTrack(cue.parentFile, it) != null })
        }
    }.getOrDefault(emptyList())

    fun files(text: String): List<String> = text.lineSequence().mapNotNull { FILE_LINE.find(it)?.groupValues?.get(1) }.toList()

    /** Rewrites FILE names in a cue sheet ([renames] old name -> new name), keeping everything else. */
    fun rewrite(text: String, renames: Map<String, String>): String = text.lineSequence().joinToString("\n") { line ->
        val m = FILE_LINE.find(line) ?: return@joinToString line
        val old = m.groupValues[1]
        val new = renames[old] ?: return@joinToString line
        line.takeWhile { it.isWhitespace() } + "FILE \"$new\" " + m.groupValues[2]
    }
}
