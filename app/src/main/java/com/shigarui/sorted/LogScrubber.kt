package com.shigarui.sorted

import java.net.URI
import java.net.URLEncoder

/**
 * Removes logins, keys, passwords, tokens and other identifying details from log text before it is saved or shared.
 *
 * Two layers: [scrub] with no terms uses patterns only (URL logins, Authorization headers, `password=` style pairs,
 * well-known token formats, e-mail addresses, IP and MAC addresses, Tailscale and home-NAS host names) and runs on
 * every activity-log line as it is written. [scrub] with `knownTerms` also replaces this device's own saved values
 * (NAS user and password, connection hosts, tokens, API keys) wherever they appear; Diagnostics and Send feedback
 * use it. Pure Kotlin so it is covered by JVM tests.
 */
object LogScrubber {
    const val SECRET = "[redacted]"

    /** What [scrubWithReport] removed, by kind, for the feedback preview. */
    data class Result(val text: String, val counts: Map<String, Int>) {
        val total: Int get() = counts.values.sum()
    }

    private class Rule(val kind: String, val regex: Regex, val replace: (MatchResult) -> String)

    private const val SECRET_NAMES =
        "password|passwd|pwd|pass|passphrase|secret|client_secret|token|access_token|refresh_token|id_token|" +
            "auth_token|api_key|apikey|api-key|x-api-key|key|private_key|privatekey|sessionid|session_id|jwt"

    private val rules: List<Rule> = listOf(
        Rule("private key", Regex("-----BEGIN [A-Z ]*PRIVATE KEY-----[\\s\\S]*?(-----END [A-Z ]*PRIVATE KEY-----|\\z)")) { "[private key]" },
        Rule("login in a link", Regex("(?i)\\b([a-z][a-z0-9+.-]*://)[^/\\s@:\"']+(:[^/\\s@\"']*)?@")) { "${it.groupValues[1]}$SECRET@" },
        Rule("authorization header", Regex("(?i)\\b((?:proxy-)?authorization)(\\s*[:=]\\s*)(?:(bearer|basic|token|digest)\\s+)?[^\\s,;\"']+")) {
            it.groupValues[1] + it.groupValues[2] + (it.groupValues[3].takeIf { s -> s.isNotEmpty() }?.let { s -> "$s " } ?: "") + SECRET
        },
        Rule("bearer token", Regex("(?i)\\b(bearer|basic)\\s+[A-Za-z0-9._~+/=-]{8,}")) { "${it.groupValues[1]} $SECRET" },
        Rule("cookie", Regex("(?i)\\b((?:set-)?cookie)\\s*:\\s*[^\\r\\n]+")) { "${it.groupValues[1]}: $SECRET" },
        Rule("password or key", Regex("(?i)([\"']?)\\b($SECRET_NAMES)\\1(\\s*[:=]\\s*)([\"']?)(?!\\[redacted])[^\\s\"'&,;}<>]+")) {
            it.groupValues[1] + it.groupValues[2] + it.groupValues[1] + it.groupValues[3] + it.groupValues[4] + SECRET
        },
        // Link parameters: OAuth codes and signatures; RetroAchievements z = user name, y = web API key.
        Rule("password or key", Regex("([?&])(code|sig|signature|[yz])=[^&\\s\"']+")) { "${it.groupValues[1]}${it.groupValues[2]}=$SECRET" },
        Rule("token", Regex(
            "\\b(gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|ya29\\.[A-Za-z0-9._-]{10,}|1//[A-Za-z0-9._-]{20,}|" +
                "AIza[0-9A-Za-z_-]{30,}|sl\\.[A-Za-z0-9_-]{20,}|sk-[A-Za-z0-9_-]{20,}|AKIA[0-9A-Z]{16}|" +
                "eyJ[A-Za-z0-9_-]{5,}\\.eyJ[A-Za-z0-9_-]{5,}\\.[A-Za-z0-9_-]+)"
        )) { "[token]" },
        Rule("e-mail address", Regex("(?i)[a-z0-9._%+-]+(?:@|%40)[a-z0-9-]+(?:\\.[a-z0-9-]+)*\\.([a-z]{2,})\\b")) {
            // "icon@2x.png" is a file name, not an address.
            if (it.groupValues[1].lowercase() in FILE_EXTENSIONS) it.value else "[email]"
        },
        Rule("private host name", Regex("(?i)\\b[a-z0-9-]+(?:\\.[a-z0-9-]+)*\\.(ts\\.net|duckdns\\.org|synology\\.me|myqnapcloud\\.com|quickconnect\\.to|myds\\.me|dyndns\\.org|no-ip\\.org|ddns\\.net)\\b")) {
            "[private-host].${it.groupValues[1].lowercase()}"
        },
        Rule("MAC address", Regex("(?i)(?<![0-9a-f:])(?:[0-9a-f]{2}[:-]){5}[0-9a-f]{2}(?![0-9a-f:])")) { "[mac]" },
        Rule("IP address", Regex("(?i)\\b(fd7a:115c:a1e0|fe80)(?::[0-9a-f]{0,4}){1,7}")) { "[ip6]" },
        Rule("IP address", Regex("(?<![\\w.])(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})(?!\\.?\\d)(?![A-Za-z_])")) { m -> ipLabel(m) },
    )

    private fun ipLabel(m: MatchResult): String {
        val o = (1..4).map { m.groupValues[it].toInt() }
        if (o.any { it > 255 }) return m.value
        return when {
            o[0] == 127 || o.all { it == 0 } -> m.value
            o[0] == 10 || o[0] == 172 && o[1] in 16..31 || o[0] == 192 && o[1] == 168 -> "[lan-ip]"
            o[0] == 100 && o[1] in 64..127 -> "[tailscale-ip]"
            else -> "[ip]"
        }
    }

    /** Pattern-only (no saved values); cheap enough to run on every log line. */
    fun scrub(text: String): String = scrubWithReport(text, emptyList()).text

    /** Patterns plus this device's own saved logins, hosts and secrets ([knownTerms]). */
    fun scrub(text: String, knownTerms: Collection<String>): String = scrubWithReport(text, knownTerms).text

    fun scrubWithReport(text: String, knownTerms: Collection<String>): Result {
        if (text.isEmpty()) return Result(text, emptyMap())
        val counts = linkedMapOf<String, Int>()
        var out = text
        // Saved values first, so a password is gone even where no pattern would recognise it.
        for (term in expandTerms(knownTerms)) {
            val re = Regex("(?<![A-Za-z0-9])" + Regex.escape(term) + "(?![A-Za-z0-9])", RegexOption.IGNORE_CASE)
            var n = 0
            out = re.replace(out) { n++; SECRET }
            if (n > 0) counts["saved login, host or key"] = (counts["saved login, host or key"] ?: 0) + n
        }
        for (rule in rules) {
            var n = 0
            out = rule.regex.replace(out) { m ->
                val r = rule.replace(m)
                if (r != m.value) n++
                r
            }
            if (n > 0) counts[rule.kind] = (counts[rule.kind] ?: 0) + n
        }
        return Result(out, counts)
    }

    /**
     * Saved values worth hiding, with each URL's host and user split out and URL-encoded copies added.
     * Values shorter than 3 characters, and loopback/placeholder values, are skipped (they would blank ordinary words).
     */
    fun expandTerms(raw: Collection<String>): List<String> {
        val out = linkedSetOf<String>()
        fun add(v: String?) {
            val t = v?.trim().orEmpty()
            if (t.length < 3 || t.lowercase() in IGNORED) return
            out += t
            runCatching { URLEncoder.encode(t, "UTF-8") }.getOrNull()?.let { if (it != t) out += it }
        }
        for (v in raw) {
            val t = v.trim()
            if (t.isEmpty()) continue
            add(t)
            if ("://" in t) {
                runCatching { URI(t) }.getOrNull()?.let { u ->
                    add(u.host)
                    u.rawUserInfo?.split(':')?.forEach { add(it) }
                    // A WebDAV base path often ends in the user's own name (…/dav/files/<user>).
                    u.path?.split('/')?.filter { it.isNotBlank() }?.lastOrNull()?.let { last ->
                        if (u.path.contains("/files/")) add(last)
                    }
                }
            }
        }
        return out.sortedByDescending { it.length }
    }

    private val FILE_EXTENSIONS = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp", "svg", "apk", "zip", "txt", "md", "pdf", "json", "xml", "log")

    private val IGNORED = setOf("localhost", "127.0.0.1", "http", "https", "webdav", "admin", "root", "user", "guest", "true", "false", "null")
}
