package com.campussphere.app.data.remote.dto

/** A fresh sign-in token from POST /api/auth/renew. */
data class RenewedToken(val token: String?)
