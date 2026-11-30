package com.campussphere.app.presentation.planner

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.campussphere.app.data.remote.api.*
import com.campussphere.app.data.repository.StudyFailure
import com.campussphere.app.data.repository.StudyRepository
import com.campussphere.app.ui.brand.Tone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

// ---- Pure helpers (unit tested) ----

val STUDY_DAYS = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
val TIMES_OF_DAY = listOf("MORNING" to "Morning", "AFTERNOON" to "Afternoon", "EVENING" to "Evening", "ANY" to "Any time")
val SESSION_STYLES = listOf("SHORT" to "Short sessions", "LONG" to "Long sessions")
val STUDY_STATUSES = listOf("PLANNED" to "Planned", "IN_PROGRESS" to "In progress", "COMPLETED" to "Completed",
    "MISSED" to "Missed", "CANCELLED" to "Cancelled")

fun studyStatusLabel(status: String) = STUDY_STATUSES.firstOrNull { it.first == status }?.second ?: status

fun studyStatusTone(status: String) = when (status) {
    "PLANNED" -> Tone.Accent
    "IN_PROGRESS" -> Tone.Warning
    "COMPLETED" -> Tone.Positive
    "MISSED" -> Tone.Danger
    else -> Tone.Neutral
}

/** "45 min", "1 h", "1 h 30 min". */
fun studyMinutes(minutes: Int): String {
    val m = minutes.coerceAtLeast(0)
    val h = m / 60
    val r = m % 60
    return when {
        h == 0 -> "$r min"
        r == 0 -> "$h h"
        else -> "$h h $r min"
    }
}

/** Compact form for number tiles: "45m", "1h", "1h 30m". */
fun studyMinutesShort(minutes: Int): String {
    val m = minutes.coerceAtLeast(0)
    val h = m / 60
    val r = m % 60
    return when {
        h == 0 -> "${r}m"
        r == 0 -> "${h}h"
        else -> "${h}h ${r}m"
    }
}

/** "18:00:00" or "18:00" → "18:00". */
fun studyTime(time: String?): String = time?.trim()?.take(5).orEmpty()

fun studySpan(start: String?, end: String?) = "${studyTime(start)}–${studyTime(end)}"

/** What is left of a target; never below zero. */
fun remainingMinutes(target: Int, completed: Int) = (target - completed).coerceAtLeast(0)

/** Days 1 = Monday … 7 = Sunday as a bit set (Monday is bit 0), the same as the server stores them. */
fun daysToMask(days: Collection<Int>): Int = days.filter { it in 1..7 }.fold(0) { acc, d -> acc or (1 shl (d - 1)) }

fun maskToDays(mask: Int): List<Int> = (1..7).filter { mask and (1 shl (it - 1)) != 0 }

/** "Mon, Wed, Fri", "Mon–Fri", or "Every day". */
fun studyDaysLabel(days: Collection<Int>): String {
    val sorted = days.filter { it in 1..7 }.distinct().sorted()
    return when {
        sorted.isEmpty() -> "No days"
        sorted.size == 7 -> "Every day"
        sorted.size >= 3 && sorted.last() - sorted.first() == sorted.size - 1 ->
            "${STUDY_DAYS[sorted.first() - 1]}–${STUDY_DAYS[sorted.last() - 1]}"
        else -> sorted.joinToString(", ") { STUDY_DAYS[it - 1] }
    }
}

fun parseStudyDate(text: String): LocalDate? = runCatching { LocalDate.parse(text.trim()) }.getOrNull()

private val TIME_PATTERN = Regex("^([01]?\\d|2[0-3]):([0-5]\\d)(:[0-5]\\d)?$")

/** Accepts "9:30", "09:30" or "09:30:00". */
fun parseStudyTime(text: String): LocalTime? =
    TIME_PATTERN.matchEntire(text.trim())?.let { LocalTime.of(it.groupValues[1].toInt(), it.groupValues[2].toInt()) }

fun formatStudyTime(time: LocalTime): String = String.format(Locale.UK, "%02d:%02d", time.hour, time.minute)

fun weekStartOf(date: LocalDate): LocalDate = date.minusDays(date.dayOfWeek.value - 1L)

/** "Today", "Tomorrow", "Yesterday" or "Tue 1 Dec". */
fun studyDateLabel(date: LocalDate, today: LocalDate): String = when (date) {
    today -> "Today"
    today.plusDays(1) -> "Tomorrow"
    today.minusDays(1) -> "Yesterday"
    else -> date.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.UK))
}

fun studyDateLong(date: LocalDate): String = date.format(DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", Locale.UK))

/** "1 Dec – 7 Dec" for the week starting [start]. */
fun studyWeekLabel(start: LocalDate): String {
    val f = DateTimeFormatter.ofPattern("d MMM", Locale.UK)
    return "${start.format(f)} – ${start.plusDays(6).format(f)}"
}

fun studyGreeting(hour: Int) = when {
    hour < 12 -> "Good morning"
    hour < 17 -> "Good afternoon"
    else -> "Good evening"
}

/** What the student may do with a session now; the same rules the server applies. */
fun studyActions(session: StudySession, now: LocalDateTime): List<String> {
    val date = parseStudyDate(session.date)
    val time = parseStudyTime(session.start)
    val starts = if (date != null && time != null) LocalDateTime.of(date, time) else null
    val open = session.status == "PLANNED" || session.status == "IN_PROGRESS"
    return buildList {
        if (session.status == "PLANNED" && starts != null && !now.isBefore(starts.minusMinutes(30))) add("START")
        if (open) add("COMPLETE")
        if (open && starts != null && !now.isBefore(starts)) add("MISS")
        if (session.status == "PLANNED") add("CANCEL")
    }
}

/** Only planned or missed sessions can be edited (editing a missed one reschedules it). */
fun studyCanEdit(session: StudySession) = session.status == "PLANNED" || session.status == "MISSED"

/** The availability and preference steps of setup, as typed. Numbers stay text until they are checked. */
data class PreferencesForm(
    val days: Set<Int> = setOf(1, 2, 3, 4, 5),
    val from: String = "18:00",
    val to: String = "21:00",
    val daily: String = "90",
    val weekly: String = "450",
    val session: String = "45",
    val breakMinutes: String = "10",
    val breakAfter: String = "2",
    val timeOfDay: String = "EVENING",
    val sessionStyle: String = "SHORT",
    val focus: Set<Long> = emptySet(),
    val goals: String = "",
) {
    fun availabilityProblem(): String? {
        val start = parseStudyTime(from)
        val end = parseStudyTime(to)
        val d = daily.trim().toIntOrNull()
        val w = weekly.trim().toIntOrNull()
        val s = session.trim().toIntOrNull()
        val b = breakMinutes.trim().toIntOrNull()
        val a = breakAfter.trim().toIntOrNull()
        return when {
            days.none { it in 1..7 } -> "Choose at least one study day."
            start == null || end == null -> "Write the times as HH:MM, for example 18:00."
            !end.isAfter(start) -> "Your study hours must end after they start."
            d == null || d !in 15..720 -> "The daily target must be 15 to 720 minutes."
            w == null || w < d || w > 5040 -> "The weekly target must be at least the daily target and at most 5040 minutes."
            s == null || s !in 15..240 -> "A session must be 15 to 240 minutes."
            b == null || b !in 0..60 -> "A break must be 0 to 60 minutes."
            a == null || a !in 1..6 -> "Take a break after 1 to 6 sessions."
            else -> null
        }
    }

    fun choicesProblem(): String? = when {
        TIMES_OF_DAY.none { it.first == timeOfDay } -> "Choose when you like to study."
        SESSION_STYLES.none { it.first == sessionStyle } -> "Choose short or long sessions."
        focus.size > 30 -> "Choose at most 30 focus subjects."
        goals.trim().length > 1000 -> "Personal goals can be at most 1000 characters."
        else -> null
    }

    fun problem(): String? = availabilityProblem() ?: choicesProblem()

    /** The exact body the server accepts, or null while the form has a problem. */
    fun toInput(completeSetup: Boolean, version: Int?): StudyPreferencesInput? {
        if (problem() != null) return null
        return StudyPreferencesInput(
            days = days.filter { it in 1..7 }.sorted(),
            from = formatStudyTime(parseStudyTime(from)!!),
            to = formatStudyTime(parseStudyTime(to)!!),
            dailyTargetMinutes = daily.trim().toInt(),
            weeklyTargetMinutes = weekly.trim().toInt(),
            sessionMinutes = session.trim().toInt(),
            breakMinutes = breakMinutes.trim().toInt(),
            breakAfterSessions = breakAfter.trim().toInt(),
            timeOfDay = timeOfDay,
            sessionStyle = sessionStyle,
            focusSubjectIds = focus.sorted(),
            personalGoals = goals.trim(),
            completeSetup = completeSetup,
            version = version,
        )
    }

    companion object {
        fun of(p: StudyPreferences) = PreferencesForm(
            days = p.days.toSet(), from = studyTime(p.from), to = studyTime(p.to), daily = p.dailyTargetMinutes.toString(),
            weekly = p.weeklyTargetMinutes.toString(), session = p.sessionMinutes.toString(),
            breakMinutes = p.breakMinutes.toString(), breakAfter = p.breakAfterSessions.toString(), timeOfDay = p.timeOfDay,
            sessionStyle = p.sessionStyle, focus = p.focusSubjectIds.orEmpty().toSet(), goals = p.personalGoals.orEmpty())
    }
}

/** The add/edit session form, as typed. */
data class SessionForm(
    val subjectId: Long? = null,
    val topic: String = "",
    val date: String = "",
    val start: String = "",
    val end: String = "",
    val goal: String = "",
    val notes: String = "",
) {
    fun problem(): String? {
        val s = parseStudyTime(start)
        val e = parseStudyTime(end)
        return when {
            subjectId == null -> "Choose a subject."
            topic.trim().length > 160 -> "The topic is too long (160 characters at most)."
            parseStudyDate(date) == null -> "Write the date as YYYY-MM-DD."
            s == null || e == null -> "Write the times as HH:MM, for example 18:00."
            !e.isAfter(s) -> "The end time must be after the start time."
            goal.trim().length > 300 -> "The goal is too long (300 characters at most)."
            notes.trim().length > 1000 -> "The notes are too long (1000 characters at most)."
            else -> null
        }
    }

    /** The exact body the server accepts, or null while the form has a problem. */
    fun toInput(keepOutsideHours: Boolean, version: Int?): StudySessionInput? {
        if (problem() != null) return null
        return StudySessionInput(subjectId, topic.trim(), goal.trim(), notes.trim(), parseStudyDate(date)!!.toString(),
            formatStudyTime(parseStudyTime(start)!!), formatStudyTime(parseStudyTime(end)!!), keepOutsideHours, version)
    }

    companion object {
        fun of(s: StudySession) = SessionForm(s.subjectId, s.topic.orEmpty(), s.date, studyTime(s.start), studyTime(s.end),
            s.goal.orEmpty(), s.notes.orEmpty())

        /** A new session on [date], starting at the student's usual time and lasting their usual session length. */
        fun new(date: LocalDate, prefs: StudyPreferences?): SessionForm {
            val start = prefs?.let { parseStudyTime(it.from) }
            val length = prefs?.sessionMinutes?.toLong() ?: 0L
            val end = start?.let { s -> s.plusMinutes(length).takeIf { length > 0 && it.isAfter(s) } }
            return SessionForm(date = date.toString(), start = start?.let { formatStudyTime(it) }.orEmpty(),
                end = end?.let { formatStudyTime(it) }.orEmpty())
        }
    }
}

enum class PlannerPage {
    SETUP, HOME, PLAN, DETAIL, FORM, PROGRESS, PREFERENCES,
    PLAN_PREVIEW, SUBJECTS, SUBJECT, GOALS, GOAL_FORM, EXAMS, EXAM_FORM, NOTICES,
    ASSISTANT,
}

/**
 * The student's study planner: manual planning (phase 1) plus suggested plans, topics, goals, exam dates and notices
 * (phase 2). Every request is for the signed-in student only; the server takes the student and college from the token.
 * Pages form a back stack, so Back always returns to the page the student came from.
 */
class StudyPlannerViewModel(
    private val repo: StudyRepository,
    private val auth: () -> String,
    private val lost: (Int) -> Unit,
) : ViewModel() {
    var page by mutableStateOf(PlannerPage.HOME); private set
    var setupStep by mutableIntStateOf(0)
    var planTab by mutableIntStateOf(0)

    var profile by mutableStateOf<StudyProfile?>(null); private set
    var home by mutableStateOf<StudyHome?>(null); private set
    var today by mutableStateOf<StudyDay?>(null); private set
    var progress by mutableStateOf<StudyProgress?>(null); private set
    var planDate by mutableStateOf(LocalDate.now()); private set
    var planDay by mutableStateOf<StudyDay?>(null); private set
    var planWeekStart by mutableStateOf(weekStartOf(LocalDate.now())); private set
    var planWeek by mutableStateOf<StudyWeek?>(null); private set
    var selected by mutableStateOf<StudySession?>(null); private set

    var prefsForm by mutableStateOf(PreferencesForm())
    var sessionForm by mutableStateOf(SessionForm()); private set
    /** The session being edited; null while adding a new one. */
    var editing by mutableStateOf<StudySession?>(null); private set
    var check by mutableStateOf<StudyCheck?>(null); private set
    private var checkedInput: StudySessionInput? = null
    var keepOutside by mutableStateOf(false)
    var askKeep by mutableStateOf(false)
    var formProblem by mutableStateOf<String?>(null)

    private var loads by mutableIntStateOf(0)
    val loading: Boolean get() = loads > 0
    var loaded by mutableStateOf(false); private set
    var busy by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    var notice by mutableStateOf<String?>(null); private set

    /** Pages under the current one; Back returns to the last of them. */
    private val history = ArrayList<PlannerPage>()

    // ---- Phase 2 state ----

    /** Shown on the home page right after first-time setup until the student makes a plan or skips. */
    var offerFirstPlan by mutableStateOf(false); private set

    var plan by mutableStateOf<StudyPlan?>(null); private set
    var ticked by mutableStateOf<Set<Int>>(emptySet()); private set
    /** Our message after STUDY_PLAN_CHANGED or STUDY_PLAN_USED; the preview then offers a new suggestion. */
    var planStale by mutableStateOf<String?>(null); private set
    private var planAsk: StudyPlanRequest? = null

    var subjectList by mutableStateOf<List<StudySubjectTopics>?>(null); private set
    var subjectTopics by mutableStateOf<StudySubjectTopics?>(null); private set
    var newTopic by mutableStateOf("")
    var topicProblem by mutableStateOf<String?>(null)

    var goals by mutableStateOf<List<StudyGoal>?>(null); private set
    var goalForm by mutableStateOf(GoalForm()); private set
    var editingGoal by mutableStateOf<StudyGoal?>(null); private set

    var exams by mutableStateOf<List<StudyExam>?>(null); private set
    var examForm by mutableStateOf(ExamForm()); private set
    var editingExam by mutableStateOf<StudyExam?>(null); private set

    var notices by mutableStateOf<List<StudyNotice>?>(null); private set

    // ---- Phase 3: study assistant (its state lives in StudyAssistant.kt) ----

    val assistant = StudyAssistantState(repo, auth, viewModelScope, lost,
        setupRequired = { viewModelScope.launch { quietly { repo.profile(auth()).also { profile = it; startSetup(it) } } } },
        // A confirmed card may have changed a session, goal or exam: refresh whatever the student has looked at.
        plannerChanged = { refreshLater { reloadViews(); if (goals != null) goals = repo.goals(auth()) } })

    /** A plan opened by id (from the assistant) while it loads. */
    private var wantedPlan: Long? = null

    val subjects: List<StudySubject> get() = profile?.academic?.subjects.orEmpty()
    val setupDone: Boolean get() = profile?.preferences?.setupCompleted == true && profile?.academic?.enrolled == true

    // ---- Loading ----

    /** Loads the profile and opens setup on the first visit, otherwise the planner home. */
    fun load() = fetch {
        val p = repo.profile(auth())
        profile = p
        loaded = true
        if (!p.academic.enrolled || p.preferences?.setupCompleted != true) startSetup(p)
        else {
            if (page == PlannerPage.SETUP) { history.clear(); page = PlannerPage.HOME }
            loadHomeNow()
        }
    }

    fun loadHome() = fetch { loadHomeNow() }

    /** The planner home in one request: today, next session, exams, deadlines, subjects, goals, suggestions. */
    private suspend fun loadHomeNow() {
        val h = repo.home(auth())
        home = h
        today = h.today
    }

    /** A background refresh after a change that already worked; it never blocks buttons or shows an error. */
    private fun refreshLater(block: suspend () -> Unit) {
        viewModelScope.launch { quietly(block) }
    }

    fun loadPlanDay() = fetch {
        val date = planDate
        val day = repo.day(auth(), date.toString())
        if (date == planDate) planDay = day
    }

    fun loadPlanWeek() = fetch {
        val start = planWeekStart
        val w = repo.week(auth(), start.toString())
        if (start == planWeekStart) planWeek = w
    }

    fun loadProgress() = fetch { progress = repo.progress(auth()) }

    fun retry() = when {
        profile == null -> load()
        page == PlannerPage.PLAN -> if (planTab == 0) loadPlanDay() else loadPlanWeek()
        page == PlannerPage.PROGRESS -> loadProgress()
        page == PlannerPage.DETAIL -> refreshSelected()
        page == PlannerPage.HOME -> loadHome()
        page == PlannerPage.PLAN_PREVIEW -> reloadPlan()
        page == PlannerPage.ASSISTANT -> assistant.load()
        page == PlannerPage.SUBJECTS -> loadSubjects()
        page == PlannerPage.SUBJECT -> loadSubject()
        page == PlannerPage.GOALS -> loadGoals()
        page == PlannerPage.EXAMS -> loadExams()
        page == PlannerPage.NOTICES -> loadNotices()
        else -> load()
    }

    // ---- Navigation ----

    /** Opens [to] on top of the current page (staying put when it is already open). */
    private fun go(to: PlannerPage) {
        if (page == to) return
        history.add(page)
        page = to
    }

    /** Returns to the page under the current one (the home page when there is none). */
    private fun goBack() {
        page = if (history.isEmpty()) PlannerPage.HOME else history.removeAt(history.lastIndex)
    }

    private fun startSetup(p: StudyProfile) {
        prefsForm = p.preferences?.let { PreferencesForm.of(it) } ?: PreferencesForm()
        setupStep = 0
        history.clear()
        page = PlannerPage.SETUP
    }

    fun openPlan(date: LocalDate = planDate, weekly: Boolean = false) {
        planTab = if (weekly) 1 else 0
        go(PlannerPage.PLAN)
        if (weekly) showWeek(weekStartOf(date)) else showDay(date)
    }

    fun showDay(date: LocalDate) {
        if (date != planDate || planDay == null) { planDate = date; planDay = null; loadPlanDay() }
    }

    fun showWeek(start: LocalDate) {
        if (start != planWeekStart || planWeek == null) { planWeekStart = start; planWeek = null; loadPlanWeek() }
    }

    fun selectTab(tab: Int) {
        planTab = tab
        if (tab == 0) showDay(planDate) else showWeek(planWeekStart)
    }

    fun openProgress() { go(PlannerPage.PROGRESS); loadProgress() }

    fun openPreferences() {
        prefsForm = profile?.preferences?.let { PreferencesForm.of(it) } ?: PreferencesForm()
        error = null; notice = null
        go(PlannerPage.PREFERENCES)
    }

    fun openDetail(session: StudySession) {
        selected = session
        error = null; notice = null
        go(PlannerPage.DETAIL)
        refreshSelected()
    }

    fun openNew(date: LocalDate? = null) {
        editing = null
        sessionForm = SessionForm.new(date ?: if (page == PlannerPage.PLAN && planTab == 0) planDate else LocalDate.now(),
            profile?.preferences)
        resetCheck()
        error = null; notice = null
        go(PlannerPage.FORM)
    }

    fun openEdit() {
        val s = selected ?: return
        editing = s
        sessionForm = SessionForm.of(s)
        resetCheck()
        error = null; notice = null
        go(PlannerPage.FORM)
    }

    /** Goes back one page; false means leave the planner. */
    fun back(): Boolean {
        error = null
        when (page) {
            PlannerPage.SETUP -> {
                if (setupStep > 0 && profile?.academic?.enrolled == true) setupStep -= 1 else return false
            }
            PlannerPage.HOME -> return false
            else -> {
                notice = null
                when (page) {
                    PlannerPage.DETAIL -> selected = null
                    PlannerPage.FORM -> resetCheck()
                    PlannerPage.PLAN_PREVIEW -> planStale = null
                    PlannerPage.SUBJECT -> { newTopic = ""; topicProblem = null }
                    PlannerPage.GOAL_FORM -> { editingGoal = null; formProblem = null }
                    PlannerPage.EXAM_FORM -> { editingExam = null; formProblem = null }
                    else -> formProblem = null
                }
                goBack()
            }
        }
        return true
    }

    // ---- Preferences ----

    /** First-time setup (complete = true) or a later edit (complete = false). */
    fun savePreferences(complete: Boolean) {
        val problem = prefsForm.problem()
        formProblem = problem
        if (problem != null) return
        val input = prefsForm.toInput(complete, profile?.preferences?.version) ?: return
        action(if (complete) "Your study planner is ready." else "Study preferences saved.") {
            val p = repo.savePreferences(auth(), input)
            profile = p
            prefsForm = p.preferences?.let { PreferencesForm.of(it) } ?: prefsForm
            if (complete) {
                // First-time setup: offer a first week plan on the home page (the student can skip it).
                history.clear()
                page = PlannerPage.HOME
                offerFirstPlan = true
            } else if (page == PlannerPage.PREFERENCES) goBack()
            quietly { loadHomeNow() }
        }
    }

    // ---- Session form ----

    fun updateForm(form: SessionForm) {
        sessionForm = form
        formProblem = null
        if (check != null && form.toInput(false, editing?.version) != checkedInput) resetCheck()
    }

    private fun resetCheck() { check = null; checkedInput = null; keepOutside = false; askKeep = false; formProblem = null }

    /** True when the shown preview belongs to what is in the form now. */
    val checkFresh: Boolean get() = check != null && checkedInput != null && sessionForm.toInput(false, editing?.version) == checkedInput

    val canSave: Boolean get() {
        val c = check ?: return false
        return checkFresh && c.canSave && (c.warnings.isEmpty() || keepOutside)
    }

    fun preview() {
        val problem = sessionForm.problem()
        formProblem = problem
        if (problem != null) return
        val input = sessionForm.toInput(false, editing?.version) ?: return
        val editingId = editing?.id
        action {
            val result = repo.check(auth(), input, editingId)
            check = result
            checkedInput = input
            keepOutside = false
        }
    }

    fun saveSession(keep: Boolean = keepOutside) {
        askKeep = false
        val current = editing
        val input = sessionForm.toInput(keep, current?.version)
        if (input == null) { formProblem = sessionForm.problem(); return }
        action(if (current == null) "Study session added." else "Session saved.") {
            val saved = if (current == null) repo.create(auth(), input) else repo.update(auth(), current.id, input)
            resetCheck()
            if (current != null) {
                selected = saved
                editing = null
                goBack()
            } else {
                goBack()
                if (page == PlannerPage.PLAN) {
                    parseStudyDate(saved.date)?.let { planDate = it; planWeekStart = weekStartOf(it) }
                    planDay = null; planWeek = null
                    if (planTab == 0) planDay = repo.day(auth(), planDate.toString())
                    else planWeek = repo.week(auth(), planWeekStart.toString())
                }
            }
            quietly { reloadViews() }
        }
    }

    // ---- Session actions ----

    fun refreshSelected() {
        val s = selected ?: return
        fetch {
            try {
                val fresh = repo.session(auth(), s.id)
                if (selected?.id == fresh.id) selected = fresh
            } catch (e: StudyFailure) {
                if (e.status == 404) {
                    selected = null
                    if (page == PlannerPage.DETAIL) goBack()
                    quietly { reloadViews() }
                }
                throw e
            }
        }
    }

    fun changeStatus(actionName: String, actualMinutes: Int? = null) {
        val s = selected ?: return
        action(when (actionName) {
            "START" -> "Session started. Good luck."
            "COMPLETE" -> "Marked as completed."
            "MISS" -> "Marked as missed. You can reschedule it."
            else -> "Session cancelled."
        }) {
            selected = repo.changeStatus(auth(), s.id, actionName, actualMinutes)
            quietly { reloadViews() }
        }
    }

    fun delete() {
        val s = selected ?: return
        action("Session deleted.") {
            repo.delete(auth(), s.id)
            selected = null
            if (page == PlannerPage.DETAIL) goBack()
            quietly { reloadViews() }
        }
    }

    /** Reloads whatever the student has already looked at, so every page shows the same numbers. */
    private suspend fun reloadViews() {
        loadHomeNow()
        if (progress != null) progress = repo.progress(auth())
        if (planDay != null) planDay = repo.day(auth(), planDate.toString())
        if (planWeek != null) planWeek = repo.week(auth(), planWeekStart.toString())
        // Exam cards show study time planned and completed for their subject.
        if (exams != null) exams = repo.exams(auth())
    }

    // ---- Suggested plans ----

    /** Asks the server for a suggestion and opens its preview. Nothing is saved until the student accepts it. */
    fun makePlan(kind: String, examId: Long? = null, from: String? = null) {
        val ask = StudyPlanRequest(kind, examId, from)
        action {
            val made = repo.makePlan(auth(), kind, examId, from)
            planAsk = ask
            showPlan(made)
            if (kind == "WEEK") offerFirstPlan = false
            go(PlannerPage.PLAN_PREVIEW)
            refreshLater { loadHomeNow() }
        }
    }

    fun makeFirstPlan() = makePlan("WEEK")

    fun skipFirstPlan() { offerFirstPlan = false }

    /** "Make a new suggestion" after the old one changed, was used or expired: same kind and exam. */
    fun remakePlan() {
        val ask = planAsk ?: plan?.let { StudyPlanRequest(it.kind, it.examId) } ?: return
        makePlan(ask.kind, ask.examId, ask.from)
    }

    /** Opens a suggestion that is already waiting (from the home page). */
    fun openWaitingPlan(p: StudyPlan) {
        planAsk = StudyPlanRequest(p.kind, p.examId)
        showPlan(p)
        error = null; notice = null
        go(PlannerPage.PLAN_PREVIEW)
        reloadPlan()
    }

    private fun showPlan(p: StudyPlan) {
        plan = p
        ticked = if (p.status == "PENDING") p.items.map { it.itemNo }.toSet() else emptySet()
        planStale = null
    }

    fun reloadPlan() {
        val id = plan?.id ?: wantedPlan ?: return
        fetch {
            val fresh = repo.plan(auth(), id)
            if (plan == null && wantedPlan == id) {
                planAsk = StudyPlanRequest(fresh.kind, fresh.examId)
                showPlan(fresh)
            } else if (plan?.id == id) {
                val keep = ticked
                plan = fresh
                val numbers = fresh.items.map { it.itemNo }.toSet()
                ticked = if (fresh.status == "PENDING") keep.intersect(numbers) else emptySet()
            }
        }
    }

    fun toggleItem(itemNo: Int) {
        ticked = if (itemNo in ticked) ticked - itemNo else ticked + itemNo
    }

    /** Saves the ticked items as sessions, then shows them on My plan (weekly view). */
    fun acceptPlan() {
        val p = plan ?: return
        val chosen = tickedItemNos(p.items, ticked)
        if (chosen.isEmpty() || p.status != "PENDING") return
        act {
            val result = repo.acceptPlan(auth(), p.id, chosen)
            plan = result.plan
            ticked = emptySet()
            planStale = null
            val first = result.sessions.mapNotNull { parseStudyDate(it.date) }.minOrNull() ?: parseStudyDate(p.from) ?: LocalDate.now()
            // The preview is replaced by My plan (or returns to it when the student came from there).
            if (history.lastOrNull() == PlannerPage.PLAN) history.removeAt(history.lastIndex)
            page = PlannerPage.PLAN
            planTab = 1
            planDate = first
            planDay = null
            planWeekStart = weekStartOf(first)
            planWeek = null
            quietly {
                planWeek = repo.week(auth(), planWeekStart.toString())
                reloadViews()
            }
            sessionsAddedText(result.sessions.size)
        }
    }

    fun discardPlan() {
        val p = plan ?: return
        action("Suggestion discarded.") {
            plan = repo.discardPlan(auth(), p.id)
            ticked = emptySet()
            planStale = null
            if (page == PlannerPage.PLAN_PREVIEW) goBack()
            refreshLater { loadHomeNow() }
        }
    }

    // ---- Subjects and topics ----

    fun openSubjects() {
        error = null; notice = null
        go(PlannerPage.SUBJECTS)
        loadSubjects()
    }

    fun loadSubjects() = fetch { subjectList = repo.subjects(auth()) }

    fun openSubject(s: StudySubjectTopics) {
        subjectTopics = s
        newTopic = ""; topicProblem = null
        error = null; notice = null
        go(PlannerPage.SUBJECT)
        loadSubject()
    }

    fun loadSubject() {
        val id = subjectTopics?.subject?.id ?: return
        fetch {
            val fresh = repo.subject(auth(), id)
            if (subjectTopics?.subject?.id == id) showSubject(fresh)
        }
    }

    private fun showSubject(s: StudySubjectTopics) {
        subjectTopics = s
        subjectList = subjectList?.map { if (it.subject.id == s.subject.id) s else it }
    }

    fun markTopic(t: StudyTopic) {
        action(if (t.done) "Marked as not done." else "Marked as done.") {
            showSubject(repo.markTopic(auth(), t, !t.done))
            refreshLater { loadHomeNow() }
        }
    }

    fun addTopic() {
        val s = subjectTopics ?: return
        val problem = topicTitleProblem(newTopic)
        topicProblem = problem
        if (problem != null) return
        val title = newTopic.trim()
        action("Topic added.") {
            showSubject(repo.addTopic(auth(), s.subject.id, title))
            newTopic = ""
            refreshLater { loadHomeNow() }
        }
    }

    fun renameTopic(t: StudyTopic, title: String) {
        val id = t.id ?: return
        if (!topicIsOwn(t) || topicTitleProblem(title) != null) return
        action("Topic renamed.") { showSubject(repo.renameTopic(auth(), id, title, t.version)) }
    }

    fun deleteTopic(t: StudyTopic) {
        val id = t.id ?: return
        if (!topicIsOwn(t)) return
        action("Topic deleted.") {
            showSubject(repo.deleteTopic(auth(), id))
            refreshLater { loadHomeNow() }
        }
    }

    // ---- Goals ----

    fun openGoals() {
        error = null; notice = null
        go(PlannerPage.GOALS)
        loadGoals()
    }

    fun loadGoals() = fetch { goals = repo.goals(auth()) }

    fun openGoalForm(g: StudyGoal? = null) {
        editingGoal = g
        goalForm = g?.let { GoalForm.of(it) } ?: GoalForm()
        formProblem = null
        error = null; notice = null
        go(PlannerPage.GOAL_FORM)
    }

    fun updateGoalForm(form: GoalForm) { goalForm = form; formProblem = null }

    fun saveGoal() {
        val current = editingGoal
        val today = LocalDate.now()
        val problem = goalForm.problem(today, current?.targetDate)
        formProblem = problem
        if (problem != null) return
        val input = goalForm.toInput(current?.version, today, current?.targetDate) ?: return
        action(if (current == null) "Goal added." else "Goal saved.") {
            val saved = if (current == null) repo.createGoal(auth(), input) else repo.updateGoal(auth(), current.id, input)
            goals = goals?.let { list -> if (list.any { it.id == saved.id }) list.map { if (it.id == saved.id) saved else it } else list + saved }
            editingGoal = null
            if (page == PlannerPage.GOAL_FORM) goBack()
            refreshLater { goals = repo.goals(auth()); loadHomeNow() }
        }
    }

    fun markGoal(g: StudyGoal) {
        val done = g.status != "DONE"
        action(if (done) "Goal marked as done." else "Goal opened again.") {
            val saved = repo.markGoal(auth(), g.id, done)
            goals = goals?.map { if (it.id == saved.id) saved else it }
            refreshLater { goals = repo.goals(auth()); loadHomeNow() }
        }
    }

    fun deleteGoal(g: StudyGoal) {
        action("Goal deleted.") {
            repo.deleteGoal(auth(), g.id)
            goals = goals?.filterNot { it.id == g.id }
            if (page == PlannerPage.GOAL_FORM) { editingGoal = null; goBack() }
            refreshLater { loadHomeNow() }
        }
    }

    // ---- Exam dates ----

    fun openExams() {
        error = null; notice = null
        go(PlannerPage.EXAMS)
        loadExams()
    }

    fun loadExams() = fetch { exams = repo.exams(auth()) }

    fun openExamForm(e: StudyExam? = null) {
        editingExam = e
        examForm = e?.let { ExamForm.of(it) } ?: ExamForm()
        formProblem = null
        error = null; notice = null
        go(PlannerPage.EXAM_FORM)
    }

    fun updateExamForm(form: ExamForm) { examForm = form; formProblem = null }

    fun saveExam() {
        val current = editingExam
        val today = LocalDate.now()
        val problem = examForm.problem(today)
        formProblem = problem
        if (problem != null) return
        val input = examForm.toInput(current?.version, today) ?: return
        action(if (current == null) "Exam date added." else "Exam date saved.") {
            val saved = if (current == null) repo.createExam(auth(), input) else repo.updateExam(auth(), current.id, input)
            exams = exams?.let { list -> if (list.any { it.id == saved.id }) list.map { if (it.id == saved.id) saved else it } else list + saved }
            editingExam = null
            if (page == PlannerPage.EXAM_FORM) goBack()
            refreshLater { exams = repo.exams(auth()); loadHomeNow() }
        }
    }

    fun deleteExam(e: StudyExam) {
        action("Exam date deleted.") {
            repo.deleteExam(auth(), e.id)
            exams = exams?.filterNot { it.id == e.id }
            if (page == PlannerPage.EXAM_FORM) { editingExam = null; goBack() }
            refreshLater { loadHomeNow() }
        }
    }

    fun makeRevisionPlan(e: StudyExam) {
        if (canPlanRevision(e)) makePlan("REVISION", examId = e.id)
    }

    // ---- Study assistant ----

    fun openAssistant() {
        error = null; notice = null
        go(PlannerPage.ASSISTANT)
        assistant.open()
    }

    /** "Open suggested plan" on an assistant message: the usual preview, where the student accepts or discards it. */
    fun openPlanById(id: Long) {
        error = null; notice = null
        if (plan?.id != id) { plan = null; ticked = emptySet() }
        planStale = null
        wantedPlan = id
        go(PlannerPage.PLAN_PREVIEW)
        reloadPlan()
    }

    // ---- Notices ----

    fun openNotices() {
        error = null; notice = null
        go(PlannerPage.NOTICES)
        loadNotices()
    }

    fun loadNotices() = fetch { notices = repo.notices(auth()) }

    fun readNotice(n: StudyNotice) {
        if (n.read) return
        action {
            repo.readNotice(auth(), n.id)
            notices = notices?.map { if (it.id == n.id) it.copy(read = true) else it }
            refreshLater { loadHomeNow() }
        }
    }

    fun readAllNotices() {
        action("All notices marked as read.") {
            repo.readAllNotices(auth())
            notices = notices?.map { it.copy(read = true) }
            refreshLater { notices = repo.notices(auth()); loadHomeNow() }
        }
    }

    /** A follow-up refresh after a change that already worked; its failure is not shown as the change failing. */
    private suspend fun quietly(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is StudyFailure && (e.status == 401 || e.status == 403)) lost(e.status)
        }
    }

    // ---- Plumbing ----

    private fun fetch(block: suspend () -> Unit) {
        loads += 1
        error = null
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(e)
            } finally {
                loads -= 1
            }
        }
    }

    private fun action(success: String? = null, block: suspend () -> Unit) = act { block(); success }

    /** One change at a time; the block returns the confirmation to show (or null). */
    private fun act(block: suspend () -> String?) {
        if (busy) return
        busy = true
        error = null
        notice = null
        viewModelScope.launch {
            try {
                notice = block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(e)
            } finally {
                busy = false
            }
        }
    }

    private fun fail(e: Exception) {
        val failure = e as? StudyFailure
        if (failure != null && (failure.status == 401 || failure.status == 403)) {
            profile = null; home = null; today = null; progress = null; planDay = null; planWeek = null; selected = null
            plan = null; subjectList = null; subjectTopics = null; goals = null; exams = null; notices = null
            lost(failure.status)
        }
        when (failure?.code) {
            // The suggestion can't be used any more: say why on the preview and offer a new one.
            "STUDY_PLAN_CHANGED", "STUDY_PLAN_USED" -> if (page == PlannerPage.PLAN_PREVIEW) {
                planStale = failure?.message
                viewModelScope.launch {
                    quietly {
                        plan?.let { p -> repo.plan(auth(), p.id).also { fresh -> if (plan?.id == fresh.id) plan = fresh } }
                        loadHomeNow()
                    }
                }
                return
            }
            // Not an error: the student only needs to confirm a time outside their study hours.
            "STUDY_OUTSIDE_HOURS" -> { askKeep = true; return }
            "STUDY_SETUP_REQUIRED", "STUDY_NOT_ENROLLED" -> viewModelScope.launch {
                quietly { repo.profile(auth()).also { profile = it; startSetup(it) } }
            }
            "STUDY_STALE" -> viewModelScope.launch { quietly { reloadStale() } }
            "STUDY_STATE_CONFLICT" -> viewModelScope.launch {
                quietly {
                    selected?.let { s -> selected = repo.session(auth(), s.id) }
                    reloadViews()
                }
            }
        }
        error = failure?.message ?: "Request failed. Check your connection and try again."
    }

    /** After STUDY_STALE: fetch the latest version but keep what the student typed, so saving again works. */
    private suspend fun reloadStale() {
        when (page) {
            PlannerPage.SETUP, PlannerPage.PREFERENCES -> profile = repo.profile(auth())
            PlannerPage.FORM -> editing?.let { e ->
                val fresh = repo.session(auth(), e.id)
                editing = fresh
                selected = fresh
                resetCheck()
            }
            // Keep what was typed; the next save carries the latest version.
            PlannerPage.GOAL_FORM -> editingGoal?.let { g ->
                val list = repo.goals(auth())
                goals = list
                editingGoal = list.firstOrNull { it.id == g.id } ?: g
            }
            PlannerPage.EXAM_FORM -> editingExam?.let { e ->
                val list = repo.exams(auth())
                exams = list
                editingExam = list.firstOrNull { it.id == e.id } ?: e
            }
            PlannerPage.SUBJECT -> subjectTopics?.let { s -> showSubject(repo.subject(auth(), s.subject.id)) }
            PlannerPage.GOALS -> goals = repo.goals(auth())
            PlannerPage.EXAMS -> exams = repo.exams(auth())
            else -> {
                selected?.let { s -> selected = repo.session(auth(), s.id) }
                reloadViews()
            }
        }
    }
}
