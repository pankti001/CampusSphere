package com.campussphere.app.presentation.homework

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.campussphere.app.ui.brand.CampusIcons
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The form keeps dates as YYYY-MM-DD and times as HH:MM; these read them back, or null. */
internal fun pickedDate(text: String): LocalDate? = runCatching { LocalDate.parse(text.trim()) }.getOrNull()
internal fun pickedTime(text: String): LocalTime? = runCatching { LocalTime.parse(text.trim()) }.getOrNull()

/** "2026-12-15" shows as "15 Dec 2026" (fits the field on a phone); anything else shows as it is. */
internal fun showDate(text: String): String =
    pickedDate(text)?.format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)) ?: text

/** "17:59" shows as "5:59 PM", like the clock; anything else shows as it is. */
internal fun showTime(text: String): String =
    pickedTime(text)?.format(DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)) ?: text

/** 18:05 is kept as "18:05", the format the form expects. */
internal fun timeText(time: LocalTime): String = "%02d:%02d".format(time.hour, time.minute)

/**
 * A date and a time chosen from a calendar and a clock, never typed. Tapping a field opens its picker.
 * [clearable] adds a button that empties both (for optional dates such as "issue now").
 */
@Composable
internal fun DateTimePickRow(date: String, time: String, enabled: Boolean, defaultTime: LocalTime,
                             onDate: (String) -> Unit, onTime: (String) -> Unit, clearable: Boolean = false,
                             emptyText: String = "Choose") {
    var pickDate by remember { mutableStateOf(false) }
    var pickTime by remember { mutableStateOf(false) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PickField(if (date.isBlank()) emptyText else showDate(date), "Date", CampusIcons.Calendar, "Choose date",
            enabled, Modifier.weight(6f)) { pickDate = true }
        PickField(showTime(time.ifBlank { if (date.isBlank()) "—" else timeText(defaultTime) }), "Time", CampusIcons.Clock,
            "Choose time", enabled && date.isNotBlank(), Modifier.weight(5f)) { pickTime = true }
    }
    if (clearable && date.isNotBlank()) {
        TextButton({ onDate(""); onTime("") }, enabled = enabled) {
            Icon(CampusIcons.Close, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Clear (use now)")
        }
    }

    if (pickDate) CalendarDialog(pickedDate(date) ?: LocalDate.now(), { pickDate = false }) {
        onDate(it)
        // A new date with no time yet gets the usual time, so the form is complete.
        if (time.isBlank()) onTime(timeText(defaultTime))
    }
    if (pickTime) ClockDialog(pickedTime(time) ?: defaultTime, { pickTime = false }, onTime)
}

/** One date chosen from a calendar, never typed. */
@Composable
internal fun DatePickField(date: String, label: String, onDate: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    PickField(showDate(date), label, CampusIcons.Calendar, "Choose date", true, Modifier.fillMaxWidth()) { open = true }
    if (open) CalendarDialog(pickedDate(date) ?: LocalDate.now(), { open = false }, onDate)
}

/** One time chosen from a clock, never typed. The clock opens at the chosen time, or at [initial] when none is set. */
@Composable
internal fun TimePickField(time: String, label: String, initial: LocalTime, emptyText: String = "Choose",
                           onTime: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    PickField(if (time.isBlank()) emptyText else showTime(time), label, CampusIcons.Clock, "Choose time", true,
        Modifier.fillMaxWidth()) { open = true }
    if (open) ClockDialog(pickedTime(time) ?: initial, { open = false }, onTime)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CalendarDialog(initial: LocalDate, close: () -> Unit, onDate: (String) -> Unit) {
    val state = rememberDatePickerState(
        initialSelectedDateMillis = initial.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
    DatePickerDialog(
        onDismissRequest = close,
        confirmButton = {
            TextButton({
                state.selectedDateMillis?.let { millis ->
                    onDate(Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate().toString())
                }
                close()
            }) { Text("OK") }
        },
        dismissButton = { TextButton(close) { Text("Cancel") } },
    ) { DatePicker(state) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ClockDialog(initial: LocalTime, close: () -> Unit, onTime: (String) -> Unit) {
    val state = rememberTimePickerState(initialHour = initial.hour, initialMinute = initial.minute, is24Hour = false)
    AlertDialog(
        onDismissRequest = close,
        confirmButton = {
            TextButton({ onTime(timeText(LocalTime.of(state.hour, state.minute))); close() }) { Text("OK") }
        },
        dismissButton = { TextButton(close) { Text("Cancel") } },
        title = { Text("Choose time") },
        text = { TimePicker(state) },
    )
}

/** A read-only field that opens a picker when tapped (no keyboard). */
@Composable
private fun PickField(value: String, label: String, icon: androidx.compose.ui.graphics.vector.ImageVector,
                      iconLabel: String, enabled: Boolean, modifier: Modifier, onPick: () -> Unit) {
    Box(modifier) {
        OutlinedTextField(value, {}, readOnly = true, enabled = enabled, singleLine = true, label = { Text(label) },
            trailingIcon = { Icon(icon, iconLabel) }, modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.small)
        // The whole field is the button, so one tap opens the calendar or clock.
        Box(Modifier.matchParentSize().clickable(enabled = enabled, role = Role.Button, onClickLabel = iconLabel,
            onClick = onPick))
    }
}
