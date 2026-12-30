package io.github.artemiuss.notes.ui

import org.commonmark.node.AbstractVisitor
import org.commonmark.node.FencedCodeBlock
import org.commonmark.parser.IncludeSourceSpans
import org.commonmark.parser.InlineParser
import org.commonmark.parser.Parser

// Tools for the entries of a list that have a box, such as `- [ ] milk`. Section 7 of docs/SPEC.md says what an entry and
// a list are here. In doubt, a line does not belong to an entry, so that nothing is deleted that only seems to.

internal enum class BoxTool {
    MOVE_DONE, UNCHECK, DELETE_DONE;

    /**
     * Works on the entries that begin in the lines from [start] until [end], or in the whole text if nothing is selected.
     * Returns null if there is nothing to change.
     */
    fun rewrite(text: String, start: Int = 0, end: Int = 0): Rewrite? {
        val outline = Outline(text)
        val selected = outline.selected(start, end)
        return when (this) {
            MOVE_DONE -> outline.moveDone(selected)
            UNCHECK -> outline.uncheck(selected)
            DELETE_DONE -> outline.deleteDone(selected)
        }
    }
}

/** Whether [BoxTool.DELETE_DONE] keeps a done entry in these lines because one inside of it is not done. */
internal fun keepsDone(text: String, start: Int, end: Int): Boolean = Outline(text).run { keepsDone(selected(start, end)) }

/** Null if the text has no boxes, and otherwise whether one of them is ticked. Boxes in blocks of code do not count. */
internal fun tickedBoxes(text: String): Boolean? {
    val fences by lazy(LazyThreadSafetyMode.NONE) { Fences().apply { read(text) } }
    var found: Boolean? = null
    var at = text.indexOf('[')
    while (at >= 0) {
        val tick = toggleTask(text, at)
        if (tick != null && fences.before(text.lastIndexOf('\n', at) + 1) == null) {
            if (tick.text == " ") return true
            found = false
        }
        // Only the first bracket of a line can be a box.
        val next = text.indexOf('\n', at)
        at = if (next < 0) -1 else text.indexOf('[', next)
    }
    return found
}

/** An entry with everything below it: the lines from [first] until [end]. */
private class Entry(val first: Int, val indent: Int, val list: EntryList?) {
    var end = 0
    val lists = ArrayList<EntryList>()

    /** The list that the next entry inside of this one may belong to. */
    var open: EntryList? = null
}

/** Entries in a row with the same indentation and the same kind of marker. Only blank lines are between them. */
private class EntryList(val indent: Int, val marker: Char) {
    val entries = ArrayList<Entry>()
}

/** The lists of a text and its boxes, by line. */
private class Outline(private val text: String) {
    val lines = TextLines(text)

    /** The lines inside of blocks of code. One that begins a block is not among them. */
    private val code = BooleanArray(lines.count)

    /** The number of open boxes above each line. */
    private val open = IntArray(lines.count + 1)

    /** Where the space or the `x` of the box is, or 0. */
    private val marks = IntArray(lines.count)
    private val root = Entry(first = 0, indent = -DEEPER, list = null)

    init {
        read(unclosed = findCode())
    }

    fun selected(start: Int, end: Int): IntRange =
        if (start == end) 0 until lines.count
        // A selection that ends at the beginning of a line does not touch that line.
        else lines.at(start)..lines.at(if (text[end - 1] == '\n') end - 1 else end)

    /** Returns whether the last block has no end. */
    private fun findCode(): Boolean {
        if ("```" !in text && "~~~" !in text) {
            countOpen(code)
            return false
        }
        val fences = Fences().apply { read(text) }
        for (line in code.indices) code[line] = fences.before(lines.start(line)) != null
        // Fences are found line by line there, which is good enough for colours. An example of Markdown in a block of
        // code can look like its end, and that must not make a box of what is still code.
        val parsed = BooleanArray(code.size)
        parser.parse(text).accept(object : AbstractVisitor() {
            override fun visit(block: FencedCodeBlock) =
                block.sourceSpans.drop(1).forEach { parsed[lines.at(it.inputIndex)] = true }
        })
        // What is code for only one of them may be an open box for the user.
        countOpen(BooleanArray(code.size) { code[it] && parsed[it] })
        for (line in code.indices) code[line] = code[line] || parsed[line]
        return fences.before(text.length + 1) != null
    }

    private fun countOpen(code: BooleanArray) {
        for (line in code.indices) open[line + 1] = open[line] + if (!code[line] && looksOpen(line)) 1 else 0
    }

    /** Also in a quote or behind several markers, where the tools change nothing. */
    private fun looksOpen(line: Int): Boolean {
        val end = lines.end(line)
        var at = lines.start(line)
        var inEntry = false
        while (true) {
            while (at < end && (text[at] == ' ' || text[at] == '\t' || text[at] == '>')) at++
            val marker = markerEnd(text, at, end)
            if (marker < 0) break
            at = marker
            inEntry = true
        }
        return inEntry && text.startsWith("[ ]", at) && at + 3 <= end && (at + 3 == end || text[at + 3].isWhitespace())
    }

    private fun read(unclosed: Boolean) {
        val open = arrayListOf(root)
        var last = -1   // the last line that is not blank
        fun close(cut: Boolean) {
            val entry = open.removeAt(open.lastIndex)
            entry.end = last + 1
            // The end of a block of code is outside of the entry that it begins in. Such an entry stays where it is.
            if (cut) entry.list?.entries?.run { removeAt(lastIndex) }
        }
        for (line in code.indices) {
            val end = lines.end(line)
            var at = lines.start(line)
            var indent = 0
            while (at < end && (text[at] == ' ' || text[at] == '\t')) indent = if (text[at++] == '\t') indent / 4 * 4 + 4 else indent + 1
            if (isBlank(at, end)) continue
            val marker = if (code[line]) -1 else markerEnd(text, at, end)
            val isEntry = marker >= 0 && !RULE.matches(text.substring(at, end))
            while (indent < open.last().indent + DEEPER) close(cut = code[line])
            val parent = open.last()
            last = line
            if (!isEntry) {
                parent.open = null
                continue
            }
            val sign = text[marker - 1]
            val list = parent.open?.takeIf { it.indent == indent && it.marker == sign }
                ?: EntryList(indent, sign).also { parent.lists += it; parent.open = it }
            open += Entry(line, indent, list).also { list.entries += it }
            at = marker
            while (at < end && (text[at] == ' ' || text[at] == '\t')) at++
            if (at < end && text[at] == '[') marks[line] = toggleTask(text, at)?.start ?: 0
        }
        while (open.size > 1) close(cut = unclosed)
        root.end = code.size
    }

    /** A `\r` is left at the end of a line if the file has CR CR LF. */
    private fun isBlank(start: Int, end: Int) = (start until end).all { text[it] == ' ' || text[it] == '\t' || text[it] == '\r' }

    private fun isDone(line: Int) = marks[line] > 0 && text[marks[line]] != ' '

    // --- the tools -----------------------------------------------------------------------------------------------

    fun uncheck(selected: IntRange): Rewrite? {
        val done = selected.filter(::isDone)
        if (done.isEmpty()) return null
        val new = StringBuilder(text)
        for (line in done) new[marks[line]] = ' '
        return Rewrite.between(text, new.toString(), done.size) { it }
    }

    fun moveDone(selected: IntRange): Rewrite? {
        val order = IntArray(code.size)
        var size = 0
        var moved = 0
        fun add(from: Int, to: Int) {
            for (line in from until to) order[size++] = line
        }
        fun add(entry: Entry) {
            var at = entry.first
            for (list in entry.lists) {
                val old = list.entries
                if (old.isEmpty()) continue
                add(at, old.first().first)
                val new = parts(old).flatMap { part ->
                    val end = part.takeLastWhile { isDone(it.first) }
                    val (done, others) = part.dropLast(end.size).partition { it.first in selected && isDone(it.first) }
                    others + done + end
                }
                // The blank lines between the entries stay where they are.
                for (i in old.indices) {
                    if (i > 0) add(old[i - 1].end, old[i].first)
                    if (new[i] !== old[i] && new[i].first in selected && isDone(new[i].first)) moved++
                    add(new[i])
                }
                at = old.last().end
            }
            add(at, entry.end)
        }
        add(root)
        return if (moved == 0) null else rebuilt(order, moved)
    }

    /** A blank line separates two lists, unless there is one between all entries. */
    private fun parts(entries: List<Entry>): List<List<Entry>> {
        val gaps = (1..entries.lastIndex).filter { entries[it].first > entries[it - 1].end }
        if (gaps.size == entries.lastIndex) return listOf(entries)
        return (listOf(0) + gaps + entries.size).zipWithNext { from, to -> entries.subList(from, to) }
    }

    /** Such an entry stays, so that the open one keeps its place and its meaning. */
    private fun hasOpen(entry: Entry) = open[entry.end] > open[entry.first]

    fun keepsDone(selected: IntRange): Boolean {
        fun look(entry: Entry): Boolean =
            entry.lists.any { list -> list.entries.any { it.first in selected && isDone(it.first) && hasOpen(it) || look(it) } }
        return look(root)
    }

    fun deleteDone(selected: IntRange): Rewrite? {
        val keep = BooleanArray(code.size) { true }
        fun look(entry: Entry) {
            for (list in entry.lists) for (inner in list.entries) {
                if (inner.first in selected && isDone(inner.first) && !hasOpen(inner)) keep.fill(false, inner.first, inner.end)
                else look(inner)
            }
        }
        look(root)
        val count = keep.indices.count { !keep[it] && marks[it] > 0 }
        if (count == 0) return null
        // Of the blank lines around what is gone, only those on one side are needed.
        var behind = false
        var blank = true
        for (line in keep.indices) {
            if (!keep[line]) {
                behind = true
                continue
            }
            val isBlank = isBlank(lines.start(line), lines.end(line))
            if (behind && blank && isBlank) {
                keep[line] = false
                continue
            }
            behind = false
            blank = isBlank
        }
        return rebuilt(keep.indices.filter { keep[it] }.toIntArray(), count)
    }

    /** The text with only these lines, in this order. */
    private fun rebuilt(order: IntArray, count: Int): Rewrite {
        val new = StringBuilder(text.length)
        val starts = IntArray(lines.count) { -1 }
        order.forEachIndexed { index, line ->
            if (index > 0) new.append('\n')
            starts[line] = new.length
            new.append(text, lines.start(line), lines.end(line))
        }
        return Rewrite.between(text, new.toString(), count) { position ->
            val line = lines.at(position)
            if (starts[line] >= 0) starts[line] + position - lines.start(line)
            // The line is gone, so this is where the next one begins.
            else (line + 1 until lines.count).firstOrNull { starts[it] >= 0 }?.let { starts[it] } ?: new.length
        }
    }

    private companion object {
        /**
         * From this indentation on, a line is inside of the entry above. That does not depend on the marker or on the
         * lines between them, so it is still the same when entries have been moved or deleted.
         */
        const val DEEPER = 2

        /** Finds only blocks. */
        val parser: Parser = Parser.builder()
            .maxOpenBlockParsers(MAX_DEPTH)
            .inlineParserFactory { InlineParser { _, _ -> } }
            .includeSourceSpans(IncludeSourceSpans.BLOCKS)
            .build()
    }
}
