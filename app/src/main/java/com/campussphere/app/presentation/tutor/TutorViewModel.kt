package com.campussphere.app.presentation.tutor

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.campussphere.app.data.remote.api.*
import com.campussphere.app.data.repository.TutorFailure
import com.campussphere.app.data.repository.TutorRepository
import com.campussphere.app.data.repository.TutorStreamEvent
import com.campussphere.app.data.repository.tutorErrorMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

// ---- Pure helpers (unit tested) ----

const val TUTOR_MAX_CHARS = 2000
const val TUTOR_TITLE_MAX = 120
const val TUTOR_CAUTION = "AI can make mistakes. Check with your notes or teacher."
const val TUTOR_INTRO = "Ask a question about your subjects, get a topic explained step by step, or make revision notes " +
    "you can save to My notes."

/** Levels in the order the chips show them: server value to label. */
val TUTOR_LEVELS = listOf("SIMPLE" to "Simple", "DETAILED" to "Detailed", "EXAM" to "Exam")

/** Why a question can't be sent yet, or null when it can. */
fun tutorTextProblem(text: String): String? {
    val t = text.trim()
    return when {
        t.isEmpty() -> "Write a question."
        t.length > TUTOR_MAX_CHARS -> "A question can be at most $TUTOR_MAX_CHARS characters."
        else -> null
    }
}

/** Why a chat or note title can't be saved, or null when it can. */
fun tutorTitleProblem(title: String): String? {
    val t = title.trim()
    return when {
        t.isEmpty() -> "Enter a title."
        t.length > TUTOR_TITLE_MAX -> "A title can be at most $TUTOR_TITLE_MAX characters."
        else -> null
    }
}

fun tutorPlaceholder(mode: String): String = when (mode) {
    "EXPLAIN" -> "Which topic should I explain?"
    "NOTES" -> "Which topic should I make notes on?"
    else -> "Ask a question"
}

/** The small line under a student's question: "Explain a topic · Exam", just "Detailed" for a plain question, null when unknown. */
fun tutorQuestionCaption(mode: String, level: String?): String? {
    val modeText = when (mode) {
        "EXPLAIN" -> "Explain a topic"
        "NOTES" -> "Make notes"
        else -> null
    }
    val levelText = TUTOR_LEVELS.firstOrNull { it.first == level }?.second
    return listOfNotNull(modeText, levelText).joinToString(" · ").ifEmpty { null }
}

/** One example question for an empty chat: what it says and how it is sent. */
data class TutorExample(val text: String, val mode: String, val level: String)

/** Example questions built only from the subject's name (or general study questions for a general chat). */
fun tutorExamples(subjectName: String?): List<TutorExample> {
    val name = subjectName?.trim()?.takeIf { it.isNotEmpty() }
    return if (name != null) listOf(
        TutorExample("Explain the first unit of $name simply", "ASK", "SIMPLE"),
        TutorExample("What are the most important topics in $name?", "ASK", "DETAILED"),
        TutorExample("$name revision notes", "NOTES", "DETAILED"),
        TutorExample("Give me practice exam questions on $name", "ASK", "EXAM"),
    ) else listOf(
        TutorExample("How should I plan my revision for exams?", "ASK", "DETAILED"),
        TutorExample("How do I write a good long-answer exam question?", "ASK", "EXAM"),
        TutorExample("How can I take better notes in class?", "ASK", "SIMPLE"),
    )
}

/** "Write again" is offered only on the last message, and only when it is a tutor answer. */
fun canWriteAgain(messages: List<TutorMessage>, message: TutorMessage): Boolean {
    val last = messages.lastOrNull() ?: return false
    return last.id == message.id && last.role == "TUTOR"
}

/** A tutor answer can be saved to My notes unless it failed or has no text. */
fun canSaveNote(message: TutorMessage): Boolean =
    message.role == "TUTOR" && message.status != "FAILED" && message.text.isNotBlank()

private fun parseInstant(iso: String?, zone: ZoneId): Instant? {
    val t = iso?.trim().orEmpty()
    if (t.isEmpty()) return null
    return runCatching { OffsetDateTime.parse(t).toInstant() }.getOrNull()
        ?: runCatching { Instant.parse(t) }.getOrNull()
        ?: runCatching { LocalDateTime.parse(t).atZone(zone).toInstant() }.getOrNull()
}

private val DAY_MONTH = DateTimeFormatter.ofPattern("EEE d MMM", Locale.UK)
private val DAY_MONTH_YEAR = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.UK)

/** "Just now", "5 min ago", "3 h ago" (today), "Yesterday", "Mon 30 Nov" (this year) or "30 Nov 2025"; empty when unreadable. */
fun tutorRelativeTime(iso: String?, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): String {
    val at = parseInstant(iso, zone) ?: return ""
    val seconds = Duration.between(at, now).seconds
    val day = at.atZone(zone).toLocalDate()
    val today = now.atZone(zone).toLocalDate()
    return when {
        seconds < 60 -> "Just now"
        seconds < 3600 && day == today -> "${seconds / 60} min ago"
        day == today -> "${seconds / 3600} h ago"
        day == today.minusDays(1) -> "Yesterday"
        day.year == today.year -> at.atZone(zone).format(DAY_MONTH)
        else -> at.atZone(zone).format(DAY_MONTH_YEAR)
    }
}

/** "CS101 · Data Structures", or "General" for a chat or note without a subject. */
fun tutorSubjectLabel(code: String?, name: String?): String =
    listOfNotNull(code?.takeIf { it.isNotBlank() }, name?.takeIf { it.isNotBlank() }).joinToString(" · ").ifEmpty { "General" }

// ---- State ----

/** A page of the tutor's back stack. */
sealed class TutorPage(val key: String) {
    data object Home : TutorPage("home")
    data class Chat(val id: Long) : TutorPage("chat-$id")
    data object Notes : TutorPage("notes")
    data class Note(val id: Long) : TutorPage("note-$id")
}

/** A request from the study planner: open a chat for the subject and ask the tutor to explain [topic]. */
data class TutorExplain(val subjectId: Long, val topic: String)

/**
 * The AI tutor. Every chat, answer and note comes from the server; while an answer streams, the growing text is shown
 * and then replaced by the saved answer when the conversation is reloaded.
 */
class TutorViewModel(
    private val repo: TutorRepository,
    private val auth: () -> String,
    private val lost: (Int) -> Unit,
) : ViewModel() {
    var stack by mutableStateOf<List<TutorPage>>(listOf(TutorPage.Home)); private set
    val page: TutorPage get() = stack.last()

    var status by mutableStateOf<TutorStatus?>(null); private set
    var conversations by mutableStateOf<List<TutorConversation>?>(null); private set
    var chat by mutableStateOf<TutorConversationDetail?>(null); private set
    var notes by mutableStateOf<List<TutorNote>?>(null); private set
    var note by mutableStateOf<TutorNote?>(null); private set
    /** Answers saved to My notes (from the notes' source messages and from this visit). */
    var savedAnswers by mutableStateOf<Set<Long>>(emptySet()); private set
    var savingAnswer by mutableStateOf<Long?>(null); private set

    var loading by mutableStateOf(false); private set
    /** A change (new chat, rename, delete) is running. */
    var busy by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    var notice by mutableStateOf<String?>(null); private set
    private var retry: (() -> Unit)? = null
    val canRetry: Boolean get() = retry != null

    // ---- Asking ----
    var draft by mutableStateOf("")
    var mode by mutableStateOf("ASK")
    var level by mutableStateOf("DETAILED")
    /** True from sending until the saved answer is reloaded. */
    var streaming by mutableStateOf(false); private set
    var stopping by mutableStateOf(false); private set
    /** Which chat the answer is being written for. */
    var streamFor by mutableStateOf<Long?>(null); private set
    /** The answer so far, growing piece by piece. */
    var streamText by mutableStateOf(""); private set
    /** The question being sent, shown until the conversation is reloaded. */
    var pendingQuestion by mutableStateOf<TutorMessage?>(null); private set
    /** While writing an answer again, the old last answer is hidden. */
    var replacing by mutableStateOf<Long?>(null); private set
    private var streamJob: Job? = null
    /** Goes up when the list should jump to the newest message. */
    var scrollToEnd by mutableIntStateOf(0); private set
    /** Goes up as the answer grows (the list follows it if the student is at the bottom). */
    var grew by mutableIntStateOf(0); private set

    private var opened = false
    private var explainStarted = false

    /** False only when the server said the local AI model isn't running (unknown counts as available). */
    val available: Boolean get() = status?.available != false

    /** A question (or "Write again") can be sent now. */
    val canAsk: Boolean get() = !streaming && available && chat != null

    val canSend: Boolean get() = canAsk && tutorTextProblem(draft) == null

    /** Called once when the tutor opens. With a planner request, the chat for it is opened instead of the list. */
    fun open(explain: TutorExplain?) {
        if (opened) return
        opened = true
        if (explain != null) startExplain(explain) else {
            loadStatus()
            loadConversations()
        }
        loadSavedAnswers()
    }

    fun loadStatus() {
        viewModelScope.launch {
            try {
                status = repo.status(auth())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!authLost(e) && page == TutorPage.Home) showError(e) { loadStatus(); loadConversations() }
            }
        }
    }

    fun loadConversations() {
        loading = true
        viewModelScope.launch {
            try {
                conversations = repo.conversations(auth())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!authLost(e)) showError(e) { loadConversations() }
            } finally {
                loading = false
            }
        }
    }

    private fun loadSavedAnswers() {
        viewModelScope.launch {
            try {
                val list = repo.notes(auth())
                notes = list
                savedAnswers = savedAnswers + list.mapNotNull { it.sourceMessageId }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                authLost(e)
            }
        }
    }

    // ---- Navigation ----

    private fun push(p: TutorPage) {
        clearMessages()
        stack = stack + p
    }

    /** Back to the previous tutor page; false when this is the first page (then the tutor closes). */
    fun back(): Boolean {
        if (stack.size <= 1) return false
        clearMessages()
        val leaving = page
        stack = stack.dropLast(1)
        when (page) {
            TutorPage.Home -> if (leaving is TutorPage.Chat) viewModelScope.launch { quietConversations() }
            TutorPage.Notes -> loadNotes()
            else -> {}
        }
        return true
    }

    private fun clearMessages() { error = null; retry = null; notice = null }

    // ---- Chats ----

    fun openChat(id: Long) {
        if (chat?.conversation?.id != id) chat = null
        push(TutorPage.Chat(id))
        loadChat(id)
    }

    fun loadChat(id: Long) {
        loading = true
        viewModelScope.launch {
            try {
                val detail = repo.conversation(auth(), id)
                if ((page as? TutorPage.Chat)?.id == id && !(streaming && streamFor == id)) {
                    chat = detail
                    scrollToEnd += 1
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!authLost(e)) showError(e) { loadChat(id) }
            } finally {
                loading = false
            }
        }
    }

    /** New chat: a subject chat, or a general one when [subjectId] is null. Opens it straight away. */
    fun newChat(subjectId: Long?) {
        if (busy) return
        busy = true
        clearMessages()
        viewModelScope.launch {
            try {
                val detail = repo.createConversation(auth(), subjectId)
                chat = detail
                mode = "ASK"; draft = ""
                push(TutorPage.Chat(detail.conversation.id))
                scrollToEnd += 1
                quietConversations()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!authLost(e)) showError(e) { newChat(subjectId) }
            } finally {
                busy = false
            }
        }
    }

    fun renameChat(c: TutorConversation, title: String) {
        if (busy || tutorTitleProblem(title) != null) return
        busy = true
        clearMessages()
        viewModelScope.launch {
            try {
                val updated = repo.renameConversation(auth(), c.id, title)
                conversations = conversations?.map { if (it.id == updated.id) updated else it }
                chat?.let { if (it.conversation.id == updated.id) chat = it.copy(conversation = updated) }
                notice = "Chat renamed."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!authLost(e)) showError(e) { renameChat(c, title) }
            } finally {
                busy = false
            }
        }
    }

    fun deleteChat(c: TutorConversation) {
        if (busy) return
        busy = true
        clearMessages()
        viewModelScope.launch {
            try {
                repo.deleteConversation(auth(), c.id)
                conversations = conversations?.filter { it.id != c.id }
                if (chat?.conversation?.id == c.id) chat = null
                notice = "Chat deleted."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!authLost(e)) showError(e) { deleteChat(c) }
            } finally {
                busy = false
            }
        }
    }

    /** Refreshes the chat list without showing errors (titles and previews change after each answer). */
    private suspend fun quietConversations() {
        try {
            conversations = repo.conversations(auth())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            authLost(e)
        }
    }

    // ---- Asking and streaming ----

    /** Sends a question in the open chat (the typed one by default). The typed text stays until the question is saved. */
    fun send(text: String = draft, sendMode: String = mode, sendLevel: String = level) {
        val c = chat?.conversation ?: return
        val t = text.trim()
        if (streaming || tutorTextProblem(t) != null) return
        clearMessages()
        val question = TutorMessage(-1, "STUDENT", sendMode, sendLevel, t, "COMPLETE", Instant.now().toString())
        runStream(c.id, question, replacingId = null) { repo.ask(auth(), c.id, t, sendMode, sendLevel) }
    }

    /** "Write again" (and Retry on a failed answer): the last answer is written again. */
    fun writeAgain() {
        val detail = chat ?: return
        val last = detail.messages.orEmpty().lastOrNull() ?: return
        if (streaming || last.role != "TUTOR") return
        clearMessages()
        runStream(detail.conversation.id, null, replacingId = last.id) { repo.regenerate(auth(), detail.conversation.id) }
    }

    private fun runStream(conversationId: Long, question: TutorMessage?, replacingId: Long?,
                          events: () -> Flow<TutorStreamEvent>) {
        streaming = true; stopping = false
        streamFor = conversationId
        streamText = ""
        pendingQuestion = question
        replacing = replacingId
        scrollToEnd += 1
        streamJob = viewModelScope.launch {
            try {
                events().collect { event ->
                    when (event) {
                        is TutorStreamEvent.Start -> {
                            // The question is saved: the typed text can go, and the quick mode goes back to a plain question.
                            if (question != null && draft.trim() == question.text) draft = ""
                            if (question != null) mode = "ASK"
                        }
                        is TutorStreamEvent.Piece -> {
                            streamText += event.text
                            grew += 1
                        }
                        is TutorStreamEvent.Done -> {
                            if (status?.available == false) status = status?.copy(available = true)
                        }
                        is TutorStreamEvent.Failed -> {
                            val code = event.code ?: "TUTOR_FAILED"
                            if (code == "TUTOR_UNAVAILABLE") status = (status ?: TutorStatus(false, null)).copy(available = false)
                            error = tutorErrorMessage(0, code)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (authLost(e)) {
                    finishStream(conversationId, stopped = false, reload = false)
                    return@launch
                }
                if ((e as? TutorFailure)?.code == "TUTOR_UNAVAILABLE") status = (status ?: TutorStatus(false, null)).copy(available = false)
                error = (e as? TutorFailure)?.message ?: tutorErrorMessage(0, null)
            }
            finishStream(conversationId, stopped = false)
        }
    }

    /** Stops the answer: cancels the HTTP call; the server keeps what was written, marked Stopped. */
    fun stop() {
        val job = streamJob ?: return
        val id = streamFor ?: return
        if (stopping) return
        stopping = true
        job.cancel()
        viewModelScope.launch {
            job.join()
            // Give the server a moment to save what was written before reloading.
            delay(700)
            finishStream(id, stopped = true)
        }
    }

    /** After the answer ends (done, error or stopped): reloads the chat so it shows the saved messages. */
    private suspend fun finishStream(id: Long, stopped: Boolean, reload: Boolean = true) {
        try {
            if (reload && (page as? TutorPage.Chat)?.id == id) {
                var detail = repo.conversation(auth(), id)
                if (stopped && detail.messages.orEmpty().lastOrNull()?.role != "TUTOR" && streamText.isNotEmpty()) {
                    delay(1500)
                    detail = repo.conversation(auth(), id)
                }
                if ((page as? TutorPage.Chat)?.id == id) chat = detail
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!authLost(e) && error == null) showError(e) { loadChat(id) }
        } finally {
            streaming = false; stopping = false
            streamFor = null; streamText = ""
            pendingQuestion = null; replacing = null
            streamJob = null
            scrollToEnd += 1
        }
        if (reload) quietConversations()
    }

    // ---- Planner link ----

    private fun startExplain(explain: TutorExplain) {
        if (explainStarted) return
        explainStarted = true
        busy = true
        viewModelScope.launch {
            try {
                val known = try {
                    repo.status(auth())
                } catch (e: CancellationException) {
                    throw e
                } catch (e: TutorFailure) {
                    if (e.status == 401 || e.status == 403) throw e
                    null
                }
                status = known
                val detail = repo.createConversation(auth(), explain.subjectId)
                chat = detail
                level = "DETAILED"
                // The chat is the first page, so Back from it closes the tutor (back to the planner).
                stack = listOf(TutorPage.Chat(detail.conversation.id))
                scrollToEnd += 1
                if (known?.available == false) {
                    // Nothing can be asked now: keep the request ready to send when the tutor is back.
                    mode = "EXPLAIN"
                    draft = explain.topic.take(TUTOR_MAX_CHARS)
                } else send(explain.topic.take(TUTOR_MAX_CHARS), "EXPLAIN", "DETAILED")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!authLost(e)) {
                    loadStatus()
                    showError(e) { explainStarted = false; startExplain(explain) }
                }
            } finally {
                busy = false
            }
        }
    }

    // ---- Notes ----

    fun openNotes() {
        push(TutorPage.Notes)
        loadNotes()
    }

    fun loadNotes() {
        loading = true
        viewModelScope.launch {
            try {
                val list = repo.notes(auth())
                notes = list
                savedAnswers = savedAnswers + list.mapNotNull { it.sourceMessageId }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!authLost(e)) showError(e) { loadNotes() }
            } finally {
                loading = false
            }
        }
    }

    fun openNote(n: TutorNote) {
        note = n
        push(TutorPage.Note(n.id))
        loadNote(n.id)
    }

    fun loadNote(id: Long) {
        loading = true
        viewModelScope.launch {
            try {
                val fresh = repo.note(auth(), id)
                if ((page as? TutorPage.Note)?.id == id) note = fresh
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!authLost(e)) showError(e) { loadNote(id) }
            } finally {
                loading = false
            }
        }
    }

    /** Saves a tutor answer to My notes. */
    fun saveAnswer(m: TutorMessage) {
        if (savingAnswer != null || m.id in savedAnswers || !canSaveNote(m)) return
        savingAnswer = m.id
        clearMessages()
        viewModelScope.launch {
            try {
                val saved = repo.saveNote(auth(), m.id)
                savedAnswers = savedAnswers + m.id
                notes = notes?.let { listOf(saved) + it.filter { n -> n.id != saved.id } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!authLost(e)) showError(e) { saveAnswer(m) }
            } finally {
                savingAnswer = null
            }
        }
    }

    fun renameNote(n: TutorNote, title: String) {
        if (busy || tutorTitleProblem(title) != null) return
        busy = true
        clearMessages()
        viewModelScope.launch {
            try {
                val updated = repo.renameNote(auth(), n.id, title, n.version)
                note = updated
                notes = notes?.map { if (it.id == updated.id) updated else it }
                notice = "Note renamed."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!authLost(e)) {
                    if ((e as? TutorFailure)?.code == "TUTOR_STALE") {
                        // Show the latest copy so the student can try again on it.
                        error = e.message; retry = null
                        try {
                            note = repo.note(auth(), n.id)
                        } catch (c: CancellationException) {
                            throw c
                        } catch (ignored: Exception) {
                            // The error above already says to refresh.
                        }
                    } else showError(e) { renameNote(n, title) }
                }
            } finally {
                busy = false
            }
        }
    }

    fun deleteNote(n: TutorNote) {
        if (busy) return
        busy = true
        clearMessages()
        viewModelScope.launch {
            try {
                repo.deleteNote(auth(), n.id)
                notes = notes?.filter { it.id != n.id }
                n.sourceMessageId?.let { savedAnswers = savedAnswers - it }
                if ((page as? TutorPage.Note)?.id == n.id) {
                    stack = stack.dropLast(1)
                    note = null
                }
                notice = "Note deleted."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!authLost(e)) showError(e) { deleteNote(n) }
            } finally {
                busy = false
            }
        }
    }

    // ---- Errors ----

    fun retryLast() {
        val again = retry ?: return
        retry = null
        error = null
        again()
    }

    fun dismissError() { error = null; retry = null }

    /** Re-checks whether the tutor is available (from the "not available" banner). */
    fun recheck() = loadStatus()

    private fun showError(e: Exception, again: (() -> Unit)?) {
        error = (e as? TutorFailure)?.message ?: tutorErrorMessage(0, null)
        retry = again
    }

    /** A refused session signs the student out (401) or refreshes the account (403). */
    private fun authLost(e: Exception): Boolean {
        val status = (e as? TutorFailure)?.status ?: return false
        if (status == 401 || status == 403) {
            lost(status)
            return true
        }
        return false
    }
}

/** Hides the old last answer while it is being written again. */
fun visibleMessages(messages: List<TutorMessage>, replacing: Long?): List<TutorMessage> =
    if (replacing == null) messages else messages.filter { it.id != replacing }
