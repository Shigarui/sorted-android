package com.shigarui.sorted.ui

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlin.math.sqrt

internal enum class DocumentKind { PDF, TXT, MD }

internal fun documentKind(extension: String): DocumentKind? = when (extension.lowercase()) {
    "pdf" -> DocumentKind.PDF
    "txt" -> DocumentKind.TXT
    "md", "markdown" -> DocumentKind.MD
    else -> null
}

internal const val TEXT_LIMIT = 4 * 1024 * 1024
internal const val PDF_CACHE_LIMIT = 128 * 1024 * 1024

internal fun copyDocument(input: InputStream, output: OutputStream, limit: Int, check: () -> Unit) {
    val buffer = ByteArray(64 * 1024)
    var remaining = limit
    while (true) {
        check()
        val n = input.read(buffer)
        if (n < 0) return
        if (n > remaining) throw IOException("Document exceeds the reader limit. Try Open with…")
        output.write(buffer, 0, n)
        remaining -= n
    }
}

internal fun decodeDocument(bytes: ByteArray): String {
    val charset = if (bytes.size >= 2 &&
        ((bytes[0] == (-1).toByte() && bytes[1] == (-2).toByte()) ||
            (bytes[0] == (-2).toByte() && bytes[1] == (-1).toByte()))) Charsets.UTF_16 else Charsets.UTF_8
    return bytes.toString(charset).removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
}

internal data class ReaderLine(val raw: String, val code: Boolean, val fence: Boolean)

internal fun readerLines(text: String, markdown: Boolean): List<ReaderLine> = buildList {
    var marker: String? = null
    for (line in text.lineSequence()) {
        val trimmed = line.trimStart()
        val start = if (markdown) listOf("```", "~~~").find { trimmed.startsWith(it) } else null
        val fence = start != null && (marker == null || marker == start)
        if (fence) marker = if (marker == null) start else null
        if (size >= 100_000) throw IOException("Too many lines. Try Open with…")
        if (line.length <= 4096) add(ReaderLine(line, marker != null, fence))
        else {
            var pos = 0
            while (pos < line.length) {
                var end = minOf(pos + 4096, line.length)
                if (end < line.length && line[end - 1].isHighSurrogate()) end--
                add(ReaderLine(line.substring(pos, end), marker != null, fence && pos == 0))
                pos = end
            }
        }
    }
}

// Bound the allocation even for unusually tall pages or very high zoom.
internal fun pageSize(width: Int, height: Int, target: Int): Pair<Int, Int> {
    require(width > 0 && height > 0)
    val scale = minOf(target.toDouble() / width, 4096.0 / maxOf(width, height),
        sqrt(4_000_000.0 / width / height))
    return (width * scale).toInt().coerceAtLeast(1) to (height * scale).toInt().coerceAtLeast(1)
}
