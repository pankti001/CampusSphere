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

enum class PlannerPage { SETUP, HOME, PLAN, DETAIL, FORM, PROGRESS, PREFERENCES }

/**
 * The student's study planner (phase 1: manual planning). Every request is for the signed-in student only; the server
 * takes the student and college from the token.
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
    var today by mutableStateOf<StudyDay?>(null); private set
    var week by mutableStateOf<StudyWeek?>(null); private set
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

    private var detailFrom = PlannerPage.HOME
    private var formFrom = PlannerPage.HOME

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
            if (page == PlannerPage.SETUP) page = PlannerPage.HOME
            loadHomeNow()
        }
    }

    fun loadHome() = fetch { loadHomeNow() }

    private suspend fun loadHomeNow() {
        val date = LocalDate.now()
        today = repo.day(auth(), date.toString())
        week = repo.week(auth(), date.toString())
        progress = repo.progress(auth())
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
        else -> load()
    }

    // ---- Navigation ----

    private fun startSetup(p: StudyProfile) {
        prefsForm = p.preferences?.let { PreferencesForm.of(it) } ?: PreferencesForm()
        setupStep = 0
        page = PlannerPage.SETUP
    }

    fun openPlan(date: LocalDate = planDate, weekly: Boolean = false) {
        planTab = if (weekly) 1 else 0
        page = PlannerPage.PLAN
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

    fun openProgress() { page = PlannerPage.PROGRESS; loadProgress() }

    fun openPreferences() {
        prefsForm = profile?.preferences?.let { PreferencesForm.of(it) } ?: PreferencesForm()
        error = null; notice = null
        page = PlannerPage.PREFERENCES
    }

    fun openDetail(session: StudySession) {
        if (page != PlannerPage.DETAIL) detailFrom = page
        selected = session
        error = null; notice = null
        page = PlannerPage.DETAIL
        refreshSelected()
    }

    fun openNew(date: LocalDate? = null) {
        formFrom = page
        editing = null
        sessionForm = SessionForm.new(date ?: if (page == PlannerPage.PLAN && planTab == 0) planDate else LocalDate.now(),
            profile?.preferences)
        resetCheck()
        error = null; notice = null
        page = PlannerPage.FORM
    }

    fun openEdit() {
        val s = selected ?: return
        formFrom = PlannerPage.DETAIL
        editing = s
        sessionForm = SessionForm.of(s)
        resetCheck()
        error = null; notice = null
        page = PlannerPage.FORM
    }

    /** Goes back one page; false means leave the planner. */
    fun back(): Boolean {
        error = null
        when (page) {
            PlannerPage.SETUP -> {
                if (setupStep > 0 && profile?.academic?.enrolled == true) setupStep -= 1 else return false
            }
            PlannerPage.HOME -> return false
            PlannerPage.PLAN, PlannerPage.PROGRESS, PlannerPage.PREFERENCES -> { notice = null; page = PlannerPage.HOME }
            PlannerPage.DETAIL -> { notice = null; selected = null; page = detailFrom }
            PlannerPage.FORM -> { notice = null; resetCheck(); page = formFrom }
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
            page = PlannerPage.HOME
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
                page = PlannerPage.DETAIL
            } else {
                page = formFrom
                if (formFrom == PlannerPage.PLAN) {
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
                if (e.status == 404) { selected = null; page = detailFrom; quietly { reloadViews() } }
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
            page = detailFrom
            quietly { reloadViews() }
        }
    }

    /** Reloads whatever the student has already looked at, so every page shows the same numbers. */
    private suspend fun reloadViews() {
        val date = LocalDate.now()
        today = repo.day(auth(), date.toString())
        week = repo.week(auth(), date.toString())
        progress = repo.progress(auth())
        if (planDay != null) planDay = repo.day(auth(), planDate.toString())
        if (planWeek != null) planWeek = repo.week(auth(), planWeekStart.toString())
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

    private fun action(success: String? = null, block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        notice = null
        viewModelScope.launch {
            try {
                block()
                notice = success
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
            profile = null; today = null; week = null; progress = null; planDay = null; planWeek = null; selected = null
            lost(failure.status)
        }
        when (failure?.code) {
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
            else -> {
                selected?.let { s -> selected = repo.session(auth(), s.id) }
                reloadViews()
            }
        }
    }
}
