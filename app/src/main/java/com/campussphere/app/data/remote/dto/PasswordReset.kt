package com.campussphere.app.data.remote.dto

import com.google.gson.annotations.SerializedName

/** Body of POST api/auth/password/forgot. The server rejects unknown fields, so this is exactly what it expects. */
data class PasswordResetCodeRequest(
    @SerializedName("email") val email: String
)

/** Body of POST api/auth/password/reset. The server rejects unknown fields, so this is exactly what it expects. */
data class PasswordResetRequest(
    @SerializedName("email") val email: String,
    @SerializedName("code") val code: String,
    @SerializedName("newPassword") val newPassword: String
) {
    // Keeps the code and password out of any accidental log line.
    override fun toString() = "PasswordResetRequest(email=$email)"
}

/** The plain `{"message": "..."}` answer the password endpoints send on success. */
data class ServerMessage(
    @SerializedName("message") val message: String?
)
