package com.shigarui.sorted.games

import com.shigarui.sorted.storage.executeCancellable
import okhttp3.Call
import okhttp3.Request
import okhttp3.Response

/**
 * The one way out to api.github.com. App Updates, archive checks, Dolphin and the GitHub picker share one hourly
 * allowance, so when GitHub tells one of them to wait, all of them wait, including after a restart.
 * A person may add their own GitHub key for a larger allowance. It is attached here and nowhere else.
 * Set once in App.onCreate. While AppFeeds.gate is null every caller sends its plain request.
 */
internal class GithubGate(
    private val store: Store,
    /** GitHub counts per internet address, so a wait only applies to the network it was given on. */
    private val network: () -> String = { "" },
    private val token: () -> String = { "" },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    interface Store {
        fun get(key: String): String?
        fun put(key: String, value: String)
    }

    /** A key GitHub answered 401 to. Public access is used until it is replaced or Sorted restarts. */
    @Volatile private var rejected: String? = null
    private fun key(): String? = token().takeIf { it.isNotEmpty() && it != rejected }
    val signedIn get() = key() != null
    /** Changes when a key is added, replaced, removed or rejected, so lists loaded with another one are not reused. */
    val identity get() = key()?.hashCode()?.toString(16).orEmpty()
    /** Fine-grained keys can be limited to chosen repositories. GitHub has no way to ask which. */
    val fineGrained get() = key()?.startsWith("github_pat_") == true
    val keyRejected get() = token().let { it.isNotEmpty() && it == rejected }

    // GitHub counts a key's requests per account, whatever the network, so its numbers are kept apart from public ones.
    private fun name(what: String, key: String?) = if (key == null) what else "$what:key"
    private fun owner(key: String?) = key?.hashCode()?.toString(16) ?: network()

    private fun read(what: String, key: String?): List<Long>? {
        val parts = store.get(name(what, key))?.split('|') ?: return null
        if (parts.first() != owner(key)) return null
        return parts.drop(1).map { it.toLongOrNull() ?: return null }
    }

    private fun write(what: String, key: String?, vararg values: Long) =
        store.put(name(what, key), owner(key) + values.joinToString("") { "|$it" })

    /** When GitHub can be asked again, or null for now. [reserve] requests are left for the person using the app. */
    fun resumeAt(reserve: Int = 0): Long? = resumeAt(key(), reserve)

    private fun resumeAt(key: String?, reserve: Int): Long? {
        val now = clock()
        // The ranges ignore times left behind by a changed clock, so a wait can never last much longer than GitHub's.
        read("pause", key)?.singleOrNull()?.takeIf { it - now in 1..DAY }?.let { return it }
        val (left, reset) = read("budget", key)?.takeIf { it.size == 2 } ?: return null
        return reset.takeIf { left <= reserve && it - now in 1..HOUR }
    }

    /** Requests left this hour, or null when GitHub has not said so recently. */
    fun left(): Int? = read("budget", key())?.takeIf { it.size == 2 && it[1] - clock() in 1..HOUR }?.first()?.toInt()

    fun limited(reserve: Int = 0) = limited(key(), reserve)
    private fun limited(key: String?, reserve: Int) =
        AppFeeds.CheckError(AppFeeds.rateMessage(resumeAt(key, reserve)?.let { it / 1000 }, clock() / 1000), true)

    /** Sends [request], or throws [limited] without sending it while GitHub has asked Sorted to wait. */
    suspend fun send(client: Call.Factory, request: Request, reserve: Int = 0): Response {
        require(request.url.isHttps && request.url.host == HOST) // the key can never go to another site
        val key = key() ?: return ask(client, request, null, reserve)
        try {
            return ask(client, request.newBuilder().header("Authorization", "Bearer $key").build(), key, reserve)
        } catch (_: Refused) {
            // Expired or revoked, or this owner does not accept keys. Public projects can still be read without one.
        }
        val response = ask(client, request, null, reserve)
        if (response.code != 403 && response.code != 429) return response
        response.close()
        throw limited(null, reserve)
    }

    private suspend fun ask(client: Call.Factory, request: Request, key: String?, reserve: Int): Response {
        if (resumeAt(key, reserve) != null) throw limited(key, reserve)
        val response = client.newCall(request).executeCancellable()
        try {
            if (key != null && response.code == 401) { rejected = key; throw Refused() }
            observe(response, key)
        } catch (e: Throwable) {
            response.close()
            throw e
        }
        return response
    }

    private class Refused : Exception()

    enum class KeyTest { WORKS, BROAD, REJECTED }

    /** Tries the saved key on an address that does not use the allowance. [KeyTest.BROAD]: it can do more than read. */
    suspend fun testKey(client: Call.Factory): KeyTest {
        rejected = null
        val request = Request.Builder().url("https://$HOST/rate_limit").header("User-Agent", ReleaseSources.UA).build()
        return try {
            send(client, request).use {
                if (it.code != 200) throw java.io.IOException("HTTP " + it.code)
                // Only classic keys list scopes. A fine-grained key's permissions cannot be read back.
                if (keyRejected) KeyTest.REJECTED else if (it.header("X-OAuth-Scopes").isNullOrBlank()) KeyTest.WORKS else KeyTest.BROAD
            }
        } catch (e: AppFeeds.CheckError) { if (keyRejected) KeyTest.REJECTED else throw e }
    }

    private fun observe(r: Response, key: String?) {
        val now = clock()
        val left = r.header("X-RateLimit-Remaining")?.toLongOrNull()
        val reset = r.header("X-RateLimit-Reset")?.toLongOrNull()?.times(1000)
        val retry = r.header("Retry-After")?.toLongOrNull()?.takeIf { it > 0 }
        if (left != null && reset != null) write("budget", key, left, reset)
        if (r.code != 403 && r.code != 429) return
        if (r.code == 403 && retry == null && left != null && left > 0 && !r.peekBody(4096).string().contains("rate limit", true))
            throw if (key != null) Refused() else AppFeeds.CheckError("GitHub refused access to this project.") // blocked project, not a limit
        write("pause", key, when {
            retry != null -> now + retry.coerceAtMost(DAY / 1000) * 1000
            left == 0L && reset != null && reset > now -> reset.coerceAtMost(now + HOUR)
            else -> now + MINUTE
        })
    }

    companion object {
        const val HOST = "api.github.com"
        private val shape = Regex("[A-Za-z0-9_]{20,255}")
        /** Catches a pasted password, link or half a key before it is saved or sent. */
        fun looksLikeKey(text: String) = shape.matches(text)

        private const val MINUTE = 60_000L
        private const val HOUR = 3_900_000L // 65 minutes, a little over GitHub's window
        private const val DAY = 86_400_000L
    }
}
