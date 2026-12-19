package com.shigarui.sorted

import com.shigarui.sorted.storage.ArchiveFormat
import com.shigarui.sorted.storage.ArchiveFs
import com.shigarui.sorted.storage.CompressionLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ArchiveFsTest {

    @Test
    fun archiveFormatDetectsAllSupportedExtensions() {
        assertEquals(ArchiveFormat.ZIP, ArchiveFormat.detect("files.zip"))
        assertEquals(ArchiveFormat.ZIP, ArchiveFormat.detect("/path/to/Archive.ZIP"))
        assertEquals(ArchiveFormat.RAR, ArchiveFormat.detect("backup.rar"))
        assertEquals(ArchiveFormat.SEVEN_Z, ArchiveFormat.detect("data.7z"))
        assertEquals(ArchiveFormat.TAR, ArchiveFormat.detect("archive.tar"))
        assertEquals(ArchiveFormat.TAR_GZ, ArchiveFormat.detect("archive.tar.gz"))
        assertEquals(ArchiveFormat.TAR_GZ, ArchiveFormat.detect("archive.tgz"))
        assertEquals(ArchiveFormat.TAR_GZ, ArchiveFormat.detect("archive.gz"))
        assertEquals(ArchiveFormat.TAR_BZ2, ArchiveFormat.detect("archive.tar.bz2"))
        assertEquals(ArchiveFormat.TAR_BZ2, ArchiveFormat.detect("archive.tbz2"))
        assertEquals(ArchiveFormat.TAR_BZ2, ArchiveFormat.detect("archive.bz2"))
        assertEquals(ArchiveFormat.TAR_XZ, ArchiveFormat.detect("archive.tar.xz"))
        assertEquals(ArchiveFormat.TAR_XZ, ArchiveFormat.detect("archive.txz"))
        assertEquals(ArchiveFormat.TAR_XZ, ArchiveFormat.detect("archive.xz"))
        assertNull(ArchiveFormat.detect("readme.txt"))
        assertNull(ArchiveFormat.detect("photo.png"))
    }

    @Test
    fun isBrowsableArchiveAcceptsCorrectExtensions() {
        assertTrue(ArchiveFs.isBrowsableArchive("backup.zip"))
        assertTrue(ArchiveFs.isBrowsableArchive("game.rar"))
        assertTrue(ArchiveFs.isBrowsableArchive("data.7z"))
        assertTrue(ArchiveFs.isBrowsableArchive("files.tar"))
        assertTrue(ArchiveFs.isBrowsableArchive("log.tar.gz"))
        assertTrue(ArchiveFs.isBrowsableArchive("log.tgz"))
        assertTrue(ArchiveFs.isBrowsableArchive("src.tar.bz2"))
        assertTrue(ArchiveFs.isBrowsableArchive("src.tbz2"))
        assertTrue(ArchiveFs.isBrowsableArchive("code.tar.xz"))
        assertTrue(ArchiveFs.isBrowsableArchive("code.txz"))
        assertFalse(ArchiveFs.isBrowsableArchive("readme.txt"))
        assertFalse(ArchiveFs.isBrowsableArchive("app.apk"))
        assertFalse(ArchiveFs.isBrowsableArchive("disc.iso"))
    }

    @Test
    fun compressionLevelsMapToCorrectDeflaterValues() {
        assertEquals(Deflater.NO_COMPRESSION, CompressionLevel.STORE.deflateLevel)
        assertEquals(Deflater.BEST_SPEED, CompressionLevel.FASTEST.deflateLevel)
        assertEquals(Deflater.DEFAULT_COMPRESSION, CompressionLevel.NORMAL.deflateLevel)
        assertEquals(Deflater.BEST_COMPRESSION, CompressionLevel.BEST.deflateLevel)
    }

    @Test
    fun listAndExtractZipRoundTrip() {
        val tempDir = java.nio.file.Files.createTempDirectory("sorted_archive_test").toFile()
        try {
            val zipFile = File(tempDir, "test.zip")
            ZipOutputStream(zipFile.outputStream().buffered()).use { zos ->
                zos.putNextEntry(ZipEntry("hello.txt"))
                zos.write("Hello, World!".toByteArray())
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("sub/"))
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("sub/nested.txt"))
                zos.write("Nested content".toByteArray())
                zos.closeEntry()
            }

            val rootEntries = ArchiveFs.listArchive(zipFile.absolutePath, "")
            assertEquals(2, rootEntries.size)
            val names = rootEntries.map { it.name }.toSet()
            assertTrue("hello.txt" in names)
            assertTrue("sub" in names)
            assertTrue(rootEntries.first { it.name == "sub" }.isDir)

            val subEntries = ArchiveFs.listArchive(zipFile.absolutePath, "sub")
            assertEquals(1, subEntries.size)
            assertEquals("nested.txt", subEntries[0].name)

            val extractDir = File(tempDir, "extracted")
            val count = ArchiveFs.extractAll(zipFile.absolutePath, extractDir.absolutePath)
            assertEquals(2, count)
            assertEquals("Hello, World!", File(extractDir, "hello.txt").readText())
            assertEquals("Nested content", File(extractDir, "sub/nested.txt").readText())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun createZipProducesValidArchive() {
        val tempDir = java.nio.file.Files.createTempDirectory("sorted_zip_create").toFile()
        try {
            val srcFile = File(tempDir, "source.txt").apply { writeText("zip me up") }
            val destZip = File(tempDir, "output.zip")

            ArchiveFs.createZip(
                listOf(srcFile.absolutePath),
                destZip.absolutePath,
                CompressionLevel.NORMAL,
            )

            assertTrue(destZip.exists())
            assertTrue(destZip.length() > 0)

            val entries = ArchiveFs.listArchive(destZip.absolutePath, "")
            assertEquals(1, entries.size)
            assertEquals("source.txt", entries[0].name)

            val cacheDir = File(tempDir, "cache")
            val extracted = ArchiveFs.extractSingleToCache(destZip.absolutePath, "source.txt", cacheDir)
            assertEquals("zip me up", extracted.readText())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun extractSelectedExtractsOnlyChosenEntries() {
        val tempDir = java.nio.file.Files.createTempDirectory("sorted_extract_sel").toFile()
        try {
            val zipFile = File(tempDir, "multi.zip")
            ZipOutputStream(zipFile.outputStream().buffered()).use { zos ->
                zos.putNextEntry(ZipEntry("keep.txt"))
                zos.write("keep".toByteArray())
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("skip.txt"))
                zos.write("skip".toByteArray())
                zos.closeEntry()
            }

            val destDir = File(tempDir, "out")
            val count = ArchiveFs.extractSelected(
                zipFile.absolutePath,
                listOf("keep.txt"),
                destDir.absolutePath,
            )
            assertEquals(1, count)
            assertTrue(File(destDir, "keep.txt").exists())
            assertFalse(File(destDir, "skip.txt").exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun extractAllStopsWhenCancelled() {
        val tempDir = java.nio.file.Files.createTempDirectory("sorted_extract_cancel").toFile()
        try {
            val zipFile = File(tempDir, "three.zip")
            ZipOutputStream(zipFile.outputStream().buffered()).use { zos ->
                for (n in listOf("a.txt", "b.txt", "c.txt")) {
                    zos.putNextEntry(ZipEntry(n))
                    zos.write(n.toByteArray())
                    zos.closeEntry()
                }
            }

            val destDir = File(tempDir, "out")
            var progressCalls = 0
            var cancel = false
            try {
                ArchiveFs.extractAll(
                    zipFile.absolutePath,
                    destDir.absolutePath,
                    onProgress = { _, _, _ -> progressCalls++; cancel = true },
                    isCancelled = { cancel },
                )
                throw AssertionError("expected cancellation")
            } catch (_: java.util.concurrent.CancellationException) {
            }
            assertEquals(1, progressCalls)
            assertFalse(File(destDir, "c.txt").exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun createZipReportsBytesAndDeletesPartialZipOnCancel() {
        val tempDir = java.nio.file.Files.createTempDirectory("sorted_zip_cancel").toFile()
        try {
            val src = File(tempDir, "src").apply { mkdirs() }
            File(src, "one.bin").writeBytes(ByteArray(200_000) { it.toByte() })
            File(src, "two.bin").writeBytes(ByteArray(200_000) { (it * 3).toByte() })

            var lastBytes = 0L
            var total = 0L
            val ok = File(tempDir, "ok.zip")
            ArchiveFs.createZip(listOf(src.absolutePath), ok.absolutePath, onBytes = { d, t -> lastBytes = d; total = t })
            assertEquals(400_000L, total)
            assertEquals(400_000L, lastBytes)
            assertTrue(ok.length() > 0)

            val cancelled = File(tempDir, "cancelled.zip")
            try {
                ArchiveFs.createZip(listOf(src.absolutePath), cancelled.absolutePath, isCancelled = { true })
                throw AssertionError("expected cancellation")
            } catch (_: java.util.concurrent.CancellationException) {
            }
            assertFalse(cancelled.exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
