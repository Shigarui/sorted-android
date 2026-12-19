package com.shigarui.sorted.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val heading = Regex("^(#{1,6})\\s+")
private val bullet = Regex("^([-*+])\\s+")
private val inline = Regex("""\*\*([^*]+)\*\*|`([^`]+)`|\*([^*]+)\*|\[([^\]]+)]\(([^)]+)\)""")

// Only text spans. Never launch intents, fetch images or execute embedded HTML.
internal fun inlineMarkdown(value: String): AnnotatedString = buildAnnotatedString {
    var offset = 0
    for (match in inline.findAll(value)) {
        append(value.substring(offset, match.range.first))
        val groups = match.groupValues
        when {
            groups[1].isNotEmpty() -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(groups[1]) }
            groups[2].isNotEmpty() -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(groups[2]) }
            groups[3].isNotEmpty() -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(groups[3]) }
            else -> withStyle(SpanStyle(textDecoration = TextDecoration.Underline)) { append(groups[4]) }
        }
        offset = match.range.last + 1
    }
    append(value.substring(offset))
}

@Composable
internal fun DocumentLine(line: ReaderLine, raw: Boolean, size: Int) {
    if (raw || line.code || line.fence) {
        if (!raw && line.fence) Spacer(Modifier.height(6.dp))
        else Text(line.raw, Modifier.fillMaxWidth().then(if (raw) Modifier else Modifier.background(Pal.Graphite).padding(horizontal = 8.dp)),
            color = Pal.Text, fontFamily = FontFamily.Monospace, fontSize = size.sp, lineHeight = (size * 1.4f).sp)
        return
    }
    val value = line.raw.trimStart()
    if (value.isEmpty()) {
        Spacer(Modifier.height(10.dp))
        return
    }
    if (value.trimEnd() in listOf("---", "***", "___")) {
        HorizontalDivider(Modifier.padding(vertical = 8.dp), color = Pal.Dim)
        return
    }
    val level = heading.find(value)?.groupValues?.get(1)?.length ?: 0
    val quote = value.startsWith('>')
    val font = size * when (level) { 0 -> 1f; 1 -> 1.65f; 2 -> 1.38f; else -> 1.15f }
    val content = remember(value) {
        inlineMarkdown(when {
            level > 0 -> value.drop(level).trimStart()
            quote -> value.drop(1).trimStart()
            else -> value.replaceFirst(bullet, "• ")
        })
    }
    Text(content, Modifier.fillMaxWidth().padding(start = if (quote) 14.dp else 0.dp,
        top = if (level > 0) 8.dp else 0.dp, bottom = if (level > 0) 5.dp else 0.dp),
        color = when { level > 0 -> Pal.BlueLight; quote -> Pal.Silver; else -> Pal.Text },
        fontSize = font.sp, lineHeight = (font * 1.4f).sp,
        fontWeight = if (level > 0) FontWeight.Bold else FontWeight.Normal,
        fontStyle = if (quote) FontStyle.Italic else FontStyle.Normal)
}
