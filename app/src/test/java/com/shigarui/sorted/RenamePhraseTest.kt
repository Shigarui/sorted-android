package com.shigarui.sorted

import com.shigarui.sorted.rules.RenamePhrase
import com.shigarui.sorted.storage.BulkRename
import com.shigarui.sorted.storage.BulkRename.Match
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RenamePhraseTest {

    private fun stem(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0) name.substring(0, dot) else name
    }
    private fun ext(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0) name.substring(dot) else ""
    }

    private fun applyRule(rule: BulkRename.Rule, fileName: String): String {
        val regex = rule.compile()
        val s = stem(fileName)
        val e = ext(fileName)
        val item = BulkRename.Item(java.io.File("/tmp/$fileName"), null)
        return rule.rename(item, 0, regex)
    }

    @Test fun `empty input returns empty result`() {
        assertTrue(RenamePhrase.parse("").isEmpty)
        assertTrue(RenamePhrase.parse("   ").isEmpty)
    }

    @Test fun `unrecognised input returns empty result`() {
        assertTrue(RenamePhrase.parse("do something weird and unknown").isEmpty)
    }

    @Test fun `remove parentheses`() {
        val r = RenamePhrase.parse("remove everything in parentheses")
        assertFalse(r.isEmpty)
        assertEquals(Match.REGEX, r.rule.match)
        assertEquals("IMG_2024.jpg", applyRule(r.rule, "IMG_2024 (copy).jpg"))
        assertEquals("vacation.png", applyRule(r.rule, "vacation (2).png"))
        assertEquals("notes.txt", applyRule(r.rule, "notes.txt"))
    }

    @Test fun `remove square brackets`() {
        val r = RenamePhrase.parse("remove brackets")
        assertFalse(r.isEmpty)
        assertEquals("Song.mp3", applyRule(r.rule, "Song [Live].mp3"))
    }

    @Test fun `remove curly braces`() {
        val r = RenamePhrase.parse("remove curly braces")
        assertFalse(r.isEmpty)
        assertEquals("data.json", applyRule(r.rule, "data {old}.json"))
    }

    @Test fun `remove leading numbers`() {
        val r = RenamePhrase.parse("remove numbers at the start")
        assertFalse(r.isEmpty)
        assertEquals("Track Name.mp3", applyRule(r.rule, "01 - Track Name.mp3"))
        assertEquals("hello.txt", applyRule(r.rule, "hello.txt"))
    }

    @Test fun `remove trailing numbers`() {
        val r = RenamePhrase.parse("remove numbers at the end")
        assertFalse(r.isEmpty)
        assertEquals("photo.jpg", applyRule(r.rule, "photo 001.jpg"))
    }

    @Test fun `remove all numbers`() {
        val r = RenamePhrase.parse("remove all numbers")
        assertFalse(r.isEmpty)
        assertEquals("IMG_.jpg", applyRule(r.rule, "IMG_2024.jpg"))
    }

    @Test fun `remove quoted text`() {
        val r = RenamePhrase.parse("remove 'Copy of'")
        assertFalse(r.isEmpty)
        assertEquals(Match.EXACT, r.rule.match)
        assertEquals("document.pdf", applyRule(r.rule, "Copy ofdocument.pdf"))
    }

    @Test fun `replace dots with spaces`() {
        val r = RenamePhrase.parse("replace dots with spaces")
        assertFalse(r.isEmpty)
        assertEquals("my file name.txt", applyRule(r.rule, "my.file.name.txt"))
    }

    @Test fun `replace underscores with spaces`() {
        val r = RenamePhrase.parse("replace underscores with spaces")
        assertFalse(r.isEmpty)
        assertEquals("my file name.txt", applyRule(r.rule, "my_file_name.txt"))
    }

    @Test fun `replace dashes with spaces`() {
        val r = RenamePhrase.parse("replace dashes with spaces")
        assertFalse(r.isEmpty)
        assertEquals("my file name.txt", applyRule(r.rule, "my-file-name.txt"))
    }

    @Test fun `remove everything after dash`() {
        val r = RenamePhrase.parse("remove everything after the dash")
        assertFalse(r.isEmpty)
        assertEquals(Match.REGEX, r.rule.match)
        assertEquals("Song.mp3", applyRule(r.rule, "Song - Remix.mp3"))
    }

    @Test fun `remove everything before dash`() {
        val r = RenamePhrase.parse("remove everything before the dash")
        assertFalse(r.isEmpty)
        assertEquals("Remix.mp3", applyRule(r.rule, "Song - Remix.mp3"))
    }

    @Test fun `add prefix`() {
        val r = RenamePhrase.parse("add 'Photo - ' at the start")
        assertFalse(r.isEmpty)
        assertEquals("Photo - sunset.jpg", applyRule(r.rule, "sunset.jpg"))
    }

    @Test fun `add suffix`() {
        val r = RenamePhrase.parse("add ' - final' at the end")
        assertFalse(r.isEmpty)
        assertEquals("report - final.pdf", applyRule(r.rule, "report.pdf"))
    }

    @Test fun `number them`() {
        val r = RenamePhrase.parse("number them")
        assertFalse(r.isEmpty)
        assertTrue(r.rule.number)
    }

    @Test fun `clean up`() {
        val r = RenamePhrase.parse("clean up")
        assertFalse(r.isEmpty)
        assertEquals(Match.SEPARATORS, r.rule.match)
        assertTrue(r.rule.tidy)
        assertEquals("my file name.txt", applyRule(r.rule, "my.file.name.txt"))
    }

    @Test fun `remove dots`() {
        val r = RenamePhrase.parse("remove dots")
        assertFalse(r.isEmpty)
        assertEquals(Match.REGEX, r.rule.match)
    }

    @Test fun `remove dashes`() {
        val r = RenamePhrase.parse("remove dashes")
        assertFalse(r.isEmpty)
    }

    @Test fun `remove special characters`() {
        val r = RenamePhrase.parse("remove special characters")
        assertFalse(r.isEmpty)
        assertEquals(Match.REGEX, r.rule.match)
    }

    @Test fun `strip also works as remove verb`() {
        val r = RenamePhrase.parse("strip parentheses")
        assertFalse(r.isEmpty)
        assertEquals("IMG_2024.jpg", applyRule(r.rule, "IMG_2024 (copy).jpg"))
    }

    @Test fun `understood list is populated`() {
        val r = RenamePhrase.parse("remove everything in parentheses")
        assertTrue(r.understood.isNotEmpty())
        assertTrue(r.understood.any { "parentheses" in it.lowercase() })
    }

    @Test fun `clean up understood has two lines`() {
        val r = RenamePhrase.parse("clean up")
        assertEquals(2, r.understood.size)
    }

    @Test fun `remove first four numbers`() {
        val r = RenamePhrase.parse("remove first four numbers")
        assertFalse(r.isEmpty)
        assertEquals(Match.REGEX, r.rule.match)
        assertTrue(r.understood.any { "4 digits" in it })
        assertEquals("Song Title.mp3", applyRule(r.rule, "0001Song Title.mp3"))
    }

    @Test fun `remove first 4 digits`() {
        val r = RenamePhrase.parse("remove first 4 digits")
        assertFalse(r.isEmpty)
        assertEquals("Song Title.mp3", applyRule(r.rule, "0001Song Title.mp3"))
        assertEquals("56 Extra.mp3", applyRule(r.rule, "123456 Extra.mp3"))
    }

    @Test fun `remove last 4 digits`() {
        val r = RenamePhrase.parse("remove last 4 digits")
        assertFalse(r.isEmpty)
        assertEquals("Song.mp3", applyRule(r.rule, "Song0001.mp3"))
    }

    @Test fun `remove first six numbers word`() {
        val r = RenamePhrase.parse("remove first six numbers")
        assertFalse(r.isEmpty)
        assertTrue(r.understood.any { "6 digits" in it })
    }

    @Test fun `remove 8 digits defaults to first`() {
        val r = RenamePhrase.parse("remove 8 digits")
        assertFalse(r.isEmpty)
        assertTrue(r.understood.any { "8 digits" in it })
    }
}
