package com.shigarui.sorted.games

import com.shigarui.sorted.data.RuleAction
import com.shigarui.sorted.data.SortRuleEntity
import com.shigarui.sorted.data.StorageType
import com.shigarui.sorted.rules.RuleMatcher
import com.shigarui.sorted.storage.FileEntry
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Switch files are recognised and sorted. Converting them belongs to the PC. */
class SwitchFilesTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun file(name: String, text: String = name) = File(tmp.root, name).apply { writeText(text) }
    private fun entry(f: File, storage: StorageType = StorageType.LOCAL) =
        FileEntry(storage, f.absolutePath.replace('\\', '/'), f.name, false, f.length(), f.lastModified())

    @Test fun recognisedAndSentToTheirFolder() {
        val root = tmp.root.absolutePath.replace('\\', '/')
        val rule = SortRuleEntity(name = "g", sourcePath = root, matchPattern = "*",
            action = RuleAction.SORT_GAMES.name, destPath = "$root/ROMs")
        for (name in listOf("A.nsp", "B.NSZ", "C.xci", "D.xcz")) {
            val f = file(name)
            assertEquals(name, Console.SWITCH, GameSort.consoleFor(entry(f)))
            assertTrue(name, RuleMatcher.matches(entry(f), rule))
        }
        val remote = StorageType.entries.first { it != StorageType.LOCAL }
        assertEquals(Console.SWITCH, GameSort.consoleFor(entry(File("/games/A.nsp"), remote)))
        assertEquals("$root/ROMs/switch", GameSort.destFolder("$root/ROMs", Console.SWITCH))
        assertEquals(Console.SWITCH, Console.byFolder("Switch"))
    }

    @Test fun neverCompressed() {
        val files = listOf(file("A.nsp"), file("B.nsz"), file("C.xci"), file("D.xcz"), file("E.gba"))
        assertEquals(listOf("E.gba"), GameCompress.plan(tmp.root).map { it.main.name })
        assertEquals(listOf("E.gba"), GameCompress.cartridgeJobs(files, GameCompress.Format.ZIP).map { it.main.name })
        assertTrue(files.dropLast(1).all { RomTools.applicable(it).isEmpty() && RomTools.checkHeader(it) == null })
    }

    @Test fun updatesAndDlcAreNotSpareVersions() {
        file("Game (USA).nsp"); file("Game (USA) (Rev 1).nsp"); file("Game (Europe).xci")
        for (n in listOf("Zip (USA)", "Zip (Europe)")) {
            ZipOutputStream(File(tmp.root, "$n.zip").outputStream()).use { it.putNextEntry(ZipEntry("$n.nsp")); it.write(n.toByteArray()) }
        }
        file("Pad (USA).gba"); file("Pad (Europe).gba")
        val files = GameDupes.gameFiles(tmp.root, false)
        assertEquals(7, files.size)
        val groups = GameDupes.oneGameOneRom(files, listOf("USA"))
        assertEquals(listOf("Pad (USA).gba"), groups.map { it.keep.name })
    }

    @Test fun identicalCopiesAreStillFound() {
        file("A.nsp", "same"); file("A copy.nsp", "same")
        assertEquals(1, GameDupes.exactDuplicates(GameDupes.gameFiles(tmp.root, false)).size)
    }
}
