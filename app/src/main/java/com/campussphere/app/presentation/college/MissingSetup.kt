package com.campussphere.app.presentation.college

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

/** The pick-list steps of assigning a class to faculty or enrolling a student. */
enum class PickStep { DEPARTMENT, PROGRAM, YEAR, SEMESTER, DIVISION, SUBJECT }

/**
 * Why a pick-list came back empty, in plain words, e.g.
 * "The course "distributed operating system" has no subjects in Semester 1 yet."
 */
internal fun missingSetupReason(step: PickStep, department: String? = null, program: String? = null,
                                year: String? = null, semester: String? = null): String {
    fun q(name: String?, fallback: String) = name?.takeIf { it.isNotBlank() }?.let { "\"$it\"" } ?: fallback
    val course = program?.takeIf { it.isNotBlank() }?.let { "The course \"$it\"" } ?: "This course"
    val inYear = year?.takeIf { it.isNotBlank() }?.let { " in $it" }.orEmpty()
    return when (step) {
        PickStep.DEPARTMENT -> "This college has no active departments yet."
        PickStep.PROGRAM -> "The department ${q(department, "you chose")} has no courses yet."
        PickStep.YEAR -> "$course has no academic year set up yet."
        PickStep.SEMESTER -> "$course has no semesters$inYear yet."
        PickStep.DIVISION -> "$course has no classes$inYear yet."
        PickStep.SUBJECT -> "$course has no subjects" +
            (semester?.takeIf { it.isNotBlank() }?.let { " in $it" }.orEmpty()) + " yet."
    }
}

/** What to do about it. */
internal const val MISSING_SETUP_FIX =
    "Add what is missing with Quick setup. If you already added it, it is probably under another course, " +
        "year or semester: tap Choose again and pick that one."

/** Pop-up shown when a step has nothing to choose, so the admin knows why and what to do. */
@Composable
fun MissingSetupDialog(reason: String, onQuickSetup: (() -> Unit)?, onChooseAgain: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Nothing to choose here") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(reason, style = MaterialTheme.typography.bodyLarge)
                Text(MISSING_SETUP_FIX, style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            if (onQuickSetup != null) TextButton(onQuickSetup) { Text("Open Quick setup") }
            else TextButton(onChooseAgain) { Text("Choose again") }
        },
        dismissButton = if (onQuickSetup != null) ({ TextButton(onChooseAgain) { Text("Choose again") } }) else null,
    )
}
