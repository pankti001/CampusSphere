package com.campussphere.app.presentation.college

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.campussphere.app.data.remote.dto.QuickSetupItem
import com.campussphere.app.data.remote.dto.QuickSetupResult
import com.campussphere.app.data.repository.QuickSetupRepository
import com.campussphere.app.ui.brand.*

/**
 * Quick setup: the department, its course, year and semester, classes and subjects in one form, for colleges that do
 * not need to build the structure level by level. The step-by-step screens stay for editing.
 */
@Composable
fun QuickSetupScreen(repository: QuickSetupRepository, authorization: () -> String, accessLost: (Int) -> Unit,
                     onBack: () -> Unit) {
    // A fresh form each time the screen is opened.
    val owner = remember { object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() } }
    DisposableEffect(owner) { onDispose { owner.viewModelStore.clear() } }
    val model = viewModel(viewModelStoreOwner = owner) { QuickSetupViewModel(repository, authorization, accessLost) }
    val state by model.state.collectAsStateWithLifecycle()
    BackHandler { if (!state.busy) onBack() }

    val result = state.result
    CampusPage(
        title = if (result == null) "Quick setup" else "Setup saved",
        subtitle = if (result == null) "Department, classes and subjects in one form" else null,
        onBack = onBack,
        backEnabled = !state.busy,
        busy = state.busy,
        stateKey = if (result == null) "quick-setup-form" else "quick-setup-done",
    ) {
        if (result != null) {
            item(key = "result") { SavedSummary(result) }
            item(key = "next") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrimaryButton("Add another semester or department", model::addMore, icon = CampusIcons.Plus)
                    SecondaryButton("Done", onBack, icon = CampusIcons.Check)
                }
            }
            return@CampusPage
        }
        val form = state.form
        val enabled = !state.busy

        item(key = "intro") {
            MessageBanner("Fill in what your college has and save once. Codes are made for you; you can change them. " +
                "Anything that already exists is reused, not copied.", MessageKind.Info)
        }
        item(key = "department") {
            InfoCard {
                SectionHeader("Department")
                NameAndCode(form.department, "Department name", "For example BCA or Commerce",
                    model::departmentName, model::departmentCode, enabled)
            }
        }
        item(key = "course") {
            InfoCard {
                SectionHeader("Course")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("The course has the same name", style = MaterialTheme.typography.bodyLarge)
                        Text(if (form.sameCourse) "Course: ${form.department.name.trim().ifEmpty { "same as the department" }}"
                             else "Turn on if the department has only one course with its name.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(form.sameCourse, model::sameCourse, enabled = enabled)
                }
                if (!form.sameCourse) NameAndCode(form.course, "Course name", "For example B.Com or BSc Computer Science",
                    model::courseName, model::courseCode, enabled)
            }
        }
        item(key = "period") {
            InfoCard {
                SectionHeader("Year and semester")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(form.year, model::year, label = { Text("Academic year") }, singleLine = true,
                        enabled = enabled, shape = MaterialTheme.shapes.small, modifier = Modifier.weight(1.4f))
                    OutlinedTextField(form.semester, model::semester, label = { Text("Semester") }, singleLine = true,
                        enabled = enabled, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        shape = MaterialTheme.shapes.small, modifier = Modifier.weight(1f))
                }
                Text("For example 2026-2027 and 1. Subjects belong to this semester; classes to the year.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        item(key = "classes") {
            InfoCard {
                SectionHeader("Classes")
                Text("For example A and B, or FY-A. Leave empty to add classes later.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                form.classes.forEachIndexed { index, row ->
                    RowLine(row, "Class ${index + 1}", enabled, { model.className(index, it) }, { model.classCode(index, it) },
                        onRemove = if (form.classes.size > 1 || row.name.isNotEmpty()) ({ model.removeClass(index) }) else null)
                }
                if (form.classes.size < QUICK_MAX_CLASSES)
                    TextButton(model::addClass, enabled = enabled) { Icon(CampusIcons.Plus, null); Spacer(Modifier.width(6.dp)); Text("Add class") }
            }
        }
        item(key = "subjects") {
            InfoCard {
                SectionHeader("Subjects")
                Text("For example Java Programming. Leave empty to add subjects later.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                form.subjects.forEachIndexed { index, row ->
                    RowLine(row, "Subject ${index + 1}", enabled, { model.subjectName(index, it) }, { model.subjectCode(index, it) },
                        onRemove = if (form.subjects.size > 1 || row.name.isNotEmpty()) ({ model.removeSubject(index) }) else null)
                }
                if (form.subjects.size < QUICK_MAX_SUBJECTS)
                    TextButton(model::addSubject, enabled = enabled) { Icon(CampusIcons.Plus, null); Spacer(Modifier.width(6.dp)); Text("Add subject") }
            }
        }
        item(key = "save") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(planText(form), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                state.error?.let { MessageBanner(it, MessageKind.Error) }
                PrimaryButton("Save everything", model::save, enabled = enabled, icon = CampusIcons.Check)
                SecondaryButton("Cancel", onBack, enabled = enabled)
            }
        }
    }
}

/** "Saves: BCA · course BCA · 2026-2027 semester 1 · 2 classes · 3 subjects." */
internal fun planText(form: QuickSetupForm): String {
    val department = form.department.name.trim().ifEmpty { "the department" }
    val course = if (form.sameCourse) department else form.course.name.trim().ifEmpty { "the course" }
    val classes = form.classes.count { it.name.isNotBlank() }
    val subjects = form.subjects.count { it.name.isNotBlank() }
    fun count(n: Int, one: String, many: String) = "$n " + if (n == 1) one else many
    return "Saves: $department · course $course · ${form.year.trim()} semester ${form.semester.trim()} · " +
        "${count(classes, "class", "classes")} · ${count(subjects, "subject", "subjects")}."
}

/** "Saved. 7 added, 1 was already there and reused." */
internal fun savedText(added: Int, reused: Int): String = when (reused) {
    0 -> "Saved. $added added."
    1 -> "Saved. $added added, 1 was already there and reused."
    else -> "Saved. $added added, $reused were already there and reused."
}

@Composable
private fun NameAndCode(row: QuickRow, label: String, hint: String, onName: (String) -> Unit, onCode: (String) -> Unit,
                        enabled: Boolean) {
    OutlinedTextField(row.name, onName, label = { Text(label) }, placeholder = { Text(hint) }, singleLine = true,
        enabled = enabled, keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
        shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(row.code, onCode, label = { Text("Code") }, singleLine = true, enabled = enabled,
        supportingText = { Text(if (row.codeEdited) "Your code" else "Made from the name. You can change it.") },
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
        shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth())
}

/** One class or subject: name, a short code beside it, and a remove button. */
@Composable
private fun RowLine(row: QuickRow, label: String, enabled: Boolean, onName: (String) -> Unit, onCode: (String) -> Unit,
                    onRemove: (() -> Unit)?) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedTextField(row.name, onName, label = { Text(label) }, singleLine = true, enabled = enabled,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
            shape = MaterialTheme.shapes.small, modifier = Modifier.weight(1.6f))
        OutlinedTextField(row.code, onCode, label = { Text("Code") }, singleLine = true, enabled = enabled,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
            shape = MaterialTheme.shapes.small, modifier = Modifier.weight(1f))
        if (onRemove != null) IconButton(onRemove, enabled = enabled) { Icon(CampusIcons.Close, "Remove $label") }
        else Spacer(Modifier.width(48.dp))
    }
}

@Composable
private fun SavedSummary(result: QuickSetupResult) {
    InfoCard {
        val made = listOf(result.department, result.course, result.academicYear, result.semester) + result.classes + result.subjects
        MessageBanner(savedText(made.count { it.created }, made.count { !it.created }), MessageKind.Success)
        SavedLine("Department", result.department)
        if (result.course.name != result.department.name || result.course.code != result.department.code)
            SavedLine("Course", result.course)
        SavedLine("Academic year", result.academicYear)
        SavedLine("Semester", result.semester)
        result.classes.forEach { SavedLine("Class", it) }
        result.subjects.forEach { SavedLine("Subject", it) }
        Text("Next: assign subjects to faculty under Faculty, and enroll students in a class under Students.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SavedLine(kind: String, item: QuickSetupItem) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f)) {
            Text(item.name, style = MaterialTheme.typography.titleSmall)
            Text("$kind · ${item.code}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        StatusChip(if (item.created) "New" else "Already there", if (item.created) Tone.Positive else Tone.Neutral)
    }
}
