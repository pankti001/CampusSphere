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
    "STUDY_PLAN_CHANGED" -> "Your plan changed since this suggestion was made. Make a new suggestion."
    "STUDY_PLAN_USED" -> "This suggestion was already used, discarded or has expired. Make a new one."
    "STUDY_ACTION_USED" -> "This was already confirmed, cancelled or has expired. Ask again to get a new one."
    "STUDY_ASSISTANT_BUSY" -> "You've sent a lot of messages. Wait a little and try again."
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

    // ---- Phase 2 ----

    suspend fun home(auth: String) = call { api.home(auth) }

    /** A suggestion only; nothing is saved until it is accepted. examId goes only with REVISION, from only with WEEK. */
    suspend fun makePlan(auth: String, kind: String, examId: Long? = null, from: String? = null) =
        call { api.makePlan(auth, StudyPlanRequest(kind, examId.takeIf { kind == "REVISION" }, from.takeIf { kind == "WEEK" })) }
    suspend fun plans(auth: String) = call { api.plans(auth) }
    suspend fun plan(auth: String, id: Long) = call { api.plan(auth, id) }

    /** Accepts the ticked items; null accepts them all. */
    suspend fun acceptPlan(auth: String, id: Long, itemNos: List<Int>?) =
        call { api.acceptPlan(auth, id, StudyPlanAccept(itemNos?.distinct()?.sorted())) }
    suspend fun discardPlan(auth: String, id: Long) = call { api.discardPlan(auth, id) }

    suspend fun subjects(auth: String) = call { api.subjects(auth) }
    suspend fun subject(auth: String, id: Long) = call { api.subject(auth, id) }
    suspend fun addTopic(auth: String, subjectId: Long, title: String) =
        call { api.addTopic(auth, StudyTopicInput(subjectId = subjectId, title = title.trim())) }
    suspend fun renameTopic(auth: String, id: Long, title: String, version: Int) =
        call { api.renameTopic(auth, id, StudyTopicInput(title = title.trim(), version = version)) }
    suspend fun deleteTopic(auth: String, id: Long) = call { api.deleteTopic(auth, id) }

    /** Syllabus units are marked through the syllabus path, the student's own topics through their id. */
    suspend fun markTopic(auth: String, topic: StudyTopic, done: Boolean): StudySubjectTopics {
        val version = topic.syllabusVersionId
        val unit = topic.unitNumber
        val id = topic.id
        return when {
            topic.source == "SYLLABUS" && version != null && unit != null ->
                call { api.unitDone(auth, version, unit, StudyDone(done)) }
            id != null -> call { api.topicDone(auth, id, StudyDone(done)) }
            else -> throw StudyFailure(404, studyErrorMessage(404, "STUDY_NOT_FOUND"), "STUDY_NOT_FOUND")
        }
    }

    suspend fun goals(auth: String) = call { api.goals(auth) }
    suspend fun createGoal(auth: String, input: StudyGoalInput) = call { api.createGoal(auth, input.copy(version = null)) }
    suspend fun updateGoal(auth: String, id: Long, input: StudyGoalInput) = call { api.updateGoal(auth, id, input) }
    suspend fun markGoal(auth: String, id: Long, done: Boolean) = call { api.goalDone(auth, id, StudyDone(done)) }
    suspend fun deleteGoal(auth: String, id: Long) { call { api.deleteGoal(auth, id) } }

    suspend fun exams(auth: String) = call { api.exams(auth) }
    suspend fun createExam(auth: String, input: StudyExamInput) = call { api.createExam(auth, input.copy(version = null)) }
    suspend fun updateExam(auth: String, id: Long, input: StudyExamInput) = call { api.updateExam(auth, id, input) }
    suspend fun deleteExam(auth: String, id: Long) { call { api.deleteExam(auth, id) } }

    suspend fun notices(auth: String) = call { api.notices(auth) }
    suspend fun readNotice(auth: String, id: Long) { call { api.readNotice(auth, id) } }
    suspend fun readAllNotices(auth: String) { call { api.readAllNotices(auth) } }

    // ---- Phase 3: study assistant ----

    suspend fun assistant(auth: String) = call { api.assistant(auth) }

    /** Sends only the trimmed text; returns the new messages (the student's and the reply). */
    suspend fun assistantSend(auth: String, text: String) = call { api.assistantSend(auth, StudyAssistantText(text.trim())) }

    /** The only way a proposed change is made: the student confirmed its card. */
    suspend fun assistantConfirm(auth: String, token: String) = call { api.assistantConfirm(auth, token) }
    suspend fun assistantCancel(auth: String, token: String) = call { api.assistantCancel(auth, token) }
    suspend fun assistantClear(auth: String) { call { api.assistantClear(auth) } }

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
