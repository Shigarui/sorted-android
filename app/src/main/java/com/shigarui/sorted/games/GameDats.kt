package com.shigarui.sorted.games

import com.shigarui.sorted.AppLog
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** One ROM line of a No-Intro / Redump list. [romName] is the full official file name. */
data class DatRom(
    val gameName: String,
    val romName: String,
    val size: Long,
    val crc: String,
    val md5: String,
    val sha1: String,
    val region: String,
    val serial: String,
)

class DatIndex(val listName: String, val version: String, val roms: List<DatRom>) {
    private val bySizeCrc: Map<String, List<DatRom>> = roms.groupBy { "${it.size}:${it.crc}" }
    private val bySha1: Map<String, DatRom> = roms.filter { it.sha1.isNotEmpty() }.associateBy { it.sha1 }

    fun find(size: Long, crc: String): List<DatRom> = bySizeCrc["$size:${crc.uppercase()}"].orEmpty()
    fun findSha1(sha1: String): DatRom? = bySha1[sha1.uppercase()]

    /** Matches the full fingerprint first, then the header-less one. */
    fun match(h: RomHashes): DatRom? =
        (findSha1(h.sha1) ?: find(h.size, h.crc).firstOrNull())
            ?: h.headerless?.let { findSha1(it.sha1) ?: find(it.size, it.crc).firstOrNull() }
}

/**
 * No-Intro (cartridges) and Redump (discs) name lists, from libretro-database's copies on GitHub
 * (`metadat/no-intro`, `metadat/redump`). Downloaded only when a console's list is first needed, kept in
 * `files/gamedats/`, refreshed when older than [MAX_AGE_DAYS] days (if the network is there).
 */
class GameDats(private val dir: File) {
    private val http = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    private val loaded = ConcurrentHashMap<String, DatIndex>()

    private fun fileFor(console: Console) = File(dir, (console.listName ?: error("no list")) + ".dat")

    fun isDownloaded(console: Console) = console.listName != null && fileFor(console).exists()
    fun downloadedAt(console: Console): Long = if (isDownloaded(console)) fileFor(console).lastModified() else 0L

    fun url(console: Console): String {
        val kind = if (console.noIntro != null) "no-intro" else "redump"
        val name = URLEncoder.encode(console.listName, "UTF-8").replace("+", "%20")
        return "$BASE/$kind/$name.dat"
    }

    /** Returns the console's list, downloading it if missing (or stale and [refresh]). Blocking; call off the main thread. */
    @Synchronized
    fun get(console: Console, refresh: Boolean = false): DatIndex? {
        val name = console.listName ?: return null
        val f = fileFor(console)
        val stale = f.exists() && System.currentTimeMillis() - f.lastModified() > MAX_AGE_DAYS * 86_400_000L
        if (!f.exists() || (refresh && stale)) {
            try { download(console, f) } catch (e: Exception) {
                if (!f.exists()) throw IOException("Couldn't download the ${console.label} name list: ${e.message}", e)
                AppLog.w("GameDats", "Kept the old ${console.label} list: ${e.message}")
            }
            loaded.remove(name)
        }
        if (loaded.size >= 3 && !loaded.containsKey(name)) loaded.keys.firstOrNull()?.let { loaded.remove(it) }
        return loaded.getOrPut(name) { f.bufferedReader().useLines { parseLines(name, it) } }
    }

    private fun download(console: Console, f: File) {
        dir.mkdirs()
        val req = Request.Builder().url(url(console)).header("User-Agent", "Sorted-Android").build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            val tmp = File(f.path + ".tmp")
            resp.body!!.byteStream().use { inp -> tmp.outputStream().use { inp.copyTo(it) } }
            val text = tmp.bufferedReader().use { it.readLine().orEmpty() }
            if (!text.trimStart().startsWith("clrmamepro")) { tmp.delete(); throw IOException("Unexpected file") }
        java.nio.file.Files.move(tmp.toPath(), f.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        }
        AppLog.i("GameDats", "Downloaded ${console.listName} (${f.length() / 1024} KB)")
    }

    companion object {
        const val BASE = "https://raw.githubusercontent.com/libretro/libretro-database/master/metadat"
        const val MAX_AGE_DAYS = 60L

        private val GAME_START = Regex("^game\\s*\\(")
        private val FIELD = Regex("^(name|region|serial)\\s+\"(.*)\"\\s*$")
        private val ROM = Regex("^rom\\s*\\((.*)\\)\\s*$")
        private val ROM_FIELD = Regex("(name|size|crc|md5|sha1|serial)\\s+(\"[^\"]*\"|\\S+)")

        /** Parses a clrmamepro-format list (the subset libretro-database uses). */
        fun parse(listName: String, text: String): DatIndex = parseLines(listName, text.lineSequence())
        private fun parseLines(listName: String, lines: Sequence<String>): DatIndex {
            val roms = ArrayList<DatRom>()
            var version = ""
            var inGame = false
            var gName = ""; var region = ""; var serial = ""
            for (raw in lines) {
                val line = raw.trim()
                if (!inGame) {
                    if (GAME_START.containsMatchIn(line)) { inGame = true; gName = ""; region = ""; serial = "" }
                    else if (line.startsWith("version")) version = line.substringAfter('"').substringBefore('"')
                    continue
                }
                if (line == ")") { inGame = false; continue }
                FIELD.find(line)?.let { m ->
                    when (m.groupValues[1]) { "name" -> gName = m.groupValues[2]; "region" -> region = m.groupValues[2]; "serial" -> serial = m.groupValues[2] }
                    return@let
                }
                ROM.find(line)?.let { m ->
                    val f = HashMap<String, String>()
                    for (fm in ROM_FIELD.findAll(m.groupValues[1])) f.putIfAbsent(fm.groupValues[1], fm.groupValues[2].trim('"'))
                    val size = f["size"]?.toLongOrNull() ?: return@let
                    roms += DatRom(gName, f["name"].orEmpty(), size, f["crc"].orEmpty().uppercase(), f["md5"].orEmpty().uppercase(),
                        f["sha1"].orEmpty().uppercase(), region, f["serial"] ?: serial)
                }
            }
            return DatIndex(listName, version, roms)
        }
    }
}
