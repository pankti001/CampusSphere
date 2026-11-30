package com.campussphere.app.presentation.planner

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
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

/**
 * The student's study planner. First visit runs a four-step setup; after that the planner home leads to the daily and
 * weekly plan, session details, the add/edit form, progress and study preferences (phase 1), and to suggested plans,
 * subjects and topics, goals, the student's own exam dates and notices (phase 2, pages in StudyPlannerPhase2Pages.kt),
 * and the study assistant chat (phase 3, StudyAssistantPage.kt).
 */
@Composable
fun StudyPlannerScreen(repo: StudyRepository, auth: () -> String, lost: (Int) -> Unit, keep: ViewModelStoreOwner? = null,
                       onExplain: ((subjectId: Long, topic: String) -> Unit)? = null, exit: () -> Unit) {
    // With [keep] (owned by the caller), the planner stays where it was while the AI tutor explains a topic.
    val owner = remember { object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() } }
    DisposableEffect(owner) { onDispose { owner.viewModelStore.clear() } }
    val vm = viewModel<StudyPlannerViewModel>(viewModelStoreOwner = keep ?: owner) { StudyPlannerViewModel(repo, auth, lost) }
    LaunchedEffect(vm) { if (!vm.loaded) vm.load() }

    var confirmDelete by remember { mutableStateOf(false) }
    var confirmCancel by remember { mutableStateOf(false) }
    var completing by remember { mutableStateOf<String?>(null) }
    val dialogs = remember { PlannerDialogs() }
    val back: () -> Unit = { if (!vm.back()) exit() }
    BackHandler { if (!vm.busy) back() }

    val page = vm.page
    val today = LocalDate.now()
    val enrolled = vm.profile?.academic?.enrolled == true
    val editing = vm.editing
    val plan = vm.plan
    val previewWaiting = page == PlannerPage.PLAN_PREVIEW && plan != null && plan.status == "PENDING" &&
        vm.planStale == null && plan.items.isNotEmpty()

    // The assistant is a chat: its own layout keeps the list scrolled to the newest message (StudyAssistantPage.kt).
    if (page == PlannerPage.ASSISTANT) StudyAssistantPage(vm.assistant, onBack = back, backEnabled = !vm.busy,
        openPlan = { vm.openPlanById(it) })
    else CampusPage(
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
            PlannerPage.PLAN_PREVIEW -> plan?.let { planTitle(it.kind) } ?: "Suggested plan"
            PlannerPage.SUBJECTS -> "Subjects & topics"
            PlannerPage.SUBJECT -> vm.subjectTopics?.subject?.code ?: "Subject"
            PlannerPage.GOALS -> "Goals"
            PlannerPage.GOAL_FORM -> if (vm.editingGoal == null) "Add goal" else "Edit goal"
            PlannerPage.EXAMS -> "Exams"
            PlannerPage.EXAM_FORM -> if (vm.editingExam == null) "Add exam date" else "Edit exam date"
            PlannerPage.NOTICES -> "Notices"
            PlannerPage.ASSISTANT -> "Study assistant"
        },
        subtitle = when (page) {
            PlannerPage.SETUP -> if (enrolled) "Step ${vm.setupStep + 1} of 4" else null
            PlannerPage.DETAIL -> vm.selected?.let { "${it.subjectCode} · ${it.subject}" }
            PlannerPage.PROGRESS -> "This week"
            PlannerPage.PLAN_PREVIEW -> "A suggestion. Nothing is saved until you use it."
            PlannerPage.SUBJECT -> vm.subjectTopics?.subject?.name
            PlannerPage.EXAMS, PlannerPage.EXAM_FORM -> "Your own dates, not official"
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
            PlannerPage.PLAN_PREVIEW -> "preview-${plan?.id}"
            PlannerPage.SUBJECT -> "subject-${vm.subjectTopics?.subject?.id}"
            PlannerPage.GOAL_FORM -> "goal-form-${vm.editingGoal?.id ?: "new"}"
            PlannerPage.EXAM_FORM -> "exam-form-${vm.editingExam?.id ?: "new"}"
            else -> page.name
        },
        error = vm.error,
        onRetry = { vm.retry() },
        notice = vm.notice,
        actions = {
            when (page) {
                PlannerPage.HOME -> if (vm.profile != null) {
                    AssistantButton(vm)
                    val unread = vm.home?.unreadNotices ?: 0
                    IconButton({ vm.openNotices() }, enabled = !vm.busy) {
                        BadgedBox(badge = { if (unread > 0) Badge { Text(if (unread > 99) "99+" else unread.toString()) } }) {
                            Icon(CampusIcons.Bell, if (unread > 0) "Notices, $unread unread" else "Notices")
                        }
                    }
                }
                PlannerPage.PLAN -> AssistantButton(vm)
                PlannerPage.NOTICES -> if (vm.notices.orEmpty().any { !it.read }) {
                    TextButton({ vm.readAllNotices() }, enabled = !vm.busy) { Text("Mark all read") }
                }
                else -> {}
            }
        },
        bottomBar = when {
            page == PlannerPage.SETUP && enrolled -> ({ SetupBar(vm) })
            previewWaiting -> ({ PlanPreviewBar(vm) })
            else -> null
        },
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
            PlannerPage.PLAN_PREVIEW -> planPreviewPage(vm, today)
            PlannerPage.SUBJECTS -> subjectsPage(vm)
            PlannerPage.SUBJECT -> subjectPage(vm, dialogs, onExplain)
            PlannerPage.GOALS -> goalsPage(vm, dialogs)
            PlannerPage.GOAL_FORM -> goalFormPage(vm, dialogs)
            PlannerPage.EXAMS -> examsPage(vm, dialogs)
            PlannerPage.EXAM_FORM -> examFormPage(vm, dialogs)
            PlannerPage.NOTICES -> noticesPage(vm)
            PlannerPage.ASSISTANT -> {}
        }
    }

    PlannerDialogsHost(vm, dialogs)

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

/** The small study assistant shortcut in the top bar of the planner home and My plan. */
@Composable
private fun AssistantButton(vm: StudyPlannerViewModel) {
    IconButton({ vm.openAssistant() }, enabled = !vm.busy) { Icon(CampusIcons.Assistant, "Study assistant") }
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
                MessageBanner("After saving you can make your first week plan, or add sessions yourself.")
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
