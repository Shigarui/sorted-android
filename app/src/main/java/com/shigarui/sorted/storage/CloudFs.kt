package com.shigarui.sorted.storage

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import okio.source
import org.json.JSONArray
import org.json.JSONObject
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.URLEncoder
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

private val JSON = "application/json; charset=utf-8".toMediaType()
private val OCTET = "application/octet-stream".toMediaType()

/** Pure helpers shared by the cloud clients (unit-tested on the JVM). */
object CloudPaths {
    /** Dropbox wants "" for the root and "/a/b" otherwise. */
    fun dropbox(path: String): String = RemotePaths.normalize(path).let { if (it == "/") "" else it }

    /** JSON for the `Dropbox-API-Arg` header: HTTP headers must be ASCII, so escape everything else as \uXXXX. */
    fun dropboxArg(fields: Map<String, Any>): String {
        val sb = StringBuilder("{")
        fields.entries.forEachIndexed { i, (k, v) ->
            if (i > 0) sb.append(',')
            sb.append('"').append(k).append("\":")
            when (v) {
                is String -> {
                    sb.append('"')
                    for (ch in v) {
                        when {
                            ch == '"' -> sb.append("\\\"")
                            ch == '\\' -> sb.append("\\\\")
                            ch.code < 0x20 || ch.code > 0x7e -> sb.append(String.format("\\u%04x", ch.code))
                            else -> sb.append(ch)
                        }
                    }
                    sb.append('"')
                }
                else -> sb.append(v.toString())
            }
        }
        return sb.append('}').toString()
    }

    /** Microsoft Graph path-addressing: `/me/drive/root:/a%20b/c.txt:` (root is `/me/drive/root`). */
    fun graphItem(path: String): String {
        val n = RemotePaths.normalize(path)
        if (n == "/") return "https://graph.microsoft.com/v1.0/me/drive/root"
        val enc = FilePaths.segments(n).joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
        return "https://graph.microsoft.com/v1.0/me/drive/root:/$enc:"
    }

    /** Escapes a name for a Drive `q=` query string literal. */
    fun driveQueryLiteral(name: String): String = "'" + name.replace("\\", "\\\\").replace("'", "\\'") + "'"

    /** Google Docs/Sheets/Slides/Drawings can't be downloaded as-is; they're exported to these. */
    fun driveExport(mime: String): Pair<String, String>? = when (mime) {
        "application/vnd.google-apps.document" -> "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "application/vnd.google-apps.spreadsheet" -> "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        "application/vnd.google-apps.presentation" -> "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        "application/vnd.google-apps.drawing" -> "pdf" to "application/pdf"
        else -> null
    }

    /** Display/path segment name for a Google Drive item (avoids '/' and adds export ext for Docs/Sheets/Slides/Drawings). */
    fun driveDisplayName(rawName: String, mime: String, fallbackId: String = "item"): String {
        var name = rawName.replace('/', '_').trim().ifEmpty { fallbackId }
        if (name == "." || name == "..") name = fallbackId
        driveExport(mime)?.let { (ext, _) -> if (!name.endsWith(".$ext", true)) name = "$name.$ext" }
        return name
    }

    /**
     * Google Drive is ID-based and allows multiple siblings in the same folder to share a name
     * (e.g. two "Books" folders, or a Google Doc whose exported name collides with a regular file).
     * Assigns deterministic, collision-free names within one folder so every item gets its own
     * virtual path and cache entry:
     * - Pass 1 reserves every distinct base name (preferring folders, then lowest Drive ID).
     * - Pass 2 assigns remaining duplicates the next free `name (1)` / `name (2)` suffix.
     */
    fun disambiguateDriveNames(entries: List<DriveNameInput>): Map<String, String> {
        if (entries.isEmpty()) return emptyMap()
        val withBase = entries.map { it to driveDisplayName(it.rawName, it.mime, it.id) }
        val groups = withBase.groupBy({ it.second }, { it.first })
        val used = HashSet<String>(entries.size * 2)
        val result = LinkedHashMap<String, String>(entries.size)
        val duplicates = mutableListOf<Pair<DriveNameInput, String>>()

        for ((base, group) in groups) {
            val ordered = if (group.size == 1) group else group.sortedWith(compareBy<DriveNameInput>({ !it.isDir }, { it.id }))
            result[ordered.first().id] = base
            used += base
            for (i in 1 until ordered.size) {
                duplicates += ordered[i] to base
            }
        }
        for ((entry, base) in duplicates) {
            val unique = FilePaths.nextAvailableName(base) { it in used }
            used += unique
            result[entry.id] = unique
        }
        return result
    }

    fun parseIso(s: String?): Long = if (s.isNullOrBlank()) 0L else runCatching { Instant.parse(s).toEpochMilli() }.getOrDefault(0L)
}

data class DriveNameInput(val id: String, val rawName: String, val mime: String, val isDir: Boolean)

/** Streams a body of known (or unknown, -1) length with progress. Sent once. */
private class StreamBody(
    private val input: InputStream,
    private val length: Long,
    private val type: MediaType = OCTET,
    private val onBytes: ((Long) -> Unit)?,
    private val startAt: Long = 0L,
) : RequestBody() {
    override fun contentType() = type
    override fun contentLength() = length
    override fun isOneShot() = true
    override fun writeTo(sink: BufferedSink) {
        var sent = 0L
        val buf = okio.Buffer()
        val src = input.source()
        while (length < 0 || sent < length) {
            val want = if (length < 0) 128 * 1024L else minOf(128 * 1024L, length - sent)
            val n = src.read(buf, want)
            if (n == -1L) break
            sink.write(buf, n)
            sent += n
            onBytes?.invoke(startAt + sent)
        }
    }
}

private class ClosingStream(inner: InputStream, private val res: Response) : FilterInputStream(inner) {
    override fun close() {
        try { super.close() } finally { res.close() }
    }
}

/** Shared request plumbing: bearer token, one retry on 401 with a fresh token, readable errors. */
private abstract class CloudBase(protected val tokens: TokenSource, private val service: String) {
    protected suspend fun call(build: (Request.Builder) -> Request.Builder, what: String, allow404: Boolean = false): Response? =
        withContext(Dispatchers.IO) {
            for (attempt in 0..1) {
                val req = build(Request.Builder()).header("Authorization", "Bearer ${tokens.get()}").build()
                // Cancel aborts the request at once, even while waiting for the service to answer.
                val call = CloudHttp.client.newCall(req)
                // Bound all route attempts for one metadata page, never a file transfer.
                if (req.url.host == DRIVE_HOST && req.method == "GET" && req.url.encodedPath == "/drive/v3/files") {
                    call.timeout().timeout(30, java.util.concurrent.TimeUnit.SECONDS)
                }
                val res = call.executeCancellable()
                if (res.code == 401 && attempt == 0) {
                    res.close()
                    tokens.invalidate()
                    continue
                }
                if (res.isSuccessful) return@withContext res
                val body = res.body?.string().orEmpty()
                res.close()
                if (res.code == 404 && allow404) return@withContext null
                if (res.code == 409 && allow404 && body.contains("not_found")) return@withContext null
                throw IOException("$what: ${explain(res.code, body)}")
            }
            throw IOException("$what: $service refused the sign-in (sign in again in Settings → Connections)")
        }

    protected suspend fun json(build: (Request.Builder) -> Request.Builder, what: String, allow404: Boolean = false): JSONObject? =
        call(build, what, allow404)?.use { JSONObject(it.body!!.string()) }

    private fun explain(code: Int, body: String): String {
        val msg = runCatching {
            val o = JSONObject(body)
            o.optString("error_summary").ifEmpty {
                o.optJSONObject("error")?.let { e -> e.optString("message").ifEmpty { e.optString("code") } } ?: o.optString("error")
            }
        }.getOrDefault("").trim().trimEnd('/', '.')
        val plain = when (code) {
            403 -> "permission denied"
            404 -> "not found"
            409 -> "conflict"
            429 -> "too many requests, try again in a minute"
            507 -> "$service storage is full"
            else -> "HTTP $code"
        }
        return if (msg.isEmpty()) plain else "$plain ($msg)"
    }
}

internal object CloudQuota {
    private fun JSONObject.bytes(key: String) = optLong(key, -1L).takeIf { it >= 0 }

    fun dropbox(response: JSONObject): StorageQuota? {
        val allocation = response.optJSONObject("allocation") ?: return null
        val account = if (allocation.optString(".tag") == "team") allocation else response
        return StorageQuota(account.bytes("used") ?: return null, allocation.bytes("allocated"))
    }

    fun oneDrive(quota: JSONObject) =
        quota.bytes("used")?.let { StorageQuota(it, quota.bytes("total"), quota.bytes("deleted")) }

    fun google(quota: JSONObject) =
        quota.bytes("usage")?.let { StorageQuota(it, quota.bytes("limit"), quota.bytes("usageInDriveTrash")) }
}

// ---------------------------------------------------------------------------------------------- Dropbox

class DropboxFs(tokens: TokenSource) : RemoteFs {
    private val api = object : CloudBase(tokens, "Dropbox") {
        suspend fun space() = json({ it.url("https://api.dropboxapi.com/2/users/get_space_usage").post(CloudHttp.EMPTY) }, "Check space")

        suspend fun rpc(endpoint: String, args: JSONObject, what: String, allow404: Boolean = false) =
            json({ it.url("https://api.dropboxapi.com/2/$endpoint").post(args.toString().toRequestBody(JSON)) }, what, allow404)

        suspend fun content(endpoint: String, arg: String, body: RequestBody, what: String): Response =
            call({ it.url("https://content.dropboxapi.com/2/$endpoint").header("Dropbox-API-Arg", arg).post(body) }, what)!!
    }

    override suspend fun quota(rootPath: String) = api.space()?.let(CloudQuota::dropbox)

    private fun item(o: JSONObject): RemoteItem {
        val isDir = o.optString(".tag") == "folder"
        return RemoteItem(
            name = o.getString("name"),
            path = RemotePaths.normalize(o.optString("path_display", o.optString("path_lower"))),
            isDir = isDir,
            size = if (isDir) 0L else o.optLong("size"),
            modifiedMs = CloudPaths.parseIso(o.optString("server_modified")),
        )
    }

    override suspend fun list(dir: String): List<RemoteItem> {
        val out = mutableListOf<RemoteItem>()
        var page = api.rpc("files/list_folder", JSONObject().put("path", CloudPaths.dropbox(dir)).put("limit", 2000), "List $dir")!!
        while (true) {
            val arr = page.getJSONArray("entries")
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                if (o.optString(".tag") != "deleted") out += item(o)
            }
            if (!page.optBoolean("has_more")) break
            page = api.rpc("files/list_folder/continue", JSONObject().put("cursor", page.getString("cursor")), "List $dir")!!
        }
        return out
    }

    override suspend fun stat(path: String): RemoteItem? {
        val p = CloudPaths.dropbox(path)
        if (p.isEmpty()) return RemoteItem("/", "/", true)
        return api.rpc("files/get_metadata", JSONObject().put("path", p), "Check ${FilePaths.name(path)}", allow404 = true)?.let(::item)
    }

    override suspend fun mkdir(path: String) {
        api.rpc("files/create_folder_v2", JSONObject().put("path", CloudPaths.dropbox(path)).put("autorename", false), "Create folder ${FilePaths.name(path)}")
    }

    /** Goes to Dropbox's deleted files (restorable from dropbox.com). */
    override suspend fun delete(path: String, isDir: Boolean) {
        api.rpc("files/delete_v2", JSONObject().put("path", CloudPaths.dropbox(path)), "Delete ${FilePaths.name(path)}")
    }

    override suspend fun rename(from: String, to: String) {
        api.rpc(
            "files/move_v2",
            JSONObject().put("from_path", CloudPaths.dropbox(from)).put("to_path", CloudPaths.dropbox(to)).put("autorename", false),
            "Rename ${FilePaths.name(from)}",
        )
    }

    override suspend fun openRead(path: String): InputStream {
        val res = api.content("files/download", CloudPaths.dropboxArg(mapOf("path" to CloudPaths.dropbox(path))), CloudHttp.EMPTY, "Download ${FilePaths.name(path)}")
        return ClosingStream(res.body!!.byteStream(), res)
    }

    override suspend fun write(path: String, size: Long, input: InputStream, onBytes: ((Long) -> Unit)?) {
        val p = CloudPaths.dropbox(path)
        val what = "Upload ${FilePaths.name(path)}"
        if (size in 0..SINGLE_MAX) {
            val arg = CloudPaths.dropboxArg(mapOf("path" to p, "mode" to "overwrite", "mute" to true))
            api.content("files/upload", arg, StreamBody(input, size, onBytes = onBytes), what).close()
            return
        }
        // Big or unknown size: upload session in 8 MB pieces.
        val chunk = ByteArray(CHUNK)
        var offset = 0L
        var n = readFully(input, chunk)
        val start = api.content("files/upload_session/start", "{\"close\":false}", chunk.toRequestBody(OCTET, 0, n), what)
        val session = start.use { JSONObject(it.body!!.string()).getString("session_id") }
        offset += n
        onBytes?.invoke(offset)
        while (true) {
            n = readFully(input, chunk)
            if (n < CHUNK) {
                val arg = "{\"cursor\":{\"session_id\":\"$session\",\"offset\":$offset}," +
                    "\"commit\":${CloudPaths.dropboxArg(mapOf("path" to p, "mode" to "overwrite", "mute" to true))}}"
                api.content("files/upload_session/finish", arg, chunk.toRequestBody(OCTET, 0, n), what).close()
                onBytes?.invoke(offset + n)
                return
            }
            val arg = "{\"cursor\":{\"session_id\":\"$session\",\"offset\":$offset},\"close\":false}"
            api.content("files/upload_session/append_v2", arg, chunk.toRequestBody(OCTET, 0, n), what).close()
            offset += n
            onBytes?.invoke(offset)
        }
    }

    override suspend fun test(rootPath: String): String {
        val n = list(rootPath).size
        return "Connected to Dropbox · $n item(s) in ${RemotePaths.normalize(rootPath)}"
    }

    override fun close() {}

    companion object {
        private const val SINGLE_MAX = 150L * 1024 * 1024
        private const val CHUNK = 8 * 1024 * 1024
    }
}

private fun readFully(input: InputStream, buf: ByteArray): Int {
    var total = 0
    while (total < buf.size) {
        val n = input.read(buf, total, buf.size - total)
        if (n < 0) break
        total += n
    }
    return total
}

// --------------------------------------------------------------------------------------------- OneDrive

/** OneDrive personal and OneDrive for work/school through Microsoft Graph, addressed by path. */
class OneDriveFs(tokens: TokenSource) : RemoteFs {
    private val api = object : CloudBase(tokens, "OneDrive") {
        suspend fun get(url: String, what: String, allow404: Boolean = false) = json({ it.url(url).get() }, what, allow404)
        suspend fun send(method: String, url: String, body: JSONObject?, what: String) =
            call({ it.url(url).method(method, body?.toString()?.toRequestBody(JSON)) }, what)!!
        suspend fun raw(build: (Request.Builder) -> Request.Builder, what: String) = call(build, what)!!
    }

    override suspend fun quota(rootPath: String) =
        api.get("https://graph.microsoft.com/v1.0/me/drive?\$select=quota", "Check space")?.optJSONObject("quota")?.let(CloudQuota::oneDrive)

    private val select = "\$select=name,size,folder,file,lastModifiedDateTime,parentReference"

    private fun item(parent: String, o: JSONObject): RemoteItem {
        val isDir = o.has("folder")
        val name = o.getString("name")
        return RemoteItem(name, FilePaths.join(RemotePaths.normalize(parent), name), isDir, if (isDir) 0L else o.optLong("size"), CloudPaths.parseIso(o.optString("lastModifiedDateTime")))
    }

    private fun childrenUrl(path: String): String {
        return "${CloudPaths.graphItem(path)}/children?$select&\$top=1000"
    }

    override suspend fun list(dir: String): List<RemoteItem> {
        val out = mutableListOf<RemoteItem>()
        var url: String? = childrenUrl(dir)
        while (url != null) {
            val page = api.get(url, "List $dir")!!
            val arr: JSONArray = page.getJSONArray("value")
            for (i in 0 until arr.length()) out += item(dir, arr.getJSONObject(i))
            url = page.optString("@odata.nextLink").ifEmpty { null }
        }
        return out
    }

    override suspend fun stat(path: String): RemoteItem? {
        val n = RemotePaths.normalize(path)
        if (n == "/") return RemoteItem("/", "/", true)
        return api.get("${CloudPaths.graphItem(n)}?$select", "Check ${FilePaths.name(n)}", allow404 = true)?.let { item(FilePaths.parent(n), it) }
    }

    override suspend fun mkdir(path: String) {
        val n = RemotePaths.normalize(path)
        val body = JSONObject().put("name", FilePaths.name(n)).put("folder", JSONObject())
            .put("@microsoft.graph.conflictBehavior", "fail")
        api.send("POST", "${CloudPaths.graphItem(FilePaths.parent(n))}/children", body, "Create folder ${FilePaths.name(n)}").close()
    }

    /** Goes to the OneDrive recycle bin. */
    override suspend fun delete(path: String, isDir: Boolean) {
        api.send("DELETE", CloudPaths.graphItem(path), null, "Delete ${FilePaths.name(path)}").close()
    }

    override suspend fun rename(from: String, to: String) {
        val t = RemotePaths.normalize(to)
        val parent = FilePaths.parent(t)
        val body = JSONObject().put("name", FilePaths.name(t))
            .put("parentReference", JSONObject().put("path", if (parent == "/") "/drive/root:" else "/drive/root:$parent"))
        api.send("PATCH", CloudPaths.graphItem(from), body, "Rename ${FilePaths.name(from)}").close()
    }

    override suspend fun openRead(path: String): InputStream {
        // Graph answers with a redirect to a pre-signed download URL; OkHttp follows it and drops the token.
        val res = api.raw({ it.url("${CloudPaths.graphItem(path)}/content").get() }, "Download ${FilePaths.name(path)}")
        return ClosingStream(res.body!!.byteStream(), res)
    }

    override suspend fun write(path: String, size: Long, input: InputStream, onBytes: ((Long) -> Unit)?) {
        val what = "Upload ${FilePaths.name(path)}"
        if (size in 0..SMALL_MAX) {
            api.raw({ it.url("${CloudPaths.graphItem(path)}/content").put(StreamBody(input, size, onBytes = onBytes)) }, what).close()
            return
        }
        if (size < 0) throw IOException("$what: size unknown")
        val session = api.send(
            "POST", "${CloudPaths.graphItem(path)}/createUploadSession",
            JSONObject().put("item", JSONObject().put("@microsoft.graph.conflictBehavior", "replace")), what,
        ).use { JSONObject(it.body!!.string()).getString("uploadUrl") }
        // OneDrive only creates the file when the last piece arrives; a cancelled or failed session is deleted
        // so the uploaded pieces don't linger on the account.
        try {
            val chunk = ByteArray(CHUNK)
            var offset = 0L
            while (offset < size) {
                val n = readFully(input, chunk)
                if (n <= 0) throw IOException("$what: source ended early")
                val end = offset + n - 1
                // The upload URL is pre-authorized: no bearer token on these requests.
                val req = Request.Builder().url(session.toHttpUrl())
                    .header("Content-Range", "bytes $offset-$end/$size")
                    .put(chunk.toRequestBody(OCTET, 0, n)).build()
                withContext(Dispatchers.IO) {
                    CloudHttp.client.newCall(req).executeCancellable().use { res ->
                        if (!res.isSuccessful) throw IOException("$what: HTTP ${res.code}")
                    }
                }
                offset += n
                onBytes?.invoke(offset)
            }
        } catch (t: Throwable) {
            PartialWrite.bestEffort("cancel the OneDrive upload of ${FilePaths.name(path)}") {
                withContext(Dispatchers.IO) {
                    CloudHttp.client.newCall(Request.Builder().url(session.toHttpUrl()).delete().build()).execute().close()
                }
            }
            throw t
        }
    }

    override suspend fun test(rootPath: String): String {
        val n = list(rootPath).size
        return "Connected to OneDrive · $n item(s) in ${RemotePaths.normalize(rootPath)}"
    }

    override fun close() {}

    companion object {
        private const val SMALL_MAX = 4L * 1000 * 1000
        private const val CHUNK = 10 * 320 * 1024 // Graph wants multiples of 320 KiB
    }
}

// ------------------------------------------------------------------------------------------ Google Drive

/**
 * Google Drive ("My Drive") by path. Drive works with file IDs, so paths are resolved folder by
 * folder and cached. Google Docs/Sheets/Slides show with an export extension and download as Office files.
 * Deletes go to the Drive trash.
 */
class GDriveFs(tokens: TokenSource) : RemoteFs {
    private data class Node(val id: String, val mime: String, val item: RemoteItem)

    private val api = object : CloudBase(tokens, "Google Drive") {
        suspend fun get(url: String, what: String, allow404: Boolean = false) = json({ it.url(url).get() }, what, allow404)
        suspend fun send(method: String, url: String, body: JSONObject?, what: String) =
            call({ it.url(url).method(method, body?.toString()?.toRequestBody(JSON)) }, what)!!
        suspend fun raw(build: (Request.Builder) -> Request.Builder, what: String) = call(build, what)!!
    }

    override suspend fun quota(rootPath: String) =
        api.get("https://www.googleapis.com/drive/v3/about?fields=storageQuota", "Check space")?.optJSONObject("storageQuota")?.let(CloudQuota::google)

    private val cache = ConcurrentHashMap<String, Node>()
    private val fields = "id,name,mimeType,size,modifiedTime"
    private val base = "https://www.googleapis.com/drive/v3/files"

    private fun node(parent: String, o: JSONObject, uniqueName: String? = null): Node {
        val id = o.getString("id")
        val mime = o.optString("mimeType")
        val isDir = mime == FOLDER
        val name = uniqueName ?: CloudPaths.driveDisplayName(o.getString("name"), mime, id)
        val path = FilePaths.join(RemotePaths.normalize(parent), name)
        return Node(id, mime, RemoteItem(name, path, isDir, if (isDir) 0L else o.optLong("size"), CloudPaths.parseIso(o.optString("modifiedTime"))))
    }

    private fun q(s: String) = URLEncoder.encode(s, "UTF-8")

    private suspend fun query(parentId: String, extra: String = ""): List<JSONObject> {
        val out = mutableListOf<JSONObject>()
        var token = ""
        do {
            val url = "$base?q=${q("'$parentId' in parents and trashed = false$extra")}&pageSize=1000" +
                "&fields=${q("nextPageToken,files($fields)")}" + if (token.isNotEmpty()) "&pageToken=${q(token)}" else ""
            val page = api.get(url, "List folder")!!
            val arr = page.getJSONArray("files")
            for (i in 0 until arr.length()) out += arr.getJSONObject(i)
            token = page.optString("nextPageToken")
        } while (token.isNotEmpty())
        return out
    }

    /** Folder ID for [path], or null if it doesn't exist. */
    private suspend fun resolve(path: String): Node? {
        val n = RemotePaths.normalize(path)
        if (n == "/") return Node("root", FOLDER, RemoteItem("/", "/", true))
        cache[n]?.let { return it }
        val parent = resolve(FilePaths.parent(n)) ?: return null
        val name = FilePaths.name(n)
        val matches = query(parent.id, " and name = ${CloudPaths.driveQueryLiteral(name)}").distinctBy { it.getString("id") }
        val hit = if (matches.size == 1) {
            val single = node(parent.item.path, matches.first())
            if (single.item.name == name) {
                single
            } else {
                list(parent.item.path)
                cache[n]
            }
        } else {
            // Multiple siblings share this name, or it's an exported Google Doc / disambiguated sibling:
            // list the parent so disambiguation matches list() deterministically.
            list(parent.item.path)
            cache[n]
        }
        hit?.let { cache[n] = it }
        return hit
    }

    override suspend fun list(dir: String): List<RemoteItem> {
        val parent = resolve(dir) ?: throw IOException("Folder not found: $dir")
        val parentPath = RemotePaths.normalize(parent.item.path)
        val raw = query(parent.id).distinctBy { it.getString("id") }
        val names = CloudPaths.disambiguateDriveNames(
            raw.map { o ->
                val mime = o.optString("mimeType")
                DriveNameInput(o.getString("id"), o.getString("name"), mime, mime == FOLDER)
            },
        )
        val nodes = raw.map { o -> node(parentPath, o, names[o.getString("id")]) }
        val freshPaths = nodes.mapTo(HashSet(nodes.size)) { it.item.path }
        val prefix = if (parentPath == "/") "/" else "$parentPath/"
        val staleDirect = cache.keys.filter { k ->
            k.startsWith(prefix) && !k.substring(prefix.length).contains('/') && k !in freshPaths
        }
        for (stale in staleDirect) {
            cache.keys.removeAll { it == stale || it.startsWith("$stale/") }
        }
        nodes.forEach { cache[it.item.path] = it }
        return nodes.map { it.item }
    }

    override suspend fun stat(path: String): RemoteItem? {
        val n = RemotePaths.normalize(path)
        cache.remove(n)
        return resolve(n)?.item
    }

    override suspend fun mkdir(path: String) {
        val n = RemotePaths.normalize(path)
        val parent = resolve(FilePaths.parent(n)) ?: throw IOException("Folder not found: ${FilePaths.parent(n)}")
        val body = JSONObject().put("name", FilePaths.name(n)).put("mimeType", FOLDER).put("parents", JSONArray().put(parent.id))
        val o = api.send("POST", "$base?fields=${q(fields)}", body, "Create folder ${FilePaths.name(n)}").use { JSONObject(it.body!!.string()) }
        cache[n] = node(parent.item.path, o, FilePaths.name(n))
    }

    override suspend fun delete(path: String, isDir: Boolean) {
        val n = RemotePaths.normalize(path)
        val node = resolve(n) ?: throw IOException("Not found: ${FilePaths.name(n)}")
        api.send("PATCH", "$base/${node.id}", JSONObject().put("trashed", true), "Delete ${FilePaths.name(n)}").close()
        cache.keys.removeAll { it == n || it.startsWith("$n/") }
    }

    override suspend fun rename(from: String, to: String) {
        val f = RemotePaths.normalize(from)
        val t = RemotePaths.normalize(to)
        val node = resolve(f) ?: throw IOException("Not found: ${FilePaths.name(f)}")
        val oldParent = resolve(FilePaths.parent(f))!!
        val newParent = resolve(FilePaths.parent(t)) ?: throw IOException("Folder not found: ${FilePaths.parent(t)}")
        var url = "$base/${node.id}?fields=${q(fields)}"
        if (oldParent.id != newParent.id) url += "&addParents=${newParent.id}&removeParents=${oldParent.id}"
        api.send("PATCH", url, JSONObject().put("name", FilePaths.name(t)), "Rename ${FilePaths.name(f)}").close()
        cache.keys.removeAll { it == f || it.startsWith("$f/") }
    }

    override suspend fun openRead(path: String): InputStream {
        val n = RemotePaths.normalize(path)
        val node = resolve(n) ?: throw IOException("Not found: ${FilePaths.name(n)}")
        val export = CloudPaths.driveExport(node.mime)
        val url = if (export != null) "$base/${node.id}/export?mimeType=${q(export.second)}" else "$base/${node.id}?alt=media"
        val res = api.raw({ it.url(url).get() }, "Download ${FilePaths.name(n)}")
        return ClosingStream(res.body!!.byteStream(), res)
    }

    override suspend fun write(path: String, size: Long, input: InputStream, onBytes: ((Long) -> Unit)?) {
        val n = RemotePaths.normalize(path)
        val name = FilePaths.name(n)
        val parent = resolve(FilePaths.parent(n)) ?: throw IOException("Folder not found: ${FilePaths.parent(n)}")
        val existingId = cache[n]?.takeIf { it.mime != FOLDER }?.id
            ?: query(parent.id, " and name = ${CloudPaths.driveQueryLiteral(name)}")
                .firstOrNull { it.optString("mimeType") != FOLDER }
                ?.getString("id")
        val what = "Upload $name"
        // Resumable session (one PUT): replaces the existing file's content instead of making a duplicate.
        val start = if (existingId != null) {
            api.raw({
                it.url("https://www.googleapis.com/upload/drive/v3/files/$existingId?uploadType=resumable")
                    .apply { if (size >= 0) header("X-Upload-Content-Length", size.toString()) }
                    .patch("{}".toRequestBody(JSON))
            }, what)
        } else {
            val meta = JSONObject().put("name", name).put("parents", JSONArray().put(parent.id))
            api.raw({
                it.url("https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable")
                    .apply { if (size >= 0) header("X-Upload-Content-Length", size.toString()) }
                    .post(meta.toString().toRequestBody(JSON))
            }, what)
        }
        val session = start.use { it.header("Location") } ?: throw IOException("$what: Drive didn't start the upload")
        val req = Request.Builder().url(session).put(StreamBody(input, size, FileKind.mimeFromName(name).toMediaType(), onBytes)).build()
        // Drive only creates (or replaces) the file when the whole body arrived; Cancel aborts the request at once.
        withContext(Dispatchers.IO) {
            CloudHttp.client.newCall(req).executeCancellable().use { res ->
                if (!res.isSuccessful) throw IOException("$what: HTTP ${res.code}")
            }
        }
        cache.remove(n)
    }

    override suspend fun test(rootPath: String): String {
        val n = list(rootPath).size
        return "Connected to Google Drive · $n item(s) in ${RemotePaths.normalize(rootPath)}"
    }

    override fun close() {
        cache.clear()
    }

    companion object {
        const val FOLDER = "application/vnd.google-apps.folder"
    }
}

/** Account name for the connection form after sign-in. */
object CloudAccounts {
    class RejectedDriveToken : IOException("Drive authorization expired. Sign in again.")
    suspend fun dropbox(tokens: TokenSource): String = withContext(Dispatchers.IO) {
        val req = Request.Builder().url("https://api.dropboxapi.com/2/users/get_current_account")
            .header("Authorization", "Bearer ${tokens.get()}").post(CloudHttp.EMPTY).build()
        CloudHttp.client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) "" else JSONObject(res.body!!.string()).optString("email")
        }
    }

    suspend fun microsoft(token: String): String = withContext(Dispatchers.IO) {
        val req = Request.Builder().url("https://graph.microsoft.com/v1.0/me?\$select=userPrincipalName,mail")
            .header("Authorization", "Bearer $token").get().build()
        CloudHttp.client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) "" else JSONObject(res.body!!.string()).let { it.optString("mail").ifEmpty { it.optString("userPrincipalName") } }
        }
    }

    suspend fun google(token: String): String = withContext(Dispatchers.IO) {
        val req = Request.Builder().url("https://www.googleapis.com/drive/v3/about?fields=user(emailAddress)")
            .header("Authorization", "Bearer $token").get().build()
        CloudHttp.client.newCall(req).execute().use { res ->
            val body = res.body?.string().orEmpty()
            if (!res.isSuccessful) {
                val why = runCatching { JSONObject(body).optJSONObject("error")?.optString("message") }.getOrNull()
                    ?.takeIf { it.isNotBlank() } ?: "HTTP ${res.code}"
                if (res.code == 401) throw RejectedDriveToken()
                throw IOException("Google Drive API error (${res.code}): $why")
            }
            JSONObject(body).optJSONObject("user")?.optString("emailAddress").orEmpty()
        }
    }
}
