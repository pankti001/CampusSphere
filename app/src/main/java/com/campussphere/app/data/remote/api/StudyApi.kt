package com.campussphere.app.data.remote.api

import retrofit2.Response
import retrofit2.http.*

/**
 * The student's own study planner (/api/student/study). The server takes the student and college from the token, so
 * no student or college id is ever sent. Dates are "2026-12-01"; times arrive as "18:00:00" and are sent as "HH:mm".
 * Days are 1 = Monday … 7 = Sunday. The server rejects unknown JSON fields, so the input classes hold exactly the
 * fields it accepts (Gson leaves out nulls).
 */
data class StudySubject(val id: Long, val code: String, val name: String)

data class StudyAcademic(val enrolled: Boolean, val college: String?, val department: String?, val program: String?,
                         val academicYear: String?, val semester: String?, val division: String?,
                         val semesterEnds: String?, val subjects: List<StudySubject>?, val lessonsPerWeek: Int)

data class StudyPreferences(val days: List<Int>, val from: String, val to: String, val dailyTargetMinutes: Int,
                            val weeklyTargetMinutes: Int, val sessionMinutes: Int, val breakMinutes: Int,
                            val breakAfterSessions: Int, val timeOfDay: String, val sessionStyle: String,
                            val focusSubjectIds: List<Long>?, val personalGoals: String?, val setupCompleted: Boolean,
                            val version: Int)

data class StudyProfile(val academic: StudyAcademic, val preferences: StudyPreferences?)

/** version is required once preferences exist; leave it null for the very first save. */
data class StudyPreferencesInput(val days: List<Int>, val from: String, val to: String, val dailyTargetMinutes: Int,
                                 val weeklyTargetMinutes: Int, val sessionMinutes: Int, val breakMinutes: Int,
                                 val breakAfterSessions: Int, val timeOfDay: String, val sessionStyle: String,
                                 val focusSubjectIds: List<Long>, val personalGoals: String, val completeSetup: Boolean,
                                 val version: Int?)

data class StudySession(val id: Long, val subjectId: Long, val subjectCode: String, val subject: String, val topic: String?,
                        val goal: String?, val notes: String?, val date: String, val start: String, val end: String,
                        val minutes: Int, val status: String, val source: String?, val outsideHours: Boolean,
                        val actualMinutes: Int?, val startedAt: String?, val completedAt: String?, val version: Int)

/** version only when editing; null (left out) when creating. */
data class StudySessionInput(val subjectId: Long?, val topic: String, val goal: String, val notes: String, val date: String,
                             val start: String, val end: String, val keepOutsideHours: Boolean, val version: Int?)

data class StudyClash(val kind: String, val what: String, val start: String, val end: String)
data class StudyCheck(val canSave: Boolean, val problems: List<String>, val clashes: List<StudyClash>, val warnings: List<String>)
data class StudyLesson(val start: String, val end: String, val kind: String, val what: String)

data class StudyDay(val date: String, val studyDay: Boolean, val from: String?, val to: String?, val targetMinutes: Int,
                    val plannedMinutes: Int, val completedMinutes: Int, val freeMinutes: Int, val lessons: List<StudyLesson>,
                    val sessions: List<StudySession>)

data class StudySubjectMinutes(val subjectId: Long, val code: String, val name: String, val plannedMinutes: Int,
                               val completedMinutes: Int)

data class StudyWeek(val start: String, val weeklyTargetMinutes: Int, val plannedMinutes: Int, val completedMinutes: Int,
                     val days: List<StudyDay>, val bySubject: List<StudySubjectMinutes>)

data class StudyWeekTotal(val start: String, val plannedMinutes: Int, val completedMinutes: Int)

/** Days with a completed session in the last [ofDays] days, and how many days in a row up to today. */
data class StudyConsistency(val daysStudied: Int, val ofDays: Int, val streakDays: Int)
data class StudyGoalCount(val done: Int, val open: Int)

data class StudyProgress(val weekStart: String, val weeklyTargetMinutes: Int, val plannedMinutes: Int, val completedMinutes: Int,
                         val sessionsByStatus: Map<String, Int>, val bySubject: List<StudySubjectMinutes>,
                         val recentWeeks: List<StudyWeekTotal>, val consistency: StudyConsistency? = null,
                         val goals: StudyGoalCount? = null)

/** action is START, COMPLETE, MISS or CANCEL; actualMinutes only for COMPLETE. */
data class StudyStatusChange(val action: String, val actualMinutes: Int?)

// ---- Phase 2: home, suggested plans, topics, goals, exam dates and notices ----

/** dueAt is an ISO date-time with offset. */
data class StudyDeadline(val assignmentId: Long, val subjectId: Long, val subjectCode: String, val title: String,
                         val dueAt: String)

data class StudySubjectProgress(val subjectId: Long, val code: String, val name: String, val topicsDone: Int,
                                val topicsTotal: Int, val plannedMinutes: Int, val completedMinutes: Int)

/** action is WEEK, RESCHEDULE, REVISION (with examId) or null when there is nothing to tap. */
data class StudySuggestion(val text: String, val action: String?, val examId: Long?)

data class StudyHome(val today: StudyDay, val next: StudySession?, val exams: List<StudyExam>,
                     val deadlines: List<StudyDeadline>, val subjects: List<StudySubjectProgress>, val goals: List<StudyGoal>,
                     val missedRecently: Int, val waitingPlans: List<StudyPlan>, val unreadNotices: Int,
                     val weekPlannedMinutes: Int, val weekCompletedMinutes: Int, val weeklyTargetMinutes: Int,
                     val suggestions: List<StudySuggestion>)

data class StudyPlanItem(val itemNo: Int, val subjectId: Long, val subjectCode: String, val subject: String,
                         val topic: String?, val date: String, val start: String, val end: String, val minutes: Int,
                         val reason: String?, val replacesSessionId: Long?, val sessionId: Long?, val warnings: List<String>?)

/** A suggested plan; nothing is saved until it is accepted. status is PENDING, ACCEPTED, DISCARDED or EXPIRED. */
data class StudyPlan(val id: Long, val kind: String, val status: String, val from: String, val to: String, val examId: Long?,
                     val notes: List<String>?, val expiresAt: String?, val totalMinutes: Int, val items: List<StudyPlanItem>)

/** examId only for REVISION; from (yyyy-MM-dd) only for WEEK and optional. */
data class StudyPlanRequest(val kind: String, val examId: Long? = null, val from: String? = null)

/** The item numbers to accept; null (left out) accepts them all. */
data class StudyPlanAccept(val itemNos: List<Int>?)

data class StudyAccepted(val plan: StudyPlan, val sessions: List<StudySession>)

/**
 * source is SYLLABUS (a unit of the published syllabus) or STUDENT (added by the student). id is null for a syllabus
 * unit never marked.
 */
data class StudyTopic(val id: Long?, val key: String, val title: String, val source: String, val syllabusVersionId: Long?,
                      val unitNumber: Int?, val details: String?, val done: Boolean, val completedAt: String?, val version: Int)

data class StudySubjectTopics(val subject: StudySubject, val syllabus: String?, val topics: List<StudyTopic>, val done: Int,
                              val total: Int)

/** New topic: subjectId + title. Rename: title + version (subjectId left out). */
data class StudyTopicInput(val subjectId: Long? = null, val title: String, val version: Int? = null)

data class StudyDone(val done: Boolean)

data class StudyGoal(val id: Long, val subjectId: Long?, val subjectCode: String?, val subject: String?, val title: String,
                     val details: String?, val targetDate: String?, val targetMinutes: Int?, val status: String,
                     val completedAt: String?, val overdue: Boolean, val version: Int)

/** version only when editing; null (left out) when creating. */
data class StudyGoalInput(val subjectId: Long?, val title: String, val details: String, val targetDate: String?,
                          val targetMinutes: Int?, val version: Int?)

/** An exam date the student entered themselves; [label] says it is not official. */
data class StudyExam(val id: Long, val subjectId: Long, val subjectCode: String, val subject: String, val title: String,
                     val date: String, val daysLeft: Long, val targetMinutes: Int?, val notes: String?, val source: String?,
                     val label: String, val topicsDone: Int, val topicsTotal: Int, val plannedMinutes: Int,
                     val completedMinutes: Int, val version: Int)

/** version only when editing; null (left out) when creating. */
data class StudyExamInput(val subjectId: Long, val title: String, val date: String, val targetMinutes: Int?, val notes: String,
                          val version: Int?)

data class StudyNotice(val id: Long, val kind: String, val title: String, val body: String, val sessionId: Long?,
                       val examId: Long?, val goalId: Long?, val createdAt: String, val read: Boolean)

// ---- Phase 3: the study assistant chat ----

/**
 * A change the assistant proposes. Nothing happens until the student confirms it. status is PENDING, CONFIRMED,
 * CANCELLED, FAILED or EXPIRED; [summary] has several lines, the first being the card title. expiresAt is ISO with offset.
 */
data class StudyActionCard(val token: String, val type: String, val status: String, val expiresAt: String?,
                           val summary: String, val result: String?, val sessionId: Long?)

/** A ready answer: [label] is shown on the button, [text] is sent as the student's next message. */
data class StudyChoice(val label: String, val text: String)

/**
 * One message of the assistant chat. role is STUDENT or ASSISTANT; kind is TEXT, ACTION, PLAN, CHOICE, RESULT or ERROR.
 * understoodBy is RULES, LOCAL (the local AI model) or null. createdAt is ISO with offset.
 */
data class StudyAssistantMessage(val id: Long, val role: String, val kind: String, val text: String?, val createdAt: String?,
                                 val action: StudyActionCard?, val planId: Long?, val choices: List<StudyChoice>?,
                                 val understoodBy: String?)

data class StudyAssistantConversation(val messages: List<StudyAssistantMessage>?, val suggestions: List<String>?,
                                      val localModel: Boolean)

/** The only field a new message carries (1–500 characters). */
data class StudyAssistantText(val text: String)

interface StudyApi {
    @GET("api/student/study/profile")
    suspend fun profile(@Header("Authorization") auth: String): Response<StudyProfile>

    @PUT("api/student/study/preferences")
    suspend fun savePreferences(@Header("Authorization") auth: String, @Body input: StudyPreferencesInput): Response<StudyProfile>

    @GET("api/student/study/day")
    suspend fun day(@Header("Authorization") auth: String, @Query("date") date: String?): Response<StudyDay>

    @GET("api/student/study/week")
    suspend fun week(@Header("Authorization") auth: String, @Query("date") date: String?): Response<StudyWeek>

    @GET("api/student/study/progress")
    suspend fun progress(@Header("Authorization") auth: String): Response<StudyProgress>

    @POST("api/student/study/sessions/check")
    suspend fun check(@Header("Authorization") auth: String, @Query("editing") editing: Long?,
                      @Body input: StudySessionInput): Response<StudyCheck>

    @GET("api/student/study/sessions/{id}")
    suspend fun session(@Header("Authorization") auth: String, @Path("id") id: Long): Response<StudySession>

    @POST("api/student/study/sessions")
    suspend fun create(@Header("Authorization") auth: String, @Body input: StudySessionInput): Response<StudySession>

    @PUT("api/student/study/sessions/{id}")
    suspend fun update(@Header("Authorization") auth: String, @Path("id") id: Long,
                       @Body input: StudySessionInput): Response<StudySession>

    @DELETE("api/student/study/sessions/{id}")
    suspend fun delete(@Header("Authorization") auth: String, @Path("id") id: Long): Response<Unit>

    @POST("api/student/study/sessions/{id}/status")
    suspend fun status(@Header("Authorization") auth: String, @Path("id") id: Long,
                       @Body change: StudyStatusChange): Response<StudySession>

    // ---- Phase 2 ----

    @GET("api/student/study/home")
    suspend fun home(@Header("Authorization") auth: String): Response<StudyHome>

    @POST("api/student/study/plans")
    suspend fun makePlan(@Header("Authorization") auth: String, @Body request: StudyPlanRequest): Response<StudyPlan>

    @GET("api/student/study/plans")
    suspend fun plans(@Header("Authorization") auth: String): Response<List<StudyPlan>>

    @GET("api/student/study/plans/{id}")
    suspend fun plan(@Header("Authorization") auth: String, @Path("id") id: Long): Response<StudyPlan>

    @POST("api/student/study/plans/{id}/accept")
    suspend fun acceptPlan(@Header("Authorization") auth: String, @Path("id") id: Long,
                           @Body accept: StudyPlanAccept): Response<StudyAccepted>

    @POST("api/student/study/plans/{id}/discard")
    suspend fun discardPlan(@Header("Authorization") auth: String, @Path("id") id: Long): Response<StudyPlan>

    @GET("api/student/study/subjects")
    suspend fun subjects(@Header("Authorization") auth: String): Response<List<StudySubjectTopics>>

    @GET("api/student/study/subjects/{id}")
    suspend fun subject(@Header("Authorization") auth: String, @Path("id") id: Long): Response<StudySubjectTopics>

    @POST("api/student/study/topics")
    suspend fun addTopic(@Header("Authorization") auth: String, @Body input: StudyTopicInput): Response<StudySubjectTopics>

    @PUT("api/student/study/topics/{id}")
    suspend fun renameTopic(@Header("Authorization") auth: String, @Path("id") id: Long,
                            @Body input: StudyTopicInput): Response<StudySubjectTopics>

    @DELETE("api/student/study/topics/{id}")
    suspend fun deleteTopic(@Header("Authorization") auth: String, @Path("id") id: Long): Response<StudySubjectTopics>

    @POST("api/student/study/topics/{id}/done")
    suspend fun topicDone(@Header("Authorization") auth: String, @Path("id") id: Long,
                          @Body done: StudyDone): Response<StudySubjectTopics>

    @POST("api/student/study/syllabus/{versionId}/units/{unit}/done")
    suspend fun unitDone(@Header("Authorization") auth: String, @Path("versionId") versionId: Long, @Path("unit") unit: Int,
                         @Body done: StudyDone): Response<StudySubjectTopics>

    @GET("api/student/study/goals")
    suspend fun goals(@Header("Authorization") auth: String): Response<List<StudyGoal>>

    @POST("api/student/study/goals")
    suspend fun createGoal(@Header("Authorization") auth: String, @Body input: StudyGoalInput): Response<StudyGoal>

    @PUT("api/student/study/goals/{id}")
    suspend fun updateGoal(@Header("Authorization") auth: String, @Path("id") id: Long,
                           @Body input: StudyGoalInput): Response<StudyGoal>

    @POST("api/student/study/goals/{id}/done")
    suspend fun goalDone(@Header("Authorization") auth: String, @Path("id") id: Long, @Body done: StudyDone): Response<StudyGoal>

    @DELETE("api/student/study/goals/{id}")
    suspend fun deleteGoal(@Header("Authorization") auth: String, @Path("id") id: Long): Response<Unit>

    @GET("api/student/study/exams")
    suspend fun exams(@Header("Authorization") auth: String): Response<List<StudyExam>>

    @POST("api/student/study/exams")
    suspend fun createExam(@Header("Authorization") auth: String, @Body input: StudyExamInput): Response<StudyExam>

    @PUT("api/student/study/exams/{id}")
    suspend fun updateExam(@Header("Authorization") auth: String, @Path("id") id: Long,
                           @Body input: StudyExamInput): Response<StudyExam>

    @DELETE("api/student/study/exams/{id}")
    suspend fun deleteExam(@Header("Authorization") auth: String, @Path("id") id: Long): Response<Unit>

    @GET("api/student/study/notifications")
    suspend fun notices(@Header("Authorization") auth: String): Response<List<StudyNotice>>

    @POST("api/student/study/notifications/{id}/read")
    suspend fun readNotice(@Header("Authorization") auth: String, @Path("id") id: Long): Response<Unit>

    @POST("api/student/study/notifications/read-all")
    suspend fun readAllNotices(@Header("Authorization") auth: String): Response<Unit>

    // ---- Phase 3: study assistant ----

    @GET("api/student/study/assistant")
    suspend fun assistant(@Header("Authorization") auth: String): Response<StudyAssistantConversation>

    /** Returns only the new messages: the student's and the reply. */
    @POST("api/student/study/assistant/messages")
    suspend fun assistantSend(@Header("Authorization") auth: String,
                              @Body body: StudyAssistantText): Response<List<StudyAssistantMessage>>

    @POST("api/student/study/assistant/actions/{token}/confirm")
    suspend fun assistantConfirm(@Header("Authorization") auth: String,
                                 @Path("token") token: String): Response<List<StudyAssistantMessage>>

    @POST("api/student/study/assistant/actions/{token}/cancel")
    suspend fun assistantCancel(@Header("Authorization") auth: String,
                                @Path("token") token: String): Response<List<StudyAssistantMessage>>

    @DELETE("api/student/study/assistant")
    suspend fun assistantClear(@Header("Authorization") auth: String): Response<Unit>
}
