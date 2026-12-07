package com.campussphere.app.presentation.college

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.campussphere.app.data.remote.api.CollegePerson
import com.campussphere.app.data.repository.CollegeAdminFailure
import com.campussphere.app.data.repository.CollegeAdminRepository
import com.campussphere.app.ui.brand.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Problem with an edited name or phone, or null when it can be saved. */
fun personDetailsProblem(name: String, phone: String): String? = when {
    name.isBlank() -> "Enter the person's name."
    name.trim().length > 100 -> "The name can be at most 100 characters."
    phone.isNotBlank() && !Regex("^[0-9]{10}$").matches(phone.trim()) -> "Enter a 10-digit phone number, or leave it empty."
    else -> null
}

/** Problem with a person the admin is adding by hand, or null when it can be sent. */
fun newPersonProblem(name: String, email: String, phone: String, password: String): String? = when {
    name.isBlank() -> "Enter the person's name."
    name.trim().length > 100 -> "The name can be at most 100 characters."
    email.trim().length > 150 || !Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$").matches(email.trim()) -> "Enter a valid email address."
    phone.isNotBlank() && !Regex("^[0-9]{10}$").matches(phone.trim()) -> "Enter a 10-digit phone number, or leave it empty."
    password.isBlank() || password.codePointCount(0, password.length) < 12 -> "Use a starting password of at least 12 characters."
    password.toByteArray(Charsets.UTF_8).size > 72 -> "The starting password is too long. Use a shorter one."
    else -> null
}

data class AccountsUi(
    val kind: String = "faculty",
    val active: Boolean? = null,
    val query: String = "",
    val people: List<CollegePerson> = emptyList(),
    val editing: CollegePerson? = null,
    /** True while the admin fills in the "add a person" form (name and phone reuse the fields below). */
    val adding: Boolean = false,
    val email: String = "",
    val password: String = "",
    val name: String = "",
    val phone: String = "",
    val loading: Boolean = false,
    val loaded: Boolean = false,
    val busy: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
)

class CollegeAccountsViewModel(private val repo: CollegeAdminRepository, private val auth: () -> String,
                               private val lost: (Int) -> Unit) : ViewModel() {
    private val state = MutableStateFlow(AccountsUi())
    val ui = state.asStateFlow()

    fun load() = run(loading = true) {
        val s = state.value
        val people = repo.people(auth(), s.kind, s.active, s.query)
        state.update { it.copy(people = people, loaded = true) }
    }

    fun setKind(kind: String) { state.update { it.copy(kind = kind, editing = null, adding = false, password = "", notice = null) }; load() }

    fun startAdd() = state.update {
        it.copy(adding = true, editing = null, name = "", email = "", phone = "", password = "", error = null, notice = null)
    }
    fun cancelAdd() = state.update { it.copy(adding = false, name = "", email = "", phone = "", password = "", error = null) }
    fun changeEmail(v: String) = state.update { it.copy(email = v.trim().take(150), error = null) }
    fun changePassword(v: String) = state.update { it.copy(password = v.take(72), error = null) }

    fun create() {
        val s = state.value
        if (!s.adding) return
        newPersonProblem(s.name, s.email, s.phone, s.password)?.let { p -> state.update { it.copy(error = p) }; return }
        run {
            val created = repo.create(auth(), s.kind, s.name, s.email, s.phone, s.password)
            state.update { now ->
                val visible = now.active != false && now.query.isBlank()
                val people = if (!visible) now.people
                    else (now.people.filterNot { it.id == created.id } + created)
                        .sortedWith(compareByDescending<CollegePerson> { it.active }.thenBy { it.name.lowercase() })
                now.copy(people = people, adding = false, name = "", email = "", phone = "", password = "",
                    notice = "${created.name} can sign in now with ${created.email} and the starting password you chose. " +
                        "Tell them the password yourself; they can change it with “Forgot password?”. " +
                        "Set their department under ${if (now.kind == "faculty") "Faculty" else "Students"}.")
            }
        }
    }
    fun setActiveFilter(active: Boolean?) { state.update { it.copy(active = active) }; load() }
    fun setQuery(q: String) {
        state.update { it.copy(query = q.take(100)) }
        if (q.isBlank()) load()
    }

    fun edit(person: CollegePerson?) = state.update {
        it.copy(editing = person, adding = false, password = "", name = person?.name.orEmpty(), phone = person?.phone.orEmpty(), error = null, notice = null)
    }
    fun changeName(v: String) = state.update { it.copy(name = v.take(100), error = null) }
    fun changePhone(v: String) = state.update { it.copy(phone = v.filter(Char::isDigit).take(10), error = null) }

    fun save() {
        val s = state.value
        val person = s.editing ?: return
        personDetailsProblem(s.name, s.phone)?.let { p -> state.update { it.copy(error = p) }; return }
        run {
            val saved = repo.update(auth(), s.kind, person.id, s.name, s.phone)
            replace(saved, "Saved ${saved.name}.")
        }
    }

    fun setActive(active: Boolean) {
        val s = state.value
        val person = s.editing ?: return
        run {
            val saved = repo.setActive(auth(), s.kind, person.id, active)
            replace(saved, if (active) "${saved.name} can sign in again." else "${saved.name} is deactivated and can no longer sign in.")
        }
    }

    private fun replace(saved: CollegePerson, notice: String) = state.update { s ->
        val visible = s.active == null || s.active == saved.active
        s.copy(people = if (visible) s.people.map { if (it.id == saved.id) saved else it } else s.people.filterNot { it.id == saved.id },
            editing = null, notice = notice)
    }

    private fun run(loading: Boolean = false, block: suspend () -> Unit) {
        if (state.value.busy || state.value.loading) return
        state.update { it.copy(busy = !loading, loading = loading, error = null, notice = if (loading) it.notice else null) }
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val failure = e as? CollegeAdminFailure
                if (failure != null && (failure.status == 401 || failure.status == 403) && failure.code != "ACCESS_DENIED") lost(failure.status)
                state.update { it.copy(error = failure?.message ?: "Request failed. Check your connection and try again.") }
            } finally {
                state.update { it.copy(busy = false, loading = false) }
            }
        }
    }
}

private val ACCOUNT_KINDS = listOf("faculty", "students")
private val STATUS_FILTERS = listOf("active" to "Active", "deactivated" to "Deactivated")

@Composable
fun CollegeAccountsScreen(repo: CollegeAdminRepository, auth: () -> String, lost: (Int) -> Unit, exit: () -> Unit) {
    val owner = remember { object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() } }
    DisposableEffect(owner) { onDispose { owner.viewModelStore.clear() } }
    val vm = viewModel<CollegeAccountsViewModel>(viewModelStoreOwner = owner) { CollegeAccountsViewModel(repo, auth, lost) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    var confirm by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(vm) { if (!vm.ui.value.loaded) vm.load() }
    BackHandler { if (ui.adding) vm.cancelAdd() else if (ui.editing != null) vm.edit(null) else exit() }
    val person = ui.editing
    val faculty = ui.kind == "faculty"
    var showPassword by remember { mutableStateOf(false) }

    CampusPage(
        title = when {
            ui.adding -> if (faculty) "Add faculty member" else "Add student"
            else -> person?.name ?: "Accounts"
        },
        subtitle = when {
            ui.adding -> "They can sign in as soon as you create the account"
            person == null -> "Faculty and students, including deactivated accounts"
            else -> person.email
        },
        onBack = { if (ui.adding) vm.cancelAdd() else if (person != null) vm.edit(null) else exit() },
        backEnabled = !ui.busy,
        busy = ui.loading || ui.busy,
        // The list (per tab and status filter) and each person keep their own scroll position.
        stateKey = if (ui.adding) "add-${ui.kind}" else if (person != null) "edit-${person.id}" else "list-${ui.kind}-${ui.active}",
        error = ui.error,
        notice = ui.notice,
    ) {
        if (ui.adding) {
            item(key = "add-form") {
                InfoCard {
                    OutlinedTextField(ui.name, vm::changeName, label = { Text("Full name") }, singleLine = true,
                        enabled = !ui.busy, shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(ui.email, vm::changeEmail, label = { Text("Email address") }, singleLine = true,
                        enabled = !ui.busy, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                        supportingText = { Text("They sign in with this email. It can't be changed later.") },
                        shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(ui.phone, vm::changePhone, label = { Text("Phone (10 digits, optional)") }, singleLine = true,
                        enabled = !ui.busy, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                        shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(ui.password, vm::changePassword, label = { Text("Starting password") }, singleLine = true,
                        enabled = !ui.busy, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton({ showPassword = !showPassword }) {
                                Icon(if (showPassword) CampusIcons.Hide else CampusIcons.Eye,
                                    if (showPassword) "Hide password" else "Show password")
                            }
                        },
                        supportingText = { Text("At least 12 characters. It isn't emailed: tell them yourself. " +
                            "They can change it later with “Forgot password?”.") },
                        shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth())
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        SecondaryButton("Cancel", vm::cancelAdd, Modifier.weight(1f), enabled = !ui.busy)
                        PrimaryButton(if (ui.busy) "Creating…" else "Create account", vm::create, Modifier.weight(1f),
                            enabled = !ui.busy, icon = CampusIcons.Check)
                    }
                }
            }
            item(key = "add-note") {
                Text(if (faculty) "The account is ready at once, with no approval step. Then set their department and classes under Faculty."
                     else "The account is ready at once, with no join request. Then set their department and class under Students.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else if (person != null) {
            item(key = "status") {
                InfoCard {
                    StatusChip(if (person.active) "Active" else "Deactivated", if (person.active) Tone.Positive else Tone.Danger)
                    InfoRow("Email", person.email)
                    person.department?.let { InfoRow("Department", it) }
                    Text(if (person.active) "Can sign in." else "Can't sign in. Their history is kept.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item(key = "form") {
                InfoCard {
                    OutlinedTextField(ui.name, vm::changeName, label = { Text("Full name") }, singleLine = true,
                        enabled = !ui.busy, shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(ui.phone, vm::changePhone, label = { Text("Phone (10 digits, optional)") }, singleLine = true,
                        enabled = !ui.busy, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                        supportingText = { Text("The email can't be changed here because it's used to sign in.") },
                        shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth())
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        SecondaryButton("Cancel", { vm.edit(null) }, Modifier.weight(1f), enabled = !ui.busy)
                        PrimaryButton("Save", vm::save, Modifier.weight(1f), enabled = !ui.busy, icon = CampusIcons.Check)
                    }
                }
            }
            item(key = "access") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SectionHeader("Sign-in access")
                    if (person.active) SecondaryButton("Deactivate account", { confirm = false }, enabled = !ui.busy,
                        icon = CampusIcons.Hide, danger = true)
                    else SecondaryButton("Reactivate account", { confirm = true }, enabled = !ui.busy, icon = CampusIcons.Refresh)
                }
            }
        } else {
            item(key = "kind") {
                CampusTabs(listOf("Faculty", "Students"), ACCOUNT_KINDS.indexOf(ui.kind).coerceAtLeast(0)) {
                    vm.setKind(ACCOUNT_KINDS[it])
                }
            }
            item(key = "add") {
                PrimaryButton(if (faculty) "Add faculty member" else "Add student", vm::startAdd,
                    enabled = !ui.busy && !ui.loading, icon = CampusIcons.Plus)
            }
            item(key = "filters") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SearchField(ui.query, vm::setQuery, "Search by name or email", onSearch = vm::load)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ChoiceChip("Status", STATUS_FILTERS, when (ui.active) {
                            true -> "active"
                            false -> "deactivated"
                            null -> null
                        }) { vm.setActiveFilter(it?.let { key -> key == "active" }) }
                        Spacer(Modifier.weight(1f))
                        if (ui.query.isNotBlank()) TextButton(vm::load, enabled = !ui.loading) { Text("Search") }
                    }
                }
            }
            if (ui.loaded && ui.people.isEmpty() && ui.error == null) item(key = "empty") {
                when {
                    ui.query.isNotBlank() -> EmptyState("No matches", "Nobody matches your search.")
                    ui.active == false -> EmptyState("No deactivated accounts", "Everyone here can sign in.")
                    ui.kind == "faculty" -> EmptyState("No faculty accounts yet",
                        "Add a faculty member above, or they register in the app with your college code and you approve them under Faculty.")
                    else -> EmptyState("No student accounts yet",
                        "Add a student above, or they register in the app and ask to join your college. Approve them under Students.")
                }
            }
            items(ui.people, key = { "person-${it.id}" }) { p ->
                ListRow(p.name, subtitle = p.email,
                    meta = listOfNotNull(p.department, p.phone).joinToString(" · ").ifEmpty { "No department yet" },
                    icon = CampusIcons.Users,
                    chip = { StatusChip(if (p.active) "Active" else "Deactivated", if (p.active) Tone.Positive else Tone.Danger) },
                    // Rows can't be opened while a change is saving, as before.
                    onClick = { if (!ui.busy) vm.edit(p) })
            }
        }
    }

    confirm?.let { activate ->
        ConfirmDialog(
            title = if (activate) "Reactivate this account?" else "Deactivate this account?",
            body = if (activate) "They can sign in again with their existing password."
                   else "They're signed out and can't sign in. Their attendance, materials, assignments and enrollments are kept. You can reactivate them later.",
            confirm = if (activate) "Reactivate" else "Deactivate",
            onConfirm = { confirm = null; vm.setActive(activate) },
            onDismiss = { confirm = null },
            danger = !activate,
        )
    }
}
