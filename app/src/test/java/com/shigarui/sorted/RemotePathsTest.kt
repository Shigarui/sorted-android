package com.shigarui.sorted

import com.shigarui.sorted.data.SortRuleEntity
import com.shigarui.sorted.data.StorageType
import com.shigarui.sorted.storage.FilePaths
import com.shigarui.sorted.storage.RemoteConnection
import com.shigarui.sorted.storage.RemotePaths
import com.shigarui.sorted.storage.RemoteProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class RemotePathsTest {

    @Test
    fun splitSeparatesConnectionFromInnerPath() {
        assertEquals("" to "/", RemotePaths.split("/"))
        assertEquals("" to "/", RemotePaths.split(""))
        assertEquals("home-sftp" to "/", RemotePaths.split("/home-sftp"))
        assertEquals("home-sftp" to "/", RemotePaths.split("/home-sftp/"))
        assertEquals("home-sftp" to "/Photos/2026", RemotePaths.split("/home-sftp/Photos/2026"))
    }

    @Test
    fun virtualRoundTripsWithSplit() {
        assertEquals("/nas2", RemotePaths.virtual("nas2", "/"))
        assertEquals("/nas2/a/b.txt", RemotePaths.virtual("nas2", "a/b.txt"))
        val (id, inner) = RemotePaths.split(RemotePaths.virtual("pi", "/Music/x.flac"))
        assertEquals("pi", id)
        assertEquals("/Music/x.flac", inner)
    }

    @Test
    fun virtualPathsWorkWithFilePathsParentAndJoin() {
        // Up from a connection's root lands on the connections list.
        assertEquals("/", FilePaths.parent("/pi"))
        assertEquals("/pi", FilePaths.parent("/pi/Music"))
        assertEquals("/pi/Music/x.flac", FilePaths.join("/pi/Music", "x.flac"))
    }

    @Test
    fun toServerAppliesStartFolder() {
        assertEquals("/", RemotePaths.toServer("/", "/"))
        assertEquals("/home/me", RemotePaths.toServer("/home/me", "/"))
        assertEquals("/home/me/Docs/a.pdf", RemotePaths.toServer("/home/me/", "Docs/a.pdf"))
        assertEquals("/Docs", RemotePaths.toServer("", "/Docs"))
    }

    @Test
    fun stripDavBaseMakesHrefsRelative() {
        val base = "/remote.php/dav/files/me"
        assertEquals("/", RemotePaths.stripDavBase(base, "/remote.php/dav/files/me/"))
        assertEquals("/Photos/a b.jpg", RemotePaths.stripDavBase(base, "/remote.php/dav/files/me/Photos/a b.jpg"))
        assertNull(RemotePaths.stripDavBase(base, "/remote.php/dav/files/someoneelse/x"))
        assertNull(RemotePaths.stripDavBase(base, "/remote.php/dav/files/meX/y"))
        assertEquals("/x", RemotePaths.stripDavBase("/", "/x"))
    }

    @Test
    fun makeIdIsReadableAndUnique() {
        assertEquals("home-sftp", RemotePaths.makeId("Home SFTP", emptySet()))
        assertEquals("home-sftp-2", RemotePaths.makeId("Home  SFTP!", setOf("home-sftp")))
        assertEquals("home-sftp-3", RemotePaths.makeId("home sftp", setOf("home-sftp", "home-sftp-2")))
        assertEquals("server", RemotePaths.makeId("☁️", emptySet()))
    }

    @Test
    fun validateCatchesCommonMistakes() {
        assertNotNull(RemotePaths.validate(RemoteProtocol.SFTP, "", "pi.local", 22))
        assertNotNull(RemotePaths.validate(RemoteProtocol.SFTP, "Pi", "", 22))
        assertNotNull(RemotePaths.validate(RemoteProtocol.SFTP, "Pi", "sftp://pi.local", 22))
        assertNotNull(RemotePaths.validate(RemoteProtocol.FTP, "Pi", "pi.local", 70000))
        assertNotNull(RemotePaths.validate(RemoteProtocol.WEBDAV, "Cloud", "cloud.example.com/dav", 443))
        assertNull(RemotePaths.validate(RemoteProtocol.SFTP, "Pi", "192.168.1.20", 2222))
        assertNull(RemotePaths.validate(RemoteProtocol.WEBDAV, "Cloud", "https://cloud.example.com/remote.php/dav/files/me", 443))
    }

    @Test
    fun subtitleHidesDefaultsAndNeverShowsSecrets() {
        val c = RemoteConnection(id = "pi", name = "Pi", protocol = RemoteProtocol.SFTP, host = "pi.local", username = "me", hasPassword = true)
        assertEquals("sftp://me@pi.local", c.subtitle)
        val c2 = c.copy(port = 2222, rootPath = "/srv/files/")
        assertEquals("sftp://me@pi.local:2222/srv/files", c2.subtitle)
    }

    @Test
    fun ruleFolderKeysForConnectionsAreNormalized() {
        assertEquals(
            SortRuleEntity.folderKeyOf(StorageType.REMOTE, "/pi/Downloads"),
            SortRuleEntity.folderKeyOf(StorageType.REMOTE, "pi/Downloads/"),
        )
        assertEquals(StorageType.REMOTE, StorageType.parse("remote"))
    }
}
