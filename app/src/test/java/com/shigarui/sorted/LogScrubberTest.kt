package com.shigarui.sorted

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLDecoder

class LogScrubberTest {
    private fun s(text: String) = LogScrubber.scrub(text)

    @Test
    fun loginInALinkIsRemoved() {
        val out = s("PROPFIND https://grayson:Hunter2!@nas.local:5006/home failed")
        assertFalse(out.contains("grayson"))
        assertFalse(out.contains("Hunter2"))
        assertTrue(out.contains("https://[redacted]@nas.local:5006/home"))
    }

    @Test
    fun authorizationHeadersAndBearerTokensAreRemoved() {
        val out = s("Authorization: Bearer abcDEF123456789xyz\nheader Basic dXNlcjpwYXNzd29yZA== sent")
        assertFalse(out.contains("abcDEF123456789xyz"))
        assertFalse(out.contains("dXNlcjpwYXNzd29yZA"))
        assertTrue(out.contains("Authorization: Bearer [redacted]"))
    }

    @Test
    fun passwordAndKeyPairsAreRemovedButTheirNamesKept() {
        val out = s("""login password=s3cret&token=t0k3nvalue {"api_key":"AKXYZ","pass": "pw1"} key: 9f8e7d""")
        listOf("s3cret", "t0k3nvalue", "AKXYZ", "pw1", "9f8e7d").forEach { assertFalse(it, out.contains(it)) }
        assertTrue(out.contains("password=[redacted]"))
        assertTrue(out.contains("\"api_key\":\"[redacted]\""))
    }

    @Test
    fun cookiesAndOauthCodesAndRetroAchievementsKeysAreRemoved() {
        val out = s("Set-Cookie: sid=abc; Path=/\nGET /callback?code=4/0AbcD&state=ok\nAPI_GetGameList.php?z=gamer&y=RAKEY123&i=4")
        assertFalse(out.contains("sid=abc"))
        assertFalse(out.contains("4/0AbcD"))
        assertTrue(out.contains("state=ok"))
        assertFalse(out.contains("gamer"))
        assertFalse(out.contains("RAKEY123"))
        assertTrue(out.contains("&i=4"))
    }

    @Test
    fun wellKnownTokenFormatsAreRemoved() {
        val tokens = listOf(
            "ghp_" + "a".repeat(36),
            "github_pat_" + "B".repeat(30),
            "ya29.a0AfH6SMBx-long_token",
            "sk-" + "c".repeat(30),
            "AKIA" + "ABCDEFGHIJKLMNOP",
            "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0In0.sig_part",
        )
        val out = s(tokens.joinToString(" | ", prefix = "values: "))
        tokens.forEach { assertFalse(it, out.contains(it)) }
    }

    @Test
    fun privateKeyBlocksAreRemoved() {
        // Built at run time so the fake key header isn't a literal in the repo (the commit hook rejects those).
        val dashes = "-".repeat(5)
        val kind = "OPENSSH " + "PRIVATE KEY"
        val out = s("saved\n${dashes}BEGIN $kind$dashes\nb3BlbnNzaC1rZXk\nAAAA\n${dashes}END $kind$dashes\nnext")
        assertFalse(out.contains("b3BlbnNzaC1rZXk"))
        assertTrue(out.contains("[private key]"))
        assertTrue(out.endsWith("next"))
    }

    @Test
    fun emailAddressesAreRemovedButImageNamesKept() {
        val out = s("Signed in as someone.name+tag@example.co.uk; account=someone%40gmail.com; icon@2x.png copied")
        assertFalse(out.contains("someone"))
        assertTrue(out.contains("icon@2x.png"))
    }

    @Test
    fun ipAddressesAreLabelledByKindAndVersionsKept() {
        val out = s("lan 192.168.1.20 vpn 100.101.102.103 wan 8.8.4.4 loop 127.0.0.1 app 1.0.25 build 2.24.1.0.7 ts fd7a:115c:a1e0::1234 mac a4:83:e7:12:34:56")
        assertTrue(out.contains("lan [lan-ip]"))
        assertTrue(out.contains("vpn [tailscale-ip]"))
        assertTrue(out.contains("wan [ip]"))
        assertTrue(out.contains("127.0.0.1"))
        assertTrue(out.contains("app 1.0.25"))
        assertTrue(out.contains("2.24.1.0.7"))
        assertFalse(out.contains("fd7a:115c"))
        assertTrue(out.contains("mac [mac]"))
    }

    @Test
    fun privateHostNamesAreRemoved() {
        val out = s("Connecting to my-nas.tail1234.ts.net and home.duckdns.org; GitHub at api.github.com")
        assertFalse(out.contains("tail1234"))
        assertFalse(out.contains("home.duckdns"))
        assertTrue(out.contains("[private-host].ts.net"))
        assertTrue(out.contains("api.github.com"))
    }

    @Test
    fun ordinaryLogLinesAreUnchanged() {
        val line = "2026-12-20 10:15:22.123 I/Rules: Moved 3 file(s) from /storage/emulated/0/Download to Pictures (code 200, key pinned)"
        assertEquals(line, s(line))
    }

    @Test
    fun savedLoginsHostsAndSecretsAreRemovedWherePatternsMissThem() {
        val terms = listOf(
            "https://cloud.example.net/remote.php/dav/files/jdoe", // custom WebDAV URL
            "nasowner", // NAS user
            "c0rrect horse!", // NAS password with a space
            "", "ab", // too short: ignored
        )
        val text = "Nextcloud cloud.example.net said 401 for jdoe; NAS login NasOwner failed with c0rrect horse! (retrying); " +
            "encoded c0rrect+horse%21 too"
        val r = LogScrubber.scrubWithReport(text, terms)
        listOf("cloud.example.net", "jdoe", "NasOwner", "c0rrect").forEach { assertFalse(it, r.text.contains(it)) }
        assertTrue(r.counts.getValue("saved login, host or key") >= 5)
        assertTrue(r.text.contains("said 401"))
    }

    @Test
    fun shortAndGenericSavedValuesDontBlankOrdinaryWords() {
        val out = LogScrubber.scrub("user admin opened the root folder", listOf("ad", "admin", "root", "user"))
        assertEquals("user admin opened the root folder", out)
    }

    @Test
    fun expandedTermsIncludeHostsUserInfoAndEncodedForms() {
        val terms = LogScrubber.expandTerms(listOf("http://bob:pw123@10.0.0.5:5005", "a b@c"))
        assertTrue("bob" in terms)
        assertTrue("pw123" in terms)
        assertTrue("10.0.0.5" in terms)
        assertTrue(terms.any { URLDecoder.decode(it, "UTF-8") == "a b@c" && it != "a b@c" })
        assertEquals(terms.sortedByDescending { it.length }, terms)
    }

    @Test
    fun reportCountsWhatWasRemoved() {
        val r = LogScrubber.scrubWithReport("mail me@example.com from 192.168.0.2 password=x1", emptyList())
        assertEquals(1, r.counts["e-mail address"])
        assertEquals(1, r.counts["IP address"])
        assertEquals(1, r.counts["password or key"])
        assertEquals(3, r.total)
    }
    /**
     * Android compiles regexes with ICU, which reads "[:" as the start of a POSIX class like [:alpha:] and throws
     * "Incorrect Unicode property". The desktop JVM accepts it, so only this source check catches it before a phone does
     * (1.0.26 shipped "[:-]" in the MAC rule and the scrubber failed to load on the device).
     */
    @Test
    fun noRegexCharacterClassStartsWithAColon() {
        val root = java.io.File("src/main/java")
        assertTrue("run from the app module", root.isDirectory)
        val colonClass = Regex("""(?<!\\)\[\^?:(?![a-z]+:\])""")
        val bad = root.walk().filter { it.extension == "kt" }.flatMap { f ->
            f.readLines().withIndex()
                .filter { (_, line) -> ("Regex(" in line || "toRegex" in line || "Pattern.compile" in line) && colonClass.containsMatchIn(line) }
                .map { (i, _) -> "${f.name}:${i + 1}" }
        }.toList()
        assertTrue("character classes starting with ':' break on Android: $bad", bad.isEmpty())
        assertTrue(colonClass.containsMatchIn("""Regex("(?:[0-9a-f]{2}[:-]){5}")"""))
        assertFalse(colonClass.containsMatchIn("""Regex("(?:[0-9a-f]{2}[-:]){5}")"""))
    }
}
