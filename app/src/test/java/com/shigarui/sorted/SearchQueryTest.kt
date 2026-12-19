package com.shigarui.sorted

import com.shigarui.sorted.data.StorageType
import com.shigarui.sorted.storage.FileEntry
import com.shigarui.sorted.storage.SearchQuery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class SearchQueryTest {
    private val zone = ZoneId.of("America/Detroit")
    private val now = LocalDate.of(2026, 12, 11).atTime(15, 0).atZone(zone).toInstant().toEpochMilli()
    private fun day(y: Int, m: Int, d: Int) = LocalDate.of(y, m, d).atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
    private fun f(path: String, size: Long = 1000, mod: Long = now, dir: Boolean = false) =
        FileEntry(StorageType.LOCAL, path, path.substringAfterLast('/'), dir, size, mod)
    private fun q(s: String) = SearchQuery.parse(s, now, zone)

    @Test fun plainTextIsCaseAndAccentInsensitive() {
        assertTrue(q("cafe").matches(f("/s/Café Menu.pdf")))
        assertTrue(q("CAFÉ").matches(f("/s/cafe.txt")))
        assertFalse(q("tea").matches(f("/s/cafe.txt")))
        assertTrue(q("menu caf").matches(f("/s/Café Menu.pdf")))
        assertFalse(q("menu tea").matches(f("/s/Café Menu.pdf")))
    }

    @Test fun orPhraseAndExclude() {
        assertTrue(q("tax|invoice").matches(f("/s/Invoice 4.pdf")))
        assertTrue(q("\"my report\"").matches(f("/s/My Report.docx")))
        assertFalse(q("\"my report\"").matches(f("/s/report my.docx")))
        assertFalse(q("report !draft").matches(f("/s/report draft.docx")))
        assertTrue(q("report !draft").matches(f("/s/report final.docx")))
    }

    @Test fun wildcardsMatchWholeName() {
        assertTrue(q("*.pdf").matches(f("/s/a.PDF")))
        assertFalse(q("*.pdf").matches(f("/s/a.pdf.bak")))
        assertTrue(q("IMG_????.jpg").matches(f("/s/img_1234.jpg")))
        assertFalse(q("IMG_????.jpg").matches(f("/s/img_12345.jpg")))
    }

    @Test fun extTypeAndFolderFilters() {
        assertTrue(q("ext:pdf;docx").matches(f("/s/a.docx")))
        assertFalse(q("ext:pdf;docx").matches(f("/s/a.txt")))
        assertFalse(q("!ext:tmp").matches(f("/s/x.tmp")))
        assertTrue(q("type:image").matches(f("/s/x.heic")))
        assertTrue(q("type:video|audio").matches(f("/s/x.mp3")))
        assertTrue(q("folder:").matches(f("/s/Music", dir = true)))
        assertFalse(q("folder:").matches(f("/s/x.mp3")))
        assertTrue(q("file:").matches(f("/s/x.mp3")))
        assertTrue(q("path:download").matches(f("/storage/emulated/0/Download/sub/a.zip")))
        assertFalse(q("path:download").matches(f("/storage/emulated/0/Documents/download.zip")))
    }

    @Test fun sizeFilters() {
        val mb = 1024L * 1024
        assertTrue(q("size:>100mb").matches(f("/s/big.mkv", size = 101 * mb)))
        assertFalse(q("size:>100mb").matches(f("/s/eq.mkv", size = 100 * mb)))
        assertTrue(q("size:>=100mb").matches(f("/s/eq.mkv", size = 100 * mb)))
        assertTrue(q("size:10mb..1gb").matches(f("/s/m.mkv", size = 500 * mb)))
        assertFalse(q("size:10mb..1gb").matches(f("/s/s.mkv", size = mb)))
        assertTrue(q("size:empty").matches(f("/s/e.txt", size = 0)))
        assertFalse(q("size:>1kb").matches(f("/s/dir", size = 0, dir = true)))
        assertEquals(1536L, SearchQuery.parseBytes("1.5kb"))
        assertFalse(q("size:lots").matches(f("/s/a.txt")))
    }

    @Test fun dateFilters() {
        assertTrue(q("dm:today").matches(f("/s/a", mod = now - 3_600_000)))
        assertFalse(q("dm:today").matches(f("/s/a", mod = day(2026, 12, 10))))
        assertTrue(q("dm:yesterday").matches(f("/s/a", mod = day(2026, 12, 10))))
        assertTrue(q("dm:thisweek").matches(f("/s/a", mod = day(2026, 12, 7)))) // Monday
        assertFalse(q("dm:thisweek").matches(f("/s/a", mod = day(2026, 12, 6))))
        assertTrue(q("dm:7d").matches(f("/s/a", mod = day(2026, 12, 5))))
        assertFalse(q("dm:7d").matches(f("/s/a", mod = day(2026, 12, 4))))
        assertTrue(q("dm:2026-03-05").matches(f("/s/a", mod = day(2026, 3, 5))))
        assertTrue(q("dm:2026-01-01..2026-01-31").matches(f("/s/a", mod = day(2026, 1, 31))))
        assertFalse(q("dm:>2026-06-01").matches(f("/s/a", mod = day(2026, 6, 1))))
        assertTrue(q("dm:<2026-06-01").matches(f("/s/a", mod = day(2026, 5, 31))))
    }

    @Test fun regexAndHint() {
        assertTrue(q("regex:^IMG_\\d+").matches(f("/s/IMG_20.jpg")))
        assertFalse(q("regex:^IMG_\\d+").matches(f("/s/xIMG_20.jpg")))
        assertFalse(q("regex:([").matches(f("/s/a")))
        assertEquals("invoice", q("ext:pdf invoice tax").nameHint)
        assertEquals("", q("!invoice ext:pdf").nameHint)
        assertTrue(q("   ").isEmpty)
        assertFalse(q("abc").hasFilters)
        assertTrue(q("abc ext:pdf").hasFilters)
    }
}
