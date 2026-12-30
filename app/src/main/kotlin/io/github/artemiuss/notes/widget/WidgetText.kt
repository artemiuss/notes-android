package io.github.artemiuss.notes.widget

import io.github.artemiuss.notes.ui.Fences
import io.github.artemiuss.notes.ui.RULE
import io.github.artemiuss.notes.ui.RichText
import io.github.artemiuss.notes.ui.Syntax
import io.github.artemiuss.notes.ui.SyntaxPart
import io.github.artemiuss.notes.ui.TASK
import io.github.artemiuss.notes.ui.syntaxOf

/** One entry of the list in a widget. */
internal data class WidgetLine(
    val kind: Kind,
    val text: RichText = RichText(""),
    /** The indentation and the marker of a list. */
    val marker: String = "",
    /** For [Kind.OPEN] and [Kind.DONE]: the place of the character between the brackets in the whole text. */
    val box: Int = -1,
) {
    /** [END] says that the note goes on. */
    enum class Kind { TEXT, HEADING, OPEN, DONE, CODE, GAP, END }
}

/**
 * What a widget shows of a note. Not the rows of the formatted view, because a tap has to find its box in the text again.
 *
 * All of it goes through one call to Android, which fails at one megabyte for the whole app, and at half of that on the
 * way to the home screen. So the text ends early, and a test checks the size of the largest widget.
 */
internal fun widgetLines(
    text: String,
    markdown: Boolean,
    maxLines: Int = 100,
    maxLength: Int = 6_000,
): List<WidgetLine> = buildList {
    val fences = Fences()
    if (markdown) fences.read(text)
    var left = maxLength
    var gap = false
    var start = 0
    while (start <= text.length) {
        val end = text.indexOf('\n', start).let { if (it < 0) text.length else it }
        val at = start
        start = end + 1
        if ((at until end).all { text[it].isWhitespace() }) {
            gap = isNotEmpty()
            continue
        }
        if (size >= maxLines || left <= 0) {
            add(WidgetLine(WidgetLine.Kind.END))
            break
        }
        val line = lineOf(text.substring(at, end), at, markdown, fences) ?: continue
        if (gap) add(WidgetLine(WidgetLine.Kind.GAP))
        gap = false
        if (line.text.text.length > left) {
            add(line.copy(text = line.text.cut(left)))
            add(WidgetLine(WidgetLine.Kind.END))
            break
        }
        left -= line.text.text.length
        add(line)
    }
}

private val LIST = Regex("""[ \t]*(?:[-*+]|(\d{1,9}[.)]))(?:[ \t]+|$)""")

/** Null for a line that only begins or ends a block of code. */
private fun lineOf(line: String, at: Int, markdown: Boolean, fences: Fences): WidgetLine? {
    val syntax = if (markdown) syntaxOf(line, fences.before(at)) else null
    if (syntax?.inBlock == true) {
        return if (syntax.parts.isEmpty()) WidgetLine(WidgetLine.Kind.CODE, RichText(line)) else null
    }
    val parts = syntax?.parts.orEmpty()
    val task = TASK.matchAt(line, 0)
    if (task != null) {
        val mark = checkNotNull(task.groups[1])
        val from = line.indexOfNonSpace(task.range.last + 1)
        val kind = if (mark.value == " ") WidgetLine.Kind.OPEN else WidgetLine.Kind.DONE
        return WidgetLine(kind, styled(line, from, parts), indent(line), at + mark.range.first)
    }
    if (!markdown || RULE.matches(line)) return WidgetLine(WidgetLine.Kind.TEXT, RichText(line))
    val item = LIST.matchAt(line, 0)
    val marker = indent(line) + if (item == null) "" else (item.groups[1]?.value ?: "•") + "\u2002"
    val from = if (item == null) line.indexOfNonSpace(0) else item.range.last + 1
    val heading = parts.find { it.syntax == Syntax.HEADING && it.start == from }
        ?: return WidgetLine(WidgetLine.Kind.TEXT, styled(line, from, parts), marker)
    var title = heading.start
    while (title < line.length && line[title] == '#') title++
    return WidgetLine(WidgetLine.Kind.HEADING, styled(line, line.indexOfNonSpace(title), parts), marker)
}

private fun String.indexOfNonSpace(from: Int): Int {
    var at = from
    while (at < length && this[at].isWhitespace()) at++
    return at
}

/** Wide spaces instead of a margin: they are on the correct side in every language and grow with the font. */
private fun indent(line: String): String {
    var columns = 0
    for (char in line) if (char == '\t') columns += 4 else if (char == ' ') columns++ else break
    return "\u2003".repeat((columns / 2).coerceAtMost(8))
}

/** The line from [from] on, with the look that its marks stand for instead of the marks. */
private fun styled(line: String, from: Int, parts: List<SyntaxPart>): RichText {
    val hidden = BooleanArray(line.length)
    for (part in parts) if (part.syntax == Syntax.MARK && part.start >= from && line[part.start] in "*_~`") {
        hidden.fill(true, part.start, part.end)
    }
    val places = IntArray(line.length + 1)
    val text = StringBuilder()
    for (i in line.indices) {
        places[i] = text.length
        if (i >= from && !hidden[i]) text.append(line[i])
    }
    places[line.length] = text.length
    val spans = parts.mapNotNull { part ->
        val style = when (part.syntax) {
            Syntax.BOLD -> RichText.Style.BOLD
            Syntax.ITALIC -> RichText.Style.ITALIC
            Syntax.STRIKE -> RichText.Style.STRIKETHROUGH
            Syntax.CODE -> RichText.Style.CODE
            Syntax.HEADING, Syntax.MARK -> return@mapNotNull null
        }
        RichText.Span(places[part.start], places[part.end], style).takeIf { it.start < it.end }
    }
    return RichText(text.toString(), spans)
}

private fun RichText.cut(length: Int): RichText {
    val end = if (length > 0 && text[length - 1].isHighSurrogate()) length - 1 else length
    return RichText(
        text.substring(0, end) + "…",
        spans.filter { it.start < end }.map { it.copy(end = minOf(it.end, end)) },
    )
}
