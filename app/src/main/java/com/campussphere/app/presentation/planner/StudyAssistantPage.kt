package com.campussphere.app.presentation.planner

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.campussphere.app.data.remote.api.StudyActionCard
import com.campussphere.app.data.remote.api.StudyAssistantMessage
import com.campussphere.app.ui.brand.*

/*
 * Study planner phase 3: the study assistant chat. Everything shown comes from the server; an empty conversation shows
 * a short intro and the server's suggestions. The assistant only proposes changes as cards: nothing changes until the
 * student taps Confirm on a card.
 */

/** A page of the planner back stack with its own layout, so the list can stay at the newest message. */
@Composable
internal fun StudyAssistantPage(a: StudyAssistantState, onBack: () -> Unit, backEnabled: Boolean, openPlan: (Long) -> Unit) {
    var confirmClear by remember { mutableStateOf(false) }
    val rows = remember(a.messages) { assistantRows(a.messages) }
    val showLoading = !a.loaded && a.loading
    val empty = a.loaded && a.messages.isEmpty()
    val count = (if (showLoading) 1 else 0) + (if (empty) 1 else 0) + rows.size + (if (a.sending) 1 else 0)
    val list = rememberLazyListState()
    // On first load, after new messages and when "Thinking…" appears: show the newest line.
    LaunchedEffect(a.appended, a.sending) { if (count > 0) list.animateScrollToItem(count - 1) }

    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
        CampusTopBar("Study assistant", onBack, subtitle = "Nothing changes until you confirm", backEnabled = backEnabled) {
            TextButton({ confirmClear = true }, enabled = !a.busy && a.messages.isNotEmpty()) { Text("Clear") }
        }
        Box(Modifier.fillMaxWidth().height(3.dp)) {
            if (a.loading || a.acting != null || a.clearing) LinearProgressIndicator(Modifier.fillMaxSize())
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (showLoading) item(key = "assistant-loading") {
                Text("Loading the conversation…", Modifier.fillMaxWidth().padding(vertical = 24.dp),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (empty) item(key = "assistant-intro") { Intro(a) }
            items(rows, key = { it.key }) { row ->
                when (row) {
                    is AssistantRow.Day -> Box(Modifier.fillMaxWidth().padding(top = 6.dp), contentAlignment = Alignment.Center) {
                        StatusChip(row.label, Tone.Neutral)
                    }
                    is AssistantRow.Message -> MessageItem(row.message, a, openPlan)
                }
            }
            if (a.sending) item(key = "assistant-thinking") { Thinking() }
        }
        Composer(a)
    }

    if (confirmClear) ConfirmDialog("Clear the conversation?", "Anything waiting for your OK is cancelled.", "Clear",
        onConfirm = { confirmClear = false; a.clear() }, onDismiss = { confirmClear = false }, danger = true)
}

@Composable
private fun Intro(a: StudyAssistantState) {
    InfoCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(CampusIcons.Assistant, null, tint = MaterialTheme.colorScheme.primary)
            Text("Study assistant", style = MaterialTheme.typography.titleMedium)
        }
        Text(ASSISTANT_INTRO, style = MaterialTheme.typography.bodyMedium)
        if (a.suggestions.isNotEmpty()) {
            Text("Try asking", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SuggestionChips(a.suggestions, enabled = !a.busy) { a.send(it) }
        }
    }
}

/** The server's suggestions as chips that wrap onto new lines. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SuggestionChips(suggestions: List<String>, enabled: Boolean, onPick: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        suggestions.forEach { s -> SuggestionChip(onClick = { onPick(s) }, label = { Text(s) }, enabled = enabled) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MessageItem(m: StudyAssistantMessage, a: StudyAssistantState, openPlan: (Long) -> Unit) {
    val mine = m.role == "STUDENT"
    val text = m.text?.trim().orEmpty()
    val card = m.action
    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (mine) Alignment.End else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (m.kind == "ACTION" && card != null) {
            if (text.isNotEmpty() && text != card.summary.trim()) Bubble(text, m, mine)
            ActionCardView(card, m, a)
        } else if (text.isNotEmpty()) Bubble(text, m, mine)

        val planId = m.planId
        if (m.kind == "PLAN" && planId != null) {
            SecondaryButton("Open suggested plan", { openPlan(planId) }, Modifier.widthIn(max = 320.dp), icon = CampusIcons.Calendar)
        }
        val choices = m.choices.orEmpty().filter { it.text.isNotBlank() }
        if (!mine && choices.isNotEmpty()) {
            FlowRow(Modifier.widthIn(max = 340.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                choices.forEach { c ->
                    OutlinedButton({ a.send(c.text) }, enabled = !a.busy, shape = MaterialTheme.shapes.small) {
                        Text(c.label.ifBlank { c.text })
                    }
                }
            }
        }
        if (!mine) understoodCaption(m.understoodBy)?.let {
            Text(it, Modifier.padding(horizontal = 6.dp), style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun Bubble(text: String, m: StudyAssistantMessage, mine: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val (container, content) = when {
        mine -> scheme.primaryContainer to scheme.onPrimaryContainer
        m.kind == "RESULT" -> scheme.tertiaryContainer to scheme.onTertiaryContainer
        m.kind == "ERROR" -> scheme.errorContainer to scheme.onErrorContainer
        else -> scheme.surfaceContainerHigh to scheme.onSurface
    }
    Surface(color = container, contentColor = content, modifier = Modifier.widthIn(max = 320.dp),
        shape = if (mine) RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp) else RoundedCornerShape(18.dp, 18.dp, 18.dp, 4.dp)) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val icon = when {
                mine -> null
                m.kind == "RESULT" -> CampusIcons.Check
                m.kind == "ERROR" -> CampusIcons.Warning
                else -> null
            }
            if (icon != null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(icon, null, Modifier.padding(top = 2.dp).size(18.dp))
                Text(text, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyLarge)
            } else Text(text, style = MaterialTheme.typography.bodyLarge)
            val time = assistantTime(m.createdAt)
            if (time.isNotEmpty()) Text(time, Modifier.align(Alignment.End), style = MaterialTheme.typography.labelSmall,
                color = content.copy(alpha = 0.7f))
        }
    }
}

/** A proposed change. Only "Confirm" makes it; until then nothing on the planner changes. */
@Composable
private fun ActionCardView(card: StudyActionCard, m: StudyAssistantMessage, a: StudyAssistantState) {
    val scheme = MaterialTheme.colorScheme
    val pending = card.status == "PENDING"
    Surface(Modifier.widthIn(max = 340.dp).fillMaxWidth(), shape = MaterialTheme.shapes.medium,
        color = scheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, if (pending) scheme.primary.copy(alpha = 0.6f) else scheme.outlineVariant.copy(alpha = 0.7f))) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(actionCardTitle(card.summary).ifEmpty { "Proposed change" }, Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                StatusChip(actionStatusLabel(card.status), actionStatusTone(card.status))
            }
            val body = actionCardBody(card.summary)
            if (body.isNotEmpty()) Text(body, style = MaterialTheme.typography.bodyMedium)
            if (pending) {
                Text("Nothing changes until you tap Confirm.", style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant)
                actionExpiresText(card.expiresAt)?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SecondaryButton("Cancel", { a.cancel(card.token) }, Modifier.weight(1f), enabled = !a.busy)
                    PrimaryButton("Confirm", { a.confirm(card.token) }, Modifier.weight(1f), enabled = !a.busy,
                        icon = CampusIcons.Check)
                }
            } else card.result?.trim()?.takeIf { it.isNotEmpty() }?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium)
            }
            val time = assistantTime(m.createdAt)
            if (time.isNotEmpty()) Text(time, Modifier.align(Alignment.End), style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun Thinking() {
    Row(Modifier.padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        Column {
            Text("Thinking…", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("The first answer can take a little while.", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Error banner (with Retry), the optional suggestions and the message field. */
@Composable
private fun Composer(a: StudyAssistantState) {
    var showSuggestions by rememberSaveable { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    Surface(tonalElevation = 2.dp, color = scheme.surfaceContainerLowest) {
        Column(Modifier.fillMaxWidth()) {
            HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.6f))
            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                a.error?.let { message ->
                    MessageBanner(message, MessageKind.Error, actionLabel = if (a.canRetry) "Retry" else "OK",
                        onAction = { if (a.canRetry) a.retryLast() else a.dismissError() }, enabled = !a.busy)
                }
                if (a.messages.isNotEmpty() && a.suggestions.isNotEmpty()) {
                    TextButton({ showSuggestions = !showSuggestions }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                        Text(if (showSuggestions) "Hide suggestions" else "Suggestions")
                    }
                    if (showSuggestions) SuggestionChips(a.suggestions, enabled = !a.busy) {
                        showSuggestions = false
                        a.send(it)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedTextField(value = a.draft, onValueChange = { a.draft = it.take(ASSISTANT_MAX_CHARS) },
                        modifier = Modifier.weight(1f), placeholder = { Text("Ask the study assistant") }, maxLines = 4,
                        shape = MaterialTheme.shapes.large,
                        supportingText = if (a.draft.length > ASSISTANT_MAX_CHARS - 100) ({
                            Text("${a.draft.length}/$ASSISTANT_MAX_CHARS")
                        }) else null)
                    FilledIconButton({ a.send() }, enabled = a.canSend) {
                        if (a.sending) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        else Icon(CampusIcons.Send, "Send")
                    }
                }
            }
        }
    }
}
