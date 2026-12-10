package com.campussphere.app.data.repository

import com.campussphere.app.data.remote.api.QuickSetupApi
import com.campussphere.app.data.remote.dto.QuickSetupRequest
import com.campussphere.app.data.remote.dto.QuickSetupResult
import java.io.IOException

class QuickSetupRepository(private val api: QuickSetupApi) {
    suspend fun create(authorization: String, input: QuickSetupRequest): QuickSetupResult {
        val response = api.create(authorization, input)
        if (response.isSuccessful) return response.body() ?: throw IOException("CampusSphere returned no setup data.")
        val errorCode = runCatching {
            com.google.gson.JsonParser.parseString(response.errorBody()?.string().orEmpty()).asJsonObject["code"]?.asString
        }.getOrNull()
        throw AcademicCatalogFailure(response.code(), quickSetupMessage(response.code(), errorCode))
    }
}

/** What went wrong, in words the admin can act on. */
internal fun quickSetupMessage(status: Int, errorCode: String?): String = when (errorCode) {
    "DEPARTMENT_INACTIVE" -> "This department is inactive. Reactivate it first (Departments → Edit → Reactivate)."
    "PROGRAM_CODE_CONFLICT" -> "Another department already has a course with that code. Change the course code, or clear it to get a new one."
    "DEPARTMENT_CODE_CONFLICT", "DIVISION_CONFLICT", "SUBJECT_CONFLICT" ->
        "A code you typed is already used by something with a different name. Change that code, or clear it to get a new one."
    else -> when (status) {
        400 -> "Check the names and codes, the academic year (for example 2026-2027) and the semester (1 to 99)."
        401 -> "Your session expired. Sign in again."
        403 -> "Your account can no longer set up departments."
        503 -> "CampusSphere is temporarily unavailable. Try again."
        else -> "CampusSphere could not save the setup. Nothing was saved; try again."
    }
}
