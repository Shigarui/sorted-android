package com.shigarui.sorted

import com.shigarui.sorted.ui.*
import java.io.ByteArrayOutputStream
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class ReaderTest {
    @Test fun conversionPreservesTextAndCode() {
        assertEquals("Heading\nBold\n# code", exportText("# Heading\n**Bold**\n```\n# code\n```",
            DocumentKind.MD, DocumentKind.TXT))
        assertEquals("one  \ntwo", exportText("one\ntwo", DocumentKind.TXT, DocumentKind.MD))
    }

    @Test fun conversionDoesNotOverwriteAndCleansFailedWrites() {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        try {
            val first = saveConversion(dir, "notes.txt", DocumentKind.MD) { it.writeText("original") }
            val second = saveConversion(dir, "notes.pdf", DocumentKind.MD) { it.writeText("copy") }
            assertEquals("notes (1).md", second.name)
            assertEquals("original", first.readText())
            assertTrue(runCatching { saveConversion(dir, "bad.txt", DocumentKind.PDF) { error("failed") } }.isFailure)
            assertEquals(2, dir.listFiles()!!.size)
        } finally { dir.deleteRecursively() }
    }

    @Test fun formStickHysteresisAndDominantAxis() {
        assertNull(stickDirection(0.45f, 0.1f, null))
        assertEquals(FormDirection.NEXT, stickDirection(0.8f, 0.3f, null))
        assertEquals(FormDirection.PREVIOUS, stickDirection(-0.8f, 0.3f, null))
        assertEquals(FormDirection.UP, stickDirection(0.2f, -0.7f, null))
        assertEquals(FormDirection.DOWN, stickDirection(0.1f, 0.45f, FormDirection.DOWN))
        assertNull(stickDirection(0.1f, 0.1f, FormDirection.DOWN))
    }

    @Test fun onlyDocumentExtensions() {
        assertEquals(DocumentKind.PDF, documentKind("PDF"))
        assertEquals(DocumentKind.TXT, documentKind("txt"))
        assertEquals(DocumentKind.MD, documentKind("markdown"))
        assertEquals(DocumentKind.MD, documentKind("Md"))
        assertNull(documentKind("apk"))
    }
    @Test fun encodingAndNewlines() {
        val s = "αβ\r\n漢字\rx"
        assertEquals("αβ\n漢字\nx", decodeDocument(s.toByteArray(Charsets.UTF_16)))
        assertEquals("αβ\n漢字\nx", decodeDocument(("\uFEFF" + s).toByteArray()))
    }
    @Test fun boundedRead() {
        val bytes = ByteArray(17)
        val result = ByteArrayOutputStream()
        copyDocument(bytes.inputStream(), result, 17) {}
        assertArrayEquals(bytes, result.toByteArray())
        assertThrows(IOException::class.java) { copyDocument(bytes.inputStream(), result, 16) {} }
    }
    @Test fun pageMemoryLimit() {
        assertEquals(1200 to 1600, pageSize(600, 800, 1200))
        for ((x, y) in listOf(1 to 90000, 90000 to 1, 700 to 800)) {
            val (w, h) = pageSize(x, y, 14000)
            assertTrue(w in 1..4096 && h in 1..4096 && w * h <= 4_000_000)
        }
    }
    @Test fun codeAndRawSource() {
        val text = "# Heading\n~~~kt\n**literal**\n~~~\nmore"
        val lines = readerLines(text, true)
        assertTrue(lines[1].fence && lines[2].code && !lines[4].code)
        assertEquals(text, lines.joinToString("\n") { it.raw })
        assertFalse(readerLines(text, false).any { it.code || it.fence })
    }
    @Test fun longLinePreservesUnicode() {
        val text = "a".repeat(4095) + "😀x"
        val lines = readerLines(text, false)
        assertEquals(text, lines.joinToString("") { it.raw })
        assertFalse(lines[0].raw.last().isHighSurrogate())
    }
    @Test fun inlineTextOnly() {
        assertEquals("Bold code hello link", inlineMarkdown("**Bold** `code` *hello* [link](https://example.com)").text)
    }
}
