package com.campussphere.app

import com.campussphere.app.data.remote.api.*
import com.campussphere.app.data.repository.*
import com.campussphere.app.presentation.planner.*
import com.campussphere.app.ui.brand.Tone
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.time.LocalDate
import java.time.LocalDateTime

class StudyPlannerTest {
    private val session = """
        {"id":5,"subjectId":7,"subjectCode":"CS101","subject":"Data Structures","topic":"Trees","goal":"","notes":"",
        "date":"2026-12-01","start":"18:00:00","end":"19:00:00","minutes":60,"status":"PLANNED","source":"MANUAL",
        "outsideHours":false,"actualMinutes":null,"startedAt":null,"completedAt":null,"version":2}
    """.trimIndent()

    private val profile = """
        {"academic":{"enrolled":true,"college":"Synthetic College","department":"Computing","program":"BSc CS",
        "academicYear":"2026-2027","semester":"Semester 1","division":"A","semesterEnds":"2027-04-30",
        "subjects":[{"id":7,"code":"CS101","name":"Data Structures"}],"lessonsPerWeek":18},"preferences":null}
    """.trimIndent()

    private val day = """
        {"date":"2026-12-01","studyDay":true,"from":"18:00:00","to":"21:00:00","targetMinutes":90,"plannedMinutes":60,
        "completedMinutes":0,"freeMinutes":120,"lessons":[{"start":"09:00:00","end":"10:00:00","kind":"LESSON","what":"CS101"}],
        "sessions":[$session]}
    """.trimIndent()

    private fun body(request: okhttp3.Request) =
        request.body?.let { b -> okio.Buffer().also { b.writeTo(it) }.readUtf8() }.orEmpty()

    @Test fun readsUseTheStudentStudyPathsAndSendNoIdentity() = runBlocking {
        val seen = mutableListOf<String>()
        val repository = repo { request ->
            assertEquals("Bearer synthetic", request.header("Authorization"))
            val path = request.url.encodedPath
            seen += path + (request.url.encodedQuery?.let { "?$it" } ?: "")
            200 to when {
                path.endsWith("/profile") -> profile
                path.endsWith("/day") -> day
                path.endsWith("/week") -> """{"start":"2026-11-30","weeklyTargetMinutes":450,"plannedMinutes":60,
                    "completedMinutes":0,"days":[$day],"bySubject":[{"subjectId":7,"code":"CS101","name":"DS",
                    "plannedMinutes":60,"completedMinutes":0}]}"""
                else -> """{"weekStart":"2026-11-30","weeklyTargetMinutes":450,"plannedMinutes":60,"completedMinutes":30,
                    "sessionsByStatus":{"PLANNED":1,"COMPLETED":1},"bySubject":[],
                    "recentWeeks":[{"start":"2026-11-23","plannedMinutes":90,"completedMinutes":45}]}"""
            }
        }
        val p = repository.profile("Bearer synthetic")
        assertNull(p.preferences)
        assertEquals("CS101", p.academic.subjects!!.single().code)
        val d = repository.day("Bearer synthetic", "2026-12-01")
        assertEquals("18:00:00", d.sessions.single().start)
        assertEquals(450, repository.week("Bearer synthetic", "2026-12-03").weeklyTargetMinutes)
        assertEquals(1, repository.progress("Bearer synthetic").sessionsByStatus["COMPLETED"])
        assertEquals(listOf("/api/student/study/profile", "/api/student/study/day?date=2026-12-01",
            "/api/student/study/week?date=2026-12-03", "/api/student/study/progress"), seen)
        seen.forEach { assertFalse(it.contains("studentId")); assertFalse(it.contains("collegeId")) }
    }

    @Test fun preferencesSendExactlyTheAcceptedFields() = runBlocking {
        val bodies = mutableListOf<String>()
        val repository = repo { request ->
            assertEquals("PUT", request.method)
            assertEquals("/api/student/study/preferences", request.url.encodedPath)
            bodies += body(request)
            200 to profile
        }
        repository.savePreferences("Bearer s", PreferencesForm().toInput(completeSetup = true, version = null)!!)
        repository.savePreferences("Bearer s", PreferencesForm(goals = "  Revise  ", focus = setOf(9L, 7L))
            .toInput(completeSetup = false, version = 3)!!)
        assertEquals("""{"days":[1,2,3,4,5],"from":"18:00","to":"21:00","dailyTargetMinutes":90,"weeklyTargetMinutes":450,""" +
            """"sessionMinutes":45,"breakMinutes":10,"breakAfterSessions":2,"timeOfDay":"EVENING","sessionStyle":"SHORT",""" +
            """"focusSubjectIds":[],"personalGoals":"","completeSetup":true}""", bodies[0])
        assertTrue(bodies[1].contains(""""focusSubjectIds":[7,9],"personalGoals":"Revise","completeSetup":false,"version":3}"""))
        bodies.forEach { assertFalse(it.contains("studentId")); assertFalse(it.contains("collegeId")); assertFalse(it.contains("setupCompleted")) }
    }

    @Test fun sessionRoutesAndBodies() = runBlocking {
        val calls = mutableListOf<String>()
        val repository = repo { request ->
            val query = request.url.encodedQuery?.let { "?$it" } ?: ""
            calls += "${request.method} ${request.url.encodedPath}$query ${body(request)}".trim()
            when {
                request.method == "DELETE" -> 204 to ""
                request.url.encodedPath.endsWith("/check") ->
                    200 to """{"canSave":true,"problems":[],"clashes":[],"warnings":["Outside your study hours."]}"""
                request.method == "POST" && request.url.encodedPath.endsWith("/sessions") -> 201 to session
                else -> 200 to session
            }
        }
        val input = SessionForm(7, " Trees ", "2026-12-01", "9:05", "10:00", "", "").toInput(false, 2)!!
        val check = repository.check("Bearer s", input, 5)
        assertTrue(check.canSave)
        assertEquals(1, check.warnings.size)
        repository.check("Bearer s", input, null)
        assertEquals(5L, repository.create("Bearer s", input.copy(keepOutsideHours = true)).id)
        repository.update("Bearer s", 5, input)
        repository.changeStatus("Bearer s", 5, "COMPLETE", 40)
        repository.changeStatus("Bearer s", 5, "START", 40)
        repository.delete("Bearer s", 5)
        val json = """{"subjectId":7,"topic":"Trees","goal":"","notes":"","date":"2026-12-01","start":"09:05","end":"10:00","""
        assertEquals(listOf(
            """POST /api/student/study/sessions/check?editing=5 $json"keepOutsideHours":false,"version":2}""",
            """POST /api/student/study/sessions/check $json"keepOutsideHours":false,"version":2}""",
            """POST /api/student/study/sessions $json"keepOutsideHours":true}""",
            """PUT /api/student/study/sessions/5 $json"keepOutsideHours":false,"version":2}""",
            """POST /api/student/study/sessions/5/status {"action":"COMPLETE","actualMinutes":40}""",
            """POST /api/student/study/sessions/5/status {"action":"START"}""",
            "DELETE /api/student/study/sessions/5"), calls)
        calls.forEach { assertFalse(it.contains("studentId")); assertFalse(it.contains("collegeId")) }
    }

    @Test fun errorsUseFriendlyMessagesAndNeverShowTheServerText() = runBlocking {
        val outside = runCatching {
            repo { 409 to """{"code":"STUDY_OUTSIDE_HOURS","message":"private detail"}""" }
                .create("Bearer s", SessionForm(7, "", "2026-12-01", "06:00", "07:00").toInput(false, null)!!)
        }.exceptionOrNull() as StudyFailure
        assertEquals(409, outside.status)
        assertEquals("STUDY_OUTSIDE_HOURS", outside.code)
        assertFalse(outside.message.orEmpty().contains("private"))
        listOf("STUDY_NOT_FOUND", "STUDY_INVALID", "STUDY_NOT_ENROLLED", "STUDY_SETUP_REQUIRED", "STUDY_CONFLICT",
            "STUDY_STALE", "STUDY_STATE_CONFLICT").forEach { code ->
            val failure = runCatching { repo { 409 to """{"code":"$code","message":"private detail"}""" }.progress("Bearer s") }
                .exceptionOrNull() as StudyFailure
            assertEquals(code, failure.code)
            assertFalse(failure.message.orEmpty().contains("private"))
            assertNotEquals(studyErrorMessage(409, null), failure.message)
        }
        val expired = runCatching { repo { 401 to "" }.profile("Bearer s") }.exceptionOrNull() as StudyFailure
        assertEquals(401, expired.status)
        assertNull(expired.code)
        val broken = runCatching { repo { 500 to "<html>stack trace</html>" }.profile("Bearer s") }.exceptionOrNull() as StudyFailure
        assertFalse(broken.message.orEmpty().contains("stack"))
    }

    @Test fun minutesAndTimesReadWell() {
        assertEquals("0 min", studyMinutes(0))
        assertEquals("45 min", studyMinutes(45))
        assertEquals("1 h", studyMinutes(60))
        assertEquals("1 h 30 min", studyMinutes(90))
        assertEquals("0 min", studyMinutes(-5))
        assertEquals("45m", studyMinutesShort(45))
        assertEquals("2h", studyMinutesShort(120))
        assertEquals("7h 30m", studyMinutesShort(450))
        assertEquals("18:00", studyTime("18:00:00"))
        assertEquals("18:00–19:30", studySpan("18:00:00", "19:30"))
        assertEquals(30, remainingMinutes(90, 60))
        assertEquals(0, remainingMinutes(90, 120))
        assertEquals("Good morning", studyGreeting(8))
        assertEquals("Good evening", studyGreeting(19))
    }

    @Test fun daysConvertBetweenListsAndBitSets() {
        assertEquals(31, daysToMask(listOf(1, 2, 3, 4, 5)))
        assertEquals(64, daysToMask(listOf(7)))
        assertEquals(0, daysToMask(listOf(0, 8)))
        assertEquals(listOf(1, 3, 7), maskToDays(daysToMask(listOf(7, 3, 1, 3))))
        assertEquals((1..7).toList(), maskToDays(127))
        assertEquals("Mon–Fri", studyDaysLabel(setOf(5, 1, 2, 3, 4)))
        assertEquals("Every day", studyDaysLabel((1..7).toSet()))
        assertEquals("Mon, Wed", studyDaysLabel(listOf(3, 1)))
    }

    @Test fun datesParseAndLabel() {
        val today = LocalDate.of(2026, 12, 2)
        assertEquals(LocalDate.of(2026, 11, 30), weekStartOf(today))
        assertEquals(LocalDate.of(2026, 11, 30), weekStartOf(LocalDate.of(2026, 11, 30)))
        assertEquals("Today", studyDateLabel(today, today))
        assertEquals("Tomorrow", studyDateLabel(today.plusDays(1), today))
        assertEquals("Fri 4 Dec", studyDateLabel(today.plusDays(2), today))
        assertEquals("30 Nov – 6 Dec", studyWeekLabel(LocalDate.of(2026, 11, 30)))
        assertEquals("09:05", parseStudyTime("9:05")?.let { formatStudyTime(it) })
        assertNull(parseStudyTime("24:00"))
        assertNull(parseStudyTime("18.00"))
        assertNull(parseStudyDate("01/12/2026"))
    }

    @Test fun preferencesFormFollowsTheServerRules() {
        assertNull(PreferencesForm().problem())
        assertNotNull(PreferencesForm(days = emptySet()).availabilityProblem())
        assertNotNull(PreferencesForm(from = "21:00", to = "18:00").availabilityProblem())
        assertNotNull(PreferencesForm(from = "6pm").availabilityProblem())
        assertNotNull(PreferencesForm(daily = "10").availabilityProblem())
        assertNotNull(PreferencesForm(daily = "90", weekly = "60").availabilityProblem())
        assertNotNull(PreferencesForm(weekly = "5041").availabilityProblem())
        assertNotNull(PreferencesForm(session = "300").availabilityProblem())
        assertNotNull(PreferencesForm(breakMinutes = "61").availabilityProblem())
        assertNotNull(PreferencesForm(breakAfter = "7").availabilityProblem())
        assertNotNull(PreferencesForm(goals = "x".repeat(1001)).choicesProblem())
        assertNotNull(PreferencesForm(focus = (1L..31L).toSet()).choicesProblem())
        assertNull(PreferencesForm(daily = "15", weekly = "15", breakMinutes = "0", breakAfter = "6").problem())
        assertNull(PreferencesForm(daily = "x").toInput(true, null))
        val back = PreferencesForm.of(StudyPreferences(listOf(6, 7), "09:00:00", "12:00:00", 60, 120, 30, 5, 3, "MORNING",
            "LONG", listOf(7L), null, true, 4))
        assertEquals(setOf(6, 7), back.days)
        assertEquals("09:00", back.from)
        assertEquals("", back.goals)
    }

    @Test fun sessionFormChecksBeforeSending() {
        assertNotNull(SessionForm(null, "", "2026-12-01", "18:00", "19:00").problem())
        assertNotNull(SessionForm(7, "", "1 Dec", "18:00", "19:00").problem())
        assertNotNull(SessionForm(7, "", "2026-12-01", "19:00", "18:00").problem())
        assertNotNull(SessionForm(7, "", "2026-12-01", "18:00", "").problem())
        assertNotNull(SessionForm(7, "x".repeat(161), "2026-12-01", "18:00", "19:00").problem())
        assertNull(SessionForm(7, "", "2026-12-01", "18:00", "19:00").problem())
        assertNull(SessionForm(7, "", "2026-12-01", "19:00", "18:00").toInput(false, null))
        val prefs = StudyPreferences(listOf(1), "18:00:00", "21:00:00", 90, 450, 45, 10, 2, "EVENING", "SHORT", null, null, true, 1)
        val fresh = SessionForm.new(LocalDate.of(2026, 12, 1), prefs)
        assertEquals("18:00", fresh.start)
        assertEquals("18:45", fresh.end)
        assertEquals("", SessionForm.new(LocalDate.of(2026, 12, 1), null).start)
    }

    @Test fun actionsFollowTheStatusRules() {
        val s = StudySession(5, 7, "CS101", "DS", "Trees", "", "", "2026-12-01", "18:00:00", "19:00:00", 60, "PLANNED",
            "MANUAL", false, null, null, null, 0)
        assertEquals(listOf("COMPLETE", "CANCEL"), studyActions(s, LocalDateTime.of(2026, 12, 1, 17, 0)))
        assertEquals(listOf("START", "COMPLETE", "CANCEL"), studyActions(s, LocalDateTime.of(2026, 12, 1, 17, 40)))
        assertEquals(listOf("START", "COMPLETE", "MISS", "CANCEL"), studyActions(s, LocalDateTime.of(2026, 12, 1, 18, 5)))
        assertEquals(listOf("COMPLETE", "MISS"), studyActions(s.copy(status = "IN_PROGRESS"), LocalDateTime.of(2026, 12, 1, 18, 5)))
        assertTrue(studyActions(s.copy(status = "COMPLETED"), LocalDateTime.of(2026, 12, 1, 20, 0)).isEmpty())
        assertTrue(studyCanEdit(s.copy(status = "MISSED")))
        assertFalse(studyCanEdit(s.copy(status = "CANCELLED")))
        assertEquals(Tone.Accent, studyStatusTone("PLANNED"))
        assertEquals(Tone.Warning, studyStatusTone("IN_PROGRESS"))
        assertEquals(Tone.Positive, studyStatusTone("COMPLETED"))
        assertEquals(Tone.Danger, studyStatusTone("MISSED"))
        assertEquals(Tone.Neutral, studyStatusTone("CANCELLED"))
        assertEquals("In progress", studyStatusLabel("IN_PROGRESS"))
    }

    @Test fun dayTimelineMixesClassesAndSessionsInTimeOrder() {
        val s = StudySession(5, 7, "CS101", "DS", "", "", "", "2026-12-01", "09:00:00", "09:30:00", 30, "PLANNED",
            "MANUAL", false, null, null, null, 0)
        val d = StudyDay("2026-12-01", true, null, null, 90, 30, 0, 60,
            listOf(StudyLesson("11:00:00", "12:00:00", "LESSON", "Maths"), StudyLesson("09:00:00", "10:00:00", "LESSON", "CS101")),
            listOf(s, s.copy(id = 6, start = "08:00:00", end = "08:45:00")))
        val slots = daySlots(d)
        assertEquals(listOf("session-6", "lesson-2026-12-01-1", "session-5", "lesson-2026-12-01-0"), slots.map { it.key })
        assertEquals(slots.size, slots.map { it.key }.toSet().size)
    }

    private fun repo(answer: (okhttp3.Request) -> Pair<Int, String>): StudyRepository {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val (status, body) = answer(chain.request())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(status)
                .message("Synthetic").body(body.toResponseBody()).build()
        }.build()
        val retrofit = Retrofit.Builder().baseUrl("https://example.invalid/").client(client)
            .addConverterFactory(GsonConverterFactory.create()).build()
        return StudyRepository(retrofit.create(StudyApi::class.java))
    }
}
