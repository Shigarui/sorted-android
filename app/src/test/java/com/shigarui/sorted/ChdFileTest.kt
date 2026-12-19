package com.shigarui.sorted

import com.shigarui.sorted.TestChd.Hunk
import com.shigarui.sorted.games.CdEcc
import com.shigarui.sorted.games.ChdFile
import com.shigarui.sorted.games.Console
import com.shigarui.sorted.games.DiscHash
import com.shigarui.sorted.games.DiscImage
import com.shigarui.sorted.games.GameDats
import com.shigarui.sorted.games.GameDupes
import com.shigarui.sorted.games.GameRename
import com.shigarui.sorted.games.RetroAchievements
import com.shigarui.sorted.games.RomHash
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * CHD discs, written by [TestChd] in the same layout chdman uses and read back through [ChdFile]. Not checked against a
 * CHD made by chdman itself (none was available); the reader follows libchdr.
 */
class ChdFileTest {
    @get:Rule val tmp = TemporaryFolder()

    // ---- discs ----

    private fun le32(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())

    private fun record(name: String, lba: Int, size: Int, dir: Boolean): ByteArray {
        val n = name.toByteArray()
        val len = (33 + n.size).let { if (it % 2 == 1) it + 1 else it }
        val r = ByteArray(len)
        r[0] = len.toByte(); r[25] = if (dir) 2 else 0
        le32(lba).copyInto(r, 2); le32(size).copyInto(r, 10)
        r[32] = n.size.toByte(); n.copyInto(r, 33)
        return r
    }

    /** A plain 2048-byte-sector ISO 9660 image: volume descriptor at 16, root folder at 17, then the files. */
    private fun iso(files: List<Pair<String, ByteArray>>): ByteArray {
        val sectors = ArrayList<ByteArray>()
        repeat(16) { sectors += ByteArray(2048) }
        val pvd = ByteArray(2048); pvd[0] = 1; "CD001".toByteArray().copyInto(pvd, 1); pvd[6] = 1
        sectors += pvd
        val root = ByteArray(2048)
        sectors += root
        var next = 18
        var p = 0
        for ((name, data) in files) {
            val n = maxOf(1, (data.size + 2047) / 2048)
            repeat(n) { i -> sectors += ByteArray(2048).also { data.copyInto(it, 0, i * 2048, minOf(data.size, (i + 1) * 2048)) } }
            record(name, next, data.size, false).also { it.copyInto(root, p); p += it.size }
            next += n
        }
        le32(17).copyInto(pvd, 156 + 2); le32(2048).copyInto(pvd, 156 + 10)
        return sectors.fold(ByteArray(0)) { a, s -> a + s }
    }

    private val exeCode = ByteArray(5000) { (it * 11).toByte() }
    private val exe = ByteArray(2048 + exeCode.size).also {
        "PS-X EXE".toByteArray().copyInto(it)
        le32(exeCode.size).copyInto(it, 28)
        exeCode.copyInto(it, 2048)
    }

    /** A PlayStation disc: SYSTEM.CNF, the program, and [filler] sectors of data after them. */
    private fun psxIso(filler: Int = 0): ByteArray = iso(
        listOf(
            "SYSTEM.CNF;1" to "BOOT = cdrom:\\SLUS_007.74;1\r\nTCB = 4\r\n".toByteArray(),
            "SLUS_007.74;1" to exe,
        ) + if (filler > 0) listOf("DATA.BIN;1" to ByteArray(filler * 2048) { ((it / 7) xor (it shr 9)).toByte() }) else emptyList(),
    )

    private val psxMd5 = MessageDigest.getInstance("MD5").also { it.update("SLUS_007.74".toByteArray()); it.update(exe.copyOf(2048 + exeCode.size)) }
        .digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    private fun cdSpec(hunks: List<Hunk>, tracks: List<TestChd.Track>, hunkBytes: Int = 19584) =
        TestChd.Spec(listOf("cdlz", "cdzl", "cdfl", ""), hunkBytes, 2448, hunks, tracks)

    private fun writeCd(f: File, bin: ByteArray, hunks: List<Hunk> = emptyList(), type: String = "MODE2_RAW", hunkBytes: Int = 19584): ByteArray =
        TestChd.writeCd(f, listOf(bin), listOf(type)) { cdSpec(hunks, it, hunkBytes) }

    private fun sha1(b: ByteArray) = MessageDigest.getInstance("SHA-1").digest(b).joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    // ---- tests ----

    @Test fun everyKindOfHunkReadsBackByteForByte() {
        // 92 frames = 11 full hunks and a half one; mode 2 sectors, most with valid parity (so chdman strips it), some without
        val frames = (0 until 92).map { i -> TestChd.rawSector(2, ByteArray(2048) { ((it * 3 + i * 17) xor (i shr 2)).toByte() }, ecc = i % 5 != 0, lba = i) }.toMutableList()
        fun copyHunk(from: Int, to: Int) { for (k in 0 until 8) frames[to * 8 + k] = frames[from * 8 + k] }
        copyHunk(2, 5); copyHunk(2, 6); copyHunk(3, 7)
        val bin = frames.fold(ByteArray(0)) { a, b -> a + b }
        val hunks = listOf(
            Hunk.Coded(0), Hunk.Coded(0), Hunk.Coded(1), Hunk.Stored, Hunk.Coded(0),
            Hunk.SelfOf(2), Hunk.SelfOf(2), Hunk.SelfOf(3), // explicit, then "same as last", then "last + 1"
            Hunk.Coded(0), Hunk.Coded(0), Hunk.Coded(0), Hunk.Coded(0), // four in a row: a repeat code
        )
        val f = tmp.newFile("a.chd")
        writeCd(f, bin, hunks)
        ChdFile.open(f).use { chd ->
            assertTrue(chd.isCd)
            assertEquals(19584, chd.hunkBytes)
            for (i in 0 until 92) assertArrayEquals("frame $i", frames[i], chd.frame(i.toLong()))
            assertNull(chd.frame(92))
        }
    }

    @Test fun longRunsUseTheLargeRepeatCode() {
        // 40 hunks of two frames, all the same codec: one code, then a "repeat 38 more" code
        val bin = ByteArray(80 * 2352) { (it % 251).toByte() }
        val f = tmp.newFile("run.chd")
        TestChd.writeCd(f, listOf(bin), listOf("MODE1_RAW")) { cdSpec(List(40) { Hunk.Coded(1) }, it, hunkBytes = 4896) }
        ChdFile.open(f).use { chd -> for (i in listOf(0L, 1L, 39L, 40L, 79L)) assertArrayEquals(bin.copyOfRange((i * 2352).toInt(), ((i + 1) * 2352).toInt()), chd.frame(i)) }
    }

    @Test fun flatMapCodeAndBigHunksWithThreeByteLengths() {
        // hunks of 27 frames are over 64 KB, so the compressed length is stored in 3 bytes
        val bin = ByteArray(54 * 2352) { ((it * 5) xor (it shr 11)).toByte() }
        val f = tmp.newFile("big.chd")
        TestChd.writeCd(f, listOf(bin), listOf("MODE1_RAW")) {
            TestChd.Spec(listOf("cdzl", "cdlz", "", ""), 27 * 2448, 2448, listOf(Hunk.Coded(0), Hunk.Coded(1)), it, mapLengths = TestChd.FLAT)
        }
        ChdFile.open(f).use { chd -> for (i in listOf(0L, 26L, 27L, 53L)) assertArrayEquals(bin.copyOfRange((i * 2352).toInt(), ((i + 1) * 2352).toInt()), chd.frame(i)) }
    }

    @Test fun parityIsRegeneratedForSectorsChdmanStripped() {
        val data = ByteArray(2048) { (it * 13 + 5).toByte() }
        for (mode in listOf(1, 2)) {
            val good = TestChd.rawSector(mode, data)
            val f = tmp.newFile("ecc$mode.chd")
            writeCd(f, good + good, type = if (mode == 1) "MODE1_RAW" else "MODE2_RAW", hunkBytes = 4896)
            ChdFile.open(f).use { assertArrayEquals(good, it.frame(1)) }
        }
    }

    @Test fun parityOffsetsMatchLibchdrsTables() {
        assertEquals(86 * 24, CdEcc.P.size)
        assertEquals(52 * 43, CdEcc.Q.size)
        assertEquals(listOf(0, 0x56, 0xac), CdEcc.P.take(3))
        assertEquals(listOf(1, 0x57), CdEcc.P.drop(24).take(2))
        // the last two Q rows in libchdr: { 0x866,0x002,0x05a... } and { 0x867,0x003,0x05b... }
        assertEquals(listOf(0x866, 0x002, 0x05a), CdEcc.Q.drop(50 * 43).take(3))
        assertEquals(listOf(0x867, 0x003, 0x05b), CdEcc.Q.drop(51 * 43).take(3))
    }

    @Test fun aPlayStationDiscInsideAChdHashesLikeTheIso() {
        val iso = psxIso(filler = 60)
        val f = tmp.newFile("Crash Bandicoot (USA).chd")
        writeCd(f, TestChd.toRaw(iso, 2), List(11) { if (it % 3 == 0) Hunk.Coded(1) else Hunk.Coded(0) })
        DiscImage.openChd(f).use {
            val h = DiscHash.hash(it)!!
            assertEquals(Console.PSX, h.console)
            assertEquals(psxMd5, h.hash)
        }
    }

    @Test fun checkFindsAChdInTheRaList() {
        val dir = tmp.newFolder("roms")
        writeCd(File(dir, "Crash Bandicoot (USA).chd"), TestChd.toRaw(psxIso(), 2))
        val ra = RetroAchievements(tmp.newFolder("ra"), { "u" }, { "k" })
        ra.listFor = { id ->
            assertEquals(12, id)
            listOf(RetroAchievements.RaGame(321, "Crash Bandicoot", 42, setOf(psxMd5)))
        }
        val r = ra.check(dir).single()
        assertEquals(r.detail, RetroAchievements.Status.SUPPORTED, r.status)
        assertEquals(Console.PSX, r.console)
    }

    @Test fun checkSaysWhyAChdCantBeRead() {
        val dir = tmp.newFolder("why")
        val bin = TestChd.toRaw(psxIso(), 2)
        writeCd(File(dir, "flac.chd"), bin, List(3) { Hunk.Coded(2) }) // a codec the reader doesn't have
        File(dir, "junk.chd").writeBytes(ByteArray(500))
        File(dir, "data.chd").also { f -> writeCd(f, TestChd.toRaw(iso(listOf("README.TXT;1" to ByteArray(10))), 2)) }
        val ra = RetroAchievements(tmp.newFolder("ra"), { "u" }, { "k" })
        ra.listFor = { emptyList() }
        val byName = ra.check(dir).associateBy { it.file.name }
        assertTrue(byName.getValue("flac.chd").detail, byName.getValue("flac.chd").detail.contains("cdfl"))
        assertTrue(byName.getValue("junk.chd").detail.contains("Not a CHD"))
        assertTrue(byName.getValue("data.chd").detail.contains("isn't a PlayStation"))
        assertTrue(byName.values.all { it.status == RetroAchievements.Status.NOT_CHECKED })
    }

    @Test fun firstTrackOfAMixedDiscIsWhatRedumpHashes() {
        val dataBin = TestChd.toRaw(psxIso(), 2)
        val audio = ByteArray(10 * 2352) { (it * 3).toByte() }
        val f = tmp.newFile("mixed.chd")
        TestChd.writeCd(f, listOf(dataBin, audio), listOf("MODE2_RAW", "AUDIO")) { cdSpec(emptyList(), it) }
        ChdFile.open(f).use { chd ->
            assertEquals(2, chd.tracks.size)
            assertEquals(0L, chd.tracks[0].startFrame)
            assertEquals(24L, chd.tracks[1].startFrame) // track 1 is 23 frames, padded to 24
            assertEquals(dataBin.size, chd.redumpStream().readBytes().size) // the pad frame isn't part of the .bin
            assertEquals(sha1(dataBin), RomHash.hashStream(chd.redumpStream(), 0).sha1.lowercase())
            assertEquals(Console.PSX, DiscHash.hash(DiscImage.ofChd(chd))!!.console)
        }
    }

    @Test fun aDvdChdReadsAsPlain2048ByteSectors() {
        val elf = ByteArray(7000) { (it * 5).toByte() }
        val img = iso(listOf("SYSTEM.CNF;1" to "BOOT2 = cdrom0:\\SLUS_200.62;1\r\nVER = 1.00\r\n".toByteArray(), "SLUS_200.62;1" to elf, "BIG.DAT;1" to ByteArray(40 * 2048) { (it / 3).toByte() }))
        val f = tmp.newFile("ps2.chd")
        TestChd.writePlain(f, img, TestChd.Spec(listOf("lzma", "zlib", "", ""), 8192, 2048, List(12) { Hunk.Coded(it % 2) }))
        DiscImage.openChd(f).use {
            val h = DiscHash.hash(it)!!
            assertEquals(Console.PS2, h.console)
            assertEquals(MessageDigest.getInstance("MD5").also { m -> m.update("SLUS_200.62".toByteArray()); m.update(elf) }.digest().joinToString("") { b -> "%02x".format(b.toInt() and 0xFF) }, h.hash)
        }
        ChdFile.open(f).use { chd ->
            assertTrue(!chd.isCd)
            assertEquals(sha1(img), sha1(chd.redumpStream().readBytes())) // the whole image, to its exact length
            assertEquals(img.size.toLong(), chd.logicalBytes)
        }
    }

    @Test fun anUncompressedChdWorks() {
        val img = psxIso(filler = 40) + ByteArray(5 * 2048) // ends in empty hunks that aren't stored at all
        val f = tmp.newFile("plain.chd")
        TestChd.writeUncompressed(f, img, 4096, 2048)
        ChdFile.open(f).use { chd ->
            assertEquals(sha1(img), sha1(chd.redumpStream().readBytes()))
            assertEquals(Console.PSX, DiscHash.hash(DiscImage.ofChd(chd))!!.console)
        }
    }

    @Test fun oneDiscCompressedTwoWaysIsADuplicate() {
        val bin = TestChd.toRaw(psxIso(filler = 30), 2)
        val dir = tmp.newFolder("dupes")
        val a = File(dir, "Crash Bandicoot (USA).chd"); val b = File(dir, "crash copy.chd"); val other = File(dir, "Other.chd")
        writeCd(a, bin, List(5) { Hunk.Coded(0) })
        writeCd(b, bin, List(5) { Hunk.Coded(1) })
        writeCd(other, TestChd.toRaw(psxIso(filler = 31), 2))
        assertTrue(a.length() != b.length()) // different sizes: the old size check would never have paired them
        val groups = GameDupes.exactDuplicates(GameDupes.gameFiles(dir, false))
        assertEquals(1, groups.size)
        assertEquals("Crash Bandicoot (USA).chd", groups[0].keep.name)
        assertEquals("crash copy.chd", groups[0].remove.single().name)
        assertEquals(ChdFile.fingerprint(a), ChdFile.fingerprint(b))
        assertNull(ChdFile.fingerprint(File(dir, "missing.chd")))
    }

    @Test fun aChdIsRenamedToItsRedumpName() {
        val bin = TestChd.toRaw(psxIso(filler = 10), 2)
        val h = RomHash.hashStream(bin.inputStream(), 0)
        val datDir = tmp.newFolder("dats")
        File(datDir, "Sony - PlayStation.dat").writeText(
            """
clrmamepro (
	name "Sony - PlayStation"
	version "2026.12.01"
)

game (
	name "Crash Bandicoot (USA)"
	region "USA"
	rom ( name "Crash Bandicoot (USA).bin" size ${h.size} crc ${h.crc} md5 ${h.md5} sha1 ${h.sha1} )
)
""",
        )
        val games = tmp.newFolder("games")
        val chd = File(games, "crash.chd")
        writeCd(chd, bin)
        File(games, "crash.srm").writeText("save")
        File(games, "list.m3u").writeText("crash.chd\n")
        File(games, "unknown.chd").also { writeCd(it, TestChd.toRaw(psxIso(filler = 11), 2)) }
        val plan = GameRename.plan(games, GameDats(datDir), null)
        val item = plan.single { it.file.name == "crash.chd" }
        assertEquals(item.detail, GameRename.Status.RENAME, item.status)
        assertEquals("Crash Bandicoot (USA).chd", item.newName)
        assertEquals(Console.PSX, item.console)
        assertEquals(GameRename.Status.NO_MATCH, plan.single { it.file.name == "unknown.chd" }.status)
        assertEquals(1, GameRename.apply(plan).renamed)
        assertTrue(File(games, "Crash Bandicoot (USA).chd").exists())
        assertTrue(File(games, "Crash Bandicoot (USA).srm").exists())
        assertEquals("Crash Bandicoot (USA).chd", File(games, "list.m3u").readText().trim())
        assertEquals(GameRename.Status.SAME, GameRename.plan(games, GameDats(datDir), null).single { it.file.name.startsWith("Crash") }.status)
    }

    @Test fun badChdsSayWhatIsWrong() {
        val bin = TestChd.toRaw(psxIso(), 2)
        fun message(f: File): String = try { ChdFile.open(f).use { c -> c.redumpStream().readBytes() }; "no error" } catch (e: IOException) { e.message ?: "" }

        assertTrue(message(tmp.newFile("empty.chd")).contains("Not a CHD"))
        assertTrue(message(tmp.newFile("text.chd").apply { writeBytes(ByteArray(300) { 65 }) }).contains("Not a CHD"))

        val v4 = tmp.newFile("v4.chd")
        TestChd.writeCd(v4, listOf(bin), listOf("MODE2_RAW")) { TestChd.Spec(listOf("cdlz", "", "", ""), 19584, 2448, emptyList(), it, version = 4) }
        assertTrue(message(v4).contains("version 4"))

        val parent = tmp.newFile("parent.chd")
        TestChd.writeCd(parent, listOf(bin), listOf("MODE2_RAW")) { TestChd.Spec(listOf("cdlz", "", "", ""), 19584, 2448, emptyList(), it, parent = true) }
        assertTrue(message(parent).contains("parent"))

        val badMap = tmp.newFile("map.chd")
        TestChd.writeCd(badMap, listOf(bin), listOf("MODE2_RAW")) { TestChd.Spec(listOf("cdlz", "", "", ""), 19584, 2448, emptyList(), it, corruptMapByte = true) }
        assertTrue(message(badMap), message(badMap).contains("hunk map is damaged"))

        val gd = tmp.newFile("gd.chd")
        TestChd.writeCd(gd, listOf(bin), listOf("MODE2_RAW")) { TestChd.Spec(listOf("cdlz", "", "", ""), 19584, 2448, emptyList(), emptyList(), extraMeta = listOf("CHGD" to "TRACK:1 TYPE:MODE1_RAW SUBTYPE:NONE FRAMES:23 PAD:0 PREGAP:0 PGTYPE:MODE1 PGSUB:NONE POSTGAP:0\u0000")) }
        assertTrue(message(gd), message(gd).contains("GD-ROM"))

        val whole = tmp.newFile("whole.chd")
        writeCd(whole, bin)
        val cut = tmp.newFile("cut.chd").apply { writeBytes(whole.readBytes().copyOf(whole.length().toInt() / 3)) }
        assertTrue(message(cut), message(cut).isNotEmpty() && message(cut) != "no error")

        val fl = tmp.newFile("fl.chd")
        writeCd(fl, bin, listOf(Hunk.Coded(2)))
        assertTrue(message(fl), message(fl).contains("cdfl"))
        assertNotNull(DiscImage.openChd(whole).also { it.close() })
    }
}
