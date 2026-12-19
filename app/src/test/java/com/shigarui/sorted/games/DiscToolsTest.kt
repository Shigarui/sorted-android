package com.shigarui.sorted.games

import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.CancellationException
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DiscToolsTest {
    @Test fun maximumCdMixedTracksAndParity() {
        val c = cue()
        val sector = ByteArray(2352)
        CdEcc.sync.copyInto(sector)
        sector[15] = 2
        val bin = f("a.bin")
        bin.outputStream().use { out ->
            repeat(96) { n ->
                for (i in 24 until 2072) sector[i] = ((i + n) / 11).toByte()
                CdEcc.generate(sector, 0)
                if (n == 35) sector[2351] = (sector[2351].toInt() xor 1).toByte()
                out.write(sector)
            }
        }
        DiscTools.execute(c, DiscAction.CD, preset = DiscPreset.HIGH)
        DiscTools.execute(c, DiscAction.CD, preset = DiscPreset.MAXIMUM)
        val max = f("music (Maximum).chd")
        assertTrue(max.length() < f("music (High).chd").length())
        assertEquals("cdzlcdlz", String(max.readBytes(), 16, 8))
        DiscTools.execute(max, DiscAction.EXTRACT)
        assertArrayEquals(bin.readBytes(), f("music (Maximum) (tracks)/Track 01.bin").readBytes())
        assertArrayEquals(f("b.bin").readBytes(), f("music (Maximum) (tracks)/Track 02.bin").readBytes())
        assertThrows(IllegalArgumentException::class.java) {
            DiscTools.execute(c, DiscAction.CD, preset = DiscPreset.MAXIMUM)
        }
    }

    @Test fun maximumDvdMixedHunks() {
        val input = iso().apply {
            appendBytes(ByteArray(2048 * 16) { (it / 13).toByte() })
        }
        DiscTools.execute(input, DiscAction.DVD, preset = DiscPreset.MAXIMUM)
        val max = f("game (Maximum).chd")
        assertEquals("zliblzma", String(max.readBytes(), 16, 8))
        DiscTools.execute(max, DiscAction.EXTRACT)
        assertArrayEquals(input.readBytes(), f("game (Maximum).iso").readBytes())
    }

    @Test fun maximumCancelKeepsOtherVersions() {
        val input = iso(100)
        f("game.chd").writeText("fast")
        f("game (High).chd").writeText("high")
        var stop = false
        assertThrows(CancellationException::class.java) {
            DiscTools.execute(input, DiscAction.DVD, { _, _, _ -> stop = true }, { stop }, DiscPreset.MAXIMUM)
        }
        assertEquals("fast", f("game.chd").readText())
        assertEquals("high", f("game (High).chd").readText())
        assertEquals(3, tmp.root.list()!!.size)
    }

    @Test fun highPreservesFastAndReconstructsOnlyMatchingParity() {
        val c = cue()
        val bin = f("a.bin")
        val bytes = Random(35).nextBytes(24 * 2352)
        repeat(24) { n ->
            val at = n * 2352
            CdEcc.sync.copyInto(bytes, at)
            bytes[at + 15] = (1 + n % 2).toByte()
            CdEcc.generate(bytes, at)
        }
        // A non-standard sector must survive without parity reconstruction.
        bytes[2351] = (bytes[2351].toInt() xor 1).toByte()
        bin.writeBytes(bytes)
        DiscTools.execute(c, DiscAction.CD)
        val fast = f("music.chd").readBytes()
        DiscTools.execute(c, DiscAction.CD, preset = DiscPreset.HIGH)
        val high = f("music (High).chd")
        assertTrue(high.length() < fast.size)
        assertArrayEquals(fast, f("music.chd").readBytes())
        assertArrayEquals(bytes, bin.readBytes())
        DiscTools.execute(high, DiscAction.EXTRACT)
        assertArrayEquals(bytes, f("music (High) (tracks)/Track 01.bin").readBytes())
        assertArrayEquals(f("b.bin").readBytes(), f("music (High) (tracks)/Track 02.bin").readBytes())
        assertThrows(IllegalArgumentException::class.java) {
            DiscTools.execute(c, DiscAction.CD, preset = DiscPreset.HIGH)
        }
    }

    @Test fun highDvdRoundTrip() {
        val input = iso()
        DiscTools.execute(input, DiscAction.DVD, preset = DiscPreset.HIGH)
        DiscTools.execute(f("game (High).chd"), DiscAction.EXTRACT)
        assertArrayEquals(input.readBytes(), f("game (High).iso").readBytes())
    }

    @Test fun highCancelDoesNotPublish() {
        val c = cue()
        var stop = false
        assertThrows(CancellationException::class.java) {
            DiscTools.execute(c, DiscAction.CD, { _, _, _ -> stop = true }, { stop }, DiscPreset.HIGH)
        }
        assertEquals(setOf("a.bin", "b.bin", "music.cue"), tmp.root.list()!!.toSet())
    }

    @get:Rule val tmp = TemporaryFolder()
    private fun f(name: String) = File(tmp.root, name)
    private fun iso(count: Int = 65) = f("game.iso").apply {
        writeBytes(Random(22).nextBytes(2048 * (count / 2)) + ByteArray(2048 * (count - count / 2)))
    }
    private fun cue() = f("music.cue").apply {
        f("a.bin").writeBytes(Random(39).nextBytes(2352 * 23))
        f("b.bin").writeBytes(Random(40).nextBytes(2352 * 55))
        writeText("FILE \"a.bin\" BINARY\n TRACK 01 MODE2/2352\n INDEX 01 00:00:00\n" +
            "FILE \"b.bin\" BINARY\n TRACK 02 AUDIO\n INDEX 00 00:00:00\n INDEX 01 00:00:10\n")
    }

    @Test fun dvdRoundTrip() {
        val input = iso()
        DiscTools.execute(input, DiscAction.DVD)
        val chd = f("game.chd")
        DiscTools.execute(chd, DiscAction.VERIFY)
        assertTrue(chd.length() < input.length())
        assertThrows(IllegalArgumentException::class.java) { DiscTools.execute(chd, DiscAction.EXTRACT) }
        val copy = chd.copyTo(f("restored.chd"))
        DiscTools.execute(copy, DiscAction.EXTRACT)
        assertArrayEquals(input.readBytes(), f("restored.iso").readBytes())
    }

    @Test fun cdRoundTrip() {
        DiscTools.execute(cue(), DiscAction.CD)
        DiscTools.execute(f("music.chd"), DiscAction.EXTRACT)
        val folder = f("music (tracks)")
        assertArrayEquals(f("a.bin").readBytes(), File(folder, "Track 01.bin").readBytes())
        assertArrayEquals(f("b.bin").readBytes(), File(folder, "Track 02.bin").readBytes())
        assertEquals(10, DiscLayout.cue(File(folder, "Disc.cue")).last().gap)
    }

    @Test fun singleBinAndVirtualPregap() {
        val c = cue()
        c.writeText("FILE a.bin BINARY\n TRACK 01 MODE1/2352\n INDEX 01 00:00:00\n TRACK 02 AUDIO\n PREGAP 00:02:00\n INDEX 01 00:00:10")
        DiscTools.execute(c, DiscAction.CD)
        DiscTools.execute(f("music.chd"), DiscAction.EXTRACT)
        assertArrayEquals(f("a.bin").readBytes(), f("music (tracks)/Track 01.bin").readBytes() + f("music (tracks)/Track 02.bin").readBytes())
    }

    @Test fun oneSectorCd() {
        val input = iso(1)
        DiscTools.execute(input, DiscAction.CD)
        DiscTools.execute(f("game.chd"), DiscAction.EXTRACT)
        assertArrayEquals(input.readBytes(), f("game (tracks)/Track 01.bin").readBytes())
    }

    @Test fun corruptDataNeverPublished() {
        DiscTools.execute(iso(), DiscAction.DVD)
        val chd = f("game.chd").copyTo(f("bad.chd"))
        RandomAccessFile(chd, "rw").use { it.seek(149); val x = it.read(); it.seek(149); it.write(x xor 1) }
        assertThrows(Exception::class.java) { DiscTools.execute(chd, DiscAction.EXTRACT) }
        assertFalse(f("bad.iso").exists())
    }

    @Test fun cancelAfterWriteKeepsInput() {
        val input = iso(500)
        var stop = false
        assertThrows(CancellationException::class.java) {
            DiscTools.execute(input, DiscAction.DVD, { _, _, _ -> stop = true }, { stop })
        }
        assertEquals(listOf(input), tmp.root.listFiles()!!.toList())
    }

    @Test fun rejectMissingUnsafeAndIncomplete() {
        val c = cue()
        for (name in listOf("missing.bin", "../a.bin", "a.bin")) {
            c.writeText("FILE \"$name\" BINARY\n TRACK 01 AUDIO\n")
            assertThrows(Exception::class.java) { DiscTools.execute(c, DiscAction.CD) }
        }
        assertFalse(f("music.chd").exists())
    }

    @Test fun noReplace() {
        val input = iso()
        f("game.chd").writeText("previous")
        assertThrows(IllegalArgumentException::class.java) { DiscTools.execute(input, DiscAction.DVD) }
        assertEquals("previous", f("game.chd").readText())
    }
}
