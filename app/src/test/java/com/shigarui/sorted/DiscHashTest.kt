package com.shigarui.sorted

import com.shigarui.sorted.games.Console
import com.shigarui.sorted.games.DiscHash
import com.shigarui.sorted.games.DiscImage
import com.shigarui.sorted.games.RetroAchievements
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

/** Discs built in memory: ISO 9660 with a root directory (and one sub-folder), as plain 2048 or raw 2352 sectors. */
class DiscHashTest {
    @get:Rule val tmp = TemporaryFolder()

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

    /** Plain 2048-byte-sector image: sector 16 = volume descriptor, 17 = root folder, then each file's sectors. [system] fills sector 0. */
    private fun iso(files: List<Pair<String, ByteArray>>, system: ByteArray? = null, subFolder: String? = null): ByteArray {
        val sectors = ArrayList<ByteArray>()
        repeat(16) { sectors += ByteArray(2048) }
        system?.copyInto(sectors[0])
        val pvd = ByteArray(2048); pvd[0] = 1; "CD001".toByteArray().copyInto(pvd, 1); pvd[6] = 1
        sectors += pvd // 16
        val root = ByteArray(2048)
        sectors += root // 17
        var next = 18
        var p = 0
        fun add(rec: ByteArray) { rec.copyInto(root, p); p += rec.size }
        val subDir = ByteArray(2048)
        var sp = 0
        var subLba = -1
        if (subFolder != null) { subLba = next++; sectors += subDir }
        for ((name, data) in files) {
            val lba = next
            val n = maxOf(1, (data.size + 2047) / 2048)
            repeat(n) { i -> sectors += ByteArray(2048).also { data.copyInto(it, 0, i * 2048, minOf(data.size, (i + 1) * 2048)) } }
            next += n
            val rec = record(name.substringAfterLast('\\'), lba, data.size, false)
            if (subFolder != null && name.startsWith("$subFolder\\")) { rec.copyInto(subDir, sp); sp += rec.size } else add(rec)
        }
        if (subFolder != null) add(record(subFolder, subLba, 2048, true))
        le32(17).copyInto(pvd, 156 + 2); le32(2048).copyInto(pvd, 156 + 10)
        return sectors.fold(ByteArray(0)) { a, s -> a + s }
    }

    /** Wraps 2048-byte sectors as raw 2352-byte sectors (MODE1: 16 header bytes before the data, MODE2: 24). */
    private fun raw(plain: ByteArray, mode: Int): ByteArray {
        val off = if (mode == 1) 16 else 24
        val out = ByteArray(plain.size / 2048 * 2352)
        for (s in 0 until plain.size / 2048) {
            val b = s * 2352
            for (i in 1..10) out[b + i] = 0xFF.toByte()
            out[b + 15] = mode.toByte()
            plain.copyInto(out, b + off, s * 2048, (s + 1) * 2048)
        }
        return out
    }

    private fun md5(vararg parts: ByteArray) = MessageDigest.getInstance("MD5").also { m -> parts.forEach { m.update(it) } }.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    private val exeCode = ByteArray(5000) { (it * 11).toByte() }
    private fun psxExe(extraTail: Int = 0): ByteArray {
        val e = ByteArray(2048 + exeCode.size + extraTail)
        "PS-X EXE".toByteArray().copyInto(e)
        le32(exeCode.size).copyInto(e, 28)
        exeCode.copyInto(e, 2048)
        for (i in 2048 + exeCode.size until e.size) e[i] = 0x55 // padding after the code is not hashed
        return e
    }

    private fun psxIso(extraTail: Int = 0) = iso(listOf(
        "SYSTEM.CNF;1" to "BOOT = cdrom:\\SLUS_007.74;1\r\nTCB = 4\r\nEVENT = 10\r\nSTACK = 801FFF00\r\n".toByteArray(),
        "SLUS_007.74;1" to psxExe(extraTail),
    ))

    @Test fun bootLine() {
        assertEquals("SLUS_007.74", DiscHash.bootFile("BOOT = cdrom:\\SLUS_007.74;1\r\nTCB = 4", "BOOT"))
        assertEquals("SLES_500.00", DiscHash.bootFile("BOOT=cdrom:SLES_500.00;1", "BOOT"))
        assertEquals("SLUS_200.62", DiscHash.bootFile("BOOT2 = cdrom0:\\SLUS_200.62;1\nVER = 1.00", "BOOT2"))
        assertNull(DiscHash.bootFile("BOOT2 = cdrom0:\\SLUS_200.62;1", "BOOT"))
        assertEquals("GAME\\MAIN.EXE", DiscHash.bootFile("BOOT = cdrom:\\GAME\\MAIN.EXE;1", "BOOT"))
    }

    @Test fun playStationHashIsNameThenProgram() {
        val f = tmp.newFile("game.iso").apply { writeBytes(psxIso()) }
        val expected = md5("SLUS_007.74".toByteArray(), psxExe().copyOf(2048 + exeCode.size))
        DiscImage.open(f)!!.use {
            val h = DiscHash.hash(it)!!
            assertEquals(Console.PSX, h.console)
            assertEquals(expected, h.hash)
        }
    }

    @Test fun bytesAfterTheProgramAreNotHashed() {
        val a = tmp.newFile("a.iso").apply { writeBytes(psxIso()) }
        val b = tmp.newFile("b.iso").apply { writeBytes(psxIso(extraTail = 3000)) }
        val ha = DiscImage.open(a)!!.use { DiscHash.hash(it)!!.hash }
        val hb = DiscImage.open(b)!!.use { DiscHash.hash(it)!!.hash }
        assertEquals(ha, hb)
    }

    @Test fun rawSectorsGiveTheSameHashAsPlain() {
        val plain = tmp.newFile("p.iso").apply { writeBytes(psxIso()) }
        val m2 = tmp.newFile("m2.bin").apply { writeBytes(raw(psxIso(), 2)) }
        val m1 = tmp.newFile("m1.bin").apply { writeBytes(raw(psxIso(), 1)) }
        val want = DiscImage.open(plain)!!.use { DiscHash.hash(it)!!.hash }
        for (f in listOf(m2, m1)) assertEquals(want, DiscImage.open(f)!!.use { DiscHash.hash(it)!!.hash })
    }

    @Test fun cueUsesItsFirstTrack() {
        val dir = tmp.newFolder("cd")
        File(dir, "Game (USA) (Track 1).bin").writeBytes(raw(psxIso(), 2))
        File(dir, "Game (USA) (Track 2).bin").writeBytes(ByteArray(2352 * 4))
        val cue = File(dir, "Game (USA).cue").apply {
            writeText("FILE \"Game (USA) (Track 1).bin\" BINARY\n  TRACK 01 MODE2/2352\n    INDEX 01 00:00:00\nFILE \"Game (USA) (Track 2).bin\" BINARY\n  TRACK 02 AUDIO\n    INDEX 01 00:00:00\n")
        }
        val track = DiscImage.trackOf(cue)!!
        assertEquals("Game (USA) (Track 1).bin", track.name)
        assertEquals(Console.PSX, DiscImage.open(track)!!.use { DiscHash.hash(it)!!.console })
        File(dir, "Game (USA) (Track 1).bin").delete()
        assertNull(DiscImage.trackOf(cue))
    }

    @Test fun playStation2HashesTheWholeProgram() {
        val elf = ByteArray(7000) { (it * 5).toByte() }
        val img = iso(listOf(
            "SYSTEM.CNF;1" to "BOOT2 = cdrom0:\\SLUS_200.62;1\r\nVER = 1.00\r\nVMODE = NTSC\r\n".toByteArray(),
            "SLUS_200.62;1" to elf,
        ))
        val f = tmp.newFile("ps2.iso").apply { writeBytes(img) }
        DiscImage.open(f)!!.use {
            val h = DiscHash.hash(it)!!
            assertEquals(Console.PS2, h.console)
            assertEquals(md5("SLUS_200.62".toByteArray(), elf), h.hash)
        }
    }

    @Test fun programInASubFolderIsFound() {
        val elf = ByteArray(3000) { (it * 3).toByte() }
        val img = iso(listOf(
            "SYSTEM.CNF;1" to "BOOT2 = cdrom0:\\GAME\\MAIN.ELF;1\r\n".toByteArray(),
            "GAME\\MAIN.ELF;1" to elf,
        ), subFolder = "GAME")
        val f = tmp.newFile("sub.iso").apply { writeBytes(img) }
        DiscImage.open(f)!!.use { assertEquals(md5("GAME\\MAIN.ELF".toByteArray(), elf), DiscHash.hash(it)!!.hash) }
    }

    @Test fun saturnAndSegaCdHashTheFirst512Bytes() {
        for ((magic, console) in listOf("SEGA SEGASATURN " to Console.SATURN, "SEGADISCSYSTEM  " to Console.SEGACD)) {
            val sys = ByteArray(2048) { (it * 13).toByte() }
            magic.toByteArray().copyInto(sys)
            val img = iso(emptyList(), system = sys)
            val f = tmp.newFile("${console.name}.bin").apply { writeBytes(raw(img, 1)) }
            DiscImage.open(f)!!.use {
                val h = DiscHash.hash(it)!!
                assertEquals(console, h.console)
                assertEquals(md5(sys.copyOf(512)), h.hash)
            }
        }
    }

    @Test fun otherFilesAreNotDiscs() {
        val md = tmp.newFile("sonic.bin").apply { writeBytes(ByteArray(0x20000).also { "SEGA MEGA DRIVE".toByteArray().copyInto(it, 0x100) }) }
        DiscImage.open(md)!!.use { assertNull(DiscHash.hash(it)) }
        val tiny = tmp.newFile("tiny.iso").apply { writeBytes(ByteArray(100)) }
        assertNull(DiscImage.open(tiny))
        val noProgram = tmp.newFile("nope.iso").apply { writeBytes(iso(listOf("SYSTEM.CNF;1" to "BOOT = cdrom:\\MISSING.EXE;1\n".toByteArray()))) }
        DiscImage.open(noProgram)!!.use {
            try { DiscHash.hash(it); throw AssertionError("should not hash") } catch (e: IOException) { assertTrue(e.message!!.contains("MISSING.EXE")) }
        }
    }

    @Test fun checkFindsADiscInTheRaList() {
        val dir = tmp.newFolder("roms")
        File(dir, "Crash Bandicoot (USA).iso").writeBytes(psxIso())
        val expected = md5("SLUS_007.74".toByteArray(), psxExe().copyOf(2048 + exeCode.size))
        val ra = RetroAchievements(tmp.newFolder("ra"), { "u" }, { "k" })
        ra.listFor = { id ->
            assertEquals(12, id) // PlayStation
            listOf(
                RetroAchievements.RaGame(321, "Crash Bandicoot", 42, setOf(expected)),
                RetroAchievements.RaGame(5, "Other", 1, setOf("abc")),
            )
        }
        val r = ra.check(dir).single()
        assertEquals(r.detail, Console.PSX, r.console)
        assertEquals(r.detail, RetroAchievements.Status.SUPPORTED, r.status)
        assertEquals(321, r.game!!.id)
        assertNotNull(r.link)
    }

    private fun segaCd(magic: String = "SEGADISCSYSTEM  "): Pair<ByteArray, ByteArray> {
        val sys = ByteArray(2048) { (it * 7).toByte() }
        magic.toByteArray().copyInto(sys)
        return raw(iso(emptyList(), system = sys), 1) to sys
    }

    private fun cueText(track: String) = "FILE \"$track\" BINARY\n  TRACK 01 MODE1/2352\n    INDEX 01 00:00:00\n"

    @Test fun cueTrackFoundDespiteCaseOrPathOrRename() {
        val (bin, _) = segaCd()
        val dir = tmp.newFolder("mixed")
        File(dir, "Shadowrun (Track 1).bin").writeBytes(bin)
        fun cue(name: String, listed: String) = File(dir, name).apply { writeText(cueText(listed)) }
        assertTrue(DiscImage.trackOf(cue("a.cue", "SHADOWRUN (TRACK 1).BIN"))!!.name.equals("Shadowrun (Track 1).bin", true))
        assertEquals("Shadowrun (Track 1).bin", DiscImage.trackOf(cue("b.cue", "C:\\Games\\Shadowrun (Track 1).bin"))!!.name)
        File(dir, "Shadowrun (Track 1).bin").renameTo(File(dir, "Shadowrun (English v1.1).bin"))
        assertEquals("Shadowrun (English v1.1).bin", DiscImage.trackOf(cue("Shadowrun (English v1.1).cue", "old name.bin"))!!.name)
        assertNull(DiscImage.trackOf(cue("Unrelated.cue", "old name.bin")))
    }

    @Test fun segaCdCueIsCheckedAndSegaBootDiscCounts() {
        for (magic in listOf("SEGADISCSYSTEM  ", "SEGABOOTDISC    ")) {
            val (bin, sys) = segaCd(magic)
            val dir = tmp.newFolder("scd" + magic.trim())
            File(dir, "Dungeon Explorer (Europe) (Track 01).bin").writeBytes(bin)
            File(dir, "Dungeon Explorer (Europe).cue").writeText(cueText("Dungeon Explorer (Europe) (Track 01).bin"))
            val ra = RetroAchievements(tmp.newFolder("ra" + magic.trim()), { "u" }, { "k" })
            ra.listFor = { id -> assertEquals(9, id); listOf(RetroAchievements.RaGame(7, "Dungeon Explorer", 10, setOf(md5(sys.copyOf(512))))) }
            val r = ra.check(dir).single()
            assertEquals(r.detail, RetroAchievements.Status.SUPPORTED, r.status)
            assertEquals(Console.SEGACD, r.console)
        }
    }

    @Test fun gamesInPerGameSubfoldersAreChecked() {
        val (bin, sys) = segaCd()
        val root = tmp.newFolder("Sega CD")
        val game = File(root, "Dungeon Explorer (Europe)").apply { mkdirs() }
        File(game, "Dungeon Explorer (Europe) (Track 01).bin").writeBytes(bin)
        File(game, "Dungeon Explorer (Europe).cue").writeText(cueText("Dungeon Explorer (Europe) (Track 01).bin"))
        val ra = RetroAchievements(tmp.newFolder("rasub"), { "u" }, { "k" })
        ra.listFor = { listOf(RetroAchievements.RaGame(7, "Dungeon Explorer", 10, setOf(md5(sys.copyOf(512))))) }
        assertTrue(ra.check(root, subfolders = false).isEmpty())
        val r = ra.check(root, subfolders = true).single()
        assertEquals(r.detail, RetroAchievements.Status.SUPPORTED, r.status)
    }

    @Test fun failuresSayWhy() {
        val dir = tmp.newFolder("why")
        File(dir, "Not a disc.bin").writeBytes(ByteArray(5000))
        File(dir, "Not a disc.cue").writeText(cueText("Not a disc.bin"))
        File(dir, "Gone.cue").writeText(cueText("missing.bin"))
        val ra = RetroAchievements(tmp.newFolder("rawhy"), { "u" }, { "k" })
        ra.listFor = { throw IOException("RetroAchievements refused the key (check Settings)") }
        val byName = ra.check(dir).associateBy { it.file.name }
        val notDisc = byName.getValue("Not a disc.cue").detail
        assertTrue(notDisc, notDisc.contains("isn't a PlayStation"))
        val gone = byName.getValue("Gone.cue").detail
        assertTrue(gone, gone.contains("missing.bin"))
        assertTrue(byName.values.all { it.status == RetroAchievements.Status.NOT_CHECKED })
    }

    @Test fun listFailureIsReportedOnEveryDiscRow() {
        val dir = tmp.newFolder("net")
        File(dir, "Game.iso").writeBytes(psxIso())
        val ra = RetroAchievements(tmp.newFolder("ranet"), { "u" }, { "k" })
        ra.listFor = { throw IOException("RetroAchievements: HTTP 429") }
        val r = ra.check(dir).single()
        assertEquals(RetroAchievements.Status.NOT_CHECKED, r.status)
        assertEquals("RetroAchievements: HTTP 429", r.detail)
    }
}
