package com.shigarui.sorted

import com.shigarui.sorted.data.ConflictPolicy
import com.shigarui.sorted.storage.AdbCryptoUtil
import com.shigarui.sorted.storage.BuiltInAdbManager
import com.shigarui.sorted.storage.LocalShellClient
import com.shigarui.sorted.storage.LocalShellServer
import com.shigarui.sorted.storage.SafAndroidGrant
import com.shigarui.sorted.storage.SafOverridePaths
import com.shigarui.sorted.storage.ShizukuBridge
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.Date

class DeepAccessOverridesTest {

    @Test
    fun adbCryptoGeneratesValidSelfSignedX509AndRoundTrips() {
        val creds = AdbCryptoUtil.generateCredentials("Sorted")
        val cert = creds.certificate
        assertEquals(3, cert.version)
        assertTrue(cert.subjectX500Principal.name.contains("CN=Sorted"))
        assertEquals(cert.subjectX500Principal, cert.issuerX500Principal)
        // Must verify with its own public key and be valid right now
        cert.verify(cert.publicKey)
        cert.checkValidity(Date())

        val privB64 = AdbCryptoUtil.encodePrivateKey(creds.privateKey)
        val certB64 = AdbCryptoUtil.encodeCertificate(cert)
        val decoded = AdbCryptoUtil.decodeCredentials(privB64, certB64)
        assertNotNull(decoded)
        assertArrayEquals(creds.privateKey.encoded, decoded!!.privateKey.encoded)
        assertArrayEquals(cert.encoded, decoded.certificate.encoded)

        val t1 = AdbCryptoUtil.generateRandomToken(32)
        val t2 = AdbCryptoUtil.generateRandomToken(32)
        assertEquals(64, t1.length)
        assertTrue(t1.all { it in '0'..'9' || it in 'a'..'f' })
        assertNotEquals(t1, t2)
    }

    @Test
    fun localShellServerHandlesAuthAndFullFileRoundTrip() {
        val root = Files.createTempDirectory("sorted-shell-test").toFile()
        val token = AdbCryptoUtil.generateRandomToken(32)
        val server = LocalShellServer(port = 0, token = token, exitOnShutdown = false)
        val port = server.startAsync()
        try {
            val client = LocalShellClient(port = port, token = token)
            assertTrue(client.ping())

            // Wrong token must be rejected
            val badClient = LocalShellClient(port = port, token = "0".repeat(64))
            assertFalse(badClient.ping())
            try {
                badClient.listDir(root.absolutePath)
                fail("Expected Unauthorized IOException")
            } catch (e: IOException) {
                assertTrue(e.message?.contains("Unauthorized", ignoreCase = true) == true)
            }

            // Directory creation & file streaming (>200 KB across multiple 64 KB chunks)
            val rootPath = root.absolutePath.replace('\\', '/')
            client.mkdir(rootPath, "sub")
            val subPath = "$rootPath/sub"
            assertTrue(client.exists(subPath))
            assertTrue(client.isDirectory(subPath))

            val bigFile = "$subPath/payload.bin"
            val payload = ByteArray(210 * 1024) { ((it * 31) and 0xFF).toByte() }
            client.openOutputStream(bigFile).use { out ->
                out.write(payload)
            }
            assertTrue(client.exists(bigFile))
            assertFalse(client.isDirectory(bigFile))
            assertEquals(payload.size.toLong(), client.fileLength(bigFile))

            val readBack = client.openInputStream(bigFile).use { it.readBytes() }
            assertArrayEquals(payload, readBack)

            // List, stat, search
            val listed = client.listDir(subPath)
            // A missing directory must never look like a successful backup of an empty one.
            org.junit.Assert.assertThrows(java.io.IOException::class.java) { client.listDir(bigFile) }
            assertEquals(1, listed.size)
            assertEquals("payload.bin", listed[0].name)
            assertEquals(payload.size.toLong(), listed[0].size)

            val (count, totalBytes) = client.statSummary(rootPath)
            assertEquals(1, count)
            assertEquals(payload.size.toLong(), totalBytes)

            val found = client.search(rootPath, "PAY")
            assertEquals(1, found.size)
            assertEquals("payload.bin", found[0].name)

            // Copy with conflict policies + rename + move + delete
            val copied1 = client.copyLocal(bigFile, subPath, ConflictPolicy.RENAME)
            assertNotNull(copied1)
            assertTrue(copied1!!.endsWith("payload (1).bin"))
            assertNull(client.copyLocal(bigFile, subPath, ConflictPolicy.SKIP))

            client.rename(copied1, "renamed.bin")
            val renamedPath = "$subPath/renamed.bin"
            assertTrue(client.exists(renamedPath))

            val moved = client.moveLocal(renamedPath, rootPath, ConflictPolicy.OVERWRITE)
            assertNotNull(moved)
            assertFalse(client.exists(renamedPath))
            assertTrue(client.exists(moved!!))

            client.delete(subPath)
            assertFalse(client.exists(subPath))
        } finally {
            server.stop()
            root.deleteRecursively()
        }
    }

    @Test
    fun safOverridePathsMatchLongestPrefixSafelyAndRoundTrip() {
        assertEquals(
            "/storage/emulated/0/Android/data/com.termux",
            SafOverridePaths.extractExternalStorageLocalPath("primary:Android/data/com.termux"),
        )
        assertNull(SafOverridePaths.extractExternalStorageLocalPath("ABCD-1234:Android/data/com.foo"))
        assertEquals(
            "primary:Android/obb/com.game",
            SafOverridePaths.toExternalStorageDocId("/storage/emulated/0/Android/obb/com.game/"),
        )

        val grants = listOf(
            SafAndroidGrant("/storage/emulated/0/Android/data/com.foo", "content://a", "com.foo", 100L),
            SafAndroidGrant("/storage/emulated/0/Android/data/com.foo/files/saves", "content://b", "saves", 200L),
        )

        // Exact match
        val exact = SafOverridePaths.findBestGrant(grants, "/storage/emulated/0/Android/data/com.foo")
        assertNotNull(exact)
        assertEquals("content://a", exact!!.first.treeUri)
        assertTrue(exact.second.isEmpty())

        // Deepest prefix wins
        val deep = SafOverridePaths.findBestGrant(grants, "/storage/emulated/0/Android/data/com.foo/files/saves/slot1.sav")
        assertNotNull(deep)
        assertEquals("content://b", deep!!.first.treeUri)
        assertEquals(listOf("slot1.sav"), deep.second)

        // Boundary check: com.foobar must NOT match com.foo
        assertNull(SafOverridePaths.findBestGrant(grants, "/storage/emulated/0/Android/data/com.foobar/files"))

        // TSV codec round-trip
        val encoded = SafOverridePaths.encode(grants)
        val decoded = SafOverridePaths.decode(encoded)
        assertEquals(grants, decoded)
    }

    @Test
    fun ownAppAndroidDataDirIsExemptFromProtectedEscalation() {
        assertFalse(ShizukuBridge.isProtectedAndroidDir("/storage/emulated/0/Android/data/com.shigarui.sorted"))
        assertFalse(ShizukuBridge.isProtectedAndroidDir("/storage/emulated/0/Android/data/com.shigarui.sorted/files"))
        assertFalse(ShizukuBridge.isProtectedAndroidDir("/storage/emulated/0/Android/obb/com.shigarui.sorted"))
        // Other packages and similar-prefix package names remain protected
        assertTrue(ShizukuBridge.isProtectedAndroidDir("/storage/emulated/0/Android/data/com.shigarui.sorted.other"))
        assertTrue(ShizukuBridge.isProtectedAndroidDir("/storage/emulated/0/Android/data"))
        assertTrue(ShizukuBridge.isProtectedAndroidDir("/storage/emulated/0/Android/obb"))
    }

    @Test
    fun builtInAdbLaunchCommandResistsPtySighupAndCapturesStderr() {
        val cmd = BuiltInAdbManager.buildLaunchCommand("com.shigarui.sorted", "deadbeef01", 39013)
        assertTrue(cmd.contains("trap '' HUP;"))
        assertTrue(cmd.contains("tr -d '\\r'"))
        assertTrue(cmd.contains("exec setsid app_process /system/bin com.shigarui.sorted.storage.LocalShellServer 39013"))
        assertTrue(cmd.contains(">${"'" + BuiltInAdbManager.SHELL_ERR_FILE + "'"} 2>&1"))
        assertTrue(cmd.contains("sleep 1;"))
    }
}
