package com.campussphere.app.presentation.auth.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.campussphere.app.data.repository.AuthError
import com.campussphere.app.data.repository.AuthFailure
import com.campussphere.app.data.repository.AuthRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Step 1 asks for the email; step 2 takes the emailed code and the new password. */
enum class ResetStep { EMAIL, CODE }

/** Handed back to sign-in once the password is changed. */
data class PasswordChanged(val email: String, val message: String)

data class PasswordResetUiState(
    val step: ResetStep = ResetStep.EMAIL,
    val email: String = "",
    val code: String = "",
    val newPassword: String = "",
    val confirmPassword: String = "",
    val isLoading: Boolean = false,
    /** The server's "code sent" message. */
    val notice: String? = null,
    /** A server or connection problem. */
    val error: String? = null,
    val emailError: String? = null,
    val codeError: String? = null,
    val passwordError: String? = null,
    val confirmError: String? = null,
    /** Clock time (see [PasswordResetViewModel]) when "Send a new code" may be used again. */
    val resendAvailableAt: Long = 0L,
    val done: PasswordChanged? = null
) {
    // Never print the code or the passwords.
    override fun toString() = "PasswordResetUiState(step=$step, isLoading=$isLoading)"
}

internal const val RESET_CODE_LENGTH = 6
internal const val RESEND_WAIT_MILLIS = 60_000L
private const val MIN_PASSWORD_LENGTH = 8
private const val MAX_PASSWORD_LENGTH = 72
private val EMAIL_SHAPE = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")

internal fun resetEmailProblem(email: String): String? = when {
    email.isBlank() -> "Enter your email address."
    !EMAIL_SHAPE.matches(email.trim()) -> "Enter a valid email address, like name@college.edu."
    else -> null
}

/** Keeps only the digits 0-9, at most six of them. */
internal fun cleanResetCode(input: String): String = input.filter { it in '0'..'9' }.take(RESET_CODE_LENGTH)

internal fun resetCodeProblem(code: String): String? =
    if (code.length == RESET_CODE_LENGTH && code.all { it in '0'..'9' }) null
    else "Enter the 6-digit code from the email."

internal fun newPasswordProblem(password: String): String? = when {
    password.length < MIN_PASSWORD_LENGTH -> "Use at least 8 characters for your new password."
    // The server counts bytes (passwords are stored with bcrypt, which reads at most 72), so match it exactly.
    password.toByteArray(Charsets.UTF_8).size > MAX_PASSWORD_LENGTH -> "Use 8 to 72 characters for your new password."
    else -> null
}

internal fun confirmPasswordProblem(password: String, confirmation: String): String? = when {
    confirmation.isEmpty() -> "Type your new password again."
    confirmation != password -> "The two passwords don't match."
    else -> null
}

/** Whole seconds left before a new code can be asked for, rounded up; 0 means it can be asked for now. */
internal fun secondsUntilResend(availableAt: Long, now: Long): Int =
    if (now >= availableAt) 0 else ((availableAt - now + 999) / 1000).toInt()

/**
 * The "Forgot password" flow. [clock] is a monotonic millisecond clock (SystemClock.elapsedRealtime in the app),
 * so the 60-second wait for a new code survives rotation and is not fooled by changing the phone's time.
 */
class PasswordResetViewModel(
    private val repository: AuthRepository,
    private val clock: () -> Long
) : ViewModel() {
    private val _state = MutableStateFlow(PasswordResetUiState())
    val state = _state.asStateFlow()
    private var job: Job? = null
    private var request = 0

    /** Starts the flow afresh, with whatever email was typed on the sign-in screen. */
    fun open(email: String) {
        cancelRequest()
        _state.value = PasswordResetUiState(email = email.trim())
    }

    /** Leaves the flow and forgets the code and passwords. */
    fun close() {
        cancelRequest()
        _state.value = PasswordResetUiState()
    }

    fun updateEmail(value: String) = _state.update { it.copy(email = value, emailError = null, error = null) }
    fun updateCode(value: String) = _state.update { it.copy(code = cleanResetCode(value), codeError = null, error = null) }
    fun updateNewPassword(value: String) = _state.update { it.copy(newPassword = value, passwordError = null, error = null) }
    fun updateConfirmPassword(value: String) =
        _state.update { it.copy(confirmPassword = value, confirmError = null, error = null) }

    fun resendSecondsLeft(): Int = secondsUntilResend(_state.value.resendAvailableAt, clock())

    fun sendCode() {
        val current = _state.value
        if (current.isLoading || current.step != ResetStep.EMAIL) return
        val problem = resetEmailProblem(current.email)
        if (problem != null) {
            _state.value = current.copy(emailError = problem)
            return
        }
        val email = current.email.trim()
        submit {
            repository.requestPasswordReset(email).fold(
                onSuccess = { message ->
                    _state.update {
                        it.copy(step = ResetStep.CODE, email = email, notice = message, code = "", newPassword = "",
                            confirmPassword = "", codeError = null, passwordError = null, confirmError = null,
                            resendAvailableAt = clock() + RESEND_WAIT_MILLIS)
                    }
                },
                onFailure = { failure -> _state.update { it.copy(error = failure.userMessage()) } }
            )
        }
    }

    fun resendCode() {
        val current = _state.value
        if (current.isLoading || current.step != ResetStep.CODE || resendSecondsLeft() > 0) return
        submit {
            repository.requestPasswordReset(current.email).fold(
                onSuccess = { message ->
                    _state.update {
                        it.copy(notice = message, code = "", codeError = null,
                            resendAvailableAt = clock() + RESEND_WAIT_MILLIS)
                    }
                },
                onFailure = { failure -> _state.update { it.copy(error = failure.userMessage()) } }
            )
        }
    }

    fun changePassword() {
        val current = _state.value
        if (current.isLoading || current.step != ResetStep.CODE || current.done != null) return
        val checked = current.copy(
            codeError = resetCodeProblem(current.code),
            passwordError = newPasswordProblem(current.newPassword),
            confirmError = confirmPasswordProblem(current.newPassword, current.confirmPassword),
            error = null
        )
        if (checked.codeError != null || checked.passwordError != null || checked.confirmError != null) {
            _state.value = checked
            return
        }
        submit {
            repository.resetPassword(current.email, current.code, current.newPassword).fold(
                onSuccess = { message ->
                    _state.update {
                        it.copy(done = PasswordChanged(current.email, message), code = "", newPassword = "",
                            confirmPassword = "")
                    }
                },
                onFailure = { failure -> _state.update { it.copy(error = failure.userMessage()) } }
            )
        }
    }

    /** Back to step 1 with the same email ready to change. */
    fun useDifferentEmail() {
        val current = _state.value
        if (current.isLoading || current.step != ResetStep.CODE) return
        _state.value = PasswordResetUiState(email = current.email)
    }

    /** One request at a time: buttons are disabled while [PasswordResetUiState.isLoading]. */
    private fun submit(action: suspend () -> Unit) {
        val id = ++request
        _state.update { it.copy(isLoading = true, error = null) }
        job = viewModelScope.launch {
            try {
                action()
            } finally {
                // A request cancelled by open() or close() must not touch the fresh state.
                if (id == request) _state.update { it.copy(isLoading = false) }
            }
        }
    }

    private fun cancelRequest() {
        request++
        job?.cancel()
    }

    private fun Throwable.userMessage(): String =
        ((this as? AuthFailure)?.error ?: AuthError.REQUEST_FAILED).message
}
