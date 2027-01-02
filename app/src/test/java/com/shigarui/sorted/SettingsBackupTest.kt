package com.shigarui.sorted

import com.shigarui.sorted.data.BackupData
import com.shigarui.sorted.data.BackupException
import com.shigarui.sorted.data.BookmarkEntity
import com.shigarui.sorted.data.FolderSortConfigEntity
import com.shigarui.sorted.data.RuleAction
import com.shigarui.sorted.data.SettingsBackup
import com.shigarui.sorted.data.SortRuleEntity
import com.shigarui.sorted.data.StorageType
import com.shigarui.sorted.storage.RemoteConnection
import com.shigarui.sorted.storage.RemoteProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.ZoneId

class SettingsBackupTest {

    private val rule = SortRuleEntity(
        id = "r1", name = "PDFs", priority = 20, sourceType = StorageType.LOCAL.name, sourcePath = "/storage/emulated/0/Download",
        matchPattern = "pdf", action = RuleAction.MOVE.name, destPath = "/storage/emulated/0/Documents",
        createdAt = 1L, updatedAt = 2L, lastRunAt = 3L, totalMoved = 4, olderThanHours = 5, deleteAfterExtract = true,
        minSizeBytes = 10, maxSizeBytes = 20, includeSubfolders = true, schedule = "daily 02:00",
    )

    @Test fun syncBackupRoundTripsAndLegacyReadersSkipInsteadOfMoving() {
        for (action in RuleAction.entries.filter { it.isSync }) {
            val sync = rule.copy(action = action.name, triggerMode = "SCHEDULED")
            val json = SettingsBackup.render(sample().copy(rules = listOf(sync)))
            val md = com.shigarui.sorted.data.RulesMarkdownSync.render(listOf(sync), emptyList())
            assertTrue(json.contains("SYNC:EXTENSIONS") && md.contains("SYNC:EXTENSIONS"))
            assertNull(com.shigarui.sorted.data.MatchMode.parseOrNull(sync.backupMatchMode()))
            assertEquals(sync, SettingsBackup.parse(json).rules.single())
            val restored = com.shigarui.sorted.data.RulesMarkdownSync.parse(md).rules.single()
            assertEquals(action, restored.ruleAction)
            assertEquals(sync.matchMode, restored.matchMode)
            assertTrue(SettingsBackup.parse(json.replace(action.name, "UNKNOWN")).rules.isEmpty())
        }
    }

    private fun sample() = BackupData(
        appVersion = "0.9.11", createdAt = 1_700_000_000_000L,
        prefs = mapOf("show_hidden" to true, "schedule_minutes" to 90, "game_regions" to "USA, Europe"),
        theme = mapOf("BG_START" to 0xFF3E1B07L, "NAV_BAR" to 0x40000000L),
        rules = listOf(rule),
        folderConfigs = listOf(FolderSortConfigEntity("LOCAL:/a", "LOCAL", "/a", "a", autoSortEnabled = false, watchInstant = true, updatedAt = 9L, schedule = "every 6h")),
        bookmarks = listOf(BookmarkEntity("b1", "Music", "LOCAL", "/storage/emulated/0/Music", "music", 3)),
        connections = listOf(
            RemoteConnection("nas1", "Home NAS", RemoteProtocol.SFTP, "192.168.1.5", 2222, "me", "/vol", passive = false, hostKeyFingerprint = "SHA256:abc"),
        ),
    )

    @Test
    fun roundTripKeepsEverything() {
        val back = SettingsBackup.parse(SettingsBackup.render(sample()))
        val s = sample()
        assertEquals(s.appVersion, back.appVersion)
        assertEquals(s.createdAt, back.createdAt)
        assertEquals(s.prefs, back.prefs)
        assertEquals(s.theme, back.theme)
        assertEquals(s.rules, back.rules)
        assertEquals(s.folderConfigs, back.folderConfigs)
        assertEquals(s.bookmarks, back.bookmarks)
        assertEquals(s.connections, back.connections)
        assertEquals(0, back.skippedRules)
    }

    @Test
    fun fileNeverHoldsSecrets() {
        val text = SettingsBackup.render(
            sample().copy(
                prefs = mapOf(
                    "show_hidden" to true,
                    "nas_pass" to "hunter2", "gdrive_token" to "tok", "adb_priv_key" to "key", "ra_key" to "k", "github_key" to "ghk",
                    "custom_webdav_pass" to "pw", "local_shell_token" to "t", "remote_connections" to "[{\"pass\":\"x\"}]",
                ),
            ),
        )
        for (secret in listOf("hunter2", "\"tok\"", "adb_priv_key", "ra_key", "github_key", "ghk", "custom_webdav_pass", "local_shell_token", "remote_connections", "nas_pass")) {
            assertFalse("leaked $secret", text.contains(secret))
        }
        assertTrue(text.contains("show_hidden"))
        // connections carry no secret fields at all
        assertFalse(text.contains("\"pass\""))
        assertFalse(text.contains("passphrase"))
    }

    @Test
    fun onlyAllowedPrefsOfTheRightTypeAreRead() {
        val text = """{"app":"Sorted","format":1,"prefs":{
            "show_hidden":true,"nas_pass":"x","adb_cert":"y","schedule_minutes":5,"sort_mode":99,"frosted":"yes",
            "backup_interval_days":0,"backup_keep":-3,"backup_enabled":true,"backup_tree_uri":"content://x","game_regions":"USA"}}"""
        val p = SettingsBackup.parse(text).prefs
        assertEquals(true, p["show_hidden"])
        assertNull(p["nas_pass"])
        assertNull(p["adb_cert"])
        assertEquals(15, p["schedule_minutes"])        // clamped to the app's minimum
        assertEquals(4, p["sort_mode"])
        assertNull(p["frosted"])                        // wrong type: ignored
        assertEquals(1, p["backup_interval_days"])
        assertEquals(0, p["backup_keep"])
        assertNull(p["backup_enabled"])                 // folder grants are per device
        assertNull(p["backup_tree_uri"])
        assertEquals("USA", p["game_regions"])
    }

    @Test
    fun badFilesAreRejectedWithAReason() {
        fun reason(text: String): String = try {
            SettingsBackup.parse(text); fail("should have been rejected"); ""
        } catch (e: BackupException) {
            e.message.orEmpty()
        }
        assertTrue(reason("not json").contains("JSON"))
        assertTrue(reason("""{"app":"Other","format":1}""").contains("isn't a Sorted"))
        assertTrue(reason("""{"app":"Sorted"}""").contains("damaged"))
        assertTrue(reason("""{"app":"Sorted","format":${SettingsBackup.FORMAT + 1}}""").contains("newer"))
    }

    @Test
    fun retiredAndBrokenRulesAreSkipped() {
        val text = """{"app":"Sorted","format":1,"rules":[
            {"id":"ok","name":"A","sourcePath":"/a","matchPattern":"x","destPath":"/b"},
            {"id":"old","name":"B","sourcePath":"/a","matchMode":"EMPTY_FOLDERS","destPath":"/b"},
            {"name":"no id","sourcePath":"/a"},
            {"id":"weird","name":"C","sourcePath":"/a","matchMode":"EXTENSIONS","action":"???","triggerMode":"???","sourceType":"???"}]}"""
        val d = SettingsBackup.parse(text)
        assertEquals(listOf("ok", "weird"), d.rules.map { it.id })
        assertEquals(2, d.skippedRules)
        val weird = d.rules[1]
        assertEquals("MOVE", weird.action)        // unknown values fall back like everywhere else in the app
        assertEquals("LOCAL", weird.sourceType)
    }

    @Test
    fun datedFileNamesAndRetention() {
        val zone = ZoneId.of("UTC")
        assertEquals("sorted-backup-20231114-221320.json", SettingsBackup.backupFileName(1_700_000_000_000L, zone))
        assertEquals("sorted-settings-20231114-221320.json", SettingsBackup.manualFileName(1_700_000_000_000L, zone))
        assertTrue(SettingsBackup.isBackupName("sorted-backup-20231114-221320.json"))
        assertFalse(SettingsBackup.isBackupName("sorted-settings-20231114-221320.json"))
        assertFalse(SettingsBackup.isBackupName("sorted-backup-latest.json"))
        // Android renames a clash "name (1).json": still ours, so retention can clean it up
        assertTrue(SettingsBackup.isBackupName("sorted-backup-20231114-221320 (1).json"))

        val names = listOf(
            "sorted-backup-20261201-010000.json", "sorted-backup-20261203-010000.json", "sorted-backup-20261202-010000.json",
            "sorted-backup-20261204-010000.json", "notes.txt", "sorted-settings-20261101-010000.json", "sorted-backup-old.json",
        )
        // keeps the 2 newest backups; unrelated files are never listed for deletion
        assertEquals(
            listOf("sorted-backup-20261202-010000.json", "sorted-backup-20261201-010000.json"),
            SettingsBackup.namesToDelete(names, 2),
        )
        assertTrue(SettingsBackup.namesToDelete(names, 0).isEmpty())   // keep all
        assertTrue(SettingsBackup.namesToDelete(names, 4).isEmpty())
        assertTrue(SettingsBackup.namesToDelete(emptyList(), 3).isEmpty())
    }
}
