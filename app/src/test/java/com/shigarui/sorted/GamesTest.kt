package com.shigarui.sorted

import com.shigarui.sorted.games.Console
import com.shigarui.sorted.games.CueSheet
import com.shigarui.sorted.games.GameCollection
import com.shigarui.sorted.games.GameCompress
import com.shigarui.sorted.games.GameDats
import com.shigarui.sorted.games.GameDupes
import com.shigarui.sorted.games.GameNames
import com.shigarui.sorted.games.GameRename
import com.shigarui.sorted.games.RetroAchievements
import com.shigarui.sorted.games.RomHash
import com.shigarui.sorted.games.RomTools
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertThrows
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipFile

class GamesTest {
    private fun paddedDs(pad: Int = 255, signature: Boolean = false): ByteArray {
        val used = 262144
        val bytes = ByteArray(524288) { pad.toByte() }
        bytes.fill(0, 0, used)
        bytes[0x82] = 4
        val crc = RomTools.crc16(bytes, 0, 0x15e)
        bytes[0x15e] = crc.toByte()
        bytes[0x15f] = (crc shr 8).toByte()
        if (signature) { bytes[used] = 97; bytes[used + 1] = 99 }
        return bytes
    }

    @Test fun batchTrimsReviewedFilesAndPreservesOriginals() {
        val dir = tmp.newFolder("batch")
        for (pad in listOf(0, 255)) {
            val data = paddedDs(pad, signature = pad == 255)
            val file = File(dir, "$pad.NDS").apply { writeBytes(data) }
            val plan = requireNotNull(RomTools.previewTrim(file))
            val expected = 262144 + if (pad == 255) 136 else 0
            assertEquals((data.size - expected).toLong(), plan.reduction)
            val backup = File(dir, file.name + ".untrimmed")
            RomTools.trimReviewed(plan, {}) { java.nio.file.Files.move(it.toPath(), backup.toPath()) }
            assertTrue(data.contentEquals(backup.readBytes()))
            assertTrue(data.copyOf(expected).contentEquals(file.readBytes()))
            assertNull(RomTools.previewTrim(file))
        }
    }

    @Test fun batchRejectsDamagedChangedOrNonPaddingData() {
        val dir = tmp.newFolder("unchanged")
        val file = File(dir, "extended.dsi")
        file.writeBytes(paddedDs().also { it[1] = 1 })
        assertNull(RomTools.previewTrim(file))
        val data = paddedDs().also { it[it.lastIndex] = 42 }
        file.writeBytes(data)
        val plan = requireNotNull(RomTools.previewTrim(file))
        assertThrows(java.io.IOException::class.java) { RomTools.trimReviewed(plan, {}) { error("Unexpected replacement") } }
        assertTrue(file.readBytes().contentEquals(data))
        file.appendBytes(byteArrayOf(1))
        assertThrows(java.io.IOException::class.java) { RomTools.trimReviewed(plan, {}) { error("Unexpected replacement") } }
        assertEquals(1, dir.listFiles()!!.size)
        assertNull(RomTools.previewTrim(File(dir, "game.gba").apply { writeBytes(paddedDs()) }))
    }

    @Test fun batchCancellationAndBackupConflictKeepTheSource() {
        val dir = tmp.newFolder("stop")
        val file = File(dir, "game.nds").apply { writeBytes(paddedDs()) }
        val plan = requireNotNull(RomTools.previewTrim(file))
        var checks = 0
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            RomTools.trimReviewed(plan, { if (++checks == 5) throw java.util.concurrent.CancellationException() }) { error("Unexpected replacement") }
        }
        assertEquals(1, dir.listFiles()!!.size)
        val old = File(dir, "game.nds.untrimmed").apply { writeText("previous") }
        assertThrows(java.nio.file.FileAlreadyExistsException::class.java) {
            RomTools.trimReviewed(plan, {}) { java.nio.file.Files.move(it.toPath(), old.toPath()) }
        }
        assertTrue(paddedDs().contentEquals(file.readBytes()))
        assertEquals("previous", old.readText())
        assertEquals(2, dir.listFiles()!!.size)
    }

    @Test fun streamN64BothOrdersAcrossChunks() {
        for (word in listOf(2, 4)) {
            val data = ByteArray(262148) { (it * 31).toByte() }
            byteArrayOf(0x80.toByte(), 0x37, 0x12, 0x40).copyInto(data)
            val swapped = data.clone()
            for (i in swapped.indices step word) swapped.reverse(i, i + word)
            val src = File.createTempFile("order", if (word == 2) ".v64" else ".n64")
            val dst = File(src.parentFile, src.nameWithoutExtension + ".z64")
            try {
                src.writeBytes(swapped)
                assertEquals(RomTools.checkN64(swapped), RomTools.checkHeader(src))
                assertEquals(dst, RomTools.apply(src, RomTools.Fix.N64_TO_Z64))
                assertTrue(data.contentEquals(dst.readBytes()))
            } finally { src.delete(); dst.delete() }
        }
    }

    @Test fun streamSmdIncludesLastBlockAndChecksDecodedData() {
        val data = ByteArray(512 + 17 * 16384) { (it * 13 + it / 8192).toByte() }
        data[8] = 0xaa.toByte()
        data[9] = 0xbb.toByte()
        val expected = RomTools.smdToMd(data)
        val src = File.createTempFile("interleaved", ".smd")
        val dst = File(src.parentFile, src.nameWithoutExtension + ".md")
        try {
            src.writeBytes(data)
            assertEquals(RomTools.checkMd(expected), RomTools.checkHeader(src))
            RomTools.apply(src, RomTools.Fix.SMD_TO_MD)
            assertTrue(expected.contentEquals(dst.readBytes()))
            assertEquals(RomTools.checkMd(expected), RomTools.checkHeader(dst))
        } finally { src.delete(); dst.delete() }
    }

    @Test fun copierHeaderScanAndStripAcrossChunks() {
        val data = ByteArray(384 * 1024) { (it / 257).toByte() }
        byteArrayOf(-1, -1, 0, 0).copyInto(data, 0x7fdc)
        val src = File.createTempFile("copier", ".smc")
        try {
            src.writeBytes(ByteArray(512) + data)
            assertEquals(RomTools.checkSnes(data), RomTools.checkHeader(src))
            RomTools.apply(src, RomTools.Fix.STRIP_COPIER)
            assertTrue(data.contentEquals(src.readBytes()))
            assertEquals(RomTools.checkSnes(data), RomTools.checkHeader(src))
        } finally { src.delete() }
    }

    @Test fun rejectMisalignedConversionsBeforeReplacingSource() {
        for ((ext, fix) in listOf("v64" to RomTools.Fix.N64_TO_Z64, "smd" to RomTools.Fix.SMD_TO_MD,
            "smc" to RomTools.Fix.STRIP_COPIER)) {
            val src = File.createTempFile("truncated", ".$ext")
            val data = ByteArray(131073)
            byteArrayOf(0x37, 0x80.toByte(), 0x40, 0x12).copyInto(data)
            try {
                src.writeBytes(data)
                assertTrue(runCatching { RomTools.apply(src, fix) }.exceptionOrNull() is java.io.IOException)
                assertTrue(data.contentEquals(src.readBytes()))
            } finally { src.delete() }
        }
    }

    @Test fun trimDsStreamsAcrossChunksAndPreservesSignature() {
        val file = File.createTempFile("trim", ".nds")
        try {
            val used = 262151
            val data = ByteArray(used + 2048) { if (it < used) it.toByte() else 0 }
            java.nio.ByteBuffer.wrap(data).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(0x80, used)
            val crc = RomTools.crc16(data, 0, 0x15e)
            data[0x15e] = crc.toByte()
            data[0x15f] = (crc shr 8).toByte()
            for (signed in listOf(false, true)) {
                if (signed) { data[used] = 97; data[used + 1] = 99 }
                file.writeBytes(data)
                RomTools.apply(file, RomTools.Fix.TRIM_NDS)
                assertTrue(data.copyOf(if (signed) used + 136 else used).contentEquals(file.readBytes()))
            }
        } finally { file.delete() }
    }

    @Test fun badDsHeaderKeepsOriginalAndRecoveryFile() {
        val file = File.createTempFile("badtrim", ".nds")
        val recovery = File(file.parentFile, ".${file.name}.sorted-tmp")
        try {
            val data = ByteArray(4096)
            file.writeBytes(data)
            for (existing in listOf(false, true)) {
                if (existing) recovery.writeText("keep")
                val result = runCatching { RomTools.apply(file, RomTools.Fix.TRIM_NDS) }
                assertTrue(result.exceptionOrNull() is java.io.IOException)
                assertTrue(file.readBytes().contentEquals(data))
                if (existing) assertEquals("keep", recovery.readText()) else assertFalse(recovery.exists())
            }
        } finally { file.delete(); recovery.delete() }
    }

    @get:Rule val tmp = TemporaryFolder()

    private val rom = ByteArray(16384) { (it * 7 + 3).toByte() }
    private val header = byteArrayOf(0x4E, 0x45, 0x53, 0x1A) + ByteArray(12)
    private val headered = header + rom

    private fun datFor(): String {
        val h = RomHash.hashStream(headered.inputStream(), 16)
        val u = h.headerless!!
        return """
clrmamepro (
	name "Nintendo - Nintendo Entertainment System"
	version "2026.11.14"
)

game (
	name "Test Quest (USA)"
	region "USA"
	rom ( name "Test Quest (USA).nes" size ${h.size} crc ${h.crc} md5 ${h.md5} sha1 ${h.sha1} )
)
game (
	name "Test Quest (USA)"
	region "USA"
	rom ( name "Test Quest (USA).unh" size ${u.size} crc ${u.crc} md5 ${u.md5} sha1 ${u.sha1} )
)
"""
    }

    @Test fun datParseAndMatchWithAndWithoutHeader() {
        val idx = GameDats.parse("nes", datFor())
        assertEquals("2026.11.14", idx.version)
        assertEquals(2, idx.roms.size)
        assertEquals("Test Quest (USA).nes", idx.match(RomHash.hashStream(headered.inputStream(), 16))!!.romName)
        // Headerless dump (or a different header) still matches through the .unh line
        val other = byteArrayOf(0x4E, 0x45, 0x53, 0x1A, 9, 9) + ByteArray(10) + rom
        assertEquals("Test Quest (USA).unh", idx.match(RomHash.hashStream(other.inputStream(), 16))!!.romName)
        assertNull(idx.match(RomHash.hashStream(ByteArray(100).inputStream(), 16)))
    }

    @Test fun renamePlanAndApplyWithSidecarsAndPlaylist() {
        val datDir = tmp.newFolder("dats")
        File(datDir, "Nintendo - Nintendo Entertainment System.dat").writeText(datFor())
        val dats = GameDats(datDir)
        val games = tmp.newFolder("nes")
        File(games, "tq.nes").writeBytes(headered)
        File(games, "tq.srm").writeText("save")
        File(games, "tq.state1").writeText("state")
        File(games, "list.m3u").writeText("tq.nes\n")
        File(games, "notes.txt").writeText("x")
        val ra = tmp.newFolder("RetroArch")
        File(ra, "states/FCEUmm").mkdirs()
        File(ra, "states/FCEUmm/tq.state").writeText("s")

        val plan = GameRename.plan(games, dats, ra)
        val item = plan.single { it.file.name == "tq.nes" }
        assertEquals(GameRename.Status.RENAME, item.status)
        assertEquals("Test Quest (USA).nes", item.newName)
        assertEquals(3, item.sidecars.size)
        assertTrue(plan.none { it.file.name.endsWith(".srm") || it.file.name.endsWith(".txt") })

        val res = GameRename.apply(plan)
        assertEquals(1, res.renamed)
        assertTrue(File(games, "Test Quest (USA).nes").exists())
        assertTrue(File(games, "Test Quest (USA).srm").exists())
        assertTrue(File(games, "Test Quest (USA).state1").exists())
        assertTrue(File(ra, "states/FCEUmm/Test Quest (USA).state").exists())
        assertEquals("Test Quest (USA).nes", File(games, "list.m3u").readText().trim())
        // Second pass: already named
        assertEquals(GameRename.Status.SAME, GameRename.plan(games, dats, ra).single { it.file.name.endsWith(".nes") }.status)
    }

    @Test fun renameNeverOverwrites() {
        val datDir = tmp.newFolder("dats")
        File(datDir, "Nintendo - Nintendo Entertainment System.dat").writeText(datFor())
        val games = tmp.newFolder("nes")
        File(games, "a.nes").writeBytes(headered)
        File(games, "Test Quest (USA).nes").writeText("something else")
        val item = GameRename.plan(games, GameDats(datDir), null).single { it.file.name == "a.nes" }
        assertEquals(GameRename.Status.TAKEN, item.status)
    }

    @Test fun cueTracksAndRewrite() {
        assertEquals(listOf("a.bin" to "Game.bin"), GameRename.trackNames("Game", listOf("a.bin")))
        assertEquals("Game (Track 2).bin", GameRename.trackNames("Game", listOf("1.bin", "2.bin"))[1].second)
        assertEquals("Game (Track 10).bin", GameRename.trackNames("Game", (1..10).map { "$it.bin" })[9].second)
        assertEquals("Game (Track 01).bin", GameRename.trackNames("Game", (1..10).map { "$it.bin" })[0].second)
        val cue = "FILE \"old 1.bin\" BINARY\n  TRACK 01 MODE2/2352\nFILE \"old 2.bin\" BINARY\n  TRACK 02 AUDIO"
        assertEquals(listOf("old 1.bin", "old 2.bin"), CueSheet.files(cue))
        val rewritten = CueSheet.rewrite(cue, mapOf("old 1.bin" to "New (Track 1).bin"))
        assertEquals(listOf("New (Track 1).bin", "old 2.bin"), CueSheet.files(rewritten))
    }

    @Test fun namesRegionsAndKeeper() {
        assertEquals("Super Mario World", GameNames.title("Super Mario World (USA) (Rev 1)"))
        assertEquals(listOf("usa", "europe"), GameNames.regions("Sonic (USA, Europe)"))
        assertEquals(2, GameNames.revision("X (USA) (Rev 2)"))
        assertTrue(GameNames.isBad("X (USA) (Beta)"))
        assertTrue(GameNames.isBad("X (USA) [b1]"))
        assertEquals("legend of zelda", GameNames.key("Legend of Zelda, The (USA)"))
        val pref = listOf("USA", "World", "Europe", "Japan")
        assertEquals("Sonic (USA) (Rev 1)", GameNames.pickKeeper(listOf("Sonic (Japan)", "Sonic (USA)", "Sonic (USA) (Rev 1)", "Sonic (USA) (Beta)"), pref))
        assertEquals("Mother (Japan)", GameNames.pickKeeper(listOf("Mother (Japan)", "Mother (Japan) (Proto)"), pref))
    }

    @Test fun duplicatesAndOneGameOneRom() {
        val d = tmp.newFolder("snes")
        File(d, "Game (USA).sfc").writeBytes(rom)
        File(d, "copy.sfc").writeBytes(rom)
        File(d, "Game (Europe).sfc").writeBytes(ByteArray(10))
        File(d, "game.gba").writeBytes(ByteArray(20)) // same title, other console: never grouped
        File(d, "Epic (USA) (Disc 1).cue").writeText("FILE \"x.bin\" BINARY")
        File(d, "Epic (USA) (Disc 2).cue").writeText("FILE \"y.bin\" BINARY")
        val files = GameDupes.gameFiles(d, false)
        val exact = GameDupes.exactDuplicates(files)
        assertEquals(1, exact.size)
        assertEquals("Game (USA).sfc", exact[0].keep.name) // the properly named copy stays
        assertEquals("copy.sfc", exact[0].remove.single().name)
        val g = GameDupes.oneGameOneRom(files, listOf("USA", "Europe"), exact.flatMap { it.remove }.toSet())
        assertEquals(1, g.size) // discs 1 and 2 are kept apart
        assertEquals("Game (USA).sfc", g[0].keep.name)
        assertEquals("Game (Europe).sfc", g[0].remove.single().name)
    }

    @Test fun cartridgeBatchExcludesDiscsDocumentsAndExistingArchives() {
        val dir = tmp.newFolder("cartridges")
        val names = listOf("A.GB", "A.gba", "B.nds", "C.sfc", "D.iso", "E.chd", "F.cue", "F.bin",
            "G.cdi", "H.gcm", "I.pbp", "J.7z", "K.md", "C.zip", "Z.gen")
        names.forEach { File(dir, it).writeText("sample") }
        File(dir, "Sega.md").writeBytes(ByteArray(256) + "SEGA".toByteArray() + ByteArray(252))
        File(dir, "UTF16.md").writeText("Markdown ".repeat(100), Charsets.UTF_16)
        File(dir, "Notes.md").writeText(" ".repeat(256) + "SEGA" + " games".repeat(100))
        val scanned = com.shigarui.sorted.games.GameDupes.gameFiles(dir, false)
        assertTrue(scanned.any { it.name == "Sega.md" })
        assertFalse(scanned.any { it.name == "K.md" })
        val files = dir.listFiles()!!.toList()
        val zip = GameCompress.Format.ZIP
        val jobs = GameCompress.cartridgeJobs(files, zip)
        assertEquals(setOf("A.GB.zip", "A.gba.zip", "B.zip", "Z.zip", "Sega.zip"),
            jobs.map { GameCompress.targetFor(it, zip).name }.toSet())
        jobs.forEach { GameCompress.compress(it, zip) }
        assertTrue(files.all { it.exists() })
        assertTrue(GameCompress.cartridgeJobs(files, zip).isEmpty())
        assertEquals("sample", File(dir, "C.zip").readText())
    }

    @Test fun compressZipVerifiesAndNeverOverwrites() {
        val d = tmp.newFolder("gb")
        File(d, "Game.gb").writeBytes(rom)
        File(d, "Disc.cue").writeText("FILE \"Disc.bin\" BINARY\n")
        File(d, "Disc.bin").writeBytes(ByteArray(5000) { 1 })
        val jobs = GameCompress.plan(d)
        assertEquals(2, jobs.size)
        assertEquals(2, jobs.single { it.main.name == "Disc.cue" }.members.size)
        jobs.forEach { GameCompress.compress(it, GameCompress.Format.ZIP) }
        ZipFile(File(d, "Disc.zip")).use { z -> assertEquals(setOf("Disc.cue", "Disc.bin"), z.entries().toList().map { it.name }.toSet()) }
        assertTrue(File(d, "Game.gb").exists()) // originals stay unless asked
        assertTrue(runCatching { GameCompress.compress(jobs[0], GameCompress.Format.ZIP) }.isFailure)
        assertTrue(d.listFiles()!!.none { it.name.endsWith(".sorted-tmp") })
    }

    @Test fun romFixups() {
        val z64 = ByteArray(0x200) { it.toByte() }.also { it[0] = 0x80.toByte(); it[1] = 0x37; it[2] = 0x12; it[3] = 0x40 }
        val v64 = z64.copyOf().also { RomTools.toZ64(it) } // z64 is left alone
        assertTrue(v64.contentEquals(z64))
        val swapped = ByteArray(z64.size) { i -> z64[i xor 1] }
        assertEquals(RomTools.N64Order.V64, RomTools.n64Order(swapped))
        assertTrue(RomTools.toZ64(swapped).contentEquals(z64))
        val little = ByteArray(z64.size) { i -> z64[(i and 3.inv()) + (3 - (i and 3))] }
        assertEquals(RomTools.N64Order.N64, RomTools.n64Order(little))
        assertTrue(RomTools.toZ64(little).contentEquals(z64))

        // SMD: build an interleaved dump from a known MD image and convert it back
        val md = ByteArray(16384) { (it * 13).toByte() }
        val smd = ByteArray(512 + 16384).also { it[8] = 0xAA.toByte(); it[9] = 0xBB.toByte() }
        for (i in 0 until 8192) { smd[512 + i] = md[i * 2 + 1]; smd[512 + 8192 + i] = md[i * 2] }
        assertTrue(RomTools.isSmd(smd))
        assertTrue(RomTools.smdToMd(smd).contentEquals(md))

        assertTrue(RomTools.hasCopierHeader(512 + 1024L * 512))
        assertFalse(RomTools.hasCopierHeader(1024L * 512))
        assertEquals(0x4B37, RomTools.crc16("123456789".toByteArray(), 0, 9)) // CRC-16/MODBUS check value
    }

    @Test fun headerChecksums() {
        // SNES LoROM: write a header whose checksum matches the data
        val snes = ByteArray(0x8000) { (it % 251).toByte() }
        fun putSnes(sum: Int) { snes[0x7FDC] = ((sum xor 0xFFFF) and 0xFF).toByte(); snes[0x7FDD] = ((sum xor 0xFFFF) shr 8).toByte(); snes[0x7FDE] = (sum and 0xFF).toByte(); snes[0x7FDF] = (sum shr 8).toByte() }
        putSnes(0); putSnes(RomTools.snesChecksum(snes))
        assertEquals(true, RomTools.checkSnes(snes).ok) // the 4 header bytes always add up to 0x1FE, so this is stable
        snes[0x100] = (snes[0x100] + 1).toByte()
        assertEquals(false, RomTools.checkSnes(snes).ok)

        val md = ByteArray(0x400) { (it * 3).toByte() }
        val s = RomTools.mdChecksum(md); md[0x18E] = (s shr 8).toByte(); md[0x18F] = s.toByte()
        assertEquals(true, RomTools.checkMd(md).ok)

        val nds = ByteArray(0x200) { (it * 5).toByte() }
        val c = RomTools.crc16(nds, 0, 0x15E); nds[0x15E] = c.toByte(); nds[0x15F] = (c shr 8).toByte()
        assertEquals(true, RomTools.checkNds(nds).ok)
    }

    @Test fun retroAchievementsHashes() {
        val plain = RetroAchievements.md5(rom)
        assertEquals(plain, RetroAchievements.raHash(Console.NES, headered)) // iNES header skipped
        assertEquals(plain, RetroAchievements.raHash(Console.NES, rom))
        assertEquals(plain, RetroAchievements.raHash(Console.SNES, ByteArray(512) + rom)) // copier header skipped
        assertEquals(plain, RetroAchievements.raHash(Console.GBA, rom))
    }

    @Test fun consoleDetection() {
        val d = tmp.newFolder("x")
        val md = File(d, "sonic.bin").apply { writeBytes(ByteArray(0x200).also { "SEGA MEGA DRIVE".toByteArray().copyInto(it, 0x100) }) }
        assertEquals(Console.MD, Console.detect(md))
        assertEquals(Console.SNES, Console.detect(File(d, "a.sfc").apply { writeBytes(rom) }))
        assertEquals(Console.MD, Console.byFolder("genesis"))
        assertEquals(Console.PSX, Console.byFolder("psx"))
        assertNull(Console.detect(File(d, "readme.txt").apply { writeText("hi") }))
    }

    @Test fun collectionReport() {
        val root = tmp.newFolder("ROMs")
        File(root, "snes").mkdirs(); File(root, "megadrive").mkdirs()
        File(root, "snes/Aladdin (USA).sfc").writeBytes(rom)
        File(root, "snes/Aladdin (Europe).sfc").writeBytes(rom)
        File(root, "megadrive/Aladdin (USA).md").writeBytes(rom)
        File(root, "megadrive/Sonic & Knuckles (World).md").writeBytes(rom)
        java.util.zip.ZipOutputStream(File(root, "Loose (USA).zip").outputStream()).use { z -> z.putNextEntry(java.util.zip.ZipEntry("Loose (USA).gba")); z.write(rom); z.closeEntry() }
        val rep = GameCollection.scan(root)
        assertEquals(5, rep.games.size)
        assertEquals("Game Boy Advance", rep.games.single { it.file == "Loose (USA).zip" }.console)
        assertEquals(listOf("Mega Drive / Genesis", "Super Nintendo"), rep.multi["aladdin"])
        val html = GameCollection.html(rep, "ROMs")
        assertTrue(html.contains("Sonic &amp; Knuckles"))
        assertTrue(html.contains("Also on: Mega Drive / Genesis"))
        assertNotNull(rep.consoles.firstOrNull { it.first == "Super Nintendo" && it.second == 1 })
    }

    @Test fun sortGamesRuleMatchesGamesOnly() {
        val d = tmp.newFolder("Download")
        val p = d.absolutePath.replace('\\', '/')
        fun entry(f: File) = com.shigarui.sorted.storage.FileEntry(com.shigarui.sorted.data.StorageType.LOCAL, f.absolutePath.replace('\\', '/'), f.name, false, f.length(), f.lastModified())
        val rule = com.shigarui.sorted.data.SortRuleEntity(name = "g", sourcePath = p, matchPattern = "*",
            action = com.shigarui.sorted.data.RuleAction.SORT_GAMES.name, destPath = "$p/ROMs")
        val game = File(d, "Game (USA).gba").apply { writeBytes(rom) }
        val pdf = File(d, "doc.pdf").apply { writeText("x") }
        val cue = File(d, "Disc.cue").apply { writeText("FILE \"Disc.bin\" BINARY\n") }
        val track = File(d, "Disc.bin").apply { writeBytes(ByteArray(4096)) }
        assertTrue(com.shigarui.sorted.rules.RuleMatcher.matches(entry(game), rule))
        assertFalse(com.shigarui.sorted.rules.RuleMatcher.matches(entry(pdf), rule))
        assertFalse(com.shigarui.sorted.rules.RuleMatcher.matches(entry(track), rule)) // moves with its cue
        assertEquals(Console.GBA, com.shigarui.sorted.games.GameSort.consoleFor(entry(game)))
        assertEquals(1, com.shigarui.sorted.games.GameSort.companions(entry(cue)).size)
        assertEquals("$p/ROMs/gba", com.shigarui.sorted.games.GameSort.destFolder("$p/ROMs", Console.GBA))
    }

    @Test fun sortGamesMovesMatchingSrmSavesWithTheirGames() = kotlinx.coroutines.runBlocking {
        val d = tmp.newFolder("Incoming")
        val roms = tmp.newFolder("ROMs")
        val p = d.absolutePath.replace('\\', '/')
        val destRoot = roms.absolutePath.replace('\\', '/')
        val game = File(d, "Minish Cap (USA).gba").apply { writeBytes(rom) }
        val save = File(d, "Minish Cap (USA).srm").apply { writeText("save-data") }
        val otherSave = File(d, "Other Game (USA).srm").apply { writeText("other-save") }

        fun entry(f: File) = com.shigarui.sorted.storage.FileEntry(
            com.shigarui.sorted.data.StorageType.LOCAL, f.absolutePath.replace('\\', '/'), f.name, false, f.length(), f.lastModified(),
        )
        // saves() finds only the matching .srm and leaves companions() unchanged (cue tracks only)
        assertEquals(listOf(save.name), com.shigarui.sorted.games.GameSort.saves(entry(game)).map { it.name })
        assertTrue(com.shigarui.sorted.games.GameSort.companions(entry(game)).isEmpty())

        val rule = com.shigarui.sorted.data.SortRuleEntity(
            id = "sort1", name = "Sort games", sourcePath = p, matchPattern = "*",
            action = com.shigarui.sorted.data.RuleAction.SORT_GAMES.name, destPath = destRoot,
        )
        val backend = object : com.shigarui.sorted.storage.StorageBackend {
            override suspend fun list(storage: com.shigarui.sorted.data.StorageType, path: String, includeSubfolders: Boolean) =
                File(path).listFiles()?.map { entry(it) }.orEmpty()
            override suspend fun transferFile(
                srcType: com.shigarui.sorted.data.StorageType, srcPath: String,
                destType: com.shigarui.sorted.data.StorageType, destDirPath: String,
                action: com.shigarui.sorted.data.RuleAction, conflict: com.shigarui.sorted.data.ConflictPolicy,
            ): com.shigarui.sorted.storage.TransferOutcome {
                val src = File(srcPath)
                val outDir = File(destDirPath).apply { mkdirs() }
                val dst = File(outDir, src.name)
                check(src.renameTo(dst))
                return com.shigarui.sorted.storage.TransferOutcome.Completed(dst.absolutePath.replace('\\', '/'))
            }
            override suspend fun deleteEntry(entry: com.shigarui.sorted.storage.FileEntry): String? = null
            override suspend fun extractArchive(archive: com.shigarui.sorted.storage.FileEntry, destDir: String, overwrite: Boolean) =
                com.shigarui.sorted.storage.TransferOutcome.Skipped("unused")
        }
        val sink = object : com.shigarui.sorted.rules.ExecutionSink {
            override suspend fun getRules() = listOf(rule)
            override suspend fun getFolderConfigs() = emptyList<com.shigarui.sorted.data.FolderSortConfigEntity>()
            override suspend fun logAudit(entry: com.shigarui.sorted.data.AuditLogEntity) {}
            override suspend fun recordRuleRun(ruleId: String, movedDelta: Int) {}
            override suspend fun enqueueFailure(item: com.shigarui.sorted.data.FailedTransferEntity) {}
            override suspend fun getPendingFailures() = emptyList<com.shigarui.sorted.data.FailedTransferEntity>()
            override suspend fun resolveFailure(id: String) {}
            override suspend fun pruneOldAuditLogs() {}
        }
        val exec = com.shigarui.sorted.rules.RuleExecutor(backend, sink)
        val summary = exec.runAll()
        assertEquals(1, summary.movedCount)
        assertTrue(File(roms, "gba/Minish Cap (USA).gba").exists())
        assertTrue(File(roms, "gba/Minish Cap (USA).srm").exists())
        assertFalse(save.exists())
        assertTrue(otherSave.exists())
        assertFalse(File(roms, "gba/Other Game (USA).srm").exists())
    }

    @Test fun romHacksAreNeverOfferedForRemoval() {
        val d = tmp.newFolder("snes")
        val names = listOf(
            "Super Mario World (USA)", "Super Mario World (Europe)",
            "Super Mario World (USA) (Hack)", "Super Mario World (USA) [h1]", "Super Mario World (USA) (Kaizo)",
            "Super Mario World - Return to Dinosaur Land (Hack)", "Super Mario World (Japan) [T+Eng]",
            "Super Mario World (USA) (Randomizer)", "Super Mario World (USA) (Patched)",
            "Super Mario World (USA) (MyCustomHack v2)",
        )
        names.forEachIndexed { i, n -> File(d, "$n.sfc").writeBytes(ByteArray(100 + i)) }
        val groups = GameDupes.oneGameOneRom(GameDupes.gameFiles(d, false), listOf("USA", "Europe"))
        val removed = groups.flatMap { it.remove }.map { it.nameWithoutExtension }
        assertEquals(listOf("Super Mario World (Europe)"), removed) // only the plain official release
        assertTrue(GameNames.isModified("Zelda (USA) [T-Spa]"))
        assertFalse(GameNames.isModified("Super Mario World (USA) (Rev 1)"))
    }
}
