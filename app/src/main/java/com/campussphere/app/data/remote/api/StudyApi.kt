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

data class StudyProgress(val weekStart: String, val weeklyTargetMinutes: Int, val plannedMinutes: Int, val completedMinutes: Int,
                         val sessionsByStatus: Map<String, Int>, val bySubject: List<StudySubjectMinutes>,
                         val recentWeeks: List<StudyWeekTotal>)

/** action is START, COMPLETE, MISS or CANCEL; actualMinutes only for COMPLETE. */
data class StudyStatusChange(val action: String, val actualMinutes: Int?)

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
}
