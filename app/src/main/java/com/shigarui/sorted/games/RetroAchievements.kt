package com.shigarui.sorted.games

import com.shigarui.sorted.AppLog
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Checks whether your exact version of a game has RetroAchievements, the way RetroArch does: each console has its
 * own hash (RetroAchievements' rc_hash rules, rewritten here). Cartridges, plus PlayStation, PlayStation 2, Saturn
 * and Sega CD discs (`.cue`/`.bin`/`.iso`, or inside a `.chd` read by [ChdFile], hashed by [DiscHash]); PSP, Dreamcast
 * and GameCube discs aren't checked yet. Game lists come from the RetroAchievements web API with your own
 * username + web API key (retroachievements.org/settings) and are kept 7 days in `files/ra/`.
 */
class RetroAchievements(private val dir: File, private val user: () -> String, private val key: () -> String) {
    data class RaGame(val id: Int, val title: String, val achievements: Int, val hashes: Set<String>)

    enum class Status(val label: String) {
        SUPPORTED("Has achievements"), OTHER_VERSION("Game has achievements, not this version"),
        NOT_ON_RA("No achievements"), NOT_CHECKED("Not checked"),
    }

    data class Result(val file: File, val console: Console?, val status: Status, val game: RaGame? = null, val detail: String = "") {
        val link: String? get() = game?.let { if (status == Status.OTHER_VERSION) "https://retroachievements.org/game/${it.id}/hashes" else "https://retroachievements.org/game/${it.id}" }
    }

    private val http = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(90, TimeUnit.SECONDS).build()
    /** Set per thread by [checkCancellable]; [fetch] polls it. Internal so tests can drive [fetch] directly. */
    internal val cancellation = ThreadLocal<() -> Boolean>()

    /** The web API host; tests point it at a local server. */
    internal var baseUrl = "https://retroachievements.org"

    suspend fun checkCancellable(dir: File, subfolders: Boolean, progress: (Int, Int, String) -> Unit,
                                 cancelled: () -> Boolean): List<Result> {
        cancellation.set(cancelled)
        return try { check(dir, subfolders, progress, cancelled) }
        finally { cancellation.remove() }
    }
    private val games = java.util.concurrent.ConcurrentHashMap<Int, List<RaGame>>()

    /** Where [check] gets a console's game list; tests swap it (org.json isn't available in JVM tests). */
    internal var listFor: (Int) -> List<RaGame> = { gamesFor(it) }

    val configured: Boolean get() = user().isNotBlank() && key().isNotBlank()

    /** The games (with achievements) of one RetroAchievements console, cached for 7 days. */
    fun gamesFor(raId: Int): List<RaGame> {
        games[raId]?.let { return it }
        val cache = File(dir, "$raId.json")
        val fresh = cache.exists() && System.currentTimeMillis() - cache.lastModified() < 7 * 86_400_000L
        // Only a list that parses is kept on disk, so one bad answer can't poison the cache for a week.
        val cached = if (cache.exists()) runCatching { parse(cache.readText()) }.getOrNull() else null
        if (fresh && cached != null) return cached.also { games[raId] = it }
        val list = try {
            val json = fetch(raId)
            parse(json).also { dir.mkdirs(); cache.writeText(json) }
        } catch (e: Exception) {
            AppLog.w("RA", "Console $raId list: ${e.javaClass.simpleName}: ${e.message}" + if (cached != null) " (using the old list)" else "")
            cached ?: throw IOException(listError(e), e)
        }
        return list.also { games[raId] = it }
    }

    private fun listError(e: Exception): String = when (e) {
        is IOException -> e.message ?: "Network error"
        is org.json.JSONException -> "RetroAchievements sent something unreadable (is the username/key right?)"
        else -> e.message ?: e.javaClass.simpleName
    }

    internal fun fetch(raId: Int): String {
        if (!configured) throw IOException("Add your RetroAchievements username and web API key in Settings")
        val url = "$baseUrl/API/API_GetGameList.php".toHttpUrl().newBuilder()
            .addQueryParameter("z", user()).addQueryParameter("y", key())
            .addQueryParameter("i", raId.toString()).addQueryParameter("h", "1").addQueryParameter("f", "1")
            .build()
        val call = http.newCall(Request.Builder().url(url).header("User-Agent", "Sorted-Android").build())
        val timer = cancellation.get()?.let { isCancelled ->
            java.util.Timer(true).also { t ->
                t.schedule(object : java.util.TimerTask() {
                    override fun run() { if (isCancelled()) call.cancel() }
                }, 250L, 250L)
            }
        }
        try {
            call.execute().use { r ->
            if (r.code == 401 || r.code == 403) throw IOException("RetroAchievements refused the key (check Settings)")
            if (!r.isSuccessful) throw IOException("RetroAchievements: HTTP ${r.code}")
            return r.body!!.string()
        }
        } finally { timer?.cancel() }
    }

    private fun parse(json: String): List<RaGame> {
        val arr = JSONArray(json)
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val h = o.optJSONArray("Hashes")
            RaGame(
                o.optInt("ID"), o.optString("Title"), o.optInt("NumAchievements"),
                if (h == null) emptySet() else (0 until h.length()).map { h.getString(it).lowercase() }.toSet(),
            )
        }
    }

    /** Checks the games in [dir] (and, with [subfolders], the folders inside it, where per-game folders keep their cue + bin). */
    fun check(dir: File, subfolders: Boolean = true, progress: (Int, Int, String) -> Unit = { _, _, _ -> }, cancelled: () -> Boolean = { false }): List<Result> {
        val files = GameDupes.gameFiles(dir, subfolders).sortedBy { it.path.lowercase() }
        if (files.isEmpty()) {
            val kids = dir.listFiles()
            AppLog.w("RA", "No games found in ${dir.name} (subfolders=$subfolders): " + when {
                kids == null -> "the folder can't be listed"
                kids.isEmpty() -> "the folder is empty"
                else -> "${kids.count { it.isDirectory }} folders, files like " + kids.filter { it.isFile }.map { it.extension.lowercase() }.distinct().take(8).joinToString(", ")
            })
        }
        val out = ArrayList<Result>()
        files.forEachIndexed { i, f ->
            if (cancelled()) return out
            progress(i, files.size, f.name)
            out += runCatching { checkOne(f) }.getOrElse {
                val why = it.message ?: it.javaClass.simpleName
                AppLog.w("RA", "${f.name}: $why")
                Result(f, null, Status.NOT_CHECKED, detail = why)
            }
        }
        val counts = out.groupingBy { it.status }.eachCount()
        AppLog.i("RA", "Checked ${out.size} in ${dir.name}: " + counts.entries.joinToString(", ") { "${it.value} ${it.key.name}" })
        return out
    }

    private fun checkOne(f: File): Result {
        if (f.extension.equals("chd", true)) return checkChd(f)
        if (f.extension.lowercase() in DISC_IMAGES) checkDisc(f)?.let { return it }
        val src = RomHash.source(f) ?: return Result(f, null, Status.NOT_CHECKED, detail = "Can't read")
        val console = if (src.innerName != null) Console.byExt(src.innerName.substringAfterLast('.', "")) else Console.detect(f)
        if (console == null) return Result(f, null, Status.NOT_CHECKED, detail = "Console not recognised")
        if (console.sortOnly) return Result(f, console, Status.NOT_CHECKED, detail = "${console.label} games aren't checked")
        if (console.isDisc || console.raId == 0) return Result(f, console, Status.NOT_CHECKED, detail = DISC_NOTE)
        if (src.size !in 1L..1073741824L) return Result(f, console, Status.NOT_CHECKED, detail = "Unknown or excessive size")
        val (stream, closer) = RomHash.open(src)
        val hash = try { stream.use { cartridgeHash(console, it, src.size) } } finally { closer?.close() }
        return match(f, console, hash)
    }

    /** PlayStation / PS2 / Saturn / Sega CD from a cue sheet, `.bin` or `.iso`; null when it's none of those (the cartridge checks then decide). */
    private fun checkDisc(f: File): Result? {
        val isCue = f.extension.equals("cue", true)
        val track = DiscImage.trackOf(f) ?: return Result(f, null, Status.NOT_CHECKED, detail = "The cue sheet's track file (${CueSheet.listed(f).firstOrNull() ?: "none listed"}) isn't next to it")
        // A cue sheet can only be a disc, so say why it failed; a bare .bin/.iso may still be a cartridge, so those fall through.
        val disc = DiscImage.open(track) ?: return if (isCue) Result(f, null, Status.NOT_CHECKED, detail = "Can't read the disc image ${track.name} (too small, or not 2048/2352-byte sectors)") else null
        disc.use {
            val h = DiscHash.hash(it) ?: return if (isCue) Result(f, null, Status.NOT_CHECKED, detail = "${track.name} isn't a PlayStation, PS2, Saturn or Sega CD data track") else null
            return match(f, h.console, h.hash)
        }
    }

    /** A disc inside a CHD: the same hashes as a cue/bin, read through the CHD. A CHD can't be a cartridge, so every failure says why. */
    private fun checkChd(f: File): Result {
        val disc = try { DiscImage.openChd(f) } catch (e: IOException) { return Result(f, null, Status.NOT_CHECKED, detail = e.message ?: "Can't read the CHD") }
        disc.use {
            val h = DiscHash.hash(it) ?: return Result(f, null, Status.NOT_CHECKED, detail = "${f.name} isn't a PlayStation, PS2, Saturn or Sega CD disc")
            return match(f, h.console, h.hash)
        }
    }

    private fun match(f: File, console: Console, hash: String): Result {
        val list = listFor(console.raId)
        list.firstOrNull { hash in it.hashes }?.let { return Result(f, console, Status.SUPPORTED, it, "${it.achievements} achievements") }
        val key = GameNames.key(f.nameWithoutExtension)
        val sameTitle = list.firstOrNull { GameNames.key(it.title) == key }
        return if (sameTitle != null) Result(f, console, Status.OTHER_VERSION, sameTitle, "Tap to see the versions it accepts")
        else Result(f, console, Status.NOT_ON_RA)
    }

    companion object {
        /** Bound memory independently of cartridge size. DS regions can appear in any order. */
        internal fun cartridgeHash(console: Console, input: java.io.InputStream, size: Long): String {
            val md = MessageDigest.getInstance("MD5")
            val data = java.io.DataInputStream(input.buffered())
            val buf = ByteArray(256 * 1024)
            val header = ByteArray(minOf(512L, size).toInt())
            data.readFully(header)
            if (console == Console.NDS) {
                if (header.size < 512) throw IOException("Not a DS ROM")
                val temp = File.createTempFile("sorted-ds-", ".tmp")
                try {
                    java.io.RandomAccessFile(temp, "rw").use { file ->
                        file.write(header)
                        while (file.filePointer < size) {
                            val n = minOf(size - file.filePointer, buf.size.toLong()).toInt()
                            data.readFully(buf, 0, n)
                            file.write(buf, 0, n)
                        }
                        md.update(header, 0, 0x160)
                        fun region(offset: Int, length: Int) {
                            if (offset < 0 || length < 0 || offset.toLong() + length > size) return
                            file.seek(offset.toLong())
                            var left = length
                            while (left > 0) {
                                val n = minOf(left, buf.size)
                                file.readFully(buf, 0, n)
                                md.update(buf, 0, n)
                                left -= n
                            }
                        }
                        for (p in listOf(0x20, 0x30)) region(RomTools.le32(header, p), RomTools.le32(header, p + 12))
                        val icon = RomTools.le32(header, 0x68)
                        if (icon > 0) region(icon, 0xA00)
                    }
                } finally { temp.delete() }
            } else {
                val smd = console == Console.MD && size > 512 && (size - 512) % 16384 == 0L &&
                    header[8] == 0xaa.toByte() && header[9] == 0xbb.toByte()
                val order = if (console == Console.N64) RomTools.n64Order(header) else null
                if (!smd) {
                    if (order != null) RomTools.normalize(header, header.size, order)
                    val skip = when {
                        console == Console.NES && startsWith(header, "NES\u001a") -> 16
                        console == Console.FDS && startsWith(header, "FDS\u001a") -> 16
                        console == Console.SNES && size % 8192 == 512L -> 512
                        console == Console.PCE && size % 131072 == 512L -> 512
                        console == Console.LYNX && startsWith(header, "LYNX\u0000") -> 64
                        console == Console.A7800 && size > 128 && String(header, 1, 9, Charsets.ISO_8859_1) == "ATARI7800" -> 128
                        else -> 0
                    }
                    md.update(header, skip, header.size - skip)
                }
                val decoded = if (smd) ByteArray(16384) else null
                var left = size - header.size
                while (left > 0) {
                    val n = minOf(left, buf.size.toLong()).toInt()
                    data.readFully(buf, 0, n)
                    if (order != null) RomTools.normalize(buf, n, order)
                    if (decoded != null) for (i in 0 until n step 16384) {
                        RomTools.decodeBlock(buf, i, decoded, 0)
                        md.update(decoded)
                    } else md.update(buf, 0, n)
                    left -= n
                }
            }
            if (data.read() != -1) throw IOException("Incorrect cartridge size")
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        private val DISC_IMAGES = setOf("cue", "bin", "iso", "img")
        private const val DISC_NOTE = "Only PlayStation, PS2, Saturn and Sega CD discs are checked"

        /** MD5 the way RetroAchievements hashes each cartridge console (headers that dumps vary on are skipped). */
        fun raHash(console: Console, rom: ByteArray): String {
            val data: ByteArray = when (console) {
                Console.NES -> if (startsWith(rom, "NES\u001A")) rom.copyOfRange(16, rom.size) else rom
                Console.FDS -> if (startsWith(rom, "FDS\u001A")) rom.copyOfRange(16, rom.size) else rom
                Console.SNES -> if (rom.size % 8192 == 512) rom.copyOfRange(512, rom.size) else rom
                Console.PCE -> if (rom.size % 131072 == 512) rom.copyOfRange(512, rom.size) else rom
                Console.LYNX -> if (startsWith(rom, "LYNX\u0000")) rom.copyOfRange(64, rom.size) else rom
                Console.A7800 -> if (rom.size > 128 && String(rom, 1, 9, Charsets.ISO_8859_1) == "ATARI7800") rom.copyOfRange(128, rom.size) else rom
                Console.N64 -> RomTools.toZ64(rom.copyOf())
                Console.NDS -> return ndsHash(rom)
                Console.MD -> if (RomTools.isSmd(rom)) RomTools.smdToMd(rom) else rom
                else -> rom
            }
            return md5(data)
        }

        /** DS: header (0x160 bytes), ARM9 and ARM7 code, and the icon/title block, as rc_hash does. */
        fun ndsHash(rom: ByteArray): String {
            if (rom.size < 0x200) throw IOException("Not a DS ROM")
            val md = MessageDigest.getInstance("MD5")
            md.update(rom, 0, 0x160)
            fun part(offAt: Int, sizeAt: Int) {
                val off = RomTools.le32(rom, offAt); val size = RomTools.le32(rom, sizeAt)
                if (off >= 0 && size >= 0 && off.toLong() + size <= rom.size) md.update(rom, off, size)
            }
            part(0x20, 0x2C)
            part(0x30, 0x3C)
            val icon = RomTools.le32(rom, 0x68)
            if (icon > 0 && icon.toLong() + 0xA00 <= rom.size) md.update(rom, icon, 0xA00)
            return md.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        }

        private fun startsWith(b: ByteArray, s: String) = b.size >= s.length && s.indices.all { b[it] == s[it].code.toByte() }

        fun md5(b: ByteArray): String = MessageDigest.getInstance("MD5").digest(b).joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }
}
