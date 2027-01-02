package com.shigarui.sorted.ui

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.shigarui.sorted.App
import com.shigarui.sorted.data.FolderSortConfigEntity
import com.shigarui.sorted.rules.RuleSchedule

private val EVERY_CHOICES = listOf(15, 30, 60, 360, 720, 1440, 10080)

@Composable
fun is24Hour(): Boolean = DateFormat.is24HourFormat(LocalContext.current)

/** The interval from Settings, as words. */
fun appWideScheduleLabel(): String = RuleSchedule.Every(App.prefs.scheduleMinutes).label(true)

/** Default / Every… / Daily at…, for one rule or one folder. [value] is [RuleSchedule.text]; blank means the default. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SchedulePicker(value: String, defaultName: String, defaultLabel: String, onChange: (String) -> Unit) {
    val schedule = RuleSchedule.parse(value)
    val is24 = is24Hour()
    var pickTime by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(schedule == null, { onChange("") }, label = { Text(defaultName) })
            FilterChip(
                schedule is RuleSchedule.Every,
                { if (schedule !is RuleSchedule.Every) onChange(RuleSchedule.Every(360).text) },
                label = { Text("Interval") },
            )
            FilterChip(
                schedule is RuleSchedule.Daily,
                { if (schedule !is RuleSchedule.Daily) onChange(RuleSchedule.Daily(2, 0).text) },
                label = { Text("Time of day") },
            )
        }
        when (schedule) {
            null -> Hint("Now: $defaultLabel.")
            is RuleSchedule.Every -> {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    (EVERY_CHOICES + schedule.minutes).distinct().sorted().forEach { m ->
                        val choice = RuleSchedule.Every(m)
                        FilterChip(schedule.minutes == m, { onChange(choice.text) }, label = { Text(choice.label(is24)) })
                    }
                }
                Hint("A new interval starts counting when you save it.")
            }
            is RuleSchedule.Daily -> {
                AssistChip({ pickTime = true }, label = { Text("${schedule.timeLabel(is24)} · Change") })
                Hint("Runs once a day, from the next time it is ${schedule.timeLabel(is24)}. Android may start it several minutes late, or longer if the phone is asleep and not charging.")
            }
        }
        if (!App.prefs.scheduleEnabled) {
            Text("Scheduled background runs are off in Settings, so this won't run.", style = MaterialTheme.typography.bodySmall, color = Pal.Coral)
        }
    }
    if (pickTime && schedule is RuleSchedule.Daily) {
        TimeDialog(schedule, is24, { pickTime = false }) { pickTime = false; onChange(it.text) }
    }
}

@Composable
private fun Hint(text: String) = Text(text, style = MaterialTheme.typography.bodySmall)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimeDialog(initial: RuleSchedule.Daily, is24: Boolean, onDismiss: () -> Unit, onPick: (RuleSchedule.Daily) -> Unit) {
    val state = rememberTimePickerState(initial.hour, initial.minute, is24)
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Pal.Sheet,
        title = { Text("Run every day at") },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { TimeInput(state) } },
        confirmButton = { TextButton({ onPick(RuleSchedule.Daily(state.hour, state.minute)) }) { Text("Set time") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

/** Schedule for a folder's Scheduled rules. */
@Composable
fun FolderScheduleDialog(config: FolderSortConfigEntity, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var value by remember { mutableStateOf(config.schedule) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Pal.Sheet,
        title = { Text("Schedule for ${config.folderLabel}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("For this folder's Scheduled rules. A rule with its own schedule keeps it.", style = MaterialTheme.typography.bodySmall)
                SchedulePicker(value, "App-wide", appWideScheduleLabel()) { value = it }
            }
        },
        confirmButton = { TextButton({ onSave(value) }) { Text("Save") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}
