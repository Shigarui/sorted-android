package com.shigarui.sorted.data

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.shigarui.sorted.AppLog
import com.shigarui.sorted.Prefs
import com.shigarui.sorted.storage.ConnectionManager
import com.shigarui.sorted.storage.FilePaths
import com.shigarui.sorted.storage.NasClient
import com.shigarui.sorted.storage.NasLink
import com.shigarui.sorted.storage.RemoteProtocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import com.shigarui.sorted.storage.driveRouting
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

enum class SyncProvider(
    val id: String,
    val label: String,
    val subtitle: String,
) {
    SAF("saf", "SAF / Local", "Syncthing, FolderSync Pro, or Android document providers"),
    GOOGLE_DRIVE("gdrive", "Google Drive", "Reuses your signed-in Google Drive connection (auto-refreshing) or an optional Bearer token"),
    DROPBOX("dropbox", "Dropbox", "Reuses your signed-in Dropbox connection (auto-refreshing) or an optional Access Token"),
    ONEDRIVE("onedrive", "OneDrive", "Reuses your signed-in OneDrive connection (auto-refreshing) or an optional Bearer token"),
    NAS_WEBDAV("nas", "NAS WebDAV", "Syncs directly to your configured NAS WebDAV server"),
    CUSTOM_WEBDAV("webdav", "Custom WebDAV", "Nextcloud, ownCloud, Koofr, pCloud, or any WebDAV server");
}

data class ProviderSyncResult(
    val provider: SyncProvider,
    val ok: Boolean,
    val detail: String,
)

/** Pure, JVM-testable URL, path, and JSON builders for cloud sync providers. */
object CloudSyncHelpers {
    fun normalizeRemoteFilePath(raw: String, defaultFileName: String = RulesMarkdownSync.FILE_NAME): String {
        val cleaned = raw.trim().replace('\\', '/')
        if (cleaned.isEmpty() || cleaned == "/") return "/Sorted/$defaultFileName"
        val collapsed = "/" + cleaned.split('/').filter { it.isNotEmpty() }.joinToString("/")
        return if (cleaned.endsWith("/") || !collapsed.substringAfterLast('/').contains('.')) {
            "${collapsed.trimEnd('/')}/$defaultFileName"
        } else {
            collapsed
        }
    }

    fun encodePathSegments(path: String): String =
        path.trim('/').split('/').filter { it.isNotEmpty() }.joinToString("/") { seg ->
            URLEncoder.encode(seg, "UTF-8").replace("+", "%20")
        }

    fun dropboxUploadArgHeader(remotePath: String): String {
        val norm = normalizeRemoteFilePath(remotePath)
        val escaped = escapeJson(norm)
        return """{"path":"$escaped","mode":"overwrite","autorename":false,"mute":true}"""
    }

    fun dropboxDownloadArgHeader(remotePath: String): String {
        val norm = normalizeRemoteFilePath(remotePath)
        val escaped = escapeJson(norm)
        return """{"path":"$escaped"}"""
    }

    fun oneDriveContentUrl(remotePath: String): String {
        val encoded = encodePathSegments(normalizeRemoteFilePath(remotePath))
        return "https://graph.microsoft.com/v1.0/me/drive/root:/$encoded:/content"
    }

    fun googleDriveSearchQuery(fileName: String = RulesMarkdownSync.FILE_NAME, folderId: String = ""): String {
        val safeName = fileName.replace("'", "\\'")
        val base = "name = '$safeName' and trashed = false"
        val cleanFolder = folderId.trim().replace("'", "")
        return if (cleanFolder.isNotEmpty()) "$base and '$cleanFolder' in parents" else "$base and 'root' in parents"
    }

    fun customWebDavFileUrl(baseUrl: String, remotePath: String): String {
        val cleanBase = baseUrl.trim().trimEnd('/')
        val encoded = encodePathSegments(normalizeRemoteFilePath(remotePath))
        return "$cleanBase/$encoded"
    }

    fun summarizeResults(results: List<ProviderSyncResult>, ruleCount: Int): String {
        if (results.isEmpty()) return "Saved local workspace ($ruleCount rules)"
        val okList = results.filter { it.ok }
        val failList = results.filterNot { it.ok }
        return when {
            failList.isEmpty() -> "Synced $ruleCount rules to ${okList.joinToString(", ") { it.provider.label }}"
            okList.isEmpty() -> "Sync failed: ${failList.joinToString("; ") { "${it.provider.label}: ${it.detail}" }}"
            else -> "Synced ${okList.size}/${results.size} (${okList.joinToString(", ") { it.provider.label }}); failed: ${failList.joinToString("; ") { "${it.provider.label}: ${it.detail}" }}"
        }
    }

    private fun escapeJson(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"").map { if (it.code in 32..126) it.toString() else "\\u%04x".format(it.code) }.joinToString("")
}

/**
 * Multi-provider rules Markdown sync coordinator.
 * Supports SAF/Local, Google Drive (REST v3), Dropbox (API v2), OneDrive (Graph API),
 * NAS WebDAV (reusing NasClient), and Custom WebDAV (Nextcloud/ownCloud/Koofr/pCloud).
 * Credentials live only in Android Keystore via Prefs and are never logged.
 */
class CloudSyncManager(
    private val ctx: Context,
    private val prefs: Prefs,
    private val nas: NasClient,
    private val connections: ConnectionManager? = null,
) {
    private val http = OkHttpClient.Builder().driveRouting()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .build()

    fun linkedConnectionName(provider: SyncProvider): String? {
        val proto = when (provider) {
            SyncProvider.GOOGLE_DRIVE -> RemoteProtocol.GDRIVE
            SyncProvider.DROPBOX -> RemoteProtocol.DROPBOX
            SyncProvider.ONEDRIVE -> RemoteProtocol.ONEDRIVE
            else -> return null
        }
        return connections?.firstConnectionOf(proto)?.name
    }

    private suspend fun resolveCloudToken(provider: SyncProvider, manualToken: String): String {
        val proto = when (provider) {
            SyncProvider.GOOGLE_DRIVE -> RemoteProtocol.GDRIVE
            SyncProvider.DROPBOX -> RemoteProtocol.DROPBOX
            SyncProvider.ONEDRIVE -> RemoteProtocol.ONEDRIVE
            else -> null
        }
        if (proto != null && connections != null) {
        try { connections.freshAccessToken(proto)?.let { return it.second } } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException || manualToken.isBlank()) throw e }
        }
        return manualToken.trim()
    }

    fun isProviderEnabled(provider: SyncProvider): Boolean = when (provider) {
        SyncProvider.SAF -> prefs.safSyncEnabled && prefs.syncTreeUri.isNotBlank()
        SyncProvider.GOOGLE_DRIVE -> prefs.gdriveSyncEnabled && (linkedConnectionName(provider) != null || prefs.gdriveAccessToken.isNotBlank())
        SyncProvider.DROPBOX -> prefs.dropboxSyncEnabled && (linkedConnectionName(provider) != null || prefs.dropboxAccessToken.isNotBlank())
        SyncProvider.ONEDRIVE -> prefs.onedriveSyncEnabled && (linkedConnectionName(provider) != null || prefs.onedriveAccessToken.isNotBlank())
        SyncProvider.NAS_WEBDAV -> prefs.nasSyncEnabled && prefs.nasConfigured
        SyncProvider.CUSTOM_WEBDAV -> prefs.customWebDavSyncEnabled && prefs.customWebDavUrl.isNotBlank()
    }

    fun enabledProviders(): List<SyncProvider> = SyncProvider.entries.filter { isProviderEnabled(it) }

    suspend fun testProvider(provider: SyncProvider): ProviderSyncResult = withContext(Dispatchers.IO) {
        try {
            when (provider) {
                SyncProvider.SAF -> testSaf()
                SyncProvider.GOOGLE_DRIVE -> testGoogleDrive()
                SyncProvider.DROPBOX -> testDropbox()
                SyncProvider.ONEDRIVE -> testOneDrive()
                SyncProvider.NAS_WEBDAV -> testNas()
                SyncProvider.CUSTOM_WEBDAV -> testCustomWebDav()
            }
        } catch (e: Exception) {
            AppLog.e("CloudSync", "${provider.label} test failed: ${e.message}")
            ProviderSyncResult(provider, false, e.message ?: e.javaClass.simpleName)
        }
    }

    suspend fun pushAllEnabled(
        rules: List<SortRuleEntity>,
        configs: List<FolderSortConfigEntity>,
    ): String = withContext(Dispatchers.IO) {
        val markdown = RulesMarkdownSync.render(rules, configs)
        val safUri = if (prefs.safSyncEnabled) prefs.syncTreeUri else ""
        val localAndSaf = RulesMarkdownSync.writeWorkspace(ctx, safUri, rules, configs)

        val results = mutableListOf<ProviderSyncResult>()
        if (safUri.isNotBlank()) {
            results += ProviderSyncResult(SyncProvider.SAF, localAndSaf.ok, localAndSaf.message)
        }

        val remoteProviders = listOf(
            SyncProvider.GOOGLE_DRIVE,
            SyncProvider.DROPBOX,
            SyncProvider.ONEDRIVE,
            SyncProvider.NAS_WEBDAV,
            SyncProvider.CUSTOM_WEBDAV,
        ).filter { isProviderEnabled(it) }

        for (provider in remoteProviders) {
            val res = try {
                when (provider) {
                    SyncProvider.GOOGLE_DRIVE -> pushGoogleDrive(markdown)
                    SyncProvider.DROPBOX -> pushDropbox(markdown)
                    SyncProvider.ONEDRIVE -> pushOneDrive(markdown)
                    SyncProvider.NAS_WEBDAV -> pushNas(markdown)
                    SyncProvider.CUSTOM_WEBDAV -> pushCustomWebDav(markdown)
                    SyncProvider.SAF -> ProviderSyncResult(provider, true, "Handled")
                }
            } catch (e: Exception) {
                AppLog.e("CloudSync", "Push to ${provider.label} failed: ${e.message}")
                ProviderSyncResult(provider, false, e.message ?: e.javaClass.simpleName)
            }
            results += res
        }

        val summary = CloudSyncHelpers.summarizeResults(results, rules.size)
        AppLog.i("CloudSync", summary)
        summary
    }

    suspend fun pullFromProvider(provider: SyncProvider): Pair<String, RulesMarkdownSync.ParsedWorkspace?> =
        withContext(Dispatchers.IO) {
            try {
                if (provider == SyncProvider.SAF) {
                    val parsed = RulesMarkdownSync.readFromSaf(ctx, prefs.syncTreeUri)
                        ?: return@withContext ("No ${RulesMarkdownSync.FILE_NAME} found in SAF folder" to null)
                    return@withContext ("Pulled from SAF" to parsed)
                }
                val text = when (provider) {
                    SyncProvider.GOOGLE_DRIVE -> pullGoogleDrive()
                    SyncProvider.DROPBOX -> pullDropbox()
                    SyncProvider.ONEDRIVE -> pullOneDrive()
                    SyncProvider.NAS_WEBDAV -> pullNas()
                    SyncProvider.CUSTOM_WEBDAV -> pullCustomWebDav()
                    SyncProvider.SAF -> null
                } ?: return@withContext ("No ${RulesMarkdownSync.FILE_NAME} found on ${provider.label}" to null)
                val parsed = RulesMarkdownSync.parse(text)
                "Pulled from ${provider.label}" to parsed
            } catch (e: Exception) {
                AppLog.e("CloudSync", "Pull from ${provider.label} failed: ${e.message}")
                "${provider.label} pull failed: ${e.message}" to null
            }
        }

    // --- SAF
    private fun testSaf(): ProviderSyncResult {
        if (prefs.syncTreeUri.isBlank()) return ProviderSyncResult(SyncProvider.SAF, false, "No SAF folder selected")
        val tree = DocumentFile.fromTreeUri(ctx, Uri.parse(prefs.syncTreeUri))
            ?: return ProviderSyncResult(SyncProvider.SAF, false, "SAF folder unavailable")
        return if (tree.exists() && tree.canWrite()) {
            ProviderSyncResult(SyncProvider.SAF, true, "Writable (${tree.name ?: prefs.syncTreeLabel})")
        } else {
            ProviderSyncResult(SyncProvider.SAF, false, "Folder is not writable")
        }
    }

    // --- Google Drive REST API v3
    private suspend fun testGoogleDrive(): ProviderSyncResult {
        val token = resolveCloudToken(SyncProvider.GOOGLE_DRIVE, prefs.gdriveAccessToken)
        if (token.isBlank()) return ProviderSyncResult(SyncProvider.GOOGLE_DRIVE, false, "Sign in under Connections above or paste an OAuth token")
        val req = Request.Builder()
            .url("https://www.googleapis.com/drive/v3/about?fields=user(displayName,emailAddress)")
            .header("Authorization", "Bearer $token")
            .get()
            .build()
        http.newCall(req).execute().use { res ->
            val body = res.body?.string().orEmpty()
            if (!res.isSuccessful) return ProviderSyncResult(SyncProvider.GOOGLE_DRIVE, false, "HTTP ${res.code}")
            val user = runCatching { JSONObject(body).optJSONObject("user") }.getOrNull()
            val who = user?.optString("emailAddress").orEmpty().ifBlank { user?.optString("displayName").orEmpty() }
            return ProviderSyncResult(SyncProvider.GOOGLE_DRIVE, true, if (who.isNotBlank()) "Connected ($who)" else "Connected")
        }
    }

    private fun findGoogleDriveFileId(token: String, folderId: String): String? {
        val q = URLEncoder.encode(CloudSyncHelpers.googleDriveSearchQuery(RulesMarkdownSync.FILE_NAME, folderId), "UTF-8")
        val req = Request.Builder()
            .url("https://www.googleapis.com/drive/v3/files?q=$q&fields=files(id,name)&pageSize=1")
            .header("Authorization", "Bearer $token")
            .get()
            .build()
        http.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw IOException("Drive search HTTP ${res.code}")
            val arr = JSONObject(res.body?.string().orEmpty()).optJSONArray("files") ?: return null
            if (arr.length() == 0) return null
            return arr.getJSONObject(0).optString("id").takeIf { it.isNotBlank() }
        }
    }

    private suspend fun pushGoogleDrive(markdown: String): ProviderSyncResult {
        val token = resolveCloudToken(SyncProvider.GOOGLE_DRIVE, prefs.gdriveAccessToken)
        if (token.isBlank()) return ProviderSyncResult(SyncProvider.GOOGLE_DRIVE, false, "Sign in under Connections or set token")
        val folderId = prefs.gdriveFolderId.trim()
        val existingId = findGoogleDriveFileId(token, folderId)
        val mdType = "text/markdown; charset=utf-8".toMediaType()
        if (existingId != null) {
            val req = Request.Builder()
                .url("https://www.googleapis.com/upload/drive/v3/files/$existingId?uploadType=media")
                .header("Authorization", "Bearer $token")
                .patch(markdown.toRequestBody(mdType))
                .build()
            http.newCall(req).execute().use { res ->
                if (!res.isSuccessful) return ProviderSyncResult(SyncProvider.GOOGLE_DRIVE, false, "HTTP ${res.code}")
            }
            return ProviderSyncResult(SyncProvider.GOOGLE_DRIVE, true, "Updated")
        } else {
            val boundary = "sorted_sync_boundary_${System.currentTimeMillis()}"
            val meta = JSONObject().apply {
                put("name", RulesMarkdownSync.FILE_NAME)
                put("mimeType", "text/markdown")
                if (folderId.isNotEmpty()) put("parents", org.json.JSONArray().put(folderId))
            }
            val multipart = buildString {
                append("--$boundary\r\n")
                append("Content-Type: application/json; charset=UTF-8\r\n\r\n")
                append(meta.toString()).append("\r\n")
                append("--$boundary\r\n")
                append("Content-Type: text/markdown; charset=UTF-8\r\n\r\n")
                append(markdown).append("\r\n")
                append("--$boundary--")
            }
            val req = Request.Builder()
                .url("https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart")
                .header("Authorization", "Bearer $token")
                .post(multipart.toRequestBody("multipart/related; boundary=$boundary".toMediaType()))
                .build()
            http.newCall(req).execute().use { res ->
                if (!res.isSuccessful) return ProviderSyncResult(SyncProvider.GOOGLE_DRIVE, false, "HTTP ${res.code}")
            }
            return ProviderSyncResult(SyncProvider.GOOGLE_DRIVE, true, "Created")
        }
    }

    private suspend fun pullGoogleDrive(): String? {
        val token = resolveCloudToken(SyncProvider.GOOGLE_DRIVE, prefs.gdriveAccessToken)
        if (token.isBlank()) throw IOException("Sign in to Google Drive under Connections or paste a token")
        val fileId = findGoogleDriveFileId(token, prefs.gdriveFolderId) ?: return null
        val req = Request.Builder()
            .url("https://www.googleapis.com/drive/v3/files/$fileId?alt=media")
            .header("Authorization", "Bearer $token")
            .get()
            .build()
        http.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw IOException("HTTP ${res.code}")
            return res.body?.string()
        }
    }

    // --- Dropbox API v2
    private suspend fun testDropbox(): ProviderSyncResult {
        val token = resolveCloudToken(SyncProvider.DROPBOX, prefs.dropboxAccessToken)
        if (token.isBlank()) return ProviderSyncResult(SyncProvider.DROPBOX, false, "Sign in under Connections above or paste an Access Token")
        val req = Request.Builder()
            .url("https://api.dropboxapi.com/2/users/get_current_account")
            .header("Authorization", "Bearer $token")
            .post(ByteArray(0).toRequestBody(null))
            .build()
        http.newCall(req).execute().use { res ->
            val body = res.body?.string().orEmpty()
            if (!res.isSuccessful) return ProviderSyncResult(SyncProvider.DROPBOX, false, "HTTP ${res.code}")
            val json = runCatching { JSONObject(body) }.getOrNull()
            val who = json?.optString("email").orEmpty()
                .ifBlank { json?.optJSONObject("name")?.optString("display_name").orEmpty() }
            return ProviderSyncResult(SyncProvider.DROPBOX, true, if (who.isNotBlank()) "Connected ($who)" else "Connected")
        }
    }

    private suspend fun pushDropbox(markdown: String): ProviderSyncResult {
        val token = resolveCloudToken(SyncProvider.DROPBOX, prefs.dropboxAccessToken)
        if (token.isBlank()) return ProviderSyncResult(SyncProvider.DROPBOX, false, "Sign in under Connections or set token")
        val req = Request.Builder()
            .url("https://content.dropboxapi.com/2/files/upload")
            .header("Authorization", "Bearer $token")
            .header("Dropbox-API-Arg", CloudSyncHelpers.dropboxUploadArgHeader(prefs.dropboxRemotePath))
            .post(markdown.toByteArray(Charsets.UTF_8).toRequestBody("application/octet-stream".toMediaType()))
            .build()
        http.newCall(req).execute().use { res ->
            if (!res.isSuccessful) return ProviderSyncResult(SyncProvider.DROPBOX, false, "HTTP ${res.code}")
            return ProviderSyncResult(SyncProvider.DROPBOX, true, "Uploaded")
        }
    }

    private suspend fun pullDropbox(): String? {
        val token = resolveCloudToken(SyncProvider.DROPBOX, prefs.dropboxAccessToken)
        if (token.isBlank()) throw IOException("Sign in to Dropbox under Connections or paste a token")
        val req = Request.Builder()
            .url("https://content.dropboxapi.com/2/files/download")
            .header("Authorization", "Bearer $token")
            .header("Dropbox-API-Arg", CloudSyncHelpers.dropboxDownloadArgHeader(prefs.dropboxRemotePath))
            .post(ByteArray(0).toRequestBody(null))
            .build()
        http.newCall(req).execute().use { res ->
            if (res.code == 409) return null // path/not_found
            if (!res.isSuccessful) throw IOException("HTTP ${res.code}")
            return res.body?.string()
        }
    }

    // --- OneDrive (Microsoft Graph API)
    private suspend fun testOneDrive(): ProviderSyncResult {
        val token = resolveCloudToken(SyncProvider.ONEDRIVE, prefs.onedriveAccessToken)
        if (token.isBlank()) return ProviderSyncResult(SyncProvider.ONEDRIVE, false, "Sign in under Connections above or paste a Bearer token")
        val req = Request.Builder()
            .url("https://graph.microsoft.com/v1.0/me/drive?\$select=driveType,owner")
            .header("Authorization", "Bearer $token")
            .get()
            .build()
        http.newCall(req).execute().use { res ->
            val body = res.body?.string().orEmpty()
            if (!res.isSuccessful) return ProviderSyncResult(SyncProvider.ONEDRIVE, false, "HTTP ${res.code}")
            val json = runCatching { JSONObject(body) }.getOrNull()
            val owner = json?.optJSONObject("owner")?.optJSONObject("user")?.optString("displayName").orEmpty()
            return ProviderSyncResult(SyncProvider.ONEDRIVE, true, if (owner.isNotBlank()) "Connected ($owner)" else "Connected")
        }
    }

    private suspend fun pushOneDrive(markdown: String): ProviderSyncResult {
        val token = resolveCloudToken(SyncProvider.ONEDRIVE, prefs.onedriveAccessToken)
        if (token.isBlank()) return ProviderSyncResult(SyncProvider.ONEDRIVE, false, "Sign in under Connections or set token")
        val url = CloudSyncHelpers.oneDriveContentUrl(prefs.onedriveRemotePath)
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .put(markdown.toByteArray(Charsets.UTF_8).toRequestBody("text/plain; charset=utf-8".toMediaType()))
            .build()
        http.newCall(req).execute().use { res ->
            if (!res.isSuccessful) return ProviderSyncResult(SyncProvider.ONEDRIVE, false, "HTTP ${res.code}")
            return ProviderSyncResult(SyncProvider.ONEDRIVE, true, "Uploaded")
        }
    }

    private suspend fun pullOneDrive(): String? {
        val token = resolveCloudToken(SyncProvider.ONEDRIVE, prefs.onedriveAccessToken)
        if (token.isBlank()) throw IOException("Sign in to OneDrive under Connections or paste a token")
        val url = CloudSyncHelpers.oneDriveContentUrl(prefs.onedriveRemotePath)
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .get()
            .build()
        http.newCall(req).execute().use { res ->
            if (res.code == 404) return null
            if (!res.isSuccessful) throw IOException("HTTP ${res.code}")
            return res.body?.string()
        }
    }

    // --- NAS WebDAV (reusing existing NasClient)
    private suspend fun testNas(): ProviderSyncResult {
        if (!prefs.nasConfigured) return ProviderSyncResult(SyncProvider.NAS_WEBDAV, false, "Configure NAS above first")
        return when (val link = nas.testConnection()) {
            is NasLink.Up -> ProviderSyncResult(SyncProvider.NAS_WEBDAV, true, "Connected via ${link.via}")
            is NasLink.Down -> ProviderSyncResult(SyncProvider.NAS_WEBDAV, false, link.reason)
            else -> ProviderSyncResult(SyncProvider.NAS_WEBDAV, false, "Unknown status")
        }
    }

    private suspend fun pushNas(markdown: String): ProviderSyncResult {
        if (!prefs.nasConfigured) return ProviderSyncResult(SyncProvider.NAS_WEBDAV, false, "NAS not configured")
        val remote = CloudSyncHelpers.normalizeRemoteFilePath(prefs.nasSyncPath)
        val parentDir = FilePaths.parent(remote)
        if (parentDir != "/") nas.mkdirs(parentDir)
        val bytes = markdown.toByteArray(Charsets.UTF_8)
        nas.upload(remote, bytes.size.toLong(), "text/markdown") { bytes.inputStream() }
        return ProviderSyncResult(SyncProvider.NAS_WEBDAV, true, "Uploaded to $remote")
    }

    private suspend fun pullNas(): String? {
        if (!prefs.nasConfigured) throw IOException("NAS not configured")
        val remote = CloudSyncHelpers.normalizeRemoteFilePath(prefs.nasSyncPath)
        if (!nas.exists(remote)) return null
        nas.download(remote).use { res ->
            return res.body?.string()
        }
    }

    // --- Custom WebDAV (Nextcloud, ownCloud, Koofr, pCloud, etc.)
    private fun customWebDavAuth(): String? {
        val u = prefs.customWebDavUser
        val p = prefs.customWebDavPassword
        return if (u.isNotBlank()) Credentials.basic(u, p) else null
    }

    private fun testCustomWebDav(): ProviderSyncResult {
        val base = prefs.customWebDavUrl
        if (base.isBlank()) return ProviderSyncResult(SyncProvider.CUSTOM_WEBDAV, false, "WebDAV URL not set")
        val b = Request.Builder()
            .url(base)
            .header("Depth", "0")
            .method("PROPFIND", ByteArray(0).toRequestBody(null))
        customWebDavAuth()?.let { b.header("Authorization", it) }
        http.newCall(b.build()).execute().use { res ->
            if (res.isSuccessful || res.code == 207) {
                return ProviderSyncResult(SyncProvider.CUSTOM_WEBDAV, true, "Connected (HTTP ${res.code})")
            }
            return ProviderSyncResult(SyncProvider.CUSTOM_WEBDAV, false, "HTTP ${res.code}")
        }
    }

    private fun pushCustomWebDav(markdown: String): ProviderSyncResult {
        val base = prefs.customWebDavUrl
        if (base.isBlank()) return ProviderSyncResult(SyncProvider.CUSTOM_WEBDAV, false, "WebDAV URL not set")
        val auth = customWebDavAuth()
        val remote = CloudSyncHelpers.normalizeRemoteFilePath(prefs.customWebDavPath)
        // Best-effort MKCOL for parent directory
        val parent = FilePaths.parent(remote)
        if (parent != "/") {
            val mkUrl = "$base/${CloudSyncHelpers.encodePathSegments(parent)}"
            val mk = Request.Builder().url(mkUrl).method("MKCOL", ByteArray(0).toRequestBody(null))
            auth?.let { mk.header("Authorization", it) }
            runCatching { http.newCall(mk.build()).execute().close() }
        }
        val url = CloudSyncHelpers.customWebDavFileUrl(base, remote)
        val req = Request.Builder()
            .url(url)
            .put(markdown.toByteArray(Charsets.UTF_8).toRequestBody("text/markdown; charset=utf-8".toMediaType()))
        auth?.let { req.header("Authorization", it) }
        http.newCall(req.build()).execute().use { res ->
            if (!res.isSuccessful) return ProviderSyncResult(SyncProvider.CUSTOM_WEBDAV, false, "HTTP ${res.code}")
            return ProviderSyncResult(SyncProvider.CUSTOM_WEBDAV, true, "Uploaded")
        }
    }

    private fun pullCustomWebDav(): String? {
        val base = prefs.customWebDavUrl
        if (base.isBlank()) throw IOException("WebDAV URL not set")
        val url = CloudSyncHelpers.customWebDavFileUrl(base, prefs.customWebDavPath)
        val req = Request.Builder().url(url).get()
        customWebDavAuth()?.let { req.header("Authorization", it) }
        http.newCall(req.build()).execute().use { res ->
            if (res.code == 404) return null
            if (!res.isSuccessful) throw IOException("HTTP ${res.code}")
            return res.body?.string()
        }
    }
}
