package com.shigarui.sorted

import java.net.URLDecoder

/**
 * `sorted://` links, so automation apps, launchers, adb, app shortcuts and the Quick Settings tile can drive Sorted:
 *  - `sorted://open?path=/storage/emulated/0/Download` open a phone folder
 *  - `sorted://search?q=ext:pdf dm:7d` search the whole phone (add `&path=/storage/emulated/0/Documents` for one folder)
 *  - `sorted://run-rules` run every enabled rule now
 *  - `sorted://trash` open the trash
 *  - `sorted://tab/rules` (files, rules, activity, updates, settings) switch tab
 * The intent filter has no BROWSABLE category, so web pages can't fire these; apps and adb can
 * (`adb shell am start -a android.intent.action.VIEW -d "sorted://run-rules"`).
 */
sealed class DeepLink {
    data class Open(val path: String) : DeepLink()
    data class Search(val query: String, val path: String?) : DeepLink()
    data object RunRules : DeepLink()
    data object Trash : DeepLink()
    data class Tab(val name: String) : DeepLink()

    companion object {
        const val SCHEME = "sorted"
        val TABS = setOf("files", "rules", "activity", "updates", "settings")

        fun parse(link: String?): DeepLink? {
            if (link.isNullOrBlank()) return null
            // Parsed by hand: search text holds characters (> < | ") that java.net.URI rejects
            val t = link.trim()
            val prefix = "$SCHEME://"
            if (!t.startsWith(prefix, ignoreCase = true)) return null
            val rest = t.substring(prefix.length)
            val q = rest.indexOf('?')
            val head = if (q >= 0) rest.substring(0, q) else rest
            val params = query(if (q >= 0) rest.substring(q + 1) else null)
            val slash = head.indexOf('/')
            val host = (if (slash >= 0) head.substring(0, slash) else head).lowercase()
            val path = if (slash >= 0) head.substring(slash) else ""
            return when (host) {
                "open" -> params["path"]?.let(::cleanPath)?.let { Open(it) }
                "search" -> Search(params["q"].orEmpty(), params["path"]?.let(::cleanPath))
                "run-rules", "run" -> RunRules
                "trash" -> Trash
                "tab" -> path.trim('/').lowercase().takeIf { it in TABS }?.let { Tab(it) }
                else -> null
            }
        }

        /** Phone paths only: absolute, no `..` tricks. */
        private fun cleanPath(p: String): String? {
            val t = p.trim().trimEnd('/').ifEmpty { return null }
            if (!t.startsWith("/") || t.split('/').any { it == ".." }) return null
            return t
        }

        /** Percent-decoding (a bare `+` is a space, `%2B` a plus); text that isn't valid encoding is kept as typed. */
        private fun decode(s: String): String = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)

        private fun query(raw: String?): Map<String, String> {
            if (raw.isNullOrEmpty()) return emptyMap()
            return raw.split('&').mapNotNull { pair ->
                val i = pair.indexOf('=')
                if (i <= 0) return@mapNotNull null
                decode(pair.substring(0, i)).lowercase() to decode(pair.substring(i + 1))
            }.toMap()
        }
    }
}
