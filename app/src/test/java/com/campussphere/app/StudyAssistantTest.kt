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
import java.time.ZoneOffset

/** Phase 3 of the study planner: the study assistant chat. All data here is synthetic. */
class StudyAssistantTest {
    private val cardJson = """{"token":"tok-1","type":"ADD_SESSION","status":"PENDING","expiresAt":"2026-12-01T18:30:00Z",
        "summary":"Add a study session\nCS101 · Trees\nTue 1 Dec, 18:00–18:45","result":null,"sessionId":null}"""

    private val conversationJson = """{"messages":[
        {"id":1,"role":"STUDENT","kind":"TEXT","text":"Add trees tonight","createdAt":"2026-12-01T17:00:00Z","action":null,
         "planId":null,"choices":null,"understoodBy":null},
        {"id":2,"role":"ASSISTANT","kind":"ACTION","text":"Here's what I'd add.","createdAt":"2026-12-01T17:00:05Z",
         "action":$cardJson,"planId":null,"choices":null,"understoodBy":"LOCAL"},
        {"id":3,"role":"ASSISTANT","kind":"PLAN","text":"I made a week plan.","createdAt":"2026-12-01T17:01:00Z",
         "action":null,"planId":11,"choices":null,"understoodBy":"RULES"},
        {"id":4,"role":"ASSISTANT","kind":"CHOICE","text":"Which subject?","createdAt":"2026-12-01T17:02:00Z","action":null,
         "planId":null,"choices":[{"label":"CS101","text":"Use CS101"},{"label":"MA102","text":"Use MA102"}],
         "understoodBy":null}],
        "suggestions":["Plan my week","Move my missed sessions"],"localModel":true}"""

    private fun message(id: Long, at: String?, role: String = "ASSISTANT", kind: String = "TEXT") =
        StudyAssistantMessage(id, role, kind, "Message $id", at, null, null, null, null)

    private fun body(request: okhttp3.Request) =
        request.body?.let { b -> okio.Buffer().also { b.writeTo(it) }.readUtf8() }.orEmpty()

    @Test fun conversationReadsFromTheServerShape() = runBlocking {
        val c = repo { 200 to conversationJson }.assistant("Bearer s")
        assertTrue(c.localModel)
        assertEquals(listOf("Plan my week", "Move my missed sessions"), c.suggestions)
        val messages = c.messages.orEmpty()
        assertEquals(listOf("TEXT", "ACTION", "PLAN", "CHOICE"), messages.map { it.kind })
        val card = messages[1].action!!
        assertEquals("tok-1", card.token)
        assertEquals("PENDING", card.status)
        assertNull(card.result)
        assertEquals("Understood with the local AI model", understoodCaption(messages[1].understoodBy))
        assertNull(understoodCaption(messages[2].understoodBy))
        assertNull(understoodCaption(null))
        assertEquals(11L, messages[2].planId)
        assertEquals(listOf("Use CS101", "Use MA102"), messages[3].choices!!.map { it.text })
        assertNull(messages[0].choices)
    }

    @Test fun routesAndBodySendOnlyTheText() = runBlocking {
        val calls = mutableListOf<String>()
        val repository = repo { request ->
            calls += "${request.method} ${request.url.encodedPath} ${body(request)}".trim()
            when {
                request.method == "DELETE" -> 204 to ""
                request.method == "GET" -> 200 to conversationJson
                else -> 200 to "[]"
            }
        }
        repository.assistant("Bearer s")
        assertTrue(repository.assistantSend("Bearer s", "  Plan my week \n").isEmpty())
        repository.assistantConfirm("Bearer s", "tok-1")
        repository.assistantCancel("Bearer s", "tok-2")
        repository.assistantClear("Bearer s")
        assertEquals(listOf(
            "GET /api/student/study/assistant",
            """POST /api/student/study/assistant/messages {"text":"Plan my week"}""",
            "POST /api/student/study/assistant/actions/tok-1/confirm",
            "POST /api/student/study/assistant/actions/tok-2/cancel",
            "DELETE /api/student/study/assistant"), calls)
        calls.forEach { assertFalse(it.contains("studentId")); assertFalse(it.contains("collegeId")) }
    }

    @Test fun newMessagesComeBackAsAList() = runBlocking {
        val reply = repo { 200 to """[{"id":5,"role":"STUDENT","kind":"TEXT","text":"Hi","createdAt":"2026-12-01T17:00:00Z",
            "action":null,"planId":null,"choices":null,"understoodBy":null},{"id":6,"role":"ASSISTANT","kind":"RESULT",
            "text":"Done.\nSession added.","createdAt":"2026-12-01T17:00:01Z","action":null,"planId":null,
            "choices":[{"label":"Open my plan","text":"Show my plan"}],"understoodBy":"RULES"}]""" }
            .assistantConfirm("Bearer s", "tok-1")
        assertEquals(listOf(5L, 6L), reply.map { it.id })
        assertEquals("Done.\nSession added.", reply[1].text)
    }

    @Test fun newErrorCodesUseOurOwnWording() = runBlocking {
        assertEquals("This was already confirmed, cancelled or has expired. Ask again to get a new one.",
            studyErrorMessage(409, "STUDY_ACTION_USED"))
        assertEquals("You've sent a lot of messages. Wait a little and try again.",
            studyErrorMessage(429, "STUDY_ASSISTANT_BUSY"))
        listOf(409 to "STUDY_ACTION_USED", 429 to "STUDY_ASSISTANT_BUSY", 409 to "STUDY_SETUP_REQUIRED").forEach { (status, code) ->
            val failure = runCatching {
                repo { status to """{"code":"$code","message":"private detail"}""" }.assistantConfirm("Bearer s", "tok-1")
            }.exceptionOrNull() as StudyFailure
            assertEquals(code, failure.code)
            assertEquals(status, failure.status)
            assertFalse(failure.message.orEmpty().contains("private"))
        }
    }

    @Test fun cardSummarySplitsIntoTitleAndBody() {
        val summary = "Add a study session\nCS101 · Trees\nTue 1 Dec, 18:00–18:45"
        assertEquals("Add a study session", actionCardTitle(summary))
        assertEquals("CS101 · Trees\nTue 1 Dec, 18:00–18:45", actionCardBody(summary))
        assertEquals("Move session", actionCardTitle("\n  Move session  \r\nFrom 18:00\n\nTo 19:00\n"))
        assertEquals("From 18:00\n\nTo 19:00", actionCardBody("\n  Move session  \r\nFrom 18:00\n\nTo 19:00\n"))
        assertEquals("Cancel session", actionCardTitle("Cancel session"))
        assertEquals("", actionCardBody("Cancel session"))
        assertEquals("", actionCardTitle(""))
        assertEquals("", actionCardBody("  \n "))
    }

    @Test fun statusLabelsAndTones() {
        assertEquals("Confirmed", actionStatusLabel("CONFIRMED"))
        assertEquals("Cancelled", actionStatusLabel("CANCELLED"))
        assertEquals("Expired", actionStatusLabel("EXPIRED"))
        assertEquals("Didn't work", actionStatusLabel("FAILED"))
        assertEquals("Waiting for your OK", actionStatusLabel("PENDING"))
        assertEquals("Unknown", actionStatusLabel("UNKNOWN"))
        assertEquals(Tone.Positive, actionStatusTone("CONFIRMED"))
        assertEquals(Tone.Danger, actionStatusTone("FAILED"))
        assertEquals(Tone.Warning, actionStatusTone("PENDING"))
        assertEquals(Tone.Neutral, actionStatusTone("CANCELLED"))
        assertEquals(Tone.Neutral, actionStatusTone("EXPIRED"))
    }

    @Test fun timesShowInLocalTime() {
        val today = LocalDate.of(2026, 12, 1)
        assertEquals("18:05", assistantTime("2026-12-01T18:05:00Z", ZoneOffset.UTC))
        assertEquals("12:35", assistantTime("2026-12-01T18:05:00+05:30", ZoneOffset.UTC))
        assertEquals("09:05", assistantTime("2026-12-04T09:05:00.123456Z", ZoneOffset.UTC))
        assertEquals("", assistantTime("not a time", ZoneOffset.UTC))
        assertEquals("", assistantTime(null, ZoneOffset.UTC))
        assertEquals("Expires at 18:30", actionExpiresText("2026-12-01T18:30:00Z", ZoneOffset.UTC, today))
        assertEquals("Expires Tomorrow at 00:10", actionExpiresText("2026-12-02T00:10:00Z", ZoneOffset.UTC, today))
        assertEquals("Expires Fri 4 Dec at 09:00", actionExpiresText("2026-12-04T09:00:00Z", ZoneOffset.UTC, today))
        assertNull(actionExpiresText(null, ZoneOffset.UTC, today))
        assertNull(actionExpiresText("soon", ZoneOffset.UTC, today))
    }

    @Test fun rowsGetADayHeaderWhenTheDayChanges() {
        val today = LocalDate.of(2026, 12, 2)
        val rows = assistantRows(listOf(
            message(1, "2026-12-01T09:00:00Z", role = "STUDENT"),
            message(2, "2026-12-01T09:00:02Z"),
            message(3, "2026-12-02T08:00:00Z", role = "STUDENT"),
            message(3, "2026-12-02T08:00:00Z", role = "STUDENT"),
            message(4, null),
            message(5, "2026-12-02T08:01:00Z"),
        ), ZoneOffset.UTC, today)
        assertEquals(listOf("Yesterday", "msg-1", "msg-2", "Today", "msg-3", "msg-4", "msg-5"), rows.map {
            when (it) {
                is AssistantRow.Day -> it.label
                is AssistantRow.Message -> it.key
            }
        })
        assertEquals(rows.size, rows.map { it.key }.distinct().size)
        assertTrue(assistantRows(emptyList(), ZoneOffset.UTC, today).isEmpty())
        // The day follows the phone's time zone.
        val shifted = assistantRows(listOf(message(1, "2026-12-01T23:30:00Z")), ZoneOffset.ofHours(2), today)
        assertEquals("Today", (shifted.first() as AssistantRow.Day).label)
    }

    @Test fun newMessagesAreAppendedOnce() {
        val old = listOf(message(1, null), message(2, null))
        val merged = appendMessages(old, listOf(message(2, null), message(3, null), message(4, null), message(3, null)))
        assertEquals(listOf(1L, 2L, 3L, 4L), merged.map { it.id })
        assertEquals(old, appendMessages(old, emptyList()))
        assertEquals(listOf(7L), appendMessages(emptyList(), listOf(message(7, null))).map { it.id })
    }

    @Test fun messageLengthFollowsTheServerRules() {
        assertNotNull(assistantTextProblem(""))
        assertNotNull(assistantTextProblem("   \n "))
        assertNull(assistantTextProblem("Plan my week"))
        assertNull(assistantTextProblem("x".repeat(ASSISTANT_MAX_CHARS)))
        assertNull(assistantTextProblem("  " + "x".repeat(ASSISTANT_MAX_CHARS) + "  "))
        assertNotNull(assistantTextProblem("x".repeat(ASSISTANT_MAX_CHARS + 1)))
        assertTrue(ASSISTANT_INTRO.contains("only change things after you confirm"))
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
