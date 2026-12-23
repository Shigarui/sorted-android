package com.shigarui.sorted

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Plain settings in SharedPreferences; NAS credentials are encrypted with an
 * AES-256-GCM key that never leaves the Android Keystore.
 */
class Prefs(ctx: Context) {
    companion object {
        const val UNDO_HOLD_DAYS = 7L
    }

    private val sp = ctx.applicationContext.getSharedPreferences("sorted", Context.MODE_PRIVATE)

    // --- NAS (WebDAV: LAN + Tailscale auto-selection)
    var nasLanUrl: String
        get() = sp.getString("nas_lan_url", "")!!
        set(v) = sp.edit().putString("nas_lan_url", v.trim().trimEnd('/')).apply()

    var nasRemoteUrl: String
        get() = sp.getString("nas_remote_url", "")!!
        set(v) = sp.edit().putString("nas_remote_url", v.trim().trimEnd('/')).apply()

    var nasUser: String
        get() = sp.getString("nas_user", "")!!
        set(v) = sp.edit().putString("nas_user", v.trim()).apply()

    var nasPassword: String
        get() = Secure.decrypt(sp.getString("nas_pass", "") ?: "")
        set(v) = sp.edit().putString("nas_pass", Secure.encrypt(v)).apply()

    val nasConfigured: Boolean
        get() = (nasLanUrl.isNotEmpty() || nasRemoteUrl.isNotEmpty()) && nasUser.isNotEmpty()

    var keepNasAliveInBackground: Boolean
        get() = sp.getBoolean("keep_nas_alive_bg", false)
        set(v) = sp.edit().putBoolean("keep_nas_alive_bg", v).apply()

    // --- Browser preferences
    /** The first-run setup wizard was finished or skipped. */
    var setupDone: Boolean
        get() = sp.getBoolean("setup_done", false)
        set(v) = sp.edit().putBoolean("setup_done", v).apply()

    // --- Handheld controls
    /** Controller button hints in Files: "auto" (after controller input), "always" or "off". */
    var controllerHints: String
        get() = sp.getString("controller_hints", "auto") ?: "auto"
        set(v) = sp.edit().putString("controller_hints", v).apply()

    /** Swap A/B (for pads whose printed letters are the other way round). */
    var swapAB: Boolean
        get() = sp.getBoolean("swap_ab", false)
        set(v) = sp.edit().putBoolean("swap_ab", v).apply()

    var swapXY: Boolean
        get() = sp.getBoolean("swap_xy", false)
        set(v) = sp.edit().putBoolean("swap_xy", v).apply()

    var showHidden: Boolean
        get() = sp.getBoolean("show_hidden", false)
        set(v) = sp.edit().putBoolean("show_hidden", v).apply()

    var sortMode: Int
        get() = sp.getInt("sort_mode", 0) // 0=Name A-Z, 1=Name Z-A, 2=Newest, 3=Largest, 4=Type
        set(v) = sp.edit().putInt("sort_mode", v).apply()

    var foldersFirst: Boolean
        get() = sp.getBoolean("folders_first", true)
        set(v) = sp.edit().putBoolean("folders_first", v).apply()

    var leftPanePath: String
        get() = sp.getString("left_pane_path", "")!!
        set(v) = sp.edit().putString("left_pane_path", v).apply()

    var rightPanePath: String
        get() = sp.getString("right_pane_path", "")!!
        set(v) = sp.edit().putString("right_pane_path", v).apply()

    /** Where pane [paneId] (0 = left/top, 1 = right/bottom) opens on a fresh start; null = where you left off. */
    fun startFolder(paneId: Int): Pair<com.shigarui.sorted.data.StorageType, String>? =
        com.shigarui.sorted.storage.StartFolders.parse(sp.getString("start_folder_$paneId", "") ?: "")

    fun setStartFolder(paneId: Int, type: com.shigarui.sorted.data.StorageType?, path: String = "") =
        sp.edit().putString(
            "start_folder_$paneId",
            if (type == null) "" else com.shigarui.sorted.storage.StartFolders.format(type, path),
        ).apply()

    /** Folders with their own sort order (folder key -> [com.shigarui.sorted.storage.BrowserSort] index). */
    val folderSorts: Map<String, Int>
        get() = com.shigarui.sorted.storage.FolderSorts.parse(sp.getString("folder_sorts", "") ?: "")

    fun folderSort(folderKey: String): Int? = folderSorts[folderKey]

    fun setFolderSort(folderKey: String, sortIndex: Int?) {
        val next = com.shigarui.sorted.storage.FolderSorts.with(folderSorts, folderKey, sortIndex)
        sp.edit().putString("folder_sorts", com.shigarui.sorted.storage.FolderSorts.format(next)).apply()
    }

    fun clearFolderSorts() = sp.edit().remove("folder_sorts").apply()

    var stackedDualPaneOnCompact: Boolean
        get() = sp.getBoolean("stacked_dual_compact", false)
        set(v) = sp.edit().putBoolean("stacked_dual_compact", v).apply()

    // --- Auto-sort schedule & watchers
    var scheduleEnabled: Boolean
        get() = sp.getBoolean("schedule_enabled", true)
        set(v) = sp.edit().putBoolean("schedule_enabled", v).apply()

    var scheduleMinutes: Int
        get() = sp.getInt("schedule_minutes", 60)
        set(v) = sp.edit().putInt("schedule_minutes", v.coerceIn(15, 1440)).apply()

    var scheduleWifiOnly: Boolean
        get() = sp.getBoolean("schedule_wifi_only", false)
        set(v) = sp.edit().putBoolean("schedule_wifi_only", v).apply()

    var instantWatchEnabled: Boolean
        get() = sp.getBoolean("instant_watch_enabled", true)
        set(v) = sp.edit().putBoolean("instant_watch_enabled", v).apply()

    var lastRuleRunMs: Long
        get() = sp.getLong("last_rule_run_ms", 0L)
        set(v) = sp.edit().putLong("last_rule_run_ms", v).apply()

    var lastRuleRunSummary: String
        get() = sp.getString("last_rule_run_summary", "Not run yet")!!
        set(v) = sp.edit().putString("last_rule_run_summary", v).apply()

    // --- Rules Markdown Sync (SAF + Cloud Providers: Google Drive, Dropbox, OneDrive, NAS/Custom WebDAV)
    var syncTreeUri: String
        get() = sp.getString("sync_tree_uri", "")!!
        set(v) = sp.edit().putString("sync_tree_uri", v).apply()

    var syncTreeLabel: String
        get() = sp.getString("sync_tree_label", "")!!
        set(v) = sp.edit().putString("sync_tree_label", v).apply()

    var safSyncEnabled: Boolean
        get() = sp.getBoolean("saf_sync_enabled", true)
        set(v) = sp.edit().putBoolean("saf_sync_enabled", v).apply()

    // Google Drive REST API v3
    var gdriveSyncEnabled: Boolean
        get() = sp.getBoolean("gdrive_sync_enabled", false)
        set(v) = sp.edit().putBoolean("gdrive_sync_enabled", v).apply()

    var gdriveAccessToken: String
        get() = Secure.decrypt(sp.getString("gdrive_token", "") ?: "")
        set(v) = sp.edit().putString("gdrive_token", Secure.encrypt(v.trim())).apply()

    var gdriveFolderId: String
        get() = sp.getString("gdrive_folder_id", "")!!
        set(v) = sp.edit().putString("gdrive_folder_id", v.trim()).apply()

    // Dropbox API v2
    var dropboxSyncEnabled: Boolean
        get() = sp.getBoolean("dropbox_sync_enabled", false)
        set(v) = sp.edit().putBoolean("dropbox_sync_enabled", v).apply()

    var dropboxAccessToken: String
        get() = Secure.decrypt(sp.getString("dropbox_token", "") ?: "")
        set(v) = sp.edit().putString("dropbox_token", Secure.encrypt(v.trim())).apply()

    var dropboxRemotePath: String
        get() = sp.getString("dropbox_remote_path", "/Sorted/sorted-rules.md")!!
        set(v) = sp.edit().putString("dropbox_remote_path", v.trim()).apply()

    // OneDrive (Microsoft Graph API)
    var onedriveSyncEnabled: Boolean
        get() = sp.getBoolean("onedrive_sync_enabled", false)
        set(v) = sp.edit().putBoolean("onedrive_sync_enabled", v).apply()

    var onedriveAccessToken: String
        get() = Secure.decrypt(sp.getString("onedrive_token", "") ?: "")
        set(v) = sp.edit().putString("onedrive_token", Secure.encrypt(v.trim())).apply()

    var onedriveRemotePath: String
        get() = sp.getString("onedrive_remote_path", "/Sorted/sorted-rules.md")!!
        set(v) = sp.edit().putString("onedrive_remote_path", v.trim()).apply()

    // NAS WebDAV Rules Sync (reuses existing NAS connection)
    var nasSyncEnabled: Boolean
        get() = sp.getBoolean("nas_sync_enabled", false)
        set(v) = sp.edit().putBoolean("nas_sync_enabled", v).apply()

    var nasSyncPath: String
        get() = sp.getString("nas_sync_path", "/Sorted/sorted-rules.md")!!
        set(v) = sp.edit().putString("nas_sync_path", v.trim()).apply()

    // Custom WebDAV (Nextcloud, ownCloud, Koofr, pCloud, etc.)
    var customWebDavSyncEnabled: Boolean
        get() = sp.getBoolean("custom_webdav_sync_enabled", false)
        set(v) = sp.edit().putBoolean("custom_webdav_sync_enabled", v).apply()

    var customWebDavUrl: String
        get() = sp.getString("custom_webdav_url", "")!!
        set(v) = sp.edit().putString("custom_webdav_url", v.trim().trimEnd('/')).apply()

    var customWebDavUser: String
        get() = sp.getString("custom_webdav_user", "")!!
        set(v) = sp.edit().putString("custom_webdav_user", v.trim()).apply()

    var customWebDavPassword: String
        get() = Secure.decrypt(sp.getString("custom_webdav_pass", "") ?: "")
        set(v) = sp.edit().putString("custom_webdav_pass", Secure.encrypt(v)).apply()

    var customWebDavPath: String
        get() = sp.getString("custom_webdav_path", "/Sorted/sorted-rules.md")!!
        set(v) = sp.edit().putString("custom_webdav_path", v.trim()).apply()

    var autoSyncRulesMd: Boolean
        get() = sp.getBoolean("auto_sync_rules_md", true)
        set(v) = sp.edit().putBoolean("auto_sync_rules_md", v).apply()

    var lastSyncSummary: String
        get() = sp.getString("last_sync_summary", "Not synced yet")!!
        set(v) = sp.edit().putString("last_sync_summary", v).apply()

    // --- UI
    var frosted: Boolean
        get() = sp.getBoolean("frosted", true)
        set(v) = sp.edit().putBoolean("frosted", v).apply()

    /** Game Tools as a plain list instead of cards. */
    var gameToolsList: Boolean
        get() = sp.getBoolean("game_tools_list", false)
        set(v) = sp.edit().putBoolean("game_tools_list", v).apply()

    // --- Extra connections (SFTP / FTP / FTPS / WebDAV). JSON list; secrets inside are already Keystore-encrypted.
    var remoteConnectionsJson: String
        get() = sp.getString("remote_connections", "")!!
        set(v) = sp.edit().putString("remote_connections", v).apply()

    // --- Built-in Wireless ADB daemon (self-contained UID 2000 access without Shizuku)
    var adbPaired: Boolean
        get() = sp.getBoolean("adb_paired", false)
        set(v) = sp.edit().putBoolean("adb_paired", v).apply()

    var adbAutoReconnect: Boolean
        get() = sp.getBoolean("adb_auto_reconnect", true)
        set(v) = sp.edit().putBoolean("adb_auto_reconnect", v).apply()

    var adbTurnOffAfterStart: Boolean
        get() = sp.getBoolean("adb_turn_off_after_start", false)
        set(v) = sp.edit().putBoolean("adb_turn_off_after_start", v).apply()

    var adbPrivateKeyB64: String
        get() = Secure.decrypt(sp.getString("adb_priv_key", "") ?: "")
        set(v) = sp.edit().putString("adb_priv_key", Secure.encrypt(v)).apply()

    var adbCertB64: String
        get() = sp.getString("adb_cert", "")!!
        set(v) = sp.edit().putString("adb_cert", v).apply()

    var localShellPort: Int
        get() = sp.getInt("local_shell_port", 0)
        set(v) = sp.edit().putInt("local_shell_port", v).apply()

    var localShellToken: String
        get() = Secure.decrypt(sp.getString("local_shell_token", "") ?: "")
        set(v) = sp.edit().putString("local_shell_token", Secure.encrypt(v)).apply()

    // --- Per-folder persisted SAF overrides for /Android/data/<pkg> and /Android/obb/<pkg>
    var safAndroidGrantsJson: String
        get() = sp.getString("saf_android_grants", "")!!
        set(v) = sp.edit().putString("saf_android_grants", v).apply()

    fun clearBuiltInAdbPairing() {
        sp.edit()
            .remove("adb_paired")
            .remove("adb_priv_key")
            .remove("adb_cert")
            .remove("local_shell_port")
            .remove("local_shell_token")
            .apply()
    }

    // --- Search
    /** Last 10 searches, newest first (one per line). */
    val recentSearches: List<String>
        get() = (sp.getString("recent_searches", "") ?: "").split('\n').filter { it.isNotBlank() }

    fun addRecentSearch(q: String) {
        val t = q.trim().replace('\n', ' ')
        if (t.isEmpty()) return
        val list = (listOf(t) + recentSearches.filter { it != t }).take(10)
        sp.edit().putString("recent_searches", list.joinToString("\n")).apply()
    }

    fun clearRecentSearches() = sp.edit().remove("recent_searches").apply()

    // --- Undo holds: files put back with Undo that rules leave alone for UNDO_HOLD_DAYS
    private var heldRaw: String? = null
    private var held = emptyMap<String, Long>()
    @Synchronized private fun undoHolds(now: Long): Map<String, Long> {
        val raw = sp.getString("undo_holds", "").orEmpty()
        if (raw == heldRaw) return held
        heldRaw = raw
        held = raw.lineSequence().mapNotNull { line ->
            val tab = line.lastIndexOf('\t')
            if (tab <= 0) null else line.substring(0, tab) to (line.substring(tab + 1).toLongOrNull() ?: 0L)
        }.filter { it.second > now }.toMap()
        return held
    }

    @Synchronized
    fun holdFromRules(path: String, now: Long = System.currentTimeMillis()) {
        val map = undoHolds(now).filterValues { it > now } + (path to now + UNDO_HOLD_DAYS * 86_400_000L)
        sp.edit().putString("undo_holds", map.entries.joinToString("\n") { "${it.key}\t${it.value}" }).apply()
    }

    fun isHeldFromRules(path: String, now: Long = System.currentTimeMillis()): Boolean = (undoHolds(now)[path] ?: 0L) > now

    // --- Games
    /** Region order for "one version per game", most wanted first. */
    var gameRegions: String
        get() = sp.getString("game_regions", "USA, World, Europe, Japan") ?: "USA, World, Europe, Japan"
        set(v) = sp.edit().putString("game_regions", v.trim()).apply()

    /** RetroArch's folder (its saves / states are renamed with games). */
    var retroArchDir: String
        get() = sp.getString("retroarch_dir", "/storage/emulated/0/RetroArch") ?: "/storage/emulated/0/RetroArch"
        set(v) = sp.edit().putString("retroarch_dir", v.trim().trimEnd('/')).apply()

    var raUser: String
        get() = sp.getString("ra_user", "") ?: ""
        set(v) = sp.edit().putString("ra_user", v.trim()).apply()

    /** RetroAchievements web API key, Keystore-encrypted like the NAS password. */
    var raKey: String
        get() = Secure.decrypt(sp.getString("ra_key", "") ?: "")
        set(v) = sp.edit().putString("ra_key", if (v.isBlank()) "" else Secure.encrypt(v.trim())).apply()

    /** Optional GitHub key, Keystore-encrypted like the NAS password. Read for every request, so the last one is kept open. */
    var githubKey: String
        get() {
            val stored = sp.getString("github_key", "") ?: ""
            githubOpen?.let { (from, key) -> if (from == stored) return key }
            return Secure.decrypt(stored).also { githubOpen = stored to it }
        }
        set(v) = sp.edit().putString("github_key", Secure.encrypt(v.trim())).apply()
    @Volatile private var githubOpen: Pair<String, String>? = null

    // --- Trash
    /** Deletes on phone storage go to `.SortedTrash` for [TRASH_DAYS] days instead of being permanent. */
    var useTrash: Boolean
        get() = sp.getBoolean("use_trash", true)
        set(v) = sp.edit().putBoolean("use_trash", v).apply()

    /** Deletes on an SD card / USB drive go to a `.SortedTrash` on that drive (it uses space there until it expires). */
    var useDriveTrash: Boolean
        get() = sp.getBoolean("use_drive_trash", true)
        set(v) = sp.edit().putBoolean("use_drive_trash", v).apply()

    // --- Automatic settings backup (a date-stamped file in a folder you pick)
    var backupEnabled: Boolean
        get() = sp.getBoolean("backup_enabled", false)
        set(v) = sp.edit().putBoolean("backup_enabled", v).apply()

    var backupTreeUri: String
        get() = sp.getString("backup_tree_uri", "")!!
        set(v) = sp.edit().putString("backup_tree_uri", v).apply()

    var backupTreeLabel: String
        get() = sp.getString("backup_tree_label", "")!!
        set(v) = sp.edit().putString("backup_tree_label", v).apply()

    /** Days between automatic backups. */
    var backupIntervalDays: Int
        get() = sp.getInt("backup_interval_days", 7)
        set(v) = sp.edit().putInt("backup_interval_days", v.coerceIn(1, 90)).apply()

    /** How many automatic backups to keep (oldest are deleted); 0 = keep all. */
    var backupKeep: Int
        get() = sp.getInt("backup_keep", 10)
        set(v) = sp.edit().putInt("backup_keep", v.coerceIn(0, 365)).apply()

    var lastBackupMs: Long
        get() = sp.getLong("last_backup_ms", 0L)
        set(v) = sp.edit().putLong("last_backup_ms", v).apply()

    var lastBackupSummary: String
        get() = sp.getString("last_backup_summary", "No backup yet")!!
        set(v) = sp.edit().putString("last_backup_summary", v).apply()

    /** Which static headers/footers the user left collapsed (see [com.shigarui.sorted.ui.CollapsedBars]); kept across restarts, not part of backups. */
    fun isBarCollapsed(key: String): Boolean =
        com.shigarui.sorted.ui.CollapsedBars.contains(sp.getString("collapsed_bars", "") ?: "", key)

    fun setBarCollapsed(key: String, collapsed: Boolean) {
        val old = sp.getString("collapsed_bars", "") ?: ""
        val new = com.shigarui.sorted.ui.CollapsedBars.with(old, key, collapsed)
        if (new != old) sp.edit().putString("collapsed_bars", new).apply()
    }

    /** The settings that go into a backup file (see [com.shigarui.sorted.data.SettingsBackup.PREF_KEYS]); never a secret. */
    fun backupPrefs(): Map<String, Any> {
        val all = sp.all
        val out = linkedMapOf<String, Any>()
        for (key in com.shigarui.sorted.data.SettingsBackup.PREF_KEYS.keys) {
            val v = all[key] ?: continue
            com.shigarui.sorted.data.SettingsBackup.cleanPref(key, v)?.let { out[key] = it }
        }
        return out
    }

    /** Writes values from a backup (already checked by `SettingsBackup.parse`); anything not allowed is ignored. */
    fun restorePrefs(values: Map<String, Any>) {
        val e = sp.edit()
        for ((key, raw) in values) {
            when (val v = com.shigarui.sorted.data.SettingsBackup.cleanPref(key, raw)) {
                is Boolean -> e.putBoolean(key, v)
                is Int -> e.putInt(key, v)
                is String -> e.putString(key, v)
            }
        }
        e.apply()
    }

    /** This device's saved logins, hosts, tokens and keys, so [LogScrubber] can hide them in shared logs. Never stored. */
    fun privacyTerms(): List<String> = listOf(
        nasLanUrl, nasRemoteUrl, nasUser, nasPassword,
        gdriveAccessToken, gdriveFolderId, dropboxAccessToken, onedriveAccessToken,
        customWebDavUrl, customWebDavUser, customWebDavPassword,
        raUser, raKey, githubKey, localShellToken, adbPrivateKeyB64,
    ).filter { it.isNotBlank() }

    fun encryptSecret(plain: String): String = Secure.encrypt(plain)
    fun decryptSecret(stored: String): String = Secure.decrypt(stored)

    fun clearNasCredentials() {
        sp.edit().remove("nas_pass").remove("nas_user").apply()
    }

    fun clearCloudToken(key: String) {
        sp.edit().remove(key).apply()
    }

    private object Secure {
        private const val ALIAS = "sorted_secrets"

        private fun key(): SecretKey {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
            val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            gen.init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build()
            )
            return gen.generateKey()
        }

        fun encrypt(plain: String): String {
            if (plain.isEmpty()) return ""
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, key())
            val out = c.iv + c.doFinal(plain.toByteArray(Charsets.UTF_8))
            return Base64.encodeToString(out, Base64.NO_WRAP)
        }

        fun decrypt(stored: String): String {
            if (stored.isEmpty()) return ""
            return try {
                val raw = Base64.decode(stored, Base64.NO_WRAP)
                val c = Cipher.getInstance("AES/GCM/NoPadding")
                c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw, 0, 12))
                String(c.doFinal(raw, 12, raw.size - 12), Charsets.UTF_8)
            } catch (e: Exception) {
                AppLog.e("Prefs", "Couldn't decrypt saved credential", e)
                ""
            }
        }
    }
}
