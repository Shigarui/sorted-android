package com.shigarui.sorted.storage

import com.shigarui.sorted.storage.BulkRename.Match
import com.shigarui.sorted.storage.BulkRename.Rule
import java.io.File
import org.junit.Assert.*
import org.junit.Rule as JunitRule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BulkRenameTest {
    @get:JunitRule val tmp = TemporaryFolder()
    private fun f(name: String) = tmp.newFile(name).apply { writeText("contents of $name") }
    private fun plan(rule: Rule, vararg files: File) = BulkRename.preview(BulkRename.scan(files.toList()), rule)

    @Test fun symbolsAreLiteral() {
        val file = f("Game (USA) [a+b] v1.2.zip")
        val rule = Rule("[a+b]", "$1")
        assertEquals("Game (USA) $1 v1.2.zip", plan(rule, file).single().proposed)
        assertEquals(file.name, plan(Rule("v1X2"), file).single().proposed)
        assertEquals("Game [a+b] v1.2.zip", plan(Rule("(usa)"), file).single().proposed)
        assertEquals(file.name, plan(Rule("(usa)", caseSensitive = true), file).single().proposed)
    }

    @Test fun learnNumbersWithoutMatchingOtherTags() {
        val rule = Rule("[Rev 2]", match = Match.DIGITS)
        val files = listOf(f("Alpha [Rev 2].chd"), f("Beta [Rev 103] [EU].chd"), f("C [Disc 2].chd"))
        val batch = BulkRename.scan(files)
        assertTrue("[Rev 2]" in batch.examples)
        assertEquals(listOf("Alpha.chd", "Beta [EU].chd", files.last().name), BulkRename.preview(batch, rule).map { it.proposed })
    }

    @Test fun preserveExtensionsAndFolders() {
        val folder = tmp.newFolder("Console (USA).v2")
        val results = plan(Rule(match = Match.ROUND), folder, f("Game (EU) (Rev A).tar.gz"), f(".config (EU)"))
        assertEquals(listOf("Console.v2", "Game.tar.gz", ".config"), results.map { it.proposed })
        assertEquals("Song.mp3", plan(Rule(match = Match.LEADING), f("012 - Song.mp3")).single().proposed)
        assertEquals("Song v2.mp3", plan(Rule(match = Match.TRAILING), f("Song v2_11.mp3")).single().proposed)
    }

    @Test fun firstAndAllAndNumbering() {
        val a = f("A (B) (C).bin")
        assertEquals("A (C).bin", plan(Rule(match = Match.ROUND, firstOnly = true), a).single().proposed)
        val b = f("Game.Name__II.rom")
        val rule = Rule(match = Match.SEPARATORS, replace = " ", number = true, prefix = "My ", suffix = "!")
        val rows = BulkRename.preview(BulkRename.scan(listOf(a, b)), rule, setOf(a))
        assertFalse(rows.first().changes)
        assertEquals("01 - My Game Name II!.rom", rows.last().proposed)
    }

    @Test fun rejectConflictsBeforeWritingAnything() {
        val files = listOf(f("A (USA).zip"), f("A (EU).zip"), f("B (USA).zip"))
        val batch = BulkRename.scan(files)
        val rule = Rule(match = Match.ROUND)
        val rows = BulkRename.preview(batch, rule)
        assertEquals(2, rows.count { it.issue != null })
        assertNotNull(BulkRename.apply(rows).error)
        assertTrue(files.all { it.exists() })
        val done = BulkRename.apply(BulkRename.preview(batch, rule, setOf(files[1])))
        assertNull(done.error)
        assertEquals(2, done.undo.size)
        assertTrue(files[1].exists())
    }

    @Test fun noTraversalEmptyOrHiddenNames() {
        val a = f("Game.zip")
        for (bad in listOf("..", "../new", "", "/", "bad|name", ".hidden", "a".repeat(256))) {
            assertNotNull(plan(Rule("Game", bad), a).single().issue)
        }
    }

    @Test fun occupiedAndStale() {
        val a = f("Game (USA).zip")
        val rule = Rule(match = Match.ROUND)
        val rows = plan(rule, a)
        val target = f("Game.zip")
        assertNotNull(plan(rule, a).single().issue)
        assertNotNull(BulkRename.apply(rows).error)
        assertEquals("contents of Game.zip", target.readText())
        val another = f("ABC (EU).zip")
        val stale = plan(rule, another)
        another.appendText("changed")
        assertNotNull(BulkRename.apply(stale).error)
        assertTrue(another.exists())
    }

    @Test fun applyAndUndo() {
        val files = listOf(f("ABC [one].txt"), f("DEF [two].txt"))
        val done = BulkRename.apply(plan(Rule(match = Match.SQUARE), *files.toTypedArray()))
        assertNull(done.error)
        assertEquals(2, done.undo.size)
        assertFalse(files.any { it.exists() })
        assertNull(BulkRename.apply(done.undo).error)
        files.forEach { assertEquals("contents of " + it.name, it.readText()) }
    }

    @Test fun undoNeverClobbersNewFile() {
        val src = f("Game [USA].zip")
        val done = BulkRename.apply(plan(Rule(match = Match.SQUARE), src))
        src.writeText("new")
        assertNotNull(BulkRename.apply(done.undo).error)
        assertEquals("new", src.readText())
        assertTrue(File(tmp.root, "Game.zip").exists())
    }

    @Test fun guardRelatedImages() {
        val bin = f("Disc (1).bin")
        val chd = f("Disc (2).chd")
        f("Disc.cue").writeText("FILE \"Disc (1).bin\" BINARY\n")
        f("Disc.m3u").writeText("./Disc (2).chd\n")
        assertTrue(plan(Rule(match = Match.ROUND), bin, chd).all { it.issue != null })
    }

    @Test fun linkedFileAddedAfterPreviewIsRechecked() {
        val img = f("My Game [USA].chd")
        val rows = plan(Rule(match = Match.SQUARE), img)
        f("new.m3u").writeText(img.name)
        assertNotNull(BulkRename.apply(rows).error)
        assertTrue(img.exists())
    }

    @Test fun skipAndNumberKeepPreviewOrder() {
        val files = listOf(f("First.txt"), f("Second.txt"), f("Third.txt"))
        val rows = BulkRename.preview(BulkRename.scan(files), Rule(number = true), setOf(files[1]))
        assertEquals(listOf("01 - First.txt", "Second.txt", "02 - Third.txt"), rows.map { it.proposed })
        val result = BulkRename.apply(rows)
        assertNull(result.error)
        assertTrue(files[1].exists())
        assertNull(BulkRename.apply(result.undo).error)
    }
}
