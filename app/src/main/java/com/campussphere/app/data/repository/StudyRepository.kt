package com.campussphere.app.data.repository

import com.campussphere.app.data.remote.api.*
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import retrofit2.Response
import java.io.IOException

/**
 * A failed study planner request. [status] is the HTTP status (0 for network problems); [code] is the server's error
 * code (for example STUDY_OUTSIDE_HOURS) so the screen can react to it. The message is always our own wording.
 */
class StudyFailure(val status: Int, message: String, val code: String? = null) : Exception(message)

/** Friendly message for a server error code. The server's own text is never shown. */
fun studyErrorMessage(status: Int, code: String?): String = when (code) {
    "STUDY_NOT_FOUND" -> "This study session or subject is no longer available."
    "STUDY_INVALID" -> "Check the study details and try again."
    "STUDY_NOT_ENROLLED" -> "You're not enrolled in a class yet. Ask your college to enroll you."
    "STUDY_SETUP_REQUIRED" -> "Finish setting up your study planner first."
    "STUDY_CONFLICT" -> "That time clashes with a class or another study session."
    "STUDY_OUTSIDE_HOURS" -> "That time is outside your study hours or after your semester ends."
    "STUDY_STALE" -> "This changed since you opened it. The latest version is loaded, so check it and try again."
    "STUDY_STATE_CONFLICT" -> "This can't be done in its current state. Refresh and try again."
    else -> when (status) {
        401 -> "Your session expired. Sign in again."
        403 -> "You do not have permission for this."
        404 -> "This is no longer available."
        in 500..599 -> "CampusSphere could not complete the request. Try again shortly."
        else -> "Request failed. Check your connection and try again."
    }
}

class StudyRepository(private val api: StudyApi) {
    suspend fun profile(auth: String) = call { api.profile(auth) }
    suspend fun savePreferences(auth: String, input: StudyPreferencesInput) = call { api.savePreferences(auth, input) }
    suspend fun day(auth: String, date: String?) = call { api.day(auth, date) }
    suspend fun week(auth: String, date: String?) = call { api.week(auth, date) }
    suspend fun progress(auth: String) = call { api.progress(auth) }

    /** The preview before saving; changes nothing on the server. [editing] is the session being edited, if any. */
    suspend fun check(auth: String, input: StudySessionInput, editing: Long?) = call { api.check(auth, editing, input) }
    suspend fun session(auth: String, id: Long) = call { api.session(auth, id) }

    /** A new session never carries a version. */
    suspend fun create(auth: String, input: StudySessionInput) = call { api.create(auth, input.copy(version = null)) }
    suspend fun update(auth: String, id: Long, input: StudySessionInput) = call { api.update(auth, id, input) }
    suspend fun delete(auth: String, id: Long) { call { api.delete(auth, id) } }

    /** actualMinutes is only sent when completing. */
    suspend fun changeStatus(auth: String, id: Long, action: String, actualMinutes: Int? = null) =
        call { api.status(auth, id, StudyStatusChange(action, actualMinutes.takeIf { action == "COMPLETE" })) }

    private suspend fun <T> call(block: suspend () -> Response<T>): T {
        val response = try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: StudyFailure) {
            throw e
        } catch (e: IOException) {
            throw StudyFailure(0, studyErrorMessage(0, null))
        }
        if (response.isSuccessful) {
            @Suppress("UNCHECKED_CAST")
            return (response.body() ?: Unit) as T
        }
        val code = runCatching {
            JsonParser.parseString(response.errorBody()?.string().orEmpty()).asJsonObject["code"]?.asString
        }.getOrNull()
        throw StudyFailure(response.code(), studyErrorMessage(response.code(), code), code)
    }
}
