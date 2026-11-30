package com.campussphere.app.presentation.tutor

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp

/*
 * A small Markdown renderer for tutor answers and notes (no library). Supported: # / ## / ### headings, paragraphs,
 * **bold**, *italic* / _italic_, `code`, bullet lists (- or *), numbered lists (1.), fenced code blocks, horizontal
 * rules and tables (a header row, a "| --- |" line, then rows). Text that is still streaming is safe: an unclosed ```
 * or ** shows as plain text until it is closed, and a table row shows as text until its "| --- |" line arrives.
 *
 * Parsing is pure (unit tested); [TutorMarkdown] only draws the result.
 */

/** A run of text with its style. */
data class MdSpan(val text: String, val bold: Boolean = false, val italic: Boolean = false, val code: Boolean = false)

sealed interface MdBlock {
    /** level 1–3 (#### and deeper show as level 3). */
    data class Heading(val level: Int, val spans: List<MdSpan>) : MdBlock
    data class Paragraph(val spans: List<MdSpan>) : MdBlock
    /** One list line: [marker] is "•" or "3."; [indent] is the nesting depth (0 at the left). */
    data class Item(val marker: String, val indent: Int, val spans: List<MdSpan>) : MdBlock
    /** A closed fenced code block, lines kept as written. */
    data class Code(val text: String, val language: String?) : MdBlock
    /** Text shown exactly as written, such as a code fence that hasn't been closed yet. */
    data class Plain(val text: String) : MdBlock
    data object Rule : MdBlock
    /** A table: the header cells, then each row's cells (rows may have fewer or more cells than the header). */
    data class Table(val header: List<List<MdSpan>>, val rows: List<List<List<MdSpan>>>) : MdBlock
}

private val TABLE_SEPARATOR = Regex("""^\s*\|?\s*:?-{3,}:?\s*(\|\s*:?-{3,}:?\s*)*\|?\s*$""")

/** A one-line preview of Markdown for lists: heading marks, emphasis marks, code ticks and table bars removed. */
fun plainPreview(markdown: String): String = markdown
    .replace(Regex("""(?m)^\s{0,3}#{1,6}\s+"""), "")
    .replace(Regex("""(?m)^\s*\|?\s*:?-{3,}.*$"""), "")
    .replace(Regex("""\*\*|__|`+"""), "")
    .replace(Regex("""(?<![\w*])[*_](?=\S)|(?<=\S)[*_](?![\w*])"""), "")
    .replace('|', ' ')
    .replace(Regex("""\s+"""), " ")
    .trim()

/** The cells of one table line: "| a | b |" -> [a, b]. */
internal fun tableCells(line: String): List<String> {
    var t = line.trim()
    if (t.startsWith("|")) t = t.drop(1)
    if (t.endsWith("|")) t = t.dropLast(1)
    return t.split("|").map { it.trim() }
}

private val HEADING = Regex("""^ {0,3}(#{1,6})\s+(.*?)(?:\s+#+)?\s*$""")
private val RULE = Regex("""^ {0,3}([-*_])(\s*\1){2,}\s*$""")
private val BULLET = Regex("""^(\s*)[-*+]\s+(.*)$""")
private val NUMBERED = Regex("""^(\s*)(\d{1,9})[.)]\s+(.*)$""")
private val FENCE = Regex("""^\s*```(.*)$""")

/** Splits Markdown into blocks. */
fun parseMarkdown(text: String): List<MdBlock> {
    val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
    val blocks = mutableListOf<MdBlock>()
    val paragraph = mutableListOf<String>()
    // The list item being built, so lines indented under it continue it.
    var item: Triple<String, Int, StringBuilder>? = null

    fun flushParagraph() {
        if (paragraph.isNotEmpty()) blocks += MdBlock.Paragraph(parseInline(paragraph.joinToString(" ")))
        paragraph.clear()
    }
    fun flushItem() {
        item?.let { (marker, indent, body) -> blocks += MdBlock.Item(marker, indent, parseInline(body.toString().trim())) }
        item = null
    }
    fun flush() { flushParagraph(); flushItem() }

    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        val fence = FENCE.find(line)
        if (fence != null) {
            flush()
            val close = (i + 1 until lines.size).firstOrNull { lines[it].trim().startsWith("```") }
            if (close == null) {
                // Not closed yet (still streaming): show the rest exactly as written.
                blocks += MdBlock.Plain(lines.subList(i, lines.size).joinToString("\n").trimEnd())
                break
            }
            val indent = line.length - line.trimStart().length
            val code = lines.subList(i + 1, close).joinToString("\n") { l ->
                // Lines inside a fence that is itself indented lose the same indent.
                var cut = 0
                while (cut < indent && cut < l.length && l[cut] == ' ') cut++
                l.substring(cut)
            }
            blocks += MdBlock.Code(code, fence.groupValues[1].trim().ifEmpty { null })
            i = close + 1
            continue
        }
        if (line.isBlank()) { flush(); i++; continue }

        // A table needs its "| --- |" line; until that arrives (while streaming) the row shows as plain text.
        if (line.trim().startsWith("|") && i + 1 < lines.size && TABLE_SEPARATOR.matches(lines[i + 1])) {
            flush()
            val header = tableCells(line).map { parseInline(it) }
            var j = i + 2
            val rows = mutableListOf<List<List<MdSpan>>>()
            while (j < lines.size && lines[j].trim().startsWith("|")) {
                rows += tableCells(lines[j]).map { parseInline(it) }
                j++
            }
            blocks += MdBlock.Table(header, rows)
            i = j
            continue
        }

        val heading = HEADING.find(line)
        val bullet = BULLET.find(line)
        val numbered = NUMBERED.find(line)
        when {
            heading != null -> {
                flush()
                blocks += MdBlock.Heading(heading.groupValues[1].length.coerceAtMost(3), parseInline(heading.groupValues[2]))
            }
            RULE.matches(line) -> { flush(); blocks += MdBlock.Rule }
            bullet != null -> {
                flush()
                item = Triple("•", indentLevel(bullet.groupValues[1]), StringBuilder(bullet.groupValues[2]))
            }
            numbered != null -> {
                flush()
                item = Triple("${numbered.groupValues[2].toLong()}.", indentLevel(numbered.groupValues[1]),
                    StringBuilder(numbered.groupValues[3]))
            }
            item != null -> {
                // A line straight after a list item (indented under it or not) continues that item.
                item?.third?.append(' ')?.append(line.trim())
            }
            else -> paragraph += line.trim()
        }
        i++
    }
    flush()
    return blocks
}

/** Two spaces (or a tab) of indent is one level of nesting. */
private fun indentLevel(space: String): Int = (space.replace("\t", "    ").length / 2).coerceAtMost(4)

/**
 * Splits one line of Markdown into styled runs. A marker without its closing partner (for example `**bold` while the
 * answer is still arriving) stays as plain text. Adjacent runs with the same style are joined.
 */
fun parseInline(text: String): List<MdSpan> {
    val out = mutableListOf<MdSpan>()
    inline(text, bold = false, italic = false, out)
    return merge(out)
}

private fun inline(s: String, bold: Boolean, italic: Boolean, out: MutableList<MdSpan>) {
    val plain = StringBuilder()
    fun flushPlain() {
        if (plain.isNotEmpty()) out += MdSpan(plain.toString(), bold = bold, italic = italic)
        plain.setLength(0)
    }
    var i = 0
    while (i < s.length) {
        val c = s[i]
        // A backslash before punctuation shows that character as it is.
        if (c == '\\' && i + 1 < s.length && s[i + 1] in "\\`*_#-+.!()[]{}") {
            plain.append(s[i + 1]); i += 2; continue
        }
        if (c == '`') {
            val end = s.indexOf('`', i + 1)
            if (end > i + 1) {
                flushPlain()
                out += MdSpan(s.substring(i + 1, end), bold = bold, italic = italic, code = true)
                i = end + 1
                continue
            }
        }
        if ((c == '*' || c == '_') && i + 1 < s.length && s[i + 1] == c) {
            val delim = "$c$c"
            val end = if (opens(s, i, 2, c)) findCloser(s, delim, i + 2) else -1
            if (end > 0) {
                flushPlain()
                inline(s.substring(i + 2, end), bold = true, italic = italic, out)
                i = end + 2
                continue
            }
            plain.append(delim); i += 2; continue
        }
        if (c == '*' || c == '_') {
            val end = if (opens(s, i, 1, c)) findCloser(s, c.toString(), i + 1) else -1
            if (end > 0) {
                flushPlain()
                inline(s.substring(i + 1, end), bold = bold, italic = true, out)
                i = end + 1
                continue
            }
        }
        plain.append(c)
        i++
    }
    flushPlain()
}

/** An opening marker must be followed by text, and `_` must not sit inside a word (snake_case stays as it is). */
private fun opens(s: String, at: Int, width: Int, c: Char): Boolean {
    val next = s.getOrNull(at + width) ?: return false
    if (next.isWhitespace()) return false
    if (c == '_' && at > 0 && s[at - 1].isLetterOrDigit()) return false
    return true
}

/** Where the closing marker starts, or -1. Text inside `code` is skipped; a single * that is part of ** is skipped. */
private fun findCloser(s: String, delim: String, from: Int): Int {
    var j = from
    while (j <= s.length - delim.length) {
        val ch = s[j]
        if (ch == '`') {
            val end = s.indexOf('`', j + 1)
            if (end > j) { j = end + 1; continue }
        }
        if (s.startsWith(delim, j)) {
            if (delim.length == 1 && j + 1 < s.length && s[j + 1] == delim[0]) { j += 2; continue }
            val closesText = j > from && !s[j - 1].isWhitespace()
            // In a run like "***" the closing ** is the last two, so "**very *important***" keeps the inner italic.
            var end = j
            if (delim.length == 2) while (end + 2 < s.length && s[end + 2] == delim[0]) end++
            val afterOk = delim[0] != '_' || s.getOrNull(end + delim.length)?.isLetterOrDigit() != true
            if (closesText && afterOk) return end
        }
        j++
    }
    return -1
}

private fun merge(spans: List<MdSpan>): List<MdSpan> {
    val out = mutableListOf<MdSpan>()
    for (span in spans) {
        if (span.text.isEmpty()) continue
        val last = out.lastOrNull()
        if (last != null && last.bold == span.bold && last.italic == span.italic && last.code == span.code) {
            out[out.size - 1] = last.copy(text = last.text + span.text)
        } else out += span
    }
    return out
}

/** The plain text of a list of runs (markers removed), used by tests and for accessibility. */
fun spansText(spans: List<MdSpan>): String = spans.joinToString("") { it.text }

// ---- Drawing ----

private fun annotated(spans: List<MdSpan>, codeBackground: Color): AnnotatedString = buildAnnotatedString {
    spans.forEach { span ->
        withStyle(SpanStyle(
            fontWeight = if (span.bold) FontWeight.Bold else null,
            fontStyle = if (span.italic) FontStyle.Italic else null,
            fontFamily = if (span.code) FontFamily.Monospace else null,
            background = if (span.code) codeBackground else Color.Unspecified,
        )) { append(span.text) }
    }
}

/** Draws [text] as Markdown. Re-parses only when the text changes, so a growing answer stays cheap. */
@Composable
fun TutorMarkdown(text: String, modifier: Modifier = Modifier, textStyle: TextStyle = MaterialTheme.typography.bodyLarge) {
    val blocks = remember(text) { parseMarkdown(text) }
    val scheme = MaterialTheme.colorScheme
    val codeBackground = scheme.surfaceContainerHighest
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        blocks.forEach { block ->
            when (block) {
                is MdBlock.Heading -> Text(annotated(block.spans, codeBackground), Modifier.padding(top = 4.dp),
                    style = when (block.level) {
                        1 -> MaterialTheme.typography.titleLarge
                        2 -> MaterialTheme.typography.titleMedium
                        else -> MaterialTheme.typography.titleSmall
                    }, fontWeight = FontWeight.SemiBold)
                is MdBlock.Paragraph -> Text(annotated(block.spans, codeBackground), style = textStyle)
                is MdBlock.Item -> Row(Modifier.padding(start = (block.indent * 16).dp)) {
                    Text(block.marker, Modifier.widthIn(min = 18.dp).padding(end = 6.dp), style = textStyle,
                        color = scheme.primary)
                    Text(annotated(block.spans, codeBackground), Modifier.weight(1f), style = textStyle)
                }
                is MdBlock.Code -> Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small, color = codeBackground) {
                    // Only code scrolls sideways, so long lines keep their shape.
                    Box(Modifier.horizontalScroll(rememberScrollState()).padding(12.dp)) {
                        Text(block.text, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace,
                            softWrap = false)
                    }
                }
                is MdBlock.Plain -> Text(block.text, style = textStyle)
                MdBlock.Rule -> HorizontalDivider(Modifier.padding(vertical = 4.dp), color = scheme.outlineVariant)
                is MdBlock.Table -> {
                    val columns = maxOf(block.header.size, block.rows.maxOfOrNull { it.size } ?: 0).coerceAtLeast(1)
                    // Equal columns that fit a phone for 2-3 columns; wider tables scroll sideways as one piece.
                    val cell = when (columns) { 1 -> 280.dp; 2 -> 150.dp; 3 -> 110.dp; else -> 100.dp }
                    Surface(shape = MaterialTheme.shapes.small, color = Color.Transparent,
                        border = androidx.compose.foundation.BorderStroke(1.dp, scheme.outlineVariant)) {
                        Column(Modifier.horizontalScroll(rememberScrollState())) {
                            Row(Modifier.background(codeBackground)) {
                                for (c in 0 until columns) Text(annotated(block.header.getOrElse(c) { emptyList() }, codeBackground),
                                    Modifier.width(cell).padding(8.dp), style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold)
                            }
                            block.rows.forEach { row ->
                                HorizontalDivider(Modifier.width(cell * columns), color = scheme.outlineVariant)
                                Row {
                                    for (c in 0 until columns) Text(annotated(row.getOrElse(c) { emptyList() }, codeBackground),
                                        Modifier.width(cell).padding(8.dp), style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
