package io.github.artemiuss.notes.ui

/** What a part of a line is in Markdown. A mark is a character that only says how the text around it looks. */
internal enum class Syntax { HEADING, BOLD, ITALIC, STRIKE, CODE, MARK }

/** [start] until [end] are places in the line. */
internal data class SyntaxPart(val start: Int, val end: Int, val syntax: Syntax)

/** [inBlock] is true in a block of code, also for the lines with its fences. */
internal data class LineSyntax(val parts: List<SyntaxPart>, val inBlock: Boolean)

/** What began the block of code that a line is in: at least [length] times [mark]. */
internal data class Fence(val mark: Char, val length: Int)

/** A line that can begin or end a block of code. [line] is the place of its first character in the text. */
internal class FenceLine(var line: Int, val fence: Fence, private val opens: Boolean, private val closes: Boolean) {
    /** The block that the next line is in. */
    var after: Fence? = null

    fun after(before: Fence?): Fence? = when {
        before == null -> fence.takeIf { opens }
        closes && fence.mark == before.mark && fence.length >= before.length -> null
        else -> before
    }
}

/**
 * Which lines of a text are in a block of code. That depends on everything above them, so it is remembered, and after
 * a change only the changed lines are read again.
 */
internal class Fences {
    private val found = ArrayList<FenceLine>()

    fun read(text: String) {
        found.clear()
        found += find(text, 0, text.length)
        settle(0, found.size)
    }

    /** At [start], [removed] characters became [added] others, and the result is [text]. */
    fun changed(text: String, start: Int, removed: Int, added: Int) {
        val from = text.lastIndexOf('\n', start - 1) + 1
        val first = firstFrom(from)
        found.subList(first, firstFrom(start + removed + 1)).clear()
        for (i in first until found.size) found[i].line += added - removed
        val new = find(text, from, start + added)
        found.addAll(first, new)
        settle(first, first + new.size)
    }

    /** The block that the line at the place [line] is in, if the lines above it are all that is known. */
    fun before(line: Int): Fence? = found.getOrNull(firstFrom(line) - 1)?.after

    /** The lines that begin at [from], at [to] or between them. */
    private fun find(text: String, from: Int, to: Int): List<FenceLine> = buildList {
        var start = from
        while (start in 0..to) {
            val newline = text.indexOf('\n', start)
            fenceIn(text, start, if (newline < 0) text.length else newline)?.let(::add)
            start = if (newline < 0) -1 else newline + 1
        }
    }

    /** From [until] on, nothing was changed, so the first line that has the same result as before is the last to look at. */
    private fun settle(from: Int, until: Int) {
        var fence = found.getOrNull(from - 1)?.after
        for (i in from until found.size) {
            fence = found[i].after(fence)
            if (i >= until && found[i].after == fence) return
            found[i].after = fence
        }
    }

    private fun firstFrom(line: Int): Int = found.binarySearch { if (it.line < line) -1 else 1 }.let { -it - 1 }
}

/** The fence in the line from [start] until [end]. It may be in a quote, and the first one of a block in a list. */
private fun fenceIn(text: String, start: Int, end: Int): FenceLine? {
    var at = start
    var closes = true
    while (true) {
        while (at < end && (text[at].isSpace() || text[at] == '>')) at++
        val marker = markerEnd(text, at, end)
        if (marker < 0) break
        at = marker
        closes = false
    }
    val mark = if (at < end) text[at] else return null
    if (mark != '`' && mark != '~') return null
    val rest = runEnd(text, at, end)
    if (rest - at < 3) return null
    closes = closes && (rest until end).all { text[it].isSpace() }
    val opens = mark == '~' || (rest until end).none { text[it] == '`' }
    return if (opens || closes) FenceLine(start, Fence(mark, rest - at), opens, closes) else null
}

/** Where the marker of a list item at [at] ends, or -1 if there is none. */
internal fun markerEnd(text: String, at: Int, end: Int): Int {
    var after = at
    while (after < end && after < at + 9 && text[after] in '0'..'9') after++
    val marks = if (after == at) "-*+" else ".)"
    if (after == end || text[after] !in marks) return -1
    after++
    return if (after == end || text[after].isSpace()) after else -1
}

/** Where the row of equal characters that begins at [at] ends. */
private fun runEnd(text: String, at: Int, end: Int): Int {
    var after = at + 1
    while (after < end && text[after] == text[at]) after++
    return after
}

private fun Char.isSpace() = this == ' ' || this == '\t'

/**
 * The basic syntax of one line, which [fence] says whether it is in a block of code. Emphasis that goes over several
 * lines is not recognised. Of a line longer than [LONGEST_LINE], only fences are.
 */
internal fun syntaxOf(line: String, fence: Fence? = null): LineSyntax {
    val found = fenceIn(line, 0, line.length)
    if (fence != null || found?.after(null) != null) {
        val isFence = found != null && (fence == null || found.after(fence) == null)
        return LineSyntax(if (isFence) listOf(SyntaxPart(0, line.length, Syntax.MARK)) else emptyList(), inBlock = true)
    }
    return LineSyntax(if (line.length > LONGEST_LINE) emptyList() else SyntaxReader(line).read(), inBlock = false)
}

private class SyntaxReader(private val line: String) {
    private val parts = ArrayList<SyntaxPart>()

    private fun add(start: Int, end: Int, syntax: Syntax) {
        parts += SyntaxPart(start, end, syntax)
    }

    fun read(): List<SyntaxPart> {
        var at = 0
        var inItem = false
        while (true) {
            val before = at
            while (at < line.length && line[at].isSpace()) at++
            if (at == line.length) return parts
            if (line[at] == '>') {
                add(at, ++at, Syntax.MARK)
                continue
            }
            if (!inItem && isRuler(at)) {
                add(at, line.length, Syntax.MARK)
                return parts
            }
            // After more space, it is a comment in some code.
            if (line[at] == '#' && at - before < 4 && line.indexOf('\t', before) !in before until at) {
                val end = runEnd(line, at, line.length)
                if (end - at <= 6 && (end == line.length || line[end].isSpace())) {
                    add(at, line.length, Syntax.HEADING)
                    at = end
                }
                break
            }
            val end = markerEnd(line, at, line.length)
            if (end < 0) break
            add(at, end, Syntax.MARK)
            inItem = true
            at = end
            while (at < line.length && line[at].isSpace()) at++
            if (isBox(at)) {
                add(at, at + 3, Syntax.MARK)
                at += 3
                break
            }
            at = end
        }
        inline(at)
        return parts
    }

    private fun isRuler(at: Int): Boolean {
        val mark = line[at]
        if (mark != '-' && mark != '*' && mark != '_') return false
        var count = 0
        for (i in at until line.length) if (line[i] == mark) count++ else if (!line[i].isSpace()) return false
        return count >= 3
    }

    private fun isBox(at: Int) = line.startsWith("[", at) && line.startsWith("]", at + 2) && line[at + 1] in " xX" &&
        (at + 3 == line.length || line[at + 3].isSpace())

    // --- inside of the text ----------------------------------------------------------------------------------------

    /** A row of equal marks. What is left of it, [start] until [end], gets smaller while pairs are found. */
    private class Run(val mark: Char, var start: Int, var end: Int, val opens: Boolean, val closes: Boolean) {
        val length = end - start
        val left get() = end - start
    }

    private fun inline(from: Int) {
        val runs = ArrayList<Run>()
        var at = from
        while (at < line.length) when (line[at]) {
            '\\' -> at += 2
            '`' -> {
                val end = runEnd(line, at, line.length)
                val closing = closingTicks(end, end - at)
                if (closing >= 0) {
                    val after = closing + end - at
                    add(at, after, Syntax.CODE)
                    add(at, end, Syntax.MARK)
                    add(closing, after, Syntax.MARK)
                    at = after
                } else at = end
            }
            ':' -> at = if (line.startsWith("://", at) && at > 0 && line[at - 1].isLetter()) addressEnd(at + 3) else at + 1
            ']' -> at = if (line.startsWith("](", at)) targetEnd(at + 2) else at + 1
            '*', '_', '~' -> {
                val end = runEnd(line, at, line.length)
                run(at, end)?.let(runs::add)
                at = end
            }
            else -> at++
        }
        pair(runs)
    }

    private fun closingTicks(from: Int, count: Int): Int {
        var at = line.indexOf('`', from)
        while (at >= 0) {
            val end = runEnd(line, at, line.length)
            if (end - at == count) return at
            at = line.indexOf('`', end)
        }
        return -1
    }

    /** Addresses can contain any of the marks. Those at the end belong to the text, as in `**https://example.com**`. */
    private fun addressEnd(from: Int): Int {
        var end = from
        var open = 0
        while (end < line.length && !line[end].isWhitespace() && line[end] != '<' && line[end] != '>') {
            if (line[end] == '(') open++
            if (line[end] == ')' && --open < 0) break
            end++
        }
        while (end > from && line[end - 1] in "*_~.,;:!?'\"") end--
        return end
    }

    /** The address in `[label](address)`. */
    private fun targetEnd(from: Int): Int {
        var end = from
        while (end < line.length && line[end] != ')' && !line[end].isWhitespace()) end++
        return end
    }

    /** The rules are the ones of CommonMark, so that the formatted view shows the same. */
    private fun run(start: Int, end: Int): Run? {
        val mark = line[start]
        if (mark == '~' && end - start != 2) return null
        val before = if (start == 0) ' '.code else line.codePointBefore(start)
        val after = if (end == line.length) ' '.code else line.codePointAt(end)
        if (after == EMOJI_STYLE || after == KEYCAP) return null
        val left = !isSpace(after) && (!isPunctuation(after) || isSpace(before) || isPunctuation(before))
        val right = !isSpace(before) && (!isPunctuation(before) || isSpace(after) || isPunctuation(after))
        val inWord = mark == '_' && left && right
        val opens = left && (!inWord || isPunctuation(before))
        val closes = right && (!inWord || isPunctuation(after))
        return if (opens || closes) Run(mark, start, end, opens, closes) else null
    }

    private fun pair(runs: List<Run>) {
        val open = ArrayList<Run>()
        for (run in runs) {
            var i = if (run.closes) open.lastIndex else -1
            while (i >= 0 && run.left > 0) {
                val opener = open[i]
                if (!fit(opener, run)) {
                    i--
                    continue
                }
                open.subList(i + 1, open.size).clear()
                val count = if (opener.left >= 2 && run.left >= 2) 2 else 1
                val syntax = if (run.mark == '~') Syntax.STRIKE else if (count == 2) Syntax.BOLD else Syntax.ITALIC
                add(opener.end, run.start, syntax)
                add(opener.end - count, opener.end, Syntax.MARK)
                add(run.start, run.start + count, Syntax.MARK)
                opener.end -= count
                run.start += count
                if (opener.left == 0) open.removeAt(i--)
            }
            if (run.opens && run.left > 0) open += run
        }
    }

    /** With the last condition, `**a*b**` has no pair in its middle. */
    private fun fit(opener: Run, closer: Run) = opener.mark == closer.mark &&
        !((opener.closes || closer.opens) && (opener.length + closer.length) % 3 == 0 && (opener.length % 3 != 0 || closer.length % 3 != 0))

    private companion object {
        /** After a mark, these make an emoji of it. */
        const val EMOJI_STYLE = 0xFE0F
        const val KEYCAP = 0x20E3

        fun isSpace(char: Int) = Character.isWhitespace(char) || Character.isSpaceChar(char)

        fun isPunctuation(char: Int) = when (Character.getType(char).toByte()) {
            Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION, Character.START_PUNCTUATION, Character.END_PUNCTUATION,
            Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION, Character.OTHER_PUNCTUATION,
            Character.MATH_SYMBOL, Character.CURRENCY_SYMBOL, Character.MODIFIER_SYMBOL, Character.OTHER_SYMBOL -> true
            else -> false
        }
    }
}
