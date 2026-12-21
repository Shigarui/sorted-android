package com.shigarui.sorted.ui

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.shigarui.sorted.App
import com.shigarui.sorted.data.StorageType
import com.shigarui.sorted.storage.ArchiveFs
import com.shigarui.sorted.storage.FileEntry
import com.shigarui.sorted.storage.ShizukuBridge
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

internal data class ReaderRequest(val entry: FileEntry, val kind: DocumentKind, val archive: String?)

@Composable
internal fun DocumentReader(request: ReaderRequest, close: () -> Unit) {
    val (entry, kind, archive) = request
    val pdf = kind == DocumentKind.PDF
    val md = kind == DocumentKind.MD
    val cache = LocalContext.current.cacheDir
    var converting by remember { mutableStateOf(false) }
    var source by remember { mutableStateOf<String?>(null) }
    var file by remember { mutableStateOf<File?>(null) }
    var lines by remember { mutableStateOf<List<ReaderLine>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var page by rememberSaveable { mutableIntStateOf(0) }
    var count by remember { mutableIntStateOf(0) }
    var size by rememberSaveable { mutableIntStateOf(if (pdf) 100 else 17) }
    var raw by rememberSaveable { mutableStateOf(!md) }
    var collapsed by rememberBarCollapsed(CollapsedBars.READER)
    val list = rememberLazyListState()
    val vertical = rememberScrollState()
    val horizontal = rememberScrollState()
    val focus = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    val step = with(LocalDensity.current) { 62.dp.toPx() }
    fun zoom(delta: Int) {
        size = if (pdf) (size + delta * 25).coerceIn(50, 300) else (size + delta * 2).coerceIn(11, 35)
    }
    fun turn(delta: Int) {
        if (pdf) page = (page + delta).coerceIn(0, (count - 1).coerceAtLeast(0))
        else scope.launch { list.scrollBy(delta * list.layoutInfo.viewportSize.height * .9f) }
    }

    LaunchedEffect(request) {
        var temp: File? = null
        try {
            val limit = if (pdf) PDF_CACHE_LIMIT else TEXT_LIMIT
            withContext(Dispatchers.IO) {
                val direct = entry.storage == StorageType.LOCAL && archive == null &&
                    !ShizukuBridge.isProtectedAndroidDir(entry.path)
                if (pdf && direct) {
                    file = File(entry.path)
                } else {
                    if (entry.size > limit) throw IOException("Too large for the reader. Try Open with…")
                    val stream = if (archive == null) App.storage.readerStream(entry) else {
                        val dir = kotlin.io.path.createTempDirectory(cache.toPath(), "reader-").toFile()
                        temp = dir
                        val context = currentCoroutineContext()
                        val extracted = ArchiveFs.extractSingleToCache(archive, entry.path, dir, limit.toLong()) { context.ensureActive() }
                        if (pdf) { file = extracted; return@withContext }
                        extracted.inputStream()
                    }
                    stream.use { input ->
                        val job = currentCoroutineContext()
                        if (pdf) {
                            val target = if (archive != null) File(temp, "document.pdf") else
                                File.createTempFile("reader-", ".pdf", cache).also { temp = it }
                            target.outputStream().use { copyDocument(input, it, limit) { job.ensureActive() } }
                            file = target
                        } else {
                            val bytes = ByteArrayOutputStream()
                            copyDocument(input, bytes, limit) { job.ensureActive() }
                            val decoded = decodeDocument(bytes.toByteArray())
                            if (md && '\u0000' in decoded) throw IOException("Binary file. Try Game Tools.")
                            lines = readerLines(decoded, md)
                            source = decoded
                        }
                    }
                }
            }
            awaitCancellation()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = "Couldn’t load this document. Check access or try Open with…"
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { temp?.deleteRecursively() }
        }
    }

    val ready = error == null && (source != null || file != null)
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        FullScreenDialogWindow()
        Column(Modifier.fillMaxSize().background(Pal.Sheet).safeDrawingPadding().padding(bottom = 12.dp).onPreviewKeyEvent { event ->
            val key = event.nativeKeyEvent
            if (key.keyCode == android.view.KeyEvent.KEYCODE_BUTTON_THUMBL) {
                if (key.action == android.view.KeyEvent.ACTION_DOWN && key.repeatCount == 0) collapsed = !collapsed
                return@onPreviewKeyEvent true
            }
            if (key.keyCode == android.view.KeyEvent.KEYCODE_BUTTON_THUMBR && ready) {
                if (key.action == android.view.KeyEvent.ACTION_DOWN && key.repeatCount == 0) converting = true
                return@onPreviewKeyEvent true
            }
            val cmd = Controller.map(key.keyCode, App.prefs.swapAB, App.prefs.swapXY) ?: return@onPreviewKeyEvent false
            if (key.action == android.view.KeyEvent.ACTION_DOWN) {
                when (cmd) {
                    Cmd.B -> close()
                    Cmd.UP, Cmd.DOWN -> scope.launch {
                        val distance = if (cmd == Cmd.UP) -step else step
                        if (pdf) vertical.scrollBy(distance) else list.scrollBy(distance)
                    }
                    Cmd.L -> turn(-1)
                    Cmd.R, Cmd.A -> turn(1)
                    Cmd.LEFT, Cmd.RIGHT -> {
                        val delta = if (cmd == Cmd.LEFT) -1 else 1
                        if (pdf && horizontal.maxValue > 0) scope.launch { horizontal.scrollBy(step * delta) }
                        else turn(delta)
                    }
                    Cmd.X, Cmd.L2 -> zoom(-1)
                    Cmd.Y, Cmd.R2 -> zoom(1)
                    Cmd.SELECT -> if (md && key.repeatCount == 0) raw = !raw
                    else -> return@onPreviewKeyEvent false
                }
            }
            true
        }.focusRequester(focus).focusable()) {
            if (converting) ConvertDialog(request, file, source) { converting = false }
            LaunchedEffect(converting) { if (!converting) runCatching { focus.requestFocus() } }
            if (!collapsed) Row(Modifier.fillMaxWidth().background(Pal.NavBar), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = close) { Icon(Icons.Default.Close, "Close reader", tint = Pal.Text) }
                Text(entry.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, color = Pal.Text)
                IconButton(onClick = { converting = true }, enabled = ready) {
                    Icon(Icons.Default.SwapHoriz, "Convert copy (R3)", tint = Pal.BlueLight)
                }
                if (md) TextButton(onClick = { raw = !raw }) { Text(if (raw) "Preview" else "Source", color = Pal.BlueLight) }
                IconButton(onClick = { zoom(-1) }) { Icon(Icons.Default.Remove, "Zoom out", tint = Pal.Text) }
                Text(if (pdf) "$size%" else "$size sp", color = Pal.Silver)
                IconButton(onClick = { zoom(1) }) { Icon(Icons.Default.Add, "Zoom in", tint = Pal.Text) }
            }
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                val content = lines
                val source = file
                when {
                    error != null -> Text(error.orEmpty(), Modifier.padding(16.dp), color = Pal.Text)
                    source != null -> PdfPage(source, page, size, vertical, horizontal, { count = it },
                        { error = "Can’t display this PDF. It may be locked or damaged." })
                    content != null -> LazyColumn(Modifier.fillMaxSize(), state = list,
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp)) {
                        items(content.size) { i -> DocumentLine(content[i], raw, size) }
                    }
                    else -> CircularProgressIndicator(color = Pal.BlueLight)
                }
            }
            Row(Modifier.fillMaxWidth().background(Pal.NavBar).padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (collapsed) {
                    IconButton(onClick = close) { Icon(Icons.Default.Close, "Close reader", tint = Pal.Text) }
                    Spacer(Modifier.weight(1f))
                } else Text("L3 hide bars · R3 convert · D-pad scroll · L/R page · X/Y size" + if (md) "   ·   Select view" else "",
                    Modifier.weight(1f), color = Pal.Silver, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                IconButton(onClick = { turn(-1) }, enabled = !pdf || page > 0) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Previous page")
                }
                Text(if (pdf) { if (count == 0) "PDF" else "${page + 1} / $count" }
                    else "${list.firstVisibleItemIndex + 1} / ${lines?.size ?: 0}",
                    modifier = Modifier.widthIn(max = 124.dp), color = Pal.Text, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
                IconButton(onClick = { turn(1) }, enabled = !pdf || page + 1 < count) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Next page")
                }
                BarToggle(collapsed, "reader bars", bottom = true) { collapsed = !collapsed }
            }
        }
    }
}

private val renderQueue = Dispatchers.IO.limitedParallelism(1)

@Composable
private fun PdfPage(file: File, page: Int, zoom: Int, vertical: ScrollState, horizontal: ScrollState,
                    onCount: (Int) -> Unit, onError: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val target = constraints.maxWidth * zoom / 100
        var bitmap by remember(file, page, target) { mutableStateOf<Bitmap?>(null) }
        LaunchedEffect(file, page, target) {
            try {
                vertical.scrollTo(0)
                horizontal.scrollTo(0)
                val (total, image) = withContext(renderQueue) {
                    val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                    val renderer = try { PdfRenderer(descriptor) } catch (e: Exception) {
                        descriptor.close()
                        throw e
                    }
                    renderer.use {
                        it.pageCount to it.openPage(page).use { sheet ->
                            val (w, h) = pageSize(sheet.width, sheet.height, target)
                            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
                                eraseColor(android.graphics.Color.WHITE)
                                sheet.render(this, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            }
                        }
                    }
                }
                onCount(total)
                bitmap = image
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                onError()
            }
        }
        val image = bitmap
        if (image == null) CircularProgressIndicator(Modifier.align(Alignment.Center), color = Pal.BlueLight)
        else Box(Modifier.verticalScroll(vertical).horizontalScroll(horizontal)) {
            val width = with(LocalDensity.current) { target.toDp() }
            Image(image.asImageBitmap(), "Page ${page + 1}",
                Modifier.width(width).height((width * image.height.toFloat() / image.width).coerceAtMost(12000.dp)),
                contentScale = ContentScale.FillBounds)
        }
    }
}
