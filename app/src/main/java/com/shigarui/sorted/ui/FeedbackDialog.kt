package com.shigarui.sorted.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import com.shigarui.sorted.AppLog
import com.shigarui.sorted.BuildConfig
import com.shigarui.sorted.Diagnostics
import com.shigarui.sorted.FeedbackReport
import com.shigarui.sorted.LogScrubber
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Settings → Send feedback: a feature request, problem or error with screenshots and the activity log.
 * Everything that leaves the phone goes through [LogScrubber] (the user's own text too); screenshots are re-encoded,
 * which drops photo location and other metadata. Sent with the Android share sheet or as a pre-filled GitHub issue.
 */
@Composable
internal fun FeedbackDialog(close: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var kind by remember { mutableStateOf(FeedbackReport.Kind.PROBLEM) }
    var title by remember { mutableStateOf("") }
    var details by remember { mutableStateOf("") }
    var steps by remember { mutableStateOf("") }
    var includeLog by remember { mutableStateOf(true) }
    var shots by remember { mutableStateOf(emptyList<Uri>()) }
    var busy by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf<FeedbackSender.Prepared?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(FeedbackReport.MAX_SCREENSHOTS)) { uris ->
        shots = (shots + uris).distinct().take(FeedbackReport.MAX_SCREENSHOTS)
    }
    fun form() = FeedbackSender.Form(kind, title, details, steps, includeLog, shots)
    fun task(label: String, block: suspend () -> Unit) {
        if (busy != null) return
        busy = label
        scope.launch {
            try {
                block()
            } catch (e: Exception) {
                AppLog.e("Feedback", "Couldn't prepare or send the report", e)
                toast(ctx, "Couldn't send the report: ${e.message}")
            } finally {
                busy = null
            }
        }
    }
    suspend fun prepared() = withContext(Dispatchers.IO) { FeedbackSender.prepare(ctx, form()) }
    val canSend = title.isNotBlank() || details.isNotBlank()

    Dialog(onDismissRequest = { if (preview != null) preview = null else if (busy == null) close() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        FullScreenDialogWindow()
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().imePadding()
                .background(Pal.Sheet).padding(horizontal = 14.dp, vertical = 6.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (preview != null) "What will be sent" else "Send feedback", style = MaterialTheme.typography.titleMedium, color = Pal.Text)
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { if (preview != null) preview = null else close() }, enabled = busy == null) {
                    Text(if (preview != null) "Back" else "Close")
                }
            }
            busy?.let {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(it, color = Pal.Silver, style = MaterialTheme.typography.bodySmall)
            }
            val shown = preview
            if (shown != null) {
                Text(
                    if (shown.removed.isEmpty()) "Nothing private was found to remove."
                    else "Removed before sending: " + shown.removed.entries.joinToString(", ") { "${it.value} ${it.key}" },
                    color = Pal.Silver, style = MaterialTheme.typography.bodySmall,
                )
                if (shown.screenshots.isNotEmpty()) {
                    Text("Plus ${shown.screenshots.size} screenshot(s), re-saved without location or camera details.", color = Pal.Silver, style = MaterialTheme.typography.bodySmall)
                }
                SelectionContainer(Modifier.weight(1f).fillMaxWidth().background(Pal.Graphite, RoundedCornerShape(8.dp)).padding(8.dp)) {
                    Text(
                        shown.body, color = Pal.Text, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()),
                    )
                }
                Spacer(Modifier.height(8.dp))
                SendButtons(
                    enabled = busy == null,
                    onShare = { task("Saving the report…") { FeedbackSender.share(ctx, shown) } },
                    onGithub = { task("Saving the report…") { FeedbackSender.openGithub(ctx, shown) } },
                )
            } else {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Tell us what went wrong or what you'd like. Nothing is sent until you pick an app or open GitHub.", color = Pal.Silver, style = MaterialTheme.typography.bodySmall)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FeedbackReport.Kind.entries.forEach { k ->
                            FilterChip(selected = kind == k, onClick = { kind = k }, label = { Text(k.label) })
                        }
                    }
                    OutlinedTextField(title, { title = it.take(120) }, label = { Text("Short title") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(
                        details, { details = it },
                        label = { Text(if (kind == FeedbackReport.Kind.FEATURE) "What should Sorted do?" else "What happened? What did you expect?") },
                        minLines = 4, modifier = Modifier.fillMaxWidth(),
                    )
                    if (kind != FeedbackReport.Kind.FEATURE) {
                        OutlinedTextField(steps, { steps = it }, label = { Text("Steps to make it happen again (optional)") }, minLines = 2, modifier = Modifier.fillMaxWidth())
                    }

                    Text("Screenshots (${shots.size}/${FeedbackReport.MAX_SCREENSHOTS})", color = Pal.Text, style = MaterialTheme.typography.titleSmall)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        shots.forEach { uri -> Thumbnail(uri) { shots = shots - uri } }
                        if (shots.size < FeedbackReport.MAX_SCREENSHOTS) {
                            FrostButton("Add screenshots", icon = Icons.Filled.AddPhotoAlternate) {
                                picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            }
                        }
                    }
                    Text("Take one with Power + Volume down before opening this screen. Tap a screenshot to remove it.", color = Pal.Silver, style = MaterialTheme.typography.bodySmall)

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Include the activity log", color = Pal.Text)
                            Text(
                                "Logins, passwords, keys, tokens, e-mail and IP addresses, and your saved NAS and connection details are removed first. What you type is checked too.",
                                color = Pal.Silver, style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Switch(includeLog, { includeLog = it })
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FrostButton("Preview", icon = Icons.Filled.Visibility, enabled = busy == null && canSend) {
                        task("Collecting and cleaning the report…") { preview = prepared() }
                    }
                    SendButtons(
                        enabled = busy == null && canSend,
                        onShare = { task("Collecting and cleaning the report…") { FeedbackSender.share(ctx, prepared()) } },
                        onGithub = { task("Collecting and cleaning the report…") { FeedbackSender.openGithub(ctx, prepared()) } },
                    )
                }
                if (!canSend) Text("Write a title or a description first.", color = Pal.Silver, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun SendButtons(enabled: Boolean, onShare: () -> Unit, onGithub: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AccentButton("Send…", icon = Icons.AutoMirrored.Filled.Send, enabled = enabled, onClick = onShare)
        FrostButton("GitHub issue", icon = Icons.Filled.OpenInBrowser, enabled = enabled, onClick = onGithub)
    }
}

@Composable
private fun Thumbnail(uri: Uri, remove: () -> Unit) {
    val ctx = LocalContext.current
    val bmp by produceState<ImageBitmap?>(null, uri) {
        value = withContext(Dispatchers.IO) { runCatching { FeedbackSender.decode(ctx, uri, 240)?.asImageBitmap() }.getOrNull() }
    }
    Box(Modifier.size(72.dp, 120.dp).clip(RoundedCornerShape(8.dp)).background(Pal.Graphite).clickable(onClick = remove)) {
        bmp?.let { Image(it, contentDescription = "Screenshot", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        Icon(Icons.Filled.Close, "Remove", tint = Pal.Text, modifier = Modifier.align(Alignment.TopEnd).padding(2.dp).size(18.dp).background(Pal.Sheet, RoundedCornerShape(50)))
    }
}

/** Builds, saves and sends a feedback report. */
internal object FeedbackSender {
    data class Form(
        val kind: FeedbackReport.Kind,
        val title: String,
        val details: String,
        val steps: String,
        val includeLog: Boolean,
        val screenshots: List<Uri>,
    )

    data class Prepared(
        val input: FeedbackReport.Input,
        val body: String,
        val removed: Map<String, Int>,
        val screenshots: List<File>,
        val fileName: String,
    )

    private const val SHOT_MAX_SIDE = 1600

    /** Blocking: collects the scrubbed log and re-encodes screenshots into cache/feedback. */
    fun prepare(ctx: Context, f: Form): Prepared {
        val terms = Diagnostics.privacyTerms()
        val removed = linkedMapOf<String, Int>()
        fun clean(s: String): String {
            val r = LogScrubber.scrubWithReport(s, terms)
            r.counts.forEach { (k, v) -> removed[k] = (removed[k] ?: 0) + v }
            return r.text
        }
        val title = clean(f.title)
        val details = clean(f.details)
        val steps = clean(f.steps)
        val log = if (f.includeLog) Diagnostics.collect(ctx, 1000).also { r ->
            r.counts.forEach { (k, v) -> removed[k] = (removed[k] ?: 0) + v }
        }.text else ""

        val dir = File(ctx.cacheDir, "feedback").apply { deleteRecursively(); mkdirs() }
        val files = f.screenshots.mapIndexedNotNull { i, uri ->
            runCatching {
                val bmp = decode(ctx, uri, SHOT_MAX_SIDE) ?: return@runCatching null
                File(dir, "screenshot-${i + 1}.jpg").also { out -> out.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) } }
            }.onFailure { AppLog.w("Feedback", "Skipped screenshot ${i + 1}: ${it.message}") }.getOrNull()
        }
        val input = FeedbackReport.Input(
            kind = f.kind, title = title, details = details, steps = steps,
            appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
            device = "Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL}",
            screenshotCount = files.size, log = log, removed = removed,
        )
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        return Prepared(input, FeedbackReport.body(input), removed, files, FeedbackReport.fileName(stamp))
    }

    /** Decodes an image scaled so its longer side is at most [maxSide] (pixels only: no EXIF survives re-encoding). */
    fun decode(ctx: Context, uri: Uri, maxSide: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        if (longest <= 0) return null
        var sample = 1
        while (longest / (sample * 2) >= maxSide) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
        val scale = maxSide.toFloat() / maxOf(bmp.width, bmp.height)
        if (scale >= 1f) return bmp
        return Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt().coerceAtLeast(1), (bmp.height * scale).toInt().coerceAtLeast(1), true)
            .also { if (it !== bmp) bmp.recycle() }
    }

    /** Saves the report to Download/Sorted and opens the share sheet with it and the screenshots. */
    suspend fun share(ctx: Context, p: Prepared) {
        val report = withContext(Dispatchers.IO) { Diagnostics.saveToDownloads(ctx, p.fileName, p.body) }
        val uris = arrayListOf(report)
        p.screenshots.forEach { uris += FileProvider.getUriForFile(ctx, ctx.packageName + ".files", it) }
        val send = Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
            type = if (uris.size == 1) "text/plain" else "*/*"
            putExtra(Intent.EXTRA_SUBJECT, FeedbackReport.subject(p.input))
            putExtra(Intent.EXTRA_TEXT, FeedbackReport.summary(p.input))
            if (uris.size == 1) putExtra(Intent.EXTRA_STREAM, report) else putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            clipData = ClipData.newRawUri("report", uris[0]).also { c -> uris.drop(1).forEach { c.addItem(ClipData.Item(it)) } }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        AppLog.i("Feedback", "Sharing a ${p.input.kind.label} report with ${p.screenshots.size} screenshot(s), log=${p.input.log.isNotEmpty()}")
        ctx.startActivity(Intent.createChooser(send, "Send feedback with…"))
    }

    /** Saves the report to Download/Sorted (to attach by hand) and opens a pre-filled GitHub issue. */
    suspend fun openGithub(ctx: Context, p: Prepared) {
        withContext(Dispatchers.IO) { Diagnostics.saveToDownloads(ctx, p.fileName, p.body) }
        AppLog.i("Feedback", "Opening a GitHub ${p.input.kind.label} issue")
        toast(ctx, "Report saved to Download/Sorted/${p.fileName}; attach it and any screenshots to the issue")
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(FeedbackReport.githubIssueUrl(p.input))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
