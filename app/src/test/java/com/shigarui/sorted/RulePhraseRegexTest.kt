package com.shigarui.sorted

import com.shigarui.sorted.data.FolderSortConfigEntity
import com.shigarui.sorted.data.MatchMode
import com.shigarui.sorted.data.RuleAction
import com.shigarui.sorted.data.RulesMarkdownSync
import com.shigarui.sorted.data.SortRuleEntity
import com.shigarui.sorted.data.StorageType
import com.shigarui.sorted.data.TriggerMode
import com.shigarui.sorted.rules.RuleMatcher
import com.shigarui.sorted.rules.RulePhrase
import com.shigarui.sorted.rules.RuleSafety
import com.shigarui.sorted.storage.FileEntry
import com.shigarui.sorted.storage.LocalStorage
import com.shigarui.sorted.storage.RecursiveWalk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** 0.7.0: plain-words rules, regex on paths, recursive listing, the whole-drive delete guard. */
class RulePhraseRegexTest {

    private val dl = "/storage/emulated/0/Download"

    private fun local(path: String, size: Long = 10L) =
        FileEntry(StorageType.LOCAL, path, path.substringAfterLast('/'), false, size)

    // --- Plain words

    @Test
    fun deleteAllFilesButLeaveFoldersAndSubfolders() {
        val r = RulePhrase.parse("delete all files but leave folders and subfolders")
        assertEquals(RuleAction.DELETE, r.action)
        assertEquals(true, r.includeSubfolders)
        assertEquals(MatchMode.EXTENSIONS, r.mode)
        assertEquals("*", r.pattern)
        assertNull(r.destPath)
        assertTrue(r.understood.any { it.contains("Folders and subfolders are kept") })
    }

    @Test
    fun movePdfsOlderThanThirtyDaysToDocuments() {
        val r = RulePhrase.parse("Move pdfs older than 30 days to Documents")
        assertEquals(RuleAction.MOVE, r.action)
        assertEquals("pdf", r.pattern)
        assertEquals(30 * 24, r.olderThanHours)
        assertEquals("Documents", r.destPath)
        assertEquals(TriggerMode.SCHEDULED, r.trigger) // age rules can't act on brand-new files
        assertEquals("/storage/emulated/0/Documents", RulePhrase.resolvePath(r.destPath!!, "/storage/emulated/0"))
    }

    @Test
    fun absoluteDestinationKeepsItsCase() {
        val r = RulePhrase.parse("copy .mkv and .mp4 files to /storage/emulated/0/Movies/Shows")
        assertEquals(RuleAction.COPY, r.action)
        assertEquals("mkv, mp4", r.pattern)
        assertEquals("/storage/emulated/0/Movies/Shows", r.destPath)
    }

    @Test
    fun extractZipsAndDeleteTheArchiveIsAnExtractRule() {
        val r = RulePhrase.parse("extract zips and delete the archive")
        assertEquals(RuleAction.EXTRACT, r.action)
        assertEquals("zip", r.pattern)
        assertEquals(true, r.deleteAfterExtract)
    }

    @Test
    fun regexIsTakenExactlyAsTyped() {
        val r = RulePhrase.parse("""Delete files matching regex ^IMG_\d+\.JPG$ in subfolders""")
        assertEquals(RuleAction.DELETE, r.action)
        assertEquals(MatchMode.REGEX, r.mode)
        assertEquals("""^IMG_\d+\.JPG$""", r.pattern)
        assertEquals(true, r.includeSubfolders)
        val quoted = RulePhrase.parse("""move files matching regex "^(IMG|VID)_.*" to Pictures""")
        assertEquals("^(IMG|VID)_.*", quoted.pattern)
        assertEquals("Pictures", quoted.destPath)
    }

    @Test
    fun categoriesSizesAndNames() {
        val r = RulePhrase.parse("move videos bigger than 500 MB to Movies")
        assertEquals(MatchMode.MIME_GROUP, r.mode)
        assertEquals("VIDEO", r.pattern)
        assertEquals(500L * 1024 * 1024, r.minSizeBytes)
        val named = RulePhrase.parse("delete files named invoice older than 2 weeks")
        assertEquals(MatchMode.NAME_GLOB, named.mode)
        assertEquals("*invoice*", named.pattern)
        assertEquals(14 * 24, named.olderThanHours)
    }

    @Test
    fun firstVerbWinsAndSizeIsNotAnAge() {
        val r = RulePhrase.parse("move pdfs more than 5 mb to Documents and remove nothing")
        assertEquals(RuleAction.MOVE, r.action)
        assertEquals(5L * 1024 * 1024, r.minSizeBytes)
        assertNull(r.olderThanHours)
        assertNull(r.trigger)
    }

    @Test
    fun nonsenseIsNotUnderstood() {
        assertTrue(RulePhrase.parse("hello there").isEmpty)
        assertTrue(RulePhrase.parse("   ").isEmpty)
    }

    // --- Regex

    @Test
    fun regexWithSlashTestsThePathInsideTheFolder() {
        val rule = SortRuleEntity(
            name = "Camera jpgs", sourcePath = dl, includeSubfolders = true,
            matchMode = MatchMode.REGEX.name, matchPattern = """^Camera/.*\.jpg$""", destPath = "/storage/emulated/0/Pictures",
        )
        assertTrue(RuleMatcher.matches(local("$dl/Camera/2024/a.jpg"), rule))
        assertFalse(RuleMatcher.matches(local("$dl/Other/a.jpg"), rule))
        assertFalse(RuleMatcher.matches(local("$dl/a.jpg"), rule))
        assertEquals("Camera/2024/a.jpg", RuleMatcher.relativePath(local("$dl/Camera/2024/a.jpg"), rule))
    }

    @Test
    fun regexWithoutSlashStillTestsTheName() {
        val rule = SortRuleEntity(
            name = "Pics", sourcePath = dl, includeSubfolders = true,
            matchMode = MatchMode.REGEX.name, matchPattern = "^(IMG|VID)_", destPath = "/x",
        )
        assertTrue(RuleMatcher.matches(local("$dl/deep/IMG_1.jpg"), rule))
        assertTrue(RuleMatcher.matches(local("$dl/vid_2.mp4"), rule)) // ignores case
        assertFalse(RuleMatcher.matches(local("$dl/DSC_3.jpg"), rule))
    }

    @Test
    fun negativeLookaheadLeavesFilesOut() {
        val f = { n: String -> RuleMatcher.matchesPattern(local("$dl/$n"), MatchMode.REGEX, """^(?!.*keep).*\.pdf$""") }
        assertTrue(f("bill.pdf"))
        assertFalse(f("bill-KEEP.pdf"))
        assertFalse(f("bill.txt"))
    }

    @Test
    fun invalidRegexIsReportedAndNeverMatches() {
        assertNotNull(RuleMatcher.regexError("^(IMG"))
        assertNull(RuleMatcher.regexError("""^IMG_\d+"""))
        assertFalse(RuleMatcher.matchesPattern(local("$dl/IMG"), MatchMode.REGEX, "^(IMG"))
    }

    @Test
    fun globWithSlashTestsThePath() {
        val rule = SortRuleEntity(
            name = "g", sourcePath = dl, includeSubfolders = true,
            matchMode = MatchMode.NAME_GLOB.name, matchPattern = "Screens/IMG_*", destPath = "/x",
        )
        assertTrue(RuleMatcher.matches(local("$dl/Screens/IMG_1.png"), rule))
        assertFalse(RuleMatcher.matches(local("$dl/Other/IMG_1.png"), rule))
    }

    @Test
    fun markdownKeepsPipesInsideARegex() {
        val rule = SortRuleEntity(
            id = "rx", name = "Camera", sourcePath = dl,
            matchMode = MatchMode.REGEX.name, matchPattern = "^(IMG|VID|PXL)_.*", destPath = "/storage/emulated/0/Pictures",
        )
        val md = RulesMarkdownSync.render(listOf(rule), emptyList<FolderSortConfigEntity>())
        val back = RulesMarkdownSync.parse(md).rules.single()
        assertEquals("^(IMG|VID|PXL)_.*", back.matchPattern)
        assertEquals("/storage/emulated/0/Pictures", back.destPath)
        assertEquals(listOf("`a|b`", "c: `d`"), RulesMarkdownSync.splitPipe("`a|b` | c: `d`"))
    }

    // --- Whole-drive guard

    @Test
    fun deleteWithSubfoldersCannotStartAtADriveRoot() {
        fun del(type: StorageType, path: String, sub: Boolean = true) = SortRuleEntity(
            name = "d", sourceType = type.name, sourcePath = path, includeSubfolders = sub,
            matchMode = MatchMode.EXTENSIONS.name, matchPattern = "*", action = RuleAction.DELETE.name, destPath = "",
        )
        assertNotNull(RuleSafety.problem(del(StorageType.LOCAL, "/storage/emulated/0")))
        assertNotNull(RuleSafety.problem(del(StorageType.LOCAL, "/storage/emulated/0/")))
        assertNotNull(RuleSafety.problem(del(StorageType.LOCAL, "/storage/1A2B-3C4D"))) // USB drive / SD card
        assertNotNull(RuleSafety.problem(del(StorageType.LOCAL, "/")))
        assertNotNull(RuleSafety.problem(del(StorageType.NAS_WEBDAV, "/")))
        assertNotNull(RuleSafety.problem(del(StorageType.REMOTE, "/conn1")))
        assertNull(RuleSafety.problem(del(StorageType.LOCAL, dl)))
        assertNull(RuleSafety.problem(del(StorageType.LOCAL, "/storage/1A2B-3C4D/Backups")))
        assertNull(RuleSafety.problem(del(StorageType.REMOTE, "/conn1/old")))
        assertNull(RuleSafety.problem(del(StorageType.LOCAL, "/storage/emulated/0", sub = false)))
        // ...and such a rule never matches, even if it arrives through Markdown sync
        assertFalse(RuleMatcher.matches(local("/storage/emulated/0/DCIM/a.jpg"), del(StorageType.LOCAL, "/storage/emulated/0")))
    }

    // --- Recursive listing

    @Test
    fun walkGoesDeepSkipsTheTrashAndSurvivesABadFolder() = runTest {
        // /r/d1/d2/.../d40, each with one file; plus /r/.SortedTrash/x and an unreadable /r/bad
        val tree = mutableMapOf<String, List<FileEntry>>()
        var dir = "/r"
        for (i in 1..40) {
            val child = "$dir/d$i"
            tree[dir] = listOf(FileEntry(StorageType.NAS_WEBDAV, child, "d$i", true), local("$dir/f$i.txt"))
            dir = child
        }
        tree["/r"] = tree["/r"]!! + FileEntry(StorageType.NAS_WEBDAV, "/r/.SortedTrash", ".SortedTrash", true) +
            FileEntry(StorageType.NAS_WEBDAV, "/r/bad", "bad", true)
        tree["/r/.SortedTrash"] = listOf(local("/r/.SortedTrash/x"))
        val files = RecursiveWalk.files("/r") { p -> if (p == "/r/bad") throw java.io.IOException("denied") else tree[p] ?: emptyList() }
        assertEquals(RecursiveWalk.MAX_DEPTH + 1, files.size) // depth 0..32 each hold one file
        assertTrue(files.none { it.path.contains(".SortedTrash") })
        assertTrue(files.none { it.isDir })
    }

    @Test
    fun localRecursiveListingIsNotCutOffAtFiveLevels() {
        val root = Files.createTempDirectory("sorted-walk").toFile()
        try {
            var d = root
            for (i in 1..9) {
                d = File(d, "level$i").apply { mkdirs() }
                File(d, "file$i.txt").writeText("x")
            }
            File(root, ".SortedTrash/123").mkdirs()
            File(root, ".SortedTrash/123/trashed.txt").writeText("x")
            val names = LocalStorage.listLocalRecursive(root.absolutePath).map { it.name }.toSet()
            assertEquals((1..9).map { "file$it.txt" }.toSet(), names)
        } finally {
            root.deleteRecursively()
        }
    }
}
