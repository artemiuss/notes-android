package io.github.artemiuss.notes.ui

/** Replaces the text from [start] until [end]. */
data class Edit(val start: Int, val end: Int, val text: String)

private val LIST_ITEM = Regex("""([ \t]*)(?:([-*+])|(\d{1,9})([.)]))([ \t]+)(\[[ xX]][ \t]+)?""")
internal val RULE = Regex("""[ \t]*([-*_])(?:[ \t]*\1){2,}[ \t]*""")
internal val TASK = Regex("""[ \t]*(?:[-*+]|\d{1,9}[.)])[ \t]+\[([ xX])](?=[ \t]|$)""")

/**
 * What the app adds after the user has typed a line break that ends at [cursor]: the next marker of a list, or the
 * indentation of the line before. A line break in an empty list item ends the list instead.
 */
fun continueLine(text: CharSequence, cursor: Int, indent: Boolean): Edit? {
    val lineEnd = cursor - 1
    if (lineEnd !in text.indices || text[lineEnd] != '\n') return null
    val lineStart = text.lastIndexOf('\n', lineEnd - 1) + 1
    val line = text.substring(lineStart, lineEnd)
    val item = LIST_ITEM.matchAt(line, 0)
    if (item != null && !RULE.matches(line)) {
        val (space, bullet, number, dot, gap, box) = item.destructured
        if (line.substring(item.value.length).isBlank()) {
            // Text after the cursor means that an item was split at its beginning.
            val atEnd = cursor == text.length || text[cursor] == '\n'
            // Without an item before it, this may be something else, such as a year.
            val inList = lineStart > 0 &&
                LIST_ITEM.matchesAt(text.substring(text.lastIndexOf('\n', lineStart - 2) + 1, lineStart - 1), 0)
            return if (atEnd && inList) Edit(lineStart, cursor, "") else null
        }
        val marker = bullet.ifEmpty { "${number.toLong() + 1}$dot" }
        return Edit(cursor, cursor, space + marker + gap + if (box.isEmpty()) "" else "[ ]" + box.drop(3))
    }
    val spaces = line.takeWhile { it == ' ' || it == '\t' }
    return if (indent && spaces.isNotEmpty()) Edit(cursor, cursor, spaces) else null
}

/** Ticks or unticks the box of a task (`- [ ]`) if [position] is inside it. */
fun toggleTask(text: CharSequence, position: Int): Edit? {
    if (position !in 0..text.length) return null
    val lineStart = if (position == 0) 0 else text.lastIndexOf('\n', position - 1) + 1
    val lineEnd = text.indexOf('\n', position).let { if (it < 0) text.length else it }
    val mark = TASK.matchAt(text.substring(lineStart, lineEnd), 0)?.groups?.get(1) ?: return null
    val at = lineStart + mark.range.first
    if (position !in at - 1..at + 2) return null
    return Edit(at, at + 1, if (mark.value == " ") "x" else " ")
}

/**
 * For a tap on a box in a text that may be older than [now], as in a widget: gives the box the state that the user wanted
 * when they saw [seen]. [at] is the character between the brackets there. So the second of two taps on the same box changes
 * nothing. Returns null if it is not certain which box of [now] that is.
 */
fun tickSeen(seen: String, at: Int, now: String): Edit? {
    val wanted = toggleTask(seen, at)?.takeIf { it.start == at }?.text ?: return null
    val (old, new) = seen.split('\n') to now.split('\n')
    val lineStart = seen.lastIndexOf('\n', at) + 1
    val line = seen.substring(0, lineStart).count { it == '\n' }
    // Other boxes may have been ticked in the meantime. That does not make a line another one.
    fun same(a: String, b: String) = a == b || withoutTick(a) == withoutTick(b)
    val shorter = minOf(old.size, new.size)
    var above = 0
    while (above < shorter && same(old[above], new[above])) above++
    var below = 0
    while (below < shorter - above && same(old[old.size - 1 - below], new[new.size - 1 - below])) below++
    // At the beginning or the end of the text, only the line itself speaks for it. That is not enough if its words repeat.
    if (above < old.size || old.size != new.size) {
        fun List<String>.repeats() = count { same(it, old[line]) } > 1
        if ((line == 0 || line == old.lastIndex) && (old.repeats() || new.repeats())) return null
    }
    val place = when {
        line < above -> line
        line >= old.size - below -> line + new.size - old.size
        else -> return null
    }
    val start = (0 until place).sumOf { new[it].length + 1 } + at - lineStart
    return Edit(start, start + 1, wanted)
}

/**
 * The same box in [older], a text from before the user typed what is in [seen], maybe in several places. Null if the line
 * itself is new or was changed.
 */
fun tickOlder(seen: String, at: Int, older: String): Edit? {
    tickSeen(seen, at, older)?.let { return it }
    val wanted = toggleTask(seen, at)?.takeIf { it.start == at }?.text ?: return null
    val lineStart = seen.lastIndexOf('\n', at) + 1
    val number = seen.substring(0, lineStart).count { it == '\n' }
    val (lines, before) = listOf(seen, older).map { text -> text.split('\n').map(::withoutTick) }
    fun List<String>.alike() = indices.filter { this[it] == lines[number] }
    val (now, then) = lines.alike() to before.alike()
    if (now.size != then.size) return null
    val place = then[now.indexOf(number)]
    val start = older.split('\n').take(place).sumOf { it.length + 1 } + at - lineStart
    return Edit(start, start + 1, wanted)
}

private fun withoutTick(line: String): String {
    val mark = TASK.matchAt(line, 0)?.groups?.get(1) ?: return line
    return line.replaceRange(mark.range, " ")
}

/**
 * Where [query] starts in [text] after [from]. Upper and lower case are the same, and the matches do not overlap. With
 * [letters], a match does not end inside a letter, for example before an accent.
 */
fun findAll(text: CharSequence, query: String, from: Int = 0, letters: Boolean = false): List<Int> {
    // Half of an emoji is not a match: without it, the other half could not be saved.
    if (query.isEmpty() || query.first().isLowSurrogate() || query.last().isHighSurrogate()) return emptyList()
    return generateSequence(text.indexOf(query, from, ignoreCase = true)) {
        text.indexOf(query, it + query.length, ignoreCase = true)
    }.takeWhile { it >= 0 }.filter { !letters || !isInsideLetter(text, it + query.length) }.toList()
}

private fun isInsideLetter(text: CharSequence, position: Int): Boolean {
    val next = text.getOrNull(position) ?: return false
    return next in '\u1160'..'\u11FF' || next.category in ACCENTS   // the first ones are parts of Korean letters
}

private val ACCENTS = setOf(CharCategory.NON_SPACING_MARK, CharCategory.COMBINING_SPACING_MARK, CharCategory.ENCLOSING_MARK)
