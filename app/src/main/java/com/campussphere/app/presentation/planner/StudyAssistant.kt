package com.campussphere.app.presentation.planner

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.campussphere.app.data.remote.api.StudyAssistantMessage
import com.campussphere.app.data.repository.StudyFailure
import com.campussphere.app.data.repository.StudyRepository
import com.campussphere.app.data.repository.studyErrorMessage
import com.campussphere.app.ui.brand.Tone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

// ---- Study assistant pure helpers (unit tested) ----

const val ASSISTANT_MAX_CHARS = 500

const val ASSISTANT_INTRO = "Ask me to add, move or cancel study sessions, plan your week, move missed sessions or plan " +
    "revision for an exam. I only change things after you confirm."

const val ASSISTANT_LOCAL_CAPTION = "Understood with the local AI model"

/** Why a message can't be sent yet, or null when it can. */
fun assistantTextProblem(text: String): String? {
    val t = text.trim()
    return when {
        t.isEmpty() -> "Write a message."
        t.length > ASSISTANT_MAX_CHARS -> "A message can be at most $ASSISTANT_MAX_CHARS characters."
        else -> null
    }
}

/** The card title: the first non-empty line of the summary. */
fun actionCardTitle(summary: String): String =
    summary.lines().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()

/** Everything under the title, line breaks kept. */
fun actionCardBody(summary: String): String {
    val lines = summary.lines()
    val first = lines.indexOfFirst { it.isNotBlank() }
    if (first < 0) return ""
    return lines.drop(first + 1).joinToString("\n") { it.trimEnd() }.trim('\n', ' ')
}

fun actionStatusLabel(status: String): String = when (status) {
    "PENDING" -> "Waiting for your OK"
    "CONFIRMED" -> "Confirmed"
    "CANCELLED" -> "Cancelled"
    "EXPIRED" -> "Expired"
    "FAILED" -> "Didn't work"
    else -> status.lowercase(Locale.UK).replaceFirstChar { it.titlecase(Locale.UK) }
}

fun actionStatusTone(status: String): Tone = when (status) {
    "PENDING" -> Tone.Warning
    "CONFIRMED" -> Tone.Positive
    "FAILED" -> Tone.Danger
    else -> Tone.Neutral
}

/** The small caption under an assistant message read by the local AI model; null otherwise. */
fun understoodCaption(understoodBy: String?): String? = if (understoodBy == "LOCAL") ASSISTANT_LOCAL_CAPTION else null

private val CLOCK = DateTimeFormatter.ofPattern("HH:mm", Locale.UK)

/** A server time as "HH:mm" in the phone's time zone; empty when it can't be read. */
fun assistantTime(iso: String?, zone: ZoneId = ZoneId.systemDefault()): String =
    parseStamp(iso, zone)?.atZone(zone)?.format(CLOCK).orEmpty()

/** "Expires at 18:00" today, "Expires Tomorrow at 09:30" / "Expires Wed 2 Dec at 09:30" otherwise; null when unknown. */
fun actionExpiresText(iso: String?, zone: ZoneId = ZoneId.systemDefault(), today: LocalDate = LocalDate.now(zone)): String? {
    val local = parseStamp(iso, zone)?.atZone(zone) ?: return null
    val date = local.toLocalDate()
    return if (date == today) "Expires at ${local.format(CLOCK)}"
    else "Expires ${studyDateLabel(date, today)} at ${local.format(CLOCK)}"
}

/** Adds the new messages after the old ones, skipping any already shown. */
fun appendMessages(old: List<StudyAssistantMessage>, new: List<StudyAssistantMessage>): List<StudyAssistantMessage> {
    val seen = old.map { it.id }.toHashSet()
    return old + new.filter { seen.add(it.id) }
}

/** One line of the chat list: a day header or a message. */
sealed class AssistantRow {
    abstract val key: String

    data class Day(override val key: String, val label: String) : AssistantRow()
    data class Message(override val key: String, val message: StudyAssistantMessage) : AssistantRow()
}

/** Messages in server order with a "Today" / "Yesterday" / "Tue 1 Dec" header wherever the day changes. */
fun assistantRows(messages: List<StudyAssistantMessage>, zone: ZoneId = ZoneId.systemDefault(),
                  today: LocalDate = LocalDate.now(zone)): List<AssistantRow> {
    var lastDay: LocalDate? = null
    return buildList {
        messages.distinctBy { it.id }.forEach { m ->
            val day = parseStamp(m.createdAt, zone)?.atZone(zone)?.toLocalDate()
            if (day != null && day != lastDay) {
                add(AssistantRow.Day("day-$day-${m.id}", studyDateLabel(day, today)))
                lastDay = day
            }
            add(AssistantRow.Message("msg-${m.id}", m))
        }
    }
}

// ---- State ----

/**
 * The study assistant chat. Every message comes from the server. The assistant itself never changes anything: a
 * proposed change is a card, and only [confirm] (the student tapping Confirm) makes it.
 *
 * Created by [StudyPlannerViewModel] with its scope, so a request keeps running when the student leaves the page.
 */
class StudyAssistantState(
    private val repo: StudyRepository,
    private val auth: () -> String,
    private val scope: CoroutineScope,
    private val lost: (Int) -> Unit,
    private val setupRequired: () -> Unit,
    private val plannerChanged: () -> Unit,
) {
    var messages by mutableStateOf<List<StudyAssistantMessage>>(emptyList()); private set
    var suggestions by mutableStateOf<List<String>>(emptyList()); private set
    var localModel by mutableStateOf(false); private set
    var loaded by mutableStateOf(false); private set
    var loading by mutableStateOf(false); private set
    /** True while a message is on its way (the local model can take a while). */
    var sending by mutableStateOf(false); private set
    /** The card whose Confirm or Cancel is running. */
    var acting by mutableStateOf<String?>(null); private set
    var clearing by mutableStateOf(false); private set
    var draft by mutableStateOf("")
    var error by mutableStateOf<String?>(null); private set
    /** Whether the error banner offers Retry. */
    val canRetry: Boolean get() = retry != null
    private var retry: (() -> Unit)? = null
    /** Goes up whenever messages are loaded or appended, so the page scrolls to the newest one. */
    var appended by mutableIntStateOf(0); private set

    /** True while any request that changes the conversation runs; Send, Confirm, Cancel and Clear wait for it. */
    val busy: Boolean get() = sending || acting != null || clearing

    val canSend: Boolean get() = !busy && assistantTextProblem(draft) == null

    /**
     * Called when the page opens: shows what is known and reloads the conversation (not while a request runs, so a
     * reply still on its way is never replaced by an older copy).
     */
    fun open() {
        if (!loading && !busy) load()
    }

    fun load() {
        loading = true
        error = null; retry = null
        scope.launch {
            try {
                reloadNow()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(e) { load() }
            } finally {
                loading = false
            }
        }
    }

    private suspend fun reloadNow() {
        val c = repo.assistant(auth())
        messages = c.messages.orEmpty()
        suggestions = c.suggestions.orEmpty().filter { it.isNotBlank() }
        localModel = c.localModel
        loaded = true
        appended += 1
    }

    /** Sends [text] (the typed message, a suggestion or a choice). The typed text stays until the reply arrives. */
    fun send(text: String = draft) {
        val t = text.trim()
        if (busy || assistantTextProblem(t) != null) return
        sending = true
        error = null; retry = null
        scope.launch {
            try {
                val new = repo.assistantSend(auth(), t)
                messages = appendMessages(messages, new)
                if (draft.trim() == t) draft = ""
                appended += 1
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(e) { send(t) }
            } finally {
                sending = false
            }
        }
    }

    /** The student confirmed a card: the only way the assistant's proposal changes anything. */
    fun confirm(token: String) = act(token, changed = true) { repo.assistantConfirm(auth(), token) }

    fun cancel(token: String) = act(token, changed = false) { repo.assistantCancel(auth(), token) }

    private fun act(token: String, changed: Boolean, call: suspend () -> List<StudyAssistantMessage>) {
        if (busy) return
        acting = token
        error = null; retry = null
        scope.launch {
            try {
                val new = call()
                messages = appendMessages(messages, new)
                appended += 1
                if (changed) plannerChanged()
                // The earlier card now shows its new status.
                quietReload()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is StudyFailure && e.code == "STUDY_ACTION_USED") {
                    error = e.message
                    quietReload()
                } else fail(e) { load() }
            } finally {
                acting = null
            }
        }
    }

    /** Clears the conversation; anything waiting for the student's OK is cancelled by the server. */
    fun clear() {
        if (busy) return
        clearing = true
        error = null; retry = null
        scope.launch {
            try {
                repo.assistantClear(auth())
                messages = emptyList()
                quietReload()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(e) { clear() }
            } finally {
                clearing = false
            }
        }
    }

    fun retryLast() {
        val again = retry ?: return
        retry = null
        again()
    }

    fun dismissError() { error = null; retry = null }

    private suspend fun quietReload() {
        try {
            reloadNow()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is StudyFailure && (e.status == 401 || e.status == 403)) lost(e.status)
        }
    }

    private fun fail(e: Exception, again: () -> Unit) {
        val failure = e as? StudyFailure
        if (failure != null && (failure.status == 401 || failure.status == 403)) {
            lost(failure.status)
            return
        }
        if (failure?.code == "STUDY_SETUP_REQUIRED" || failure?.code == "STUDY_NOT_ENROLLED") setupRequired()
        error = failure?.message ?: studyErrorMessage(0, null)
        retry = again
    }
}
