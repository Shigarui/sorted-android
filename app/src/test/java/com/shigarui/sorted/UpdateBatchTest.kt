package com.shigarui.sorted

import com.shigarui.sorted.games.AppFeeds
import com.shigarui.sorted.games.UpdateBatch
import org.junit.Assert.*
import org.junit.Test

class UpdateBatchTest {
    private val arm = AppFeeds.Asset("a-arm64.apk", "https://github.com/o/r/releases/download/v1/app.apk", 100, "sha256:123", 56)
    private val release = AppFeeds.Release(8, "nightly", listOf(arm), "text")

    @Test fun scheduledSnapshotPreservesChannelAndVerificationFields() {
        val snapshot = UpdateBatch.encode(release)
        assertEquals(release, AppFeeds.parse(snapshot, cached = true))
        assertEquals(release, AppFeeds.parse(snapshot, AppFeeds.Channel.Nightly))
        assertThrows(AppFeeds.CheckError::class.java) { AppFeeds.parse(snapshot) }
    }

    @Test fun nightlyChangesTriggerOneAlertWithoutTagChanges() {
        val old = UpdateBatch.key(release)
        val updated = UpdateBatch.key(release.copy(files = listOf(arm.copy(assetId = 67))))
        assertNotEquals(old, updated)
        assertTrue(UpdateBatch.alert(updated, null, old, "nightly", "v2"))
        assertFalse(UpdateBatch.alert(updated, updated, old, "nightly", "v2"))
        assertFalse(UpdateBatch.alert(updated, null, updated, "nightly", null))
        assertFalse(UpdateBatch.alert(updated, null, null, "v1.0.10", "1.0.12"))
    }

    @Test fun assetOrderAndChangelogDoNotRetrigger() {
        val another = arm.copy(name = "b.apk")
        assertEquals(UpdateBatch.key(release.copy(files = listOf(arm, another))),
            UpdateBatch.key(release.copy(notes = "edited", files = listOf(another, arm))))
    }

    @Test fun numericComparisonIsConservative() {
        assertTrue(UpdateBatch.notNewer("v1.9", "1.10"))
        assertTrue(UpdateBatch.notNewer("1.10.0", "1.10"))
        assertFalse(UpdateBatch.notNewer("1.10", "1.9"))
        assertFalse(UpdateBatch.notNewer("1.10-beta", "1.10"))
        assertFalse(UpdateBatch.notNewer("v2.0", null))
        assertFalse(UpdateBatch.notNewer("999999999999999999999999.1", "1.0"))
    }

    @Test fun bulkRequiresUniqueEligibleVariant() {
        val abis = listOf("arm64-v8a")
        assertEquals(arm, UpdateBatch.choose(release, abis, null))
        val ambiguous = release.copy(files = listOf(arm, arm.copy(name = "b-arm64.apk")))
        assertNull(UpdateBatch.choose(ambiguous, abis, null))
        assertEquals(arm, UpdateBatch.choose(ambiguous, abis, arm.name))
        assertNull(UpdateBatch.choose(ambiguous, abis, "missing.apk"))
        assertNull(UpdateBatch.choose(release.copy(files = listOf(arm.copy(size = 0))), abis, null))
        assertNull(UpdateBatch.choose(release.copy(files = listOf(arm.copy(size = 2147483649))), abis, arm.name))
    }
}
