package io.github.artemiuss.notes.ui

/** A change of the text and what is selected after it. */
data class SymbolEdit(val edit: Edit, val selectionStart: Int, val selectionEnd: Int)

/** What the buttons above the keyboard do with the selected text or with the lines the selection touches. */
enum class Symbol { HEADING, LIST, TASK, INDENT, OUTDENT, BOLD, ITALIC, STRIKE, CODE, QUOTE, LINK }

/** Returns null if there is nothing to change. */
fun Symbol.edit(text: CharSequence, start: Int, end: Int): SymbolEdit? = when (this) {
    Symbol.HEADING -> onLines(text, start, end, ::nextHeading)
    Symbol.LIST -> toggle(text, start, end, { BULLET.find(it)?.takeIf { _ -> TASK_ITEM.find(it) == null } }, "- ")
    Symbol.TASK -> toggle(text, start, end, { TASK_ITEM.find(it) }, "- [ ] ")
    Symbol.QUOTE -> toggle(text, start, end, { QUOTE_MARK.find(it) }, "> ")
    Symbol.INDENT -> {
        val tabs = hasTabs(text)
        onLines(text, start, end) { line, only ->
            if (line.isEmpty() && !only) null else Prefix(0, 0, indentation(tabs, line))
        }
    }
    Symbol.OUTDENT -> {
        val tabs = hasTabs(text)
        onLines(text, start, end) { line, _ ->
            val unit = indentation(tabs, line)
            val remove = if (line.startsWith('\t')) 1 else line.take(unit.length.coerceAtLeast(2)).takeWhile { it == ' ' }.length
            if (remove == 0) null else Prefix(0, remove, "")
        }
    }
    Symbol.BOLD -> wrap(text, start, end, "**")
    Symbol.ITALIC -> wrap(text, start, end, "*")
    Symbol.STRIKE -> wrap(text, start, end, "~~")
    Symbol.CODE -> wrap(text, start, end, "`")
    Symbol.LINK -> {
        val label = text.substring(start, end)
        // The address is still missing if there is a label, and otherwise the label comes first.
        val cursor = if (label.isEmpty()) start + 1 else start + label.length + 3
        SymbolEdit(Edit(start, end, "[$label]()"), cursor, cursor)
    }
}

/** In a line, the characters from [from] until [to] become [text]. */
private class Prefix(val from: Int, val to: Int, val text: String)

private val HEADING_MARK = Regex("^(#{1,6})[ \\t]+")
private val BULLET = Regex("^([ \\t]*)([-*+][ \\t]+)")
private val TASK_ITEM = Regex("^([ \\t]*)([-*+][ \\t]+\\[[ xX]][ \\t]+)")
private val NUMBERED = Regex("^[ \\t]*\\d{1,9}[.)][ \\t]")
private val QUOTE_MARK = Regex("^()(>[ \\t]?)")

/** `#`, `##`, `###` and then none again. */
private fun nextHeading(line: String, only: Boolean): Prefix? {
    if (line.isBlank() && !only) return null
    val mark = HEADING_MARK.find(line) ?: return Prefix(0, 0, "# ")
    val level = mark.groupValues[1].length
    return if (level < 3) Prefix(level, level, "#") else Prefix(0, mark.value.length, "")
}

/** Looks through the whole text, so it must not be asked for every line. */
private fun hasTabs(text: CharSequence) = text.startsWith("\t") || text.contains("\n\t")

/** As the rest of the text does it. Two spaces are enough below a bullet, but not below a number. */
private fun indentation(tabs: Boolean, line: String): String = when {
    tabs -> "\t"
    NUMBERED.containsMatchIn(line) -> "    "
    else -> "  "
}

/** If all lines have the mark, it is removed, and otherwise the lines without it get it. */
private fun toggle(text: CharSequence, start: Int, end: Int, find: (String) -> MatchResult?, mark: String): SymbolEdit? {
    val all = lines(text, start, end).filter { it.isNotBlank() }.let { lines -> lines.isNotEmpty() && lines.all { find(it) != null } }
    return onLines(text, start, end) { line, only ->
        val found = find(line)
        val indent = line.takeWhile { it == ' ' || it == '\t' }.length
        when {
            line.isBlank() && !only -> null
            all -> found?.groups?.get(2)?.range?.let { Prefix(it.first, it.last + 1, "") }
            found != null -> null
            // A bullet becomes a box and a box becomes a bullet, without a second mark.
            mark == "> " -> Prefix(0, 0, mark)
            else -> (TASK_ITEM.find(line) ?: BULLET.find(line))?.groups?.get(2)?.range
                ?.let { Prefix(it.first, it.last + 1, mark) } ?: Prefix(indent, indent, mark)
        }
    }
}

private fun firstLine(text: CharSequence, start: Int) = if (start == 0) 0 else text.lastIndexOf('\n', start - 1) + 1

/** A selection that ends at the beginning of a line does not touch that line. */
private fun lastLineEnd(text: CharSequence, start: Int, end: Int): Int {
    val last = if (end > start && text[end - 1] == '\n') end - 1 else end
    return text.indexOf('\n', last).let { if (it < 0) text.length else it }
}

private fun lines(text: CharSequence, start: Int, end: Int) =
    text.substring(firstLine(text, start), lastLineEnd(text, start, end)).split('\n')

/** One change for all lines, so that it is also one step in the undo history. */
private fun onLines(
    text: CharSequence,
    start: Int,
    end: Int,
    change: (line: String, only: Boolean) -> Prefix?,
): SymbolEdit? {
    val from = firstLine(text, start)
    val to = lastLineEnd(text, start, end)
    val lines = text.substring(from, to).split('\n')
    val result = StringBuilder()
    var changed = false
    var newStart = start
    var newEnd = end
    var at = from   // where the line begins in the old text
    lines.forEachIndexed { index, line ->
        if (index > 0) result.append('\n')
        val prefix = change(line, lines.size == 1)
        if (prefix == null) result.append(line) else {
            changed = true
            result.append(line, 0, prefix.from).append(prefix.text).append(line, prefix.to, line.length)
            // An end of the selection inside the replaced characters goes behind the new ones.
            fun moved(position: Int) = when {
                position < at + prefix.from -> 0
                position >= at + prefix.to -> prefix.text.length - (prefix.to - prefix.from)
                else -> at + prefix.from + prefix.text.length - position
            }
            // A selection of whole lines stays one.
            if (start == end || start > at) newStart += moved(start)
            newEnd += moved(end)
        }
        at += line.length + 1
    }
    return if (changed) SymbolEdit(Edit(from, to, result.toString()), newStart, newEnd) else null
}

/** Puts [mark] around the selection or takes it away again. */
private fun wrap(text: CharSequence, start: Int, end: Int, mark: String): SymbolEdit {
    val size = mark.length
    if (end - start >= 2 * size && isMark(text, start, mark) && isMark(text, end - size, mark)) {
        return SymbolEdit(Edit(start, end, text.substring(start + size, end - size)), start, end - 2 * size)
    }
    // Between two marks with nothing in them, they look like one long mark.
    val empty = start == end && start >= size && isMark(text, start - size, mark + mark)
    if (empty || start >= size && isMark(text, start - size, mark) && isMark(text, end, mark)) {
        return SymbolEdit(Edit(start - size, end + size, text.substring(start, end)), start - size, end - size)
    }
    // A mark beside a space or a line break is not one in Markdown.
    val selected = text.substring(start, end)
    val before = if (selected.isBlank()) 0 else selected.length - selected.trimStart().length
    val after = if (selected.isBlank()) 0 else selected.length - selected.trimEnd().length
    val (from, to) = start + before to end - after
    return SymbolEdit(Edit(from, to, mark + text.substring(from, to) + mark), from + size, to + size)
}

/** The whole mark and not a part of a longer one: `*` is not at the end of `**`. */
private fun isMark(text: CharSequence, at: Int, mark: String): Boolean {
    if (at < 0 || !text.startsWith(mark, at)) return false
    val sign = mark[0]
    var from = at
    while (from > 0 && text[from - 1] == sign) from--
    var to = at + mark.length
    while (to < text.length && text[to] == sign) to++
    // `***` is bold and italic at once.
    return to - from == mark.length || sign == '*' && to - from == 3
}
