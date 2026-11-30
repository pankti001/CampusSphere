package com.campussphere.app.data.remote.api

import retrofit2.Response
import retrofit2.http.*

/*
 * The AI Personal Tutor (api/student/tutor). The JSON calls are here; the two answers that stream (a new question
 * and "Write again") are read with OkHttp in TutorRepository, because they arrive as Server-Sent Events.
 */

data class TutorSubject(val id: Long, val code: String, val name: String)

/** [available] is false while the local AI model isn't running; chats and notes can still be read. */
data class TutorStatus(val available: Boolean, val subjects: List<TutorSubject>?)

data class TutorConversation(val id: Long, val title: String, val subjectId: Long?, val subjectCode: String?,
                             val subject: String?, val createdAt: String, val updatedAt: String, val preview: String?)

/** role STUDENT or TUTOR; mode ASK, EXPLAIN or NOTES; level SIMPLE, DETAILED, EXAM or null; status COMPLETE, STOPPED or FAILED. */
data class TutorMessage(val id: Long, val role: String, val mode: String, val level: String?, val text: String,
                        val status: String, val createdAt: String)

data class TutorConversationDetail(val conversation: TutorConversation, val messages: List<TutorMessage>?)

/** body is Markdown. [version] goes back with a rename so an older copy can't overwrite a newer one. */
data class TutorNote(val id: Long, val title: String, val subjectId: Long?, val subjectCode: String?, val subject: String?,
                     val body: String, val sourceMessageId: Long?, val createdAt: String, val updatedAt: String, val version: Int)

/** A new chat: subjectId is left out (null is not sent) for a general chat. */
data class TutorNewConversation(val subjectId: Long? = null)

data class TutorTitle(val title: String)

/** Saves a tutor answer to My notes; title is left out to let the server choose one. */
data class TutorNoteInput(val messageId: Long, val title: String? = null)

data class TutorNoteRename(val title: String, val version: Int)

/** The body of a streamed question: text (1–2000 characters), mode and level. */
data class TutorAsk(val text: String, val mode: String, val level: String)

interface TutorApi {
    @GET("api/student/tutor/status")
    suspend fun status(@Header("Authorization") auth: String): Response<TutorStatus>

    @GET("api/student/tutor/conversations")
    suspend fun conversations(@Header("Authorization") auth: String): Response<List<TutorConversation>>

    @POST("api/student/tutor/conversations")
    suspend fun createConversation(@Header("Authorization") auth: String,
                                   @Body input: TutorNewConversation): Response<TutorConversationDetail>

    @GET("api/student/tutor/conversations/{id}")
    suspend fun conversation(@Header("Authorization") auth: String, @Path("id") id: Long): Response<TutorConversationDetail>

    @PUT("api/student/tutor/conversations/{id}")
    suspend fun renameConversation(@Header("Authorization") auth: String, @Path("id") id: Long,
                                   @Body input: TutorTitle): Response<TutorConversation>

    @DELETE("api/student/tutor/conversations/{id}")
    suspend fun deleteConversation(@Header("Authorization") auth: String, @Path("id") id: Long): Response<Unit>

    @GET("api/student/tutor/notes")
    suspend fun notes(@Header("Authorization") auth: String): Response<List<TutorNote>>

    @POST("api/student/tutor/notes")
    suspend fun createNote(@Header("Authorization") auth: String, @Body input: TutorNoteInput): Response<TutorNote>

    @GET("api/student/tutor/notes/{id}")
    suspend fun note(@Header("Authorization") auth: String, @Path("id") id: Long): Response<TutorNote>

    @PUT("api/student/tutor/notes/{id}")
    suspend fun renameNote(@Header("Authorization") auth: String, @Path("id") id: Long,
                           @Body input: TutorNoteRename): Response<TutorNote>

    @DELETE("api/student/tutor/notes/{id}")
    suspend fun deleteNote(@Header("Authorization") auth: String, @Path("id") id: Long): Response<Unit>
}
