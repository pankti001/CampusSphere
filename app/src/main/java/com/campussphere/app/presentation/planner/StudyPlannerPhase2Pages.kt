package com.campussphere.app.presentation.planner

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.campussphere.app.data.remote.api.*
import com.campussphere.app.ui.brand.*
import java.time.LocalDate
import java.time.LocalTime

/*
 * Study planner phase 2 pages: the new planner home, suggested-plan preview, subjects and topics, goals, the student's
 * own exam dates and in-app notices. Every number comes from the server; empty lists show a plain empty state.
 */

// ---- Home ----

internal fun LazyListScope.homePage(vm: StudyPlannerViewModel, today: LocalDate) {
    val profile = vm.profile ?: return
    val home = vm.home
    val day = home?.today
    item(key = "home-hello") {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(studyGreeting(LocalTime.now().hour), style = MaterialTheme.typography.headlineSmall)
            val a = profile.academic
            Text(listOfNotNull(a.program, a.semester, a.division).joinToString(" · ").ifEmpty { "Your study plan" },
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (vm.offerFirstPlan) item(key = "home-first-plan") {
        HomeCard("Make your first plan") {
            Text("CampusSphere can suggest study sessions for the next 7 days around your classes and study hours. " +
                "Nothing is saved until you choose to use it.", style = MaterialTheme.typography.bodyMedium)
            PrimaryButton("Make my first plan", { vm.makeFirstPlan() }, enabled = !vm.busy, icon = CampusIcons.Calendar)
            SecondaryButton("Skip for now", { vm.skipFirstPlan() }, enabled = !vm.busy)
        }
    }
    item(key = "home-numbers") {
        val waiting = if (vm.loading) "…" else "–"
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                NumberTile("Today's target", day?.let { studyMinutesShort(it.targetMinutes) } ?: waiting,
                    if (day?.studyDay == false) "Not a study day" else "Your daily goal", Tone.Accent,
                    Modifier.weight(1f)) { vm.openPlan(today) }
                NumberTile("Planned", day?.let { studyMinutesShort(it.plannedMinutes) } ?: waiting, "On today's plan",
                    Tone.Accent, Modifier.weight(1f)) { vm.openPlan(today) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                NumberTile("Completed", day?.let { studyMinutesShort(it.completedMinutes) } ?: waiting, "Time you reported",
                    Tone.Positive, Modifier.weight(1f)) { vm.openPlan(today) }
                val left = day?.let { remainingMinutes(it.targetMinutes, it.completedMinutes) }
                NumberTile("Remaining", left?.let { studyMinutesShort(it) } ?: waiting, "To reach today's target",
                    if (left == 0) Tone.Positive else Tone.Warning, Modifier.weight(1f)) { vm.openPlan(today) }
            }
        }
    }
    if (home != null && home.waitingPlans.isNotEmpty()) item(key = "home-waiting") {
        HomeCard("A suggested plan is waiting") {
            home.waitingPlans.forEach { p ->
                ListRow(planTitle(p.kind),
                    subtitle = "${p.items.size} ${if (p.items.size == 1) "session" else "sessions"} · ${studyMinutes(p.totalMinutes)}",
                    meta = p.expiresAt?.let { "Expires ${studyStamp(it)}" }, icon = CampusIcons.Calendar,
                    onClick = { vm.openWaitingPlan(p) })
            }
        }
    }
    home?.next?.let { next ->
        item(key = "home-next") {
            HomeCard("Next session") { SessionRow(next, withDate = true) { vm.openDetail(next) } }
        }
    }
    if (home != null && home.suggestions.isNotEmpty()) item(key = "home-suggestions") {
        HomeCard("Suggestions") {
            home.suggestions.forEachIndexed { index, s ->
                if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                Text(s.text, style = MaterialTheme.typography.bodyMedium)
                suggestionButton(s)?.let { label ->
                    SecondaryButton(label, {
                        when (s.action) {
                            "WEEK" -> vm.makePlan("WEEK")
                            "RESCHEDULE" -> vm.makePlan("RESCHEDULE")
                            "REVISION" -> s.examId?.let { vm.makePlan("REVISION", examId = it) }
                            else -> {}
                        }
                    }, enabled = !vm.busy, icon = CampusIcons.Calendar)
                }
            }
        }
    }
    item(key = "home-shortcuts") {
        ShortcutGrid(listOf(
            Shortcut("Add study session", CampusIcons.Plus, 0) { vm.openNew(today) },
            Shortcut("Make a week plan", CampusIcons.Clock, 0) { vm.makePlan("WEEK") },
            Shortcut("My plan", CampusIcons.Calendar, 0) { vm.openPlan(today) },
            Shortcut("Subjects & topics", CampusIcons.Books, 0) { vm.openSubjects() },
            Shortcut("Goals", CampusIcons.Checklist, 0) { vm.openGoals() },
            Shortcut("Exams", CampusIcons.Homework, 0) { vm.openExams() },
            Shortcut("Progress", CampusIcons.Chart, 0) { vm.openProgress() },
            Shortcut("Study preferences", CampusIcons.Settings, 0) { vm.openPreferences() },
            Shortcut("Study assistant", CampusIcons.Assistant, 0) { vm.openAssistant() },
        ))
    }
    item(key = "home-today-head") {
        SectionHeader("Today's sessions", action = { TextButton({ vm.openNew(today) }, enabled = !vm.busy) { Text("Add") } })
    }
    if (day != null && day.sessions.isEmpty()) item(key = "home-today-empty") {
        MutedText(if (day.studyDay) "Nothing planned for today yet." else "Today isn't one of your study days.")
    }
    items(day?.sessions.orEmpty(), key = { "home-session-${it.id}" }) { s -> SessionRow(s) { vm.openDetail(s) } }
    if (home == null) return
    item(key = "home-week") {
        HomeCard("This week", action = "Week plan", onAction = { vm.openPlan(today, weekly = true) }) {
            WeekTarget(home.weeklyTargetMinutes, home.weekPlannedMinutes, home.weekCompletedMinutes)
            if (home.missedRecently > 0) {
                Text("Missed recently: ${home.missedRecently} ${if (home.missedRecently == 1) "session" else "sessions"}",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                SecondaryButton("Move missed sessions", { vm.makePlan("RESCHEDULE") }, enabled = !vm.busy,
                    icon = CampusIcons.Refresh)
            }
        }
    }
    item(key = "home-exams-head") {
        SectionHeader("Upcoming exams", action = { TextButton({ vm.openExams() }, enabled = !vm.busy) { Text("All") } })
    }
    if (home.exams.isEmpty()) item(key = "home-exams-empty") { MutedText("No exam dates yet. Add your own exam dates to plan revision.") }
    items(home.exams, key = { "home-exam-${it.id}" }) { e ->
        ListRow("${e.subjectCode} · ${e.title}",
            subtitle = (parseStudyDate(e.date)?.let { studyDateLong(it) } ?: e.date),
            meta = e.label, icon = CampusIcons.Homework,
            chip = { StatusChip(examDaysLeft(e.daysLeft), examTone(e.daysLeft)) },
            onClick = { vm.openExams() })
    }
    item(key = "home-deadlines-head") { SectionHeader("Assignment deadlines") }
    if (home.deadlines.isEmpty()) item(key = "home-deadlines-empty") { MutedText("No assignments due soon.") }
    items(home.deadlines, key = { "home-deadline-${it.assignmentId}" }) { d ->
        ListRow("${d.subjectCode} · ${d.title}", subtitle = "Due ${studyStamp(d.dueAt)}", icon = CampusIcons.File)
    }
    item(key = "home-subjects-head") {
        SectionHeader("Subject progress", action = { TextButton({ vm.openSubjects() }, enabled = !vm.busy) { Text("Topics") } })
    }
    if (home.subjects.isEmpty()) item(key = "home-subjects-empty") { MutedText("Your class has no subjects yet.") }
    items(home.subjects, key = { "home-subject-${it.subjectId}" }) { s ->
        ListRow("${s.code} · ${s.name}", subtitle = topicsText(s.topicsDone, s.topicsTotal),
            meta = "This week: completed ${studyMinutes(s.completedMinutes)} · planned ${studyMinutes(s.plannedMinutes)}",
            icon = CampusIcons.Book, onClick = { vm.openSubjects() })
    }
    item(key = "home-goals-head") {
        SectionHeader("Open goals", action = { TextButton({ vm.openGoals() }, enabled = !vm.busy) { Text("All") } })
    }
    if (home.goals.isEmpty()) item(key = "home-goals-empty") { MutedText("No open goals.") }
    items(home.goals, key = { "home-goal-${it.id}" }) { g ->
        ListRow(g.title, subtitle = goalLine(g), icon = CampusIcons.Checklist,
            chip = if (g.overdue) ({ StatusChip("Overdue", Tone.Warning) }) else null,
            onClick = { vm.openGoals() })
    }
}

// ---- Suggested plan preview ----

internal fun LazyListScope.planPreviewPage(vm: StudyPlannerViewModel, today: LocalDate) {
    val p = vm.plan ?: return
    val stale = vm.planStale
    val pending = p.status == "PENDING" && stale == null
    if (stale != null) item(key = "preview-stale") {
        MessageBanner(stale, MessageKind.Error, actionLabel = "Make a new suggestion", onAction = { vm.remakePlan() },
            enabled = !vm.busy)
    }
    planStatusText(p.status)?.let { why ->
        item(key = "preview-status") {
            val again = stale == null && (p.status == "EXPIRED" || p.status == "DISCARDED")
            MessageBanner(why, MessageKind.Info, actionLabel = if (again) "Make a new suggestion" else null,
                onAction = if (again) ({ vm.remakePlan() }) else null, enabled = !vm.busy)
        }
    }
    item(key = "preview-summary") {
        InfoCard {
            val from = parseStudyDate(p.from)
            val to = parseStudyDate(p.to)
            InfoRow("Dates", if (from != null && to != null) "${studyDateLabel(from, today)} – ${studyDateLabel(to, today)}"
                else "${p.from} – ${p.to}")
            InfoRow("Suggested", "${p.items.size} ${if (p.items.size == 1) "session" else "sessions"} · ${studyMinutes(p.totalMinutes)}")
            if (pending) p.expiresAt?.let {
                Text("This suggestion is kept until ${studyStamp(it)}. Nothing is saved until you use it.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    val notes = p.notes.orEmpty().filter { it.isNotBlank() }
    if (notes.isNotEmpty()) item(key = "preview-notes") {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { notes.forEach { MessageBanner(it, MessageKind.Info) } }
    }
    if (p.items.isEmpty()) item(key = "preview-empty") {
        EmptyState("Nothing to suggest", "There's nothing to add for these dates. You can still add sessions yourself.")
    }
    planItemsByDate(p.items).forEach { group ->
        item(key = "preview-day-${group.date}") {
            SectionHeader(parseStudyDate(group.date)?.let { studyDateLabel(it, today) } ?: group.date)
        }
        items(group.items, key = { "preview-item-${it.itemNo}" }) { entry ->
            PlanItemRow(entry, selectable = pending && !vm.busy, checked = pending && entry.itemNo in vm.ticked) {
                vm.toggleItem(entry.itemNo)
            }
        }
    }
}

/** The bottom bar of a waiting suggestion: what is ticked, then "Discard" and "Use this plan". */
@Composable
internal fun PlanPreviewBar(vm: StudyPlannerViewModel) {
    val p = vm.plan ?: return
    val chosen = tickedItemNos(p.items, vm.ticked)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(if (chosen.isEmpty()) "Tick at least one session to use this plan."
            else "Selected: ${chosen.size} ${if (chosen.size == 1) "session" else "sessions"} · " +
                studyMinutes(selectedMinutes(p.items, vm.ticked)),
            style = MaterialTheme.typography.bodyMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SecondaryButton("Discard", { vm.discardPlan() }, Modifier.weight(1f), enabled = !vm.busy, danger = true)
            PrimaryButton("Use this plan", { vm.acceptPlan() }, Modifier.weight(1f), enabled = !vm.busy && chosen.isNotEmpty(),
                icon = CampusIcons.Check)
        }
    }
}

@Composable
private fun PlanItemRow(item: StudyPlanItem, selectable: Boolean, checked: Boolean, onToggle: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(onClick = onToggle, enabled = selectable, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium,
        color = scheme.surfaceContainerLowest, border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.7f))) {
        Row(Modifier.padding(start = 4.dp, end = 14.dp, top = 4.dp, bottom = 12.dp), verticalAlignment = Alignment.Top) {
            if (selectable || checked) Checkbox(checked, { onToggle() }, enabled = selectable)
            else Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f).padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("${studySpan(item.start, item.end)} · ${studyMinutes(item.minutes)}", style = MaterialTheme.typography.labelLarge,
                    color = scheme.primary)
                Text("${item.subjectCode} · ${item.subject}", style = MaterialTheme.typography.titleSmall, maxLines = 2,
                    overflow = TextOverflow.Ellipsis)
                item.topic?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                item.reason?.takeIf { it.isNotBlank() }?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
                if (item.replacesSessionId != null) Text("Moves a missed session to this time.",
                    style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                item.warnings.orEmpty().filter { it.isNotBlank() }.forEach { w ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Top) {
                        Icon(CampusIcons.Warning, null, Modifier.size(16.dp), tint = scheme.error)
                        Text(w, style = MaterialTheme.typography.bodySmall, color = scheme.error)
                    }
                }
                if (item.sessionId != null) StatusChip("On your plan", Tone.Positive)
            }
        }
    }
}

// ---- Subjects and topics ----

internal fun LazyListScope.subjectsPage(vm: StudyPlannerViewModel) {
    val list = vm.subjectList
    if (list == null) { loadingItem(vm, "subjects-loading"); return }
    if (list.isEmpty()) item(key = "subjects-empty") { EmptyState("No subjects yet", "Your class has no subjects yet.") }
    items(list, key = { "subjects-${it.subject.id}" }) { s ->
        ListRow("${s.subject.code} · ${s.subject.name}", subtitle = topicsText(s.done, s.total),
            meta = s.syllabus?.let { "Syllabus: $it" } ?: "No published syllabus", icon = CampusIcons.Books,
            onClick = { vm.openSubject(s) })
    }
}

internal fun LazyListScope.subjectPage(vm: StudyPlannerViewModel, dialogs: PlannerDialogs,
                                       onExplain: ((subjectId: Long, topic: String) -> Unit)? = null) {
    val s = vm.subjectTopics ?: return
    item(key = "subject-summary") {
        InfoCard {
            InfoRow("Syllabus", s.syllabus ?: "No published syllabus yet")
            Text(topicsText(s.done, s.total), style = MaterialTheme.typography.titleSmall)
            LinearProgressIndicator({ if (s.total > 0) (s.done.toFloat() / s.total).coerceIn(0f, 1f) else 0f },
                Modifier.fillMaxWidth())
        }
    }
    item(key = "subject-add") {
        InfoCard {
            Text("Add your own topic", style = MaterialTheme.typography.labelLarge)
            OutlinedTextField(vm.newTopic, { vm.newTopic = it.take(160); vm.topicProblem = null }, Modifier.fillMaxWidth(),
                label = { Text("Topic") }, placeholder = { Text("Past paper questions") }, singleLine = true)
            vm.topicProblem?.let { MessageBanner(it, MessageKind.Error) }
            SecondaryButton("Add topic", { vm.addTopic() }, enabled = !vm.busy, icon = CampusIcons.Plus)
        }
    }
    if (s.topics.isEmpty()) item(key = "subject-empty") {
        EmptyState("No topics yet", "There's no published syllabus for this subject yet. Add your own topics to track what you've covered.")
    }
    val explain = onExplain?.let { open -> { t: StudyTopic -> open(s.subject.id, t.title) } }
    items(s.topics, key = { "topic-${it.key}" }) { t -> TopicRow(t, vm, dialogs, explain) }
}

/** [onExplain] opens the AI tutor, which explains this topic in a new chat for the subject. */
@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun TopicRow(t: StudyTopic, vm: StudyPlannerViewModel, dialogs: PlannerDialogs, onExplain: ((StudyTopic) -> Unit)? = null) {
    val scheme = MaterialTheme.colorScheme
    var open by rememberSaveable(t.key) { mutableStateOf(false) }
    val details = t.details?.takeIf { it.isNotBlank() }
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = scheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.7f))) {
        Column(Modifier.padding(start = 4.dp, end = 12.dp, top = 4.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(t.done, { vm.markTopic(t) }, enabled = !vm.busy)
                Column(Modifier.weight(1f).padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(t.title, style = MaterialTheme.typography.titleSmall)
                    Text(topicSourceLabel(t.source) + (if (t.done) t.completedAt?.let { " · done ${studyStamp(it)}" } ?: " · done" else ""),
                        style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
            }
            if (open && details != null) Text(details, Modifier.padding(start = 12.dp, bottom = 4.dp),
                style = MaterialTheme.typography.bodyMedium)
            if (details != null || topicIsOwn(t) || onExplain != null) FlowRow(Modifier.padding(start = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (onExplain != null) TextButton({ onExplain(t) }, enabled = !vm.busy) { Text("Explain") }
                if (details != null) TextButton({ open = !open }) { Text(if (open) "Hide details" else "Show details") }
                if (topicIsOwn(t)) {
                    TextButton({ dialogs.renameText = t.title; dialogs.renameTopic = t }, enabled = !vm.busy) { Text("Rename") }
                    TextButton({ dialogs.deleteTopic = t }, enabled = !vm.busy,
                        colors = ButtonDefaults.textButtonColors(contentColor = scheme.error)) { Text("Delete") }
                }
            }
        }
    }
}

// ---- Goals ----

internal fun LazyListScope.goalsPage(vm: StudyPlannerViewModel, dialogs: PlannerDialogs) {
    item(key = "goals-add") { PrimaryButton("Add goal", { vm.openGoalForm() }, enabled = !vm.busy, icon = CampusIcons.Plus) }
    val list = vm.goals
    if (list == null) { loadingItem(vm, "goals-loading"); return }
    if (list.isEmpty()) item(key = "goals-empty") {
        EmptyState("No goals yet", "Set a goal, like finishing a unit by a date, and tick it off when it's done.")
    }
    val sorted = sortGoals(list)
    val open = sorted.filter { it.status != "DONE" }
    val done = sorted.filter { it.status == "DONE" }
    if (open.isNotEmpty()) item(key = "goals-open-head") { SectionHeader("Open") }
    items(open, key = { "goal-${it.id}" }) { g -> GoalCard(g, vm, dialogs) }
    if (done.isNotEmpty()) item(key = "goals-done-head") { SectionHeader("Done") }
    items(done, key = { "goal-${it.id}" }) { g -> GoalCard(g, vm, dialogs) }
}

/** "CS101 · Data Structures · by Wed 2 Dec · target 5 h". */
private fun goalLine(g: StudyGoal): String = listOfNotNull(
    g.subjectCode?.let { code -> listOfNotNull(code, g.subject).joinToString(" · ") },
    g.targetDate?.let { d -> "by " + (parseStudyDate(d)?.let { studyDateLong(it) } ?: d) },
    g.targetMinutes?.let { "target ${studyMinutes(it)}" },
).joinToString(" · ").ifEmpty { "No subject or date" }

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun GoalCard(g: StudyGoal, vm: StudyPlannerViewModel, dialogs: PlannerDialogs) {
    val done = g.status == "DONE"
    InfoCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(g.title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            StatusChip(if (done) "Done" else "Open", if (done) Tone.Positive else Tone.Accent)
        }
        if (g.overdue) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { StatusChip("Overdue", Tone.Warning) }
        Text(goalLine(g), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        g.details?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        if (done) g.completedAt?.let {
            Text("Done ${studyStamp(it)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton({ vm.markGoal(g) }, enabled = !vm.busy) { Text(if (done) "Undo" else "Mark done") }
            TextButton({ vm.openGoalForm(g) }, enabled = !vm.busy) { Text("Edit") }
            TextButton({ dialogs.deleteGoal = g }, enabled = !vm.busy,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Delete") }
        }
    }
}

internal fun LazyListScope.goalFormPage(vm: StudyPlannerViewModel, dialogs: PlannerDialogs) {
    item(key = "goal-form") {
        val f = vm.goalForm
        val editing = vm.editingGoal
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            InfoCard {
                OutlinedTextField(f.title, { v -> vm.updateGoalForm(vm.goalForm.copy(title = v.take(160))) }, Modifier.fillMaxWidth(),
                    label = { Text("Goal") }, placeholder = { Text("Finish unit 3 revision") }, singleLine = true)
                OutlinedTextField(f.details, { v -> vm.updateGoalForm(vm.goalForm.copy(details = v.take(500))) },
                    Modifier.fillMaxWidth(), label = { Text("Details (optional)") }, minLines = 2)
                if (vm.subjects.isNotEmpty()) {
                    Text("Subject (optional)", style = MaterialTheme.typography.labelLarge)
                    ChoiceChip("Choose subject", vm.subjects.map { it.id.toString() to "${it.code} · ${it.name}" },
                        f.subjectId?.toString(), allLabel = "No subject") { id ->
                        vm.updateGoalForm(vm.goalForm.copy(subjectId = id?.toLongOrNull()))
                    }
                }
                DateField(f.targetDate, { v -> vm.updateGoalForm(vm.goalForm.copy(targetDate = v)) }, "Target date (optional)")
                NumberField(f.targetMinutes, { v -> vm.updateGoalForm(vm.goalForm.copy(targetMinutes = v)) },
                    "Study time target in minutes (optional)", Modifier.fillMaxWidth())
            }
            vm.formProblem?.let { MessageBanner(it, MessageKind.Error) }
            PrimaryButton(if (editing == null) "Add goal" else "Save changes", { vm.saveGoal() }, enabled = !vm.busy,
                icon = CampusIcons.Check)
            if (editing != null) SecondaryButton("Delete goal", { dialogs.deleteGoal = editing }, enabled = !vm.busy,
                icon = CampusIcons.Trash, danger = true)
        }
    }
}

// ---- Exam dates (the student's own) ----

private fun examTone(daysLeft: Long) = when {
    daysLeft < 0 -> Tone.Neutral
    daysLeft <= 7 -> Tone.Warning
    else -> Tone.Accent
}

internal fun LazyListScope.examsPage(vm: StudyPlannerViewModel, dialogs: PlannerDialogs) {
    item(key = "exams-intro") {
        MessageBanner("These are exam dates you add yourself to plan revision. Check official dates with your college.")
    }
    item(key = "exams-add") { PrimaryButton("Add exam date", { vm.openExamForm() }, enabled = !vm.busy, icon = CampusIcons.Plus) }
    val list = vm.exams
    if (list == null) { loadingItem(vm, "exams-loading"); return }
    if (list.isEmpty()) item(key = "exams-empty") {
        EmptyState("No exam dates yet", "Add the date of an exam to see how much time is left and make a revision plan.")
    }
    items(sortExams(list), key = { "exam-${it.id}" }) { e -> ExamCard(e, vm, dialogs) }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun ExamCard(e: StudyExam, vm: StudyPlannerViewModel, dialogs: PlannerDialogs) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    InfoCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(e.title, style = MaterialTheme.typography.titleSmall)
                Text("${e.subjectCode} · ${e.subject}", style = MaterialTheme.typography.bodySmall, color = muted)
            }
            StatusChip(examDaysLeft(e.daysLeft), examTone(e.daysLeft))
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            StatusChip(e.label, Tone.Neutral)
        }
        InfoRow("Date", parseStudyDate(e.date)?.let { studyDateLong(it) } ?: e.date)
        InfoRow("Topics", topicsText(e.topicsDone, e.topicsTotal))
        InfoRow("Study time since you added it", "Completed ${studyMinutes(e.completedMinutes)} · planned ${studyMinutes(e.plannedMinutes)}" +
            (e.targetMinutes?.let { " · target ${studyMinutes(it)}" } ?: ""))
        e.notes?.takeIf { it.isNotBlank() }?.let { InfoRow("Notes", it) }
        if (canPlanRevision(e)) SecondaryButton("Make revision plan", { vm.makeRevisionPlan(e) }, enabled = !vm.busy,
            icon = CampusIcons.Calendar)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton({ vm.openExamForm(e) }, enabled = !vm.busy) { Text("Edit") }
            TextButton({ dialogs.deleteExam = e }, enabled = !vm.busy,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Delete") }
        }
    }
}

internal fun LazyListScope.examFormPage(vm: StudyPlannerViewModel, dialogs: PlannerDialogs) {
    item(key = "exam-form") {
        val f = vm.examForm
        val editing = vm.editingExam
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            MessageBanner("This is your own date, not an official one.")
            InfoCard {
                if (vm.subjects.isEmpty()) MessageBanner("Your class has no subjects yet.")
                else ChoiceChip("Choose subject", vm.subjects.map { it.id.toString() to "${it.code} · ${it.name}" },
                    f.subjectId?.toString(), allLabel = null) { id -> vm.updateExamForm(vm.examForm.copy(subjectId = id?.toLongOrNull())) }
                OutlinedTextField(f.title, { v -> vm.updateExamForm(vm.examForm.copy(title = v.take(120))) }, Modifier.fillMaxWidth(),
                    label = { Text("Exam") }, placeholder = { Text("End of semester exam") }, singleLine = true)
                DateField(f.date, { v -> vm.updateExamForm(vm.examForm.copy(date = v)) }, "Exam date")
                NumberField(f.targetMinutes, { v -> vm.updateExamForm(vm.examForm.copy(targetMinutes = v)) },
                    "Revision target in minutes (optional)", Modifier.fillMaxWidth())
                OutlinedTextField(f.notes, { v -> vm.updateExamForm(vm.examForm.copy(notes = v.take(500))) }, Modifier.fillMaxWidth(),
                    label = { Text("Notes (optional)") }, minLines = 2)
            }
            vm.formProblem?.let { MessageBanner(it, MessageKind.Error) }
            PrimaryButton(if (editing == null) "Add exam date" else "Save changes", { vm.saveExam() }, enabled = !vm.busy,
                icon = CampusIcons.Check)
            if (editing != null) SecondaryButton("Delete exam date", { dialogs.deleteExam = editing }, enabled = !vm.busy,
                icon = CampusIcons.Trash, danger = true)
        }
    }
}

// ---- Notices ----

internal fun LazyListScope.noticesPage(vm: StudyPlannerViewModel) {
    val list = vm.notices
    if (list == null) { loadingItem(vm, "notices-loading"); return }
    if (list.isEmpty()) item(key = "notices-empty") {
        EmptyState("No notices", "Reminders about your study sessions, exams and goals appear here.")
    }
    items(sortNotices(list), key = { "notice-${it.id}" }) { n -> NoticeRow(n, !vm.busy) { vm.readNotice(n) } }
}

@Composable
private fun NoticeRow(n: StudyNotice, enabled: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium,
        color = if (n.read) scheme.surfaceContainerLowest else scheme.surfaceContainerLow,
        border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.7f))) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top) {
            Box(Modifier.padding(top = 6.dp).size(8.dp).background(if (n.read) scheme.surfaceContainerLowest else scheme.primary, CircleShape))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(n.title, style = MaterialTheme.typography.titleSmall,
                    fontWeight = if (n.read) FontWeight.Normal else FontWeight.Bold)
                if (n.body.isNotBlank()) Text(n.body, style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (n.read) FontWeight.Normal else FontWeight.SemiBold)
                Text(studyStamp(n.createdAt) + if (n.read) "" else " · Unread", style = MaterialTheme.typography.bodySmall,
                    color = scheme.outline)
            }
        }
    }
}

// ---- Dialogs ----

/** Which phase 2 confirmation or rename dialog is open. */
@Stable
internal class PlannerDialogs {
    var renameTopic by mutableStateOf<StudyTopic?>(null)
    var renameText by mutableStateOf("")
    var deleteTopic by mutableStateOf<StudyTopic?>(null)
    var deleteGoal by mutableStateOf<StudyGoal?>(null)
    var deleteExam by mutableStateOf<StudyExam?>(null)
}

@Composable
internal fun PlannerDialogsHost(vm: StudyPlannerViewModel, d: PlannerDialogs) {
    d.renameTopic?.let { t ->
        val problem = topicTitleProblem(d.renameText)
        ConfirmDialog("Rename topic", "Give this topic a new name.", "Save",
            onConfirm = { val title = d.renameText; d.renameTopic = null; vm.renameTopic(t, title) },
            onDismiss = { d.renameTopic = null },
            confirmEnabled = problem == null && d.renameText.trim() != t.title) {
            OutlinedTextField(d.renameText, { d.renameText = it.take(160) }, Modifier.fillMaxWidth(), label = { Text("Topic") },
                singleLine = true, supportingText = if (problem != null) ({ Text(problem) }) else null)
        }
    }
    d.deleteTopic?.let { t ->
        ConfirmDialog("Delete this topic?", "\"${t.title}\" is removed from your topics for good.", "Delete",
            { d.deleteTopic = null; vm.deleteTopic(t) }, { d.deleteTopic = null }, danger = true)
    }
    d.deleteGoal?.let { g ->
        ConfirmDialog("Delete this goal?", "\"${g.title}\" is removed for good.", "Delete",
            { d.deleteGoal = null; vm.deleteGoal(g) }, { d.deleteGoal = null }, danger = true)
    }
    d.deleteExam?.let { e ->
        ConfirmDialog("Delete this exam date?", "\"${e.title}\" (${e.subjectCode}) is removed for good. Sessions already on your plan stay.",
            "Delete", { d.deleteExam = null; vm.deleteExam(e) }, { d.deleteExam = null }, danger = true)
    }
}

// ---- Shared parts ----

@Composable
private fun MutedText(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** While a list has not arrived yet: a short line under the progress bar (errors show above with Retry). */
private fun LazyListScope.loadingItem(vm: StudyPlannerViewModel, key: String) {
    if (vm.loading && vm.error == null) item(key = key) { MutedText("Loading…") }
}
