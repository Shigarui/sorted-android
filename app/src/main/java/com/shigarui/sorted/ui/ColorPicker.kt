package com.shigarui.sorted.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.util.Locale

private class Hsva(var h: Float, var s: Float, var v: Float, var a: Float) {
    fun color(): Color = Color.hsv(h.coerceIn(0f, 359.99f), s.coerceIn(0f, 1f), v.coerceIn(0f, 1f), a.coerceIn(0f, 1f))

    companion object {
        fun of(c: Color): Hsva {
            val hsv = FloatArray(3)
            android.graphics.Color.colorToHSV(c.toArgb(), hsv)
            return Hsva(hsv[0], hsv[1], hsv[2], c.alpha)
        }
    }
}

fun Color.hex(): String = String.format(Locale.US, "#%08X", toArgb())

fun parseHex(text: String): Color? {
    val t = text.trim().removePrefix("#")
    val full = when (t.length) {
        3 -> "FF" + t.map { "$it$it" }.joinToString("")
        6 -> "FF$t"
        8 -> t
        else -> return null
    }
    return full.toLongOrNull(16)?.let { Color(it) }
}

private val SWATCHES = listOf(
    0xFFA54F20, 0xFF3270AD, 0xFF3E1B07, 0xFF0F2940, 0xFF244E5A, 0xFF541F11, 0xFF2C3033, 0xFF492F18,
    0xFFD07A45, 0xFF5B93CF, 0xFF7EC4B4, 0xFFEEF1F3, 0xFFC2C8CD, 0xFF8E979E, 0xFFFFFFFF, 0xFF000000,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ColorPickerDialog(title: String, initial: Color, default: Color, onDismiss: () -> Unit, onPick: (Color) -> Unit) {
    var hsva by remember { mutableStateOf(Hsva.of(initial)) }
    var tick by remember { mutableFloatStateOf(0f) }
    var hex by remember { mutableStateOf(initial.hex()) }
    fun changed(update: Boolean = true) { tick += 1f; if (update) hex = hsva.color().hex() }
    val current = remember(tick) { hsva.color() }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Pal.Sheet,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val hueColor = Color.hsv(hsva.h.coerceIn(0f, 359.99f), 1f, 1f)
                Canvas(
                    Modifier.fillMaxWidth().aspectRatio(1.4f).clip(RoundedCornerShape(12.dp))
                        .pointerInput(Unit) {
                            fun at(p: Offset) { hsva.s = (p.x / size.width).coerceIn(0f, 1f); hsva.v = 1f - (p.y / size.height).coerceIn(0f, 1f); changed() }
                            detectTapGestures { at(it) }
                        }
                        .pointerInput(Unit) {
                            detectDragGestures { change, _ ->
                                hsva.s = (change.position.x / size.width).coerceIn(0f, 1f)
                                hsva.v = 1f - (change.position.y / size.height).coerceIn(0f, 1f)
                                changed()
                            }
                        }
                ) {
                    tick.let { }
                    drawRect(Brush.horizontalGradient(listOf(Color.White, hueColor)))
                    drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black)))
                    val c = Offset(hsva.s * size.width, (1f - hsva.v) * size.height)
                    drawCircle(Color.White, 11.dp.toPx(), c, style = Stroke(3.dp.toPx()))
                    drawCircle(Color.Black.copy(alpha = 0.5f), 13.dp.toPx(), c, style = Stroke(1.dp.toPx()))
                }

                Text("Hue", style = MaterialTheme.typography.labelMedium)
                Bar(
                    fraction = hsva.h / 360f,
                    brush = Brush.horizontalGradient((0..6).map { Color.hsv(it * 59.99f, 1f, 1f) }),
                    tick = tick,
                ) { hsva.h = it * 359.99f; changed() }

                Text("Opacity ${(hsva.a * 100).toInt()}%", style = MaterialTheme.typography.labelMedium)
                Bar(
                    fraction = hsva.a,
                    brush = Brush.horizontalGradient(listOf(current.copy(alpha = 0f), current.copy(alpha = 1f))),
                    tick = tick, checker = true,
                ) { hsva.a = it; changed() }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Row(Modifier.clip(RoundedCornerShape(10.dp)).border(1.dp, Color.White.copy(alpha = 0.2f), RoundedCornerShape(10.dp))) {
                            Box(Modifier.size(40.dp).background(initial))
                            Box(Modifier.size(40.dp).background(current))
                        }
                        Text("before · after", style = MaterialTheme.typography.labelMedium)
                    }
                    Spacer(Modifier.width(12.dp))
                    OutlinedTextField(
                        hex, { t -> hex = t; parseHex(t)?.let { hsva = Hsva.of(it); changed(update = false) } },
                        label = { Text("Hex (#AARRGGBB)") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                        isError = parseHex(hex) == null, modifier = Modifier.stickField().weight(1f),
                    )
                }

                Text("Palette", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SWATCHES.forEach { l ->
                        val c = Color(l)
                        Box(
                            Modifier.size(32.dp).clip(CircleShape).background(c).border(1.dp, Color.White.copy(alpha = 0.25f), CircleShape)
                                .clickable { val a = hsva.a; hsva = Hsva.of(c).also { it.a = a }; changed() }
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onPick(current) }) { Text("Use color") } },
        dismissButton = {
            Row {
                TextButton(onClick = { hsva = Hsva.of(default); changed() }) { Text("Default") }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}

@Composable
private fun Bar(fraction: Float, brush: Brush, tick: Float, checker: Boolean = false, onChange: (Float) -> Unit) {
    Canvas(
        Modifier.fillMaxWidth().height(28.dp).clip(RoundedCornerShape(14.dp))
            .pointerInput(Unit) { detectTapGestures { onChange((it.x / size.width).coerceIn(0f, 1f)) } }
            .pointerInput(Unit) { detectDragGestures { ch, _ -> onChange((ch.position.x / size.width).coerceIn(0f, 1f)) } }
    ) {
        tick.let { }
        val r = CornerRadius(size.height / 2)
        if (checker) drawChecker()
        drawRoundRect(brush, cornerRadius = r)
        val x = fraction.coerceIn(0f, 1f) * size.width
        drawCircle(Color.White, size.height / 2 - 2.dp.toPx(), Offset(x.coerceIn(size.height / 2, size.width - size.height / 2), size.height / 2), style = Stroke(3.dp.toPx()))
    }
}

private fun DrawScope.drawChecker() {
    val sq = 7.dp.toPx()
    var y = 0f
    var row = 0
    while (y < size.height) {
        var x = 0f
        var col = 0
        while (x < size.width) {
            drawRect(if ((row + col) % 2 == 0) Color(0xFF9AA0A6) else Color(0xFF5F6368), Offset(x, y), Size(sq, sq))
            x += sq; col++
        }
        y += sq; row++
    }
}
