package com.campussphere.app.presentation.auth

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.campussphere.app.ui.brand.CampusLogo
import com.campussphere.app.ui.brand.InfoCard
import com.campussphere.app.ui.brand.MessageBanner
import com.campussphere.app.ui.brand.MessageKind
import com.campussphere.app.ui.brand.PrimaryButton
import com.campussphere.app.ui.brand.SectionHeader
import com.campussphere.app.ui.theme.Brand

/** What is still missing, or null when the account can be created. */
internal fun googleProfileProblem(role: String, phone: String, collegeCode: String): String? = when {
    phone.length != 10 -> "Enter a valid 10-digit phone number"
    role == "FACULTY" && !collegeCode.trim().matches(Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,29}")) -> "Enter a valid college code"
    else -> null
}

/** First time with Google: the name and email come from Google, so only the role, phone and college code are asked. */
@Composable
fun GoogleProfileScreen(
    name: String,
    email: String,
    isLoading: Boolean,
    onCreate: (role: String, phone: String, collegeCode: String?) -> Unit,
    onCancel: () -> Unit
) {
    var role by rememberSaveable { mutableStateOf("STUDENT") }
    var phone by rememberSaveable { mutableStateOf("") }
    var collegeCode by rememberSaveable { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }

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
        Spacer(Modifier.height(8.dp))
        CampusLogo(size = 88.dp, animate = true)
        Text("Finish your account", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
            color = Brand.Navy)
        Text("No CampusSphere account uses this Google email yet.", style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)

        SectionHeader("From Google")
        InfoCard {
            Text(name, style = MaterialTheme.typography.titleMedium)
            Text(email, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        SectionHeader("Your details")
        InfoCard {
            OutlinedTextField(
                value = phone,
                onValueChange = { if (it.length <= 10 && it.all(Char::isDigit)) phone = it },
                label = { Text("Phone number") },
                singleLine = true,
                enabled = !isLoading,
                shape = MaterialTheme.shapes.small,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                modifier = Modifier.fillMaxWidth()
            )
        }

        SectionHeader("Register as")
        InfoCard {
            Row(Modifier.fillMaxWidth().selectableGroup(), verticalAlignment = Alignment.CenterVertically) {
                RoleOption("Student", role == "STUDENT", Modifier.weight(1f)) { role = "STUDENT" }
                RoleOption("Faculty", role == "FACULTY", Modifier.weight(1f)) { role = "FACULTY" }
            }
            if (role == "FACULTY") {
                OutlinedTextField(
                    value = collegeCode,
                    onValueChange = { collegeCode = it },
                    label = { Text("College code") },
                    supportingText = { Text("Enter the code provided by your college.") },
                    enabled = !isLoading,
                    singleLine = true,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        problem?.let { MessageBanner(it, MessageKind.Error) }

        PrimaryButton(
            text = if (isLoading) "Creating account…" else "Create account",
            enabled = !isLoading,
            onClick = {
                problem = googleProfileProblem(role, phone, collegeCode)
                if (problem == null) onCreate(role, phone, collegeCode.trim().takeIf { role == "FACULTY" })
            }
        )
        TextButton(onClick = onCancel, enabled = !isLoading) { Text("Back to sign in") }
        Spacer(Modifier.height(8.dp))
    }
}
