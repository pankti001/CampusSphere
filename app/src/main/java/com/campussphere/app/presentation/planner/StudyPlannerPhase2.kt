package com.campussphere.app.presentation.planner

import com.campussphere.app.data.remote.api.*
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

// ---- Phase 2 pure helpers (unit tested) ----

/** Page title of a suggested plan. */
fun planTitle(kind: String) = when (kind) {
    "WEEK" -> "Your week plan"
    "RESCHEDULE" -> "Move missed sessions"
    "REVISION" -> "Revision plan"
    else -> "Suggested plan"
}

/** The button under a home suggestion, or null when it has nothing to do. */
fun suggestionButton(s: StudySuggestion): String? = when (s.action) {
    "WEEK" -> "Make a plan"
    "RESCHEDULE" -> "Move missed sessions"
    "REVISION" -> if (s.examId != null) "Make revision plan" else null
    else -> null
}

/** Why a suggestion can no longer be used; null while it is still waiting. */
fun planStatusText(status: String): String? = when (status) {
    "PENDING" -> null
    "ACCEPTED" -> "You already used this suggestion. Its sessions are on your plan."
    "DISCARDED" -> "You discarded this suggestion."
    "EXPIRED" -> "This suggestion has expired. Make a new one."
    else -> "This suggestion can no longer be used."
}

/** One day of a suggested plan. */
data class PlanDayItems(val date: String, val items: List<StudyPlanItem>)

/** Plan items grouped by day, days in order and items in time order inside a day. */
fun planItemsByDate(items: List<StudyPlanItem>): List<PlanDayItems> =
    items.sortedWith(compareBy<StudyPlanItem>({ it.date }, { studyTime(it.start) }, { it.itemNo }))
        .groupBy { it.date }
        .map { (date, list) -> PlanDayItems(date, list) }

/** Minutes of the ticked items. */
fun selectedMinutes(items: List<StudyPlanItem>, ticked: Set<Int>): Int = items.filter { it.itemNo in ticked }.sumOf { it.minutes }

/** The ticked item numbers that belong to this plan, in order (what "Use this plan" sends). */
fun tickedItemNos(items: List<StudyPlanItem>, ticked: Set<Int>): List<Int> =
    items.map { it.itemNo }.filter { it in ticked }.distinct().sorted()

fun sessionsAddedText(count: Int) = if (count == 1) "1 session added" else "$count sessions added"

/** "Today", "Tomorrow", "In 5 days" or "Date passed". */
fun examDaysLeft(daysLeft: Long): String = when {
    daysLeft < 0 -> "Date passed"
    daysLeft == 0L -> "Today"
    daysLeft == 1L -> "Tomorrow"
    else -> "In $daysLeft days"
}

/** A revision plan needs an exam date after today. */
fun canPlanRevision(exam: StudyExam) = exam.daysLeft > 0

/** Upcoming exams first (soonest first), then past ones (latest first). */
fun sortExams(exams: List<StudyExam>): List<StudyExam> =
    exams.filter { it.daysLeft >= 0 }.sortedWith(compareBy<StudyExam>({ it.date }, { it.id })) +
        exams.filter { it.daysLeft < 0 }.sortedWith(compareByDescending<StudyExam> { it.date }.thenBy { it.id })

/** Open goals first, then done ones; the server's order is kept inside each group. */
fun sortGoals(goals: List<StudyGoal>): List<StudyGoal> = goals.filter { it.status != "DONE" } + goals.filter { it.status == "DONE" }

/** Newest notice first. */
fun sortNotices(notices: List<StudyNotice>): List<StudyNotice> =
    notices.sortedWith(compareByDescending<StudyNotice> { parseStamp(it.createdAt) ?: Instant.EPOCH }.thenByDescending { it.id })

fun consistencyText(c: StudyConsistency) =
    "Studied on ${c.daysStudied} of the last ${c.ofDays} ${if (c.ofDays == 1) "day" else "days"}"

fun streakText(days: Int) = if (days == 1) "Streak: 1 day" else "Streak: $days days"

fun goalCountText(g: StudyGoalCount) = "Goals: ${g.done} done, ${g.open} open"

/** "3 of 8 topics done" (or "No topics yet"). */
fun topicsText(done: Int, total: Int) = if (total <= 0) "No topics yet" else "$done of $total topics done"

/** Label for where a topic comes from. */
fun topicSourceLabel(source: String) = if (source == "SYLLABUS") "From your syllabus" else "Added by you"

/** Only the student's own topics can be renamed or deleted. */
fun topicIsOwn(t: StudyTopic) = t.source == "STUDENT" && t.id != null

/** A week plan starts today unless the student is looking at a later day or week. */
fun weekPlanFrom(shown: LocalDate, today: LocalDate): String? = shown.takeIf { it.isAfter(today) }?.toString()

fun anyMissed(sessions: List<StudySession>) = sessions.any { it.status == "MISSED" }

/** Reads an ISO date-time with offset (or a plain local date-time / date) as an instant. */
fun parseStamp(text: String?, zone: ZoneId = ZoneId.systemDefault()): Instant? {
    val t = text?.trim().orEmpty()
    if (t.isEmpty()) return null
    return runCatching { OffsetDateTime.parse(t).toInstant() }.getOrNull()
        ?: runCatching { LocalDateTime.parse(t).atZone(zone).toInstant() }.getOrNull()
        ?: runCatching { LocalDate.parse(t).atStartOfDay(zone).toInstant() }.getOrNull()
}

/** A server time in the phone's time zone: "Today, 18:00", "Tomorrow, 09:30" or "Wed 2 Dec, 18:00". */
fun studyStamp(text: String?, zone: ZoneId = ZoneId.systemDefault(), today: LocalDate = LocalDate.now(zone)): String {
    val instant = parseStamp(text, zone) ?: return text.orEmpty()
    val local = instant.atZone(zone).toLocalDateTime()
    return studyDateLabel(local.toLocalDate(), today) + ", " + local.format(DateTimeFormatter.ofPattern("HH:mm", Locale.UK))
}

fun topicTitleProblem(title: String): String? {
    val t = title.trim()
    return when {
        t.isEmpty() -> "Write the topic."
        t.length > 160 -> "The topic is too long (160 characters at most)."
        else -> null
    }
}

private fun minutesProblem(text: String): String? {
    val t = text.trim()
    if (t.isEmpty()) return null
    val m = t.toIntOrNull()
    return if (m == null || m !in 15..6000) "The target must be 15 to 6000 minutes." else null
}

/** The add/edit goal form, as typed. Subject, target date and minutes are optional. */
data class GoalForm(
    val subjectId: Long? = null,
    val title: String = "",
    val details: String = "",
    val targetDate: String = "",
    val targetMinutes: String = "",
) {
    /** [current] is the saved target date while editing; it may stay even if it has passed. */
    fun problem(today: LocalDate, current: String? = null): String? {
        val date = targetDate.trim()
        val parsed = parseStudyDate(date)
        return when {
            title.trim().isEmpty() -> "Write what you want to achieve."
            title.trim().length > 160 -> "The goal is too long (160 characters at most)."
            details.trim().length > 500 -> "The details are too long (500 characters at most)."
            date.isNotEmpty() && parsed == null -> "Write the date as YYYY-MM-DD."
            parsed != null && parsed.toString() != current && (parsed.isBefore(today) || parsed.isAfter(today.plusDays(366))) ->
                "Choose a target date from today up to a year ahead."
            else -> minutesProblem(targetMinutes)
        }
    }

    /** The exact body the server accepts (empty optional fields left out), or null while the form has a problem. */
    fun toInput(version: Int?, today: LocalDate, current: String? = null): StudyGoalInput? {
        if (problem(today, current) != null) return null
        return StudyGoalInput(subjectId, title.trim(), details.trim(), parseStudyDate(targetDate)?.toString(),
            targetMinutes.trim().toIntOrNull(), version)
    }

    companion object {
        fun of(g: StudyGoal) = GoalForm(g.subjectId, g.title, g.details.orEmpty(), g.targetDate.orEmpty(),
            g.targetMinutes?.toString().orEmpty())
    }
}

/** The add/edit exam form, as typed. The date is the student's own, never an official one. */
data class ExamForm(
    val subjectId: Long? = null,
    val title: String = "",
    val date: String = "",
    val targetMinutes: String = "",
    val notes: String = "",
) {
    fun problem(today: LocalDate): String? {
        val parsed = parseStudyDate(date)
        return when {
            subjectId == null -> "Choose a subject."
            title.trim().isEmpty() -> "Write the exam name."
            title.trim().length > 120 -> "The exam name is too long (120 characters at most)."
            parsed == null -> "Write the date as YYYY-MM-DD."
            parsed.isBefore(today) || parsed.isAfter(today.plusDays(366)) -> "Choose a date from today up to a year ahead."
            notes.trim().length > 500 -> "The notes are too long (500 characters at most)."
            else -> minutesProblem(targetMinutes)
        }
    }

    fun toInput(version: Int?, today: LocalDate): StudyExamInput? {
        if (problem(today) != null) return null
        return StudyExamInput(subjectId!!, title.trim(), parseStudyDate(date)!!.toString(), targetMinutes.trim().toIntOrNull(),
            notes.trim(), version)
    }

    companion object {
        fun of(e: StudyExam) = ExamForm(e.subjectId, e.title, e.date, e.targetMinutes?.toString().orEmpty(), e.notes.orEmpty())
    }
}
