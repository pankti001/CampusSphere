package com.campussphere.app.presentation.tutor

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.campussphere.app.data.remote.api.TutorMessage
import com.campussphere.app.ui.brand.*

/*
 * One tutor chat: the student's questions on the right, the tutor's answers on the left at full width (Markdown), and
 * the answer being written growing live at the bottom. The list stays at the newest message while the answer grows,
 * unless the student has scrolled up to read something else.
 */

@Composable
internal fun TutorChatPage(id: Long, vm: TutorViewModel, back: () -> Unit) {
    val detail = vm.chat?.takeIf { it.conversation.id == id }
    val conv = detail?.conversation
    val here = vm.streaming && vm.streamFor == id
    val messages = visibleMessages(detail?.messages.orEmpty(), if (here) vm.replacing else null)
    val pending = vm.pendingQuestion?.takeIf { here }
    val empty = detail != null && messages.isEmpty() && !here
    val count = (if (!vm.available) 1 else 0) + (if (detail == null) 1 else 0) + (if (empty) 1 else 0) +
        messages.size + (if (pending != null) 1 else 0) + (if (here) 1 else 0)
    val list = rememberLazyListState()

    // On opening, after sending and after reloading: show the newest message.
    LaunchedEffect(vm.scrollToEnd, count) {
        if (count > 0) {
            list.scrollToItem(count - 1)
            list.scrollBy(100_000f)
        }
    }
    // While the answer grows: follow it, but only if the student is looking at the bottom of the chat.
    LaunchedEffect(vm.grew) {
        if (!here) return@LaunchedEffect
        val info = list.layoutInfo
        val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: return@LaunchedEffect
        if (lastVisible >= info.totalItemsCount - 1) list.scrollBy(100_000f)
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
        CampusTopBar(conv?.title?.ifBlank { null } ?: "Chat", back,
            subtitle = conv?.let { tutorSubjectLabel(it.subjectCode, it.subject) } ?: "AI Tutor")
        Box(Modifier.fillMaxWidth().height(3.dp)) {
            if (vm.loading || vm.busy) LinearProgressIndicator(Modifier.fillMaxSize())
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (!vm.available) item(key = "chat-unavailable") { UnavailableBanner(vm) }
            if (detail == null) item(key = "chat-loading") {
                Text(if (vm.loading) "Loading the chat…" else "This chat isn't loaded.", Modifier.padding(vertical = 24.dp),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (empty) item(key = "chat-intro") { ChatIntro(conv?.subject, vm) }
            items(messages, key = { "tutor-msg-${it.id}" }) { m ->
                if (m.role == "STUDENT") QuestionBubble(m) else AnswerItem(m, messages, vm)
            }
            if (pending != null) item(key = "tutor-msg-pending") { QuestionBubble(pending) }
            if (here) item(key = "tutor-msg-writing") { WritingAnswer(vm) }
        }
        Composer(vm, ready = detail != null, streamingHere = here)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChatIntro(subject: String?, vm: TutorViewModel) {
    InfoCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(CampusIcons.Tutor, null, tint = MaterialTheme.colorScheme.primary)
            Text(if (subject.isNullOrBlank()) "Ask the AI tutor" else "Ask about $subject", style = MaterialTheme.typography.titleMedium)
        }
        Text(TUTOR_INTRO, style = MaterialTheme.typography.bodyMedium)
        Text("Try asking", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            tutorExamples(subject).forEach { example ->
                SuggestionChip(onClick = {
                    vm.level = example.level
                    vm.send(example.text, example.mode, example.level)
                }, label = { Text(example.text) }, enabled = vm.canAsk)
            }
        }
        CautionLine()
    }
}

@Composable
private fun QuestionBubble(m: TutorMessage) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Surface(Modifier.widthIn(max = 320.dp), color = scheme.primaryContainer, contentColor = scheme.onPrimaryContainer,
            shape = RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp)) {
            Text(m.text, Modifier.padding(horizontal = 12.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyLarge)
        }
        tutorQuestionCaption(m.mode, m.level)?.let {
            Text(it, Modifier.padding(horizontal = 6.dp), style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun TutorLabel() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(CampusIcons.Tutor, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
        Text("AI Tutor", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AnswerItem(m: TutorMessage, all: List<TutorMessage>, vm: TutorViewModel) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val failed = m.status == "FAILED"
    val last = canWriteAgain(all, m)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        TutorLabel()
        if (m.text.isNotBlank()) SelectionContainer { TutorMarkdown(m.text) }
        if (failed || m.status == "STOPPED") FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            StatusChip(if (failed) "Couldn't answer" else "Stopped", if (failed) Tone.Danger else Tone.Neutral)
        }
        CautionLine()
        FlowRow(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            if (m.text.isNotBlank()) TextButton({ copyText(context, m.text) }) { ButtonIcon(CampusIcons.Copy); Text("Copy") }
            if (canSaveNote(m)) {
                if (m.id in vm.savedAnswers) Row(Modifier.heightIn(min = 40.dp).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(CampusIcons.Check, null, Modifier.size(18.dp), tint = scheme.tertiary)
                    Spacer(Modifier.width(6.dp))
                    Text("Saved to My notes", style = MaterialTheme.typography.labelLarge, color = scheme.tertiary)
                } else TextButton({ vm.saveAnswer(m) }, enabled = vm.savingAnswer == null) {
                    ButtonIcon(CampusIcons.Plus)
                    Text(if (vm.savingAnswer == m.id) "Saving…" else "Save to My notes")
                }
            }
            if (last) TextButton({ vm.writeAgain() }, enabled = vm.canAsk) {
                ButtonIcon(CampusIcons.Refresh)
                Text(if (failed) "Retry" else "Write again")
            }
        }
    }
}

/** The answer while it is being written: it grows as pieces arrive. */
@Composable
private fun WritingAnswer(vm: TutorViewModel) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        TutorLabel()
        if (vm.streamText.isEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Column {
                    Text(if (vm.stopping) "Stopping…" else "Thinking…", style = MaterialTheme.typography.bodyMedium, color = muted)
                    Text("The first answer can take up to a minute.", style = MaterialTheme.typography.bodySmall, color = muted)
                }
            }
        } else {
            TutorMarkdown(vm.streamText)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                Text(if (vm.stopping) "Stopping…" else "Writing…", style = MaterialTheme.typography.labelMedium, color = muted)
            }
        }
        CautionLine()
    }
}

/** Error banner, level and quick-mode chips (they wrap), the question field and Send (Stop while an answer is written). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Composer(vm: TutorViewModel, ready: Boolean, streamingHere: Boolean) {
    val scheme = MaterialTheme.colorScheme
    Surface(tonalElevation = 2.dp, color = scheme.surfaceContainerLowest) {
        Column(Modifier.fillMaxWidth()) {
            HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.6f))
            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                vm.error?.let { message ->
                    MessageBanner(message, MessageKind.Error, actionLabel = if (vm.canRetry) "Retry" else "OK",
                        onAction = { if (vm.canRetry) vm.retryLast() else vm.dismissError() })
                }
                val chipsEnabled = !vm.streaming && ready
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TUTOR_LEVELS.forEach { (key, label) ->
                        FilterChip(selected = vm.level == key, onClick = { vm.level = key }, label = { Text(label) },
                            enabled = chipsEnabled)
                    }
                    FilterChip(selected = vm.mode == "EXPLAIN", onClick = { vm.mode = if (vm.mode == "EXPLAIN") "ASK" else "EXPLAIN" },
                        label = { Text("Explain a topic") }, enabled = chipsEnabled)
                    FilterChip(selected = vm.mode == "NOTES", onClick = { vm.mode = if (vm.mode == "NOTES") "ASK" else "NOTES" },
                        label = { Text("Make notes") }, enabled = chipsEnabled)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(value = vm.draft, onValueChange = { vm.draft = it.take(TUTOR_MAX_CHARS) },
                        modifier = Modifier.weight(1f), enabled = !vm.streaming && ready,
                        placeholder = { Text(tutorPlaceholder(vm.mode)) }, maxLines = 5, shape = MaterialTheme.shapes.large,
                        supportingText = if (vm.draft.length > TUTOR_MAX_CHARS - 200) ({
                            Text("${vm.draft.length}/$TUTOR_MAX_CHARS")
                        }) else null)
                    if (streamingHere) OutlinedButton({ vm.stop() }, enabled = !vm.stopping, shape = MaterialTheme.shapes.small) {
                        ButtonIcon(CampusIcons.Stop)
                        Text("Stop")
                    } else FilledIconButton({ vm.send() }, enabled = vm.canSend) { Icon(CampusIcons.Send, "Send") }
                }
            }
        }
    }
}
