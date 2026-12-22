package com.shigarui.sorted.rules

import com.shigarui.sorted.storage.BulkRename
import com.shigarui.sorted.storage.BulkRename.Match
import java.util.Locale

object RenamePhrase {

    data class Result(
        val rule: BulkRename.Rule = BulkRename.Rule(),
        val understood: List<String> = emptyList(),
    ) {
        val isEmpty get() = understood.isEmpty()
    }

    private val quoted = Regex("""(?:'([^']+)'|"([^"]+)"|`([^`]+)`)""")
    private val separators = Regex("""[^a-z0-9'".`]+""")
    private val digitWord = mapOf("one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5,
        "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10,
        "eleven" to 11, "twelve" to 12, "thirteen" to 13, "fourteen" to 14, "fifteen" to 15,
        "sixteen" to 16, "seventeen" to 17, "eighteen" to 18, "nineteen" to 19, "twenty" to 20)

    private data class Phrase(val words: List<String>, val lower: String, val quotedText: String?) {
        fun has(vararg ws: String) = ws.any { w ->
            if (' ' in w) lower.contains(" $w ") || lower.endsWith(" $w") || lower.startsWith("$w ")
            else w in words
        }
        fun count(): Int? {
            for (w in words) {
                w.toIntOrNull()?.let { if (it in 1..99) return it }
                digitWord[w]?.let { return it }
            }
            return null
        }
    }

    fun parse(sentence: String): Result {
        var text = sentence.trim()
        if (text.isEmpty()) return Result()

        var quotedText: String? = null
        quoted.find(text)?.let { m ->
            quotedText = m.groupValues.drop(1).firstOrNull { it.isNotEmpty() }
            text = text.removeRange(m.range).trim()
        }

        val lower = text.lowercase(Locale.US)
        val words = lower.split(separators).filter { it.isNotEmpty() }
        val p = Phrase(words, lower, quotedText)

        return tryRemove(p)
            ?: tryReplace(p)
            ?: tryAdd(p)
            ?: tryNumber(p)
            ?: tryClean(p)
            ?: quotedText?.let { removeQuoted(it) }
            ?: Result()
    }

    private fun tryRemove(p: Phrase): Result? {
        if (!p.has("remove", "strip", "delete", "drop", "trim", "cut", "erase", "eliminate", "get rid of")) return null

        if (p.has("parentheses", "parens", "parenthesis", "round brackets")) {
            val includeContent = !p.has("only the parentheses", "only parentheses", "just the parentheses", "brackets themselves")
            val regex = if (includeContent) """\s*\([^()]*\)""" else """[()]"""
            return result(regex, "", "Remove text in (parentheses)")
        }
        if (p.has("square brackets", "brackets") && !p.has("round", "parentheses", "curly")) {
            val includeContent = !p.has("only the brackets", "only brackets", "just the brackets", "brackets themselves")
            val regex = if (includeContent) """\s*\[[^\[\]]*\]""" else """[\[\]]"""
            return result(regex, "", "Remove text in [brackets]")
        }
        if (p.has("curly braces", "braces", "curly brackets")) {
            val regex = """\s*\{[^{}]*\}"""
            return result(regex, "", "Remove text in {braces}")
        }
        val n = p.count()
        if (n != null && p.has("first", "leading", "starting", "start", "beginning")) {
            if (p.has("digit", "digits", "character", "characters", "char", "chars", "number", "numbers")) {
                return result("""^\d{1,$n}""", "", "Remove first $n digits")
            }
        }
        if (n != null && p.has("last", "trailing", "ending", "end")) {
            if (p.has("digit", "digits", "character", "characters", "char", "chars", "number", "numbers")) {
                return result("""\d{1,$n}$""", "", "Remove last $n digits")
            }
        }
        if (n != null && p.has("digit", "digits", "number", "numbers")) {
            return result("""^\d{1,$n}""", "", "Remove first $n digits")
        }
        if (p.has("numbers at the start", "leading numbers", "starting numbers", "numbers from the start", "numbers at the beginning")) {
            return result("""^\d+[\s._-]*""", "", "Remove leading numbers")
        }
        if (p.has("numbers at the end", "trailing numbers", "ending numbers", "numbers from the end")) {
            return result("""[\s._-]*\d+$""", "", "Remove trailing numbers")
        }
        if (p.has("all numbers", "every number", "numbers")) {
            return result("""\d+""", "", "Remove all numbers")
        }
        if (p.has("everything after the dash", "everything after the hyphen", "after the dash", "after the hyphen",
                "everything after -", "after -")) {
            return result("""\s*-.*$""", "", "Remove everything after the dash")
        }
        if (p.has("everything before the dash", "everything before the hyphen", "before the dash", "before the hyphen",
                "everything before -", "before -")) {
            return result("""^.*?-\s*""", "", "Remove everything before the dash")
        }
        if (p.has("everything after the underscore", "after the underscore", "after _")) {
            return result("""\s*_.*$""", "", "Remove everything after the underscore")
        }
        if (p.has("everything before the underscore", "before the underscore", "before _")) {
            return result("""^.*?_\s*""", "", "Remove everything before the underscore")
        }
        if (p.has("spaces", "all spaces", "every space")) {
            return Result(
                rule = BulkRename.Rule(find = " ", replace = "", match = Match.EXACT, tidy = false),
                understood = listOf("Remove all spaces"),
            )
        }
        if (p.has("underscores", "all underscores")) {
            return result("""_+""", "", "Remove underscores")
        }
        if (p.has("dots", "periods", "all dots")) {
            return result("""\.+""", "", "Remove dots")
        }
        if (p.has("dashes", "hyphens", "all dashes")) {
            return result("""-+""", "", "Remove dashes")
        }
        if (p.has("special characters", "special chars", "symbols", "punctuation")) {
            return result("""[^\p{L}\p{N}\s._-]""", "", "Remove special characters")
        }
        if (p.has("extra spaces", "double spaces", "multiple spaces")) {
            return result(""" {2,}""", " ", "Collapse extra spaces", tidy = false)
        }

        p.quotedText?.let { return removeQuoted(it) }

        return null
    }

    private fun removeQuoted(text: String): Result {
        return Result(
            rule = BulkRename.Rule(find = text, replace = "", match = Match.EXACT, tidy = true),
            understood = listOf("Remove \"$text\""),
        )
    }

    private fun tryReplace(p: Phrase): Result? {
        val replaceIdx = p.words.indexOf("replace")
        if (replaceIdx < 0) return null
        val withIdx = p.words.indexOf("with").takeIf { it > replaceIdx } ?: return null

        val findPart = p.words.subList(replaceIdx + 1, withIdx).joinToString(" ")
        val replacePart = p.words.subList(withIdx + 1, p.words.size).joinToString(" ")

        val find = p.quotedText ?: findPart
        val replace = resolveToken(replacePart)

        if (find.isBlank()) return null

        val (actualFind, match) = when (find) {
            "dots", "periods", "." -> "." to Match.SEPARATORS
            "underscores", "_" -> "_" to Match.SEPARATORS
            "dashes", "hyphens", "-" -> "-" to Match.EXACT
            else -> find to Match.EXACT
        }

        return Result(
            rule = BulkRename.Rule(find = actualFind, replace = replace, match = match, tidy = true),
            understood = listOf("Replace \"$actualFind\" with \"$replace\""),
        )
    }

    private fun resolveToken(word: String): String = when (word) {
        "spaces", "space", "a space" -> " "
        "nothing", "empty", "blank", "" -> ""
        "dashes", "dash", "a dash", "hyphens", "hyphen" -> "-"
        "underscores", "underscore", "an underscore" -> "_"
        "dots", "dot", "a dot", "periods", "period" -> "."
        else -> word
    }

    private fun tryAdd(p: Phrase): Result? {
        if (!p.has("add", "insert", "prepend", "append", "put", "prefix", "suffix")) return null
        val text = p.quotedText ?: return null
        return when {
            p.has("at the start", "at the beginning", "before", "to the start", "to the beginning", "prepend", "prefix") ->
                Result(
                    rule = BulkRename.Rule(prefix = text, tidy = false),
                    understood = listOf("Add \"$text\" at the start"),
                )
            p.has("at the end", "after", "to the end", "append", "suffix") ->
                Result(
                    rule = BulkRename.Rule(suffix = text, tidy = false),
                    understood = listOf("Add \"$text\" at the end"),
                )
            else -> Result(
                rule = BulkRename.Rule(prefix = text, tidy = false),
                understood = listOf("Add \"$text\" at the start"),
            )
        }
    }

    private fun tryNumber(p: Phrase): Result? {
        if (!p.has("number", "numbers", "numbered", "numbering", "count", "sequence", "sequential")) return null
        if (p.has("remove", "strip", "delete", "drop")) return null
        return Result(
            rule = BulkRename.Rule(number = true),
            understood = listOf("Add sequential numbers"),
        )
    }

    private fun tryClean(p: Phrase): Result? {
        if (!p.has("clean", "clean up", "cleanup", "tidy", "fix", "normalize", "normalise")) return null
        return Result(
            rule = BulkRename.Rule(find = ".", replace = " ", match = Match.SEPARATORS, tidy = true),
            understood = listOf("Replace dots and underscores with spaces", "Tidy extra spaces"),
        )
    }

    private fun result(regex: String, replace: String, vararg understood: String, tidy: Boolean = true) = Result(
        rule = BulkRename.Rule(find = regex, replace = replace, match = Match.REGEX, tidy = tidy),
        understood = understood.toList(),
    )
}
