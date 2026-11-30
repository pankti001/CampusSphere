package com.campussphere.app

import com.campussphere.app.data.remote.api.*
import com.campussphere.app.data.repository.*
import com.campussphere.app.presentation.planner.*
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
import java.time.ZoneOffset

/** Phase 2 of the study planner: suggested plans, topics, goals, exam dates, notices. All data here is synthetic. */
class StudyPlannerPhase2Test {
    private val day = """{"date":"2026-12-01","studyDay":true,"from":"18:00:00","to":"21:00:00","targetMinutes":90,
        "plannedMinutes":0,"completedMinutes":0,"freeMinutes":180,"lessons":[],"sessions":[]}"""

    private fun item(no: Int, date: String, start: String, minutes: Int) = StudyPlanItem(no, 7, "CS101", "Data Structures",
        "Trees", date, start, "23:00", minutes, "Behind on this subject", null, null, emptyList())

    private val planJson = """{"id":11,"kind":"WEEK","status":"PENDING","from":"2026-12-01","to":"2026-12-07","examId":null,
        "notes":["Fewer free hours on Friday."],"expiresAt":"2026-12-02T18:00:00Z","totalMinutes":90,
        "items":[{"itemNo":1,"subjectId":7,"subjectCode":"CS101","subject":"Data Structures","topic":"Trees",
        "date":"2026-12-01","start":"18:00:00","end":"18:45:00","minutes":45,"reason":"Exam soon","replacesSessionId":null,
        "sessionId":null,"warnings":[]},{"itemNo":2,"subjectId":7,"subjectCode":"CS101","subject":"Data Structures",
        "topic":"Graphs","date":"2026-12-02","start":"18:00","end":"18:45","minutes":45,"reason":"Exam soon",
        "replacesSessionId":null,"sessionId":null,"warnings":["Close to your class."]}]}"""

    private val topicsJson = """{"subject":{"id":7,"code":"CS101","name":"Data Structures"},"syllabus":"CS101 syllabus",
        "topics":[{"id":null,"key":"unit-1","title":"Arrays","source":"SYLLABUS","syllabusVersionId":40,"unitNumber":1,
        "details":"Static and dynamic arrays","done":false,"completedAt":null,"version":0}],"done":0,"total":1}"""

    private val goalJson = """{"id":3,"subjectId":null,"subjectCode":null,"subject":null,"title":"Read","details":"",
        "targetDate":null,"targetMinutes":null,"status":"OPEN","completedAt":null,"overdue":false,"version":0}"""

    private val examJson = """{"id":4,"subjectId":7,"subjectCode":"CS101","subject":"Data Structures","title":"Final",
        "date":"2026-12-20","daysLeft":19,"targetMinutes":null,"notes":"","source":"STUDENT","label":"Your date, not official",
        "topicsDone":0,"topicsTotal":1,"plannedMinutes":0,"completedMinutes":0,"version":0}"""

    private fun body(request: okhttp3.Request) =
        request.body?.let { b -> okio.Buffer().also { b.writeTo(it) }.readUtf8() }.orEmpty()

    @Test fun homeAndPlanReadFromTheServerShape() = runBlocking {
        val repository = repo { request ->
            200 to when {
                request.url.encodedPath.endsWith("/home") -> """{"today":$day,"next":null,"exams":[$examJson],"deadlines":[
                    {"assignmentId":9,"subjectId":7,"subjectCode":"CS101","title":"Lab 3","dueAt":"2026-12-03T17:00:00Z"}],
                    "subjects":[{"subjectId":7,"code":"CS101","name":"Data Structures","topicsDone":0,"topicsTotal":1,
                    "plannedMinutes":45,"completedMinutes":0}],"goals":[$goalJson],"missedRecently":2,"waitingPlans":[$planJson],
                    "unreadNotices":3,"weekPlannedMinutes":45,"weekCompletedMinutes":0,"weeklyTargetMinutes":450,
                    "suggestions":[{"text":"Plan your week.","action":"WEEK","examId":null},{"text":"Well done.","action":null,"examId":null}]}"""
                else -> """{"weekStart":"2026-11-30","weeklyTargetMinutes":450,"plannedMinutes":60,"completedMinutes":30,
                    "sessionsByStatus":{},"bySubject":[],"recentWeeks":[],"consistency":{"daysStudied":5,"ofDays":28,"streakDays":2},
                    "goals":{"done":1,"open":4}}"""
            }
        }
        val home = repository.home("Bearer s")
        assertEquals(90, home.today.targetMinutes)
        assertNull(home.next)
        assertEquals("Your date, not official", home.exams.single().label)
        assertEquals(3, home.unreadNotices)
        assertEquals(2, home.waitingPlans.single().items.size)
        assertEquals("Make a plan", suggestionButton(home.suggestions[0]))
        assertNull(suggestionButton(home.suggestions[1]))
        val progress = repository.progress("Bearer s")
        assertEquals("Studied on 5 of the last 28 days", consistencyText(progress.consistency!!))
        assertEquals("Streak: 2 days", streakText(progress.consistency!!.streakDays))
        assertEquals("Goals: 1 done, 4 open", goalCountText(progress.goals!!))
    }

    @Test fun progressWithoutTheNewFieldsStillReads() = runBlocking {
        val p = repo { 200 to """{"weekStart":"2026-11-30","weeklyTargetMinutes":450,"plannedMinutes":0,"completedMinutes":0,
            "sessionsByStatus":{},"bySubject":[],"recentWeeks":[]}""" }.progress("Bearer s")
        assertNull(p.consistency)
        assertNull(p.goals)
    }

    @Test fun planRoutesAndBodiesSendOnlyTheAcceptedFields() = runBlocking {
        val calls = mutableListOf<String>()
        val repository = repo { request ->
            calls += "${request.method} ${request.url.encodedPath} ${body(request)}".trim()
            if (request.url.encodedPath.endsWith("/accept")) 200 to """{"plan":$planJson,"sessions":[]}""" else 201 to planJson
        }
        repository.makePlan("Bearer s", "WEEK")
        repository.makePlan("Bearer s", "WEEK", from = "2026-12-07")
        repository.makePlan("Bearer s", "RESCHEDULE", examId = 4, from = "2026-12-07")
        repository.makePlan("Bearer s", "REVISION", examId = 4, from = "2026-12-07")
        repository.acceptPlan("Bearer s", 11, listOf(3, 1, 3))
        repository.acceptPlan("Bearer s", 11, null)
        repository.discardPlan("Bearer s", 11)
        repository.plan("Bearer s", 11)
        assertEquals(listOf(
            """POST /api/student/study/plans {"kind":"WEEK"}""",
            """POST /api/student/study/plans {"kind":"WEEK","from":"2026-12-07"}""",
            """POST /api/student/study/plans {"kind":"RESCHEDULE"}""",
            """POST /api/student/study/plans {"kind":"REVISION","examId":4}""",
            """POST /api/student/study/plans/11/accept {"itemNos":[1,3]}""",
            """POST /api/student/study/plans/11/accept {}""",
            "POST /api/student/study/plans/11/discard",
            "GET /api/student/study/plans/11"), calls)
    }

    @Test fun topicRoutesAndBodies() = runBlocking {
        val calls = mutableListOf<String>()
        val repository = repo { request ->
            calls += "${request.method} ${request.url.encodedPath} ${body(request)}".trim()
            val path = request.url.encodedPath
            when {
                path.endsWith("/subjects") -> 200 to "[$topicsJson]"
                request.method == "POST" && path.endsWith("/topics") -> 201 to topicsJson
                else -> 200 to topicsJson
            }
        }
        val t = repository.subject("Bearer s", 7)
        assertEquals("From your syllabus", topicSourceLabel(t.topics.single().source))
        assertFalse(topicIsOwn(t.topics.single()))
        repository.markTopic("Bearer s", t.topics.single(), true)
        val own = StudyTopic(21, "topic-21", "Heaps", "STUDENT", null, null, null, true, "2026-12-01T10:00:00Z", 2)
        assertTrue(topicIsOwn(own))
        assertEquals("Added by you", topicSourceLabel(own.source))
        repository.markTopic("Bearer s", own, false)
        repository.addTopic("Bearer s", 7, "  Graphs ")
        repository.renameTopic("Bearer s", 21, " Heaps and tries ", 2)
        repository.deleteTopic("Bearer s", 21)
        assertEquals(1, repository.subjects("Bearer s").single().total)
        assertEquals(listOf(
            "GET /api/student/study/subjects/7",
            """POST /api/student/study/syllabus/40/units/1/done {"done":true}""",
            """POST /api/student/study/topics/21/done {"done":false}""",
            """POST /api/student/study/topics {"subjectId":7,"title":"Graphs"}""",
            """PUT /api/student/study/topics/21 {"title":"Heaps and tries","version":2}""",
            "DELETE /api/student/study/topics/21",
            "GET /api/student/study/subjects"), calls)
    }

    @Test fun goalExamAndNoticeRoutesAndBodiesOmitEmptyFields() = runBlocking {
        val calls = mutableListOf<String>()
        val repository = repo { request ->
            val path = request.url.encodedPath
            calls += "${request.method} $path ${body(request)}".trim()
            when {
                request.method == "DELETE" || path.contains("notifications/") -> 204 to ""
                path.endsWith("/notifications") -> 200 to """[{"id":1,"kind":"REMINDER","title":"Study at 18:00","body":"",
                    "sessionId":5,"examId":null,"goalId":null,"createdAt":"2026-12-01T17:30:00Z","read":false}]"""
                path.contains("/goals") -> (if (request.method == "POST" && path.endsWith("/goals")) 201 else 200) to goalJson
                else -> (if (request.method == "POST") 201 else 200) to examJson
            }
        }
        val today = LocalDate.of(2026, 12, 1)
        repository.createGoal("Bearer s", GoalForm(title = " Read ").toInput(version = 5, today = today)!!)
        repository.updateGoal("Bearer s", 3, GoalForm(7, "Read", " ch 2 ", "2026-12-10", "120").toInput(1, today)!!)
        repository.markGoal("Bearer s", 3, true)
        repository.deleteGoal("Bearer s", 3)
        repository.createExam("Bearer s", ExamForm(7, " Final ", "2026-12-20").toInput(2, today)!!)
        repository.updateExam("Bearer s", 4, ExamForm(7, "Final", "2026-12-20", "300", " room 2 ").toInput(1, today)!!)
        repository.deleteExam("Bearer s", 4)
        assertFalse(repository.notices("Bearer s").single().read)
        repository.readNotice("Bearer s", 1)
        repository.readAllNotices("Bearer s")
        assertEquals(listOf(
            """POST /api/student/study/goals {"title":"Read","details":""}""",
            """PUT /api/student/study/goals/3 {"subjectId":7,"title":"Read","details":"ch 2","targetDate":"2026-12-10","targetMinutes":120,"version":1}""",
            """POST /api/student/study/goals/3/done {"done":true}""",
            "DELETE /api/student/study/goals/3",
            """POST /api/student/study/exams {"subjectId":7,"title":"Final","date":"2026-12-20","notes":""}""",
            """PUT /api/student/study/exams/4 {"subjectId":7,"title":"Final","date":"2026-12-20","targetMinutes":300,"notes":"room 2","version":1}""",
            "DELETE /api/student/study/exams/4",
            "GET /api/student/study/notifications",
            "POST /api/student/study/notifications/1/read",
            "POST /api/student/study/notifications/read-all"), calls)
        calls.forEach { assertFalse(it.contains("studentId")); assertFalse(it.contains("collegeId")) }
    }

    @Test fun newErrorCodesUseOurOwnWording() = runBlocking {
        assertEquals("Your plan changed since this suggestion was made. Make a new suggestion.",
            studyErrorMessage(409, "STUDY_PLAN_CHANGED"))
        assertEquals("This suggestion was already used, discarded or has expired. Make a new one.",
            studyErrorMessage(409, "STUDY_PLAN_USED"))
        listOf("STUDY_PLAN_CHANGED", "STUDY_PLAN_USED").forEach { code ->
            val failure = runCatching {
                repo { 409 to """{"code":"$code","message":"private detail"}""" }.acceptPlan("Bearer s", 11, listOf(1))
            }.exceptionOrNull() as StudyFailure
            assertEquals(code, failure.code)
            assertFalse(failure.message.orEmpty().contains("private"))
        }
    }

    @Test fun planItemsGroupByDayInTimeOrder() {
        val items = listOf(item(3, "2026-12-02", "18:00:00", 45), item(1, "2026-12-01", "19:00", 30),
            item(2, "2026-12-01", "18:00:00", 60))
        val groups = planItemsByDate(items)
        assertEquals(listOf("2026-12-01", "2026-12-02"), groups.map { it.date })
        assertEquals(listOf(2, 1), groups[0].items.map { it.itemNo })
        assertEquals(listOf(3), groups[1].items.map { it.itemNo })
        assertTrue(planItemsByDate(emptyList()).isEmpty())
        assertEquals(135, selectedMinutes(items, setOf(1, 2, 3)))
        assertEquals(75, selectedMinutes(items, setOf(1, 3, 99)))
        assertEquals(0, selectedMinutes(items, emptySet()))
        assertEquals(listOf(1, 3), tickedItemNos(items, setOf(3, 1, 99)))
        assertEquals("1 session added", sessionsAddedText(1))
        assertEquals("4 sessions added", sessionsAddedText(4))
    }

    @Test fun plansAreNamedAndExplained() {
        assertEquals("Your week plan", planTitle("WEEK"))
        assertEquals("Move missed sessions", planTitle("RESCHEDULE"))
        assertEquals("Revision plan", planTitle("REVISION"))
        assertNull(planStatusText("PENDING"))
        assertNotNull(planStatusText("ACCEPTED"))
        assertNotNull(planStatusText("EXPIRED"))
        assertEquals("Move missed sessions", suggestionButton(StudySuggestion("x", "RESCHEDULE", null)))
        assertEquals("Make revision plan", suggestionButton(StudySuggestion("x", "REVISION", 4)))
        assertNull(suggestionButton(StudySuggestion("x", "REVISION", null)))
        val today = LocalDate.of(2026, 12, 2)
        assertNull(weekPlanFrom(today, today))
        assertNull(weekPlanFrom(LocalDate.of(2026, 11, 30), today))
        assertEquals("2026-12-07", weekPlanFrom(LocalDate.of(2026, 12, 7), today))
    }

    @Test fun goalFormFollowsTheServerRules() {
        val today = LocalDate.of(2026, 12, 1)
        assertNull(GoalForm(title = "Read").problem(today))
        assertNotNull(GoalForm(title = " ").problem(today))
        assertNotNull(GoalForm(title = "x".repeat(161)).problem(today))
        assertNotNull(GoalForm(title = "Read", details = "x".repeat(501)).problem(today))
        assertNotNull(GoalForm(title = "Read", targetDate = "1 Dec").problem(today))
        assertNotNull(GoalForm(title = "Read", targetDate = "2026-11-30").problem(today))
        assertNull(GoalForm(title = "Read", targetDate = "2026-11-30").problem(today, current = "2026-11-30"))
        assertNotNull(GoalForm(title = "Read", targetDate = "2027-12-03").problem(today))
        assertNotNull(GoalForm(title = "Read", targetMinutes = "10").problem(today))
        assertNotNull(GoalForm(title = "Read", targetMinutes = "6001").problem(today))
        assertNull(GoalForm(title = "Read", targetMinutes = "15").problem(today))
        assertNull(GoalForm(title = " ").toInput(null, today))
        val g = StudyGoal(3, 7, "CS101", "DS", "Read", null, "2026-12-10", 90, "OPEN", null, false, 2)
        assertEquals(GoalForm(7, "Read", "", "2026-12-10", "90"), GoalForm.of(g))
    }

    @Test fun examFormFollowsTheServerRules() {
        val today = LocalDate.of(2026, 12, 1)
        assertNull(ExamForm(7, "Final", "2026-12-01").problem(today))
        assertNotNull(ExamForm(null, "Final", "2026-12-20").problem(today))
        assertNotNull(ExamForm(7, "", "2026-12-20").problem(today))
        assertNotNull(ExamForm(7, "x".repeat(121), "2026-12-20").problem(today))
        assertNotNull(ExamForm(7, "Final", "").problem(today))
        assertNotNull(ExamForm(7, "Final", "2026-11-30").problem(today))
        assertNotNull(ExamForm(7, "Final", "2027-12-03").problem(today))
        assertNotNull(ExamForm(7, "Final", "2026-12-20", "14").problem(today))
        assertNotNull(ExamForm(7, "Final", "2026-12-20", notes = "x".repeat(501)).problem(today))
        assertNull(ExamForm(7, "Final", "2026-12-20", "6000").problem(today))
        assertTrue(topicTitleProblem(" ") != null)
        assertTrue(topicTitleProblem("x".repeat(161)) != null)
        assertNull(topicTitleProblem(" Graphs "))
    }

    @Test fun examsGoalsAndNoticesAreOrdered() {
        fun exam(id: Long, date: String, days: Long) = StudyExam(id, 7, "CS101", "DS", "Exam $id", date, days, null, "",
            "STUDENT", "Your date, not official", 0, 0, 0, 0, 0)
        val sorted = sortExams(listOf(exam(1, "2026-11-20", -11), exam(2, "2026-12-20", 19), exam(3, "2026-12-05", 4),
            exam(4, "2026-11-25", -6)))
        assertEquals(listOf(3L, 2L, 4L, 1L), sorted.map { it.id })
        assertEquals("Date passed", examDaysLeft(-1))
        assertEquals("Today", examDaysLeft(0))
        assertEquals("Tomorrow", examDaysLeft(1))
        assertEquals("In 19 days", examDaysLeft(19))
        assertFalse(canPlanRevision(exam(5, "2026-12-01", 0)))
        assertTrue(canPlanRevision(exam(6, "2026-12-02", 1)))

        fun goal(id: Long, status: String) = StudyGoal(id, null, null, null, "Goal $id", "", null, null, status, null, false, 0)
        assertEquals(listOf(2L, 4L, 1L, 3L), sortGoals(listOf(goal(1, "DONE"), goal(2, "OPEN"), goal(3, "DONE"), goal(4, "OPEN"))).map { it.id })

        fun notice(id: Long, at: String) = StudyNotice(id, "REMINDER", "N$id", "", null, null, null, at, false)
        assertEquals(listOf(2L, 3L, 1L), sortNotices(listOf(notice(1, "2026-12-01T08:00:00Z"),
            notice(2, "2026-12-01T10:00:00+01:00"), notice(3, "2026-12-01T08:30:00Z"))).map { it.id })
    }

    @Test fun serverTimesShowInLocalTime() {
        val today = LocalDate.of(2026, 12, 1)
        assertEquals("Today, 18:00", studyStamp("2026-12-01T18:00:00Z", ZoneOffset.UTC, today))
        assertEquals("Tomorrow, 04:00", studyStamp("2026-12-02T09:30:00+05:30", ZoneOffset.UTC, today))
        assertEquals("Fri 4 Dec, 09:05", studyStamp("2026-12-04T09:05:00.123456Z", ZoneOffset.UTC, today))
        assertEquals("not a time", studyStamp("not a time", ZoneOffset.UTC, today))
        assertEquals("", studyStamp(null, ZoneOffset.UTC, today))
        assertEquals("3 of 8 topics done", topicsText(3, 8))
        assertEquals("No topics yet", topicsText(0, 0))
        assertEquals("Studied on 1 of the last 1 day", consistencyText(StudyConsistency(1, 1, 1)))
        assertEquals("Streak: 1 day", streakText(1))
        val s = StudySession(5, 7, "CS101", "DS", "", "", "", "2026-12-01", "18:00", "19:00", 60, "PLANNED", "PLAN", false,
            null, null, null, 0)
        assertFalse(anyMissed(listOf(s)))
        assertTrue(anyMissed(listOf(s, s.copy(id = 6, status = "MISSED"))))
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
