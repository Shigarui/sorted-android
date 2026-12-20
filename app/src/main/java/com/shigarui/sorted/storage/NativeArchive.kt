package com.shigarui.sorted.storage

import com.shigarui.sorted.AppLog
import com.shigarui.sorted.data.ConflictPolicy
import net.sf.sevenzipjbinding.ExtractAskMode
import net.sf.sevenzipjbinding.ExtractOperationResult
import net.sf.sevenzipjbinding.IArchiveExtractCallback
import net.sf.sevenzipjbinding.ISequentialOutStream
import net.sf.sevenzipjbinding.PropID
import net.sf.sevenzipjbinding.SevenZip
import net.sf.sevenzipjbinding.impl.RandomAccessFileInStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile

/**
 * Native 7-Zip JNI extraction via sevenzipjbinding (same approach as Solid Explorer).
 * Decompresses in native C++ memory — no Java heap OOM on large solid-compressed archives.
 * Isolated in its own class so the JVM only loads sevenzipjbinding classes on first use,
 * allowing ArchiveFs to fall back to pure-Java extraction when the native lib is unavailable.
 */
internal object NativeArchive {

    fun list(path: String): List<ArchiveEntry> {
        val raf = RandomAccessFile(path, "r")
        try {
            val archive = SevenZip.openInArchive(null, RandomAccessFileInStream(raf))
            try {
                val count = archive.numberOfItems
                val entries = mutableListOf<ArchiveEntry>()
                for (i in 0 until count) {
                    val p = (archive.getProperty(i, PropID.PATH) as? String)
                        ?.replace('\\', '/')?.trimEnd('/') ?: continue
                    entries += ArchiveEntry(
                        path = p,
                        name = FilePaths.name(p),
                        isDir = archive.getProperty(i, PropID.IS_FOLDER) as? Boolean ?: false,
                        size = (archive.getProperty(i, PropID.SIZE) as? Long) ?: 0L,
                        compressedSize = (archive.getProperty(i, PropID.PACKED_SIZE) as? Long) ?: 0L,
                        modifiedMs = (archive.getProperty(i, PropID.LAST_MODIFICATION_TIME)
                            as? java.util.Date)?.time ?: 0L,
                    )
                }
                return entries
            } finally {
                archive.close()
            }
        } catch (e: net.sf.sevenzipjbinding.SevenZipException) {
            throw IOException("Failed to read archive: ${e.message}", e)
        } finally {
            raf.close()
        }
    }

    fun extractEntry(archivePath: String, entryPath: String, outFile: File) {
        val raf = RandomAccessFile(archivePath, "r")
        try {
            val archive = SevenZip.openInArchive(null, RandomAccessFileInStream(raf))
            try {
                val count = archive.numberOfItems
                val normalizedTarget = entryPath.replace('\\', '/')
                var targetIndex = -1
                for (i in 0 until count) {
                    val p = (archive.getProperty(i, PropID.PATH) as? String)
                        ?.replace('\\', '/')?.trimEnd('/')
                    if (p == normalizedTarget) { targetIndex = i; break }
                }
                if (targetIndex < 0) throw IOException("Entry not found in archive: $entryPath")

                outFile.parentFile?.mkdirs()
                var fos: FileOutputStream? = null
                try {
                    archive.extract(intArrayOf(targetIndex), false, object : IArchiveExtractCallback {
                        override fun getStream(index: Int, extractAskMode: ExtractAskMode): ISequentialOutStream? {
                            if (extractAskMode != ExtractAskMode.EXTRACT) return null
                            fos = FileOutputStream(outFile)
                            return ISequentialOutStream { data -> fos!!.write(data); data.size }
                        }
                        override fun prepareOperation(extractAskMode: ExtractAskMode) {}
                        override fun setOperationResult(result: ExtractOperationResult) {
                            fos?.close(); fos = null
                        }
                        override fun setTotal(total: Long) {}
                        override fun setCompleted(complete: Long) {}
                    })
                } finally {
                    fos?.close()
                }
            } finally {
                archive.close()
            }
        } catch (e: net.sf.sevenzipjbinding.SevenZipException) {
            throw IOException("Failed to extract entry: ${e.message}", e)
        } finally {
            raf.close()
        }
    }

    fun extractAll(
        archivePath: String,
        dest: File,
        canonicalDest: String,
        conflict: ConflictPolicy,
        onProgress: ((Int, Int, String) -> Unit)?,
        onBytes: ((Long, Long) -> Unit)?,
        isCancelled: () -> Boolean,
    ): Int {
        val raf = RandomAccessFile(archivePath, "r")
        var cancelled = false
        try {
            val archive = SevenZip.openInArchive(null, RandomAccessFileInStream(raf))
            try {
                val count = archive.numberOfItems
                var totalFiles = 0
                for (i in 0 until count) {
                    if (archive.getProperty(i, PropID.IS_FOLDER) as? Boolean != true) totalFiles++
                }

                var done = 0
                var totalBytes = 0L
                val failed = mutableListOf<String>()
                var currentFos: FileOutputStream? = null
                var currentFile: File? = null
        var destination: File? = null

                try {
                    archive.extract(null, false, object : IArchiveExtractCallback {
                        override fun getStream(index: Int, extractAskMode: ExtractAskMode): ISequentialOutStream? {
                            currentFos?.close(); currentFos = null; currentFile = null
                            if (extractAskMode != ExtractAskMode.EXTRACT) return null

                            val path = (archive.getProperty(index, PropID.PATH) as? String)
                                ?.replace('\\', '/') ?: return null
                            val isDir = archive.getProperty(index, PropID.IS_FOLDER) as? Boolean ?: false
                            val outFile = File(dest, path)
                            ArchiveFs.zipSlipGuard(outFile, canonicalDest)

                            if (isDir) { outFile.mkdirs(); return null }

                            val target = ArchiveFs.resolveConflict(outFile, conflict) ?: return null
                            target.parentFile?.mkdirs()
                    destination = target
                    val tmp = File.createTempFile(".sorted-extract-", ".tmp", target.parentFile)
                    currentFile = tmp
                    currentFos = FileOutputStream(tmp)
                            return ISequentialOutStream { data ->
                                if (isCancelled()) {
                                    cancelled = true
                                    throw net.sf.sevenzipjbinding.SevenZipException("Cancelled")
                                }
                                currentFos!!.write(data); data.size
                            }
                        }

                        override fun prepareOperation(extractAskMode: ExtractAskMode) {}

                        override fun setOperationResult(result: ExtractOperationResult) {
                            currentFos?.close(); currentFos = null
                    val file = currentFile
                            if (file == null) return
                            if (result == ExtractOperationResult.OK) {
                        if (isCancelled()) throw java.util.concurrent.CancellationException()
                        ArchiveFs.commitEntry(file, destination!!, conflict)
                        currentFile = null
                        done++
                                onProgress?.invoke(done, totalFiles, destination.name)
                            } else {
                                file.delete()
                                failed += "${file.name} ($result)"
                                AppLog.w("ArchiveFs", "Failed to extract ${file.name}: $result")
                            }
                        }

                        override fun setTotal(total: Long) { totalBytes = total }
                        override fun setCompleted(complete: Long) { onBytes?.invoke(complete, totalBytes) }
                    })
                } catch (e: net.sf.sevenzipjbinding.SevenZipException) {
                    currentFos?.close(); currentFos = null
                    currentFile?.delete()
                    if (cancelled || isCancelled()) throw java.util.concurrent.CancellationException("Extraction cancelled")
                    throw e
                } finally {
                    currentFos?.close()
            currentFile?.delete()
                }

                if (failed.isNotEmpty()) {
                    throw IOException(
                        "Extracted $done of $totalFiles file(s); ${failed.size} failed: " +
                            failed.take(3).joinToString(", ")
                    )
                }
                return done
            } finally {
                archive.close()
            }
        } catch (e: net.sf.sevenzipjbinding.SevenZipException) {
            throw IOException("Failed to extract archive: ${e.message}", e)
        } finally {
            raf.close()
        }
    }
}
