package com.campussphere.app.presentation.auth.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.campussphere.app.data.local.SessionStore
import com.campussphere.app.data.remote.dto.LoginRequest
import com.campussphere.app.data.remote.dto.CollegeAdminInvitationAcceptance
import com.campussphere.app.data.remote.dto.GoogleRegisterRequest
import com.campussphere.app.data.remote.dto.RegisterRequest
import com.campussphere.app.data.repository.AuthError
import com.campussphere.app.data.repository.AuthFailure
import com.campussphere.app.data.repository.AuthRepository
import com.campussphere.app.data.repository.AuthorizedAccount
import com.campussphere.app.data.repository.GoogleResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.IOException
import java.security.GeneralSecurityException

enum class AuthRoute { RESTORING, ONBOARDING, LOGIN, REGISTER, ACCEPT_INVITATION, FORGOT_PASSWORD, GOOGLE_PROFILE, ACCOUNT, RETRY_SESSION, CLEAR_SESSION }

/** What a background account check on resume should do. */
internal sealed interface SilentRefresh {
    data class Update(val account: AuthorizedAccount) : SilentRefresh
    data object SignOut : SilentRefresh
    data object Keep : SilentRefresh
}

/** Success updates the account, an expired login signs out, anything else keeps the current screen. */
internal fun silentRefreshOutcome(result: Result<AuthorizedAccount>): SilentRefresh {
    result.getOrNull()?.let { return SilentRefresh.Update(it) }
    val error = (result.exceptionOrNull() as? AuthFailure)?.error
    return if (error == AuthError.INVALID_AUTHENTICATION) SilentRefresh.SignOut else SilentRefresh.Keep
}

/**
 * The sign-in this app process uses now. Every window shares it, so when one window signs out (or signs in as
 * someone else), any other window still holding the old sign-in notices it when it comes back to the front.
 * With "Remember me" off nothing is saved on the phone, so this in-memory value is the only shared record.
 */
class ActiveSession {
    @Volatile var token: String? = null
    /** The token that [token] replaced when a remembered sign-in was renewed, so other windows can follow it. */
    @Volatile var renewedFrom: String? = null

    companion object {
        val shared = ActiveSession()
    }
}

/** True when a window still shows an account whose sign-in the app no longer uses. */
internal fun isStaleWindow(windowToken: String?, activeToken: String?): Boolean =
    windowToken != null && windowToken != activeToken

/** A window still holding the token that was just renewed moves to the new one instead of signing out. */
internal fun followRenewal(windowToken: String?, renewedFrom: String?, activeToken: String?): String? =
    if (windowToken != null && windowToken == renewedFrom && activeToken != null) activeToken else windowToken

/** How often an open app renews a remembered sign-in when it comes back to the screen. */
internal const val RENEW_EVERY_MILLIS = 12L * 60 * 60 * 1000

data class AuthUiState(
    val route: AuthRoute = AuthRoute.RESTORING,
    val isLoading: Boolean = false,
    val account: AuthorizedAccount? = null,
    val error: AuthError? = null,
    val registrationComplete: Boolean = false,
    val invitationAccepted: Boolean = false,
    /** Email to fill in on the sign-in screen, for example after a password reset. */
    val loginEmail: String = "",
    /** A one-off message from the server to show on the sign-in screen. */
    val notice: String? = null,
    /** Someone who came in with Google for the first time and still has to choose Student or Faculty. */
    val newGooglePerson: GoogleResult.NewPerson? = null
)

class AuthViewModel(
    private val authRepository: AuthRepository,
    private val sessionStore: SessionStore,
    private val activeSession: ActiveSession = ActiveSession.shared
) : ViewModel() {
    private val _uiState = MutableStateFlow(AuthUiState())
    val uiState = _uiState.asStateFlow()
    private var token: String? = null
    private var silentCheck: Job? = null
    /** True when this sign-in is saved on the phone ("Remember me"), so it is renewed to last until Sign out. */
    private var remembered = false
    private var lastRenewedAt = 0L
    private var rememberNewGooglePerson = true

    init {
        restore()
    }

    fun showLogin() = goTo(AuthRoute.LOGIN)
    fun showRegister() = goTo(AuthRoute.REGISTER)
    fun showInvitationAcceptance() = goTo(AuthRoute.ACCEPT_INVITATION)
    fun showForgotPassword() = goTo(AuthRoute.FORGOT_PASSWORD)

    /** The reset flow finished: back to sign-in with the email filled in and the server's message shown. */
    fun passwordChanged(email: String, message: String) {
        val state = _uiState.value
        if (state.route != AuthRoute.FORGOT_PASSWORD || state.isLoading) return
        _uiState.value = AuthUiState(route = AuthRoute.LOGIN, loginEmail = email, notice = message)
    }

    fun acceptInvitation(input: CollegeAdminInvitationAcceptance) {
        if (_uiState.value.route != AuthRoute.ACCEPT_INVITATION) return
        perform {
            authRepository.acceptCollegeInvitation(input).getOrThrow()
            _uiState.value = AuthUiState(route = AuthRoute.LOGIN, invitationAccepted = true)
        }
    }

    fun clearNotice() {
        _uiState.value = _uiState.value.copy(error = null, registrationComplete = false, invitationAccepted = false, notice = null)
    }

    fun register(request: RegisterRequest) {
        if (_uiState.value.route != AuthRoute.REGISTER) return
        perform {
            authRepository.register(request).getOrThrow()
            _uiState.value = AuthUiState(route = AuthRoute.LOGIN, registrationComplete = true)
        }
    }

    fun login(request: LoginRequest, rememberMe: Boolean) {
        if (_uiState.value.route != AuthRoute.LOGIN) return
        perform {
            startSession(authRepository.login(request).getOrThrow(), rememberMe)
        }
    }

    /** Continue with Google: signs in, or opens the short form when this Google email has no account yet. */
    fun googleSignIn(idToken: String, rememberMe: Boolean) {
        if (_uiState.value.route != AuthRoute.LOGIN) return
        perform {
            when (val result = authRepository.google(idToken).getOrThrow()) {
                is GoogleResult.SignedIn -> startSession(result.token, rememberMe)
                is GoogleResult.NewPerson -> {
                    rememberNewGooglePerson = rememberMe
                    _uiState.value = AuthUiState(route = AuthRoute.GOOGLE_PROFILE, newGooglePerson = result)
                }
            }
        }
    }

    fun googleRegister(role: String, phone: String, collegeCode: String?) {
        val person = _uiState.value.newGooglePerson ?: return
        perform {
            val result = authRepository.googleRegister(GoogleRegisterRequest(person.idToken, role, phone, collegeCode))
            if (result.isFailure && result.error() == AuthError.INVALID_AUTHENTICATION) {
                // Google's token lasts about an hour. If the form stayed open longer, choose the account again.
                _uiState.value = AuthUiState(route = AuthRoute.LOGIN,
                    notice = "Your Google sign-in timed out. Tap Continue with Google again.")
            } else startSession(result.getOrThrow(), rememberNewGooglePerson)
        }
    }

    private suspend fun startSession(newToken: String, rememberMe: Boolean) {
        if (rememberMe) sessionStore.save(newToken)
        remembered = rememberMe
        lastRenewedAt = System.currentTimeMillis()
        token = newToken
        activeSession.token = newToken
        activeSession.renewedFrom = null
        checkStatus(newToken)
    }

    /**
     * Runs when the app returns to the foreground (for example after a file picker, a viewer or an app switch).
     * The account is re-checked in the background while the current screen stays open, so forms, uploads and
     * unsaved attendance marks are kept. Only an expired login signs the user out; a changed account updates
     * the dashboard; a network problem is ignored here and shown by the open screen when it next calls the server.
     */
    fun refreshIfSignedIn() {
        val state = _uiState.value
        token = followRenewal(token, activeSession.renewedFrom, activeSession.token)
        val current = token
        if (state.route == AuthRoute.ACCOUNT && !state.isLoading && isStaleWindow(current, activeSession.token)) {
            // Another window signed out or signed in as someone else: this window must not keep showing the old
            // account. It goes to sign-in without touching the saved session, which belongs to the other sign-in.
            token = null
            _uiState.value = AuthUiState(route = AuthRoute.LOGIN)
            return
        }
        if (state.route != AuthRoute.ACCOUNT || state.isLoading || current == null || silentCheck?.isActive == true) return
        if (System.currentTimeMillis() - lastRenewedAt > RENEW_EVERY_MILLIS) renewSaved(current)
        silentCheck = viewModelScope.launch {
            val outcome = try {
                silentRefreshOutcome(authRepository.account(current))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                SilentRefresh.Keep
            }
            val now = _uiState.value
            if (token != current || now.route != AuthRoute.ACCOUNT || now.isLoading) return@launch
            when (outcome) {
                is SilentRefresh.Update -> if (outcome.account != now.account) _uiState.value = now.copy(account = outcome.account)
                SilentRefresh.SignOut -> perform { clearSession(AuthError.INVALID_AUTHENTICATION) }
                SilentRefresh.Keep -> Unit
            }
        }
    }

    fun refresh() {
        val current = token
        if (current == null) restore() else perform { checkStatus(current) }
    }

    fun reapplyForFaculty() {
        val current = token ?: return
        if (_uiState.value.account?.facultyStatus != "REJECTED") return
        perform {
            val result = authRepository.reapply(current)
            if ((result.exceptionOrNull() as? AuthFailure)?.error == AuthError.INVALID_AUTHENTICATION) {
                clearSession(AuthError.INVALID_AUTHENTICATION)
            } else {
                checkStatus(current)
                if (result.isFailure && _uiState.value.route == AuthRoute.ACCOUNT) {
                    _uiState.value = _uiState.value.copy(error = result.error())
                }
            }
        }
    }

    fun platformAuthorization(): String = authorizationFor(com.campussphere.app.data.repository.DashboardRole.SUPER_ADMIN)

    fun departmentAuthorization(): String = authorizationFor(com.campussphere.app.data.repository.DashboardRole.COLLEGE_ADMIN)

    fun facultyAuthorization(): String = authorizationFor(com.campussphere.app.data.repository.DashboardRole.FACULTY)

    fun studentAuthorization(): String = authorizationFor(com.campussphere.app.data.repository.DashboardRole.STUDENT)

    fun studentAffiliationAuthorization(): String {
        val state = _uiState.value
        val current = token
        if (state.route != AuthRoute.ACCOUNT || state.account?.studentAffiliationEligible != true || current == null) {
            throw AuthFailure(AuthError.ACCESS_DENIED)
        }
        return "Bearer $current"
    }

    private fun authorizationFor(role: com.campussphere.app.data.repository.DashboardRole): String {
        val state = _uiState.value
        val current = token
        if (state.route != AuthRoute.ACCOUNT ||
            state.account?.dashboardRole != role ||
            current == null) throw AuthFailure(AuthError.ACCESS_DENIED)
        return "Bearer $current"
    }

    fun expirePlatformSession() = perform { clearSession(AuthError.INVALID_AUTHENTICATION) }

    fun logout() = perform { clearSession() }

    private fun restore() = perform {
        _uiState.value = AuthUiState(route = AuthRoute.RESTORING, isLoading = true)
        val saved = sessionStore.load()
        token = saved
        remembered = saved != null
        if (saved != null) activeSession.token = saved
        if (saved == null) {
            _uiState.value = AuthUiState(route = AuthRoute.ONBOARDING)
        } else {
            checkStatus(saved)
            // Opening the app with a saved sign-in swaps it for a fresh one, so it lasts until Sign out.
            if (_uiState.value.route == AuthRoute.ACCOUNT) renewSaved(saved)
        }
    }

    /**
     * Swaps a remembered sign-in for a fresh token in the background and saves it. Any failure (no network,
     * an older server) keeps the current token, which is still valid; the next opening tries again.
     */
    private fun renewSaved(old: String) {
        if (!remembered) return
        lastRenewedAt = System.currentTimeMillis()
        viewModelScope.launch {
            val fresh = try {
                authRepository.renew(old).getOrNull()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            } ?: return@launch
            if (token != old || !remembered || activeSession.token != old) return@launch
            try {
                sessionStore.save(fresh)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return@launch
            }
            activeSession.renewedFrom = old
            activeSession.token = fresh
            token = fresh
        }
    }

    private suspend fun checkStatus(current: String) {
        _uiState.value = AuthUiState(route = AuthRoute.RESTORING, isLoading = true)
        val result = authRepository.account(current)
        val account = result.getOrNull()
        when {
            account != null -> _uiState.value = AuthUiState(route = AuthRoute.ACCOUNT, account = account)
            result.error() == AuthError.INVALID_AUTHENTICATION -> clearSession(AuthError.INVALID_AUTHENTICATION)
            else -> _uiState.value = AuthUiState(route = AuthRoute.RETRY_SESSION, error = result.error())
        }
    }

    private suspend fun clearSession(error: AuthError? = null) {
        // A stale window only leaves; it must not delete the saved session or end the sign-in another window uses.
        token = followRenewal(token, activeSession.renewedFrom, activeSession.token)
        val ownsActive = !isStaleWindow(token, activeSession.token ?: token)
        token = null
        remembered = false
        _uiState.value = AuthUiState(route = AuthRoute.CLEAR_SESSION, isLoading = true)
        if (ownsActive) {
            activeSession.token = null
            activeSession.renewedFrom = null
            sessionStore.clear()
        }
        _uiState.value = AuthUiState(route = AuthRoute.LOGIN, error = error)
    }

    private fun goTo(route: AuthRoute) {
        val state = _uiState.value
        if (!state.isLoading && state.route in setOf(AuthRoute.ONBOARDING, AuthRoute.LOGIN, AuthRoute.REGISTER, AuthRoute.ACCEPT_INVITATION,
                AuthRoute.FORGOT_PASSWORD, AuthRoute.GOOGLE_PROFILE)) {
            _uiState.value = AuthUiState(route = route)
        }
    }

    private fun perform(action: suspend () -> Unit) {
        if (_uiState.value.isLoading) return
        _uiState.value = _uiState.value.copy(isLoading = true, error = null)
        viewModelScope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: AuthFailure) {
                showError(e.error)
            } catch (_: GeneralSecurityException) {
                showError(AuthError.SESSION_STORAGE)
            } catch (_: IOException) {
                showError(AuthError.SESSION_STORAGE)
            } catch (_: SecurityException) {
                showError(AuthError.SESSION_STORAGE)
            } finally {
                _uiState.value = _uiState.value.copy(isLoading = false)
            }
        }
    }

    private fun showError(error: AuthError) {
        val state = _uiState.value
        _uiState.value = state.copy(
            route = if (state.route == AuthRoute.RESTORING) AuthRoute.RETRY_SESSION else state.route,
            error = error
        )
    }

    private fun Result<*>.error(): AuthError =
        (exceptionOrNull() as? AuthFailure)?.error ?: AuthError.REQUEST_FAILED
}
