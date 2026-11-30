package com.campussphere.app.presentation.planner

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.campussphere.app.data.remote.api.*
import com.campussphere.app.ui.brand.*
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneOffset

/** One line of a day's timeline: a class from the timetable or a study session. */
internal data class PlanSlot(val key: String, val start: String, val lesson: StudyLesson?, val session: StudySession?)

/** Classes and study sessions of a day in time order (a class first when both start together). */
internal fun daySlots(day: StudyDay): List<PlanSlot> =
    (day.lessons.mapIndexed { i, l -> PlanSlot("lesson-${day.date}-$i", studyTime(l.start), l, null) } +
        day.sessions.map { s -> PlanSlot("session-${s.id}", studyTime(s.start), null, s) }).sortedBy { it.start }

// ---- My plan ----

internal fun LazyListScope.planPage(vm: StudyPlannerViewModel, today: LocalDate) {
    item(key = "plan-tabs") { CampusTabs(listOf("Daily", "Weekly"), vm.planTab) { vm.selectTab(it) } }
    item(key = "plan-add") {
        PrimaryButton("Add study session", { vm.openNew() }, enabled = !vm.busy, icon = CampusIcons.Plus)
    }
    item(key = "plan-suggest") {
        val daily = vm.planTab == 0
        val shown = if (daily) vm.planDay?.sessions.orEmpty() else vm.planWeek?.days.orEmpty().flatMap { it.sessions }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SecondaryButton("Make a week plan",
                { vm.makePlan("WEEK", from = weekPlanFrom(if (daily) vm.planDate else vm.planWeekStart, today)) },
                enabled = !vm.busy, icon = CampusIcons.Clock)
            if (anyMissed(shown)) SecondaryButton("Move missed sessions", { vm.makePlan("RESCHEDULE") }, enabled = !vm.busy,
                icon = CampusIcons.Refresh)
        }
    }
    if (vm.planTab == 0) dailyPlan(vm, today) else weeklyPlan(vm, today)
}

private fun LazyListScope.dailyPlan(vm: StudyPlannerViewModel, today: LocalDate) {
    val date = vm.planDate
    item(key = "day-stepper") {
        Stepper(studyDateLabel(date, today), studyDateLong(date), "Previous day", "Next day",
            prev = { vm.showDay(date.minusDays(1)) }, next = { vm.showDay(date.plusDays(1)) },
            homeLabel = if (date != today) "Go to today" else null, home = { vm.showDay(today) })
    }
    val day = vm.planDay ?: return
    item(key = "day-summary") {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (!day.studyDay) MessageBanner("This isn't one of your study days.")
            InfoCard {
                MinutesSummary(listOf("Target" to day.targetMinutes, "Planned" to day.plannedMinutes,
                    "Completed" to day.completedMinutes, "Free" to day.freeMinutes))
                if (day.from != null && day.to != null) Text("Study hours ${studySpan(day.from, day.to)}",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    val slots = daySlots(day)
    if (slots.isEmpty()) item(key = "day-empty") {
        EmptyState("Nothing planned", "No classes or study sessions on this day. Add a session to plan your study time.")
    }
    items(slots, key = { it.key }) { slot ->
        val session = slot.session
        val lesson = slot.lesson
        if (session != null) SessionRow(session, withDate = false) { vm.openDetail(session) }
        else if (lesson != null) LessonRow(lesson)
    }
}

private fun LazyListScope.weeklyPlan(vm: StudyPlannerViewModel, today: LocalDate) {
    val start = vm.planWeekStart
    val thisWeek = weekStartOf(today)
    item(key = "week-stepper") {
        Stepper(if (start == thisWeek) "This week" else studyWeekLabel(start), studyWeekLabel(start), "Previous week", "Next week",
            prev = { vm.showWeek(start.minusWeeks(1)) }, next = { vm.showWeek(start.plusWeeks(1)) },
            homeLabel = if (start != thisWeek) "Go to this week" else null, home = { vm.showWeek(thisWeek) })
    }
    val week = vm.planWeek ?: return
    item(key = "week-target") {
        HomeCard("Weekly target") { WeekTarget(week.weeklyTargetMinutes, week.plannedMinutes, week.completedMinutes) }
    }
    items(week.days, key = { "week-day-${it.date}" }) { d ->
        val date = parseStudyDate(d.date)
        HomeCard(date?.let { studyDateLabel(it, today) } ?: d.date, action = "Open",
            onAction = { if (date != null) vm.openPlan(date) }) {
            Text((if (d.studyDay) "" else "Not a study day · ") + "Planned ${studyMinutes(d.plannedMinutes)} · " +
                "Completed ${studyMinutes(d.completedMinutes)} · Free ${studyMinutes(d.freeMinutes)}",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (d.sessions.isEmpty()) Text("No study sessions.", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            d.sessions.forEach { s ->
                Row(Modifier.fillMaxWidth().clickable { vm.openDetail(s) }.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(studySpan(s.start, s.end), Modifier.width(96.dp), style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary)
                    Text(listOf(s.subjectCode, s.topic.orEmpty()).filter { it.isNotBlank() }.joinToString(" · "),
                        Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                    StatusChip(studyStatusLabel(s.status), studyStatusTone(s.status))
                }
            }
        }
    }
    if (week.bySubject.isNotEmpty()) {
        item(key = "week-subjects-head") { SectionHeader("By subject") }
        items(week.bySubject, key = { "week-subject-${it.subjectId}" }) { SubjectRow(it) }
    }
}

// ---- Session detail ----

internal fun LazyListScope.detailPage(vm: StudyPlannerViewModel, complete: (Int) -> Unit, cancel: () -> Unit, delete: () -> Unit) {
    val s = vm.selected ?: return
    item(key = "detail-${s.id}") {
        val actions = studyActions(s, LocalDateTime.now())
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            InfoCard {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("${s.subjectCode} · ${s.subject}", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    StatusChip(studyStatusLabel(s.status), studyStatusTone(s.status))
                }
                s.topic?.takeIf { it.isNotBlank() }?.let { InfoRow("Topic", it) }
                InfoRow("When", (parseStudyDate(s.date)?.let { studyDateLong(it) } ?: s.date) + " · " + studySpan(s.start, s.end))
                InfoRow("Planned time", studyMinutes(s.minutes))
                s.actualMinutes?.let { InfoRow("Time you studied", studyMinutes(it)) }
                s.goal?.takeIf { it.isNotBlank() }?.let { InfoRow("Goal", it) }
                s.notes?.takeIf { it.isNotBlank() }?.let { InfoRow("Notes", it) }
            }
            if (s.outsideHours) MessageBanner("This session is outside your study hours.")
            if (s.status == "PLANNED" && "START" !in actions) MessageBanner("You can start it from 30 minutes before the start time.")
            if ("START" in actions) PrimaryButton("Start", { vm.changeStatus("START") }, enabled = !vm.busy, icon = CampusIcons.Clock)
            if ("COMPLETE" in actions) {
                if ("START" in actions) SecondaryButton("Complete", { complete(s.minutes) }, enabled = !vm.busy, icon = CampusIcons.Check)
                else PrimaryButton("Complete", { complete(s.minutes) }, enabled = !vm.busy, icon = CampusIcons.Check)
            }
            if ("MISS" in actions) SecondaryButton("Mark missed", { vm.changeStatus("MISS") }, enabled = !vm.busy,
                icon = CampusIcons.Close)
            if (studyCanEdit(s)) SecondaryButton(if (s.status == "MISSED") "Reschedule" else "Edit", { vm.openEdit() },
                enabled = !vm.busy, icon = CampusIcons.Edit)
            if ("CANCEL" in actions) SecondaryButton("Cancel session", cancel, enabled = !vm.busy, icon = CampusIcons.Close,
                danger = true)
            SecondaryButton("Delete", delete, enabled = !vm.busy, icon = CampusIcons.Trash, danger = true)
        }
    }
}

// ---- Add / edit form ----

internal fun LazyListScope.formPage(vm: StudyPlannerViewModel) {
    item(key = "session-form") {
        val f = vm.sessionForm
        val editing = vm.editing
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (editing?.status == "MISSED") MessageBanner("Choose a new time. The session goes back to planned.")
            InfoCard {
                if (vm.subjects.isEmpty()) MessageBanner("Your class has no subjects yet.")
                else ChoiceChip("Choose subject", vm.subjects.map { it.id.toString() to "${it.code} · ${it.name}" },
                    f.subjectId?.toString(), allLabel = null) { id -> vm.updateForm(vm.sessionForm.copy(subjectId = id?.toLongOrNull())) }
                OutlinedTextField(f.topic, { v -> vm.updateForm(vm.sessionForm.copy(topic = v.take(160))) }, Modifier.fillMaxWidth(),
                    label = { Text("Topic") }, placeholder = { Text("Binary trees") }, singleLine = true)
                DateField(f.date, { v -> vm.updateForm(vm.sessionForm.copy(date = v)) }, "Date")
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TimeField(f.start, { v -> vm.updateForm(vm.sessionForm.copy(start = v)) }, "Start", Modifier.weight(1f))
                    TimeField(f.end, { v -> vm.updateForm(vm.sessionForm.copy(end = v)) }, "End", Modifier.weight(1f))
                }
                val s = parseStudyTime(f.start)
                val e = parseStudyTime(f.end)
                if (s != null && e != null && e.isAfter(s)) Text(studyMinutes(java.time.Duration.between(s, e).toMinutes().toInt()),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(f.goal, { v -> vm.updateForm(vm.sessionForm.copy(goal = v.take(300))) }, Modifier.fillMaxWidth(),
                    label = { Text("Goal (optional)") }, placeholder = { Text("Finish unit 2 exercises") })
                OutlinedTextField(f.notes, { v -> vm.updateForm(vm.sessionForm.copy(notes = v.take(1000))) }, Modifier.fillMaxWidth(),
                    label = { Text("Notes (optional)") }, minLines = 2)
            }
            vm.formProblem?.let { MessageBanner(it, MessageKind.Error) }
            SecondaryButton("Preview", { vm.preview() }, enabled = !vm.busy, icon = CampusIcons.Eye)
            val check = vm.check
            if (check != null && vm.checkFresh) CheckResult(check, vm.keepOutside) { vm.keepOutside = it }
            else Text("Preview the session to check for clashes before saving.", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            PrimaryButton(if (editing == null) "Save session" else "Save changes", { vm.saveSession() },
                enabled = vm.canSave && !vm.busy, icon = CampusIcons.Check)
        }
    }
}

@Composable
private fun CheckResult(check: StudyCheck, keep: Boolean, onKeep: (Boolean) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        check.problems.forEach { MessageBanner(it, MessageKind.Error) }
        check.clashes.forEach { c ->
            MessageBanner("Clashes with " + (if (c.kind == "LESSON") "class: " else "") + "${c.what} (${studySpan(c.start, c.end)})",
                MessageKind.Error)
        }
        check.warnings.forEach { MessageBanner(it, MessageKind.Info) }
        if (check.canSave && check.warnings.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().clickable { onKeep(!keep) }, verticalAlignment = Alignment.CenterVertically) {
                Checkbox(keep, onKeep)
                Text("Keep it anyway", style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (check.canSave && check.warnings.isEmpty()) MessageBanner("No clashes. Ready to save.", MessageKind.Success)
    }
}

// ---- Progress ----

internal fun LazyListScope.progressPage(vm: StudyPlannerViewModel, today: LocalDate) {
    val p = vm.progress ?: return
    item(key = "progress-numbers") {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            NumberTile("Planned", studyMinutesShort(p.plannedMinutes), "On this week's plan", Tone.Accent,
                Modifier.weight(1f)) { vm.openPlan(today, weekly = true) }
            NumberTile("Completed", studyMinutesShort(p.completedMinutes), "Time you reported studying", Tone.Positive,
                Modifier.weight(1f)) { vm.openPlan(today, weekly = true) }
        }
    }
    item(key = "progress-week") {
        HomeCard("This week's target") {
            WeekTarget(p.weeklyTargetMinutes, p.plannedMinutes, p.completedMinutes)
            Text("Planned is what's on your plan. Completed is the time you reported after studying.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    p.consistency?.let { c ->
        item(key = "progress-consistency") {
            HomeCard("Consistency") {
                Text(consistencyText(c), style = MaterialTheme.typography.titleSmall)
                Text(streakText(c.streakDays), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
    p.goals?.let { g ->
        item(key = "progress-goals") {
            HomeCard("Goals", action = "Open", onAction = { vm.openGoals() }) {
                Text(goalCountText(g), style = MaterialTheme.typography.titleSmall)
            }
        }
    }
    item(key = "progress-status") {
        HomeCard("Sessions by status") {
            STUDY_STATUSES.forEach { (status, label) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { StatusChip(label, studyStatusTone(status)) }
                    Text((p.sessionsByStatus[status] ?: 0).toString(), style = MaterialTheme.typography.titleSmall)
                }
            }
        }
    }
    if (p.bySubject.isNotEmpty()) {
        item(key = "progress-subjects-head") { SectionHeader("By subject") }
        items(p.bySubject, key = { "progress-subject-${it.subjectId}" }) { SubjectRow(it) }
    }
    val recent = p.recentWeeks.sortedByDescending { it.start }.take(4)
    if (recent.isNotEmpty()) {
        item(key = "progress-recent-head") { SectionHeader("Last 4 weeks") }
        items(recent, key = { "progress-week-${it.start}" }) { w ->
            ListRow(parseStudyDate(w.start)?.let { studyWeekLabel(it) } ?: w.start,
                subtitle = "Completed ${studyMinutes(w.completedMinutes)} · planned ${studyMinutes(w.plannedMinutes)}",
                icon = CampusIcons.Calendar)
        }
    }
}

// ---- Shared parts ----

@Composable
internal fun SessionRow(s: StudySession, withDate: Boolean = false, onClick: () -> Unit) {
    val date = parseStudyDate(s.date)
    ListRow("${s.subjectCode} · ${s.subject}",
        subtitle = listOf((if (withDate && date != null) studyDateLong(date) + " · " else "") + studySpan(s.start, s.end),
            s.topic.orEmpty()).filter { it.isNotBlank() }.joinToString(" · "),
        meta = studyMinutes(s.minutes) + (s.actualMinutes?.let { " · studied ${studyMinutes(it)}" } ?: "") +
            (if (s.outsideHours) " · outside study hours" else ""),
        icon = CampusIcons.Book,
        chip = { StatusChip(studyStatusLabel(s.status), studyStatusTone(s.status)) },
        onClick = onClick)
}

@Composable
private fun LessonRow(l: StudyLesson) {
    val isClass = l.kind == "LESSON"
    ListRow(l.what.ifBlank { if (isClass) "Class" else "Break" }, Modifier.alpha(0.7f), subtitle = studySpan(l.start, l.end),
        chip = { StatusChip(if (isClass) "Class" else "Break", Tone.Neutral) })
}

@Composable
internal fun SubjectRow(m: StudySubjectMinutes) {
    ListRow("${m.code} · ${m.name}",
        subtitle = "Completed ${studyMinutes(m.completedMinutes)} · planned ${studyMinutes(m.plannedMinutes)}",
        icon = CampusIcons.Book)
}

/** Target vs completed, with planned shown separately so the two are never confused. */
@Composable
internal fun WeekTarget(target: Int, planned: Int, completed: Int) {
    Text("Completed ${studyMinutes(completed)} of ${studyMinutes(target)}", style = MaterialTheme.typography.titleSmall)
    LinearProgressIndicator({ if (target > 0) (completed.toFloat() / target).coerceIn(0f, 1f) else 0f }, Modifier.fillMaxWidth())
    Text("Planned ${studyMinutes(planned)} · ${studyMinutes(remainingMinutes(target, completed))} left to reach the target",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun MinutesSummary(values: List<Pair<String, Int>>) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        values.forEach { (label, minutes) ->
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(studyMinutesShort(minutes), style = MaterialTheme.typography.titleMedium, maxLines = 1)
            }
        }
    }
}

@Composable
private fun Stepper(title: String, subtitle: String, prevLabel: String, nextLabel: String, prev: () -> Unit, next: () -> Unit,
                    homeLabel: String?, home: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(prev) { Icon(CampusIcons.Back, prevLabel) }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center)
            }
            IconButton(next) { Icon(CampusIcons.ChevronRight, nextLabel) }
        }
        if (homeLabel != null) TextButton(home) { Text(homeLabel) }
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun AvailabilityFields(form: PreferencesForm, update: ((PreferencesForm) -> PreferencesForm) -> Unit) {
    InfoCard {
        Text("Study days", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            STUDY_DAYS.forEachIndexed { index, name ->
                val day = index + 1
                FilterChip(selected = day in form.days,
                    onClick = { update { f -> f.copy(days = if (day in f.days) f.days - day else f.days + day) } },
                    label = { Text(name) })
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TimeField(form.from, { v -> update { it.copy(from = v) } }, "From", Modifier.weight(1f))
            TimeField(form.to, { v -> update { it.copy(to = v) } }, "To", Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            NumberField(form.daily, { v -> update { it.copy(daily = v) } }, "Daily target (min)", Modifier.weight(1f))
            NumberField(form.weekly, { v -> update { it.copy(weekly = v) } }, "Weekly target (min)", Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            NumberField(form.session, { v -> update { it.copy(session = v) } }, "Session (min)", Modifier.weight(1f))
            NumberField(form.breakMinutes, { v -> update { it.copy(breakMinutes = v) } }, "Break (min)", Modifier.weight(1f))
        }
        NumberField(form.breakAfter, { v -> update { it.copy(breakAfter = v) } }, "Break after how many sessions",
            Modifier.fillMaxWidth())
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun ChoiceFields(form: PreferencesForm, subjects: List<StudySubject>,
                          update: ((PreferencesForm) -> PreferencesForm) -> Unit) {
    InfoCard {
        Text("When do you like to study?", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TIMES_OF_DAY.forEach { (key, label) ->
                FilterChip(selected = form.timeOfDay == key, onClick = { update { it.copy(timeOfDay = key) } },
                    label = { Text(label) })
            }
        }
        Text("Session style", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SESSION_STYLES.forEach { (key, label) ->
                FilterChip(selected = form.sessionStyle == key, onClick = { update { it.copy(sessionStyle = key) } },
                    label = { Text(label) })
            }
        }
        Text("Focus subjects (optional)", style = MaterialTheme.typography.labelLarge)
        if (subjects.isEmpty()) Text("Your class has no subjects yet.", style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        subjects.forEach { s ->
            val toggle = { update { f -> f.copy(focus = if (s.id in f.focus) f.focus - s.id else f.focus + s.id) } }
            Row(Modifier.fillMaxWidth().clickable(onClick = toggle), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(s.id in form.focus, { toggle() })
                Text("${s.code} · ${s.name}", style = MaterialTheme.typography.bodyMedium, maxLines = 2,
                    overflow = TextOverflow.Ellipsis)
            }
        }
        OutlinedTextField(form.goals, { v -> update { it.copy(goals = v.take(1000)) } }, Modifier.fillMaxWidth(),
            label = { Text("Personal goals (optional)") }, placeholder = { Text("Revise two units a week") }, minLines = 3)
    }
}

@Composable
internal fun NumberField(value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier) {
    OutlinedTextField(value, { onChange(it.filter(Char::isDigit).take(4)) }, modifier, label = { Text(label) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
}

/** A date typed as YYYY-MM-DD, or picked from the calendar. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DateField(value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    OutlinedTextField(value, { onChange(it.take(10)) }, modifier.fillMaxWidth(), label = { Text(label) },
        placeholder = { Text("YYYY-MM-DD") }, singleLine = true,
        trailingIcon = { IconButton({ open = true }) { Icon(CampusIcons.Calendar, "Choose date") } })
    if (open) {
        val initial = parseStudyDate(value) ?: LocalDate.now()
        val state = rememberDatePickerState(initialSelectedDateMillis = initial.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        DatePickerDialog(
            onDismissRequest = { open = false },
            confirmButton = {
                TextButton({
                    state.selectedDateMillis?.let { onChange(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate().toString()) }
                    open = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton({ open = false }) { Text("Cancel") } },
        ) { DatePicker(state) }
    }
}

/** A time typed as HH:MM, or picked from the clock. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TimeField(value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    OutlinedTextField(value, { onChange(it.take(5)) }, modifier, label = { Text(label) }, placeholder = { Text("HH:MM") },
        singleLine = true, trailingIcon = { IconButton({ open = true }) { Icon(CampusIcons.Clock, "Choose time") } })
    if (open) {
        val initial = parseStudyTime(value) ?: LocalTime.of(18, 0)
        val state = rememberTimePickerState(initialHour = initial.hour, initialMinute = initial.minute, is24Hour = true)
        AlertDialog(
            onDismissRequest = { open = false },
            confirmButton = {
                TextButton({ onChange(formatStudyTime(LocalTime.of(state.hour, state.minute))); open = false }) { Text("OK") }
            },
            dismissButton = { TextButton({ open = false }) { Text("Cancel") } },
            title = { Text(label) },
            text = { TimePicker(state) },
        )
    }
}
