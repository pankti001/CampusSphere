package com.campussphere.app

import com.campussphere.app.data.remote.api.AuthApi
import com.campussphere.app.data.remote.dto.AccountStatusDto
import com.campussphere.app.data.remote.dto.CollegeAdminInvitationAcceptance
import com.campussphere.app.data.remote.dto.DepartmentInput
import com.campussphere.app.data.remote.dto.DepartmentSummary
import com.campussphere.app.data.remote.dto.FacultyRequestDto
import com.campussphere.app.data.remote.dto.LoginRequest
import com.campussphere.app.data.remote.dto.LoginResponse
import com.campussphere.app.data.remote.dto.PasswordResetCodeRequest
import com.campussphere.app.data.remote.dto.PasswordResetRequest
import com.campussphere.app.data.remote.dto.RegisterRequest
import com.campussphere.app.data.remote.dto.ServerMessage
import com.campussphere.app.data.repository.AuthError
import com.campussphere.app.data.repository.AuthRepository
import com.campussphere.app.presentation.auth.viewmodel.*
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import retrofit2.Response

@OptIn(ExperimentalCoroutinesApi::class)
class PasswordResetTest {
    @Before fun main() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun reset() = Dispatchers.resetMain()

    private val sent = "If an account uses that email, we've sent it a 6-digit code. It works for 15 minutes."
    private val changed = "Your password has been changed. Sign in with your new password."

    // ---- Checks done on the phone ----

    @Test fun codeKeepsOnlySixDigits() {
        assertEquals("123456", cleanResetCode("12a3 45-67"))
        assertEquals("", cleanResetCode("abc"))
        assertNull(resetCodeProblem("012345"))
        assertNotNull(resetCodeProblem(""))
        assertNotNull(resetCodeProblem("12345"))
        assertNotNull(resetCodeProblem("1234567"))
        assertNotNull(resetCodeProblem("12345a"))
    }

    @Test fun newPasswordNeeds8To72CharactersAndAMatch() {
        assertNotNull(newPasswordProblem(""))
        assertNotNull(newPasswordProblem("a".repeat(7)))
        assertNull(newPasswordProblem("a".repeat(8)))
        assertNull(newPasswordProblem("a".repeat(72)))
        assertNotNull(newPasswordProblem("a".repeat(73)))
        assertNotNull(confirmPasswordProblem("password1", ""))
        assertNotNull(confirmPasswordProblem("password1", "password2"))
        assertNull(confirmPasswordProblem("password1", "password1"))
    }

    @Test fun emailMustLookLikeAnEmail() {
        assertNotNull(resetEmailProblem(""))
        assertNotNull(resetEmailProblem("student"))
        assertNotNull(resetEmailProblem("student@college"))
        assertNull(resetEmailProblem(" student@college.edu "))
    }

    @Test fun resendCountdownRoundsUpToWholeSeconds() {
        assertEquals(60, secondsUntilResend(60_000, 0))
        assertEquals(42, secondsUntilResend(60_000, 18_000))
        assertEquals(1, secondsUntilResend(60_000, 59_999))
        assertEquals(0, secondsUntilResend(60_000, 60_000))
        assertEquals(0, secondsUntilResend(60_000, 90_000))
    }

    // ---- Talking to the server ----

    @Test fun requestsSendExactlyTheExpectedFields() {
        val gson = Gson()
        assertEquals("""{"email":"a@b.co"}""", gson.toJson(PasswordResetCodeRequest("a@b.co")))
        assertEquals("""{"email":"a@b.co","code":"123456","newPassword":"fixture-pass"}""",
            gson.toJson(PasswordResetRequest("a@b.co", "123456", "fixture-pass")))
        assertFalse(PasswordResetRequest("a@b.co", "123456", "fixture-pass").toString().contains("123456"))
    }

    @Test fun serverErrorsBecomeFriendlyMessages() {
        val api = FakeApi()
        val vm = viewModel(api)
        vm.open("a@b.co")
        vm.sendCode()
        api.reset = error(400, "RESET_CODE_INVALID")
        fill(vm)
        vm.changePassword()
        assertEquals(AuthError.RESET_CODE_INVALID.message, vm.state.value.error)
        assertNull(vm.state.value.done)

        api.reset = error(400, "RESET_PASSWORD_INVALID")
        vm.changePassword()
        assertEquals(AuthError.RESET_PASSWORD_INVALID.message, vm.state.value.error)
        assertFalse(vm.state.value.isLoading)
    }

    // ---- The flow ----

    @Test fun sendingTheCodeMovesToStepTwoWithTheServerMessage() {
        val api = FakeApi()
        val vm = viewModel(api)
        vm.open(" student@college.edu ")
        assertEquals("student@college.edu", vm.state.value.email)
        vm.sendCode()
        val state = vm.state.value
        assertEquals(ResetStep.CODE, state.step)
        assertEquals(sent, state.notice)
        assertEquals(listOf("student@college.edu"), api.codeRequests)
        assertFalse(state.isLoading)
    }

    @Test fun badEmailIsCaughtBeforeCallingTheServer() {
        val api = FakeApi()
        val vm = viewModel(api)
        vm.open("not-an-email")
        vm.sendCode()
        assertEquals(ResetStep.EMAIL, vm.state.value.step)
        assertNotNull(vm.state.value.emailError)
        assertTrue(api.codeRequests.isEmpty())
        vm.updateEmail("student@college.edu")
        assertNull(vm.state.value.emailError)
    }

    @Test fun badCodeOrPasswordsAreCaughtBeforeCallingTheServer() {
        val api = FakeApi()
        val vm = viewModel(api)
        vm.open("a@b.co")
        vm.sendCode()
        vm.updateCode("12x3")
        assertEquals("123", vm.state.value.code)
        vm.updateNewPassword("short")
        vm.updateConfirmPassword("different")
        vm.changePassword()
        val state = vm.state.value
        assertNotNull(state.codeError)
        assertNotNull(state.passwordError)
        assertNotNull(state.confirmError)
        assertTrue(api.resets.isEmpty())
    }

    @Test fun successHandsTheEmailAndMessageBackAndForgetsSecrets() {
        val api = FakeApi()
        val vm = viewModel(api)
        vm.open("a@b.co")
        vm.sendCode()
        fill(vm)
        vm.changePassword()
        assertEquals(listOf(PasswordResetRequest("a@b.co", "123456", "fixture-pass")), api.resets)
        val state = vm.state.value
        assertEquals(PasswordChanged("a@b.co", changed), state.done)
        assertEquals("", state.code)
        assertEquals("", state.newPassword)
        assertEquals("", state.confirmPassword)
        vm.close()
        assertEquals(PasswordResetUiState(), vm.state.value)
    }

    @Test fun newCodeWaitsSixtySecondsAfterEachSend() {
        val api = FakeApi()
        var now = 5_000L
        val vm = PasswordResetViewModel(AuthRepository(api)) { now }
        vm.open("a@b.co")
        vm.sendCode()
        assertEquals(60, vm.resendSecondsLeft())
        now += 18_000
        assertEquals(42, vm.resendSecondsLeft())
        vm.resendCode()
        assertEquals(1, api.codeRequests.size) // still waiting: nothing sent
        now += 42_000
        assertEquals(0, vm.resendSecondsLeft())
        vm.updateCode("111111")
        vm.resendCode()
        assertEquals(2, api.codeRequests.size)
        assertEquals("", vm.state.value.code)
        assertEquals(60, vm.resendSecondsLeft()) // the wait starts again
    }

    @Test fun useDifferentEmailGoesBackToStepOneKeepingTheEmail() {
        val api = FakeApi()
        val vm = viewModel(api)
        vm.open("a@b.co")
        vm.sendCode()
        fill(vm)
        vm.useDifferentEmail()
        val state = vm.state.value
        assertEquals(ResetStep.EMAIL, state.step)
        assertEquals("a@b.co", state.email)
        assertEquals("", state.code)
        assertEquals("", state.newPassword)
        assertNull(state.notice)
    }

    @Test fun noDoubleSubmitWhileARequestIsRunning() {
        val api = FakeApi()
        val vm = viewModel(api)
        vm.open("a@b.co")
        api.hold = true
        vm.sendCode()
        assertTrue(vm.state.value.isLoading)
        vm.sendCode()
        assertEquals(1, api.codeRequests.size)
        vm.close() // leaving cancels the request and clears the screen
        assertFalse(vm.state.value.isLoading)
        assertEquals(ResetStep.EMAIL, vm.state.value.step)
    }

    private fun viewModel(api: FakeApi) = PasswordResetViewModel(AuthRepository(api)) { 0L }

    private fun fill(vm: PasswordResetViewModel) {
        vm.updateCode("123456")
        vm.updateNewPassword("fixture-pass")
        vm.updateConfirmPassword("fixture-pass")
    }

    private fun <T> error(status: Int, code: String): Response<T> =
        Response.error(status, """{"code":"$code","message":"Backend error"}""".toResponseBody("application/json".toMediaType()))

    /** A fake server: only the password endpoints answer; anything else fails the test. */
    private inner class FakeApi : AuthApi {
        val codeRequests = mutableListOf<String>()
        val resets = mutableListOf<PasswordResetRequest>()
        var reset: Response<ServerMessage> = Response.success(ServerMessage(changed))
        /** When set, the code request never answers, like a slow network. */
        var hold = false

        override suspend fun requestPasswordReset(request: PasswordResetCodeRequest): Response<ServerMessage> {
            codeRequests += request.email
            if (hold) kotlinx.coroutines.awaitCancellation()
            return Response.success(202, ServerMessage(sent))
        }
        override suspend fun resetPassword(request: PasswordResetRequest): Response<ServerMessage> {
            resets += request
            return reset
        }

        override suspend fun register(request: RegisterRequest): Response<String> = fail()
        override suspend fun google(request: com.campussphere.app.data.remote.dto.GoogleSignInRequest):
            Response<com.campussphere.app.data.remote.dto.GoogleSignInResponse> = error("Unexpected Google sign-in")
        override suspend fun googleRegister(request: com.campussphere.app.data.remote.dto.GoogleRegisterRequest):
            Response<com.campussphere.app.data.remote.dto.GoogleSignInResponse> = error("Unexpected Google registration")
        override suspend fun login(request: LoginRequest): Response<LoginResponse> = fail()
        override suspend fun status(authorization: String): Response<AccountStatusDto> = fail()
        override suspend fun renew(authorization: String): Response<com.campussphere.app.data.remote.dto.RenewedToken> = fail()
        override suspend fun dashboard(role: String, authorization: String): Response<String> = fail()
        override suspend fun acceptCollegeInvitation(request: CollegeAdminInvitationAcceptance): Response<Void> = fail()
        override suspend fun departments(authorization: String): Response<List<DepartmentSummary>> = fail()
        override suspend fun createDepartment(authorization: String, input: DepartmentInput): Response<DepartmentSummary> = fail()
        override suspend fun setDepartmentActive(authorization: String, id: Long, body: Map<String, Boolean>): Response<DepartmentSummary> = fail()
        override suspend fun updateDepartment(authorization: String, id: Long, input: DepartmentInput): Response<DepartmentSummary> = fail()
        override suspend fun reapply(authorization: String): Response<FacultyRequestDto> = fail()
        private fun fail(): Nothing = throw AssertionError("Unexpected call")
    }
}
