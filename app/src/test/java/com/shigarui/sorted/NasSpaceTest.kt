package com.shigarui.sorted

import com.shigarui.sorted.storage.NasSpace
import com.shigarui.sorted.storage.NoSpaceException
import com.shigarui.sorted.storage.RemoteConnection
import com.shigarui.sorted.storage.RemoteProtocol
import com.shigarui.sorted.storage.SpaceCounts
import com.shigarui.sorted.storage.StorageQuota
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class NasSpaceTest {
    private val tb = 1L shl 40
    private val mb = 1L shl 20
    private val asked = mutableListOf<Pair<String, List<String>>>()

    private fun sftp(id: String, host: String = "nas", key: String = "SHA256:k", root: String = "/", protocol: RemoteProtocol = RemoteProtocol.SFTP) =
        RemoteConnection(id, id, protocol, host, hostKeyFingerprint = key, rootPath = root)

    private fun read(
        sftp: List<RemoteConnection>,
        webDav: StorageQuota? = null,
        volumes: (String, List<String>) -> List<StorageQuota> = { _, _ -> emptyList() },
    ) = runBlocking {
        NasSpace.read(sftp, { webDav }, { listOf("/music", "/video") }) { c, paths ->
            asked += c.id to paths
            volumes(c.id, paths)
        }
    }

    private fun reason(block: () -> Unit): String? = try {
        block()
        fail("expected no figure")
        null
    } catch (e: NoSpaceException) {
        e.message
    }

    @Test fun `webdav answers first and sftp is left alone`() {
        assertEquals(StorageQuota(1, 2), read(listOf(sftp("a")), StorageQuota(1, 2)))
        assertTrue(asked.isEmpty())
    }

    @Test fun `without a usable sftp connection the reason says what to do`() {
        assertEquals(NasSpace.ADD_SFTP, reason { read(emptyList()) })
        assertEquals("Open Home once to show space", reason { read(listOf(sftp("Home", key = ""))) })
        assertTrue(asked.isEmpty())
    }

    @Test fun `a zero size counts as not reported and a refused login is not blamed on webdav`() {
        assertEquals(NasSpace.ADD_SFTP, reason { read(emptyList(), StorageQuota(0, 0)) })
        val e = runCatching {
            runBlocking { NasSpace.read(emptyList(), { null }, { throw IOException("HTTP 401") }) { _, _ -> emptyList() } }
        }.exceptionOrNull()
        assertTrue(e is IOException && e !is NoSpaceException)
    }

    @Test fun `shares on one volume count once and separate volumes add up`() {
        val one = StorageQuota(4 * tb, 10 * tb)
        assertEquals(one, NasSpace.total(listOf(one, one.copy(used = one.used + 90 * mb))))
        assertEquals(StorageQuota(6 * tb, 24 * tb), NasSpace.total(listOf(one, StorageQuota(2 * tb, 14 * tb), one)))
        assertEquals(StorageQuota(5 * tb, 20 * tb), NasSpace.total(listOf(one, StorageQuota(tb, 10 * tb))))
        assertNull(NasSpace.total(emptyList()))
    }

    @Test fun `an unreachable connection is skipped and the root is never measured`() {
        val q = StorageQuota(tb, 2 * tb)
        assertEquals(q, read(listOf(sftp("lan"), sftp("tail"))) { id, _ -> if (id == "lan") throw IOException("timeout") else listOf(q) })
        assertEquals(listOf("lan", "tail"), asked.map { it.first })
        asked.clear()
        assertEquals(NasSpace.SFTP_FAILED, reason { read(listOf(sftp("a"))) })
        assertEquals(listOf(listOf("/music", "/video")), asked.map { it.second })
    }

    @Test fun `the connection's start folder is used when shares have other names`() {
        val q = StorageQuota(tb, 2 * tb)
        assertEquals(q, read(listOf(sftp("a", root = "/volume1/data"))) { _, p -> if (p == listOf("/volume1/data")) listOf(q) else emptyList() })
    }

    @Test fun `only sftp connections to the same host match`() {
        val all = listOf(
            sftp("lan", "192.168.1.5"), sftp("name", " NAS.local "), sftp("other", "192.168.1.6"),
            sftp("ftp", "192.168.1.5", protocol = RemoteProtocol.FTP),
        )
        assertEquals(listOf("lan", "name"), NasSpace.sftpFor(listOf("http://192.168.1.5:5005/", "https://nas.local:5006", ""), all).map { it.id })
        assertTrue(NasSpace.sftpFor(listOf("", "not a url"), all).isEmpty())
    }

    @Test fun `the side menu shows the reason instead of a plain failure`() {
        val counts = SpaceCounts(CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), Dispatchers.Unconfined) { 0 }
        counts.refresh("nas") { throw NoSpaceException(NasSpace.ADD_SFTP) }
        assertEquals(NasSpace.ADD_SFTP, counts.text("nas"))
        counts.refresh("nas") { throw IOException("private detail") }
        assertEquals("Space unavailable", counts.text("nas"))
    }
}
