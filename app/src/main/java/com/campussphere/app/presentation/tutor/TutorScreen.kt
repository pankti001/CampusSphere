package com.campussphere.app.presentation.tutor

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.campussphere.app.data.remote.api.TutorConversation
import com.campussphere.app.data.remote.api.TutorNote
import com.campussphere.app.data.repository.TUTOR_UNAVAILABLE_TEXT
import com.campussphere.app.data.repository.TutorRepository
import com.campussphere.app.ui.brand.*

/*
 * The AI Personal Tutor: chats (TutorChatPage.kt), My notes and a note page. Back goes to the previous tutor page; from
 * the first page it leaves the tutor. Each page keeps its own scroll position.
 */

/**
 * [explain] is a request from the study planner (explain a topic of a subject): the tutor then opens straight into a
 * new chat for it, and Back from that chat leaves the tutor. [onExplainUsed] is called once the request is taken, so it
 * is not sent again.
 */
@Composable
fun TutorScreen(repo: TutorRepository, auth: () -> String, lost: (Int) -> Unit, explain: TutorExplain? = null,
                onExplainUsed: () -> Unit = {}, exit: () -> Unit) {
    val owner = remember { object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() } }
    DisposableEffect(owner) { onDispose { owner.viewModelStore.clear() } }
    val vm = viewModel<TutorViewModel>(viewModelStoreOwner = owner) { TutorViewModel(repo, auth, lost) }
    LaunchedEffect(vm) {
        vm.open(explain)
        if (explain != null) onExplainUsed()
    }
    val dialogs = remember { TutorDialogs() }
    val back: () -> Unit = { if (!vm.back()) exit() }
    BackHandler { back() }

    ScreenSwitch(vm.page) { page ->
        when (page) {
            TutorPage.Home -> HomePage(vm, back, dialogs)
            is TutorPage.Chat -> TutorChatPage(page.id, vm, back)
            TutorPage.Notes -> NotesPage(vm, back)
            is TutorPage.Note -> NotePage(page.id, vm, back, dialogs)
        }
    }
    TutorDialogsHost(vm, dialogs)
}

// ---- Home: the list of chats ----

@Composable
private fun HomePage(vm: TutorViewModel, back: () -> Unit, dialogs: TutorDialogs) {
    CampusPage(
        title = "AI Tutor", onBack = back, subtitle = "Ask about your subjects", stateKey = "tutor-home",
        busy = vm.loading || vm.busy, error = vm.error, onRetry = if (vm.canRetry) ({ vm.retryLast() }) else null,
        notice = vm.notice,
        actions = { TextButton({ vm.openNotes() }) { Text("My notes") } },
    ) {
        if (!vm.available) item(key = "tutor-unavailable") { UnavailableBanner(vm) }
        item(key = "tutor-new") {
            PrimaryButton("New chat", { dialogs.picker = true }, enabled = !vm.busy, icon = CampusIcons.Plus)
        }
        val list = vm.conversations
        when {
            list == null -> if (vm.loading && vm.error == null) item(key = "tutor-loading") { MutedLine("Loading your chats…") }
            list.isEmpty() -> item(key = "tutor-empty") {
                EmptyState("No chats yet", "The AI tutor can answer questions about your subjects, explain a topic step by " +
                    "step and make revision notes you can keep in My notes. Tap New chat to start.")
            }
            else -> {
                item(key = "tutor-chats-head") { SectionHeader("Your chats") }
                items(list, key = { "tutor-chat-${it.id}" }) { c -> ConversationRow(c, vm, dialogs) }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun ConversationRow(c: TutorConversation, vm: TutorViewModel, dialogs: TutorDialogs) {
    var menu by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.medium
    Surface(Modifier.fillMaxWidth().clip(shape).combinedClickable(enabled = !vm.busy, onLongClick = { menu = true },
        onClick = { vm.openChat(c.id) }), shape = shape, color = scheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.7f))) {
        Row(Modifier.padding(start = 14.dp, end = 4.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(c.title.ifBlank { "Chat" }, style = MaterialTheme.typography.titleSmall, maxLines = 2,
                    overflow = TextOverflow.Ellipsis)
                c.preview?.let { plainPreview(it) }?.takeIf { it.isNotBlank() }?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = 2,
                        overflow = TextOverflow.Ellipsis)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    StatusChip(c.subjectCode?.takeIf { it.isNotBlank() } ?: "General",
                        if (c.subjectCode.isNullOrBlank()) Tone.Neutral else Tone.Accent)
                    val time = tutorRelativeTime(c.updatedAt)
                    if (time.isNotEmpty()) Text(time, Modifier.padding(top = 3.dp), style = MaterialTheme.typography.bodySmall,
                        color = scheme.outline)
                }
            }
            Box {
                IconButton({ menu = true }, enabled = !vm.busy) { Icon(CampusIcons.More, "More options") }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text("Rename") }, {
                        menu = false
                        dialogs.renameText = c.title
                        dialogs.renameChat = c
                    }, leadingIcon = { Icon(CampusIcons.Edit, null) })
                    DropdownMenuItem({ Text("Delete") }, {
                        menu = false
                        dialogs.deleteChat = c
                    }, leadingIcon = { Icon(CampusIcons.Trash, null) })
                }
            }
        }
    }
}

// ---- My notes ----

@Composable
private fun NotesPage(vm: TutorViewModel, back: () -> Unit) {
    CampusPage(
        title = "My notes", onBack = back, subtitle = "Saved from the AI tutor", stateKey = "tutor-notes",
        busy = vm.loading || vm.busy, error = vm.error, onRetry = if (vm.canRetry) ({ vm.retryLast() }) else null,
        notice = vm.notice,
    ) {
        val list = vm.notes
        when {
            list == null -> if (vm.loading && vm.error == null) item(key = "notes-loading") { MutedLine("Loading your notes…") }
            list.isEmpty() -> item(key = "notes-empty") {
                EmptyState("No notes yet", "Tap \"Save to My notes\" under a tutor answer to keep it here.")
            }
            else -> items(list, key = { "tutor-note-${it.id}" }) { n ->
                ListRow(n.title.ifBlank { "Note" }, subtitle = tutorSubjectLabel(n.subjectCode, n.subject),
                    meta = tutorRelativeTime(n.updatedAt).takeIf { it.isNotEmpty() }?.let { "Updated $it" },
                    icon = CampusIcons.File, onClick = { vm.openNote(n) })
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NotePage(id: Long, vm: TutorViewModel, back: () -> Unit, dialogs: TutorDialogs) {
    val n = vm.note?.takeIf { it.id == id }
    val context = LocalContext.current
    CampusPage(
        title = n?.title?.ifBlank { null } ?: "Note", onBack = back, stateKey = "tutor-note-$id",
        subtitle = n?.let { note ->
            listOfNotNull(tutorSubjectLabel(note.subjectCode, note.subject),
                tutorRelativeTime(note.updatedAt).takeIf { it.isNotEmpty() }?.let { "Updated $it" }).joinToString(" · ")
        },
        busy = vm.loading || vm.busy, error = vm.error, onRetry = if (vm.canRetry) ({ vm.retryLast() }) else null,
        notice = vm.notice,
    ) {
        if (n == null) {
            if (vm.loading && vm.error == null) item(key = "note-loading") { MutedLine("Loading the note…") }
            return@CampusPage
        }
        item(key = "note-actions") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton({ copyText(context, n.body) }) { ButtonIcon(CampusIcons.Copy); Text("Copy") }
                TextButton({ dialogs.renameText = n.title; dialogs.renameNote = n }, enabled = !vm.busy) {
                    ButtonIcon(CampusIcons.Edit); Text("Rename")
                }
                TextButton({ dialogs.deleteNote = n }, enabled = !vm.busy,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                    ButtonIcon(CampusIcons.Trash); Text("Delete")
                }
            }
        }
        item(key = "note-body") {
            InfoCard {
                SelectionContainer { TutorMarkdown(n.body) }
                CautionLine()
            }
        }
    }
}

// ---- Dialogs ----

/** Which tutor dialog is open. */
@Stable
internal class TutorDialogs {
    var picker by mutableStateOf(false)
    var renameChat by mutableStateOf<TutorConversation?>(null)
    var deleteChat by mutableStateOf<TutorConversation?>(null)
    var renameNote by mutableStateOf<TutorNote?>(null)
    var deleteNote by mutableStateOf<TutorNote?>(null)
    var renameText by mutableStateOf("")
}

@Composable
private fun TutorDialogsHost(vm: TutorViewModel, d: TutorDialogs) {
    if (d.picker) SubjectPicker(vm, onPick = { subjectId -> d.picker = false; vm.newChat(subjectId) },
        onDismiss = { d.picker = false })
    d.renameChat?.let { c ->
        RenameDialog("Rename chat", "Chat title", d.renameText, { d.renameText = it }, unchanged = d.renameText.trim() == c.title,
            onSave = { d.renameChat = null; vm.renameChat(c, d.renameText) }, onDismiss = { d.renameChat = null })
    }
    d.deleteChat?.let { c ->
        ConfirmDialog("Delete this chat?", "\"${c.title}\" and its answers are removed for good. Notes you saved from it stay in My notes.",
            "Delete", { d.deleteChat = null; vm.deleteChat(c) }, { d.deleteChat = null }, danger = true)
    }
    d.renameNote?.let { n ->
        RenameDialog("Rename note", "Note title", d.renameText, { d.renameText = it }, unchanged = d.renameText.trim() == n.title,
            onSave = { d.renameNote = null; vm.renameNote(n, d.renameText) }, onDismiss = { d.renameNote = null })
    }
    d.deleteNote?.let { n ->
        ConfirmDialog("Delete this note?", "\"${n.title}\" is removed from My notes for good.", "Delete",
            { d.deleteNote = null; vm.deleteNote(n) }, { d.deleteNote = null }, danger = true)
    }
}

@Composable
private fun RenameDialog(title: String, label: String, text: String, onText: (String) -> Unit, unchanged: Boolean,
                         onSave: () -> Unit, onDismiss: () -> Unit) {
    val problem = tutorTitleProblem(text)
    ConfirmDialog(title, "Give it a name you'll recognise.", "Save", onConfirm = onSave, onDismiss = onDismiss,
        confirmEnabled = problem == null && !unchanged) {
        OutlinedTextField(text, { onText(it.take(TUTOR_TITLE_MAX)) }, Modifier.fillMaxWidth(), label = { Text(label) },
            singleLine = true, supportingText = if (problem != null) ({ Text(problem) }) else null)
    }
}

/** "New chat": General, or one of the subjects the server listed. */
@Composable
private fun SubjectPicker(vm: TutorViewModel, onPick: (Long?) -> Unit, onDismiss: () -> Unit) {
    val subjects = vm.status?.subjects.orEmpty()
    AlertDialog(onDismissRequest = onDismiss, title = { Text("New chat") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Choose a subject so answers stay on topic, or General for anything else.",
                    style = MaterialTheme.typography.bodyMedium)
                ListRow("General", subtitle = "Any question about your studies", icon = CampusIcons.Chat, onClick = { onPick(null) })
                subjects.forEach { s ->
                    ListRow(s.name, subtitle = s.code, icon = CampusIcons.Book, onClick = { onPick(s.id) })
                }
                if (vm.status == null) Text("Your subjects aren't loaded yet. You can still start a general chat.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onDismiss) { Text("Cancel") } })
}

// ---- Shared parts ----

@Composable
internal fun UnavailableBanner(vm: TutorViewModel) {
    MessageBanner(TUTOR_UNAVAILABLE_TEXT, MessageKind.Info, actionLabel = "Check again", onAction = { vm.recheck() })
}

/** The small reminder under every tutor answer and note. */
@Composable
internal fun CautionLine(modifier: Modifier = Modifier) {
    Text(TUTOR_CAUTION, modifier, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun ButtonIcon(icon: androidx.compose.ui.graphics.vector.ImageVector) {
    Icon(icon, null, Modifier.size(18.dp))
    Spacer(Modifier.width(6.dp))
}

@Composable
private fun MutedLine(text: String) {
    Text(text, Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Copies [text] to the clipboard. Android 13 and later confirm it themselves; older versions get a short message. */
internal fun copyText(context: Context, text: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText("CampusSphere AI Tutor", text))
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
}
