package com.campussphere.app.data.repository

import com.campussphere.app.data.remote.api.*
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import retrofit2.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

/** A failed tutor request. [status] is the HTTP status (0 for network problems); the message is always our own wording. */
class TutorFailure(val status: Int, val code: String?, message: String) : Exception(message)

const val TUTOR_UNAVAILABLE_TEXT = "The tutor isn't available right now. Try again later."

/** Friendly message for a tutor error code or HTTP status. The server's own text is never shown. */
fun tutorErrorMessage(status: Int, code: String?): String = when (code) {
    "TUTOR_INVALID" -> "Check your question and try again."
    "TUTOR_NOT_FOUND" -> "That chat or note isn't available."
    "TUTOR_BUSY" -> "You've asked a lot of questions. Wait a little and try again."
    "TUTOR_QUEUE_FULL" -> "The tutor is busy with other students. Try again in a moment."
    "TUTOR_STALE" -> "This changed since you opened it. Refresh and try again."
    "TUTOR_UNAVAILABLE" -> TUTOR_UNAVAILABLE_TEXT
    "TUTOR_FAILED" -> "Something went wrong. Try again."
    else -> when (status) {
        400 -> "Check your question and try again."
        401 -> "Your session expired. Sign in again."
        403 -> "The AI tutor is only for students of a college."
        404 -> "That chat or note isn't available."
        409 -> "This changed since you opened it. Refresh and try again."
        429 -> "You've asked a lot of questions. Wait a little and try again."
        503 -> "The tutor is busy with other students. Try again in a moment."
        in 500..599 -> "Something went wrong. Try again."
        else -> "Could not reach CampusSphere. Check your connection and try again."
    }
}

/** One event of a streamed answer. */
sealed interface TutorStreamEvent {
    /** The question is saved. */
    data class Start(val conversationId: Long, val questionId: Long) : TutorStreamEvent
    /** More of the answer: append it to what is shown. */
    data class Piece(val text: String) : TutorStreamEvent
    /** The saved answer (COMPLETE or STOPPED). */
    data class Done(val answer: TutorMessage) : TutorStreamEvent
    /** The answer could not be written; the saved partial or failed answer may be in [answer]. */
    data class Failed(val code: String?, val answer: TutorMessage?) : TutorStreamEvent
}

/**
 * Reads the tutor's Server-Sent Events line by line and returns an event when a blank line ends one. Several `data:`
 * lines are joined with a line break, as the SSE format says. Unknown events and unreadable data are skipped.
 */
class TutorSseParser {
    private var name: String? = null
    private val data = StringBuilder()
    private var hasData = false
    private val gson = Gson()

    fun feed(raw: String): TutorStreamEvent? {
        val line = raw.removeSuffix("\r")
        if (line.isEmpty()) return dispatch()
        when {
            line.startsWith(":") -> Unit
            line.startsWith("event:") -> name = field(line, "event:").trim()
            line.startsWith("data:") -> {
                if (hasData) data.append('\n')
                data.append(field(line, "data:"))
                hasData = true
            }
        }
        return null
    }

    /** Call when the stream ends: returns an event that wasn't followed by a blank line. */
    fun finish(): TutorStreamEvent? = dispatch()

    /** The value after the field name, without the single optional space the format allows. */
    private fun field(line: String, prefix: String): String = line.removePrefix(prefix).removePrefix(" ")

    private fun dispatch(): TutorStreamEvent? {
        val type = name
        val text = data.toString()
        val any = hasData
        name = null
        data.setLength(0)
        hasData = false
        if (!any || type == null) return null
        return runCatching { parse(type, text) }.getOrNull()
    }

    private fun parse(type: String, text: String): TutorStreamEvent? {
        val json = JsonParser.parseString(text)
        if (!json.isJsonObject) return null
        val o = json.asJsonObject
        return when (type) {
            "start" -> TutorStreamEvent.Start(o.long("conversationId") ?: return null, o.long("questionId") ?: return null)
            "piece" -> TutorStreamEvent.Piece(o.string("text") ?: return null)
            "done" -> gson.fromJson(o, TutorMessage::class.java)?.takeIf { it.id > 0 }?.let { TutorStreamEvent.Done(it) }
            "error" -> TutorStreamEvent.Failed(o.string("code"),
                o.get("answer")?.takeIf { it.isJsonObject }?.let { gson.fromJson(it, TutorMessage::class.java) })
            else -> null
        }
    }

    private fun JsonObject.string(key: String): String? = get(key)?.takeIf { it.isJsonPrimitive }?.asString
    private fun JsonObject.long(key: String): Long? = get(key)?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asLong }.getOrNull() }
}

class TutorRepository(private val api: TutorApi, streamClient: OkHttpClient? = null, private val baseUrl: String = "") {
    /** Answers can take 10–60 s (longer for the first one after the computer restarts), so reads wait up to 5 minutes. */
    private val answerClient: OkHttpClient? = streamClient?.newBuilder()?.readTimeout(5, TimeUnit.MINUTES)?.build()
    private val gson = Gson()

    suspend fun status(auth: String) = call { api.status(auth) }
    suspend fun conversations(auth: String) = call { api.conversations(auth) }

    /** A subject chat, or a general one when [subjectId] is null (then no subjectId is sent). */
    suspend fun createConversation(auth: String, subjectId: Long?) = call { api.createConversation(auth, TutorNewConversation(subjectId)) }
    suspend fun conversation(auth: String, id: Long) = call { api.conversation(auth, id) }
    suspend fun renameConversation(auth: String, id: Long, title: String) = call { api.renameConversation(auth, id, TutorTitle(title.trim())) }
    suspend fun deleteConversation(auth: String, id: Long) { call { api.deleteConversation(auth, id) } }

    suspend fun notes(auth: String) = call { api.notes(auth) }
    suspend fun saveNote(auth: String, messageId: Long, title: String? = null) =
        call { api.createNote(auth, TutorNoteInput(messageId, title?.trim()?.ifEmpty { null })) }
    suspend fun note(auth: String, id: Long) = call { api.note(auth, id) }
    suspend fun renameNote(auth: String, id: Long, title: String, version: Int) =
        call { api.renameNote(auth, id, TutorNoteRename(title.trim(), version)) }
    suspend fun deleteNote(auth: String, id: Long) { call { api.deleteNote(auth, id) } }

    /** Asks a question; the answer streams back. Cancelling the collector cancels the HTTP call (the server keeps what was written as STOPPED). */
    fun ask(auth: String, conversationId: Long, text: String, mode: String, level: String): Flow<TutorStreamEvent> =
        stream(auth, "conversations/$conversationId/messages", gson.toJson(TutorAsk(text.trim(), mode, level)))

    /** Writes the last answer again (only when the chat ends with a tutor answer). */
    fun regenerate(auth: String, conversationId: Long): Flow<TutorStreamEvent> =
        stream(auth, "conversations/$conversationId/regenerate", null)

    private fun stream(auth: String, path: String, json: String?): Flow<TutorStreamEvent> = flow {
        val client = answerClient ?: throw TutorFailure(0, null, tutorErrorMessage(0, null))
        val body = json?.toRequestBody("application/json; charset=utf-8".toMediaType()) ?: ByteArray(0).toRequestBody(null)
        val call = client.newCall(Request.Builder().url(baseUrl + "api/student/tutor/" + path)
            .header("Authorization", auth).header("Accept", "text/event-stream").post(body).build())
        coroutineScope {
            // Stop (or leaving the tutor) cancels the collector; this cancels the HTTP call at once, which ends the blocking read.
            val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
                try { awaitCancellation() } finally { call.cancel() }
            }
            try {
                call.execute().use { response ->
                    if (!response.isSuccessful) {
                        val code = runCatching {
                            JsonParser.parseString(response.body?.string().orEmpty()).asJsonObject["code"]?.asString
                        }.getOrNull()
                        throw TutorFailure(response.code, code, tutorErrorMessage(response.code, code))
                    }
                    val source = response.body?.source() ?: throw IOException("No stream")
                    val parser = TutorSseParser()
                    var finished = false
                    while (!finished) {
                        val line = source.readUtf8Line()
                        val event = if (line == null) parser.finish() else parser.feed(line)
                        if (event != null) {
                            emit(event)
                            if (event is TutorStreamEvent.Done || event is TutorStreamEvent.Failed) finished = true
                        }
                        if (line == null) finished = true
                    }
                }
            } catch (e: IOException) {
                ensureActive()
                throw TutorFailure(0, null, tutorErrorMessage(0, null))
            } finally {
                watcher.cancel()
            }
        }
    }.flowOn(Dispatchers.IO)

    private suspend fun <T> call(block: suspend () -> Response<T>): T {
        val response = try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: TutorFailure) {
            throw e
        } catch (e: IOException) {
            throw TutorFailure(0, null, tutorErrorMessage(0, null))
        }
        if (response.isSuccessful) {
            @Suppress("UNCHECKED_CAST")
            return (response.body() ?: Unit) as T
        }
        val code = runCatching {
            JsonParser.parseString(response.errorBody()?.string().orEmpty()).asJsonObject["code"]?.asString
        }.getOrNull()
        throw TutorFailure(response.code(), code, tutorErrorMessage(response.code(), code))
    }
}
