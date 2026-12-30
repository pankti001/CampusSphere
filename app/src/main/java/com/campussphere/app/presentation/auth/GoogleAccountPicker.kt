package com.campussphere.app.presentation.auth

import android.content.Context
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.campussphere.app.BuildConfig
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException

/** What came back from Google's own account chooser. */
sealed interface GooglePick {
    data class Chosen(val idToken: String) : GooglePick
    data object Cancelled : GooglePick
    data class Failed(val message: String) : GooglePick
}

/**
 * Opens Google's account chooser. Google shows it and checks the person; the app never sees a Google password. It only
 * gets an ID token, which the CampusSphere server then checks with Google's public keys.
 */
object GoogleAccountPicker {
    /** False when the app was built without a Google client ID; the button is hidden then. */
    val available: Boolean get() = BuildConfig.GOOGLE_WEB_CLIENT_ID.isNotBlank()

    suspend fun pick(activity: Context): GooglePick = try {
        val request = GetCredentialRequest.Builder()
            .addCredentialOption(GetSignInWithGoogleOption.Builder(BuildConfig.GOOGLE_WEB_CLIENT_ID).build())
            .build()
        val credential = CredentialManager.create(activity).getCredential(activity, request).credential
        if (credential is CustomCredential && credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
            GooglePick.Chosen(GoogleIdTokenCredential.createFrom(credential.data).idToken)
        } else FAILED
    } catch (_: GetCredentialCancellationException) {
        GooglePick.Cancelled
    } catch (_: NoCredentialException) {
        GooglePick.Failed("No Google account was found. Add one in the phone's settings and try again.")
    } catch (_: GetCredentialException) {
        FAILED
    } catch (_: GoogleIdTokenParsingException) {
        FAILED
    }

    private val FAILED = GooglePick.Failed("Google sign-in didn't work. Check your internet and try again.")
}
