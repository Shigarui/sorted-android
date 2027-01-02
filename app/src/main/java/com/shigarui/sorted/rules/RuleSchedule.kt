package com.shigarui.sorted.rules

import com.shigarui.sorted.AppLog
import com.shigarui.sorted.data.FolderSortConfigEntity
import com.shigarui.sorted.data.SortRuleEntity
import com.shigarui.sorted.data.TriggerMode
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale

/**
 * A rule's or folder's own schedule. [text] is what the database, backups and the Markdown file hold
 * (`every 6h`, `daily 02:00`), so it stays readable and editable by hand. Blank text means "no schedule of its own".
 */
sealed interface RuleSchedule {
    val text: String
    fun label(is24Hour: Boolean): String

    /** The first moment after [ms] this schedule asks for a run. */
    fun nextAfter(ms: Long, zone: ZoneId): Long

    data class Every(val minutes: Int) : RuleSchedule {
        override val text = when {
            minutes % DAY == 0 -> "every ${minutes / DAY}d"
            minutes % 60 == 0 -> "every ${minutes / 60}h"
            else -> "every ${minutes}m"
        }

        override fun label(is24Hour: Boolean) = when (minutes) {
            DAY -> "Every 24h"
            7 * DAY -> "Every week"
            else -> text.replaceFirstChar { it.uppercase() }
        }

        override fun nextAfter(ms: Long, zone: ZoneId) = ms + minutes * 60_000L
    }

    data class Daily(val hour: Int, val minute: Int) : RuleSchedule {
        override val text = String.format(Locale.US, "daily %02d:%02d", hour, minute)

        override fun label(is24Hour: Boolean) = "Daily " + timeLabel(is24Hour)

        fun timeLabel(is24Hour: Boolean): String =
            if (is24Hour) String.format(Locale.US, "%02d:%02d", hour, minute)
            else String.format(Locale.US, "%d:%02d %s", (hour + 11) % 12 + 1, minute, if (hour < 12) "AM" else "PM")

        override fun nextAfter(ms: Long, zone: ZoneId): Long {
            val day = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
            val at = LocalTime.of(hour, minute)
            val today = day.atTime(at).atZone(zone).toInstant().toEpochMilli()
            return if (today > ms) today else day.plusDays(1).atTime(at).atZone(zone).toInstant().toEpochMilli()
        }
    }

    companion object {
        private const val DAY = 1440
        private const val MIN_MINUTES = 15 // Android's own floor for repeating background work
        private const val MAX_MINUTES = 30 * DAY
        private val EVERY = Regex("""every\s+(\d{1,5})\s*([mhd])""")
        private val DAILY = Regex("""daily\s+(\d{1,2}):(\d{2})""")

        /** Null for blank or unreadable text; those follow the folder, then the app-wide interval. */
        fun parse(raw: String): RuleSchedule? {
            val s = raw.trim().lowercase(Locale.US)
            EVERY.matchEntire(s)?.let { m ->
                val per = when (m.groupValues[2]) { "d" -> DAY; "h" -> 60; else -> 1 }
                return Every((m.groupValues[1].toLong() * per).coerceIn(MIN_MINUTES.toLong(), MAX_MINUTES.toLong()).toInt())
            }
            DAILY.matchEntire(s)?.let { m ->
                val h = m.groupValues[1].toInt()
                val min = m.groupValues[2].toInt()
                if (h < 24 && min < 60) return Daily(h, min)
            }
            return null
        }

        /** [raw] in its standard spelling, or blank when it can't be read. For text from a file somebody may have edited. */
        fun clean(raw: String): String {
            if (raw.isBlank()) return ""
            return parse(raw)?.text ?: "".also { AppLog.w("Rules", "Ignored a schedule that isn't 'every 6h' or 'daily 02:00'") }
        }
    }
}

/** Works out which rules with their own schedule are due. Pure, so it is unit-tested. */
object RuleTimes {
    /** When a rule last had its turn (or got its schedule), and the schedule that applied then. */
    data class Mark(val schedule: String, val at: Long)

    data class Plan(val marks: Map<String, Mark>, val due: Set<String>, val nextAt: Long?)

    /** The rule's own schedule, else its folder's, else null for the app-wide interval. */
    fun effective(rule: SortRuleEntity, configs: Map<String, FolderSortConfigEntity>): RuleSchedule? =
        if (rule.trigger != TriggerMode.SCHEDULED) null
        else RuleSchedule.parse(rule.schedule) ?: configs[rule.folderKey()]?.let { RuleSchedule.parse(it.schedule) }

    /** Rules the app-wide pass runs: Scheduled ones without a schedule of their own, and Instant ones to catch up. */
    fun appWide(rules: List<SortRuleEntity>, configs: Map<String, FolderSortConfigEntity>): Set<String> =
        rules.filter { it.trigger != TriggerMode.MANUAL && effective(it, configs) == null }.mapTo(hashSetOf()) { it.id }

    /**
     * A new, changed or switched-back-on schedule counts from [now], so choosing a time that has already passed today
     * waits for tomorrow. Runs missed while the phone was off happen once, as soon as possible.
     */
    fun plan(
        rules: List<SortRuleEntity>,
        configs: Map<String, FolderSortConfigEntity>,
        marks: Map<String, Mark>,
        now: Long,
        zone: ZoneId,
    ): Plan {
        val kept = linkedMapOf<String, Mark>()
        val due = linkedSetOf<String>()
        var next: Long? = null
        for (rule in rules) {
            if (!rule.enabled || !RuleMatcher.isFolderAutoSortEnabled(rule.srcStorage, rule.sourcePath, configs)) continue
            val schedule = effective(rule, configs) ?: continue
            val mark = marks[rule.id]?.takeIf { it.schedule == schedule.text && it.at <= now } ?: Mark(schedule.text, now)
            kept[rule.id] = mark
            val at = schedule.nextAfter(mark.at, zone)
            if (at <= now) due += rule.id
            next = minOf(next ?: at, at)
        }
        return Plan(kept, due, next)
    }
}
