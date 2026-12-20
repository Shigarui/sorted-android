package com.shigarui.sorted.ui

import android.graphics.Color
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import com.shigarui.sorted.App
import com.shigarui.sorted.data.StorageType
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.*

internal fun exportText(source: String, from: DocumentKind, to: DocumentKind): String {
    if (from == DocumentKind.MD) {
        val prefix = Regex("^ {0,3}(#{1,6}|>) +")
        return readerLines(source, true).filterNot { it.fence }.joinToString("\n") {
            if (it.code) it.raw else inlineMarkdown(it.raw.replaceFirst(prefix, "")).text
        }
    }
    if (to != DocumentKind.MD) return source
    // Preserve deliberate line breaks, including lists, in Markdown renderers.
    return source.lineSequence().joinToString("\n") { if (it.isBlank()) "" else it.trimEnd() + "  " }.trimEnd()
}

private fun extractPdf(file: File, job: Job, markdown: Boolean): String {
    require(Build.VERSION.SDK_INT >= 35) { "Reading PDF text requires Android 15 or newer." }
    val text = StringBuilder()
    var found = false
    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
        PdfRenderer(fd).use { pdf ->
            for (index in 0 until pdf.pageCount) {
                job.ensureActive()
                pdf.openPage(index).use { page ->
                    if (index > 0) text.append("\n\n")
                    if (markdown && pdf.pageCount > 1) text.append("## Page ${index + 1}\n\n")
                    for (block in page.textContents) {
                        if (block.text.isNotBlank()) found = true
                        require(text.length.toLong() + block.text.length < TEXT_LIMIT) { "Extracted text is too large." }
                        text.appendLine(block.text)
                    }
                }
            }
        }
    }
    require(found) { "No selectable text found. Scanned pages require OCR." }
    return text.toString()
}

private fun writePdf(text: String, output: File, job: Job) {
    val paint = TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textSize = 12f; color = Color.BLACK }
    val pdf = PdfDocument()
    try {
        var page: PdfDocument.Page? = null
        var number = 0
        var y = 40
        fun finish() { page?.let { pdf.finishPage(it) }; page = null }
        try {
            for (line in readerLines(text, false)) {
                job.ensureActive()
                val layout = StaticLayout.Builder.obtain(line.raw, 0, line.raw.length, paint, 515).setIncludePad(false).build()
                for (i in 0 until layout.lineCount) {
                    val top = layout.getLineTop(i)
                    val height = layout.getLineBottom(i) - top
                    if (page == null || y + height > 802) {
                        finish()
                        require(++number <= 500) { "PDF export is limited to 500 pages." }
                        page = pdf.startPage(PdfDocument.PageInfo.Builder(595, 842, number).create())
                        y = 40
                    }
                    val canvas = checkNotNull(page).canvas
                    canvas.save()
                    canvas.clipRect(40, y, 555, y + height)
                    canvas.translate(40f, (y - top).toFloat())
                    layout.draw(canvas)
                    canvas.restore()
                    y += height + 2
                }
            }
        } finally { finish() }
        output.outputStream().use { pdf.writeTo(it) }
    } finally { pdf.close() }
}

internal fun saveConversion(dir: File, name: String, target: DocumentKind, write: (File) -> Unit): File {
    dir.mkdirs()
    val tmp = File.createTempFile(".sorted-export-", ".tmp", dir)
    try {
        write(tmp)
        val stem = com.shigarui.sorted.storage.FilePaths.safeName(name).substringBeforeLast('.').ifBlank { "Document" }
        for (n in 0..999) {
            val suffix = if (n == 0) "" else " ($n)"
            val dest = File(dir, "$stem$suffix.${target.name.lowercase()}")
            if (dest.exists()) continue
            Files.move(tmp.toPath(), dest.toPath())
            return dest
        }
        error("No free output name.")
    } finally { tmp.delete() }
}

@Composable
internal fun ConvertDialog(request: ReaderRequest, pdf: File?, source: String?, close: () -> Unit) {
    val (entry, kind, archive) = request
    val local = entry.storage == StorageType.LOCAL && archive == null &&
        !com.shigarui.sorted.storage.ShizukuBridge.isProtectedAndroidDir(entry.path)
    val dir = if (local) File(entry.path).parentFile!! else
        android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val first = remember { FocusRequester() }
    AlertDialog(onDismissRequest = { if (!busy) close() }, containerColor = Pal.Sheet,
        title = { Text("Convert a copy") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(if (local) "Saves beside the original. Existing files are kept." else "Saves to Downloads on this device.")
                if (kind == DocumentKind.PDF) Text("Selectable text only. Images, scanned pages and layout are omitted.")
                if (kind == DocumentKind.MD) Text("Exports readable text without Markdown styling.")
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (message.isNotEmpty()) Text(message)
                listOf(DocumentKind.MD, DocumentKind.TXT, DocumentKind.PDF).filter { it != kind }.forEachIndexed { i, target ->
                    TextButton(enabled = !busy, modifier = Modifier.fillMaxWidth().then(if (i == 0) Modifier.focusRequester(first) else Modifier),
                        onClick = {
                            busy = true
                            message = ""
                            scope.launch {
                                try {
                                    val result = withContext(Dispatchers.IO) {
                                        val job = currentCoroutineContext().job
                                        val raw = source ?: extractPdf(checkNotNull(pdf), job, target == DocumentKind.MD)
                                        val text = exportText(raw, kind, target)
                                        job.ensureActive()
                                        saveConversion(dir, entry.name.substringAfterLast('/'), target) { temp ->
                                            if (target == DocumentKind.PDF) writePdf(text, temp, job) else temp.writeText(text)
                                            job.ensureActive()
                                        }
                                    }
                                    message = "Saved ${result.name}"
                                    App.leftPane.refresh()
                                    App.rightPane.refresh()
                                } catch (e: CancellationException) { throw e }
                                catch (e: Exception) { message = e.message ?: "Could not save a copy." }
                                finally { busy = false }
                            }
                        }) { Text(when (target) {
                            DocumentKind.MD -> "Markdown (.md)"
                            DocumentKind.TXT -> "Plain text (.txt)"
                            DocumentKind.PDF -> "PDF (.pdf)"
                        }) }
                }
            }
            FocusOnOpen(first)
        }, confirmButton = { TextButton(onClick = close, enabled = !busy) { Text("Close") } })
}
