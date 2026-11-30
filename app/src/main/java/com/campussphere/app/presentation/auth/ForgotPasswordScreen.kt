package com.campussphere.app.presentation.auth

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.campussphere.app.presentation.auth.viewmodel.PasswordResetUiState
import com.campussphere.app.presentation.auth.viewmodel.ResetStep
import com.campussphere.app.ui.brand.CampusIcons
import com.campussphere.app.ui.brand.CampusLogo
import com.campussphere.app.ui.brand.MessageBanner
import com.campussphere.app.ui.brand.MessageKind
import com.campussphere.app.ui.brand.PrimaryButton
import com.campussphere.app.ui.brand.ScreenSwitch
import com.campussphere.app.ui.theme.Brand
import kotlinx.coroutines.delay

/** "Forgot password": step 1 asks for the email, step 2 takes the emailed code and a new password. */
@Composable
fun ForgotPasswordScreen(
    state: PasswordResetUiState,
    resendSecondsLeft: () -> Int,
    onEmailChange: (String) -> Unit,
    onSendCode: () -> Unit,
    onCodeChange: (String) -> Unit,
    onNewPasswordChange: (String) -> Unit,
    onConfirmPasswordChange: (String) -> Unit,
    onChangePassword: () -> Unit,
    onResendCode: () -> Unit,
    onUseDifferentEmail: () -> Unit,
    onBackToSignIn: () -> Unit
) {
    ScreenSwitch(state.step, Modifier.fillMaxSize()) { step ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(listOf(Brand.Sky, Color.White)))
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Spacer(modifier = Modifier.height(8.dp))
            CampusLogo(size = 88.dp, animate = true)
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = if (step == ResetStep.EMAIL) "Reset your password" else "Enter your code",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = Brand.Navy
                )
                Text(
                    text = if (step == ResetStep.EMAIL)
                        "Enter the email you use for CampusSphere and we'll send you a 6-digit code."
                    else "We sent a code to ${state.email}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            if (step == ResetStep.EMAIL) EmailStep(state, onEmailChange, onSendCode, onBackToSignIn)
            else CodeStep(state, resendSecondsLeft, onCodeChange, onNewPasswordChange, onConfirmPasswordChange,
                onChangePassword, onResendCode, onUseDifferentEmail)
            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

@Composable
private fun EmailStep(
    state: PasswordResetUiState,
    onEmailChange: (String) -> Unit,
    onSendCode: () -> Unit,
    onBackToSignIn: () -> Unit
) {
    val focusManager = LocalFocusManager.current
    val send = { focusManager.clearFocus(); onSendCode() }

    OutlinedTextField(
        value = state.email,
        onValueChange = onEmailChange,
        modifier = Modifier.fillMaxWidth(),
        label = { Text("Email address") },
        placeholder = { Text("Enter your email") },
        singleLine = true,
        enabled = !state.isLoading,
        isError = state.emailError != null,
        supportingText = state.emailError?.let { { Text(it) } },
        shape = MaterialTheme.shapes.small,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { send() })
    )

    state.error?.let { MessageBanner(it, MessageKind.Error) }

    PrimaryButton(
        text = if (state.isLoading) "Sending code…" else "Send code",
        onClick = send,
        enabled = !state.isLoading
    )

    TextButton(onClick = onBackToSignIn, enabled = !state.isLoading) {
        Text("Back to sign in", fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun CodeStep(
    state: PasswordResetUiState,
    resendSecondsLeft: () -> Int,
    onCodeChange: (String) -> Unit,
    onNewPasswordChange: (String) -> Unit,
    onConfirmPasswordChange: (String) -> Unit,
    onChangePassword: () -> Unit,
    onResendCode: () -> Unit,
    onUseDifferentEmail: () -> Unit
) {
    val focusManager = LocalFocusManager.current
    val next = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) })
    val submit = { focusManager.clearFocus(); onChangePassword() }
    var passwordVisible by rememberSaveable { mutableStateOf(false) }
    var confirmVisible by rememberSaveable { mutableStateOf(false) }

    // Counts down to the moment a new code may be asked for; restarts after every send.
    var secondsLeft by remember { mutableIntStateOf(resendSecondsLeft()) }
    LaunchedEffect(state.resendAvailableAt) {
        while (true) {
            secondsLeft = resendSecondsLeft()
            if (secondsLeft == 0) break
            delay(250)
        }
    }

    state.notice?.let { MessageBanner(it, MessageKind.Info) }

    OutlinedTextField(
        value = state.code,
        onValueChange = onCodeChange,
        modifier = Modifier.fillMaxWidth(),
        label = { Text("6-digit code") },
        placeholder = { Text("Enter the code from the email") },
        singleLine = true,
        enabled = !state.isLoading,
        isError = state.codeError != null,
        supportingText = state.codeError?.let { { Text(it) } },
        shape = MaterialTheme.shapes.small,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Next),
        keyboardActions = next
    )

    PasswordField(
        label = "New password",
        value = state.newPassword,
        onValueChange = onNewPasswordChange,
        placeholder = "Create a new password",
        hint = state.passwordError ?: "Use 8 to 72 characters.",
        isError = state.passwordError != null,
        enabled = !state.isLoading,
        visible = passwordVisible,
        onToggleVisible = { passwordVisible = !passwordVisible },
        imeAction = ImeAction.Next,
        keyboardActions = next
    )

    PasswordField(
        label = "Confirm password",
        value = state.confirmPassword,
        onValueChange = onConfirmPasswordChange,
        placeholder = "Type the new password again",
        hint = state.confirmError,
        isError = state.confirmError != null,
        enabled = !state.isLoading,
        visible = confirmVisible,
        onToggleVisible = { confirmVisible = !confirmVisible },
        imeAction = ImeAction.Done,
        keyboardActions = KeyboardActions(onDone = { submit() })
    )

    state.error?.let { MessageBanner(it, MessageKind.Error) }

    PrimaryButton(
        text = if (state.isLoading) "Please wait…" else "Change password",
        onClick = submit,
        enabled = !state.isLoading
    )

    TextButton(onClick = onResendCode, enabled = !state.isLoading && secondsLeft == 0) {
        Text(if (secondsLeft > 0) "Send a new code in $secondsLeft s" else "Send a new code")
    }
    TextButton(onClick = onUseDifferentEmail, enabled = !state.isLoading) {
        Text("Use a different email", fontWeight = FontWeight.SemiBold)
    }
}

/** A hidden text field with the same show/hide eye as the sign-in screen. */
@Composable
private fun PasswordField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    hint: String?,
    isError: Boolean,
    enabled: Boolean,
    visible: Boolean,
    onToggleVisible: () -> Unit,
    imeAction: ImeAction,
    keyboardActions: KeyboardActions
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(label) },
        placeholder = { Text(placeholder) },
        singleLine = true,
        enabled = enabled,
        isError = isError,
        supportingText = hint?.let { { Text(it) } },
        shape = MaterialTheme.shapes.small,
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = imeAction),
        keyboardActions = keyboardActions,
        trailingIcon = {
            IconButton(onClick = onToggleVisible) {
                Icon(
                    if (visible) CampusIcons.Hide else CampusIcons.Eye,
                    contentDescription = if (visible) "Hide password" else "Show password"
                )
            }
        }
    )
}
