package com.shigarui.sorted

import com.shigarui.sorted.data.StorageType
import com.shigarui.sorted.storage.BrowserSort
import com.shigarui.sorted.storage.FileEntry
import com.shigarui.sorted.storage.FileKind
import com.shigarui.sorted.storage.FilePaths
import com.shigarui.sorted.storage.ShizukuBridge
import com.shigarui.sorted.storage.extractJobsFor
import com.shigarui.sorted.storage.extractableArchives
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FilePathsTest {

    @Test
    fun nextAvailableNameHandlesCollisionsAndExtensions() {
        val existing = setOf("report.pdf", "report (1).pdf", "README")
        assertEquals("report (2).pdf", FilePaths.nextAvailableName("report.pdf") { it in existing })
        assertEquals("README (1)", FilePaths.nextAvailableName("README") { it in existing })
        assertEquals("fresh.txt", FilePaths.nextAvailableName("fresh.txt") { it in existing })
    }

    @Test
    fun sortEntriesKeepsFoldersFirstAndRespectsHidden() {
        val items = listOf(
            FileEntry(StorageType.LOCAL, "/a/z.txt", "z.txt", false, 100L, 10L),
            FileEntry(StorageType.LOCAL, "/a/.secret", ".secret", false, 500L, 20L),
            FileEntry(StorageType.LOCAL, "/a/Beta", "Beta", true, 0L, 5L),
            FileEntry(StorageType.LOCAL, "/a/a.pdf", "a.pdf", false, 900L, 30L),
        )
        val sorted = FilePaths.sortEntries(items, BrowserSort.NAME_ASC, showHidden = false)
        assertEquals(listOf("Beta", "a.pdf", "z.txt"), sorted.map { it.name })

        val bySize = FilePaths.sortEntries(items, BrowserSort.LARGEST, showHidden = true)
        assertEquals(listOf("Beta", "a.pdf", ".secret", "z.txt"), bySize.map { it.name })
    }

    @Test
    fun pathHelpersAndKindsWork() {
        assertEquals("invoice.pdf", FilePaths.name("/Docs/invoice.pdf"))
        assertEquals("/Docs", FilePaths.parent("/Docs/invoice.pdf"))
        assertEquals("/", FilePaths.parent("/Docs"))
        assertEquals("pdf", FilePaths.ext("Invoice.PDF"))
        assertEquals("", FilePaths.ext(".gitignore"))
        assertEquals("/music/rock", FilePaths.normalizeDav("music/rock/"))
        assertEquals(FileKind.APK, FileKind.ofName("Sorted-debug.apk"))
        assertEquals("1.5 MB", FilePaths.humanSize(1_572_864L))
        assertTrue(com.shigarui.sorted.storage.ApkInstaller.isInstallable("app-release.APK"))
        assertTrue(com.shigarui.sorted.storage.ApkInstaller.isInstallable("game.xapk"))
        assertTrue(com.shigarui.sorted.storage.ApkInstaller.isSplitBundle("bundle.apks"))
        assertFalse(com.shigarui.sorted.storage.ApkInstaller.isSplitBundle("app.apk"))
        assertFalse(com.shigarui.sorted.storage.ApkInstaller.isInstallable("notes.pdf"))
    }

    @Test
    fun shizukuProtectedPathDetectionAndListingParserWork() {
        assertTrue(ShizukuBridge.isProtectedAndroidDir("/storage/emulated/0/Android/data"))
        assertTrue(ShizukuBridge.isProtectedAndroidDir("/storage/emulated/0/Android/data/com.example.app/files"))
        assertTrue(ShizukuBridge.isProtectedAndroidDir("/storage/emulated/0/Android/obb"))
        assertFalse(ShizukuBridge.isProtectedAndroidDir("/storage/emulated/0/Android"))
        assertFalse(ShizukuBridge.isProtectedAndroidDir("/storage/emulated/0/Android/media"))
        assertFalse(ShizukuBridge.isProtectedAndroidDir("/storage/emulated/0/Download"))

        val raw = "1\t0\t1700000000000\tcom.example.app\t/storage/emulated/0/Android/data/com.example.app\n" +
            "0\t4096\t1700000001000\tsave.dat\t/storage/emulated/0/Android/data/com.example.app/save.dat\n"
        val parsed = ShizukuBridge.parseListingLines(raw)
        assertEquals(2, parsed.size)
        assertTrue(parsed[0].isDir)
        assertEquals("com.example.app", parsed[0].name)
        assertFalse(parsed[1].isDir)
        assertEquals(4096L, parsed[1].size)
        assertEquals("save.dat", parsed[1].name)
    }

    @Test
    fun localFolderCopyPreservesNestedTree() {
        val tempRoot = java.nio.file.Files.createTempDirectory("sorted_test").toFile()
        try {
            val src = java.io.File(tempRoot, "srcFolder").apply { mkdirs() }
            val sub = java.io.File(src, "nested").apply { mkdirs() }
            java.io.File(src, "a.txt").writeText("hello")
            java.io.File(sub, "b.txt").writeText("world")
            val destParent = java.io.File(tempRoot, "dest").apply { mkdirs() }

            val copied = com.shigarui.sorted.storage.LocalStorage.copyLocal(src.absolutePath, destParent.absolutePath)
            assertTrue(copied != null && copied.isDirectory)
            assertEquals("hello", java.io.File(copied!!, "a.txt").readText())
            assertEquals("world", java.io.File(copied, "nested/b.txt").readText())
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun transferProgressComputesByteAccurateFractionAndSpeed() {
        val scanning = com.shigarui.sorted.storage.TransferProgress(doneItems = 0, totalItems = 0, phase = "Scanning…")
        assertTrue(scanning.isIndeterminate)

        val midSingle = com.shigarui.sorted.storage.TransferProgress(
            doneItems = 0,
            totalItems = 1,
            bytesDone = 512L * 1024L,
            totalBytes = 1024L * 1024L,
            bytesPerSec = 2.5 * 1024.0 * 1024.0,
            currentName = "video.mp4",
        )
        assertFalse(midSingle.isIndeterminate)
        assertEquals(50, midSingle.percent)
        assertEquals("2.5 MB/s", FilePaths.humanSpeed(midSingle.bytesPerSec))
        assertEquals("512 KB/s", FilePaths.humanSpeed(512.0 * 1024.0))
    }

    @Test
    fun folderSizeIndexCodecAndLargestFolderSortWork() {
        val original = mapOf(
            "LOCAL:/a/Small" to com.shigarui.sorted.storage.FolderSizeInfo(1024L, 2, 0, 1700000000000L),
            "LOCAL:/a/Big" to com.shigarui.sorted.storage.FolderSizeInfo(50_000_000L, 42, 3, 1700000001000L),
        )
        val encoded = com.shigarui.sorted.storage.FolderSizeIndex.encode(original)
        val decoded = com.shigarui.sorted.storage.FolderSizeIndex.decode(encoded)
        assertEquals(original, decoded)

        val entries = listOf(
            FileEntry(StorageType.LOCAL, "/a/Small", "Small", true, 0L, 10L),
            FileEntry(StorageType.LOCAL, "/a/Big", "Big", true, 0L, 10L),
            FileEntry(StorageType.LOCAL, "/a/file.txt", "file.txt", false, 500L, 10L),
        )
        val sorted = FilePaths.sortEntries(
            entries,
            BrowserSort.LARGEST,
            showHidden = true,
            folderSizes = decoded.mapValues { it.value.bytes },
        )
        assertEquals(listOf("Big", "Small", "file.txt"), sorted.map { it.name })
    }

    @Test
    fun fileClipboardCutCopyAndClearWork() {
        val a = FileEntry(StorageType.LOCAL, "/a/b/doc.pdf", "doc.pdf", false, 100L)
        val b = FileEntry(StorageType.LOCAL, "/a/b/img.png", "img.png", false, 200L)
        com.shigarui.sorted.storage.FileClipboard.cut(listOf(a))
        val cutState = com.shigarui.sorted.storage.FileClipboard.state.value!!
        assertTrue(cutState.isCut)
        assertEquals("Cut: doc.pdf", cutState.summary)

        com.shigarui.sorted.storage.FileClipboard.copy(listOf(a, b))
        val copyState = com.shigarui.sorted.storage.FileClipboard.state.value!!
        assertFalse(copyState.isCut)
        assertEquals("Copied: 2 items", copyState.summary)

        com.shigarui.sorted.storage.FileClipboard.clear()
        assertEquals(null, com.shigarui.sorted.storage.FileClipboard.state.value)
    }

    @Test
    fun niagaraAlphabetIndexAndWaveMathWork() {
        assertEquals('#', com.shigarui.sorted.ui.AlphabetIndex.initialFor("2026_tax.pdf"))
        assertEquals('A', com.shigarui.sorted.ui.AlphabetIndex.initialFor(".android"))
        assertEquals('Z', com.shigarui.sorted.ui.AlphabetIndex.initialFor("zebra.txt"))

        // Folders-first sorted list with overlapping 'A' in both folders and standalone files
        val raw = listOf(
            FileEntry(StorageType.LOCAL, "/d/123", "123", true),
            FileEntry(StorageType.LOCAL, "/d/Alpha", "Alpha", true),
            FileEntry(StorageType.LOCAL, "/d/Beta", "Beta", true),
            FileEntry(StorageType.LOCAL, "/d/apple.txt", "apple.txt", false),
            FileEntry(StorageType.LOCAL, "/d/zebra.png", "zebra.png", false),
        )
        val sortedAsc = FilePaths.sortEntries(raw, BrowserSort.NAME_ASC, showHidden = true, foldersFirst = true)
        val twoZone = com.shigarui.sorted.ui.AlphabetIndex.build(sortedAsc, BrowserSort.NAME_ASC, foldersFirst = true)
        assertEquals(
            listOf(
                com.shigarui.sorted.ui.IndexSlot('#', 0, com.shigarui.sorted.ui.IndexGroup.FOLDERS),
                com.shigarui.sorted.ui.IndexSlot('A', 1, com.shigarui.sorted.ui.IndexGroup.FOLDERS),
                com.shigarui.sorted.ui.IndexSlot('B', 2, com.shigarui.sorted.ui.IndexGroup.FOLDERS),
                com.shigarui.sorted.ui.IndexSlot('A', 3, com.shigarui.sorted.ui.IndexGroup.FILES),
                com.shigarui.sorted.ui.IndexSlot('Z', 4, com.shigarui.sorted.ui.IndexGroup.FILES),
            ),
            twoZone,
        )
        // Target indices must sweep strictly forward from folders into standalone files
        assertEquals(twoZone.map { it.targetIndex }.sorted(), twoZone.map { it.targetIndex })

        val sortedDesc = FilePaths.sortEntries(raw, BrowserSort.NAME_DESC, showHidden = true, foldersFirst = true)
        val twoZoneDesc = com.shigarui.sorted.ui.AlphabetIndex.build(sortedDesc, BrowserSort.NAME_DESC, foldersFirst = true)
        assertEquals(listOf('B', 'A', '#', 'Z', 'A'), twoZoneDesc.map { it.letter })
        assertEquals(twoZoneDesc.map { it.targetIndex }.sorted(), twoZoneDesc.map { it.targetIndex })

        // Mixed mode interleaves folders & files alphabetically in a single zone
        val mixedSorted = FilePaths.sortEntries(raw, BrowserSort.NAME_ASC, showHidden = true, foldersFirst = false)
        assertEquals(listOf("123", "Alpha", "apple.txt", "Beta", "zebra.png"), mixedSorted.map { it.name })
        val mixedSlots = com.shigarui.sorted.ui.AlphabetIndex.build(mixedSorted, BrowserSort.NAME_ASC, foldersFirst = false)
        assertEquals(listOf('#' to 0, 'A' to 1, 'B' to 3, 'Z' to 4), mixedSlots.map { it.letter to it.targetIndex })
        assertTrue(mixedSlots.all { it.group == com.shigarui.sorted.ui.IndexGroup.MIXED })

        // Large directory (26 folder initials + 26 file initials) compacts cleanly to <= 28 slots preserving endpoints
        val bigDirs = ('A'..'Z').map { ch -> FileEntry(StorageType.LOCAL, "/big/$ch", "${ch}Dir", true) }
        val bigFiles = ('A'..'Z').map { ch -> FileEntry(StorageType.LOCAL, "/big/${ch}.txt", "${ch}file.txt", false) }
        val bigCombined = FilePaths.sortEntries(bigDirs + bigFiles, BrowserSort.NAME_ASC, showHidden = true, foldersFirst = true)
        val compacted = com.shigarui.sorted.ui.AlphabetIndex.build(bigCombined, BrowserSort.NAME_ASC, foldersFirst = true, maxSlots = 28)
        assertTrue(compacted.size <= 28)
        val compactedDirs = compacted.filter { it.group == com.shigarui.sorted.ui.IndexGroup.FOLDERS }
        val compactedFiles = compacted.filter { it.group == com.shigarui.sorted.ui.IndexGroup.FILES }
        assertEquals('A', compactedDirs.first().letter)
        assertEquals('Z', compactedDirs.last().letter)
        assertEquals('A', compactedFiles.first().letter)
        assertEquals('Z', compactedFiles.last().letter)
        assertEquals(compacted.map { it.targetIndex }.sorted(), compacted.map { it.targetIndex })

        // Wave peaks at active slot and tapers smoothly on neighbors
        val peak = com.shigarui.sorted.ui.AlphabetIndex.waveWeight(5, 5f)
        val neighbor = com.shigarui.sorted.ui.AlphabetIndex.waveWeight(4, 5f)
        val far = com.shigarui.sorted.ui.AlphabetIndex.waveWeight(0, 5f)
        assertTrue(peak > 0.99f)
        assertTrue(neighbor in 0.5f..0.9f)
        assertEquals(0f, far, 0.001f)
    }

    @Test
    fun collapsibleBarsHelpIsSearchableAndIncludesBothControllerShortcuts() {
        val manual = com.shigarui.sorted.ui.ManualContent
        val entry = manual.filterSections("headers and footers").single { it.id == "files" }.entries.single()
        for (term in listOf("R2", "L3", "bottom tabs", "restore", "both panes", "remembers")) {
            assertTrue(term, entry.body.contains(term))
        }
    }

    private fun entry(name: String, dir: String = "/sd/in", isDir: Boolean = false, storage: StorageType = StorageType.LOCAL) =
        FileEntry(storage, "$dir/$name", name, isDir)

    @Test
    fun multiSelectExtractKeepsOnlyLocalArchives() {
        val marked = listOf(
            entry("a.zip"), entry("notes.txt"), entry("folder.zip", isDir = true),
            entry("b.7z"), entry("c.tar.gz"), entry("remote.zip", storage = StorageType.NAS_WEBDAV),
        )
        assertEquals(listOf("a.zip", "b.7z", "c.tar.gz"), extractableArchives(marked).map { it.name })
        assertTrue(extractableArchives(listOf(entry("notes.txt"))).isEmpty())
    }

    @Test
    fun multiSelectExtractSkipsLaterRarVolumes() {
        val marked = listOf(entry("game.part1.rar"), entry("game.part2.rar"), entry("game.part3.rar"), entry("solo.rar"))
        assertEquals(listOf("game.part1.rar", "solo.rar"), extractableArchives(marked).map { it.name })
        assertEquals(listOf("/sd/out/game", "/sd/out/solo"), extractJobsFor(marked, "/sd/out").map { it.destDir.replace('\\', '/') })
    }

    @Test
    fun collapsedBarsAreStoredAsAKeyList() {
        val bars = com.shigarui.sorted.ui.CollapsedBars
        var stored = ""
        assertFalse(bars.contains(stored, "files"))
        stored = bars.with(stored, "files", true)
        stored = bars.with(stored, "tabs", true)
        stored = bars.with(stored, "files", true) // no duplicate
        assertEquals("tabs,files", stored)
        assertTrue(bars.contains(stored, "files") && bars.contains(stored, "tabs"))
        assertFalse(bars.contains(stored, "file")) // exact keys only
        stored = bars.with(stored, "tabs", false)
        assertEquals("files", stored)
        assertEquals("", bars.with(stored, "files", false))
        assertEquals("", bars.with("", "rules", false))
    }

    @Test
    fun multiSelectExtractMakesOneFolderPerArchiveInTheDestination() {
        val marked = listOf(entry("photos.zip"), entry("src.tar.gz"), entry("game.part1.rar"), entry("readme.md"))
        val jobs = extractJobsFor(marked, "/sd/out")
        assertEquals(
            listOf("/sd/in/photos.zip", "/sd/in/src.tar.gz", "/sd/in/game.part1.rar"),
            jobs.map { it.archivePath },
        )
        assertEquals(
            listOf("/sd/out/photos", "/sd/out/src", "/sd/out/game"),
            jobs.map { it.destDir.replace('\\', '/') },
        )
        assertTrue(jobs.all { it.entries == null })
    }

    @Test
    fun multiSelectExtractIsInTheManual() {
        val body = com.shigarui.sorted.ui.ManualContent.filterSections("several archives at once")
            .single { it.id == "files" }.entries.single().body
        assertTrue(body.contains("Extract archives here"))
    }

    @Test
    fun obtainiumCreditIsSearchableAndLinksToUpstream() {
        val credits = com.shigarui.sorted.ui.ManualContent.filterSections("Obtainium").single { it.id == "credits" }
        val entry = credits.entries.single { it.heading.contains("Obtainium") }
        assertTrue(entry.body.contains("ImranR98 and contributors"))
        assertTrue(entry.body.contains("GPL-3.0"))
        assertEquals("https://github.com/ImranR98/Obtainium", entry.copyValue)
    }

    @Test
    fun appUpdateManualIsSearchable() {
        val manual = com.shigarui.sorted.ui.ManualContent
        val chapter = manual.sections.single { it.id == "app_updates" }
        assertTrue(chapter.title.contains("App Updates"))
        for (query in listOf("GitHub importer", "Retro gaming", "Android hints", "GPU drivers",
            "Obtainium", "older-release fallback", "Require charging", "Minimum release age", "Remember variant",
            "Review downloads", "Stop tracking and forget signer", "Sync both lists")) {
            assertTrue(query, manual.filterSections(query).any { it.id == chapter.id })
        }
        assertTrue(manual.filterSections("Disc tools").any { it.id == "games" })
    }

    @Test
    fun manualContentSearchFiltersChaptersAccurately() {
        val all = com.shigarui.sorted.ui.ManualContent.filterSections("")
        assertEquals(12, all.size)
        assertEquals(all.size, all.map { it.id }.distinct().size)
        assertTrue(com.shigarui.sorted.ui.ManualContent.filterSections("SortedTrash").any { it.id == "search_undo" })

        val driveMatches = com.shigarui.sorted.ui.ManualContent.filterSections("bearer token")
        assertTrue(driveMatches.any { it.id == "sync" })

        val niagaraMatches = com.shigarui.sorted.ui.ManualContent.filterSections("Niagara")
        assertTrue(niagaraMatches.any { it.id == "files" })

        val licenseMatches = com.shigarui.sorted.ui.ManualContent.filterSections("LGPL")
        assertTrue(licenseMatches.any { it.id == "credits" })

        val none = com.shigarui.sorted.ui.ManualContent.filterSections("xyzzynotfound999")
        assertTrue(none.isEmpty())
    }
}
