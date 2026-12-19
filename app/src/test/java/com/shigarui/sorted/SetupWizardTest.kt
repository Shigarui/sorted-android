package com.shigarui.sorted

import com.shigarui.sorted.ui.ManualContent
import com.shigarui.sorted.ui.SetupStep
import com.shigarui.sorted.ui.WizardMetrics
import org.junit.Assert.assertFalse
import com.shigarui.sorted.ui.retroArchCandidates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupWizardTest {
    @Test fun stepsRunInTheAgreedOrderAndEndWithTheManual() {
        assertEquals(
            listOf("WELCOME", "STORAGE", "ANDROID_DATA", "TRASH", "RETROARCH", "BACKUPS", "FOLLOW_UPS", "DONE"),
            SetupStep.entries.map { it.name },
        )
    }

    @Test fun retroArchFolderNormalStorageFirstThenEachInstalledApp() {
        val r = "/storage/emulated/0"
        assertEquals(listOf("$r/RetroArch"), retroArchCandidates(r, emptyList()))
        assertEquals(
            listOf("$r/RetroArch", "$r/Android/data/com.retroarch.aarch64/files"),
            retroArchCandidates(r, listOf("com.retroarch.aarch64")),
        )
    }

    @Test fun manualHasAGettingStartedChapterWithTheWizardButton() {
        val first = ManualContent.sections.first()
        assertEquals("setup", first.id)
        assertTrue(first.entries.any { it.action == ManualContent.ACTION_SETUP })
        val headings = first.entries.map { it.heading }
        listOf("Storage", "Android/data", "Trash", "RetroArch", "Backups", "Follow-ups", "Help").forEach { word ->
            assertTrue("manual is missing $word", headings.any { it.contains(word) })
        }
    }

    @Test fun shortLandscapePhonesGetTheCompactLayoutHandheldsAndTallPhonesDont() {
        assertTrue(WizardMetrics.forSize(800f, 360f).compact)   // phone in landscape, after bars
        assertFalse(WizardMetrics.forSize(380f, 780f).compact)  // phone in portrait
        assertFalse(WizardMetrics.forSize(960f, 540f).compact)  // DDS / 16:9 handheld
        assertTrue(WizardMetrics.forSize(640f, 440f).compact)   // 4:3 handheld 640x480 minus bars
        assertEquals(4, WizardMetrics.forSize(360f, 700f).outerDp)
    }
}
