package com.shigarui.sorted

import com.shigarui.sorted.storage.RemoteConnection
import com.shigarui.sorted.storage.RemoteProtocol
import com.shigarui.sorted.storage.SpaceCounts
import com.shigarui.sorted.storage.StorageQuota
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.IOException

class SpaceCountsTest {
    private val gb = 1L shl 30
    private var now = 0L
    private var reads = 0
    private val counts = SpaceCounts(CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), Dispatchers.Unconfined) { now }

    private fun check(keepMs: Long, quota: StorageQuota?) = counts.refresh("a", keepMs) { reads++; quota }

    @Test fun `used and total are shown, and only used when there is no limit`() {
        assertEquals("4.0 GB used of 16.0 GB", StorageQuota(4 * gb, 16 * gb).usedText)
        assertEquals("4.0 GB used", StorageQuota(4 * gb, null).usedText)
        assertEquals("4.0 GB used", StorageQuota(4 * gb, 0).usedText)
    }

    @Test fun `a network answer is reused until it is old, a drive is read every time`() {
        assertEquals("Checking space…", counts.text("a"))
        check(SpaceCounts.NETWORK_KEEP_MS, StorageQuota(gb, 2 * gb))
        now = SpaceCounts.NETWORK_KEEP_MS - 1
        check(SpaceCounts.NETWORK_KEEP_MS, null)
        assertEquals(1, reads)
        assertEquals("1.0 GB used of 2.0 GB", counts.text("a"))
        now++
        check(SpaceCounts.NETWORK_KEEP_MS, StorageQuota(2 * gb, 2 * gb))
        check(0, StorageQuota(0, 2 * gb))
        assertEquals(3, reads)
        assertEquals("0 B used of 2.0 GB", counts.text("a"))
    }

    @Test fun `a failure is shown and retried sooner`() {
        counts.refresh("a", SpaceCounts.NETWORK_KEEP_MS) { throw IOException("offline") }
        assertEquals("Space unavailable", counts.text("a"))
        now = SpaceCounts.RETRY_MS - 1
        check(SpaceCounts.NETWORK_KEEP_MS, StorageQuota(gb, null))
        assertEquals(0, reads)
        now++
        check(SpaceCounts.NETWORK_KEEP_MS, StorageQuota(gb, null))
        assertEquals("1.0 GB used", counts.text("a"))
    }

    @Test fun `one check at a time and the old answer stays up meanwhile`() {
        check(0, StorageQuota(gb, 2 * gb))
        val slow = CompletableDeferred<StorageQuota?>()
        counts.refresh("a") { reads++; slow.await() }
        check(0, null)
        assertEquals(2, reads)
        assertEquals("1.0 GB used of 2.0 GB", counts.text("a"))
        slow.complete(StorageQuota(2 * gb, 2 * gb))
        assertEquals("2.0 GB used of 2.0 GB", counts.text("a"))
    }

    @Test fun `ftp and untrusted sftp servers are never contacted from the menu`() {
        fun conn(protocol: RemoteProtocol, key: String = "") = RemoteConnection("x", "X", protocol, "host", hostKeyFingerprint = key)
        assertNotNull(SpaceCounts.blocked(conn(RemoteProtocol.FTP)))
        assertNotNull(SpaceCounts.blocked(conn(RemoteProtocol.FTPS)))
        assertNotNull(SpaceCounts.blocked(conn(RemoteProtocol.SFTP)))
        assertNull(SpaceCounts.blocked(conn(RemoteProtocol.SFTP, "SHA256:abc")))
        for (p in listOf(RemoteProtocol.WEBDAV, RemoteProtocol.GDRIVE, RemoteProtocol.DROPBOX, RemoteProtocol.ONEDRIVE)) {
            assertNull(SpaceCounts.blocked(conn(p)))
        }
        val before = conn(RemoteProtocol.GDRIVE).copy(revision = "1")
        assertNotEquals(SpaceCounts.key(before), SpaceCounts.key(before.copy(revision = "2")))
    }
}
