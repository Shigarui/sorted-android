package com.shigarui.sorted.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import android.view.WindowManager
import androidx.compose.ui.window.DialogProperties
import com.shigarui.sorted.App
import com.shigarui.sorted.storage.ApkInstaller
import com.shigarui.sorted.storage.LocalStorage
import kotlinx.coroutines.delay
import java.io.File

/** The wizard's steps, in order. Every one can be skipped. */
enum class SetupStep(val title: String) {
    WELCOME("Welcome"),
    STORAGE("Storage & deep access"),
    ANDROID_DATA("Android/data access without Shizuku"),
    TRASH("Trash"),
    RETROARCH("RetroArch"),
    BACKUPS("Backups"),
    FOLLOW_UPS("More you can set up"),
    DONE("You're set"),
}

/**
 * First-run setup: storage permissions, Android/data access with Sorted's own helper (no Shizuku), trash,
 * RetroArch, a first settings + Android/data backup, then a list of optional follow-ups and a pointer to the
 * manual. Opens once on first launch; Settings → Setup wizard and the Manual open it again.
 */
@Composable
fun SetupWizard(onClose: () -> Unit, onOpenManual: () -> Unit) {
    var step by remember { mutableStateOf(SetupStep.WELCOME) }
    val steps = SetupStep.entries
    val idx = steps.indexOf(step)
    fun finish() { App.prefs.setupDone = true; onClose() }
    fun next() { if (idx < steps.lastIndex) step = steps[idx + 1] else finish() }
    fun back() { if (idx > 0) step = steps[idx - 1] }

    // The main button keeps focus as the steps change, so a D-pad / A press never falls out of the wizard
    val primary = remember { FocusRequester() }

    // Back (or B on a controller) goes to the previous step; it never closes setup by accident
    // The wizard covers the whole screen and pads itself clear of the status bar, navigation / gesture bar, a
    // foldable's taskbar, camera cutouts and the keyboard, so the bottom buttons are always reachable. (A plain
    // full-width dialog sits between the bars but lays out at full height, so its bottom row fell off the screen.)
    Dialog(
        onDismissRequest = { back() },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false, dismissOnBackPress = true, decorFitsSystemWindows = false),
    ) {
        // Inside the dialog's own window, and repeated: the window may not have focus yet on the first try
        LaunchedEffect(step) { for (wait in listOf(100L, 250L, 500L, 900L)) { delay(wait); runCatching { primary.requestFocus() } } }
        FullScreenDialogWindow()
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.Center) {
          val m = WizardMetrics.forSize(maxWidth.value, maxHeight.value)
          Column(
            Modifier.widthIn(max = m.maxWidthDp.dp).fillMaxSize().padding(m.outerDp.dp)
                .background(Pal.Sheet, RoundedCornerShape(16.dp)).padding(m.innerDp.dp),
          ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (m.compact) {
                    // Short landscape phones: one line of header to leave room for the step itself
                    Text(step.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${idx + 1} / ${steps.size}", style = MaterialTheme.typography.labelMedium, color = Pal.Silver)
                } else {
                    Column(Modifier.weight(1f)) {
                        Text("Setup · step ${idx + 1} of ${steps.size}", style = MaterialTheme.typography.labelMedium, color = Pal.Silver)
                        Text(step.title, style = MaterialTheme.typography.titleLarge)
                    }
                }
                IconButton(onClick = ::finish) { Icon(Icons.Filled.Close, "Skip setup") }
            }
            LinearProgressIndicator(progress = { (idx + 1) / steps.size.toFloat() }, modifier = Modifier.fillMaxWidth().padding(vertical = if (m.compact) 4.dp else 8.dp))
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when (step) {
                    SetupStep.WELCOME -> WelcomeStep()
                    SetupStep.STORAGE -> StorageStep()
                    SetupStep.ANDROID_DATA -> AndroidDataStep()
                    SetupStep.TRASH -> TrashStep()
                    SetupStep.RETROARCH -> RetroArchStep()
                    SetupStep.BACKUPS -> BackupsStep()
                    SetupStep.FOLLOW_UPS -> FollowUpsStep(onGo = { tab -> UiRequests.tab = tab; finish() })
                    SetupStep.DONE -> DoneStep(onOpenManual = { finish(); onOpenManual() })
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = if (m.compact) 4.dp else 8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (idx > 0) TextButton(onClick = ::back) { Text("Back") }
                Spacer(Modifier.weight(1f))
                when (step) {
                    SetupStep.WELCOME -> {
                        TextButton(onClick = ::finish) { Text("Skip setup") }
                        AccentButton("Start", Modifier.focusRequester(primary)) { next() }
                    }
                    SetupStep.DONE -> AccentButton("Finish", Modifier.focusRequester(primary)) { finish() }
                    else -> {
                        TextButton(onClick = ::next) { Text("Skip") }
                        AccentButton("Next", Modifier.focusRequester(primary)) { next() }
                    }
                }
            }
          }
        }
    }
}

/** Makes the surrounding dialog window cover the whole display, bars and cutouts included; insets come to Compose. */
@Composable
internal fun FullScreenDialogWindow() {
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window ?: return
    // Once only: changing window attributes re-lays out the window and drops focus, which the controller needs
    LaunchedEffect(window) {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        window.attributes = window.attributes.apply {
            flags = flags or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
    }
}

/**
 * Wizard sizing from the space left after system bars: [compact] squeezes the header on short (landscape phone)
 * screens, [maxWidthDp] keeps lines readable on wide screens (Fold inner screen, tablets, big handhelds).
 */
internal data class WizardMetrics(val compact: Boolean, val outerDp: Int, val innerDp: Int, val maxWidthDp: Int) {
    companion object {
        fun forSize(widthDp: Float, heightDp: Float): WizardMetrics {
            val compact = heightDp < 480f
            val narrow = widthDp < 400f
            return WizardMetrics(
                compact = compact,
                outerDp = if (compact || narrow) 4 else 10,
                innerDp = if (compact || narrow) 10 else 14,
                maxWidthDp = 840,
            )
        }
    }
}

@Composable
private fun Para(text: String, color: Color = Pal.Text) = Text(text, style = MaterialTheme.typography.bodyMedium, color = color)

@Composable
private fun Small(text: String, color: Color = Pal.Silver) = Text(text, style = MaterialTheme.typography.bodySmall, color = color)

@Composable
private fun WelcomeStep() {
    Para("A few quick steps get Sorted ready: file access, Android/data folders, the trash, RetroArch and a first backup.")
    Para("Every step is optional. Press Skip on any step, or Skip setup to leave now. You can run this again any time from Settings → Setup wizard, or from the User Manual.")
    Small("Nothing is changed until you press a button inside a step.")
}

@Composable
private fun StorageStep() {
    Para("Sorted needs All files access to browse and sort folders on your phone, SD card and USB drives. The other two are recommended.")
    StorageAccessCard()
    Small("Android opens its own settings page for each one. Turn it on there, then come back: this page updates by itself.")
}

/** All files access, installing apps and background battery: what each is for, with a button to turn it on. */
@Composable
fun StorageAccessCard(onAddSafBookmark: (() -> Unit)? = null) {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(owner) {
        val listener = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) tick++
        }
        owner.lifecycle.addObserver(listener)
        onDispose { owner.lifecycle.removeObserver(listener) }
    }
    val allFilesGranted = remember(tick) { if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager() else true }
    val canInstallApps = remember(tick) { ApkInstaller.canRequestInstalls(ctx) }
    val ignoringBattery = remember(tick) {
        runCatching { ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName) }.getOrDefault(false)
    }

    @Composable
    fun line(title: String, body: String, done: Boolean, doneLabel: String, button: String, onClick: () -> Unit) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(body, style = MaterialTheme.typography.bodySmall)
            }
            if (done) PillTag(doneLabel, Pal.Mint) else AccentButton(button, onClick = onClick)
        }
    }

    GlassCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Security, null, tint = Pal.Mint)
            Text("  Storage & Deep Access", style = MaterialTheme.typography.titleMedium)
        }
        Spacer(Modifier.height(8.dp))
        line(
            "All Files Access",
            if (allFilesGranted) "Granted — full local browsing & instant auto-sort" else "Not granted — required for local folders",
            allFilesGranted || Build.VERSION.SDK_INT < 30, "Active", "Grant",
        ) {
            runCatching {
                ctx.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply { data = Uri.parse("package:${ctx.packageName}") })
            }.onFailure { runCatching { ctx.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) } }
        }
        line(
            "Install Apps (.apk / .apks / .xapk)",
            if (canInstallApps) "Allowed — tap any APK or bundle (Local or NAS) to install" else "Allow Sorted to install APKs from Files & NAS",
            canInstallApps, "Allowed", "Allow",
        ) {
            runCatching { ApkInstaller.openInstallPermissionSettings(ctx) }.onFailure { toast(ctx, "Couldn't open install permission settings") }
        }
        line(
            "Background Battery (Unrestricted)",
            if (ignoringBattery) "Unrestricted — transfers and NAS connections keep going when the screen locks"
            else "Recommended so WebDAV & transfers stay alive when locking or switching apps",
            ignoringBattery, "Unrestricted", "Allow",
        ) {
            val req = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply { data = Uri.parse("package:${ctx.packageName}") }
            runCatching { ctx.startActivity(req) }.onFailure { runCatching { ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } }
        }
        if (onAddSafBookmark != null) {
            Spacer(Modifier.height(10.dp))
            FrostButton("Add SAF Folder Bookmark", icon = Icons.Filled.FolderOpen) { onAddSafBookmark() }
        }
    }
}

@Composable
private fun AndroidDataStep() {
    Para("Android hides other apps' Android/data and Android/obb folders (game saves, emulator files, downloads). Sorted can reach them with its own built-in helper, no Shizuku app needed.")
    Text("How to pair (once):", style = MaterialTheme.typography.titleSmall)
    Small("1. Turn on Developer options: Settings → About phone → tap Build number 7 times.")
    Small("2. Press Pair Once below, then Open Developer Options. Turn on Wireless debugging and tap Pair device with pairing code.")
    Small("3. Use split screen (or switch back) and type the 6-digit code; the port fills in by itself.")
    Small("4. Sorted connects and remembers it. With Auto-reconnect on, it restarts by itself on Wi-Fi after a reboot.")
    Small("No Wi-Fi or rather not pair? Use Grant Folder via SAF for single folders instead. Shizuku still works if you already use it.")
    DeepAccessCard()
}

@Composable
private fun TrashStep() {
    var useTrash by remember { mutableStateOf(App.prefs.useTrash) }
    var driveTrash by remember { mutableStateOf(App.prefs.useDriveTrash) }
    Para("With the trash on, deleting files (by hand or with Delete rules) moves them to a hidden .SortedTrash folder for 30 days, so you can restore them from the drawer → Trash. Turn it off to delete for good straight away.")
    GlassCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Use the trash on phone storage", style = MaterialTheme.typography.titleSmall)
                Small("Recommended")
            }
            Switch(checked = useTrash, onCheckedChange = { useTrash = it; App.prefs.useTrash = it })
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
            Column(Modifier.weight(1f)) {
                Text("Also on SD cards and USB drives", style = MaterialTheme.typography.titleSmall)
                Small("Each drive keeps its own .SortedTrash, so nothing is copied back to the phone")
            }
            Switch(checked = driveTrash, enabled = useTrash, onCheckedChange = { driveTrash = it; App.prefs.useDriveTrash = it })
        }
    }
    Small("Google Drive and OneDrive use their own trash. NAS, other connections and picked (SAF) folders delete for good. Change this later in Settings → Search index & Trash.")
}

/** Where RetroArch keeps saves, states and screenshots on this phone (normal storage first). */
internal fun retroArchCandidates(root: String, installed: List<String>): List<String> =
    (listOf("$root/RetroArch") + installed.map { "$root/Android/data/$it/files" }).distinct()

@Composable
private fun RetroArchStep() {
    val ctx = LocalContext.current
    val root = LocalStorage.defaultRoot()
    val installed = remember {
        listOf("com.retroarch", "com.retroarch.aarch64", "com.retroarch.ra32").filter { pkg ->
            runCatching { ctx.packageManager.getPackageInfo(pkg, 0) }.isSuccess
        }
    }
    val candidates = remember { retroArchCandidates(root, installed) }
    var chosen by remember { mutableStateOf(App.prefs.retroArchDir) }
    var saved by remember { mutableStateOf(false) }

    Para("When Sorted renames games to their official names, it renames their RetroArch saves, save states and screenshots too, so nothing gets lost. Tell it where RetroArch keeps them.")
    Small(if (installed.isEmpty()) "RetroArch isn't installed on this phone. You can still set the folder for later, or skip."
        else "Found RetroArch: ${installed.joinToString(", ")}")
    GlassCard {
        candidates.forEach { path ->
            val exists = androidx.compose.runtime.produceState(false, path) {
                value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { File(path).isDirectory }
            }.value
            val hidden = path.contains("/Android/data/")
            Row(Modifier.fillMaxWidth().clickable { chosen = path; saved = false }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = chosen == path, onClick = null)
                Column(Modifier.padding(start = 8.dp)) {
                    Text(path, style = MaterialTheme.typography.bodyMedium)
                    Small(when {
                        exists -> "Found"
                        hidden -> "Inside Android/data (needs the helper from the previous step)"
                        else -> "Not found yet"
                    }, if (exists) Pal.Mint else Pal.Dim)
                }
            }
        }
        OutlinedTextField(chosen, { chosen = it; saved = false }, label = { Text("RetroArch folder") }, singleLine = true, modifier = Modifier.stickField().fillMaxWidth().padding(top = 6.dp))
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            AccentButton("Use this folder") { App.prefs.retroArchDir = chosen; saved = true }
            if (saved) Text("  Saved", color = Pal.Mint)
        }
    }
    Small("Tip: in RetroArch → Settings → Directory, keeping saves and states under $root/RetroArch makes them easy to back up and lets Sorted rename them without the helper.")
    Small("For RetroAchievements checks, add your username and web API key later in Settings → Games.")
}

@Composable
private fun BackupsStep() {
    Para("Two kinds of backup. Make a first one of each now, or skip and do it later in Settings.")
    Text("1. Sorted's settings", style = MaterialTheme.typography.titleSmall)
    Small("Rules, folder switches, bookmarks, connections (without passwords) and preferences, as one small file. Pick a folder for automatic dated backups, or export one now.")
    BackupCard()
    Text("2. Android/data", style = MaterialTheme.typography.titleSmall)
    Small("Other apps' shared files (game saves, emulator data) as one ZIP, to Downloads or a cloud drive. Choose folders, then Export ZIP. Needs the Android/data helper or SAF grants from step 3.")
    DataBackupCard()
}

@Composable
private fun FollowUpsStep(onGo: (String) -> Unit) {
    Para("These are optional. Open one now (setup closes), or keep going and find them later.")
    @Composable
    fun item(title: String, body: String, tab: String, where: String) {
        GlassCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleSmall)
                    Small(body)
                    Small(where, Pal.Dim)
                }
                FrostButton("Open") { onGo(tab) }
            }
        }
    }
    item("NAS, servers & cloud drives", "Synology WebDAV, SFTP, FTP, WebDAV, Google Drive, Dropbox, OneDrive.", "SETTINGS", "Settings → NAS / Connections")
    item("Your first auto-sort rule", "Tap ⋮ on any file → Create Auto-Sort Rule, or make one from scratch.", "RULES", "Rules → New Rule")
    item("Game tools", "Official names, console folders, duplicates, compression, RetroAchievements.", "FILES", "Files → Select or R2 → Game Tools in your ROMs folder")
    item("Handheld controls", "Button hints, A/B and X/Y swaps, button test.", "SETTINGS", "Settings → Handheld controls")
    item("Rules sync", "Keep your rules as a Markdown file in a synced folder or cloud.", "SETTINGS", "Settings → Rules Markdown Sync")
    item("Look & feel", "Themes, colours and Randomize.", "SETTINGS", "Settings → Theme")
}

@Composable
private fun DoneStep(onOpenManual: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.CheckCircle, null, tint = Pal.Mint, modifier = Modifier.size(28.dp))
        Spacer(Modifier.width(8.dp))
        Text("Setup is done.", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    }
    Para("For everything else, the User Manual explains each feature, with search. It's in the drawer, the side rail and Settings.")
    FrostButton("Open the User Manual", icon = Icons.AutoMirrored.Filled.MenuBook) { onOpenManual() }
    Small("Run setup again any time: Settings → Setup wizard.")
}
