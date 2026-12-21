package com.shigarui.sorted

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLDecoder

class FeedbackReportTest {
    private val base = FeedbackReport.Input(
        kind = FeedbackReport.Kind.PROBLEM,
        title = "Move to NAS stops at 99%",
        details = "Big folders never finish.",
        steps = "1. Pick a folder\n2. Move to NAS",
        appVersion = "1.0.26",
        device = "Android 14 (SDK 34) · AYN Odin 2",
        screenshotCount = 2,
        log = "I/Transfer: Move of 'Games' started",
        removed = mapOf("IP address" to 3),
    )

    @Test
    fun subjectNamesVersionKindAndTitle() {
        assertEquals("[Sorted 1.0.26] Problem: Move to NAS stops at 99%", FeedbackReport.subject(base))
        assertEquals("[Sorted 1.0.26] Feature request: (no title)", FeedbackReport.subject(base.copy(kind = FeedbackReport.Kind.FEATURE, title = " ")))
    }

    @Test
    fun bodyHasTheUsersTextScreenshotsPrivacyNoteAndLog() {
        val b = FeedbackReport.body(base)
        assertTrue(b.contains("Big folders never finish."))
        assertTrue(b.contains("Steps to reproduce:\n1. Pick a folder"))
        assertTrue(b.contains("Screenshots attached: 2"))
        assertTrue(b.contains("(3 IP address)"))
        assertTrue(b.contains("== Activity log ==\nI/Transfer: Move of 'Games' started"))
    }

    @Test
    fun bodyWithoutLogSaysSoAndOmitsEmptySections() {
        val b = FeedbackReport.body(base.copy(log = "", steps = "", screenshotCount = 0))
        assertTrue(b.contains("Activity log: not included."))
        assertFalse(b.contains("Steps to reproduce"))
        assertFalse(b.contains("Screenshots attached"))
        assertFalse(b.contains("== Activity log =="))
    }

    @Test
    fun githubLinkIsPrefilledLabelledAndNeverCarriesTheLog() {
        val url = FeedbackReport.githubIssueUrl(base)
        assertTrue(url.startsWith(FeedbackReport.ISSUES_URL + "?title="))
        assertTrue(url.endsWith("&labels=bug"))
        val query = url.substringAfter('?').split('&').associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
        assertEquals("Problem: Move to NAS stops at 99%", query["title"])
        assertTrue(query.getValue("body").contains("Big folders never finish."))
        assertTrue(query.getValue("body").contains("Attach the report file from Download/Sorted and the screenshots"))
        assertFalse(query.getValue("body").contains("I/Transfer"))
        assertFalse(url.contains("+"))
    }

    @Test
    fun githubLinkStaysShortForLongReportsAndOtherHasNoLabel() {
        val url = FeedbackReport.githubIssueUrl(base.copy(kind = FeedbackReport.Kind.OTHER, details = "x".repeat(20_000)))
        assertTrue(url.length < 8000)
        assertFalse(url.contains("&labels="))
    }

    @Test
    fun manualExplainsFeedbackAndWhatIsRemoved() {
        val manual = com.shigarui.sorted.ui.ManualContent
        for (query in listOf("Send feedback", "report a problem", "screenshots", "privacy", "tailscale-ip")) {
            assertTrue(query, manual.filterSections(query).any { it.id == "themes_diag" })
        }
    }
    @Test
    fun captureBarSitsCentredAboveTheTabsOrBelowTheTopBar() {
        assertEquals(100 to 820, FeedbackReport.captureBarOffset(720, 1000, 520, 100, onTop = false, marginPx = 80))
        assertEquals(100 to 64, FeedbackReport.captureBarOffset(720, 1000, 520, 100, onTop = true, marginPx = 64))
    }

    @Test
    fun captureBarStaysOnScreenWhenTheWindowIsSmall() {
        // Short landscape window: the margin would push it off the top, so it is clamped.
        assertEquals(0 to 0, FeedbackReport.captureBarOffset(400, 150, 600, 140, onTop = false, marginPx = 88))
        assertEquals(0 to 10, FeedbackReport.captureBarOffset(400, 150, 600, 140, onTop = true, marginPx = 88))
        // Taller than the window: pinned to the top.
        assertEquals(0 to 0, FeedbackReport.captureBarOffset(400, 100, 400, 140, onTop = true, marginPx = 20))
    }

    @Test
    fun captureFilesArePngsNamedByTime() {
        assertEquals("capture-1734700000000.png", FeedbackReport.captureName(1734700000000))
    }

    @Test
    fun manualExplainsCaptureAScreen() {
        val manual = com.shigarui.sorted.ui.ManualContent
        for (query in listOf("Capture a screen", "press Select")) {
            assertTrue(query, manual.filterSections(query).any { it.id == "themes_diag" })
        }
    }
}
