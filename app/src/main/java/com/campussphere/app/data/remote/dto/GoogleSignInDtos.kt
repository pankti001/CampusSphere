package com.campussphere.app.data.remote.dto

import com.google.gson.annotations.SerializedName

data class GoogleSignInRequest(@SerializedName("idToken") val idToken: String)

data class GoogleRegisterRequest(
    @SerializedName("idToken") val idToken: String,
    @SerializedName("role") val role: String,
    @SerializedName("phone") val phone: String,
    @SerializedName("collegeCode") val collegeCode: String? = null
)

/** [token] is null when no CampusSphere account uses this Google email yet. */
data class GoogleSignInResponse(
    @SerializedName("token") val token: String?,
    @SerializedName("fullName") val fullName: String?,
    @SerializedName("email") val email: String?
)
