package com.shigarui.sorted

import com.shigarui.sorted.data.FolderSortConfigEntity
import com.shigarui.sorted.data.RulesMarkdownSync
import com.shigarui.sorted.data.SortRuleEntity
import com.shigarui.sorted.data.TriggerMode
import com.shigarui.sorted.rules.RulePhrase
import com.shigarui.sorted.rules.RuleSchedule
import com.shigarui.sorted.rules.RuleTimes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class RuleScheduleTest {
    private val zone = ZoneId.of("America/New_York")
    private fun at(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()

    private fun rule(id: String, schedule: String = "", trigger: TriggerMode = TriggerMode.SCHEDULED, folder: String = "/a") =
        SortRuleEntity(id = id, name = id, sourcePath = folder, matchPattern = "*", destPath = "/out", triggerMode = trigger.name, schedule = schedule)

    private fun folder(schedule: String = "", on: Boolean = true) =
        mapOf("LOCAL:/a" to FolderSortConfigEntity("LOCAL:/a", "LOCAL", "/a", "a", autoSortEnabled = on, schedule = schedule))

    private fun plan(now: Long, marks: Map<String, RuleTimes.Mark>, vararg rules: SortRuleEntity, configs: Map<String, FolderSortConfigEntity> = emptyMap()) =
        RuleTimes.plan(rules.toList(), configs, marks, now, zone)

    @Test fun textIsReadForgivinglyAndWrittenOneWay() {
        assertEquals("every 6h", RuleSchedule.clean(" Every 360m "))
        assertEquals("every 1d", RuleSchedule.clean("every 24h"))
        assertEquals("daily 02:05", RuleSchedule.clean("daily 2:05"))
        assertEquals("every 15m", RuleSchedule.clean("every 1m"))
        assertEquals("every 30d", RuleSchedule.clean("every 99999d"))
        for (bad in listOf("", "daily 24:00", "daily 12:60", "every h", "sometimes")) assertEquals("", RuleSchedule.clean(bad))
        assertEquals("Daily 12:00 AM", RuleSchedule.Daily(0, 0).label(false))
        assertEquals("Daily 12:30 PM", RuleSchedule.Daily(12, 30).label(false))
        assertEquals("Daily 23:05", RuleSchedule.Daily(23, 5).label(true))
        assertEquals("Every week", RuleSchedule.Every(10080).label(true))
    }

    @Test fun ruleWinsThenFolderThenAppWide() {
        val rules = listOf(rule("own", "every 1h"), rule("folder"), rule("other", folder = "/b"), rule("instant", trigger = TriggerMode.INSTANT), rule("manual", trigger = TriggerMode.MANUAL))
        val configs = folder("daily 02:00")
        assertEquals("every 1h", RuleTimes.effective(rules[0], configs)?.text)
        assertEquals("daily 02:00", RuleTimes.effective(rules[1], configs)?.text)
        assertEquals(setOf("other", "instant"), RuleTimes.appWide(rules, configs))
        assertEquals(setOf("own", "folder"), plan(0, emptyMap(), *rules.toTypedArray(), configs = configs).marks.keys)
    }

    @Test fun aTimeAlreadyPastTodayWaitsForTomorrowThenRunsOncePerDay() {
        val r = rule("r", "daily 02:00")
        val first = plan(at("2027-01-02T15:00:00"), emptyMap(), r)
        assertTrue(first.due.isEmpty())
        assertEquals(at("2027-01-03T02:00:00"), first.nextAt)
        assertTrue(plan(at("2027-01-03T01:59:59"), first.marks, r).due.isEmpty())
        val now = at("2027-01-03T02:07:00")
        assertEquals(setOf("r"), plan(now, first.marks, r).due)
        val after = plan(now + 1, mapOf("r" to RuleTimes.Mark("daily 02:00", now)), r)
        assertTrue(after.due.isEmpty())
        assertEquals(at("2027-01-04T02:00:00"), after.nextAt)
    }

    @Test fun missedRunsHappenOnce() {
        val r = rule("r", "every 1h")
        val now = at("2027-01-05T12:00:00")
        assertEquals(setOf("r"), plan(now, mapOf("r" to RuleTimes.Mark("every 1h", at("2027-01-02T12:00:00"))), r).due)
        assertEquals(now + 3_600_000, plan(now, mapOf("r" to RuleTimes.Mark("every 1h", now)), r).nextAt)
    }

    @Test fun changedOrSwitchedBackOnSchedulesStartOver() {
        val now = at("2027-01-05T15:00:00")
        val old = mapOf("r" to RuleTimes.Mark("every 1h", at("2027-01-05T02:00:00")))
        assertTrue(plan(now, old, rule("r", "daily 14:00")).due.isEmpty())
        val off = plan(now, old, rule("r", "every 1h").copy(enabled = false))
        assertTrue(off.marks.isEmpty() && off.nextAt == null)
        assertTrue(plan(now, old, rule("r", "every 1h"), configs = folder(on = false)).marks.isEmpty())
        // A clock set back must not leave the rule waiting for the old, later time.
        assertEquals(now + 3_600_000, plan(now, mapOf("r" to RuleTimes.Mark("every 1h", now + 999_999_999)), rule("r", "every 1h")).nextAt)
    }

    @Test fun dailyKeepsItsClockTimeAcrossDaylightSaving() {
        assertEquals(at("2027-03-14T08:00:00"), RuleSchedule.Daily(8, 0).nextAfter(at("2027-03-13T08:00:00"), zone))
        assertEquals(23 * 3_600_000L, at("2027-03-14T08:00:00") - at("2027-03-13T08:00:00"))
        // 02:30 doesn't exist that night: it runs at 03:30, once.
        val gap = RuleSchedule.Daily(2, 30).nextAfter(at("2027-03-14T00:00:00"), zone)
        assertEquals(at("2027-03-14T03:30:00"), gap)
        assertEquals(at("2027-03-15T02:30:00"), RuleSchedule.Daily(2, 30).nextAfter(gap, zone))
        val twice = RuleSchedule.Daily(1, 30).nextAfter(at("2027-11-07T00:00:00"), zone)
        assertEquals(at("2027-11-08T01:30:00"), RuleSchedule.Daily(1, 30).nextAfter(twice, zone))
    }

    @Test fun markdownKeepsSchedulesAndOldFilesStillRead() {
        val configs = folder("every 6h").values.toList()
        val md = RulesMarkdownSync.render(listOf(rule("r", "daily 02:00")), configs)
        val back = RulesMarkdownSync.parse(md)
        assertEquals("daily 02:00", back.rules.single().schedule)
        assertEquals("every 6h", back.folderConfigs.single().schedule)
        val edited = RulesMarkdownSync.parse(md.replace("daily 02:00`", "whenever`").replace(" | schedule: every 6h\n", "\n"))
        assertEquals("", edited.rules.single().schedule)
        assertEquals("", edited.folderConfigs.single().schedule)
    }

    @Test fun plainWordsSetTheSchedule() {
        fun read(s: String) = RulePhrase.parse(s)
        assertEquals("every 6h", read("move pdfs to Documents every 6 hours").schedule)
        assertEquals("every 7d", read("delete zips weekly").schedule)
        assertEquals("daily 03:00", read("delete zips every day at 3am").schedule)
        assertEquals("daily 00:15", read("delete zips daily at 12:15 am").schedule)
        assertEquals("daily 22:30", read("delete zips every night at 22:30").schedule)
        assertEquals("daily 02:00", read("delete zips nightly").schedule)
        assertEquals("every 1d", read("delete zips older than 30 days daily").schedule)
        assertEquals(TriggerMode.SCHEDULED, read("delete zips every 2 weeks").trigger)
        assertNull(read("delete zips older than 30 days").schedule)
        assertNull(read("move pdfs to Documents").schedule)
    }
}
