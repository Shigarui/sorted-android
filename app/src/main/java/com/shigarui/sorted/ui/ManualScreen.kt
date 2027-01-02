package com.shigarui.sorted.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import java.security.MessageDigest
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.shigarui.sorted.BuildConfig

data class ManualEntry(
    val heading: String,
    val body: String,
    val copyLabel: String? = null,
    val copyValue: String? = null,
    /** A button under the entry that does something (see [ManualContent.ACTION_SETUP]). */
    val action: String? = null,
)

data class ManualSection(
    val id: String,
    val title: String,
    val summary: String,
    val icon: ImageVector,
    val tint: Color,
    val entries: List<ManualEntry>,
)

object ManualContent {
    const val APP_PACKAGE = "com.shigarui.sorted"
    const val COPY_RUNTIME_SHA1 = "__RUNTIME_SIGNING_SHA1__"
    const val ACTION_SETUP = "open_setup_wizard"
    const val ONEDRIVE_REDIRECT = "com.shigarui.sorted://oauth/onedrive"

    /** Reads this installed build's signing certificate SHA-1 at runtime (works for any debug or release keystore). */
    fun signingSha1(ctx: Context): String? = runCatching {
        val info = ctx.packageManager.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        val sig = info.signingInfo?.apkContentsSigners?.firstOrNull() ?: return@runCatching null
        MessageDigest.getInstance("SHA-1").digest(sig.toByteArray())
            .joinToString(":") { "%02X".format(it.toInt() and 0xFF) }
    }.getOrNull()

    val sections: List<ManualSection> = listOf(
        ManualSection(
            id = "setup",
            title = "0. Getting Started & Setup Wizard",
            summary = "The first-run wizard: storage, Android/data without Shizuku, trash, RetroArch, backups",
            icon = Icons.Filled.CheckCircle,
            tint = Pal.Mint,
            entries = listOf(
                ManualEntry(
                    "The Setup Wizard",
                    "Opens once on first launch and walks through the steps below. Every step has Skip, and Skip setup (or the X) leaves at any point; nothing changes until you press a button inside a step. Run it again any time from Settings → Setup wizard or the button here.",
                    action = ACTION_SETUP,
                ),
                ManualEntry(
                    "Step 1: Storage & Deep Access",
                    "All files access (required) lets Sorted browse and sort the phone, SD cards and USB drives. Install apps lets it install .apk / .apks / .xapk files you tap. Unrestricted battery keeps NAS connections and long copies going when the screen locks. Each button opens Android's own settings page; the step updates when you come back. Same card: Settings → Storage & Deep Access.",
                ),
                ManualEntry(
                    "Step 2: Android/data Without Shizuku",
                    "Android hides other apps' Android/data and obb folders. Sorted's built-in helper reaches them after a one-time Wireless debugging pairing: turn on Developer options (Settings → About phone → tap Build number 7 times), press Pair Once, open Developer options, turn on Wireless debugging → Pair device with pairing code, and type the 6-digit code (the port fills in by itself). With Auto-reconnect on it restarts on Wi-Fi after a reboot. Without Wi-Fi, grant single folders with Grant Folder via SAF. Details in chapter 3; same card in Settings.",
                ),
                ManualEntry(
                    "Step 3: Trash",
                    "On (recommended): deletes go to a hidden .SortedTrash folder for 30 days and can be restored from the drawer → Trash. A second switch does the same on SD cards and USB drives, each keeping its own trash. Off: deletes are permanent. Google Drive deletes go to Google Drive's trash and OneDrive deletes to OneDrive's recycle bin. NAS, other connections and picked (SAF) folders delete for good. Later: Settings → Search index & Trash.",
                ),
                ManualEntry(
                    "Step 4: RetroArch",
                    "Sorted finds RetroArch if it's installed and lists where it keeps saves, states and screenshots (/storage/emulated/0/RetroArch, or Android/data/<RetroArch>/files for Play Store builds). Pick one and press Use this folder. When Game tools rename a game, its saves, states and screenshots there are renamed too. Folders inside Android/data need the helper from step 2. Later: Settings → Games.",
                ),
                ManualEntry(
                    "Step 5: Backups",
                    "Settings backup: rules, folder switches, bookmarks, connections (without passwords) and preferences in one small file; pick a folder for automatic dated backups or export one now. Android/data backup: other apps' shared files in one ZIP to Downloads or a cloud drive; choose folders, then Export ZIP (needs step 2). Both cards are in Settings too; see chapter 9.",
                ),
                ManualEntry(
                    "Step 6: Follow-ups",
                    "Optional next things, each with an Open button: NAS, servers & cloud drives; your first auto-sort rule; Game tools; Handheld controls; Rules Markdown sync; themes.",
                ),
                ManualEntry(
                    "Getting Help",
                    "This manual covers every feature; use the search box at the top. Open it from the drawer, the side rail or Settings → User Manual. Settings → Feedback & Diagnostics → Send feedback reports a problem or a feature idea with screenshots and a cleaned activity log.",
                ),
            ),
        ),
        ManualSection(
            id = "files",
            title = "1. Dual-Pane Files & Niagara Scroller",
            summary = "Browsing, multi-select, clipboard, APK installs, and the two-zone alphabet sidebar",
            icon = Icons.Filled.FolderOpen,
            tint = Pal.Gold,
            entries = listOf(
                ManualEntry(
                    "Transfer queue",
                    "Tap the queue banner in Files or press Select → Transfer queue. Each selected item, ZIP, extraction, disc job or installer preparation has its own progress. Pause takes effect at the next checkpoint and lets other waiting items run. Start now or Resume pauses the current job and runs your choice next. Resume paused items explicitly. Jobs using overlapping paths wait for each other. Cancel affects one item and keeps already completed files. Long network pauses may time out. Pauses last only while Sorted is running. Android controls the final installation prompt.",
                ),
                ManualEntry(
                    "Read PDF, TXT and Markdown",
                    "Tap a document or press A in Files. D-pad up/down scrolls. L/R turns pages. X/Y changes zoom or text size. Pan wide PDFs with left/right. In Markdown, Select switches between formatted text and source. Press R3 or tap the conversion icon to save a copy. Markdown is first when available. PDF import needs selectable text and Android 15 or later. PDF output is limited to 500 pages. Links and images stay offline. B closes the reader. Long-press a local file for Open with… if you prefer another app. Text files are limited to 4 MiB and 100,000 lines. PDFs copied into cache are limited to 128 MiB.",
                ),
                ManualEntry(
                    "Bulk rename · remove text without writing regex",
                    "Mark local files or folders with X, then press Y → Bulk rename. On touch, tap the selected count. Pick a suggestion or paste a piece of a name. Exact text treats symbols literally. For [Rev 2], Vary numbers also finds [Rev 10]. Any [tag] removes every bracketed tag. Leave Replace with blank to remove matches. More options adds numbering, prefixes and suffixes. Show pattern reveals the generated expression. Select preview rows to skip them. Fix conflicts before Review, then confirm. Undo is available on the result screen. Existing names are never replaced. Nearby CUE and playlist references are protected where detected. Check related saves, shortcuts and links before renaming.",
                ),
                ManualEntry(
                    "Power Rename · describe changes in plain English",
                    "Open Power Rename from Quick access (Select / Start) or the Sort menu. Type a phrase like " +
                        "\"remove everything in parentheses\", \"replace underscores with spaces\", \"remove first 4 digits\", " +
                        "\"add 'Photo - ' at the start\", \"number them\" or \"clean up\". Sorted translates it into a find-and-replace " +
                        "pattern and shows what each file will look like before anything changes.\n\n" +
                        "Below the text field, tappable presets are organized by category: Numbers (remove all, leading, trailing, " +
                        "or a specific count like first 4/6/8 digits, last 4 digits, add sequential numbers), Brackets & groups " +
                        "(parentheses, square brackets, curly braces), Separators (dots/underscores/dashes to spaces and back, " +
                        "clean up), Cut sections (before or after dashes and underscores), and Strip characters (spaces, dashes, " +
                        "dots, underscores, symbols, collapse extra spaces). Tap any preset to fill the text field and see the " +
                        "preview instantly.\n\n" +
                        "Toggle Show regex to see the generated pattern. Select preview rows to skip them. " +
                        "Review, then confirm. Undo is available on the result screen. Works on marked files if any are marked, or all " +
                        "files in the current folder if none are. Only available on local storage, outside archives and protected Android folders.",
                ),
                ManualEntry(
                    "Handheld Controls (D-pad & Buttons)",
                    "On a Retroid, Odin, Anbernic or with a Bluetooth pad, Files works without touching the screen. D-pad or left stick moves a gold cursor inside the list or panel (hold to repeat); the right stick jumps letter by letter like the A–Z scroller. A opens (packages show their actions, never install at once), B cancels Rename, New folder and New file, even with the keyboard open. In longer forms B closes the keyboard first, then the form. In the list, B closes search, clears marks, then goes up a folder and lands on the folder you came from. X marks a file, Y opens actions for the file or for everything marked; Copy and Move show where they're going first, with Cancel selected. L / R pick pane 1 / pane 2 (on the other tabs they step between tabs), L2 opens the left panel (Places; L2 again closes it), R2 the right panel (Sort & folder tools), Select (or Start) opens Quick access, which includes Create folder, Game Tools, Power Rename, tabs, and Exit Sorted. In menus and dialogs the D-pad moves, A picks and B closes. Settings → Handheld controls has button hints (Auto / Always / Off), Swap A/B and X/Y, the guide and a button test.",
                ),
                ManualEntry(
                    "Collapse headers and footers for more scrolling space",
                    "Press the left stick (L3) to shrink the visible header and bottom tabs together. Press again to restore both. If only one is shrunk, L3 shrinks the other first. Game Tools has its own L3 toggle.\n\n" +
                        "Tap the up arrow in Files, Rules, Updates, the Manual or Game Tools to shrink the header. Tap the down arrow in the same place to bring the tools back. In Files this affects both panes. Paths, search, selections and transfers stay visible. You can also use R2 → Collapse file headers.\n\n" +
                        "On phones, tap the down arrow beside Updates to shrink the bottom tabs to icons. Tap the up arrow there to restore the labels. Wide screens keep the side rail.\n\n" +
                        "In the PDF, text or Markdown reader, tap the bottom arrow or press the left stick (L3) to switch between full controls and one row with Close and page controls.\n\n" +
                        "Sorted remembers each choice, so a bar you collapsed stays collapsed after you close and reopen the app.",
                ),
                ManualEntry(
                    "Dual-Pane Layout (Z Fold Adaptive)",
                    "Unfolded (>=720dp), Sorted shows Pane 1 and Pane 2 side-by-side so you can copy, move, or build auto-sort rules directly between folders. Folded (<720dp), swipe or tap the Pane 1 / Pane 2 pill at the top—or enable stacked dual-pane mode from the toolbar.",
                ),
                ManualEntry(
                    "Side menu & Storage overview",
                    "Open the menu at the top left of Files to choose a drive or bookmark for the active pane. In landscape the drawer is wider. Used and total space is shown under phone storage, each SD or USB drive, the NAS and each connection. Phone and drive figures are read each time you open the menu. The NAS, cloud accounts and servers are asked at most every 10 minutes, and their figure covers the whole account or server, not just your chosen folder. If the NAS says Not reported, its WebDAV server leaves the size out: turn on SFTP on the NAS, add an SFTP connection in Settings that uses the same address as the NAS, and open it once. Sorted then adds up the volumes behind the shared folders that login can read. Space unavailable means the location is offline, signed out or doesn’t report its size. FTP can’t report it, and a new SFTP server shows it after you open it once. Scroll past your folders to reach tools and navigation. Tap Storage overview to see used, free and total space on the phone and mounted SD or USB drives. Tap Show categories for one drive. Refresh scans device storage again. Connecting or removing a drive updates the totals.",
                ),
                ManualEntry(
                    "File categories, trash & connections",
                    "Sorted counts readable files by extension, including hidden files. Tap a type, such as Videos or Archives, to list exactly those files. Sort by Largest, Oldest, Newest or Name, tick files or use Select all, then Delete. ⋮ on a file has Open and Show in folder. A confirmation says whether the files go to a trash or are deleted for good. On the phone and drives, a file that changed after the scan is left alone. The list holds the 20,000 largest files of a type (2,000 for connections and picked folders) and says so when there are more. Tap Trash to open Sorted’s trash. Trash includes deleted files and folders in Sorted’s trash and visible Android trash files. Open Sorted’s trash manages only Sorted’s items. System & unscanned covers apps, protected folders, disk overhead and other space outside the scan. File sizes can differ from space used on disk. Under Connections & picked folders, tap Scan to check a single location, then tap a type to see its files. The scan covers files under your chosen root and shows account or server capacity and trash when available. A quota may cover more than that folder. Picked folders and FTP show file sizes only. These locations stay separate to avoid double counting. Tap Stop to cancel a large network scan.",
                ),
                ManualEntry(
                    "Two-Zone Niagara Alphabet Sidebar",
                    "Drag along the right edge to jump instantly with haptic feedback and a floating letter bubble. When 'Folders first' is on and a folder contains both subfolders and standalone files, Gold letters on top jump through Folders (DIR), followed by a divider and Silver letters below for standalone Files (FILE). Open the Sort menu → toggle 'Folders first' off if you prefer folders and files mixed A–Z.",
                ),
                ManualEntry(
                    "Multi-Select, Clipboard & Actions",
                    "Long-press a file, or tap its icon, to start multi-select. Then long-press another file to mark everything between the two. Tap a file to mark or unmark just that one. Android's Back clears the selection first, before it leaves the folder. Tap the Select All button in the selection bar (or Sort menu → 'Select all in this pane') to pick everything in the folder; tap it again to clear. Use Cut or Copy, navigate anywhere (Local, Android/data, SAF, NAS, or Cloud), and tap Paste Here. The selection bar also has Rename, Extract and More…, for one file or several. Rename opens the name box for one item and Bulk rename for several. Extract shows when an archive is marked, and unpacks several archives at once: choose this folder or the other pane, and each archive goes into its own folder named after it; existing files are kept. More… (or Y on a controller) lists every action, including Extract archives here. Tap ⋮ on any item for Rename, Zip/Unzip, Properties, Share, Install APK, or Create Auto-Sort Rule.",
                ),
                ManualEntry(
                    "Sort Per Folder",
                    "The sort menu sorts the folder you're in, and that folder keeps it: Downloads by Newest, Music by Name, a backups folder by Largest. Folders you never changed use the default. In a folder with its own sort, the menu also offers 'Use the default here' and 'Make … the default'. Settings → Browsing shows how many folders have their own sort and can reset them all.",
                ),
                ManualEntry(
                    "Start Folders",
                    "Choose what each pane opens to when Sorted starts after being closed (swiped away, Back out of the app, or after a restart): open the folder, then sort menu → 'Open here on start (Pane 1)'. Tap it again to go back to 'where you left off'. Settings → Browsing lists both panes' start folders and can set or clear them. A start folder on a USB drive that isn't plugged in is skipped.",
                ),
                ManualEntry(
                    "USB Drives & SD Cards",
                    "Plug in a USB stick or drive (OTG) or an SD card and it appears in the drawer and in each pane's storage menu (tap the storage pill) with Android's name for it. The pill shows how much room is left on the drive you're in (it turns red under 5% or 512 MB); the storage menu shows free and total space for each drive. Browse, copy, move, zip, extract and make rules on it like phone storage; Up stops at the top of the drive. Game tools, Sort-games rules, Delete rules and Extract rules all work on a drive too (handhelds usually keep their ROMs on the SD card): in Game tools → Sort into console folders, tap the '<drive>: ROMs' shortcut to file games into <drive>/ROMs/<console>. Instant rules on a drive start watching as soon as it is plugged in. A rule whose folder or destination is on a drive that isn't plugged in waits quietly (no failure entries) and carries on when the drive is back. Pull the drive out and any pane showing it goes back to phone storage. Deleting on a drive moves items into a hidden .SortedTrash on that same drive for 30 days (Settings → 'Trash on SD cards and USB drives', on by default; it uses space on the drive, and Open trash lists it only while the drive is plugged in; turn it off and deletes on a drive are permanent). When a drive is low on space, Sorted warns before moving items into its trash (and lets you delete them for good instead) and flags low-space drives inside Open trash. Copying onto a drive removes a half-written file if it fails; a file of 4 GB or more can't go on a FAT32 drive (format it exFAT). If Android won't let Sorted read a drive directly, add it with Settings → 'Add SAF Folder Bookmark' and open it from the drawer.",
                ),
                ManualEntry(
                    "In-App APK / APKS / XAPK Installer & Folder Sizes",
                    "Tap any .apk, .apks, or .xapk file (on phone storage, Android/data, or NAS) to install directly—enable 'Install Apps' once in Settings. Recursive folder sizes are cached automatically; use Sort menu → 'Re-index folder sizes' to force a fresh scan.",
                ),
            ),
        ),
        ManualSection(
            id = "rules",
            title = "2. Auto-Sort Rules (If That, Then This)",
            summary = "1-tap quick rules from any file, per-folder switches, instant watch, and schedules",
            icon = Icons.Filled.AutoFixHigh,
            tint = Pal.RustLight,
            entries = listOf(
                ManualEntry(
                    "Quick Rule Creation",
                    "Open your destination folder in the other pane, then tap ⋮ on any file and choose 'Create Auto-Sort Rule from this file'. Sorted pre-fills the file extension, source folder, and destination pane.",
                ),
                ManualEntry(
                    "Choose a source or destination folder",
                    "Select Browse beside either folder path. Open folders with the D-pad and confirm button, then choose Use this folder. Up goes to the parent. Locations lists phone storage, mounted drives, configured servers, cloud accounts and bookmarks. For Android document providers, add a SAF folder bookmark in Settings first. Cancel keeps your original path. You can also type a path directly.",
                ),
                ManualEntry(
                    "Describe It In Plain Words",
                    "At the top of the rule editor, type what you want and tap Apply, e.g. 'delete all files but leave folders and subfolders', 'move pdfs older than 30 days to Documents', 'extract zips and delete the archive', 'move videos bigger than 500 MB to Movies' or 'delete files matching regex ^IMG_\\d+\\.jpg$'. Sorted fills in the fields it understood and lists them; check them and Save. It understands delete / move / copy / extract / sort games, file types (pdfs, .mkv, photos, videos, music, documents, archives, apks), 'all files', 'subfolders', 'older than N hours/days/weeks/months', 'bigger/smaller than N MB', 'to <folder>' / 'from <folder>' (a full path or Download, Documents, Pictures, DCIM, Movies, Music), 'named …', 'matching regex …', and instantly / daily / manually. It runs on the phone; nothing is sent anywhere.",
                ),
                ManualEntry(
                    "Matching, Priority & Conflicts",
                    "Match files by extensions, categories (Images, Video, Audio, Docs, Archives, APKs), name glob (e.g. invoice_*.pdf), regex, or min/max size. Reorder rules in the Rules tab—the first matching rule wins. Choose Move or Copy and Rename (1), Skip, or Overwrite on conflicts. Use Dry-Run to preview before moving anything.",
                ),
                ManualEntry(
                    "Automatic Folder Sync",
                    "In Rules, choose two separate local folders on phone, SD or USB. Pick Scheduled, with its own interval or time of day if you like, and turn on scheduled runs in Settings. Or choose Manual. Use * for all files or filter as usual. Include subfolders keeps relative paths. Try Dry Run first. One-way sync copies new files and source edits. Two-way sync also brings back files and edits from the other side. Neither propagates deletions: a missing copy can return. If versions already differ on first run or both sides changed, Sorted skips the conflict. Compare them and make both copies identical to resume. Move tree verifies each copy before removing its source and skips occupied names. Sync compares file contents, so large folders may take time. After restoring rules, run once with identical copies to establish the baseline.",
                ),
                ManualEntry(
                    "Delete Rules (Clean-Up)",
                    "Pick the Delete action to remove matching files. On phone storage they go to Sorted's trash for 30 days (if Use trash is on). Google Drive and OneDrive use their own trash; elsewhere they're deleted for good. Examples: Extensions 'zip' + Delete = all zip files; any match + 'older than 30 Days' + Delete = files older than 30 days. Delete rules only ever remove files, never folders. Age uses the last-modified time, so age rules act on Scheduled or Manual runs. Always try Dry Run first.",
                ),
                ManualEntry(
                    "Delete All Files, Keep The Folders",
                    "Extensions '*' + Include subfolders + Delete empties every file in the folder and all its subfolders (every level, on phone storage, USB drives, NAS, connections and picked folders) and leaves the whole folder tree in place. Sorted's own trash folder is never touched. To protect you, a Delete rule with subfolders can't start at the top of a drive (phone storage, a USB drive / SD card, the NAS or a connection): pick a folder inside it. Instant rules only see files landing in the top folder; the schedule or Run Now covers the subfolders.",
                ),
                ManualEntry(
                    "Regex & Name Patterns",
                    "Regex tests the file name, ignoring case, and can match anywhere in it unless you use ^ (start) and $ (end): ^IMG_\\d+\\.jpg$, ^(IMG|VID)_, \\d{4}-\\d{2}-\\d{2}. Put a / in it to test the path inside the rule's folder instead: ^Camera/.*\\.jpg$ (handy with Include subfolders). To leave files out, use a negative lookahead: ^(?!.*keep).*\\.pdf$ is every pdf without 'keep' in its name. The editor marks a broken regex in red (it can't be saved), has example chips, and a 'Try a file name' box that says Matches / Doesn't match. Name Pattern works the same way with * and ? (Camera/IMG_*). Regexes with | survive Markdown sync.",
                ),
                ManualEntry(
                    "Auto-Extract Rules",
                    "Pick the Extract action to unpack matching archives (zip, rar, 7z, tar, tar.gz…) into the destination, each in its own folder (game.7z → game/). Turn on 'Delete archive after extraction' to remove the archive (and its .part2.rar, .part3.rar… volumes) once it extracted without errors. Archives whose folder already exists are skipped, unless you choose Overwrite. Works on phone storage only (Local source and destination). Large archives extract in the background; check Activity for the result.",
                ),
                ManualEntry(
                    "Per-Folder ON/OFF Toggles",
                    "Every folder header has an Auto-Sort switch (also managed under Rules → Folder Toggles). Turn a folder OFF to pause all rules scoped to that folder without deleting them.",
                ),
                ManualEntry(
                    "A schedule for one rule or folder",
                    "Edit a rule, tap Scheduled, then choose Default, Interval (15 minutes to a week) or Time of day. To cover all of a folder's Scheduled rules, open Rules → Folder Toggles and tap Change. A rule's own schedule wins, then its folder's, then the app-wide interval in Settings. Scheduled background runs in Settings must be on, and Wi-Fi only applies to every schedule. A new interval starts counting when you save it. A new time waits for the next time the clock reaches it. Android picks the exact moment: expect up to several minutes late, or longer if the phone is asleep and not charging. A run missed while the phone was off happens once it is back on. If an SD card or USB drive is unplugged at that time, its rule waits for its next turn. Priority still counts: files that belong to a higher rule are left for it, even when a lower rule runs first. Describe it understands 'every 6 hours', 'weekly' and 'every day at 3am'.",
                ),
                ManualEntry(
                    "Instant Watch, Schedules & Failure Queue",
                    "Instant FileObserver sorts files seconds after a download completes (waiting out partial .crdownload/.tmp files). Scheduled WorkManager runs every 15m–24h (optional Wi-Fi only) to run Scheduled rules without their own schedule, catch anything Instant rules missed, retry queued failures, and prune the 14-day Audit Log in Activity.",
                ),
            ),
        ),
        ManualSection(
            id = "deep_access",
            title = "3. Android/data & obb Overrides (No Shizuku)",
            summary = "Built-in Wireless ADB helper, post-reboot Wi-Fi auto-reconnect, and permanent SAF grants",
            icon = Icons.Filled.Security,
            tint = Pal.Mint,
            entries = listOf(
                ManualEntry(
                    "Why Android/data Needs an Override",
                    "On Android 11–17, Google blocks third-party apps from reading other apps' /Android/data and /Android/obb folders even with All Files Access. (/Android itself, /Android/media, and Sorted's own /Android/data/com.shigarui.sorted work natively without any override.)",
                ),
                ManualEntry(
                    "Option 1: Built-In Wireless ADB Helper (One-Time Setup)",
                    "Go to Settings → Android/data & obb Overrides → tap 'Pair Once'. Open Developer Options in split-screen → enable Wireless Debugging → tap 'Pair device with pairing code'. The pairing port auto-fills via mDNS; enter the 6-digit code and tap 'Pair & Start'. Sorted pairs permanently, spawns its own UID 2000 helper (no Shizuku app required), and automatically self-grants WRITE_SECURE_SETTINGS so it can silently reconnect on Wi-Fi after future phone reboots.",
                ),
                ManualEntry(
                    "Option 2: Permanent Per-Folder SAF Overrides",
                    "Under Settings → Android/data & obb Overrides → 'Grant Folder via SAF' (or from the blocked-folder screen), grant specific folders or apps that expose a DocumentsProvider (e.g. Termux, Obsidian). Persisted SAF overrides are checked first and survive reboots with zero ADB or Shizuku.",
                ),
                ManualEntry(
                    "Option 3: Shizuku Fallback",
                    "If you already run Shizuku, Sorted still supports it automatically as a fallback whenever the built-in helper isn't active.",
                ),
            ),
        ),
        ManualSection(
            id = "cloud_connections",
            title = "4. Cloud Drives & Remote Servers",
            summary = "Google Drive, Dropbox, OneDrive, SFTP, FTP/FTPS, and Custom WebDAV setup",
            icon = Icons.Filled.Dns,
            tint = Pal.BlueLight,
            entries = listOf(
                ManualEntry(
                    "Google Drive Setup (No Client ID Needed in Sorted)",
                    "1. Open console.cloud.google.com → create/select a project.\n2. APIs & Services → Library → enable 'Google Drive API'.\n3. Google Auth Platform (OAuth consent screen) → External → add scope 'https://www.googleapis.com/auth/drive'.\n4. Audience → add your Google account under Test users (or click Publish app so login doesn't expire every 7 days).\n5. Clients → Create client → type Android → enter package name ($APP_PACKAGE) and this build's SHA-1 (tap Copy Signing SHA-1 below).\n6. In Sorted: Settings → Connections → Add connection → Google Drive → Sign in with Google (make sure the Drive permission checkbox is ticked!).",
                    copyLabel = "Copy Signing SHA-1",
                    copyValue = COPY_RUNTIME_SHA1,
                ),
                ManualEntry(
                    "Dropbox Setup",
                    "Go to dropbox.com/developers/apps → Create app → Scoped access → Full Dropbox → enable files.metadata.read/write, files.content.read/write, account_info.read → copy the App key into Sorted → Settings → Connections → Add connection → Dropbox.",
                ),
                ManualEntry(
                    "OneDrive Setup",
                    "Go to entra.microsoft.com → App registrations → New registration (personal + org accounts) → Redirect URI platform 'Public client/native' with the URI below → copy Application (client) ID into Sorted → Connections → Add connection → OneDrive.",
                    copyLabel = "Copy OneDrive Redirect URI",
                    copyValue = ONEDRIVE_REDIRECT,
                ),
                ManualEntry(
                    "SFTP, FTP, FTPS & Custom WebDAV",
                    "Add any server under Settings → Connections. SFTP pins the server host key on first connect and supports password or PEM/OpenSSH RSA/ECDSA private keys. Open any saved connection from either pane's storage pill or the side drawer.",
                ),
            ),
        ),
        ManualSection(
            id = "nas",
            title = "5. Synology / NAS WebDAV",
            summary = "LAN + Tailscale auto-selection, background keep-alive, and Samsung battery tips",
            icon = Icons.Filled.Cloud,
            tint = Pal.BlueLight,
            entries = listOf(
                ManualEntry(
                    "Dual LAN + Tailscale URLs",
                    "Enter both your local LAN WebDAV URL (e.g. http://192.168.1.50:5005) and your Tailscale/remote URL in Settings → NAS Connection. Sorted tests both in parallel and automatically picks the fastest working route when you switch networks.",
                ),
                ManualEntry(
                    "Preventing Drops on Screen Lock (Samsung One UI)",
                    "Enable 'Background Battery (Unrestricted)' in Settings so One UI won't freeze transfers when your screen locks. Optionally toggle 'Keep NAS alive in background' for a low-priority foreground notification, Wi-Fi lock, and 25-second heartbeat.",
                ),
            ),
        ),
        ManualSection(
            id = "sync",
            title = "6. Rules Markdown Sync (sorted-rules.md)",
            summary = "Automatic cloud/SAF backup of rules without needing temporary Bearer tokens",
            icon = Icons.Filled.Sync,
            tint = Pal.Mint,
            entries = listOf(
                ManualEntry(
                    "No Manual OAuth Bearer Token Needed!",
                    "When you sign into Google Drive, Dropbox, or OneDrive under Settings → Connections, Rules Sync automatically reuses that signed-in connection and refreshes tokens in the background. You do NOT need to hunt down a temporary OAuth Bearer token. (If you ever want a standalone manual token instead, you can generate a 1-hour test token at developers.google.com/oauthplayground with scope https://www.googleapis.com/auth/drive, though a saved Connection is strongly recommended.)",
                ),
                ManualEntry(
                    "SAF / Syncthing / NAS Sync & Pull .md",
                    "Pick any SAF folder (for Syncthing / FolderSync) or enable NAS / Custom WebDAV sync. Sorted writes human-readable sorted-rules.md whenever rules change (skipping identical writes). Edit it on another device and tap 'Pull .md' to import changes back.",
                ),
            ),
        ),
        ManualSection(
            id = "search_undo",
            title = "7. Search, Trash, Undo & Shortcuts",
            summary = "Search filters, whole-phone search, trash, undo, links, tile and drag between panes",
            icon = Icons.Filled.Search,
            tint = Pal.BlueLight,
            entries = listOf(
                ManualEntry(
                    "Search Filters",
                    "Tap the search icon. Every word must match; case and accents are ignored (cafe finds Café). a|b means either one, \"two words\" an exact phrase, *.pdf or IMG_???? wildcards match the whole name, and ! leaves something out (!tmp, !ext:tmp). Filters: ext:pdf;docx, type:image|video|audio|doc|archive|apk|code|folder|file, size:>100mb (also <2kb, 10mb..1gb, empty), dm:today / yesterday / thisweek / lastweek / thismonth / 7d / 3m / >2026-01-01 / 2026-01-01..2026-02-01, path:download and regex:. The chips add common filters; tap ? for the cheat sheet. Your last 10 searches appear under the box.",
                    copyLabel = "Example",
                    copyValue = "type:video size:>500mb dm:3m !path:whatsapp",
                ),
                ManualEntry(
                    "Whole-Phone Search (Index)",
                    "Pick 'Whole phone' (it reads 'Phone + drives' while an SD card or USB drive is plugged in) under the search box to search all of phone storage and every plugged-in drive instantly. Sorted keeps a list of every file name (not /Android/data or the trash). A drive is added to the list the moment you plug it in and dropped when you pull it out, so results never show files of a drive that isn't there. It does a full scan when you open the app if the last one is over 30 minutes old, and updates folders as you browse and as rules move files. Settings → Search index & Trash shows the count and has Rebuild index. A picked SAF folder, the NAS and connections search the current folder only.",
                ),
                ManualEntry(
                    "Find Duplicates",
                    "Finds files of any type with identical contents, whatever they are called. Open it from the drawer, from Select → Find duplicates, or from R2.\n\n1. Choose where to look: this folder, phone storage, SD cards and USB drives, or any folder with Choose folder. Then choose Scan. Scanning only reads, and you can stop it. Keep Sorted open while it runs. Large libraries take a while.\n2. Each set lists every copy with its folder and date. The first one is the copy Sorted suggests keeping, with the reason. Pictures have a preview.\n3. Tick what you want to remove, or choose Tick suggested to tick every copy except the suggested one. It only covers the file type you are looking at, and it skips sets you already ticked. One copy always stays.\n4. Copies marked Check first may be needed where they are: emulator system, BIOS and save folders, parts of a disc game, backup folders, app folders and code projects. Tick suggested leaves them alone, but you can still tick them yourself.\n5. Choose Remove and confirm. Just before each file goes, Sorted compares it byte for byte with a copy that stays. If either one changed, it is left alone and listed.\n\nUnless you check Delete permanently, removed files go to Sorted's trash for 30 days, so the space is only freed when the trash is emptied. If the trash is off for that storage, the confirmation says the files will be deleted for good.\n\nHidden files and folders, empty files, links, Sorted's trash, Android/data and Android/obb are not scanned. NAS, cloud and picked (SAF) folders are not included, because comparing would download every file. For extra versions of the same game, use Game Tools → Duplicates & one version per game.",
                ),
                ManualEntry(
                    "Trash",
                    "To skip Sorted's trash once, choose Delete in Files or Storage overview, or Remove in either duplicate finder. Check Delete permanently, then confirm with Delete for good. This cannot be undone. Deleting a folder includes everything inside it. The next confirmation starts unchecked. This does not change Delete rules, trash settings or a cloud service's recycle bin.\n\nWith trash enabled, normal deletion on phone storage, an SD card or a USB drive (by you or by a Delete rule) moves items to .SortedTrash for 30 days (on a drive, a .SortedTrash at the top of that drive). Open it from the drawer or Settings → Open trash to restore an item to where it was, delete it for good, or empty the trash; a drive's items show up there while it is plugged in. If an SD card or USB drive is low on space, Sorted warns before trashing and shows how much space its trash is using in Open trash. Google Drive deletes go to Google Drive's trash and OneDrive deletes to OneDrive's recycle bin, so restore those from the service itself. /Android/data, NAS and other connections still delete straight away. Deleting more than one item shows a progress bar with how many are done. Turn Sorted's trash off with Settings → Use trash, or only for drives with Settings → Trash on SD cards and USB drives.",
                ),
                ManualEntry(
                    "Undo From Activity",
                    "In Activity, rule entries on phone storage have an Undo button: a move goes back to where it came from, a copy or an extracted folder goes to the trash, and a trashed delete is restored. Undone entries are marked Undone.",
                ),
                ManualEntry(
                    "Shortcuts, Quick Settings Tile & Links",
                    "Long-press the Sorted icon for Search, Downloads, Sort now and Trash. Add the 'Sort now' tile from your Quick Settings edit screen to run every enabled rule without opening the app. Other apps (automation tools, launchers, adb) can use sorted:// links: open?path=…, search?q=…(&path=…), run-rules, trash, tab/rules. Web pages can't open them.",
                    copyLabel = "adb example",
                    copyValue = "adb shell am start -a android.intent.action.VIEW -d \"sorted://search?q=ext:pdf dm:7d\"",
                ),
                ManualEntry(
                    "Drag Between Panes",
                    "With both panes on screen (unfolded, or the stacked split), long-press a file's icon and drag it onto the other pane, then pick Copy or Move. If the file is selected, the whole selection goes.",
                ),
                ManualEntry(
                    "Cancelling a Copy",
                    "Tap X on the transfer to stop it, even while a server is slow to answer. Copies to the phone, the NAS, SFTP, FTP, WebDAV and picked folders are written to a hidden .<name>.<code>.sorted.part file (each copy has its own code, so two jobs never share one) and only take the real name once complete. Each file is also checked against the size its source reported; a copy that came up short or ran long fails instead of replacing anything, and a move keeps the original, so a cancelled or failed copy leaves no half file and never damages the file it was replacing. Dropbox, OneDrive and Google Drive only create the file once the upload finishes. If Sorted is closed mid-copy, a hidden .sorted.part file may remain; it is safe to delete.",
                ),
            ),
        ),
        ManualSection(
            id = "games",
            title = "8. Game Tools (ROMs & Discs)",
            summary = "Official names, console folders, duplicates, compression, fix-ups, RetroAchievements, collection report",
            icon = Icons.Filled.SportsEsports,
            tint = Pal.Gold,
            entries = listOf(
                ManualEntry(
                    "Opening Game Tools",
                    "In any folder on the phone, an SD card or a USB drive, press Select or R2 and choose Game Tools, or tap + → Game tools…. Library tools work on that folder. For emulator updates and GitHub imports, see chapter 8A. Use these tools only with games you own. Settings → Games holds your preferred regions, RetroArch folder and RetroAchievements login.\n\nThe tools are shown as cards. Swipe, or press left and right on a controller, then tap the front card or press A to open it. The button at the top right switches to a plain list, and Sorted remembers your choice.",
                ),
                ManualEntry(
                    "RetroArch Folder (Saves, States, Screenshots)",
                    "Set in the setup wizard or Settings → Games. Sorted renames RetroArch's saves, save states and screenshots along with a game, both next to the game and in the RetroArch folder's saves/, states/ and screenshots/ (including per-core subfolders). Keeping RetroArch's directories under /storage/emulated/0/RetroArch makes them easy to back up and needs no Android/data access.",
                ),
                ManualEntry(
                    "Rename to Official Names",
                    "Each game is fingerprinted (CRC/SHA-1, with and without its header) and looked up in the No-Intro list for cartridges or the Redump list for cue/bin, ISO and CHD discs (a CHD is read in place and matched on its first track, so a CHD can take a long time to check), so badly named files are still found. Lists come from libretro-database on GitHub, one console at a time, the first time they're needed, and refresh after 60 days. You see every change first; nothing is ever written over. Saves, states and screenshots with the same name, next to the game and in RetroArch's saves/states folders, are renamed too, and .m3u playlists and cue sheets are updated.",
                ),
                ManualEntry(
                    "Sort Games Into Console Folders",
                    "Game tools → Sort into console folders makes a rule (or pick the 'Sort games' action in any rule): games go to <destination>/snes, psx, gba, megadrive… (ES-DE folder names). Sorted recognises games by extension and by looking inside .bin, .iso, .cue, zip and 7z files; a .cue moves with its tracks, and a matching .srm save moves with its game; other files stay put.\n\nNintendo Switch files (.nsp, .nsz, .xci, .xcz) go to <destination>/switch. Sorted only moves them: it never converts, compresses or renames them, and One Version per Game leaves them alone because updates and DLC can look like spare versions. To use a folder with another name, make a Move rule for those four extensions instead.",
                ),
                ManualEntry(
                    "Duplicates & One Version per Game",
                    "Finds identical copies (any name) and extra versions of the same game, keeping the best one (two CHDs of one disc count as identical even when they were compressed differently): a good dump in your first preferred region with the highest revision. Multi-disc games keep every disc, the same game for two consoles is never touched, and you can choose whether to skip the trash when removing games.",
                ),
                ManualEntry(
                    "Disc tools · CHD, ISO and BIN/CUE",
                    "Open the folder containing your disc in Files. Choose + → Game tools → Disc tools · CHD, then select an ISO, CUE or CHD in that folder. You can also highlight the image in Files and press Y (Actions) or tap ⋮ → Disc tools. Open the CUE for a CD with BIN tracks. For an ISO choose DVD / PSP or single-track Mode 1/2048 CD. Sorted writes a compressed v5 CHD beside the original and reads it back before publishing. Open a CHD to verify or extract a DVD ISO or a folder of CD tracks with a new CUE. Existing names are never replaced. Use the transfer banner to cancel. Supports zlib, lzma, cdzl and cdlz, up to 10 GiB. FLAC, Zstandard, Huffman, parent images, GD-ROM and advanced cue layouts are unsupported. Keep enough free space for the uncompressed disc.",
                ),
                ManualEntry(
                    "CHD compression · Fast, High and Maximum",
                    "In Disc tools, move up from the conversion button to choose a preset. Fast is the default. High spends more time compressing each block and omits CD parity only when it can be restored exactly. Maximum also tries LZMA on each block and keeps the smaller result. Allow extra time and battery for Maximum. High and Maximum add their name to the output filename. All presets verify the result and keep the source. Already compressed data may see little change.",
                ),
                ManualEntry(
                    "Compress all cartridges",
                    "Open Compress all or scan in ROM Fix-ups and choose Compress all. Review the list, choose ZIP or 7z and confirm the count. Each cartridge gets its own verified archive. Disc images, BIN/CUE pairs, existing archives and existing outputs are skipped. Originals are kept unless you enable Trash. Saves stay in place.",
                ),
                ManualEntry(
                    "ROM Fix-ups & Header Checks",
                    "N64 byte-swapped or little-endian dumps → .z64, interleaved Mega Drive .smd → .md, removing SNES/PC Engine copier headers, trimming DS ROMs. After Scan, choose Trim all to review eligible DS files in this folder. Sorted checks the header and only drops uniform padding. Originals go to Trash or a .untrimmed backup beside the game. Test the games before removing backups to reclaim space. Sorted streams each fix-up and verifies the temporary file before replacing the original. Leave enough space for the output alongside the original. Header checks say whether N64, SNES, Mega Drive and DS ROMs match the checksum in their own header.",
                ),
                ManualEntry(
                    "RetroAchievements Check",
                    "Hashes cartridge games, and PlayStation, PS2, Saturn and Sega CD discs (.cue/.bin/.iso, or a .chd, read from the disc's own file system), the way RetroArch does and checks them against RetroAchievements: Has achievements, Game has achievements but not this version (tap to see the versions it accepts), or No achievements. The Subfolders chip (on by default) also checks games kept one per folder inside the folder you opened; an empty result says so. Needs your username and web API key from retroachievements.org/settings (stored encrypted). PSP, Dreamcast and GameCube discs aren't checked yet. Sorted reads CHD files made with the cdlz, cdzl, lzma and zlib codecs (chdman's usual ones); a CHD with a hunk in another codec (cdfl audio, huff, zstd) or one that needs a parent file says so on its row. A game that can't be checked says why on its row (list download failed, key refused, cue sheet's track not found, CHD it can't read, not a recognised disc), and the same reason goes to Settings → Feedback & Diagnostics → Export activity log. Save report writes an HTML page to Download/Sorted.",
                ),
                ManualEntry(
                    "Collection Report",
                    "Run it on your ROMs folder: a searchable HTML page of every game in its console subfolders, with a console filter and a switch for games you have on more than one console. Saved to Download/Sorted and opened in your browser.",
                ),
            ),
        ),
        ManualSection(
            id = "app_updates",
            title = "8A. App Updates",
            summary = "Track emulators, import projects, choose builds and review installs",
            icon = Icons.Filled.SportsEsports,
            tint = Pal.Mint,
            entries = listOf(
                ManualEntry(
                    "Queue app installations from Updates",
                    "Open Updates, the fifth bottom tab on phones or the Updates icon on the side rail. Choose Manage watches to add apps, change channels, inspect failed checks or review unconfirmed releases. It shares the Game Tools watch list. Installed apps show their own icon; others show a colored letter. Choose Back to updates to return.\n\n" +
                        "In Manage watches, a solid green UPDATE AVAILABLE label marks an app with a newer version, next to the installed and new version numbers. An outlined NEW RELEASE label means the release changed since you last marked it seen, but Sorted can't tell from the version numbers whether it is newer. Pinned apps, skipped releases and releases below the minimum age get no label. What's new shows up to two short lines from the publisher's own release notes. It is left out when the notes have nothing usable. Open Details for the longer text.\n\n" +
                        "1. Choose Check all and stay on this screen. Only newer versions of installed apps appear. Skipped releases, pinned apps and releases below the minimum age stay hidden, even after download.\n2. Choose Update all to download the suggested build for every listed app, or press Update beside one app. To pick different APKs, choose Review updates, then Review selected and queue the downloads. An app shows Choose build when Sorted cannot pick one safely, and two channels of one app are left out of Update all. Sorted verifies each APK before offering it for installation.\n3. When the downloads end, the install list opens here. If you left the tab, it opens when you return. Tap Install. You can also press Install beside one app, or choose Queue installs later. If Android asks for install access, return to Updates and start the queue again after granting it. Sorted runs any configured backups and checks the APK again before each Android prompt. Approve each update separately. On a controller, move with the D-pad and press A. Cancelling stops the queue, and so does Stop queue, even during a long backup; the downloads stay ready. If Android cleared a download because storage ran low, queue it again. To retry, open Queue installs again during this session. Sorted updates itself last: Android closes and reopens Sorted, and its leftover download is removed then.\n\n" +
                        "Release-alert notifications open this tab directly (link: sorted://tab/updates).",
                ),
                ManualEntry(
                    "Sorted tracks its own updates",
                    "Sorted ships with a built-in watch for its own GitHub repository (Shigarui/sorted-android, Stable channel). When a new release is published, Check all picks it up like any other tracked app. You can remove this watch, change its channel or skip a release the same way you would any other watch.",
                ),
                ManualEntry(
                    "Start here · Track your first emulator",
                    "1. In Files, open a local, SD card or USB folder. Press Select or R2 and choose Game Tools → App Updates. On touch, tap + → Game tools → App Updates.\n2. Open Emulators and choose Track beside a publisher such as Dolphin, RetroArch or PPSSPP.\n3. Go back, choose Check all and open Details. Tracking adds a watch. You decide what to download and install.",
                ),
                ManualEntry(
                    "GitHub importer · Browse public repositories and stars",
                    "1. Choose Add / import → Import from GitHub. Enter a GitHub username, not an email, password or token. Choose Browse. No sign-in is needed.\n2. Choose Owned for that account’s projects, Starred for its favorites, or All for both. Forks and archived projects are labeled.\n3. Check the rows you want. Search or change filters without losing your selections. Clear the search and other filters, then choose Selected to see everything you checked.\n4. Choose Preview. Review duplicates and available slots, then choose Track to add the new Stable watches. Return to the list and choose Check all.",
                ),
                ManualEntry(
                    "Retro gaming filters · Find handheld projects",
                    "Try Starred → Retro gaming → Android hints to narrow a long list. Search for an owner, a project or a label, such as GPU drivers. For desktop utilities that prepare a microSD card, turn off Android hints and search for ROMs & saves.\n\nOther labels include Emulation, Ports & recompilations, Handheld tools, Controllers, Frontends and PC games on Android. A project can match several. Sorted looks at names, descriptions and topics. These clues cannot confirm that a project publishes an APK or supports your device.",
                ),
                ManualEntry(
                    "GitHub profile privacy and missing results",
                    "Remember username saves the name locally for next time. Choose Forget on the username screen to clear it. Imports are snapshots. Browse again to add new stars.\n\nThe newest repositories and stars are at the top, up to 1,000 of each. Your own private repositories come first if you saved a GitHub key that can see them. Sorted combines duplicates and can reuse a successful lookup for 10 minutes. Choose Refresh above the list to ask GitHub again now. A warning may mean the list is incomplete. Retry later if a page failed or GitHub limited requests. A partial result from a failed page is not cached.",
                ),
                ManualEntry(
                    "Add a source or import an Obtainium list",
                    "In Add / import, paste a GitHub owner/repo or a public project link. Use full HTTPS links for GitLab.com or Codeberg.org. Choose Preview, or use Open list or Obtainium JSON for an existing export. Review channels, package IDs and APK filename filters before choosing Track. The limit is 50 watches, including separate channels.\n\nSimple alternatives, wildcards and anchors are supported. Advanced settings, credentials and custom requests do not transfer. Check any watch held for review. Clear imported APK filter removes the restriction and resets the last check. Check again before choosing a build.",
                ),
                ManualEntry(
                    "Stable, Beta and Nightly · Where did my release go?",
                    "GitHub checks search 20 recent releases. Stable excludes prereleases and nightlies. If no stable release appears there, Sorted also asks GitHub for its latest stable release. Beta looks for other prereleases. Nightly looks for nightly names or tags. GitLab channels use release titles and tags.\n\nOn GitHub, GitLab and Codeberg, Sorted can skip newer releases without a matching APK and show an older one from recent results. The Dolphin, PPSSPP and RetroArch presets check only the current build for the channel. Check the tag, channel and filename filter before downloading. A fork may publish no builds at all.\n\nObtainium’s older-release fallback setting does not transfer. These rules already apply to existing watches. You can keep them without importing again.",
                ),
                ManualEntry(
                    "Channels, skips and pins",
                    "Open Channels & controls on a watch to add another channel for the same source. Keep Stable, Beta and Nightly side by side where available. Skip this release hides that exact release from alerts and bulk review and blocks its installation until you undo the skip. A replaced nightly APK can qualify as a new release. Pin installed version pauses background checks and prevents Sorted from installing updates for that known package, including via other watches. Hold updates pauses an unmatched watch. Manual checks still work. Unpin to resume. Other installers are unaffected.",
                ),
                ManualEntry(
                    "Details · Remember an APK variant",
                    "Choose Details and select the edition that matches your installed app. For example, check whether you use RetroArch AArch64 or universal. Choose Remember variant to reuse that filename pattern for this watch and channel, including in bulk review. If the match is missing or ambiguous, choose manually. Forget variant returns to CPU suggestions.\n\nChanging the saved choice clears the old APK hints. Check again to refresh them. A suggested build still needs review.",
                ),
                ManualEntry(
                    "Installed versions and unverified APK metadata",
                    "Sorted compares release tags, build numbers and dated nightlies. For a matching single APK, a verified Android version code takes priority. An unclear comparison stays unconfirmed. Android may hide installed apps.\n\nChecks can request parts of a remote APK to read its package and version. These hints do not verify the publisher. If a server cannot supply metadata, Sorted may wait 24 hours before trying the same file again. You can still download and verify a supported APK.",
                ),
                ManualEntry(
                    "Optional GitHub key for more checks",
                    "Most people do not need a key. Sorted works without signing in, and GitHub allows 60 requests an hour that way. If you track many apps or share an internet address with other people, a key from your own GitHub account raises the limit to 5,000.\n\n1. Open Updates → Manage watches → GitHub key, then choose Create a key on GitHub.\n2. Make a fine-grained token. Keep Public repositories and add no permissions. Pick an expiry date you are comfortable with.\n3. Paste it into Sorted and choose Save and test. Testing does not use your limit.\n\nPrivate projects: to track your own private repositories, choose All repositories or Only select repositories in step 2, and under Repository permissions set Contents to Read-only. A Public repositories key cannot see them. Only select repositories does not include repositories you create later: edit the key on GitHub to add each one, or choose All repositories. You do not need to paste the key again. Then browse your own GitHub username: private projects are listed first, newest at the top, and have a Private filter. Choose Refresh after you change the key or create a repository. You can also add one in Manage watches as owner/name. It needs a release with an APK attached. The names of watched projects are part of settings backups and list sync.\n\nSorted encrypts the key on this device and sends it only to api.github.com. It is not part of settings backups or list sync, and it is hidden in shared logs, so enter it again on a new device. If the key expires or is rejected, Sorted goes back to public access and tells you. Forget key removes it from this device. Delete it on GitHub as well to cancel it completely.",
                ),
                ManualEntry(
                    "Background checks, notifications and minimum release age",
                    "Open Background checks. Scheduled checks are off by default. Choose 6h, 12h or 24h. Unmetered only and Require charging restrict scheduled checks. Android may delay them. Enable notifications to receive grouped alerts. Tap an alert to review releases. Mark seen suppresses that release.\n\nEvery scheduled run covers all watched apps, starting with the one that has waited longest. GitHub allows 60 anonymous requests an hour. To save them, Sorted first asks GitHub's free release feed whether a quiet project changed, and uses the hourly allowance only if it did, if it released within two days, or if about a day has passed. An APK added late to an older release can therefore take up to about 40 hours to appear. Check on a single app always asks GitHub directly, and so does the Nightly channel. If the allowance runs out during a background check, Sorted continues with the remaining apps when it resets.\n\nIf GitHub asks Sorted to wait, every GitHub check in Sorted waits, even after a restart, and the message says when to retry. Updates already found stay listed, and waiting does not count as a failed check. Background checks leave 15 requests an hour for you. The GitHub picker shares the same limit. Switching to another network can end the wait sooner.\n\nWant to wait before updating? Set Minimum release age to 1, 3 or 7 days. This delays alerts and bulk updates for dated releases. You can still check manually. Select Off in the age row to remove the delay.",
                ),
                ManualEntry(
                    "Bulk updates and interrupted downloads",
                    "1. Choose Check all, then Bulk update. If checks are missing, choose Check & bulk update. Review each suggested build. An unmatched package may be a new installation.\n2. Choose Review selected to check filenames and total size, then confirm with Queue downloads (the button shows the count). For one app use Details → Download and verify.\n3. Open the Files transfer banner for progress. If the connection fails, retry the same APK within 24 hours. Compatible servers can resume the download. Others restart it. Cancelling discards the partial file.\n4. Return to App Updates → Review downloads during this session. Approve each installation separately.",
                ),
                ManualEntry(
                    "Verify the APK and signer before installing",
                    "App Updates accepts standalone APKs up to 2 GiB. Sorted checks the downloaded signature and any published SHA-256. For a first install, compare the package and signer fingerprint with the publisher independently before choosing Trust signer and install. Approval can persist even if you cancel the Android prompt. Choose Discard download if unsure.\n\nSorted checks the installed version when visible and blocks package mismatches, unrelated signers and downgrades. If the same version is already installed, Sorted says so and the button reads Install anyway, which is useful for a rebuilt APK with an unchanged version number. Install it from the app's own details, because the install queue leaves same versions out. A verified signing-key rotation can be accepted. Android handles the final installation.",
                ),
                ManualEntry(
                    "Automatic backups before app installation",
                    "Under each app, choose Backup and add local save and configuration folders. Optionally include the installed package’s Android/data folder with Deep Access. Close the emulator. When you request installation, Sorted creates and verifies ZIPs in Download/Sorted Update Backups. Missing, empty or unreadable folders block installation. Extract folder ZIPs to a separate directory before restoring files manually. Restore data ZIPs through Android/data backup. Keep these unencrypted archives private and delete old copies manually.",
                ),
                ManualEntry(
                    "Health · Failed checks and skipped releases",
                    "After Check all, open Health. Repeated check failures flags three or more failures. Newer releases filtered out shows where a more recent build did not match. Review the source, APK filter and channel. You can also look for newer versions, old releases or archived projects. Check project archive status contacts the hosts separately. An old release alone does not mean a project is abandoned.",
                ),
                ManualEntry(
                    "Sync list · Share watches between handhelds",
                    "Choose Sync list → Choose sync folder. Pick the same private Google Drive, NAS WebDAV, SFTP or FTPS folder on both devices. Finish or discard pending downloads first. Choose Preview sync. For channel conflicts, keep both and choose which channel is primary. Choose Sync both lists, then repeat on the other device.\n\nSync is manual and additive. Removing a local watch does not delete the shared entry. The unencrypted sorted-apps.json contains public sources and channels. Pins, skips, backup paths, APK choices and trust decisions stay local.",
                ),
                ManualEntry(
                    "Remove a watch or reset trust",
                    "Choose Remove → Stop tracking and forget signer to delete the local watch and its saved settings. This does not uninstall the app. If you add the watch again, verify its identity again. Reset trusted package and signer lets you review an identity again without removing the watch. Never reset trust just to dismiss an unexpected signer warning.",
                ),
            ),
        ),
        ManualSection(
            id = "themes_diag",
            title = "9. Themes, Backup, Security & Diagnostics",
            summary = "Palette customization, settings backup & transfer, encryption, feedback, and safe log exports",
            icon = Icons.Filled.Palette,
            tint = Pal.Gold,
            entries = listOf(
                ManualEntry(
                    "15-Slot ThemeStore",
                    "Under Settings → Theme, swipe through the presets (left and right on a controller). Each card is drawn in its own colors; tap the front one or press A to use it, and Undo brings back what you had. You can also edit individual surface/accent/text colors with the HSV picker and turn frosted glass on or off.",
                ),
                ManualEntry(
                    "Randomize Theme",
                    "Settings → Theme → Randomize picks two matching hues (analogous, complementary, split or triadic) and fills all 15 colors with a new dark look. Text, buttons, links and highlights are checked for contrast, so a random theme is always readable. Tap Randomize again for another, or Undo to get back the colors you had before.",
                ),
                ManualEntry(
                    "Move Android/data to a new phone",
                    "In Settings → Storage & Deep Access, connect the built-in helper or Shizuku on both phones. A folder grant covers only that folder. Close the apps whose files you want to move. In Settings → Android/data backup → Choose folders, search by package name or Select all with an empty search. Only visible items on primary storage are included, with hidden files and empty folders. This moves shared files, not installed apps, private databases, logins or Android settings. Allow space for a temporary ZIP plus the output. If a selected item disappears, check access and choose again.",
                ),
                ManualEntry(
                    "Export and schedule Android/data",
                    "Export ZIP saves to Downloads. For automatic upload, sign in under Connections, pick Google Drive, Dropbox or OneDrive and tap Back up and upload. Each run creates a dated ZIP in Sorted Backups under that connection’s root. ZIPs are unencrypted and can contain sensitive files. Use a private location. Daily or Weekly repeats the saved selection starting one interval later, on unmetered networks with enough battery. Android may delay work. Check the last result, especially after a reboot. Turn scheduling off to change folders or reselect an edited connection.",
                ),
                ManualEntry(
                    "Auto-delete old Android/data backups",
                    "In Settings → Android/data backup, choose a destination, tap Auto-delete, enter 1–3650 days and Save. It starts off. After a successful save, Sorted keeps the new ZIP and removes eligible ZIPs last modified more than that many days ago. Downloads covers Sorted’s own exports. In the cloud, set Keep at least to protect the newest uploads even when they expire. For example, 30 days and 3 keeps all uploads from the last 30 days and at least the newest 3, including the new ZIP. Only uploads tagged by this installation count. Other devices’ ZIPs and untagged backups from before 0.9.18 stay available to restore. Reinstalling creates a new tag. Missing dates are skipped and reported. Look for Scheduled in the last result to confirm a scheduled run. Tap Auto-delete again to turn it off. Changing destinations also turns it off.",
                ),
                ManualEntry(
                    "Restore an Android/data ZIP",
                    "Install and open the target apps once to create their folders, then close them. In Android/data backup, select the same cloud connection and Browse cloud backups, or Import ZIP from files. Choose your own trusted Sorted backup and confirm Restore. Sorted checks paths, sizes and checksums before merging folders. Existing files and missing protected app folders are skipped and counted. Completed files stay if stopped, so you can retry. Check the result and open your apps before erasing the old phone. Apps may require their own migration or sign-in.",
                ),
                ManualEntry(
                    "Backup, Export & Import Settings",
                    "Settings → Backup & Transfer → Export settings saves your rules, folder toggles, bookmarks, saved connections (address, user, port, folder; no secrets), the apps you track in App Updates with their channels, filters, pins and skips, theme colors and settings to one JSON file. On a new phone, or after reinstalling, install Sorted, tap Import settings and pick that file: rules and toggles with the same ID are replaced, tracked apps you don't have yet are added and existing ones stay as they are, nothing else is deleted, and Sorted reopens with everything in place. Passwords are never in the file (NAS, SFTP/FTP/WebDAV, cloud sign-ins, RetroAchievements key, built-in ADB pairing): enter them again after importing. Rules for folders you picked with the Android folder picker (SAF) need that folder picked again on the new phone. The file is plain text you can read; keep it somewhere private anyway because it lists your folders and server addresses.",
                ),
                ManualEntry(
                    "Go back to an older version of Sorted",
                    "Every published version stays on the releases page: github.com/Shigarui/sorted-android/releases. Android does not install an older version over a newer one, so you have to uninstall Sorted first.\n\n1. Wait for transfers and rules to finish. Then use Settings → Backup & Transfer → Export settings and check that you can find the file.\n2. Download the older APK from the releases page before you uninstall.\n3. Uninstall Sorted. Your own files stay where they are, and so do items in Sorted's trash.\n4. Install the older APK with another file manager or your browser.\n5. Open Sorted, tap Import settings and pick the exported file.\n\nThe export has no passwords, keys or sign-ins, so enter those again. Activity history is lost, so export the activity log first if you need it. Allow storage, notifications and Deep Access again, and choose picked folders and the automatic backup folder again. Versions before 1.0.42 ignore the list of tracked apps in the file.\n\nIf you track Sorted in App Updates, open its details and choose Skip this release so the version you left is not offered again. If something broke, please use Send feedback so it can be fixed in a new version.",
                ),
                ManualEntry(
                    "Automatic Backups",
                    "In Backup & Transfer, turn on Automatic backup and choose a folder (a Drive-synced folder keeps copies off the phone). Sorted saves a file named sorted-backup-YYYYMMDD-HHMMSS.json there right away and then every day, 3 days, week, 2 weeks or month, whichever you pick. 'Keep' sets how many stay: older Sorted backups are deleted, and only files with that exact name pattern, never anything else in the folder (Keep all deletes nothing). Back up now runs one immediately and the card shows the last result, including why a backup failed (for example the folder permission was lost: choose the folder again). Android may run the schedule a little late to save battery. The interval and keep count travel with exports; the folder and the on/off switch do not, since the folder must be chosen on each phone.",
                ),
                ManualEntry(
                    "Encryption & Diagnostics Export",
                    "All NAS passwords, SFTP keys, cloud refresh tokens, and built-in ADB private keys are encrypted with Android Keystore AES-256-GCM. Settings → Feedback & Diagnostics → Export activity log writes a troubleshooting file to Download/Sorted/ with the same privacy cleaning as Send feedback (below).",
                ),
                ManualEntry(
                    "Send feedback, report a problem or an error",
                    "Settings → Feedback & Diagnostics → Send feedback. Pick Problem, Error or crash, Feature request or Other, write a short title and what happened (or what you'd like), and optionally the steps to make it happen again. Add up to 5 screenshots. Capture a screen hides the form and shows a small Capture bar: go to the tab, folder or screen that shows the problem and tap Capture (on a handheld, press Select); the picture is added and the form comes back with your text kept. Back to the form cancels, and the arrows button moves the bar to the top or bottom. Capture takes Sorted's own screen only: open dialogs, menus and the status bar are not in it, so for those take a screenshot with Power + Volume down and tap Add screenshots. Tap a screenshot to remove it. Include the activity log is on by default. Preview shows exactly what will be sent and what was removed. Email opens your e-mail app with the report, activity log and screenshots attached, addressed to Sorted support; this is the fastest way to report a problem. Send… saves the report to Download/Sorted and opens Android's share sheet (e-mail, Drive, a chat app) with the report and screenshots attached. GitHub issue saves the same file and opens a pre-filled issue on the Sorted GitHub page; attach the report and screenshots there yourself, since a link can't carry files. Nothing leaves the phone until you pick an app or submit the issue.",
                ),
                ManualEntry(
                    "What is removed from logs and reports (privacy)",
                    "Before the activity log is written, every line has logins inside links (user:password@), Authorization and cookie headers, password=, token=, key= style values, GitHub, Google, Dropbox and other access tokens, private keys, e-mail addresses, IP addresses (shown as [lan-ip], [tailscale-ip] or [ip]), MAC addresses and Tailscale or home-NAS host names (ts.net, DuckDNS, Synology, QNAP) replaced. When you send feedback or export, Sorted also hides this phone's own saved values wherever they appear: NAS addresses, user and password, every connection's host, user, password and key, cloud tokens, Custom WebDAV details, the RetroAchievements user and key, the optional GitHub key, and the built-in ADB key. Your own typed title and description are cleaned the same way. Screenshots are re-saved as new JPEG images (longest side 1600 px), which drops photo location and camera details, but anything visible on screen stays: check them before sending. File and folder names stay in the log because they are needed to find problems.",
                ),
            ),
        ),
        ManualSection(
            id = "credits",
            title = "10. Credits & Open-Source Licenses",
            summary = "Sorted license (Apache-2.0), bundled libraries (LGPL-2.1, UnRAR, MIT, BSD), and clean-room credits",
            icon = Icons.AutoMirrored.Filled.MenuBook,
            tint = Pal.Mint,
            entries = listOf(
                ManualEntry(
                    "Sorted License",
                    "Sorted is licensed under the Apache License, Version 2.0 (Copyright 2026 Shigarui). See LICENSE, NOTICE, THIRD_PARTY_LICENSES.md and licenses/ in the source and APK assets. Additional credits include SPAKE2 Android (LGPL 3.0), Bouncy Castle, SLF4J, Okio and Apache Commons.",
                ),
                ManualEntry(
                    "Apache-2.0, MIT, BSD & 0BSD Libraries",
                    "• Apache-2.0: AndroidX / Jetpack (Compose, Room, WorkManager, DocumentFile, Core, Activity, Lifecycle), Kotlin & kotlinx.coroutines, KSP, OkHttp (Square), Apache Commons Net, Apache Commons Compress, Conscrypt Android, Android apksig (Android Open Source Project), and libadb-android (Muntashir Al-Islam; dual-licensed GPL-3.0-or-later OR Apache-2.0, used under Apache-2.0).\n" +
                        "• MIT: Shizuku API & Provider (RikkaApps / RikkaW).\n" +
                        "• Revised BSD-3-Clause: JSch (mwiede fork; originally Atsuhiko Yamanaka / JCraft, Inc., with BSD/ISC components).\n" +
                        "• 0BSD: XZ for Java (Lasse Collin / Tukaani Project).\n" +
                        "• Android SDK / Google APIs ToS: Google Play Services Auth.",
                ),
                ManualEntry(
                    "7-Zip-JBinding-4Android (GNU LGPL-2.1) & junrar (UnRAR License)",
                    "• 7-Zip-JBinding-4Android (SorrowBlue, wrapping Boris Brodski's 7-Zip-JBinding and Igor Pavlov's 7-Zip / p7zip) is licensed under the GNU LGPL v2.1 (with the unRAR restriction on RAR decompression) and is dynamically linked unmodified as lib7-Zip-JBinding.so. Source code: Maven Central (com.sorrowblue.sevenzipjbinding), sourceforge.net/projects/sevenzipjbind/, 7-zip.org. You may relink a modified version by rebuilding Sorted from its public source.\n" +
                        "• junrar (Edmund Wagner & contributors, derived from Alexander Roshal's UnRAR sources) is used under the UnRAR License solely as a RAR extraction fallback. Neither library is used to create RAR archives.",
                ),
                ManualEntry(
                    "Format Specifications, Clean-Room Rewrites & Runtime Data",
                    "Rewritten from scratch in Kotlin against public specs/behaviors (no source copied): MAME CHD v5 & libchdr (BSD-3-Clause, ECMA-130 Annex A CD-ROM ECC), RetroAchievements rcheevos rc_hash (MIT) & Web API, GameForge feature design (MIT), ISO 9660, ES-DE console folder conventions, and RetroArch save/state/playlist layouts. Game name .dat lists are downloaded on demand at runtime from libretro-database (CC-BY-SA-4.0), No-Intro, and Redump (not bundled in this app).",
                ),
                ManualEntry(
                    "Obtainium · App Updates inspiration",
                    "Obtainium by ImranR98 and contributors inspired Sorted’s App Updates workflow and support for importing Obtainium lists. Sorted implements these features independently in Kotlin. Obtainium is licensed under the GNU General Public License v3.0 (GPL-3.0).\n\nhttps://github.com/ImranR98/Obtainium",
                    copyLabel = "Copy Obtainium project link",
                    copyValue = "https://github.com/ImranR98/Obtainium",
                ),
                ManualEntry(
                    "UI Inspiration & AI Development Assistants",
                    "UI/workflow inspiration (no code copied): Solid Explorer (dual-pane & off-heap native 7-Zip architecture), Everything by voidtools (instant filename index & filter syntax), Niagara Launcher (edge wave alphabet scroller), Microsoft PowerRename and Flut Renamer (bulk rename workflow). Built with assistance from Anthropic Claude (Claude Code / Desktop), Google Gemini & Antigravity, OpenAI Codex, Perplexity Computer, and the ucas MCP server.",
                ),
            ),
        ),
    )

    fun filterSections(query: String): List<ManualSection> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return sections
        return sections.mapNotNull { sec ->
            val sectionMatches = sec.title.lowercase().contains(q) || sec.summary.lowercase().contains(q)
            val matchedEntries = if (sectionMatches) {
                sec.entries
            } else {
                sec.entries.filter { e ->
                    e.heading.lowercase().contains(q) || e.body.lowercase().contains(q)
                }
            }
            if (matchedEntries.isEmpty()) null else sec.copy(entries = matchedEntries)
        }
    }
}

@Composable
fun ManualScreen(onClose: () -> Unit) {
    val ctx = LocalContext.current
    var collapsed by rememberMainBarCollapsed(CollapsedBars.MANUAL)
    var query by remember { mutableStateOf("") }
    var expandedIds by remember { mutableStateOf(setOf(ManualContent.sections.first().id)) }
    val visibleSections = remember(query) { ManualContent.filterSections(query) }
    val searching = query.isNotBlank()

    fun copyToClipboard(label: String, value: String) {
        val cm = ctx.getSystemService(ClipboardManager::class.java)
        cm?.setPrimaryClip(ClipData.newPlainText(label, value))
        toast(ctx, "Copied $label")
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp)) {
        // Top header
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            IconButton(onClick = onClose) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Pal.Text)
            }
            Icon(Icons.AutoMirrored.Filled.MenuBook, null, tint = Pal.Mint, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(8.dp))
            if (collapsed) {
                Text(if (searching) "Search · $query" else "Sorted User Manual",
                    Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
            } else Column(Modifier.weight(1f)) {
                Text("Sorted User Manual", style = MaterialTheme.typography.titleLarge)
                Text("v${BuildConfig.VERSION_NAME} · Tap any chapter to expand", style = MaterialTheme.typography.bodySmall)
            }
            BarToggle(collapsed, "manual header") { collapsed = !collapsed }
        }

        Spacer(Modifier.height(8.dp))

        // Live search box
        if (!collapsed) OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text("Search manual (e.g. Google Drive, Niagara, Android/data, NAS…)") },
            leadingIcon = { Icon(Icons.Filled.Search, null, tint = Pal.Silver) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { query = "" }) {
                        Icon(Icons.Filled.Close, "Clear search", tint = Pal.Silver)
                    }
                }
            },
            singleLine = true,
            modifier = Modifier.padding(bottom = 8.dp).stickField().fillMaxWidth(),
        )

        // Quick expand/collapse row
        if (!collapsed && !searching) {
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FrostButton("Expand All") { expandedIds = ManualContent.sections.map { it.id }.toSet() }
                FrostButton("Collapse All") { expandedIds = emptySet() }
                FrostButton("Copy SHA-1", icon = Icons.Filled.ContentCopy) {
                    val sha = ManualContent.signingSha1(ctx)
                    if (sha != null) copyToClipboard("Signing SHA-1", sha)
                    else toast(ctx, "Could not read signing SHA-1")
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        if (visibleSections.isEmpty()) {
            EmptyState(
                icon = Icons.Filled.Search,
                title = "No matching topics",
                body = "Try searching for 'Google Drive', 'Niagara', 'rules', 'Android/data', 'SAF', or 'NAS'.",
            )
        } else {
            val list = androidx.compose.foundation.lazy.rememberLazyListState()
            bindFormList(list)
            LazyColumn(
                state = list,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(bottom = 84.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(visibleSections, key = { it.id }) { section ->
                    val expanded = searching || section.id in expandedIds
                    GlassCard {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    expandedIds = if (section.id in expandedIds) expandedIds - section.id else expandedIds + section.id
                                },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(section.icon, null, tint = section.tint, modifier = Modifier.size(22.dp))
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(section.title, style = MaterialTheme.typography.titleMedium, color = Pal.Text)
                                Text(section.summary, style = MaterialTheme.typography.bodySmall, color = Pal.Silver)
                            }
                            Icon(
                                imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                                contentDescription = if (expanded) "Collapse" else "Expand",
                                tint = Pal.Silver,
                            )
                        }

                        AnimatedVisibility(visible = expanded) {
                            Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
                                section.entries.forEach { entry ->
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(
                                            entry.heading,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = section.tint,
                                        )
                                        Text(
                                            entry.body,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Pal.Text.copy(alpha = 0.92f),
                                        )
                                        if (entry.action == ManualContent.ACTION_SETUP) {
                                            Spacer(Modifier.height(2.dp))
                                            FrostButton("Run the setup wizard") { UiRequests.showSetup = true }
                                        }
                                        if (entry.copyLabel != null && entry.copyValue != null) {
                                            Spacer(Modifier.height(2.dp))
                                            FrostButton(entry.copyLabel, icon = Icons.Filled.ContentCopy) {
                                                val v = if (entry.copyValue == ManualContent.COPY_RUNTIME_SHA1) {
                                                    ManualContent.signingSha1(ctx)
                                                } else entry.copyValue
                                                if (v != null) copyToClipboard(entry.copyLabel, v)
                                                else toast(ctx, "Could not read signing SHA-1")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
