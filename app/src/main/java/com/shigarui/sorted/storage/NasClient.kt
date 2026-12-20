package com.shigarui.sorted.storage

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.util.Xml
import com.shigarui.sorted.AppLog
import com.shigarui.sorted.Prefs
import com.shigarui.sorted.data.StorageType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import okio.source
import org.xmlpull.v1.XmlPullParser
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Runs the blocking [Call.execute] but aborts the call the moment the calling coroutine is cancelled, so Cancel (X)
 * takes effect while we are still waiting for a NAS that is slow or asleep, not only between chunks. Once the
 * response has arrived the call is left alone: the caller reads the body and owns closing it.
 */
internal suspend fun Call.executeCancellable(): Response = abortOnCancel({ cancel() }) { execute() }

/** The "upload to a `.part` file, then move into place" sequence, apart from the HTTP calls so it can be unit tested. */
internal object DavUpload {
    suspend fun viaPartial(
        path: String,
        put: suspend (partial: String) -> Unit,
        move: suspend (from: String, to: String, overwrite: Boolean) -> Unit,
        isFolder: suspend (String) -> Boolean,
        remove: suspend (String) -> Unit,
    ) {
        TargetLocks.withTarget("dav:$path") {
            val partial = FilePaths.join(FilePaths.parent(path), FilePaths.partName(FilePaths.name(path)))
            try {
                put(partial)
                commit(partial, path, move, isFolder)
            } catch (t: Throwable) {
                // Best effort and bounded, so Cancel still returns promptly when the NAS is unreachable.
                PartialWrite.bestEffort("remove partial ${FilePaths.name(partial)}") { remove(partial) }
                throw t
            }
        }
    }

    /** Moves the finished [partial] over [dest]; replaces an existing file, but never a folder. */
    private suspend fun commit(
        partial: String,
        dest: String,
        move: suspend (String, String, Boolean) -> Unit,
        isFolder: suspend (String) -> Boolean,
    ) {
        try {
            move(partial, dest, false)
        } catch (e: NasDavException) {
            if (e.code != 412) throw e
            if (isFolder(dest)) throw IOException("A folder named ${FilePaths.name(dest)} already exists on the NAS")
            move(partial, dest, true)
        }
    }
}

sealed class NasLink {
    data object Unknown : NasLink()
    data object Checking : NasLink()
    data class Up(val via: String, val url: String) : NasLink()
    data class Down(val reason: String) : NasLink()
}

class NasAuthException : IOException("NAS refused the username or password (HTTP 401)")

class NasDavException(val code: Int, what: String) : IOException(
    "$what failed: " + when (code) {
        403 -> "permission denied (HTTP 403)"
        404 -> "not found (HTTP 404)"
        405 -> "already exists or not allowed (HTTP 405)"
        409 -> "parent folder missing (HTTP 409)"
        412 -> "destination already exists (HTTP 412)"
        423 -> "file is locked (HTTP 423)"
        507 -> "NAS is out of space (HTTP 507)"
        else -> "HTTP $code"
    }
)

/** Basic + Digest WebDAV auth interceptor (tuned for Synology WebDAV Server). */
class DavAuthInterceptor(private val creds: () -> Pair<String, String>) : Interceptor {
    private class Challenge(val realm: String, val nonce: String, val qop: String?, val opaque: String?, val algorithm: String?)

    @Volatile private var digest: Challenge? = null
    private val nc = AtomicInteger(0)
    private val rnd = SecureRandom()

    fun reset() {
        digest = null
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        val res = chain.proceed(sign(req))
        if (res.code != 401) return res
        val header = res.headers("WWW-Authenticate").firstOrNull { it.trim().startsWith("Digest", true) } ?: return res
        val ch = parse(header) ?: return res
        val was = digest
        digest = ch
        if (req.body?.isOneShot() == true) return res
        if (was != null && was.nonce == ch.nonce) return res
        res.close()
        return chain.proceed(sign(req))
    }

    private fun sign(req: Request): Request {
        val (user, pass) = creds()
        if (user.isEmpty()) return req
        val ch = digest
        val value = if (ch == null) Credentials.basic(user, pass, Charsets.UTF_8) else digestHeader(req, ch, user, pass)
        return req.newBuilder().header("Authorization", value).build()
    }

    private fun digestHeader(req: Request, ch: Challenge, user: String, pass: String): String {
        val uri = req.url.encodedPath + (req.url.encodedQuery?.let { "?$it" } ?: "")
        val algorithm = ch.algorithm?.uppercase(Locale.ROOT) ?: "MD5"
        if (algorithm !in setOf("MD5", "SHA-256")) throw IOException("Unsupported Digest algorithm")
        fun hash(value: String) = MessageDigest.getInstance(algorithm).digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
        val ha1 = hash("$user:${ch.realm}:$pass")
        val ha2 = hash("${req.method}:$uri")
        val sb = StringBuilder("Digest username=\"$user\", realm=\"${ch.realm}\", nonce=\"${ch.nonce}\", uri=\"$uri\"")
        if (ch.qop != null && ch.qop.split(',').any { it.trim() == "auth" }) {
            val count = String.format(Locale.US, "%08x", nc.incrementAndGet())
            val cnonce = ByteArray(8).also { rnd.nextBytes(it) }.joinToString("") { "%02x".format(it) }
            val response = hash("$ha1:${ch.nonce}:$count:$cnonce:auth:$ha2")
            sb.append(", qop=auth, nc=$count, cnonce=\"$cnonce\", response=\"$response\"")
        } else {
            sb.append(", response=\"${hash("$ha1:${ch.nonce}:$ha2")}\"")
        }
        if (ch.opaque != null) sb.append(", opaque=\"${ch.opaque}\"")
        if (ch.algorithm != null) sb.append(", algorithm=${ch.algorithm}")
        return sb.toString()
    }

    private fun parse(header: String): Challenge? {
        val params = Regex("(\\w+)=(\"([^\"]*)\"|[^,\\s]+)").findAll(header.trim().substringAfter(' '))
            .associate { m -> m.groupValues[1].lowercase(Locale.US) to (m.groups[3]?.value ?: m.groupValues[2]) }
        val nonce = params["nonce"] ?: return null
        return Challenge(params["realm"] ?: "", nonce, params["qop"], params["opaque"], params["algorithm"])
    }


}

/**
 * WebDAV NAS client with parallel LAN + Tailscale address picking (LAN wins when reachable;
 * forgets the chosen address whenever the phone switches networks).
 */
class NasClient(private val prefs: Prefs) {
    val auth = DavAuthInterceptor { prefs.nasUser to prefs.nasPassword }

    val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .addInterceptor(auth)
            // Keep idle TTL under Synology's ~60s keep-alive timeout so OkHttp never reuses a half-closed socket
            .connectionPool(ConnectionPool(12, 45, TimeUnit.SECONDS))
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(90, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    private val _link = MutableStateFlow<NasLink>(NasLink.Unknown)
    val link: StateFlow<NasLink> = _link

    @Volatile private var activeBase: HttpUrl? = null
    @Volatile private var lastNetworkId: Long = -1L
    private val lock = Mutex()

    fun registerNetworkWatcher(ctx: Context) {
        runCatching {
            val cm = ctx.getSystemService(ConnectivityManager::class.java)
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val netId = network.networkHandle
                    if (lastNetworkId != -1L && lastNetworkId != netId) {
                        http.connectionPool.evictAll()
                        forget("switched network")
                    }
                    lastNetworkId = netId
                }

                override fun onLost(network: Network) {
                    // Only evict idle sockets; keep activeBase until an actual request fails or another network arrives
                    http.connectionPool.evictAll()
                }
            })
        }
    }

    /** Called when returning from lock screen or another app: drops dead pooled sockets without losing the NAS link. */
    fun onAppForegrounded() {
        runCatching { http.connectionPool.evictAll() }
    }

    /** Lightweight PROPFIND Depth: 0 heartbeat to keep LAN/Tailscale WebDAV session warm in the background. */
    suspend fun ping(): Boolean = withContext(Dispatchers.IO) {
        if (!prefs.nasConfigured) return@withContext false
        try {
            val b = base()
            http.newCall(propfindRequest(b, "0")).executeCancellable().use { res ->
                res.isSuccessful || res.code == 207
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            AppLog.w("Nas", "Heartbeat ping failed (${e.message}); re-probing")
            http.connectionPool.evictAll()
            forget("heartbeat failed")
            runCatching { resolve(); true }.getOrDefault(false)
        }
    }

    fun forgetIf(failed: HttpUrl, why: String) {
        if (activeBase == failed) forget(why)
    }

    @Volatile private var generation = 0L
    @Synchronized fun forget(why: String) {
        generation++
        if (activeBase != null) AppLog.i("Nas", "Forgetting NAS address ($why)")
        activeBase = null
        authSettled = false
        auth.reset()
        _link.value = NasLink.Unknown
    }

    suspend fun base(): HttpUrl = activeBase ?: resolve()

    suspend fun testConnection(): NasLink = withContext(Dispatchers.IO) {
        forget("manual test")
        try {
            resolve()
            _link.value
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            val down = NasLink.Down(e.message ?: "Connection failed")
            _link.value = down
            down
        }
    }

    suspend fun resolve(): HttpUrl = lock.withLock {
        val started = generation
        activeBase?.let { return it }
        _link.value = NasLink.Checking
        val tries = listOf(
            Triple("LAN", prefs.nasLanUrl, 1500L),
            Triple("Tailscale", prefs.nasRemoteUrl, 6000L),
        ).filter { it.second.isNotBlank() }
        if (tries.isEmpty()) {
            _link.value = NasLink.Down("No NAS address configured")
            throw IOException("No NAS address configured in Settings")
        }

        class ProbeResult(val via: String, val raw: String, val url: HttpUrl?, val code: Int, val error: Exception?) {
            val ok get() = code in 200..299
        }

        val chosen: ProbeResult = try {
            coroutineScope {
                val results = Channel<ProbeResult>(tries.size)
                val jobs = tries.map { (via, raw, timeout) ->
                    launch {
                        val url = raw.toHttpUrlOrNull()
                        val r = if (url == null) ProbeResult(via, raw, null, -1, IOException("Invalid URL: $raw"))
                        else try {
                            ProbeResult(via, raw, url, probe(url, timeout), null)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
                            ProbeResult(via, raw, url, -1, e)
                        }
                        results.send(r)
                    }
                }
                val got = mutableListOf<ProbeResult>()
                var pick: ProbeResult? = null
                while (got.size < tries.size) {
                    val r = results.receive()
                    got += r
                    if (r.ok && r.via == "LAN") {
                        pick = r
                        break
                    }
                    if (r.ok) {
                        val lan = if (got.size < tries.size) withTimeoutOrNull(350) { results.receive() } else null
                        pick = if (lan?.ok == true) lan else r
                        break
                    }
                }
                jobs.forEach { it.cancel() }
                pick ?: got.firstOrNull { it.code == 401 }?.let {
                    _link.value = NasLink.Down("Wrong username or password (${it.via})")
                    throw NasAuthException()
                } ?: run {
                    val last = got.lastOrNull()?.error ?: IOException("NAS unreachable")
                    _link.value = NasLink.Down(last.message ?: "NAS unreachable")
                    throw (last as? IOException) ?: IOException(last.message, last)
                }
            }
        } catch (e: CancellationException) {
            _link.value = NasLink.Unknown
            throw e
        }

        synchronized(this) {
            if (started != generation) throw IOException("Network changed during connection")
            activeBase = chosen.url
            _link.value = NasLink.Up(chosen.via, chosen.raw)
        }
        AppLog.i("Nas", "Connected via ${chosen.via}: ${chosen.raw}")
        chosen.url!!
    }

    private suspend fun probe(url: HttpUrl, timeoutMs: Long): Int {
        val c = http.newBuilder()
            .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs * 2, TimeUnit.MILLISECONDS)
            .build()
        val call = c.newCall(propfindRequest(url, "0"))
        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWith(Result.failure(e))
                }
                override fun onResponse(call: Call, response: Response) {
                    val code = response.use { it.code }
                    if (cont.isActive) cont.resumeWith(Result.success(code))
                }
            })
        }
    }

    private suspend fun <T> withBase(block: suspend (HttpUrl) -> T): T = withContext(Dispatchers.IO) {
        var lastErr: IOException? = null
        for (attempt in 0..2) {
            val current = base()
            try {
                return@withContext block(current)
            } catch (e: NasAuthException) {
                throw e
            } catch (e: NasDavException) {
                throw e
            } catch (e: IOException) {
                // Cancel aborts the call, which surfaces here as an IOException: unwind, don't retry or evict sockets.
                currentCoroutineContext().ensureActive()
                lastErr = e
                AppLog.w("Nas", "Attempt ${attempt + 1} failed (${e.javaClass.simpleName}: ${e.message}); evicting stale sockets")
                http.connectionPool.evictAll()
                if (attempt >= 1) forgetIf(current, "request failed")
                if (attempt < 2) kotlinx.coroutines.delay(350L * (attempt + 1))
            }
        }
        throw lastErr ?: IOException("NAS request failed")
    }

    suspend fun quota(): StorageQuota? = withContext(Dispatchers.IO) {
        readQuota(http, dirUrl(base(), "/"))
    }

    suspend fun list(path: String): List<FileEntry> = withBase { base ->
        val norm = FilePaths.normalizeDav(path)
        val url = dirUrl(base, norm)
        http.newCall(propfindRequest(url, "1")).executeCancellable().use { res ->
            check(res, "List $norm")
            parsePropfind(res.body!!.byteStream()).mapNotNull { entry ->
                RemotePaths.stripDavBase(Uri.decode(base.encodedPath), entry.path)?.let { entry.copy(path = it) }
            }.filter { it.path != norm && FilePaths.parent(it.path) == norm }
        }
    }

    suspend fun exists(path: String): Boolean = withBase { base ->
        http.newCall(propfindRequest(buildUrl(base, path), "0")).executeCancellable().use { res ->
            res.isSuccessful || res.code == 207
        }
    }

    suspend fun stat(path: String): FileEntry? = withBase { base ->
        http.newCall(propfindRequest(buildUrl(base, path), "0")).executeCancellable().use { res ->
            if (res.code == 404) return@use null
            check(res, "Stat $path")
            parsePropfind(res.body!!.byteStream()).firstOrNull { RemotePaths.stripDavBase(Uri.decode(base.encodedPath), it.path) == FilePaths.normalizeDav(path) }?.copy(path = FilePaths.normalizeDav(path))
        }
    }

    suspend fun mkdir(path: String) = simple("MKCOL", path, "Create folder")

    /** Creates [path] and any missing parent folders on the NAS; ignores HTTP 405 (already exists). */
    suspend fun mkdirs(path: String) {
        val norm = FilePaths.normalizeDav(path)
        if (norm == "/") return
        val segments = FilePaths.segments(norm)
        var cur = ""
        for (seg in segments) {
            cur = "$cur/$seg"
            mkdirIfMissing(cur)
        }
    }

    suspend fun mkdirIfMissing(path: String) = withBase { base ->
        val norm = FilePaths.normalizeDav(path)
        if (norm == "/") return@withBase
        val url = dirUrl(base, norm)
        http.newCall(Request.Builder().url(url).method("MKCOL", null).build()).executeCancellable().use { res ->
            if (res.isSuccessful || res.code == 207 || res.code == 405) return@use
            if (res.code == 401) throw NasAuthException()
            throw NasDavException(res.code, "Create folder ${FilePaths.name(norm)}")
        }
    }

    suspend fun delete(path: String) = simple("DELETE", path, "Delete")
    suspend fun move(from: String, to: String, overwrite: Boolean = false) = transfer("MOVE", from, to, overwrite)
    suspend fun copy(from: String, to: String, overwrite: Boolean = false) = transfer("COPY", from, to, overwrite)

    suspend fun download(path: String): Response = withBase { base ->
        val req = Request.Builder()
            .url(buildUrl(base, path))
            .get()
            .header("Accept-Encoding", "identity")
            .build()
        val res = http.newCall(req).executeCancellable()
        if (!res.isSuccessful) {
            val code = res.code
            res.close()
            if (code == 401) throw NasAuthException()
            throw NasDavException(code, "Download ${FilePaths.name(path)}")
        }
        res
    }

    @Volatile private var authSettled = false

    /**
     * Uploads to a hidden `.<name>.sorted.part` file next to [path] and moves it into place only when the whole file
     * arrived, so a cancel or dropped connection never leaves a half-written file under the real name and never
     * destroys the file it was meant to overwrite. The partial file is removed on any failure.
     */
    suspend fun upload(
        path: String,
        size: Long,
        mime: String,
        onBytesSent: ((Long) -> Unit)? = null,
        open: suspend () -> InputStream,
    ) {
        // Settle Basic vs Digest auth once with a replayable request before one-shot streaming body
        if (!authSettled) {
            runCatching { list(FilePaths.parent(path)) }.onSuccess { authSettled = true }
        }
        DavUpload.viaPartial(
            path,
            put = { partial -> putFile(partial, size, mime, onBytesSent, open) },
            move = { from, to, overwrite -> move(from, to, overwrite) },
            isFolder = { stat(it)?.isDir == true },
            remove = { delete(it) },
        )
    }

    private suspend fun putFile(
        path: String,
        size: Long,
        mime: String,
        onBytesSent: ((Long) -> Unit)?,
        open: suspend () -> InputStream,
    ) {
        withBase { base ->
            repeat(2) { attempt ->
            val stream = open()
            val body = object : RequestBody() {
                override fun contentType(): MediaType = mime.toMediaType()
                override fun contentLength(): Long = size
                override fun isOneShot(): Boolean = true
                override fun writeTo(sink: BufferedSink) {
                    stream.source().use { src ->
                        var sent = 0L
                        val buf = okio.Buffer()
                        while (true) {
                            val n = src.read(buf, 128 * 1024)
                            if (n == -1L) break
                            sink.write(buf, n)
                            sent += n
                            onBytesSent?.invoke(sent)
                        }
                    }
                }
            }
            val req = Request.Builder().url(buildUrl(base, path)).put(body).build()
            try {
                http.newCall(req).executeCancellable().use {
                    if (it.code == 401 && attempt == 0) return@repeat
                    check(it, "Upload ${FilePaths.name(path)}")
                    authSettled = true
                    return@withBase
                }
            } catch (e: Exception) {
                throw e
            } finally {
                runCatching { stream.close() }
            }
            }
        }
    }

    private suspend fun simple(method: String, path: String, what: String) = withBase { base ->
        val url = if (method == "MKCOL") dirUrl(base, path) else buildUrl(base, path)
        http.newCall(Request.Builder().url(url).method(method, null).build()).executeCancellable().use {
            check(it, "$what ${FilePaths.name(path)}")
        }
    }

    private suspend fun transfer(method: String, from: String, to: String, overwrite: Boolean) = withBase { base ->
        val req = Request.Builder()
            .url(buildUrl(base, from))
            .method(method, null)
            .header("Destination", buildUrl(base, to).toString())
            .header("Overwrite", if (overwrite) "T" else "F")
            .build()
        http.newCall(req).executeCancellable().use { check(it, "$method ${FilePaths.name(from)}") }
    }

    private fun check(res: Response, what: String) {
        if (res.isSuccessful || res.code == 207) return
        if (res.code == 401) throw NasAuthException()
        throw NasDavException(res.code, what)
    }

    private fun buildUrl(base: HttpUrl, path: String): HttpUrl {
        val b = base.newBuilder()
        for (seg in FilePaths.segments(path)) b.addPathSegment(seg)
        return b.build()
    }

    private fun dirUrl(base: HttpUrl, path: String): HttpUrl =
        if (FilePaths.normalizeDav(path) == "/") base.newBuilder().encodedPath(base.encodedPath.trimEnd('/') + "/").build()
        else buildUrl(base, path).newBuilder().addPathSegment("").build()

    companion object {
        /** RFC 4331 properties are optional. Ask only at the share root, never on ordinary listings. */
        internal fun readQuota(http: OkHttpClient, root: HttpUrl): StorageQuota? {
            val body = """<D:propfind xmlns:D="DAV:"><D:prop><D:quota-used-bytes/><D:quota-available-bytes/></D:prop></D:propfind>"""
                .toRequestBody("application/xml; charset=utf-8".toMediaType())
            val request = Request.Builder().url(root).method("PROPFIND", body).header("Depth", "0").build()
            http.newCall(request).execute().use { res ->
                if (!res.isSuccessful) return null
                val parser = Xml.newPullParser()
                parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
                parser.setInput(res.body!!.byteStream(), null)
                var used = -1L
                var available = -1L
                while (parser.next() != XmlPullParser.END_DOCUMENT) {
                    if (parser.eventType != XmlPullParser.START_TAG || parser.namespace != "DAV:") continue
                    when (parser.name) {
                        "quota-used-bytes" -> used = parser.nextText().trim().toLongOrNull() ?: -1L
                        "quota-available-bytes" -> available = parser.nextText().trim().toLongOrNull() ?: -1L
                    }
                }
                return StorageQuota.fromAvailable(used, available)
            }
        }

        private val PROPFIND_BODY = ("<?xml version=\"1.0\" encoding=\"utf-8\"?><D:propfind xmlns:D=\"DAV:\"><D:prop>" +
            "<D:resourcetype/><D:getcontentlength/><D:getlastmodified/><D:getcontenttype/></D:prop></D:propfind>")
            .toRequestBody("application/xml; charset=utf-8".toMediaType())

        fun propfindRequest(url: HttpUrl, depth: String): Request =
            Request.Builder().url(url).method("PROPFIND", PROPFIND_BODY).header("Depth", depth).build()

        private val dateFmt = ThreadLocal.withInitial {
            SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply { timeZone = TimeZone.getTimeZone("GMT") }
        }

        fun parsePropfind(input: InputStream): List<FileEntry> {
            val p = Xml.newPullParser()
            p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            p.setInput(input, null)
            val out = mutableListOf<FileEntry>()
            var href: String? = null
            var isDir = false
            var size = 0L
            var mod = 0L
            var type: String? = null
            var okStat = true
            var text = StringBuilder()
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                when (ev) {
                    XmlPullParser.START_TAG -> {
                        text = StringBuilder()
                        when (p.name) {
                            "response" -> {
                                href = null; isDir = false; size = 0L; mod = 0L; type = null
                            }
                            "collection" -> if (okStat) isDir = true
                            "propstat" -> okStat = true
                        }
                    }
                    XmlPullParser.TEXT -> text.append(p.text)
                    XmlPullParser.END_TAG -> {
                        val t = text.toString().trim()
                        when (p.name) {
                            "href" -> href = t
                            "status" -> if (!t.contains(" 200")) okStat = false
                            "getcontentlength" -> t.toLongOrNull()?.let { size = it }
                            "getlastmodified" -> mod = runCatching { dateFmt.get()!!.parse(t)?.time ?: 0L }.getOrDefault(0L)
                            "getcontenttype" -> if (t.isNotEmpty()) type = t
                            "response" -> href?.let { h ->
                            if (Uri.decode(h).split('/', '\\').any { it == "." || it == ".." } || Uri.decode(h).contains('\\')) return@let
                                val decoded = hrefToPath(h)
                                out += FileEntry(
                                    storage = StorageType.NAS_WEBDAV,
                                    path = decoded,
                                    name = FilePaths.name(decoded),
                                    isDir = isDir,
                                    size = if (isDir) 0L else size,
                                    modifiedMs = mod,
                                    mimeType = type,
                                )
                            }
                        }
                        text = StringBuilder()
                    }
                }
                ev = p.next()
            }
            return out
        }

        private fun hrefToPath(href: String): String {
            val encoded = if (href.startsWith("http", true)) href.toHttpUrlOrNull()?.encodedPath ?: href else href
            return FilePaths.normalizeDav(Uri.decode(encoded))
        }
    }
}
