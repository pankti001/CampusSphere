package com.campussphere.app.presentation.college

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.campussphere.app.data.remote.api.FacultyBatchInput
import com.campussphere.app.data.remote.api.FacultyMember
import com.campussphere.app.data.remote.api.FacultyOptionGroup
import com.campussphere.app.data.repository.AcademicCatalogFailure
import com.campussphere.app.data.repository.FacultyRepository
import com.campussphere.app.ui.brand.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** "BSc Computer Science · Academic Year 2026-27 · Semester 1" */
internal fun groupLabel(group: FacultyOptionGroup) = "${group.program} · ${group.academicYear} · ${group.semester}"

/** "A", "A and B", "A, B and C" */
internal fun joinNames(names: List<String>): String = when (names.size) {
    0 -> ""
    1 -> names.first()
    else -> names.dropLast(1).joinToString(", ") + " and " + names.last()
}

/** The question in the confirm pop-up. */
internal fun batchQuestion(name: String, group: FacultyOptionGroup, classes: List<String>, subjects: List<String>) =
    "${name.ifBlank { "This faculty member" }} will teach ${joinNames(subjects)} to " +
        // "classes A and B", but not "classes Class A and Class B".
        (if (classes.all { it.startsWith("class", ignoreCase = true) }) "" else if (classes.size == 1) "class " else "classes ") +
        joinNames(classes) + " (${groupLabel(group)})."

/** What one save will add, shown above the button: "Saves 4 assignments: 2 subjects in 2 classes." */
internal fun batchPlan(classes: Int, subjects: Int): String {
    val total = classes * subjects
    fun count(n: Int, one: String, many: String) = "$n ${if (n == 1) one else many}"
    return "Saves ${count(total, "assignment", "assignments")}: ${count(subjects, "subject", "subjects")} in " +
        count(classes, "class", "classes") + "."
}

/** The message shown on the dashboard after saving. */
internal fun batchDone(name: String, created: Int, already: Int): String {
    val who = name.ifBlank { "the faculty member" }
    if (created == 0) return "Nothing new: $who already teaches all of these."
    val added = "$created ${if (created == 1) "assignment" else "assignments"} added for $who."
    return when (already) {
        0 -> added
        1 -> "$added 1 was already there."
        else -> "$added $already were already there."
    }
}

data class AssignClassesUi(
    val loading: Boolean = true,
    val saving: Boolean = false,
    val loadFailed: Boolean = false,
    val groups: List<FacultyOptionGroup> = emptyList(),
    val group: Int? = null,
    val classes: Set<Long> = emptySet(),
    val subjects: Set<Long> = emptySet(),
    val error: String? = null,
    val done: String? = null,
) {
    val chosen: FacultyOptionGroup? get() = group?.let(groups::getOrNull)

    /** Why Save cannot go ahead yet, or null when it can. */
    val problem: String?
        get() = when {
            chosen == null -> "Choose the course, year and semester."
            classes.isEmpty() -> "Tick at least one class."
            subjects.isEmpty() -> "Tick at least one subject."
            else -> null
        }
}

class AssignClassesViewModel(
    private val repository: FacultyRepository,
    private val authorization: () -> String,
    private val accessLost: (Int) -> Unit,
    private val member: FacultyMember,
) : ViewModel() {
    private val mutable = MutableStateFlow(AssignClassesUi())
    val state: StateFlow<AssignClassesUi> = mutable

    init { load() }

    fun load() {
        mutable.value = AssignClassesUi()
        viewModelScope.launch {
            try {
                val groups = repository.options(authorization(), member.id)
                mutable.value = AssignClassesUi(loading = false, groups = groups)
                // Only one choice: pick it, so a small college fills in nothing it does not have to.
                if (groups.size == 1) pick(0)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                fail(failure, loading = true)
            }
        }
    }

    fun pick(index: Int) {
        val group = mutable.value.groups.getOrNull(index) ?: return
        val classes = group.divisions.orEmpty()
        val subjects = group.subjects.orEmpty()
        mutable.update {
            it.copy(group = index, error = null,
                classes = if (classes.size == 1) setOf(classes.first().id) else emptySet(),
                subjects = if (subjects.size == 1) setOf(subjects.first().id) else emptySet())
        }
    }

    fun toggleClass(id: Long) = mutable.update { it.copy(classes = it.classes.toggle(id), error = null) }
    fun toggleSubject(id: Long) = mutable.update { it.copy(subjects = it.subjects.toggle(id), error = null) }

    /** Shows why Save cannot go ahead; true when it can. */
    fun check(): Boolean {
        val problem = mutable.value.problem
        if (problem != null) mutable.update { it.copy(error = problem) }
        return problem == null
    }

    fun save() {
        val current = mutable.value
        val group = current.chosen
        if (current.saving || group == null || !check()) return
        mutable.update { it.copy(saving = true, error = null) }
        viewModelScope.launch {
            try {
                // Keep the order the admin sees on screen.
                val result = repository.assignMany(authorization(), member.id, FacultyBatchInput(group.programId,
                    group.academicYearId, group.semesterId,
                    group.divisions.orEmpty().map { it.id }.filter { it in current.classes },
                    group.subjects.orEmpty().map { it.id }.filter { it in current.subjects }))
                mutable.update {
                    it.copy(saving = false, done = batchDone(member.name, result.created.orEmpty().size, result.alreadyAssigned))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                fail(failure, loading = false)
            }
        }
    }

    private fun fail(failure: Exception, loading: Boolean) {
        val status = (failure as? AcademicCatalogFailure)?.status
        val message = when {
            status == 400 -> "These classes and subjects no longer match. Refresh and choose again."
            status == 409 -> "This department is inactive. Reactivate it first (Departments → Edit → Reactivate)."
            failure is AcademicCatalogFailure -> failure.message
            loading -> "Could not load the classes. Check the connection and try again."
            else -> "Could not reach CampusSphere. Nothing was saved; try again."
        }
        mutable.update { it.copy(loading = false, saving = false, loadFailed = loading, error = message) }
        if (status == 401 || status == 403) accessLost(status)
    }
}

private fun Set<Long>.toggle(id: Long) = if (id in this) this - id else this + id

/**
 * Assign classes: the course, year and semester, the classes and the subjects of a faculty member in one form.
 * Every ticked subject is assigned in every ticked class with one save.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AssignClassesScreen(repository: FacultyRepository, authorization: () -> String, accessLost: (Int) -> Unit,
                        member: FacultyMember, onQuickSetup: (() -> Unit)?, onCancel: () -> Unit,
                        onDone: (String) -> Unit) {
    val owner = remember { object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() } }
    DisposableEffect(owner) { onDispose { owner.viewModelStore.clear() } }
    val model = viewModel<AssignClassesViewModel>(viewModelStoreOwner = owner) {
        AssignClassesViewModel(repository, authorization, accessLost, member)
    }
    val ui by model.state.collectAsStateWithLifecycle()
    var confirming by remember { mutableStateOf(false) }
    BackHandler { if (!ui.saving) onCancel() }
    LaunchedEffect(ui.done) { ui.done?.let(onDone) }

    val group = ui.chosen
    CampusPage(
        title = "Assign classes",
        subtitle = member.name,
        onBack = onCancel,
        backEnabled = !ui.saving,
        busy = ui.loading || ui.saving,
        stateKey = "assign-classes",
        error = ui.error?.takeIf { ui.loadFailed },
        onRetry = model::load,
    ) {
        item(key = "who") {
            InfoCard {
                InfoRow("Faculty", member.name)
                InfoRow("Department", member.department ?: "Department unassigned")
            }
        }
        if (ui.loading || ui.loadFailed) return@CampusPage

        if (ui.groups.isEmpty()) {
            item(key = "nothing") {
                val reason = if (member.departmentId == null) "Set ${member.name}'s department first (Set department)."
                    else "The department \"${member.department.orEmpty()}\" has no course with a year and semester yet."
                MessageBanner("$reason $MISSING_SETUP_FIX", MessageKind.Info,
                    actionLabel = if (member.departmentId != null && onQuickSetup != null) "Quick setup" else null,
                    onAction = onQuickSetup)
            }
            return@CampusPage
        }

        item(key = "group-header") { SectionHeader("1. Course, year and semester") }
        ui.groups.forEachIndexed { index, option ->
            item(key = "group-${option.programId}-${option.semesterId}") {
                val classes = option.divisions.orEmpty().size
                val subjects = option.subjects.orEmpty().size
                ListRow(option.program, subtitle = "${option.academicYear} · ${option.semester}",
                    meta = "$classes ${if (classes == 1) "class" else "classes"} · $subjects " +
                        if (subjects == 1) "subject" else "subjects",
                    icon = CampusIcons.Books,
                    chip = if (ui.group == index) ({ StatusChip("Chosen", Tone.Accent) }) else null,
                    onClick = { if (!ui.saving) model.pick(index) })
            }
        }

        if (group != null) {
            item(key = "classes") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionHeader("2. Classes")
                    val classes = group.divisions.orEmpty()
                    if (classes.isEmpty()) {
                        MessageBanner(missingSetupReason(PickStep.DIVISION, member.department, group.program,
                            group.academicYear), MessageKind.Info,
                            actionLabel = onQuickSetup?.let { "Quick setup" }, onAction = onQuickSetup)
                    } else FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        classes.forEach { choice ->
                            FilterChip(selected = choice.id in ui.classes, onClick = { model.toggleClass(choice.id) },
                                enabled = !ui.saving, label = { Text(choice.name) },
                                leadingIcon = if (choice.id in ui.classes) ({ Icon(CampusIcons.Check, null) }) else null)
                        }
                    }
                }
            }
            item(key = "subjects") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionHeader("3. Subjects")
                    val subjects = group.subjects.orEmpty()
                    if (subjects.isEmpty()) {
                        MessageBanner(missingSetupReason(PickStep.SUBJECT, member.department, group.program,
                            group.academicYear, group.semester), MessageKind.Info,
                            actionLabel = onQuickSetup?.let { "Quick setup" }, onAction = onQuickSetup)
                    } else FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        subjects.forEach { choice ->
                            FilterChip(selected = choice.id in ui.subjects, onClick = { model.toggleSubject(choice.id) },
                                enabled = !ui.saving, label = { Text(choice.name) },
                                leadingIcon = if (choice.id in ui.subjects) ({ Icon(CampusIcons.Check, null) }) else null)
                        }
                    }
                }
            }
        }

        item(key = "save") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ui.error?.let { MessageBanner(it, MessageKind.Error) }
                if (ui.problem == null) Text(batchPlan(ui.classes.size, ui.subjects.size),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                PrimaryButton("Save", { if (model.check()) confirming = true }, enabled = !ui.saving,
                    icon = CampusIcons.Check)
                SecondaryButton("Cancel", onCancel, enabled = !ui.saving)
            }
        }
    }

    if (confirming && group != null) {
        val classes = group.divisions.orEmpty().filter { it.id in ui.classes }.map { it.name }
        val subjects = group.subjects.orEmpty().filter { it.id in ui.subjects }.map { it.name }
        ConfirmDialog("Assign these classes?", batchQuestion(member.name, group, classes, subjects), "Confirm",
            onConfirm = { confirming = false; model.save() }, onDismiss = { confirming = false },
            confirmEnabled = !ui.saving)
    }
}
