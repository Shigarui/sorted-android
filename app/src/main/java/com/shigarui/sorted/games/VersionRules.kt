package com.shigarui.sorted.games

/** Never guess ordering for an unrecognized suffix, a commit hash or unrelated version schemes. */
internal object VersionRules {
    private val named = Regex("""(?i)^(?:(?:release|stable|android|version|beta|nightly|alpha)[ /_-]*)?v?(\d+(?:[._]\d+){1,5})(?:[-. ]?(alpha|beta|rc|preview)[-. ]?(\d*))?(?:\+[0-9a-z.-]+)?$""")
    private val dated = Regex("""(?i)^(?:nightly[-_ ])?(\d{4})[-_]?(\d\d)[-_]?(\d\d)$""")
    private val build = Regex("""(?i)^(?:v|build[-_ ]?)?(\d{1,12})([a-z]?)$""")
    private data class Parsed(val family: String, val values: List<Long>)

    private fun parse(raw: String): Parsed? {
        val v = raw.trim().lowercase()
        if (v.length !in 1..128) return null
        dated.matchEntire(v)?.groupValues?.let {
            val date = runCatching { java.time.LocalDate.of(it[1].toInt(), it[2].toInt(), it[3].toInt()) }.getOrNull()
                ?: return null
            return Parsed("date", listOf(date.toEpochDay()))
        }
        build.matchEntire(v)?.groupValues?.let {
            return Parsed("build", listOf(it[1].toLong(), it[2].firstOrNull()?.code?.toLong() ?: 0L))
        }
        val parts = named.matchEntire(v)?.groupValues ?: return null
        val base = parts[1].split('.', '_').map { it.toLongOrNull() ?: return null }
        val stage = when (parts[2]) {
            "alpha" -> 1L
            "beta", "preview" -> 2L
            "rc" -> 3L
            else -> when {
                v.startsWith("beta") -> 2L
                v.startsWith("alpha") -> 1L
                v.startsWith("nightly") -> return null
                else -> 4L
            }
        }
        val number = parts[3].ifEmpty { "0" }.toLongOrNull() ?: return null
        return Parsed("version", base + List(6 - base.size) { 0L } + listOf(stage, number))
    }

    fun compare(tag: String, installed: String?): Int? {
        val a = parse(tag) ?: return null
        val b = parse(installed ?: return null) ?: return null
        if (a.family != b.family) return null
        for (i in a.values.indices) {
            val result = a.values[i].compareTo(b.values[i])
            if (result != 0) return result
        }
        return 0
    }

    fun blocked(pin: String?, skipped: String?, releaseKey: String?): String? = when {
        pin != null -> "Pinned · $pin"
        skipped != null && skipped == releaseKey -> "Skipped release"
        else -> null
    }
}
