package com.shigarui.sorted.ui

import com.shigarui.sorted.App
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.shigarui.sorted.data.BookmarkEntity
import com.shigarui.sorted.data.ConflictPolicy
import com.shigarui.sorted.data.MatchMode
import com.shigarui.sorted.data.RuleAction
import com.shigarui.sorted.data.SortRuleEntity
import com.shigarui.sorted.data.StorageType
import com.shigarui.sorted.data.TriggerMode
import com.shigarui.sorted.rules.RuleMatcher
import com.shigarui.sorted.rules.RulePhrase
import com.shigarui.sorted.rules.RuleSafety
import com.shigarui.sorted.rules.RuleSchedule
import com.shigarui.sorted.storage.FileEntry
import com.shigarui.sorted.storage.FileKind
import com.shigarui.sorted.storage.FilePaths
import com.shigarui.sorted.storage.LocalStorage

/**
 * Full "If That, Then This" Rule Editor.
 * Used both when long-pressing a file in the file manager and when creating/editing rules independently.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RuleEditorDialog(
    initial: SortRuleEntity,
    bookmarks: List<BookmarkEntity>,
    oppositePaneLocation: Pair<StorageType, String>? = null,
    isNew: Boolean = true,
    onDismiss: () -> Unit,
    onSave: (SortRuleEntity) -> Unit,
) {
    var name by remember { mutableStateOf(initial.name) }
    var priorityText by remember { mutableStateOf(initial.priority.toString()) }
    var enabled by remember { mutableStateOf(initial.enabled) }
    var srcType by remember { mutableStateOf(initial.srcStorage) }
    var srcPath by remember { mutableStateOf(initial.sourcePath) }
    var includeSubfolders by remember { mutableStateOf(initial.includeSubfolders) }
    var matchMode by remember { mutableStateOf(initial.mode) }
    var matchPattern by remember { mutableStateOf(initial.matchPattern) }
    var action by remember { mutableStateOf(initial.ruleAction) }
    var dstType by remember { mutableStateOf(initial.dstStorage) }
    var dstPath by remember { mutableStateOf(initial.destPath) }
    var conflict by remember { mutableStateOf(initial.conflict) }
    var trigger by remember { mutableStateOf(initial.trigger) }
    var schedule by remember { mutableStateOf(initial.schedule) }
    val folderConfigs by App.repo.folderConfigsFlow.collectAsState(initial = emptyList())
    val startInDays = initial.olderThanHours > 0 && initial.olderThanHours % 24 == 0
    var ageInDays by remember { mutableStateOf(initial.olderThanHours == 0 || startInDays) }
    var ageText by remember {
        mutableStateOf(
            when {
                initial.olderThanHours <= 0 -> ""
                startInDays -> (initial.olderThanHours / 24).toString()
                else -> initial.olderThanHours.toString()
            }
        )
    }
    var deleteAfterExtract by remember { mutableStateOf(initial.deleteAfterExtract) }
    var minSize by remember { mutableStateOf(initial.minSizeBytes) }
    var maxSize by remember { mutableStateOf(initial.maxSizeBytes) }
    var describe by remember { mutableStateOf("") }
    var understood by remember { mutableStateOf<List<String>?>(null) }
    var testName by remember { mutableStateOf("") }
    val drives by com.shigarui.sorted.storage.StorageVolumes.volumes.collectAsState()

    /** Fills the editor from a plain sentence ("delete all files but leave folders and subfolders"). */
    fun applyDescription(text: String) {
        val r = RulePhrase.parse(text)
        understood = r.understood
        if (r.isEmpty) return
        val root = LocalStorage.defaultRoot()
        fun isPhone(p: String) = !p.startsWith("/") || p.startsWith("/storage/") || p.startsWith("/sdcard")
        r.action?.let { action = it; if (it == RuleAction.COPY) conflict = ConflictPolicy.SKIP }
        r.includeSubfolders?.let { includeSubfolders = it }
        r.mode?.let { matchMode = it }
        r.pattern?.let { matchPattern = it }
        r.olderThanHours?.let { h ->
            ageInDays = h % 24 == 0
            ageText = (if (ageInDays) h / 24 else h).toString()
        }
        r.minSizeBytes?.let { minSize = it }
        r.maxSizeBytes?.let { maxSize = it }
        r.trigger?.let { trigger = it }
        r.schedule?.let { schedule = it }
        r.deleteAfterExtract?.let { deleteAfterExtract = it }
        r.sourcePath?.let { p ->
            if (isPhone(p)) srcType = StorageType.LOCAL
            srcPath = if (srcType == StorageType.LOCAL) RulePhrase.resolvePath(p, root) else p
        }
        r.destPath?.let { p ->
            if (isPhone(p)) dstType = StorageType.LOCAL
            dstPath = if (dstType == StorageType.LOCAL) RulePhrase.resolvePath(p, root) else p
        }
        if (action == RuleAction.EXTRACT && dstPath.isBlank()) {
            dstType = srcType
            dstPath = srcPath
        }
        if (isNew && name == initial.name) name = text.trim().replaceFirstChar { it.uppercase() }.take(60)
    }

    val extractNotLocal = action == RuleAction.EXTRACT && (srcType != StorageType.LOCAL || dstType != StorageType.LOCAL)
    val olderThanHours = (ageText.toIntOrNull() ?: 0).coerceIn(0, 100_000) * (if (ageInDays) 24 else 1)
    val regexProblem = if (matchMode == MatchMode.REGEX) RuleMatcher.regexError(matchPattern.trim()) else null
    val safetyProblem = RuleSafety.problem(
        initial.copy(action = action.name, includeSubfolders = includeSubfolders, destType = dstType.name, destPath = dstPath, sourceType = srcType.name, sourcePath = srcPath)
    )
    val canSave = name.isNotBlank() && srcPath.isNotBlank() &&
        (dstPath.isNotBlank() || !action.needsDestination) &&
        matchPattern.isNotBlank() &&
        !extractNotLocal && regexProblem == null && safetyProblem == null

    var picking by remember { mutableStateOf<RuleFolderField?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Pal.Sheet,
        title = { Text(if (isNew) "Create Auto-Sort Rule" else "Edit Auto-Sort Rule") },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Rule name") },
                    singleLine = true,
                    modifier = Modifier.stickField().fillMaxWidth(),
                )

                // --- Describe it: plain words fill in the fields below
                Text("Describe it (optional)", style = MaterialTheme.typography.titleSmall, color = Pal.Mint)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = describe,
                        onValueChange = { describe = it; understood = null },
                        label = { Text("e.g. delete all files but leave folders and subfolders") },
                        modifier = Modifier.stickField().weight(1f),
                    )
                    TextButton(enabled = describe.isNotBlank(), onClick = { applyDescription(describe) }) { Text("Apply") }
                }
                if (describe.isBlank()) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        PHRASE_EXAMPLES.forEach { ex ->
                            AssistChip(onClick = { describe = ex; applyDescription(ex) }, label = { Text(ex) })
                        }
                    }
                }
                understood?.let { lines ->
                    if (lines.isEmpty()) {
                        Text(
                            "Couldn't read that. Try words like delete / move / copy / extract, file types (pdfs, photos, .mkv), " +
                                "\"subfolders\", \"older than 30 days\", \"to Documents\" or \"matching regex ...\".",
                            style = MaterialTheme.typography.bodySmall,
                            color = Pal.Coral,
                        )
                    } else {
                        Text(
                            "Filled in: " + lines.joinToString("; ") + ". Check the fields below, then Save.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Pal.Mint,
                        )
                    }
                }

                // --- IF (Source folder)
                Text("IF file lands in folder", style = MaterialTheme.typography.titleSmall, color = Pal.RustLight)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ruleStorageChoices().forEach { st ->
                        FilterChip(
                            selected = srcType == st,
                            onClick = {
                                srcType = st
                                if (st == StorageType.NAS_WEBDAV && !srcPath.startsWith("/")) srcPath = "/"
                                if (st == StorageType.REMOTE) srcPath = remoteRulePath(srcPath)
                            },
                            label = { Text(st.label) },
                        )
                    }
                }
                OutlinedTextField(
                    value = srcPath,
                    onValueChange = { srcPath = it },
                    label = { Text("Source folder path") },
                    singleLine = true,
                    trailingIcon = {
                        TextButton(onClick = { picking = RuleFolderField.SOURCE }) { Text("Browse") }
                    },
                    modifier = Modifier.stickField().fillMaxWidth(),
                )
                if (bookmarks.isNotEmpty() || (srcType == StorageType.LOCAL && drives.isNotEmpty())) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (srcType == StorageType.LOCAL) drives.forEach { v ->
                            AssistChip(onClick = { srcPath = v.path }, label = { Text(v.label) })
                        }
                        bookmarks.filter { it.storage == srcType }.take(8).forEach { bm ->
                            AssistChip(
                                onClick = { srcPath = bm.path },
                                label = { Text(bm.label) },
                            )
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Include subfolders", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    Switch(checked = includeSubfolders, onCheckedChange = { includeSubfolders = it })
                }

                // --- AND MATCHES
                Text("AND file matches", style = MaterialTheme.typography.titleSmall, color = Pal.RustLight)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    MatchMode.entries.forEach { m ->
                        FilterChip(
                            selected = matchMode == m,
                            onClick = {
                                matchMode = m
                                if (m == MatchMode.MIME_GROUP && matchPattern.lowercase() !in FileKind.entries.map { it.name.lowercase() }) {
                                    matchPattern = FileKind.DOC.name
                                }
                            },
                            label = { Text(m.label) },
                        )
                    }
                }
                OutlinedTextField(
                    value = matchPattern,
                    onValueChange = { matchPattern = it },
                    label = {
                        Text(
                            when (matchMode) {
                                MatchMode.EXTENSIONS -> "Extensions (e.g. pdf, docx, xlsx)"
                                MatchMode.MIME_GROUP -> "Category (IMAGE, VIDEO, AUDIO, DOC, ARCHIVE, APK)"
                                MatchMode.NAME_GLOB -> "Pattern (e.g. Screenshot_*.png, *invoice*)"
                                MatchMode.REGEX -> "Regex (e.g. ^IMG_\\d+\\.jpg$)"
                            }
                        )
                    },
                    isError = regexProblem != null,
                    supportingText = if (regexProblem != null) {
                        { Text("Not a valid regex: $regexProblem", color = Pal.Coral) }
                    } else {
                        null
                    },
                    singleLine = true,
                    modifier = Modifier.stickField().fillMaxWidth(),
                )
                if (matchMode == MatchMode.REGEX || matchMode == MatchMode.NAME_GLOB) {
                    Text(
                        if (matchMode == MatchMode.REGEX) {
                            "Tests the file name, ignoring case; it can match anywhere unless you use ^ and $. " +
                                "With a / in it, it tests the path inside the folder instead (^Camera/.*\\.jpg$). " +
                                "To leave files out, use (?!...): ^(?!.*keep).*\\.pdf$ means every pdf without \"keep\" in its name."
                        } else {
                            "* = anything, ? = one character, ignoring case. With a / in it, it tests the path inside the folder (Camera/IMG_*)."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = Pal.Silver,
                    )
                    if (matchMode == MatchMode.REGEX) {
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            REGEX_EXAMPLES.forEach { (label, rx) ->
                                AssistChip(onClick = { matchPattern = rx }, label = { Text(label) })
                            }
                        }
                    }
                    OutlinedTextField(
                        value = testName,
                        onValueChange = { testName = it },
                        label = { Text("Try a file name (or sub/folder/name)") },
                        singleLine = true,
                        modifier = Modifier.stickField().fillMaxWidth(),
                    )
                    if (testName.isNotBlank() && regexProblem == null) {
                        val t = testName.trim().trimStart('/')
                        val sample = FileEntry(StorageType.LOCAL, FilePaths.join(srcPath, t), FilePaths.name(t), isDir = false)
                    val hit = androidx.compose.runtime.produceState(false, t, matchMode, matchPattern) {
                        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                            RuleMatcher.matchesPattern(sample, matchMode, matchPattern, relativePath = t)
                        }
                    }.value
                        Text(
                            if (hit) "\u2713 Matches" else "\u2717 Doesn't match",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (hit) Pal.Mint else Pal.Coral,
                        )
                    }
                }
                if (minSize > 0L || maxSize > 0L) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            buildString {
                                append("AND size ")
                                if (minSize > 0L) append("over ${FilePaths.humanSize(minSize)}")
                                if (minSize > 0L && maxSize > 0L) append(" and ")
                                if (maxSize > 0L) append("under ${FilePaths.humanSize(maxSize)}")
                            },
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { minSize = 0L; maxSize = 0L }) { Text("Clear") }
                    }
                }
                if (matchMode == MatchMode.MIME_GROUP) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf(FileKind.IMAGE, FileKind.VIDEO, FileKind.AUDIO, FileKind.DOC, FileKind.ARCHIVE, FileKind.APK, FileKind.CODE).forEach { k ->
                            AssistChip(onClick = { matchPattern = k.name }, label = { Text(k.label) })
                        }
                    }
                }

                // --- AND older than (optional age limit)
                Text("AND is older than (optional)", style = MaterialTheme.typography.labelMedium)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = ageText,
                        onValueChange = { ageText = it.filter { ch -> ch.isDigit() }.take(5) },
                        label = { Text("Any age") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.stickField().weight(1f),
                    )
                    FilterChip(selected = !ageInDays, onClick = { ageInDays = false }, label = { Text("Hours") })
                    FilterChip(selected = ageInDays, onClick = { ageInDays = true }, label = { Text("Days") })
                }
                if (olderThanHours > 0) {
                    Text(
                        "Uses the last-modified time. New files are too young when they land, so age rules act on Scheduled or Manual runs.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Pal.Silver,
                    )
                }

                // --- THEN (Action + Destination)
                Text(
                    when (action) {
                        RuleAction.SYNC_ONE, RuleAction.SYNC_TWO, RuleAction.SYNC_MOVE -> "THEN ${action.label}"
                        RuleAction.DELETE -> "THEN delete"
                        RuleAction.EXTRACT -> "THEN extract to"
                        RuleAction.SORT_GAMES -> "THEN sort games into console folders under"
                        else -> "THEN move / copy to"
                    },
                    style = MaterialTheme.typography.titleSmall,
                    color = if (action == RuleAction.DELETE) Pal.Coral else Pal.BlueLight,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    RuleAction.entries.forEach { a ->
                        FilterChip(
                            selected = action == a,
                            onClick = {
                                action = a
                                if (a.isSync) {
                                    if (trigger == TriggerMode.INSTANT) trigger = TriggerMode.SCHEDULED
                                }
                                if (a == RuleAction.COPY) conflict = ConflictPolicy.SKIP
                                if (a == RuleAction.SORT_GAMES) {
                                    if (matchMode == MatchMode.EXTENSIONS && matchPattern == "pdf") matchPattern = "*"
                                }
                                if (a == RuleAction.EXTRACT) {
                                    if (matchMode == MatchMode.EXTENSIONS && matchPattern == "pdf") matchPattern = "zip, rar, 7z"
                                    if (dstPath.isBlank() && srcType == StorageType.LOCAL) {
                                        dstType = StorageType.LOCAL
                                        dstPath = srcPath
                                    }
                                }
                            },
                            label = { Text(a.label) },
                        )
                    }
                }
                if (action == RuleAction.DELETE && includeSubfolders) {
                    Text(
                        "Every matching file in this folder and all its subfolders is deleted. The folders themselves always stay.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Pal.Coral,
                    )
                }
                if (action.isSync) {
                    Text(when (action) {
                        RuleAction.SYNC_MOVE -> "Move matching files after verifying each copy. Existing names stay untouched."
                        RuleAction.SYNC_TWO -> "Copy new files and edits both ways. A deleted file returns from the other side. Conflicting edits stay separate."
                        else -> "Copy new files and source edits to the destination. Keep destination edits and extra files."
                    } + " Local folders only. Turn on subfolders to preserve the tree. Use * for all files.",
                        style = MaterialTheme.typography.bodySmall, color = Pal.Gold)
                }
                safetyProblem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Pal.Coral) }
                if (action == RuleAction.DELETE) {
                    Text(
                        "On phone storage, deleted files go to Sorted's trash for 30 days (if Use trash is on in Settings). Google Drive and OneDrive use their own trash; elsewhere they're deleted for good. Use Dry Run on the Rules screen first to see what would go.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Pal.Coral,
                    )
                }
                if (action == RuleAction.SORT_GAMES) {
                    Text(
                        "Each game goes into a console folder under the destination (snes, psx, gba, switch…). Sorted recognises games by extension and, on phone storage, by looking inside .bin, .iso, .cue, zip and 7z files; anything else is left alone. A .cue moves with its track files. Keep the pattern as * to sort every game.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Pal.Silver,
                    )
                }
                if (action == RuleAction.EXTRACT) {
                    Text(
                        "Each archive goes into its own folder (game.7z -> game/). Archives whose folder already exists are skipped, unless you pick Overwrite below.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Pal.Silver,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Delete archive after extraction", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        Switch(checked = deleteAfterExtract, onCheckedChange = { deleteAfterExtract = it })
                    }
                    if (extractNotLocal) {
                        Text(
                            "Extract rules work on phone storage only: set both folders to Local.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Pal.Coral,
                        )
                    }
                }
                if (action.needsDestination) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ruleStorageChoices().forEach { st ->
                        FilterChip(
                            selected = dstType == st,
                            onClick = {
                                dstType = st
                                if (st == StorageType.NAS_WEBDAV && !dstPath.startsWith("/")) dstPath = "/"
                                if (st == StorageType.REMOTE) dstPath = remoteRulePath(dstPath)
                            },
                            label = { Text(st.label) },
                        )
                    }
                }
                OutlinedTextField(
                    value = dstPath,
                    onValueChange = { dstPath = it },
                    label = { Text("Destination folder path") },
                    singleLine = true,
                    trailingIcon = {
                        TextButton(onClick = { picking = RuleFolderField.DESTINATION }) { Text("Browse") }
                    },
                    modifier = Modifier.stickField().fillMaxWidth(),
                )
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (action == RuleAction.EXTRACT) {
                        AssistChip(
                            onClick = {
                                dstType = srcType
                                dstPath = srcPath
                            },
                            label = { Text("Same folder") },
                        )
                    }
                    if (oppositePaneLocation != null) {
                        AssistChip(
                            onClick = {
                                dstType = oppositePaneLocation.first
                                dstPath = oppositePaneLocation.second
                            },
                            label = { Text("Other Pane: ${FilePaths.name(oppositePaneLocation.second)}") },
                        )
                    }
                    if (dstType == StorageType.LOCAL) drives.forEach { v ->
                        AssistChip(onClick = { dstPath = v.path }, label = { Text(v.label) })
                    }
                    bookmarks.filter { it.storage == dstType }.take(8).forEach { bm ->
                        AssistChip(
                            onClick = { dstPath = bm.path },
                            label = { Text(bm.label) },
                        )
                    }
                }
                }

                // --- Trigger, Conflict & Priority
                Text("When to run", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TriggerMode.entries.filterNot { action.isSync && it == TriggerMode.INSTANT }.forEach { t ->
                        FilterChip(selected = trigger == t, onClick = { trigger = t }, label = { Text(t.label) })
                    }
                }
                if (trigger == TriggerMode.SCHEDULED) {
                    val key = SortRuleEntity.folderKeyOf(srcType, srcPath)
                    val folder = folderConfigs.firstOrNull { it.folderKey == key }?.let { RuleSchedule.parse(it.schedule) }
                    SchedulePicker(
                        schedule, "Default",
                        folder?.let { "${it.label(is24Hour())}, set for this folder" } ?: "${appWideScheduleLabel()}, the app-wide interval in Settings",
                    ) { schedule = it }
                }

                if (action == RuleAction.EXTRACT) {
                    Text("If already extracted", style = MaterialTheme.typography.labelMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = conflict != ConflictPolicy.OVERWRITE,
                            onClick = { conflict = ConflictPolicy.SKIP },
                            label = { Text("Skip") },
                        )
                        FilterChip(
                            selected = conflict == ConflictPolicy.OVERWRITE,
                            onClick = { conflict = ConflictPolicy.OVERWRITE },
                            label = { Text("Overwrite") },
                        )
                    }
                } else if (action != RuleAction.DELETE && !action.isSync) {
                    Text("If file already exists", style = MaterialTheme.typography.labelMedium)
                    if (action == RuleAction.COPY && conflict == ConflictPolicy.RENAME) Text("Rename keeps a new copy after each change. Choose Skip to keep only the first copy.", color = Pal.Gold)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ConflictPolicy.entries.forEach { cp ->
                            FilterChip(selected = conflict == cp, onClick = { conflict = cp }, label = { Text(cp.label) })
                        }
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = priorityText,
                        onValueChange = { priorityText = it.filter { ch -> ch.isDigit() } },
                        label = { Text("Priority (low = first)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.stickField().weight(1f),
                    )
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("Enabled", style = MaterialTheme.typography.labelSmall)
                        Switch(checked = enabled, onCheckedChange = { enabled = it })
                    }
                }
                Spacer(Modifier.height(2.dp))
            }
        },
        confirmButton = {
            TextButton(
                enabled = canSave,
                onClick = {
                    val keepDest = action.needsDestination
                    val saved = initial.copy(
                        name = name.trim(),
                        priority = priorityText.toIntOrNull() ?: initial.priority,
                        enabled = enabled,
                        sourceType = srcType.name,
                        sourcePath = SortRuleEntity.normalizeKeyPath(srcType, srcPath),
                        sourceLabel = FilePaths.name(srcPath).ifBlank { "/" },
                        includeSubfolders = includeSubfolders,
                        matchMode = matchMode.name,
                        matchPattern = matchPattern.trim(),
                        minSizeBytes = minSize,
                        maxSizeBytes = maxSize,
                        olderThanHours = olderThanHours,
                        action = action.name,
                        deleteAfterExtract = action == RuleAction.EXTRACT && deleteAfterExtract,
                        destType = if (keepDest) dstType.name else srcType.name,
                        destPath = if (keepDest) SortRuleEntity.normalizeKeyPath(dstType, dstPath) else "",
                        destLabel = if (keepDest) FilePaths.name(dstPath).ifBlank { "/" } else "",
                        conflictPolicy = if (action.isSync) ConflictPolicy.SKIP.name else conflict.name,
                        schedule = if (trigger == TriggerMode.SCHEDULED) schedule else "",
                        triggerMode = if (action.isSync && trigger == TriggerMode.INSTANT) TriggerMode.SCHEDULED.name else trigger.name,
                        updatedAt = System.currentTimeMillis(),
                    )
                    onSave(saved)
                },
            ) {
                Text("Save Rule")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
    picking?.let { field ->
        val source = field == RuleFolderField.SOURCE
        RuleFolderPicker(
            field = field,
            type = if (source) srcType else dstType,
            path = if (source) srcPath else dstPath,
            bookmarks = bookmarks,
            localOnly = action == RuleAction.EXTRACT,
            onDismiss = { picking = null },
        ) { folder ->
            if (source) {
                srcType = folder.type
                srcPath = folder.path
            } else {
                dstType = folder.type
                dstPath = folder.path
            }
            picking = null
        }
    }
}

private val PHRASE_EXAMPLES = listOf(
    "Delete all files but leave folders and subfolders",
    "Move pdfs older than 30 days to Documents",
    "Extract zips and delete the archive",
    "Delete files matching regex ^IMG_\\d+\\.jpg$",
    "Move videos bigger than 500 MB to Movies",
)

private val REGEX_EXAMPLES = listOf(
    "Camera photos" to "^(IMG|PXL|DSC)_.*\\.(jpe?g|heic)$",
    "Screenshots" to "^Screenshot",
    "Dated names" to "\\d{4}-\\d{2}-\\d{2}",
    "Copies (1)" to "\\(\\d+\\)\\.[^.]+$",
    "Not a pdf" to "^(?!.*\\.pdf$)",
)

/** Storage choices for rules; Connections only appears once at least one is saved. */
private fun ruleStorageChoices(): List<StorageType> = buildList {
    add(StorageType.LOCAL)
    add(StorageType.NAS_WEBDAV)
    if (App.connections.connections.value.isNotEmpty()) add(StorageType.REMOTE)
    add(StorageType.SAF)
}

/** Keeps a path that already points into a saved connection; otherwise starts at the first connection. */
private fun remoteRulePath(current: String): String {
    val ids = App.connections.connections.value.map { it.id }
    val (id, _) = com.shigarui.sorted.storage.RemotePaths.split(current)
    return if (id in ids) current else ids.firstOrNull()?.let { "/$it" } ?: "/"
}
