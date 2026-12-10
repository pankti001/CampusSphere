package com.campussphere.app.data.remote.api

import com.campussphere.app.data.remote.dto.QuickSetupRequest
import com.campussphere.app.data.remote.dto.QuickSetupResult
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.Header
import retrofit2.http.POST

interface QuickSetupApi {
    @POST("api/college/quick-setup")
    suspend fun create(@Header("Authorization") authorization: String,
                       @Body input: QuickSetupRequest): Response<QuickSetupResult>
}
