package com.shigarui.sorted.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.core.content.FileProvider
import com.shigarui.sorted.App
import com.shigarui.sorted.storage.FileKind
import java.io.File

fun toast(ctx: Context, msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()

/** Keys for the bars that can be collapsed; the choice is remembered across restarts. */
internal object CollapsedBars {
    const val FILES = "files"
    const val RULES = "rules"
    const val MANUAL = "manual"
    const val GAME_TOOLS = "game_tools"
    const val TABS = "tabs"
    const val READER = "reader"
    const val UPDATES = "updates"

    /** Pure helpers over the stored comma-separated list, so they can be unit-tested. */
    fun contains(stored: String, key: String): Boolean = stored.split(',').any { it == key }

    fun with(stored: String, key: String, collapsed: Boolean): String {
        val keys = stored.split(',').filter { it.isNotEmpty() && it != key }
        return (if (collapsed) keys + key else keys).joinToString(",")
    }
}

private class PersistedBarState(private val key: String) : MutableState<Boolean> {
    private val inner = mutableStateOf(App.prefs.isBarCollapsed(key))
    override var value: Boolean
        get() = inner.value
        set(v) {
            inner.value = v
            App.prefs.setBarCollapsed(key, v)
        }
    override fun component1(): Boolean = value
    override fun component2(): (Boolean) -> Unit = { value = it }
}

/** Collapsed state for a static bar that survives rotation and app restarts (stored in [com.shigarui.sorted.Prefs]). */
@Composable
internal fun rememberBarCollapsed(key: String): MutableState<Boolean> = remember(key) { PersistedBarState(key) }

/** The main window registers only the controls it actually displays, including after folding. */
internal class VisibleBars {
    val states = mutableListOf<MutableState<Boolean>>()

    fun toggle(): Boolean {
        if (states.isEmpty()) return false
        val collapse = states.any { !it.value }
        states.forEach { if (it.value != collapse) it.value = collapse }
        return true
    }
}

internal val LocalVisibleBars = staticCompositionLocalOf<VisibleBars?> { null }

@Composable
internal fun rememberMainBarCollapsed(key: String): MutableState<Boolean> {
    val state = rememberBarCollapsed(key)
    val bars = LocalVisibleBars.current
    DisposableEffect(bars, state) {
        bars?.states?.add(state)
        onDispose { bars?.states?.remove(state) }
    }
    return state
}

/** Point toward the edge to collapse, back toward the content to restore. */
@Composable
internal fun BarToggle(collapsed: Boolean, label: String, bottom: Boolean = false, onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Icon(
            if (collapsed == bottom) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
            if (collapsed) "Expand $label" else "Collapse $label",
            tint = if (collapsed) Pal.Mint else Pal.Silver,
        )
    }
}

fun copyToClipboard(ctx: Context, label: String, text: String) {
    val cm = ctx.getSystemService(ClipboardManager::class.java)
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
    toast(ctx, "Copied $label")
}

fun shareMarkdownFile(ctx: Context, fileName: String, content: String, subject: String = fileName) {
    val cleanName = (if (fileName.endsWith(".md", ignoreCase = true)) fileName else "$fileName.md")
        .replace(Regex("[^a-zA-Z0-9._-]"), "-")
    val dir = File(ctx.cacheDir, "share").apply { mkdirs() }
    val out = File(dir, cleanName)
    out.writeText(content.trimEnd() + "\n", Charsets.UTF_8)
    val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", out)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/markdown"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, subject)
        clipData = ClipData.newRawUri(cleanName, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    ctx.startActivity(Intent.createChooser(send, "Share $cleanName"))
}

fun fileKindIcon(kind: FileKind): ImageVector = when (kind) {
    FileKind.FOLDER -> Icons.Filled.Folder
    FileKind.IMAGE -> Icons.Filled.Image
    FileKind.VIDEO -> Icons.Filled.VideoFile
    FileKind.AUDIO -> Icons.Filled.AudioFile
    FileKind.DOC -> Icons.Filled.Description
    FileKind.ARCHIVE -> Icons.Filled.FolderZip
    FileKind.APK -> Icons.Filled.Android
    FileKind.CODE -> Icons.Filled.Code
    FileKind.OTHER -> Icons.AutoMirrored.Filled.InsertDriveFile
}

fun fileKindColor(kind: FileKind): Color = when (kind) {
    FileKind.FOLDER -> Pal.Gold
    FileKind.IMAGE -> Pal.Mint
    FileKind.VIDEO -> Pal.BlueLight
    FileKind.AUDIO -> Pal.RustLight
    FileKind.DOC -> Color(0xFF9AC5F4)
    FileKind.ARCHIVE -> Color(0xFFD9A066)
    FileKind.APK -> Color(0xFF8BE0A4)
    FileKind.CODE -> Color(0xFFB39DDB)
    FileKind.OTHER -> Pal.Silver
}

@Composable
fun TextPromptDialog(
    title: String,
    initial: String = "",
    label: String = "Name",
    confirm: String = "Save",
    singleLine: Boolean = true,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var v by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Pal.Sheet,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                v,
                { v = it },
                label = { Text(label) },
                singleLine = singleLine,
                minLines = if (singleLine) 1 else 3,
                modifier = Modifier.stickField(onCancel = onDismiss).fillMaxWidth(),
            )
        },
        confirmButton = { TextButton(onClick = { if (v.isNotBlank()) onConfirm(v.trim()) }) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
fun ConfirmDialog(
    title: String,
    body: String,
    confirm: String = "Delete",
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Pal.Sheet,
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirm, color = Pal.Coral) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
