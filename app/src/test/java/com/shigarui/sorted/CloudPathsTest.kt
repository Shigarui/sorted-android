package com.shigarui.sorted

import com.shigarui.sorted.storage.CloudPaths
import com.shigarui.sorted.storage.DriveNameInput
import com.shigarui.sorted.storage.GDriveFs
import com.shigarui.sorted.storage.OAuthUrls
import com.shigarui.sorted.storage.RemoteConnection
import com.shigarui.sorted.storage.RemotePaths
import com.shigarui.sorted.storage.RemoteProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudPathsTest {

    @Test
    fun onlyServicesWithARecoverableDeleteNameTheirTrash() {
        assertEquals("Google Drive's trash", RemoteProtocol.GDRIVE.trashName)
        assertEquals("OneDrive's recycle bin", RemoteProtocol.ONEDRIVE.trashName)
        (RemoteProtocol.entries - RemoteProtocol.GDRIVE - RemoteProtocol.ONEDRIVE).forEach { assertNull(it.label, it.trashName) }
    }

    @Test
    fun pkceChallengeMatchesRfc7636Example() {
        assertEquals(
            "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
            OAuthUrls.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"),
        )
        val v = OAuthUrls.newVerifier()
        assertTrue(v.length in 43..128)
        assertTrue(v.all { it.isLetterOrDigit() || it == '-' || it == '_' })
    }

    @Test
    fun authorizeUrlsCarryPkceAndOfflineAccess() {
        val d = OAuthUrls.dropboxAuthorize(" abc123 ", "CH")
        assertTrue(d.startsWith("https://www.dropbox.com/oauth2/authorize?client_id=abc123&"))
        assertTrue(d.contains("code_challenge=CH&code_challenge_method=S256"))
        assertTrue(d.contains("token_access_type=offline"))
        assertFalse(d.contains("redirect_uri"))

        val m = OAuthUrls.oneDriveAuthorize("cid", "CH", "st8")
        assertTrue(m.contains("redirect_uri=com.shigarui.sorted%3A%2F%2Foauth%2Fonedrive"))
        assertTrue(m.contains("scope=Files.ReadWrite.All%20User.Read%20offline_access"))
        assertTrue(m.contains("state=st8"))
    }

    @Test
    fun dropboxPathsUseEmptyRoot() {
        assertEquals("", CloudPaths.dropbox("/"))
        assertEquals("", CloudPaths.dropbox(""))
        assertEquals("/Photos/2026", CloudPaths.dropbox("Photos/2026/"))
    }

    @Test
    fun dropboxArgHeaderIsAsciiJson() {
        val arg = CloudPaths.dropboxArg(mapOf("path" to "/Café \"Q\"/naïve\\x.txt", "mode" to "overwrite", "mute" to true))
        assertEquals("{\"path\":\"/Caf\\u00e9 \\\"Q\\\"/na\\u00efve\\\\x.txt\",\"mode\":\"overwrite\",\"mute\":true}", arg)
        assertTrue(arg.all { it.code in 0x20..0x7e })
    }

    @Test
    fun graphItemUrlsUseColonPathSyntax() {
        assertEquals("https://graph.microsoft.com/v1.0/me/drive/root", CloudPaths.graphItem("/"))
        assertEquals("https://graph.microsoft.com/v1.0/me/drive/root:/My%20Files/a%2Bb.txt:", CloudPaths.graphItem("/My Files/a+b.txt"))
    }

    @Test
    fun driveQueryLiteralEscapesQuotes() {
        assertEquals("'Bob\\'s \\\\ notes'", CloudPaths.driveQueryLiteral("Bob's \\ notes"))
    }

    @Test
    fun googleDocsExportAsOfficeFiles() {
        assertEquals("docx", CloudPaths.driveExport("application/vnd.google-apps.document")!!.first)
        assertEquals("xlsx", CloudPaths.driveExport("application/vnd.google-apps.spreadsheet")!!.first)
        assertNull(CloudPaths.driveExport("application/pdf"))
    }

    @Test
    fun isoDatesParse() {
        assertEquals(1767225600000L, CloudPaths.parseIso("2026-01-01T00:00:00Z"))
        assertEquals(0L, CloudPaths.parseIso("not a date"))
        assertEquals(0L, CloudPaths.parseIso(null))
    }

    @Test
    fun cloudConnectionsValidateAndDescribe() {
        assertNull(RemotePaths.validate(RemoteProtocol.GDRIVE, "Drive", "", 443))
        assertNotNull(RemotePaths.validate(RemoteProtocol.DROPBOX, "Dropbox", "", 443))
        assertNotNull(RemotePaths.validate(RemoteProtocol.ONEDRIVE, "OneDrive", " ", 443))
        assertNull(RemotePaths.validate(RemoteProtocol.ONEDRIVE, "OneDrive", "1234-abcd", 443))
        val c = RemoteConnection(id = "od", name = "OneDrive", protocol = RemoteProtocol.ONEDRIVE, host = "client-id", username = "me@example.com")
        assertEquals("OneDrive · me@example.com", c.subtitle)
        assertFalse(c.subtitle.contains("client-id"))
        assertTrue(RemoteProtocol.DROPBOX.isCloud)
        assertFalse(RemoteProtocol.SFTP.isCloud)
    }

    @Test
    fun driveDisambiguationHandlesDuplicateFoldersFilesAndExports() {
        val folderMime = GDriveFs.FOLDER
        val docMime = "application/vnd.google-apps.document"
        val entries = listOf(
            DriveNameInput("id_b", "Books", folderMime, isDir = true),
            DriveNameInput("id_a", "Books", folderMime, isDir = true),
            DriveNameInput("id_c", "Books (1)", folderMime, isDir = true),
            DriveNameInput("id_f", "Books", "application/pdf", isDir = false),
            DriveNameInput("id_p2", "report.pdf", "application/pdf", isDir = false),
            DriveNameInput("id_p1", "report.pdf", "application/pdf", isDir = false),
            DriveNameInput("id_doc", "Notes", docMime, isDir = false),
            DriveNameInput("id_docx", "Notes.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", isDir = false),
            DriveNameInput("id_slash", "Q1/Q2 Plan", "text/plain", isDir = false),
        )
        val forward = CloudPaths.disambiguateDriveNames(entries)
        val reversed = CloudPaths.disambiguateDriveNames(entries.reversed())

        // Order-independent and strictly unique across all siblings
        assertEquals(forward, reversed)
        assertEquals(entries.size, forward.values.toSet().size)

        // Folders beat files, lower Drive ID keeps exact name, existing "Books (1)" keeps its name
        assertEquals("Books", forward["id_a"])
        assertEquals("Books (1)", forward["id_c"])
        assertEquals("Books (2)", forward["id_b"])
        assertEquals("Books (3)", forward["id_f"])

        // File extensions are preserved on disambiguated duplicates
        assertEquals("report.pdf", forward["id_p1"])
        assertEquals("report (1).pdf", forward["id_p2"])

        // Exported Google Doc colliding with an existing .docx gets a unique .docx name
        assertEquals("Notes.docx", forward["id_doc"])
        assertEquals("Notes (1).docx", forward["id_docx"])

        // Forward slashes inside Drive names are sanitized so virtual paths don't split
        assertEquals("Q1_Q2 Plan", forward["id_slash"])
    }
}
