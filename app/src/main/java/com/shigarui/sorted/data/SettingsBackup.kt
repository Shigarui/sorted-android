package com.shigarui.sorted.data

import com.shigarui.sorted.rules.RuleSchedule
import com.shigarui.sorted.storage.RemoteConnection
import com.shigarui.sorted.storage.RemoteProtocol
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** A backup file that can't be read (wrong file, damaged, or made by a newer Sorted). The message is shown to the user. */
class BackupException(message: String) : Exception(message)

/** One tracked app in App Updates. */
data class WatchEntry(
    val id: String,
    val channel: String = "Stable",
    val filter: String? = null,
    val invert: Boolean = false,
    val pin: String? = null,
    val skip: String? = null,
    val minAgeDays: Int = 0,
    val importPkg: String? = null,
    val archived: Boolean = false,
)

/** Everything a settings backup holds. NAS and connection passwords, keys and tokens are never part of it. */
data class BackupData(
    val appVersion: String,
    val createdAt: Long,
    val prefs: Map<String, Any>,
    val theme: Map<String, Long>,
    val rules: List<SortRuleEntity>,
    val folderConfigs: List<FolderSortConfigEntity>,
    val bookmarks: List<BookmarkEntity>,
    val connections: List<RemoteConnection>,
    val watches: List<WatchEntry> = emptyList(),
    /** Rules left out when reading a file: a match mode this version no longer has, or no id. */
    val skippedRules: Int = 0,
)

/**
 * The settings backup file (one JSON document) and the names of the date-stamped copies the scheduled backup writes.
 * Pure JVM code apart from org.json, so it is unit-tested.
 */
object SettingsBackup {
    const val APP = "Sorted"
    const val FORMAT = 1
    private const val MAX_STRING = 4096

    enum class Kind { BOOL, INT, STRING }

    /**
     * The only preferences that travel. A list of what is allowed (not of what is blocked) so a secret added to
     * [com.shigarui.sorted.Prefs] later can't leak into a backup by accident. Left out on purpose: passwords, tokens,
     * ADB keys, RetroAchievements key, and everything tied to this device (picked SAF folders, pane paths, run history).
     */
    val PREF_KEYS: Map<String, Kind> = mapOf(
        "nas_lan_url" to Kind.STRING, "nas_remote_url" to Kind.STRING, "nas_user" to Kind.STRING,
        "keep_nas_alive_bg" to Kind.BOOL,
        "show_hidden" to Kind.BOOL, "sort_mode" to Kind.INT, "folders_first" to Kind.BOOL,
        "start_folder_0" to Kind.STRING, "start_folder_1" to Kind.STRING, "folder_sorts" to Kind.STRING,
        "stacked_dual_compact" to Kind.BOOL,
        "schedule_enabled" to Kind.BOOL, "schedule_minutes" to Kind.INT, "schedule_wifi_only" to Kind.BOOL,
        "instant_watch_enabled" to Kind.BOOL,
        "saf_sync_enabled" to Kind.BOOL, "auto_sync_rules_md" to Kind.BOOL,
        "gdrive_sync_enabled" to Kind.BOOL, "gdrive_folder_id" to Kind.STRING,
        "dropbox_sync_enabled" to Kind.BOOL, "dropbox_remote_path" to Kind.STRING,
        "onedrive_sync_enabled" to Kind.BOOL, "onedrive_remote_path" to Kind.STRING,
        "nas_sync_enabled" to Kind.BOOL, "nas_sync_path" to Kind.STRING,
        "custom_webdav_sync_enabled" to Kind.BOOL, "custom_webdav_url" to Kind.STRING,
        "custom_webdav_user" to Kind.STRING, "custom_webdav_path" to Kind.STRING,
        "frosted" to Kind.BOOL,
        "adb_auto_reconnect" to Kind.BOOL, "adb_turn_off_after_start" to Kind.BOOL,
        "game_regions" to Kind.STRING, "retroarch_dir" to Kind.STRING, "ra_user" to Kind.STRING,
        "use_trash" to Kind.BOOL, "use_drive_trash" to Kind.BOOL,
        // Backup timing travels; the backup folder and the on/off switch don't (the folder needs a grant on each device).
        "backup_interval_days" to Kind.INT, "backup_keep" to Kind.INT,
    )

    /** Returns [value] as the type [key] stores, clamped to its range, or null if the key isn't allowed or the value is the wrong type. */
    fun cleanPref(key: String, value: Any?): Any? {
        val kind = PREF_KEYS[key] ?: return null
        return when (kind) {
            Kind.BOOL -> value as? Boolean
            Kind.INT -> (value as? Number)?.toLong()?.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong())?.toInt()?.let {
                when (key) {
                    "schedule_minutes" -> it.coerceIn(15, 1440)
                    "sort_mode" -> it.coerceIn(0, 4)
                    "backup_interval_days" -> it.coerceIn(1, 90)
                    "backup_keep" -> it.coerceIn(0, 365)
                    else -> it
                }
            }
            Kind.STRING -> (value as? String)?.takeIf { it.length <= MAX_STRING }
        }
    }

    // ------------------------------------------------------------------ writing

    fun render(d: BackupData): String {
        val root = JSONObject()
            .put("app", APP)
            .put("format", FORMAT)
            .put("appVersion", d.appVersion)
            .put("createdAt", d.createdAt)
            .put("note", "Sorted settings backup. Contains no passwords, keys or tokens: re-enter those after importing.")
        root.put("prefs", JSONObject().also { o -> d.prefs.forEach { (k, v) -> if (cleanPref(k, v) != null) o.put(k, v) } })
        root.put("theme", JSONObject().also { o -> d.theme.forEach { (k, v) -> o.put(k, v) } })
        root.put("rules", JSONArray().also { a -> d.rules.forEach { a.put(ruleJson(it)) } })
        root.put("folderConfigs", JSONArray().also { a -> d.folderConfigs.forEach { a.put(configJson(it)) } })
        root.put("bookmarks", JSONArray().also { a -> d.bookmarks.forEach { a.put(bookmarkJson(it)) } })
        root.put("connections", JSONArray().also { a -> d.connections.forEach { a.put(connectionJson(it)) } })
        if (d.watches.isNotEmpty()) root.put("watches", JSONArray().also { a -> d.watches.forEach { a.put(watchJson(it)) } })
        return root.toString(2)
    }

    private fun ruleJson(r: SortRuleEntity) = JSONObject()
        .put("id", r.id).put("name", r.name).put("priority", r.priority).put("enabled", r.enabled)
        .put("sourceType", r.sourceType).put("sourcePath", r.sourcePath).put("sourceLabel", r.sourceLabel)
        .put("includeSubfolders", r.includeSubfolders)
        .put("matchMode", r.backupMatchMode()).put("matchPattern", r.matchPattern)
        .put("minSizeBytes", r.minSizeBytes).put("maxSizeBytes", r.maxSizeBytes)
        .put("action", r.action)
        .put("destType", r.destType).put("destPath", r.destPath).put("destLabel", r.destLabel)
        .put("conflictPolicy", r.conflictPolicy).put("triggerMode", r.triggerMode)
        .put("createdAt", r.createdAt).put("updatedAt", r.updatedAt)
        .put("lastRunAt", r.lastRunAt).put("totalMoved", r.totalMoved)
        .put("olderThanHours", r.olderThanHours).put("deleteAfterExtract", r.deleteAfterExtract)
        .put("schedule", r.schedule)

    private fun configJson(c: FolderSortConfigEntity) = JSONObject()
        .put("folderKey", c.folderKey).put("folderType", c.folderType).put("folderPath", c.folderPath)
        .put("folderLabel", c.folderLabel).put("autoSortEnabled", c.autoSortEnabled)
        .put("watchInstant", c.watchInstant).put("updatedAt", c.updatedAt).put("schedule", c.schedule)

    private fun bookmarkJson(b: BookmarkEntity) = JSONObject()
        .put("id", b.id).put("label", b.label).put("storageType", b.storageType).put("path", b.path)
        .put("iconName", b.iconName).put("orderIndex", b.orderIndex)

    /** Public fields only; [RemoteConnection] holds no secrets. */
    private fun connectionJson(c: RemoteConnection) = JSONObject()
        .put("id", c.id).put("name", c.name).put("protocol", c.protocol.name).put("host", c.host)
        .put("port", c.port).put("username", c.username).put("rootPath", c.rootPath)
        .put("passive", c.passive).put("allowSelfSigned", c.allowSelfSigned).put("hostKey", c.hostKeyFingerprint)

    private fun watchJson(w: WatchEntry) = JSONObject()
        .put("id", w.id).put("channel", w.channel)
        .apply {
            w.filter?.let { put("filter", it) }
            if (w.invert) put("invert", true)
            w.pin?.let { put("pin", it) }
            w.skip?.let { put("skip", it) }
            if (w.minAgeDays > 0) put("minAgeDays", w.minAgeDays)
            w.importPkg?.let { put("importPkg", it) }
            if (w.archived) put("archived", true)
        }

    // ------------------------------------------------------------------ reading

    /** Reads a backup file. Throws [BackupException] with a plain-words reason if it isn't a usable Sorted backup. */
    fun parse(text: String): BackupData {
        val root = try {
            JSONObject(text)
        } catch (e: Exception) {
            throw BackupException("This isn't a Sorted settings backup (the file isn't valid JSON).")
        }
        if (root.optString("app") != APP) throw BackupException("This isn't a Sorted settings backup.")
        val format = root.optInt("format", 0)
        if (format < 1) throw BackupException("This backup file is damaged (no format number).")
        if (format > FORMAT) throw BackupException("This backup was made by a newer version of Sorted. Update Sorted, then import it again.")

        val prefs = linkedMapOf<String, Any>()
        root.optJSONObject("prefs")?.let { o ->
            for (k in o.keys()) cleanPref(k, o.opt(k))?.let { prefs[k] = it }
        }
        val theme = linkedMapOf<String, Long>()
        root.optJSONObject("theme")?.let { o ->
            for (k in o.keys()) (o.opt(k) as? Number)?.let { theme[k] = it.toLong() and 0xFFFFFFFFL }
        }
        var skipped = 0
        val rules = objects(root.optJSONArray("rules")).mapNotNull { o ->
            val r = ruleFrom(o)
            if (r == null) skipped++
            r
        }
        val configs = objects(root.optJSONArray("folderConfigs")).mapNotNull { configFrom(it) }
        val bookmarks = objects(root.optJSONArray("bookmarks")).mapNotNull { bookmarkFrom(it) }
        val connections = objects(root.optJSONArray("connections")).mapNotNull { connectionFrom(it) }
        val watches = objects(root.optJSONArray("watches")).mapNotNull { watchFrom(it) }
        return BackupData(
            appVersion = root.optString("appVersion"),
            createdAt = root.optLong("createdAt", 0L),
            prefs = prefs, theme = theme, rules = rules, folderConfigs = configs,
            bookmarks = bookmarks, connections = connections, watches = watches, skippedRules = skipped,
        )
    }

    private fun objects(a: JSONArray?): List<JSONObject> =
        if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it) }

    private fun ruleFrom(o: JSONObject): SortRuleEntity? {
        val id = o.optString("id").takeIf { it.isNotBlank() } ?: return null
        val action = RuleAction.parse(o.optString("action"))
        val mode = MatchMode.fromBackup(o.optString("matchMode", MatchMode.EXTENSIONS.name), action) ?: return null
        return SortRuleEntity(
            id = id,
            name = o.optString("name", "Rule"),
            priority = o.optInt("priority", 100),
            enabled = o.optBoolean("enabled", true),
            sourceType = StorageType.parse(o.optString("sourceType")).name,
            sourcePath = o.optString("sourcePath"),
            sourceLabel = o.optString("sourceLabel"),
            includeSubfolders = o.optBoolean("includeSubfolders", false),
            matchMode = mode.name,
            matchPattern = o.optString("matchPattern"),
            minSizeBytes = o.optLong("minSizeBytes", 0L),
            maxSizeBytes = o.optLong("maxSizeBytes", 0L),
            action = action.name,
            destType = StorageType.parse(o.optString("destType")).name,
            destPath = o.optString("destPath"),
            destLabel = o.optString("destLabel"),
            conflictPolicy = ConflictPolicy.parse(o.optString("conflictPolicy")).name,
            triggerMode = TriggerMode.parse(o.optString("triggerMode")).name,
            createdAt = o.optLong("createdAt", System.currentTimeMillis()),
            updatedAt = o.optLong("updatedAt", System.currentTimeMillis()),
            lastRunAt = o.optLong("lastRunAt", 0L),
            totalMoved = o.optInt("totalMoved", 0),
            olderThanHours = o.optInt("olderThanHours", 0),
            deleteAfterExtract = o.optBoolean("deleteAfterExtract", false),
            schedule = RuleSchedule.clean(o.optString("schedule")),
        )
    }

    private fun configFrom(o: JSONObject): FolderSortConfigEntity? {
        val key = o.optString("folderKey").takeIf { it.isNotBlank() } ?: return null
        return FolderSortConfigEntity(
            folderKey = key,
            folderType = StorageType.parse(o.optString("folderType")).name,
            folderPath = o.optString("folderPath"),
            folderLabel = o.optString("folderLabel"),
            autoSortEnabled = o.optBoolean("autoSortEnabled", true),
            watchInstant = o.optBoolean("watchInstant", true),
            updatedAt = o.optLong("updatedAt", System.currentTimeMillis()),
            schedule = RuleSchedule.clean(o.optString("schedule")),
        )
    }

    private fun bookmarkFrom(o: JSONObject): BookmarkEntity? {
        val id = o.optString("id").takeIf { it.isNotBlank() } ?: return null
        val path = o.optString("path").takeIf { it.isNotBlank() } ?: return null
        return BookmarkEntity(
            id = id,
            label = o.optString("label", path),
            storageType = StorageType.parse(o.optString("storageType")).name,
            path = path,
            iconName = o.optString("iconName", "folder"),
            orderIndex = o.optInt("orderIndex", 0),
        )
    }

    private fun connectionFrom(o: JSONObject): RemoteConnection? {
        val id = o.optString("id").takeIf { it.isNotBlank() } ?: return null
        val protocol = RemoteProtocol.parse(o.optString("protocol"))
        return RemoteConnection(
            id = id,
            name = o.optString("name", id),
            protocol = protocol,
            host = o.optString("host"),
            port = o.optInt("port", protocol.defaultPort),
            username = o.optString("username"),
            rootPath = o.optString("rootPath", "/"),
            passive = o.optBoolean("passive", true),
            allowSelfSigned = o.optBoolean("allowSelfSigned", false),
            hostKeyFingerprint = o.optString("hostKey"),
        )
    }

    private fun watchFrom(o: JSONObject): WatchEntry? {
        val id = o.optString("id").takeIf { it.isNotBlank() } ?: return null
        return WatchEntry(
            id = id,
            channel = o.optString("channel", "Stable"),
            filter = o.optString("filter").takeIf { it.isNotBlank() },
            invert = o.optBoolean("invert", false),
            pin = o.optString("pin").takeIf { it.isNotBlank() },
            skip = o.optString("skip").takeIf { it.isNotBlank() },
            minAgeDays = o.optInt("minAgeDays", 0).coerceIn(0, 365),
            importPkg = o.optString("importPkg").takeIf { it.isNotBlank() },
            archived = o.optBoolean("archived", false),
        )
    }

    // ------------------------------------------------------------------ date-stamped file names

    private val STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.US)
    private val NAME = Regex("""^sorted-backup-(\d{8}-\d{6})(?: \(\d+\))?(\.json)+$""")

    /** `sorted-backup-20261214-093015.json` for [ms] in [zone] (local time). */
    fun backupFileName(ms: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        "sorted-backup-" + STAMP.format(Instant.ofEpochMilli(ms).atZone(zone)) + ".json"

    fun manualFileName(ms: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        "sorted-settings-" + STAMP.format(Instant.ofEpochMilli(ms).atZone(zone)) + ".json"

    fun isBackupName(name: String): Boolean = NAME.matches(name)

    /**
     * Which of [names] to delete so only the newest [keep] automatic backups stay. Only names the scheduled backup
     * wrote are ever considered; anything else in the folder is left alone. [keep] of 0 (or less) keeps everything.
     */
    fun namesToDelete(names: List<String>, keep: Int): List<String> {
        if (keep <= 0) return emptyList()
        return names.mapNotNull { n -> NAME.matchEntire(n)?.let { it.groupValues[1] to n } }
            .sortedByDescending { it.first }
            .drop(keep)
            .map { it.second }
    }
}
