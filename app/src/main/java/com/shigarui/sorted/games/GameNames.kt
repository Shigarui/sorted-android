package com.shigarui.sorted.games

/**
 * Reads No-Intro / Redump style names: `Title (Region) (Tags…) [Flags]`.
 * Used to group versions of the same game (1G1R), and to spot one game across consoles (collection report).
 */
object GameNames {
    private val TAG = Regex("\\(([^)]*)\\)|\\[([^]]*)]")

    /** `Super Mario World (USA) (Rev 1)` -> `Super Mario World`. */
    fun title(name: String): String = TAG.replace(name, "").replace(Regex("\\s+"), " ").trim().trimEnd('-', '_', ' ')

    fun tags(name: String): List<String> = TAG.findAll(name).map { (it.groupValues[1].ifEmpty { it.groupValues[2] }).trim() }.toList()

    /** Lower-case title without punctuation or a leading/trailing "The", for comparing games across consoles. */
    fun key(name: String): String {
        var t = title(name).lowercase()
        t = t.replace(Regex(",\\s*the$"), "").replace(Regex("^the\\s+"), "")
        t = t.replace("&", "and").replace(Regex("[^a-z0-9]+"), " ").trim()
        return t
    }

    private val REGION_WORDS = setOf(
        "usa", "europe", "japan", "world", "asia", "australia", "brazil", "canada", "china", "france", "germany",
        "hong kong", "italy", "korea", "netherlands", "spain", "sweden", "taiwan", "uk", "russia", "scandinavia",
    )

    /** Regions named in the tags, e.g. `(USA, Europe)` -> [usa, europe]. */
    fun regions(name: String): List<String> = tags(name).flatMap { t ->
        val parts = t.split(',').map { it.trim().lowercase() }
        if (parts.isNotEmpty() && parts.all { it in REGION_WORDS }) parts else emptyList()
    }

    private val BAD = listOf("beta", "proto", "demo", "sample", "pirate", "aftermarket", "unl", "kiosk", "debug", "promo", "alt")

    /**
     * Tags No-Intro / Redump use for versions of the same release. Any other tag (`(Kaizo)`, `(Randomizer)`,
     * `[by Bob]`) makes a file its own thing for "one version per game".
     */
    private val KNOWN_TAG = Regex(
        "^(rev\\s*[0-9a-z]+|v[0-9.]+[a-z]?|beta( [0-9]+)?|proto( [0-9]+)?|demo|sample|pirate|aftermarket|unl|kiosk|debug|promo|alt( [0-9]+)?|" +
            "virtual console|switch online|classic mini|disc [0-9]+|track [0-9]+|program|[0-9]{4}-[0-9]{2}-[0-9]{2}|" +
            "(en|ja|fr|de|es|it|nl|pt|sv|no|da|fi|zh|ko|pl|ru|cs|hu|el|tr|ca|ar|he)(\\+(en|ja|fr|de|es|it|nl|pt|sv|no|da|fi|zh|ko|pl|ru))*(,(en|ja|fr|de|es|it|nl|pt|sv|no|da|fi|zh|ko|pl|ru|cs|hu|el|tr|ca|ar|he))*|" +
            "!|b[0-9]*|o[0-9]*|a[0-9]*|f[0-9]*|u|j|e)$",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Hacks, translations, patched and fan-made versions: never grouped with the original, never removed.
     * Spotted by a tag (`(Hack)`, `[h1]`, `[T+Eng]`, `(Translated)`, `(Patched)`, `(Kaizo)`, `(Randomizer)`…) or by
     * those words anywhere in the name.
     */
    fun isModified(name: String): Boolean {
        val lower = name.lowercase()
        if (Regex("\\[(h|t|p)[0-9a-z+ -]*]|\\[t[+-]", RegexOption.IGNORE_CASE).containsMatchIn(name)) return true
        return listOf("hack", "translat", "patched", "randomizer", "romhack", "kaizo", "improvement", "restoration", "fan ", "redux", "mod)", "(mod", "msu").any { it in lower }
    }

    /** Tags that aren't standard No-Intro/Redump release tags (kept in the grouping key). */
    fun unknownTags(name: String): List<String> = tags(name).filter { t ->
        val parts = t.split(',').map { it.trim().lowercase() }
        !(parts.isNotEmpty() && parts.all { it in REGION_WORDS }) && !KNOWN_TAG.matches(t.trim())
    }.map { it.lowercase() }

    /** Rev number (`Rev 2` -> 2, `Rev A` -> 1, `v1.1` -> 11), 0 when none. */
    fun revision(name: String): Int {
        for (t in tags(name)) {
            Regex("^rev\\s*([0-9]+)$", RegexOption.IGNORE_CASE).find(t)?.let { return it.groupValues[1].toInt() }
            Regex("^rev\\s*([a-z])$", RegexOption.IGNORE_CASE).find(t)?.let { return it.groupValues[1].lowercase()[0] - 'a' + 1 }
            Regex("^v([0-9]+)\\.([0-9]+)$", RegexOption.IGNORE_CASE).find(t)?.let { return it.groupValues[1].toInt() * 10 + it.groupValues[2].toInt() }
        }
        return 0
    }

    fun isBad(name: String): Boolean = tags(name).any { t -> val l = t.lowercase(); BAD.any { b -> l == b || l.startsWith("$b ") } } ||
        Regex("\\[(b|h|t|f|o)[0-9]*]", RegexOption.IGNORE_CASE).containsMatchIn(name)

    /**
     * Ranks versions of one game for "keep one": good dumps first, then the first preferred region it has,
     * then the highest revision. Lower is better.
     */
    fun rank(name: String, preferredRegions: List<String>): Triple<Int, Int, Int> {
        val regs = regions(name)
        val pref = preferredRegions.map { it.lowercase().trim() }
        val regionRank = regs.mapNotNull { r -> pref.indexOf(r).takeIf { it >= 0 } }.minOrNull() ?: pref.size
        return Triple(if (isBad(name)) 1 else 0, regionRank, -revision(name))
    }

    /** Picks the version to keep from [names]. */
    fun pickKeeper(names: List<String>, preferredRegions: List<String>): String =
        names.minWithOrNull(compareBy<String>({ rank(it, preferredRegions).first }, { rank(it, preferredRegions).second }, { rank(it, preferredRegions).third }, { it.length }))
            ?: names.first()
}
