package com.shigarui.sorted

import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.shigarui.sorted.storage.FilePaths
import com.shigarui.sorted.storage.PinnedHostKeyRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Review items 05 (keep both never overwrites) and 14 (SFTP server key checked during the handshake). */
class ReviewFixesTest {
    @Test fun keepBothNeverReusesTheTakenNameEvenWhenTheListingCameBackEmpty() {
        assertEquals("save (1).srm", FilePaths.keepBothName("save.srm", emptySet()))
        assertEquals("save (1).srm", FilePaths.keepBothName("save.srm", setOf("save.srm")))
        assertEquals("save (3).srm", FilePaths.keepBothName("save.srm", setOf("save (1).srm", "save (2).srm")))
        assertEquals("Saves (1)", FilePaths.keepBothName("Saves", emptySet()))
        assertNotEquals("SAVE.srm", FilePaths.keepBothName("SAVE.srm", setOf("save.srm")))
    }

    /** A syntactically valid ssh-ed25519 public key blob (fake key bytes). */
    private fun ed25519Blob(fill: Byte): ByteArray {
        val type = "ssh-ed25519".toByteArray()
        val key = ByteArray(32) { fill }
        fun len(n: Int) = byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte())
        return len(type.size) + type + len(key.size) + key
    }

    @Test fun serverKeyIsAcceptedFirstTimeThenOnlyIfItMatches() {
        val jsch = JSch()
        val a = ed25519Blob(1)
        val b = ed25519Blob(2)
        val fpA = HostKey("nas", a).getFingerPrint(jsch)

        var pin = ""
        val repo = PinnedHostKeyRepository(jsch) { pin }
        assertEquals(HostKeyRepository.OK, repo.check("nas", a))
        assertEquals(fpA, repo.seen)
        assertFalse(repo.changed)

        pin = fpA
        assertEquals(HostKeyRepository.OK, repo.check("nas", a))
        assertEquals(HostKeyRepository.CHANGED, repo.check("nas", b))
        assertTrue(repo.changed)
    }

    @Test fun anUnreadableServerKeyIsRefused() {
        val repo = PinnedHostKeyRepository(JSch()) { "" }
        assertEquals(HostKeyRepository.CHANGED, repo.check("nas", byteArrayOf(0, 0, 0, 1, 9)))
    }
}
