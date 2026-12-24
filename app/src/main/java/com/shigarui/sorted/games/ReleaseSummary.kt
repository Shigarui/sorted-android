package com.shigarui.sorted.games

/** A short plain-text "what's new" taken from the publisher's own release notes. Nothing is rewritten or guessed. */
internal object ReleaseSummary {
    private const val LINE = 110
    private val comment = Regex("<!--.*?(-->|$)", RegexOption.DOT_MATCHES_ALL)
    private val code = Regex("```.*?(```|$)", RegexOption.DOT_MATCHES_ALL)
    private val image = Regex("!\\[[^\\]]*\\]\\([^)]*\\)")
    private val link = Regex("\\[([^\\]]*)\\]\\([^)]*\\)")
    private val tag = Regex("</?[a-zA-Z][^>]*>")
    private val credit = Regex("\\s+(by\\s+@\\S+.*|in\\s+https?://\\S+.*)$")
    private val trailer = Regex("\\s*\\((?:#\\d+|https?://[^)]*)\\)")
    private val hash = Regex("^`?[0-9a-f]{7,40}`?\\s*[-:]?\\s+")
    private val bullet = Regex("^(?:[-*+•]|\\d+[.)])\\s+")
    private val change = Regex("what.?s (new|changed)|change ?log|changes|highlights|new features|commits|fixe[sd]|improvements", RegexOption.IGNORE_CASE)
    private val noise = Regex("^(full changelog|sha-?256|sha-?1|md5|checksums?|downloads?|assets|new contributors|\\*\\*full changelog)\\b", RegexOption.IGNORE_CASE)
    private val newcomer = Regex("made their first contribution", RegexOption.IGNORE_CASE)

    private class Line(val text: String, val bullet: Boolean, val heading: Boolean)

    private fun line(raw: String): Line? {
        var s = raw.trim().trimStart('>').trim()
        if (s.startsWith("|") || s.length >= 3 && s.all { it in "-=*_ " }) return null
        val heading = s.startsWith("#") || Regex("^<h[1-6]", RegexOption.IGNORE_CASE).containsMatchIn(s) ||
            s.startsWith("**") && s.trimEnd(':').endsWith("**") && s.count { it == '*' } == 4
        s = s.trimStart('#').trim()
        val item = bullet.containsMatchIn(s)
        s = s.replace(bullet, "").replace(image, "").replace(link, "$1").replace(tag, "")
            .replace(hash, "").replace(credit, "").replace(trailer, "")
            .replace("**", "").replace("__", "").replace("`", "")
            .replace(Regex("(?<!\\w)[*_](\\S[^*_]*)[*_](?!\\w)"), "$1")
            .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace(Regex("\\s+"), " ").trim()
        if (s.none { it.isLetter() } || s.startsWith("http") || noise.containsMatchIn(s) || newcomer.containsMatchIn(s)) return null
        return Line(s, item, heading)
    }

    private fun clip(s: String): String =
        if (s.length <= LINE) s else s.take(LINE - 1).substringBeforeLast(' ').trimEnd(',', '.', ';', ':', ' ') + "…"

    /** Up to [max] short lines, or empty when the notes say nothing useful. Changes listed under a heading win. */
    fun of(notes: String, max: Int = 2): List<String> {
        val lines = notes.replace(comment, "").replace(code, "").lines().mapNotNull(::line)
        val start = lines.indexOfFirst { it.heading && change.containsMatchIn(it.text) }
        val pool = if (start >= 0) lines.drop(start + 1) else lines
        val picked = pool.filter { it.bullet }.ifEmpty { pool.filter { !it.heading }.take(1) }
        return picked.map { clip(it.text) }.distinct().take(max)
    }
}
