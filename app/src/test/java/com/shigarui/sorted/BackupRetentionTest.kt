package com.shigarui.sorted

import com.shigarui.sorted.data.BackupRetention
import com.shigarui.sorted.data.BackupRetention.Zip
import com.shigarui.sorted.data.DataBackups
import com.shigarui.sorted.data.DataPlan
import com.shigarui.sorted.data.StorageType
import com.shigarui.sorted.storage.FileEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.TimeUnit

class BackupRetentionTest {
    private val now = 1_800_000_000_000L
    private val cutoff = now - TimeUnit.DAYS.toMillis(30)
    private val old = Zip("Sorted-data-20260101-120000-abcd1234.zip", cutoff - 1)
    private val saved = "Sorted-data-20270115-080000-12345678.zip"
    private val folder = DataPlan(cloud = "test").folder()
    private val tag = "aabbccddeeff0011"
    private val uploaded = DataBackups.newName(tag)
    private fun cloudFile(name: String, modified: Long = old.modifiedMs) =
        FileEntry(StorageType.REMOTE, "$folder/$name", name, false, modifiedMs = modified)

    @Test fun disabledByDefaultAndResetOnlyWhenDestinationChanges() {
        assertEquals(0, DataPlan().retentionDays)
        val plan = DataPlan(cloud = "drive", revision = "a", days = 7, retentionDays = 30, keepNewest = 4)
        assertEquals(plan, plan.destination("drive", "a"))
        assertEquals(30, plan.copy(days = 1).retentionDays)
        assertEquals(4, plan.copy(days = 1).keepNewest)
        assertEquals(1, plan.destination("drive", "b").keepNewest)
        assertEquals(0, plan.destination("drive", "b").retentionDays)
        assertEquals(0, plan.destination("other", "a").retentionDays)
        assertEquals(0, plan.destination("", "").retentionDays)
    }

    @Test fun offAndInvalidLimitsNeverListOrDelete() = runBlocking {
        for (days in listOf(-1, 0, 3651, Int.MAX_VALUE)) {
            assertEquals("", BackupRetention.run(days, saved, now, { throw AssertionError() }) { fail() })
        }
    }

    @Test fun onlyStrictlyOlderKnownDatesAndExactBackupNames() = runBlocking {
        val entries = listOf(old, old.copy(name = saved), old.copy(modifiedMs = cutoff),
            old.copy(modifiedMs = cutoff + 1), old.copy(modifiedMs = now + 1), old.copy(modifiedMs = 0),
            old.copy(modifiedMs = -1), old.copy(name = "../${old.name}"), old.copy(name = "${old.name}.part"),
            old.copy(name = "other.zip"), old.copy(name = "sorted-backup-20260101-120000.json"))
        val deleted = mutableListOf<Zip>()
        BackupRetention.run(30, saved, now, { entries }) { deleted += it }
        assertEquals(listOf(old), deleted)
    }

    @Test fun oldAndTaggedNamesAreRestorableButMalformedTagsAreRejected() {
        assertTrue(DataBackups.isBackup(saved))
        assertNull(DataBackups.tagOf(saved))
        assertTrue(DataBackups.isBackup(uploaded))
        assertEquals(tag, DataBackups.tagOf(uploaded))
        for (bad in listOf("abc", "X".repeat(16), "$tag-1234", "../$tag")) {
            assertFalse(DataBackups.isBackup(uploaded.replace(tag, bad)))
        }
    }

    @Test fun cloudScopeExcludesLegacyOtherInstallationsFoldersAndDifferentPaths() = runBlocking {
        val file = cloudFile(DataBackups.newName(tag))
        val another = cloudFile(DataBackups.newName(tag))
        val entries = listOf(cloudFile(uploaded), file, cloudFile(old.name), cloudFile("other.zip"),
            cloudFile(DataBackups.newName("1122334455667788")), another.copy(isDir = true),
            another.copy(path = "$folder/sub/${another.name}"), another.copy(path = "/other/Sorted Backups/${another.name}"))
        val deleted = mutableListOf<Zip>()
        BackupRetention.run(1, uploaded, now, { BackupRetention.cloudFiles(folder, entries, uploaded, 1) }) { deleted += it }
        assertEquals(listOf(Zip(file.name, file.modifiedMs)), deleted)
    }

    @Test fun minimumIncludesUploadAndProtectsNewestEvenIfAllHaveExpired() {
        val oldest = cloudFile(DataBackups.newName(tag), cutoff - 300)
        val second = cloudFile(DataBackups.newName(tag), cutoff - 200)
        val newest = cloudFile(DataBackups.newName(tag), cutoff - 100)
        val entries = listOf(second, cloudFile(uploaded, 1), oldest, newest, newest)
        val eligible = BackupRetention.cloudFiles(folder, entries, uploaded, 3)
        assertEquals(listOf(oldest.name), eligible.map { it.name })
        assertTrue(BackupRetention.cloudFiles(folder, entries, uploaded, 5).isEmpty())
    }

    @Test fun missingDatesReportedAndDoNotDisplaceKnownBackups() = runBlocking {
        val entries = listOf(cloudFile(uploaded, 0), cloudFile(DataBackups.newName(tag), 0),
            cloudFile(DataBackups.newName(tag)), cloudFile("other.zip", 0))
        val result = BackupRetention.run(30, uploaded, now,
            { BackupRetention.cloudFiles(folder, entries, uploaded, 2) }) { fail() }
        assertTrue(result.contains("2 skipped (unknown date)"))
    }

    @Test fun cloudMinimumIsNotACapOnUnexpiredBackups() = runBlocking {
        val expired = cloudFile(DataBackups.newName(tag))
        val entries = listOf(cloudFile(uploaded, now), cloudFile(DataBackups.newName(tag), cutoff),
            cloudFile(DataBackups.newName(tag), now - 1), expired)
        val deleted = mutableListOf<String>()
        BackupRetention.run(30, uploaded, now, { BackupRetention.cloudFiles(folder, entries, uploaded, 2) }) {
            deleted += it.name
        }
        assertEquals(listOf(expired.name), deleted)
    }

    @Test fun staleListingInvalidMinimumOrUntaggedUploadPreventsDeletion() = runBlocking {
        val file = cloudFile(DataBackups.newName(tag))
        for ((name, keep) in listOf(uploaded to 0, saved to 1, uploaded to 1)) {
            val entries = if (keep == 0 || name == saved) listOf(file, cloudFile(name)) else listOf(file)
            val result = BackupRetention.run(30, name, now,
                { BackupRetention.cloudFiles(folder, entries, name, keep) }) { fail() }
            assertTrue(result.contains("Could not check"))
        }
    }

    @Test fun cleanupFailuresReportedSeparatelyAndRemainingFilesAttempted() = runBlocking {
        val warning = BackupRetention.run(30, saved, now, { throw IOException() }) { fail() }
        assertTrue(warning.contains("Could not check"))
        val second = old.copy(name = old.name.replace("abcd", "ffff"))
        val result = BackupRetention.run(30, saved, now, { listOf(old, second) }) {
            if (it == old) throw IOException()
        }
        assertTrue(result.contains("deleted · 1"))
        assertTrue(result.contains("1 could not be deleted"))
    }

    @Test fun cancellationStopsCleanup() {
        var attempts = 0
        assertThrows(CancellationException::class.java) {
            runBlocking {
                BackupRetention.run(30, saved, now, { listOf(old, old) }) {
                    attempts++
                    throw CancellationException()
                }
            }
        }
        assertEquals(1, attempts)
    }
}
