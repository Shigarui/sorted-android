package com.shigarui.sorted

import com.shigarui.sorted.data.CloudSyncHelpers
import com.shigarui.sorted.data.ProviderSyncResult
import com.shigarui.sorted.data.SyncProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudSyncTest {

    @Test
    fun normalizeRemoteFilePathHandlesBlankFoldersAndSlashes() {
        assertEquals("/Sorted/sorted-rules.md", CloudSyncHelpers.normalizeRemoteFilePath(""))
        assertEquals("/Sorted/sorted-rules.md", CloudSyncHelpers.normalizeRemoteFilePath("/"))
        assertEquals("/Apps/Sorted/sorted-rules.md", CloudSyncHelpers.normalizeRemoteFilePath("Apps/Sorted/"))
        assertEquals("/Apps/Sorted/sorted-rules.md", CloudSyncHelpers.normalizeRemoteFilePath("/Apps/Sorted"))
        assertEquals("/Apps/Sorted/custom.md", CloudSyncHelpers.normalizeRemoteFilePath("\\Apps\\Sorted\\custom.md"))
        assertEquals("/Sorted/sorted-rules.md", CloudSyncHelpers.normalizeRemoteFilePath("//Sorted///sorted-rules.md"))
    }

    @Test
    fun dropboxArgHeadersBuildValidJson() {
        val upload = CloudSyncHelpers.dropboxUploadArgHeader("My Folder/sorted-rules.md")
        assertEquals(
            """{"path":"/My Folder/sorted-rules.md","mode":"overwrite","autorename":false,"mute":true}""",
            upload,
        )
        val download = CloudSyncHelpers.dropboxDownloadArgHeader("/Sorted")
        assertEquals("""{"path":"/Sorted/sorted-rules.md"}""", download)
    }

    @Test
    fun oneDriveAndWebDavUrlsEncodeSpacesWithoutPlusSigns() {
        assertEquals(
            "https://graph.microsoft.com/v1.0/me/drive/root:/My%20Apps/Sorted/sorted-rules.md:/content",
            CloudSyncHelpers.oneDriveContentUrl("/My Apps/Sorted/sorted-rules.md"),
        )
        assertEquals(
            "https://cloud.example.com/remote.php/dav/files/me/My%20Rules/sorted-rules.md",
            CloudSyncHelpers.customWebDavFileUrl(
                "https://cloud.example.com/remote.php/dav/files/me/",
                "/My Rules",
            ),
        )
    }

    @Test
    fun googleDriveQueryEscapesQuotesAndIncludesOptionalFolder() {
        assertEquals(
            "name = 'sorted-rules.md' and trashed = false and 'root' in parents",
            CloudSyncHelpers.googleDriveSearchQuery(),
        )
        assertEquals(
            "name = 'sorted-rules.md' and trashed = false and '1AbCdEf' in parents",
            CloudSyncHelpers.googleDriveSearchQuery(folderId = "1AbCdEf"),
        )
    }

    @Test
    fun summarizeResultsFormatsAllSuccessPartialAndFailure() {
        assertEquals(
            "Saved local workspace (4 rules)",
            CloudSyncHelpers.summarizeResults(emptyList(), 4),
        )
        val allOk = listOf(
            ProviderSyncResult(SyncProvider.GOOGLE_DRIVE, true, "Updated"),
            ProviderSyncResult(SyncProvider.DROPBOX, true, "Uploaded"),
        )
        assertEquals("Synced 3 rules to Google Drive, Dropbox", CloudSyncHelpers.summarizeResults(allOk, 3))

        val partial = listOf(
            ProviderSyncResult(SyncProvider.SAF, true, "OK"),
            ProviderSyncResult(SyncProvider.ONEDRIVE, false, "HTTP 401"),
        )
        val partialSummary = CloudSyncHelpers.summarizeResults(partial, 3)
        assertTrue(partialSummary.contains("Synced 1/2 (SAF / Local)"))
        assertTrue(partialSummary.contains("OneDrive: HTTP 401"))
    }
}
