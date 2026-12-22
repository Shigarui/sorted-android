package com.shigarui.sorted

import java.net.URLEncoder

/** Settings → Send feedback: the report text, subject and GitHub issue link (pure Kotlin, JVM-tested). */
object FeedbackReport {
    const val ISSUES_URL = "https://github.com/Shigarui/sorted-android/issues/new"
    const val SUPPORT_EMAIL = "shigaruigt@gmail.com"
    const val MAX_SCREENSHOTS = 5

    /** GitHub's new-issue link stops working past roughly 8 KB, so the body in the link is capped. */
    private const val MAX_URL_BODY = 6000

    enum class Kind(val label: String, val githubLabel: String) {
        PROBLEM("Problem", "bug"),
        ERROR("Error or crash", "bug"),
        FEATURE("Feature request", "enhancement"),
        OTHER("Other", ""),
    }

    data class Input(
        val kind: Kind,
        val title: String,
        val details: String,
        val steps: String = "",
        val appVersion: String,
        val device: String,
        val screenshotCount: Int = 0,
        /** Already scrubbed with [LogScrubber]; empty when the log is left out. */
        val log: String = "",
        val removed: Map<String, Int> = emptyMap(),
    )

    fun subject(i: Input): String = "[Sorted ${i.appVersion}] ${i.kind.label}: ${i.title.trim().ifEmpty { "(no title)" }.take(120)}"

    /** The user's own words plus app and device; no log (that goes in the attached file). */
    fun summary(i: Input): String = buildString {
        append("Type: ").append(i.kind.label).append('\n')
        append("App: Sorted ").append(i.appVersion).append('\n')
        append("Device: ").append(i.device).append('\n')
        append('\n').append("What happened / what you'd like:\n").append(i.details.trim().ifEmpty { "(nothing written)" }).append('\n')
        if (i.steps.isNotBlank()) append('\n').append("Steps to reproduce:\n").append(i.steps.trim()).append('\n')
        if (i.screenshotCount > 0) append('\n').append("Screenshots attached: ").append(i.screenshotCount).append('\n')
    }

    /** The full report file: summary, privacy note and (if included) the scrubbed activity log. */
    fun body(i: Input): String = buildString {
        append(subject(i)).append("\n\n")
        append(summary(i))
        append('\n')
        if (i.log.isEmpty()) {
            append("Activity log: not included.\n")
        } else {
            append("Privacy: logins, passwords, keys, tokens, e-mail and IP addresses were removed on this phone before sending")
            if (i.removed.isNotEmpty()) append(" (").append(i.removed.entries.joinToString(", ") { "${it.value} ${it.key}" }).append(')')
            append(".\n\n== Activity log ==\n").append(i.log.trimEnd()).append('\n')
        }
    }

    /** A pre-filled GitHub "new issue" link; the log and screenshots are attached by hand (GitHub links can't carry files). */
    fun githubIssueUrl(i: Input): String {
        val body = buildString {
            append(summary(i))
            if (i.log.isNotEmpty() || i.screenshotCount > 0) {
                append("\n_Attach the report file from Download/Sorted")
                if (i.screenshotCount > 0) append(" and the screenshots")
                append(" by dragging them into this box._\n")
            }
        }.let { if (it.length > MAX_URL_BODY) it.take(MAX_URL_BODY) + "\n…(shortened)" else it }
        val sb = StringBuilder(ISSUES_URL)
            .append("?title=").append(enc(subject(i).substringAfter("] ")))
            .append("&body=").append(enc(body))
        if (i.kind.githubLabel.isNotEmpty()) sb.append("&labels=").append(enc(i.kind.githubLabel))
        return sb.toString()
    }

    /** File name for the saved report, e.g. sorted-feedback-20261220-101500.txt. */
    fun fileName(stamp: String): String = "sorted-feedback-$stamp.txt"

    /**
     * Where the "Capture a screen" bar sits inside the visible window: centred, [marginPx] from the top or the bottom
     * (clear of the top bar or the bottom tabs), and always fully on screen.
     */
    fun captureBarOffset(windowW: Int, windowH: Int, barW: Int, barH: Int, onTop: Boolean, marginPx: Int): Pair<Int, Int> {
        val x = ((windowW - barW) / 2).coerceAtLeast(0)
        val y = (if (onTop) marginPx else windowH - barH - marginPx).coerceIn(0, (windowH - barH).coerceAtLeast(0))
        return x to y
    }

    /** File name for a captured screen, kept in the app cache until the form closes. */
    fun captureName(millis: Long): String = "capture-$millis.png"

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}
