package com.shigarui.sorted.games

import com.shigarui.sorted.storage.executeCancellable
import okhttp3.Call
import okhttp3.Request
import okhttp3.Response

/**
 * The one way out to api.github.com. App Updates, archive checks, Dolphin and the GitHub picker share one hourly
 * allowance, so when GitHub tells one of them to wait, all of them wait, including after a restart.
 * Set once in App.onCreate. While AppFeeds.gate is null every caller sends its plain request.
 */
internal class GithubGate(
    private val store: Store,
    /** GitHub counts per internet address, so a wait only applies to the network it was given on. */
    private val network: () -> String = { "" },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    interface Store {
        fun get(key: String): String?
        fun put(key: String, value: String)
    }

    private fun read(key: String): List<Long>? {
        val parts = store.get(key)?.split('|') ?: return null
        if (parts.first() != network()) return null
        return parts.drop(1).map { it.toLongOrNull() ?: return null }
    }

    private fun write(key: String, vararg values: Long) = store.put(key, network() + values.joinToString("") { "|$it" })

    /** When GitHub can be asked again, or null for now. [reserve] requests are left for the person using the app. */
    fun resumeAt(reserve: Int = 0): Long? {
        val now = clock()
        // The ranges ignore times left behind by a changed clock, so a wait can never last much longer than GitHub's.
        read("pause")?.singleOrNull()?.takeIf { it - now in 1..DAY }?.let { return it }
        val (left, reset) = read("budget")?.takeIf { it.size == 2 } ?: return null
        return reset.takeIf { left <= reserve && it - now in 1..HOUR }
    }

    /** Requests left this hour, or null when GitHub has not said so recently. */
    fun left(): Int? = read("budget")?.takeIf { it.size == 2 && it[1] - clock() in 1..HOUR }?.first()?.toInt()

    fun limited(reserve: Int = 0) =
        AppFeeds.CheckError(AppFeeds.rateMessage(resumeAt(reserve)?.let { it / 1000 }, clock() / 1000), true)

    /** Sends [request], or throws [limited] without sending it while GitHub has asked Sorted to wait. */
    suspend fun send(client: Call.Factory, request: Request, reserve: Int = 0): Response {
        require(request.url.isHttps && request.url.host == HOST)
        if (resumeAt(reserve) != null) throw limited(reserve)
        val response = client.newCall(request).executeCancellable()
        try {
            observe(response)
        } catch (e: Throwable) {
            response.close()
            throw e
        }
        return response
    }

    private fun observe(r: Response) {
        val now = clock()
        val left = r.header("X-RateLimit-Remaining")?.toLongOrNull()
        val reset = r.header("X-RateLimit-Reset")?.toLongOrNull()?.times(1000)
        val retry = r.header("Retry-After")?.toLongOrNull()?.takeIf { it > 0 }
        if (left != null && reset != null) write("budget", left, reset)
        if (r.code != 403 && r.code != 429) return
        if (r.code == 403 && retry == null && left != null && left > 0 && !r.peekBody(4096).string().contains("rate limit", true))
            throw AppFeeds.CheckError("GitHub refused access to this project.") // blocked project, not a limit
        write("pause", when {
            retry != null -> now + retry.coerceAtMost(DAY / 1000) * 1000
            left == 0L && reset != null && reset > now -> reset.coerceAtMost(now + HOUR)
            else -> now + MINUTE
        })
    }

    companion object {
        const val HOST = "api.github.com"
        private const val MINUTE = 60_000L
        private const val HOUR = 3_900_000L // 65 minutes, a little over GitHub's window
        private const val DAY = 86_400_000L
    }
}
