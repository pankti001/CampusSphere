package com.campussphere.app

import com.campussphere.app.data.remote.api.*
import com.campussphere.app.data.repository.*
import com.campussphere.app.presentation.tutor.*
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.time.Instant
import java.time.ZoneOffset

/** The AI tutor: Markdown, streamed answers, request bodies, our own error wording and small helpers. Data is synthetic. */
class TutorTest {

    // ---- Markdown: blocks ----

    @Test fun headingsAtThreeLevels() {
        val blocks = parseMarkdown("# Title\n## Part two\n### Small\n#### Deeper\n## Learn C#\n## Closed ##")
        val headings = blocks.map { it as MdBlock.Heading }
        assertEquals(listOf(1, 2, 3, 3, 2, 2), headings.map { it.level })
        assertEquals(listOf("Title", "Part two", "Small", "Deeper", "Learn C#", "Closed"), headings.map { spansText(it.spans) })
    }

    @Test fun hashWithoutSpaceIsNotAHeading() {
        assertEquals(listOf(MdBlock.Paragraph(listOf(MdSpan("#hashtag")))), parseMarkdown("#hashtag"))
    }

    @Test fun paragraphsJoinLinesAndSplitOnBlankLines() {
        val blocks = parseMarkdown("Line one\nline two\n\n\nNext part\r\nstill next")
        assertEquals(2, blocks.size)
        assertEquals("Line one line two", spansText((blocks[0] as MdBlock.Paragraph).spans))
        assertEquals("Next part still next", spansText((blocks[1] as MdBlock.Paragraph).spans))
        assertTrue(parseMarkdown("").isEmpty())
        assertTrue(parseMarkdown("  \n\n").isEmpty())
    }

    @Test fun bulletAndNumberedLists() {
        val blocks = parseMarkdown("- one\n* two\n  - nested\n1. first\n2) second\n10. tenth")
        val items = blocks.map { it as MdBlock.Item }
        assertEquals(listOf("•", "•", "•", "1.", "2.", "10."), items.map { it.marker })
        assertEquals(listOf(0, 0, 1, 0, 0, 0), items.map { it.indent })
        assertEquals(listOf("one", "two", "nested", "first", "second", "tenth"), items.map { spansText(it.spans) })
    }

    @Test fun listItemContinuesOnTheNextLine() {
        val blocks = parseMarkdown("- A stack is\n  last in, first out\n\nAfter the list")
        assertEquals("A stack is last in, first out", spansText((blocks[0] as MdBlock.Item).spans))
        assertEquals("After the list", spansText((blocks[1] as MdBlock.Paragraph).spans))
    }

    @Test fun listItemsKeepInlineStyles() {
        val item = parseMarkdown("1. **Push** adds an item")[0] as MdBlock.Item
        assertEquals(listOf(MdSpan("Push", bold = true), MdSpan(" adds an item")), item.spans)
    }

    @Test fun horizontalRules() {
        val blocks = parseMarkdown("Above\n\n---\n\n***\n- - -\nBelow")
        assertEquals(listOf(MdBlock.Paragraph(listOf(MdSpan("Above"))), MdBlock.Rule, MdBlock.Rule, MdBlock.Rule,
            MdBlock.Paragraph(listOf(MdSpan("Below")))), blocks)
    }

    @Test fun closedCodeFenceKeepsLinesAsWritten() {
        val blocks = parseMarkdown("Example:\n```kotlin\nval x = 1\n  **not bold**\n```\nAfter")
        assertEquals(3, blocks.size)
        assertEquals(MdBlock.Code("val x = 1\n  **not bold**", "kotlin"), blocks[1])
        assertEquals("After", spansText((blocks[2] as MdBlock.Paragraph).spans))
        assertEquals(MdBlock.Code("", null), parseMarkdown("```\n```")[0])
    }

    @Test fun unclosedCodeFenceWhileStreamingIsPlainText() {
        val blocks = parseMarkdown("Intro\n```python\nprint(**x**)\n")
        assertEquals(2, blocks.size)
        assertEquals(MdBlock.Paragraph(listOf(MdSpan("Intro"))), blocks[0])
        assertEquals(MdBlock.Plain("```python\nprint(**x**)"), blocks[1])
        assertTrue(blocks.none { it is MdBlock.Code })
        // Once the closing fence arrives it becomes a code block.
        assertEquals(MdBlock.Code("print(**x**)", "python"), parseMarkdown("Intro\n```python\nprint(**x**)\n```")[1])
    }

    @Test fun answerGrowingPieceByPieceNeverBreaks() {
        val full = "## Stacks\nA **stack** keeps the *last* item on top.\n\n- `push`\n- `pop`\n\n```\nstack.push(1)\n```\n---\n1. Done"
        // Every prefix of the answer parses, as it does while the answer streams in.
        for (end in 0..full.length) parseMarkdown(full.substring(0, end))
        assertEquals(MdBlock.Paragraph(listOf(MdSpan("A **sta"))), parseMarkdown("A **sta")[0])
        assertEquals(MdBlock.Paragraph(listOf(MdSpan("A "), MdSpan("stack", bold = true))), parseMarkdown("A **stack**")[0])
    }

    // ---- Markdown: inline ----

    @Test fun boldItalicAndCode() {
        assertEquals(listOf(MdSpan("Use "), MdSpan("bold", bold = true), MdSpan(", "), MdSpan("it", italic = true),
            MdSpan(", "), MdSpan("also", italic = true), MdSpan(", "), MdSpan("strong", bold = true), MdSpan(" and "),
            MdSpan("x*y", code = true)),
            parseInline("Use **bold**, *it*, _also_, __strong__ and `x*y`"))
    }

    @Test fun nestedStyles() {
        assertEquals(listOf(MdSpan("very ", bold = true), MdSpan("important", bold = true, italic = true)),
            parseInline("**very *important***").take(2))
        assertEquals(listOf(MdSpan("a ", italic = true), MdSpan("b", bold = true, italic = true), MdSpan(" c", italic = true)),
            parseInline("*a **b** c*"))
        assertEquals(listOf(MdSpan("Run "), MdSpan("make", bold = true, code = true)), parseInline("Run **`make`**"))
    }

    @Test fun unclosedMarkersStayPlain() {
        assertEquals(listOf(MdSpan("This is **bol")), parseInline("This is **bol"))
        assertEquals(listOf(MdSpan("half *ital")), parseInline("half *ital"))
        assertEquals(listOf(MdSpan("open `code")), parseInline("open `code"))
    }

    @Test fun ordinaryTextIsNotStyled() {
        assertEquals(listOf(MdSpan("snake_case_name and 2 * 3 * 4")), parseInline("snake_case_name and 2 * 3 * 4"))
        assertEquals(listOf(MdSpan("a ** b")), parseInline("a ** b"))
        assertEquals(listOf(MdSpan("*literal*")), parseInline("\\*literal\\*"))
    }

    // ---- Server-Sent Events ----

    private fun feedAll(parser: TutorSseParser, text: String): List<TutorStreamEvent> =
        text.split("\n").mapNotNull { parser.feed(it) }

    private val answerJson = """{"id":12,"role":"TUTOR","mode":"ASK","level":"DETAILED","text":"A stack is LIFO.","status":"COMPLETE","createdAt":"2026-11-30T10:00:05Z"}"""

    @Test fun parsesStartPieceDoneAndError() {
        val events = feedAll(TutorSseParser(), """
            event: start
            data: {"conversationId":7,"questionId":11}

            event: piece
            data: {"text":"A stack"}

            event: piece
            data: {"text":" is LIFO."}

            event: done
            data: $answerJson

            event: error
            data: {"code":"TUTOR_FAILED","message":"server words"}

        """.trimIndent())
        assertEquals(5, events.size)
        assertEquals(TutorStreamEvent.Start(7, 11), events[0])
        assertEquals(TutorStreamEvent.Piece("A stack"), events[1])
        assertEquals(TutorStreamEvent.Piece(" is LIFO."), events[2])
        val done = events[3] as TutorStreamEvent.Done
        assertEquals(12L, done.answer.id)
        assertEquals("COMPLETE", done.answer.status)
        assertEquals("A stack is LIFO.", done.answer.text)
        assertEquals(TutorStreamEvent.Failed("TUTOR_FAILED", null), events[4])
    }

    @Test fun errorCarriesTheSavedAnswer() {
        val failed = answerJson.replace("COMPLETE", "STOPPED")
        val event = feedAll(TutorSseParser(), "event: error\ndata: {\"code\":\"TUTOR_UNAVAILABLE\",\"answer\":$failed}\n\n")
            .single() as TutorStreamEvent.Failed
        assertEquals("TUTOR_UNAVAILABLE", event.code)
        assertEquals("STOPPED", event.answer?.status)
        assertEquals(12L, event.answer?.id)
    }

    @Test fun multiLineDataAndOddLinesAreSafe() {
        val parser = TutorSseParser()
        val events = feedAll(parser, listOf(
            ": keep-alive",
            "event: piece",
            "data: {\"text\":",
            "data: \"two lines\"}",
            "",
            "event:piece\r",
            "data:{\"text\":\"no space\\nnew line\"}\r",
            "\r",
            "event: piece",
            "data: not json",
            "",
            "event: mystery",
            "data: {\"text\":\"ignored\"}",
            "",
            "data: {\"text\":\"no event name\"}",
            "",
            "event: start",
            "data: {\"conversationId\":\"x\"}",
            "",
            "",
        ).joinToString("\n"))
        assertEquals(listOf(TutorStreamEvent.Piece("two lines"), TutorStreamEvent.Piece("no space\nnew line")), events)
    }

    @Test fun lastEventWithoutBlankLineIsKeptAtTheEnd() {
        val parser = TutorSseParser()
        assertNull(parser.feed("event: piece"))
        assertNull(parser.feed("data: {\"text\":\"end\"}"))
        assertEquals(TutorStreamEvent.Piece("end"), parser.finish())
        assertNull(parser.finish())
    }

    // ---- Streaming through the repository ----

    private fun body(request: okhttp3.Request) =
        request.body?.let { b -> okio.Buffer().also { b.writeTo(it) }.readUtf8() }.orEmpty()

    private fun repo(answer: (okhttp3.Request) -> Triple<Int, String, String>): TutorRepository {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val (status, type, text) = answer(chain.request())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(status)
                .message("Synthetic").body(text.toResponseBody(type.toMediaType())).build()
        }.build()
        val retrofit = Retrofit.Builder().baseUrl("https://example.invalid/").client(client)
            .addConverterFactory(GsonConverterFactory.create()).build()
        return TutorRepository(retrofit.create(TutorApi::class.java), client, "https://example.invalid/")
    }

    private fun json(status: Int, text: String) = Triple(status, "application/json", text)

    @Test fun askStreamsEventsAndSendsOnlyTheListedFields() = runBlocking {
        val seen = mutableListOf<String>()
        val stream = "event: start\ndata: {\"conversationId\":7,\"questionId\":11}\n\n" +
            "event: piece\ndata: {\"text\":\"Hi\"}\n\n" +
            "event: done\ndata: $answerJson\n\n" +
            "event: piece\ndata: {\"text\":\"after done\"}\n\n"
        val events = repo { request ->
            seen += "${request.method} ${request.url.encodedPath} ${request.header("Accept")} ${body(request)}"
            Triple(200, "text/event-stream", stream)
        }.ask("Bearer s", 7, "  What is a stack?\n", "EXPLAIN", "EXAM").toList()
        assertEquals(listOf("""POST /api/student/tutor/conversations/7/messages text/event-stream {"text":"What is a stack?","mode":"EXPLAIN","level":"EXAM"}"""), seen)
        assertEquals(3, events.size)
        assertEquals(TutorStreamEvent.Start(7, 11), events[0])
        assertEquals(TutorStreamEvent.Piece("Hi"), events[1])
        assertTrue(events[2] is TutorStreamEvent.Done)
    }

    @Test fun regenerateSendsNoBody() = runBlocking {
        val seen = mutableListOf<String>()
        val events = repo { request ->
            seen += "${request.method} ${request.url.encodedPath} [${body(request)}]"
            Triple(200, "text/event-stream", "event: error\ndata: {\"code\":\"TUTOR_FAILED\"}")
        }.regenerate("Bearer s", 9).toList()
        assertEquals(listOf("POST /api/student/tutor/conversations/9/regenerate []"), seen)
        assertEquals(listOf(TutorStreamEvent.Failed("TUTOR_FAILED", null)), events)
    }

    @Test fun refusedBeforeStreamingUsesOurWording() = runBlocking {
        val cases = listOf(429 to "TUTOR_BUSY", 503 to "TUTOR_QUEUE_FULL", 400 to "TUTOR_INVALID", 404 to "TUTOR_NOT_FOUND")
        for ((status, code) in cases) {
            val failure = try {
                repo { json(status, """{"code":"$code","message":"Server words that must not show"}""") }
                    .ask("Bearer s", 1, "Hi", "ASK", "DETAILED").toList()
                null
            } catch (e: TutorFailure) {
                e
            }
            assertNotNull(failure)
            assertEquals(status, failure!!.status)
            assertEquals(code, failure.code)
            assertEquals(tutorErrorMessage(status, code), failure.message)
            assertFalse(failure.message!!.contains("Server words"))
        }
    }

    // ---- JSON calls: routes, bodies and reading ----

    private val conversationJson = """{"id":7,"title":"Stacks","subjectId":3,"subjectCode":"CS201","subject":"Data Structures",
        "createdAt":"2026-11-30T10:00:00Z","updatedAt":"2026-11-30T10:01:00Z","preview":"A stack is LIFO."}"""
    private val noteJson = """{"id":5,"title":"Stacks","subjectId":3,"subjectCode":"CS201","subject":"Data Structures",
        "body":"## Stacks\n- LIFO","sourceMessageId":12,"createdAt":"2026-11-30T10:02:00Z","updatedAt":"2026-11-30T10:02:00Z","version":2}"""

    @Test fun requestBodiesCarryOnlyTheListedFields() = runBlocking {
        val calls = mutableListOf<String>()
        val repository = repo { request ->
            calls += "${request.method} ${request.url.encodedPath} ${body(request)}".trim()
            val path = request.url.encodedPath
            when {
                request.method == "DELETE" -> Triple(204, "application/json", "")
                path.endsWith("/conversations") && request.method == "POST" ->
                    json(201, """{"conversation":$conversationJson,"messages":[]}""")
                path.contains("/conversations/") -> json(200, conversationJson)
                else -> json(if (request.method == "POST") 201 else 200, noteJson)
            }
        }
        repository.createConversation("Bearer s", null)
        repository.createConversation("Bearer s", 3)
        repository.renameConversation("Bearer s", 7, "  Stack basics ")
        repository.deleteConversation("Bearer s", 7)
        repository.saveNote("Bearer s", 12)
        repository.saveNote("Bearer s", 12, " My stack note ")
        repository.renameNote("Bearer s", 5, " Stacks ", 2)
        repository.deleteNote("Bearer s", 5)
        assertEquals(listOf(
            "POST /api/student/tutor/conversations {}",
            """POST /api/student/tutor/conversations {"subjectId":3}""",
            """PUT /api/student/tutor/conversations/7 {"title":"Stack basics"}""",
            "DELETE /api/student/tutor/conversations/7",
            """POST /api/student/tutor/notes {"messageId":12}""",
            """POST /api/student/tutor/notes {"messageId":12,"title":"My stack note"}""",
            """PUT /api/student/tutor/notes/5 {"title":"Stacks","version":2}""",
            "DELETE /api/student/tutor/notes/5"), calls)
    }

    @Test fun readsStatusConversationsAndNotes() = runBlocking {
        val repository = repo { request ->
            when (request.url.encodedPath) {
                "/api/student/tutor/status" -> json(200, """{"available":false,"subjects":[{"id":3,"code":"CS201","name":"Data Structures"}]}""")
                "/api/student/tutor/conversations" -> json(200, "[$conversationJson]")
                "/api/student/tutor/conversations/7" -> json(200, """{"conversation":$conversationJson,"messages":[
                    {"id":11,"role":"STUDENT","mode":"EXPLAIN","level":"DETAILED","text":"Stacks","status":"COMPLETE","createdAt":"2026-11-30T10:00:00Z"},
                    $answerJson]}""")
                "/api/student/tutor/notes" -> json(200, "[$noteJson]")
                else -> json(404, """{"code":"TUTOR_NOT_FOUND"}""")
            }
        }
        val status = repository.status("Bearer s")
        assertFalse(status.available)
        assertEquals(listOf("CS201"), status.subjects!!.map { it.code })
        val list = repository.conversations("Bearer s")
        assertEquals("CS201", list.single().subjectCode)
        assertEquals("A stack is LIFO.", list.single().preview)
        val detail = repository.conversation("Bearer s", 7)
        assertEquals(listOf("STUDENT", "TUTOR"), detail.messages!!.map { it.role })
        assertEquals("EXPLAIN", detail.messages!!.first().mode)
        val note = repository.notes("Bearer s").single()
        assertEquals(12L, note.sourceMessageId)
        assertEquals(2, note.version)
        val missing = try { repository.note("Bearer s", 99); null } catch (e: TutorFailure) { e }
        assertEquals(404, missing?.status)
        assertEquals("That chat or note isn't available.", missing?.message)
    }

    // ---- Our own error wording ----

    @Test fun friendlyMessagesForEveryCode() {
        assertEquals("Check your question and try again.", tutorErrorMessage(400, "TUTOR_INVALID"))
        assertEquals("That chat or note isn't available.", tutorErrorMessage(404, "TUTOR_NOT_FOUND"))
        assertEquals("You've asked a lot of questions. Wait a little and try again.", tutorErrorMessage(429, "TUTOR_BUSY"))
        assertEquals("The tutor is busy with other students. Try again in a moment.", tutorErrorMessage(503, "TUTOR_QUEUE_FULL"))
        assertEquals("This changed since you opened it. Refresh and try again.", tutorErrorMessage(409, "TUTOR_STALE"))
        assertEquals("The tutor isn't available right now. Try again later.", tutorErrorMessage(0, "TUTOR_UNAVAILABLE"))
        assertEquals("Something went wrong. Try again.", tutorErrorMessage(0, "TUTOR_FAILED"))
    }

    @Test fun friendlyMessagesWithoutACode() {
        assertEquals("You've asked a lot of questions. Wait a little and try again.", tutorErrorMessage(429, null))
        assertEquals("The tutor is busy with other students. Try again in a moment.", tutorErrorMessage(503, null))
        assertEquals("Your session expired. Sign in again.", tutorErrorMessage(401, null))
        assertEquals("Something went wrong. Try again.", tutorErrorMessage(500, "SOMETHING_ELSE"))
        assertEquals("Could not reach CampusSphere. Check your connection and try again.", tutorErrorMessage(0, null))
    }

    // ---- Helpers ----

    @Test fun questionAndTitleChecks() {
        assertEquals("Write a question.", tutorTextProblem("   "))
        assertNull(tutorTextProblem(" What is a queue? "))
        assertNull(tutorTextProblem("x".repeat(2000)))
        assertEquals("A question can be at most 2000 characters.", tutorTextProblem("x".repeat(2001)))
        assertEquals("Enter a title.", tutorTitleProblem(" "))
        assertNull(tutorTitleProblem("Stacks"))
        assertNotNull(tutorTitleProblem("x".repeat(TUTOR_TITLE_MAX + 1)))
    }

    @Test fun placeholdersAndCaptions() {
        assertEquals("Ask a question", tutorPlaceholder("ASK"))
        assertEquals("Which topic should I explain?", tutorPlaceholder("EXPLAIN"))
        assertEquals("Which topic should I make notes on?", tutorPlaceholder("NOTES"))
        assertEquals("Explain a topic · Exam", tutorQuestionCaption("EXPLAIN", "EXAM"))
        assertEquals("Make notes · Simple", tutorQuestionCaption("NOTES", "SIMPLE"))
        assertEquals("Detailed", tutorQuestionCaption("ASK", "DETAILED"))
        assertNull(tutorQuestionCaption("ASK", null))
        assertEquals(listOf("SIMPLE", "DETAILED", "EXAM"), TUTOR_LEVELS.map { it.first })
    }

    @Test fun examplesComeFromTheSubjectNameOnly() {
        val examples = tutorExamples("Data Structures")
        assertTrue(examples.size in 3..4)
        assertTrue(examples.all { it.text.contains("Data Structures") })
        assertEquals("Explain the first unit of Data Structures simply", examples.first().text)
        assertTrue(examples.all { it.mode in setOf("ASK", "EXPLAIN", "NOTES") && it.level in setOf("SIMPLE", "DETAILED", "EXAM") })
        assertEquals(tutorExamples(null), tutorExamples("  "))
        assertTrue(tutorExamples(null).size in 3..4)
    }

    private fun message(id: Long, role: String, status: String = "COMPLETE", text: String = "Text $id") =
        TutorMessage(id, role, "ASK", "DETAILED", text, status, "2026-11-30T10:00:00Z")

    @Test fun writeAgainOnlyOnTheLastTutorAnswer() {
        val q = message(1, "STUDENT")
        val a = message(2, "TUTOR")
        val q2 = message(3, "STUDENT")
        val a2 = message(4, "TUTOR", status = "FAILED", text = "")
        assertFalse(canWriteAgain(listOf(q, a, q2, a2), a))
        assertTrue(canWriteAgain(listOf(q, a, q2, a2), a2))
        assertFalse(canWriteAgain(listOf(q, a, q2), q2))
        assertFalse(canWriteAgain(emptyList(), a))
    }

    @Test fun onlyUsableAnswersCanBeSaved() {
        assertTrue(canSaveNote(message(2, "TUTOR")))
        assertTrue(canSaveNote(message(2, "TUTOR", status = "STOPPED")))
        assertFalse(canSaveNote(message(2, "TUTOR", status = "FAILED")))
        assertFalse(canSaveNote(message(2, "TUTOR", text = "  ")))
        assertFalse(canSaveNote(message(1, "STUDENT")))
    }

    @Test fun oldAnswerIsHiddenWhileWrittenAgain() {
        val list = listOf(message(1, "STUDENT"), message(2, "TUTOR"))
        assertEquals(list, visibleMessages(list, null))
        assertEquals(listOf(message(1, "STUDENT")), visibleMessages(list, 2))
    }

    @Test fun relativeTimes() {
        val now = Instant.parse("2026-11-30T15:00:00Z")
        val utc = ZoneOffset.UTC
        assertEquals("Just now", tutorRelativeTime("2026-11-30T14:59:30Z", now, utc))
        assertEquals("Just now", tutorRelativeTime("2026-11-30T15:00:20Z", now, utc))
        assertEquals("5 min ago", tutorRelativeTime("2026-11-30T14:55:00Z", now, utc))
        assertEquals("30 min ago", tutorRelativeTime("2026-11-30T16:30:00+02:00", now, utc))
        assertEquals("1 h ago", tutorRelativeTime("2026-11-30T14:00:00", now, utc))
        assertEquals("3 h ago", tutorRelativeTime("2026-11-30T12:00:00Z", now, utc))
        assertEquals("Yesterday", tutorRelativeTime("2026-11-29T20:00:00Z", now, utc))
        assertEquals("Mon 2 Nov", tutorRelativeTime("2026-11-02T10:00:00Z", now, utc))
        assertEquals("25 Dec 2025", tutorRelativeTime("2025-12-25T10:00:00Z", now, utc))
        assertEquals("", tutorRelativeTime(null, now, utc))
        assertEquals("", tutorRelativeTime("not a time", now, utc))
    }

    @Test fun subjectLabels() {
        assertEquals("CS201 · Data Structures", tutorSubjectLabel("CS201", "Data Structures"))
        assertEquals("CS201", tutorSubjectLabel("CS201", null))
        assertEquals("General", tutorSubjectLabel(null, " "))
    }

    @Test fun tablesBecomeRowsAndCells() {
        val text = "Books:\n\n| Book ID (Primary Key) | Title |\n| :--- | :--- |\n| 101 | **Harry Potter** |\n| 102 | The Hobbit |\n\nDone."
        val blocks = parseMarkdown(text)
        val table = blocks.filterIsInstance<MdBlock.Table>().single()
        assertEquals(listOf("Book ID (Primary Key)", "Title"), table.header.map { cell -> cell.joinToString("") { it.text } })
        assertEquals(2, table.rows.size)
        assertEquals("Harry Potter", table.rows[0][1].single().text)
        assertTrue("bold inside a cell", table.rows[0][1].single().bold)
        assertTrue(blocks.last() is MdBlock.Paragraph)
        assertEquals(listOf("a", "b", ""), tableCells("| a | b | |"))
    }

    @Test fun previewsDropFormattingMarks() {
        assertEquals("What is a Primary Key? Imagine you have a classroom where each has an ID_number.",
            plainPreview("## What is a Primary Key?\n\nImagine you have a **classroom** where *each* has an `ID_number`."))
        assertEquals("Book ID Title 101 Harry Potter", plainPreview("| Book ID | Title |\n| :--- | :--- |\n| 101 | _Harry Potter_ |"))
    }

    @Test fun aTableStillArrivingStaysPlainUntilItsDividerLine() {
        val partial = parseMarkdown("| Book ID | Title |")
        assertTrue(partial.none { it is MdBlock.Table })
        val withDivider = parseMarkdown("| Book ID | Title |\n|---|---|")
        assertEquals(0, withDivider.filterIsInstance<MdBlock.Table>().single().rows.size)
    }
}
