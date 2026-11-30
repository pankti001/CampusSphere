package com.campussphere.app.presentation.planner

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.campussphere.app.data.repository.StudyRepository
import com.campussphere.app.ui.brand.*
import java.time.LocalDate
import java.time.LocalTime

/**
 * The student's study planner (phase 1: manual planning). First visit runs a four-step setup; after that the planner
 * home leads to the daily and weekly plan, session details, the add/edit form, progress and study preferences.
 */
@Composable
fun StudyPlannerScreen(repo: StudyRepository, auth: () -> String, lost: (Int) -> Unit, exit: () -> Unit) {
    val owner = remember { object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() } }
    DisposableEffect(owner) { onDispose { owner.viewModelStore.clear() } }
    val vm = viewModel<StudyPlannerViewModel>(viewModelStoreOwner = owner) { StudyPlannerViewModel(repo, auth, lost) }
    LaunchedEffect(vm) { if (!vm.loaded) vm.load() }

    var confirmDelete by remember { mutableStateOf(false) }
    var confirmCancel by remember { mutableStateOf(false) }
    var completing by remember { mutableStateOf<String?>(null) }
    val back: () -> Unit = { if (!vm.back()) exit() }
    BackHandler { if (!vm.busy) back() }

    val page = vm.page
    val today = LocalDate.now()
    val enrolled = vm.profile?.academic?.enrolled == true
    val editing = vm.editing

    CampusPage(
        title = when (page) {
            PlannerPage.SETUP -> "Set up study planner"
            PlannerPage.HOME -> "Study planner"
            PlannerPage.PLAN -> "My plan"
            PlannerPage.DETAIL -> "Study session"
            PlannerPage.FORM -> when {
                editing == null -> "Add study session"
                editing.status == "MISSED" -> "Reschedule session"
                else -> "Edit session"
            }
            PlannerPage.PROGRESS -> "Progress"
            PlannerPage.PREFERENCES -> "Study preferences"
        },
        subtitle = when (page) {
            PlannerPage.SETUP -> if (enrolled) "Step ${vm.setupStep + 1} of 4" else null
            PlannerPage.DETAIL -> vm.selected?.let { "${it.subjectCode} · ${it.subject}" }
            PlannerPage.PROGRESS -> "This week"
            else -> null
        },
        onBack = back,
        backEnabled = !vm.busy,
        busy = vm.loading || vm.busy,
        stateKey = when (page) {
            PlannerPage.SETUP -> "setup-${vm.setupStep}"
            PlannerPage.PLAN -> if (vm.planTab == 0) "plan-day-${vm.planDate}" else "plan-week-${vm.planWeekStart}"
            PlannerPage.DETAIL -> "detail-${vm.selected?.id}"
            PlannerPage.FORM -> "form-${editing?.id ?: "new"}"
            else -> page.name
        },
        error = vm.error,
        onRetry = { vm.retry() },
        notice = vm.notice,
        bottomBar = if (page == PlannerPage.SETUP && enrolled) ({ SetupBar(vm) }) else null,
    ) {
        when (page) {
            PlannerPage.SETUP -> setupPage(vm, exit)
            PlannerPage.HOME -> homePage(vm, today)
            PlannerPage.PLAN -> planPage(vm, today)
            PlannerPage.DETAIL -> detailPage(vm, complete = { completing = it.toString() },
                cancel = { confirmCancel = true }, delete = { confirmDelete = true })
            PlannerPage.FORM -> formPage(vm)
            PlannerPage.PROGRESS -> progressPage(vm, today)
            PlannerPage.PREFERENCES -> preferencesPage(vm)
        }
    }

    completing?.let { text ->
        val minutes = text.toIntOrNull()
        ConfirmDialog("Complete session?", "How many minutes did you actually study?", "Complete",
            onConfirm = { completing = null; vm.changeStatus("COMPLETE", minutes) }, onDismiss = { completing = null },
            confirmEnabled = minutes != null && minutes in 0..720) {
            OutlinedTextField(text, { completing = it.filter(Char::isDigit).take(3) }, Modifier.fillMaxWidth(),
                label = { Text("Minutes studied") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                supportingText = { Text("0 to 720 minutes") })
        }
    }
    if (confirmCancel) ConfirmDialog("Cancel this session?", "It stays on your plan, marked as cancelled.", "Cancel session",
        { confirmCancel = false; vm.changeStatus("CANCEL") }, { confirmCancel = false }, danger = true)
    if (confirmDelete) ConfirmDialog("Delete this session?", "It's removed from your plan for good.", "Delete",
        { confirmDelete = false; vm.delete() }, { confirmDelete = false }, danger = true)
    if (vm.askKeep) ConfirmDialog("Keep it anyway?",
        vm.check?.warnings?.takeIf { it.isNotEmpty() }?.joinToString("\n") ?: "That time is outside your study hours or after your semester ends.",
        "Keep it",
        { vm.saveSession(keep = true) }, { vm.askKeep = false })
}

// ---- Setup ----

@Composable
private fun SetupBar(vm: StudyPlannerViewModel) {
    val step = vm.setupStep
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (step > 0) SecondaryButton("Back", { vm.formProblem = null; vm.setupStep = step - 1 }, Modifier.weight(1f),
            enabled = !vm.busy)
        PrimaryButton(if (step == 3) "Save and start" else "Next", {
            when (step) {
                0 -> vm.setupStep = 1
                1 -> vm.prefsForm.availabilityProblem().let { vm.formProblem = it; if (it == null) vm.setupStep = 2 }
                2 -> vm.prefsForm.choicesProblem().let { vm.formProblem = it; if (it == null) vm.setupStep = 3 }
                else -> vm.savePreferences(complete = true)
            }
        }, Modifier.weight(1f), enabled = !vm.busy, icon = if (step == 3) CampusIcons.Check else null)
    }
}

private fun LazyListScope.setupPage(vm: StudyPlannerViewModel, exit: () -> Unit) {
    val profile = vm.profile ?: return
    val academic = profile.academic
    if (!academic.enrolled) {
        item(key = "setup-not-enrolled") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                EmptyState("Not enrolled yet", "You're not enrolled in a class yet. Ask your college to enroll you.")
                SecondaryButton("Close", exit)
            }
        }
        return
    }
    val update: ((PreferencesForm) -> PreferencesForm) -> Unit = { change ->
        vm.prefsForm = change(vm.prefsForm); vm.formProblem = null
    }
    when (vm.setupStep) {
        0 -> item(key = "setup-academic") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                MessageBanner("Your class details come from your college. Next, tell us when you like to study.")
                AcademicCard(vm)
            }
        }
        1 -> item(key = "setup-availability") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SectionHeader("Availability")
                AvailabilityFields(vm.prefsForm, update)
                vm.formProblem?.let { MessageBanner(it, MessageKind.Error) }
            }
        }
        2 -> item(key = "setup-preferences") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SectionHeader("Preferences")
                ChoiceFields(vm.prefsForm, vm.subjects, update)
                vm.formProblem?.let { MessageBanner(it, MessageKind.Error) }
            }
        }
        else -> item(key = "setup-review") {
            val f = vm.prefsForm
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                MessageBanner("You can add sessions now; automatic plans come next.")
                HomeCard("Your class", action = "View", onAction = { vm.setupStep = 0 }) {
                    InfoRow("Class", listOfNotNull(academic.program, academic.semester, academic.division).joinToString(" · ")
                        .ifEmpty { "Not set" })
                    InfoRow("Subjects", vm.subjects.size.toString())
                }
                HomeCard("Availability", action = "Edit", onAction = { vm.setupStep = 1 }) { AvailabilitySummary(f) }
                HomeCard("Preferences", action = "Edit", onAction = { vm.setupStep = 2 }) { ChoicesSummary(f, vm) }
                vm.formProblem?.let { MessageBanner(it, MessageKind.Error) }
            }
        }
    }
}

@Composable
private fun AcademicCard(vm: StudyPlannerViewModel) {
    val a = vm.profile?.academic ?: return
    InfoCard {
        a.college?.let { InfoRow("College", it) }
        a.department?.let { InfoRow("Department", it) }
        a.program?.let { InfoRow("Program", it) }
        InfoRow("Academic year", a.academicYear ?: "Not set")
        InfoRow("Semester", listOfNotNull(a.semester, a.division?.let { "Division $it" }).joinToString(" · ").ifEmpty { "Not set" })
        a.semesterEnds?.let { d -> InfoRow("Semester ends", parseStudyDate(d)?.let { studyDateLong(it) } ?: d) }
        InfoRow("Lessons a week", a.lessonsPerWeek.toString())
        InfoRow("Subjects", vm.subjects.joinToString("\n") { "${it.code} · ${it.name}" }.ifEmpty { "No subjects yet" })
    }
}

@Composable
private fun AvailabilitySummary(f: PreferencesForm) {
    InfoRow("Study days", studyDaysLabel(f.days))
    InfoRow("Study hours", "${f.from}–${f.to}")
    InfoRow("Targets", "${minutesText(f.daily)} a day · ${minutesText(f.weekly)} a week")
    val after = f.breakAfter.trim()
    InfoRow("Sessions", "${minutesText(f.session)} each, a ${minutesText(f.breakMinutes)} break after " +
        if (after == "1") "every session" else "every $after sessions")
}

@Composable
private fun ChoicesSummary(f: PreferencesForm, vm: StudyPlannerViewModel) {
    InfoRow("Time of day", TIMES_OF_DAY.firstOrNull { it.first == f.timeOfDay }?.second ?: f.timeOfDay)
    InfoRow("Session style", SESSION_STYLES.firstOrNull { it.first == f.sessionStyle }?.second ?: f.sessionStyle)
    InfoRow("Focus subjects", vm.subjects.filter { it.id in f.focus }.joinToString(", ") { it.code }.ifEmpty { "None" })
    InfoRow("Personal goals", f.goals.trim().ifEmpty { "None" })
}

private fun minutesText(text: String) = text.trim().toIntOrNull()?.let { studyMinutes(it) } ?: text

// ---- Home ----

private fun LazyListScope.homePage(vm: StudyPlannerViewModel, today: LocalDate) {
    val profile = vm.profile ?: return
    val day = vm.today
    val week = vm.week
    item(key = "home-hello") {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(studyGreeting(LocalTime.now().hour), style = MaterialTheme.typography.headlineSmall)
            val a = profile.academic
            Text(listOfNotNull(a.program, a.semester, a.division).joinToString(" · ").ifEmpty { "Your study plan" },
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
    item(key = "home-shortcuts") {
        ShortcutGrid(listOf(
            Shortcut("Add study session", CampusIcons.Plus, 0) { vm.openNew(today) },
            Shortcut("My plan", CampusIcons.Calendar, 0) { vm.openPlan(today) },
            Shortcut("Progress", CampusIcons.Chart, 0) { vm.openProgress() },
            Shortcut("Study preferences", CampusIcons.Settings, 0) { vm.openPreferences() },
        ))
    }
    item(key = "home-today-head") {
        SectionHeader("Today's sessions", action = { TextButton({ vm.openNew(today) }, enabled = !vm.busy) { Text("Add") } })
    }
    if (day != null && day.sessions.isEmpty()) item(key = "home-today-empty") {
        Text(if (day.studyDay) "Nothing planned for today yet." else "Today isn't one of your study days.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    items(day?.sessions.orEmpty(), key = { "home-session-${it.id}" }) { s -> SessionRow(s) { vm.openDetail(s) } }
    if (week != null) {
        item(key = "home-week") {
            HomeCard("This week", action = "Week plan", onAction = { vm.openPlan(today, weekly = true) }) {
                WeekTarget(week.weeklyTargetMinutes, week.plannedMinutes, week.completedMinutes)
            }
        }
        if (week.bySubject.isNotEmpty()) {
            item(key = "home-subjects-head") { SectionHeader("By subject this week") }
            items(week.bySubject, key = { "home-subject-${it.subjectId}" }) { SubjectRow(it) }
        }
    }
}

// ---- Preferences ----

private fun LazyListScope.preferencesPage(vm: StudyPlannerViewModel) {
    if (vm.profile == null) return
    val update: ((PreferencesForm) -> PreferencesForm) -> Unit = { change ->
        vm.prefsForm = change(vm.prefsForm); vm.formProblem = null
    }
    item(key = "prefs-availability") {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SectionHeader("Availability")
            AvailabilityFields(vm.prefsForm, update)
        }
    }
    item(key = "prefs-choices") {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SectionHeader("Preferences")
            ChoiceFields(vm.prefsForm, vm.subjects, update)
        }
    }
    item(key = "prefs-save") {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            vm.formProblem?.let { MessageBanner(it, MessageKind.Error) }
            PrimaryButton("Save preferences", { vm.savePreferences(complete = false) }, enabled = !vm.busy,
                icon = CampusIcons.Check)
        }
    }
}
