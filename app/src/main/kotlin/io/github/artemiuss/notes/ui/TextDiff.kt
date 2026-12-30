package io.github.artemiuss.notes.ui

/**
 * What differs between two texts, line by line. The lines that are in both make up the same text in both, whatever
 * else happens: when the texts are too different to be compared in full, more lines count as changed, never fewer.
 *
 * Lines are numbers here and not strings, because 2 MB can be a million lines.
 */
internal class TextDiff private constructor(
    private val first: Slices,
    private val second: Slices,
    val blocks: List<Block>,
    private val firstMarks: Map<Int, IntArray>,
    private val secondMarks: Map<Int, IntArray>,
    /** The search was given up at some point, so lines that are in both can be shown as changed. */
    val rough: Boolean,
) {
    /**
     * Lines [firstStart] until [firstEnd] of the first text and [secondStart] until [secondEnd] of the second one.
     * [order] is there if a line of one text belongs to a line of the other: the lines in the order in which they are
     * shown, those of the first text as they are and those of the second one inverted.
     */
    class Block(
        val changed: Boolean,
        val firstStart: Int,
        val firstEnd: Int,
        val secondStart: Int,
        val secondEnd: Int,
        val order: IntArray? = null,
    )

    enum class Kind { SAME, REMOVED, ADDED, FOLDED }

    /**
     * A row on the screen in one number. [line] is a line of the first text if it was removed, otherwise of the second
     * one. A long line has several rows, and [part] says which one this is. For a folded row, [part] is how many lines
     * are hidden, beginning with [line].
     */
    @JvmInline
    value class Row(val code: Long) {
        constructor(kind: Kind, line: Int, part: Int) : this((kind.ordinal.toLong() shl 62) or (line.toLong() shl 31) or part.toLong())

        val kind: Kind get() = Kind.entries[(code ushr 62).toInt()]
        val line: Int get() = ((code ushr 31) and 0x7FFFFFFF).toInt()
        val part: Int get() = (code and 0x7FFFFFFF).toInt()
    }

    val removed: Int = blocks.sumOf { if (it.changed) it.firstEnd - it.firstStart else 0 }
    val added: Int = blocks.sumOf { if (it.changed) it.secondEnd - it.secondStart else 0 }

    /** The highest line number. */
    val lines: Int get() = maxOf(first.size, second.size)

    /** Without unfolded parts. Made together with the comparison, so that opening the screen does not wait for it. */
    val folded: LongArray = rows(emptySet())

    private fun slices(kind: Kind) = if (kind == Kind.REMOVED) first else second

    fun text(row: Row): String = slices(row.kind).run {
        text.substring(cut(row.line, row.part), cut(row.line, row.part + 1))
    }

    /** The parts of [text] that are not in the other version of the line. */
    fun marks(row: Row): List<IntRange> {
        val marks = when (row.kind) {
            Kind.REMOVED -> firstMarks
            Kind.ADDED -> secondMarks
            else -> return emptyList()
        }[row.line] ?: return emptyList()
        val slices = slices(row.kind)
        val from = slices.cut(row.line, row.part)
        val to = slices.cut(row.line, row.part + 1)
        return (marks.indices step 2).mapNotNull { i ->
            val range = maxOf(marks[i], from) - from..<minOf(marks[i + 1], to) - from
            range.takeIf { !it.isEmpty() }
        }
    }

    /** Where [part] of a line begins, in the whole text. Never inside a character. */
    private fun Slices.cut(line: Int, part: Int): Int {
        val (start, end) = start(line) to end(line)
        val at = start + part.toLong() * PART
        if (at >= end) return end
        return at.toInt().let { if (it > start && text[it].isLowSurrogate()) it - 1 else it }
    }

    private fun parts(slices: Slices, line: Int): Int =
        ((slices.end(line) - slices.start(line) + PART - 1) / PART).coerceAtLeast(1)

    /** All rows as [Row.code]. [unfolded] are the first lines of the folded rows that the user has opened. */
    fun rows(unfolded: Set<Int>): LongArray {
        val rows = LongList()
        fun add(kind: Kind, line: Int) = repeat(parts(slices(kind), line)) { rows.add(Row(kind, line, it).code) }
        blocks.forEachIndexed { index, block ->
            val lines = block.secondStart..<block.secondEnd
            if (block.changed) {
                if (block.order != null) {
                    block.order.forEach { if (it >= 0) add(Kind.REMOVED, it) else add(Kind.ADDED, it.inv()) }
                } else {
                    for (line in block.firstStart..<block.firstEnd) add(Kind.REMOVED, line)
                    for (line in lines) add(Kind.ADDED, line)
                }
                return@forEachIndexed
            }
            // The lines next to a change stay visible, unless one of them alone would fill the screen.
            fun near(lines: IntProgression) = lines.asSequence().take(CONTEXT).takeWhile { parts(second, it) == 1 }.count()
            val before = if (index == 0) 0 else near(lines)
            val after = if (index == blocks.lastIndex) 0 else near(lines.reversed())
            val hidden = lines.first + before..lines.last - after
            val count = hidden.last - hidden.first + 1
            val small = count <= 0 || count < LEAST_HIDDEN && hidden.all { parts(second, it) == 1 }
            if (small || hidden.first in unfolded) {
                for (line in lines) add(Kind.SAME, line)
            } else {
                for (line in lines.first..<hidden.first) add(Kind.SAME, line)
                rows.add(Row(Kind.FOLDED, hidden.first, count).code)
                for (line in hidden.last + 1..lines.last) add(Kind.SAME, line)
            }
        }
        return rows.toArray()
    }

    /** What a comparison may cost, in steps of the search. [check] is called now and then and can stop it by throwing. */
    class Limits(val lines: Long = 60_000_000, val words: Long = 20_000_000, val check: () -> Unit = {})

    companion object {
        /** As much of a line as is laid out at once. */
        const val PART = 2_000
        private const val CONTEXT = 3
        private const val LEAST_HIDDEN = 4

        fun between(first: String, second: String, limits: Limits = Limits()): TextDiff {
            val (a, b) = lines(first) to lines(second)
            val budget = Budget(limits.lines, limits.check)
            val numbers = Numbers()
            val changes = changes(numbers.of(a), numbers.of(b), numbers.size, budget)
            limits.check()
            val words = WordMarks(a, b, Budget(limits.words, limits.check))
            val blocks = ArrayList<Block>()
            var (i, j) = 0 to 0
            while (i < a.size || j < b.size) {
                val (firstStart, secondStart) = i to j
                while (i < a.size && !changes.first[i] && !changes.second[j]) {
                    i++
                    j++
                }
                if (i > firstStart) {
                    blocks += Block(false, firstStart, i, secondStart, j)
                    continue
                }
                while (i < a.size && changes.first[i]) i++
                while (j < b.size && changes.second[j]) j++
                blocks += Block(true, firstStart, i, secondStart, j, words.order(firstStart, i, secondStart, j))
            }
            return TextDiff(a, b, blocks, words.first, words.second, budget.isSpent)
        }
    }
}

/** Parts of a text without a copy of each. Between two of them are [gap] characters. */
internal class Slices(val text: String, private val bounds: IntArray, private val gap: Int) {
    val size: Int get() = bounds.size - 1
    fun start(index: Int): Int = bounds[index]
    fun end(index: Int): Int = bounds[index + 1] - gap
}

/** A text has one line more than it has line breaks, so a missing last line break is a difference, too. */
private fun lines(text: String): Slices {
    val bounds = IntArray(text.count { it == '\n' } + 2)
    var line = 0
    for (at in text.indices) if (text[at] == '\n') bounds[++line] = at + 1
    bounds[line + 1] = text.length + 1
    return Slices(text, bounds, gap = 1)
}

/**
 * Whole words, runs of white space, runs of one other character, and single characters of scripts without spaces.
 * Accents and the invisible parts of emoji stay with what is before them.
 */
private fun words(text: String, start: Int, end: Int): Slices {
    val bounds = IntList()
    var at = start
    var previous = 0
    while (at < end) {
        val point = text.codePointAt(at)
        val type = when {
            Character.getType(point).toByte() in ATTACHED -> if (at == start) point else previous
            Character.isWhitespace(point) -> SPACE
            Character.isIdeographic(point) -> SINGLE
            Character.isLetterOrDigit(point) -> WORD
            else -> point
        }
        val attached = Character.getType(point).toByte() in ATTACHED && at > start
        if (type != previous || type == SINGLE && !attached || at == start) bounds.add(at)
        previous = type
        at += Character.charCount(point)
    }
    bounds.add(end)
    return Slices(text, bounds.toArray(), gap = 0)
}

private const val SPACE = -1
private const val WORD = -2
private const val SINGLE = -3
private val ATTACHED =
    setOf(Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK, Character.FORMAT)

/** Finds the lines that are versions of each other and what changed in them. */
private class WordMarks(private val a: Slices, private val b: Slices, private val budget: Budget) {
    /** By line: start and end of each changed part, in the whole text. */
    val first = HashMap<Int, IntArray>()
    val second = HashMap<Int, IntArray>()

    private class Line(val words: Slices, val numbers: IntArray) {
        /** Without white space, or two empty lines with some would look different. */
        fun length(index: Int) =
            if (Character.isWhitespace(words.text.codePointAt(words.start(index)))) 0 else words.end(index) - words.start(index)
        val length = numbers.indices.sumOf(::length)
    }

    /** See [TextDiff.Block.order]. Null if no line belongs to another one. */
    fun order(firstStart: Int, firstEnd: Int, secondStart: Int, secondEnd: Int): IntArray? {
        val (removed, added) = firstEnd - firstStart to secondEnd - secondStart
        if (removed == 0 || added == 0 || budget.isSpent) return null
        val pairs = if (removed.toLong() * added <= MOST_PAIRS) {
            val numbers = Numbers()
            val lines = List(removed) { read(a, firstStart + it, numbers) }
            val others = List(added) { read(b, secondStart + it, numbers) }
            pairs(lines, others, numbers.size)
        } else {
            // Too many to try all of them. Usually, a long list was changed in the same way in every line.
            (0..<minOf(removed, added)).mapNotNull { i ->
                if (budget.isSpent) return@mapNotNull null
                val numbers = Numbers()
                val (line, other) = read(a, firstStart + i, numbers) to read(b, secondStart + i, numbers)
                compare(line, other, numbers.size)?.let { Pair(i, i, line, other, it) }
            }
        }
        if (pairs.isEmpty()) return null
        val order = IntList()
        var (i, j) = firstStart to secondStart
        fun until(line: Int, other: Int) {
            while (i < line) order.add(i++)
            while (j < other) order.add(j++.inv())
        }
        for (pair in pairs) {
            until(firstStart + pair.line, secondStart + pair.other)
            first[i] = pair.first
            second[j] = pair.second
            until(i + 1, j + 1)
        }
        until(firstEnd, secondEnd)
        return order.toArray()
    }

    private fun read(slices: Slices, line: Int, numbers: Numbers): Line {
        budget.spend(slices.end(line) - slices.start(line) + LINE_COST)
        val words = words(slices.text, slices.start(line), slices.end(line))
        return Line(words, numbers.of(words))
    }

    private class Match(val changes: Changes, val similarity: Float)

    /** Keeps only the result, because there can be very many. */
    private inner class Pair(val line: Int, val other: Int, first: Line, second: Line, match: Match) {
        val first = ranges(first, match.changes.first)
        val second = ranges(second, match.changes.second)
    }

    private fun compare(line: Line, other: Line, kinds: Int): Match? {
        budget.spend(kinds)
        val changes = changes(line.numbers, other.numbers, kinds, budget)
        val same = line.numbers.indices.sumOf { if (changes.first[it]) 0 else line.length(it) }
        val length = maxOf(line.length, other.length)
        val similarity = if (length == 0) 1f else same.toFloat() / length
        return if (similarity >= SIMILAR) Match(changes, similarity) else null
    }

    /** The pairs, in the order of both texts, that together have the most in common. */
    private fun pairs(lines: List<Line>, others: List<Line>, kinds: Int): List<Pair> {
        val matches = lines.map { line -> others.map { if (budget.isSpent) null else compare(line, it, kinds) } }
        val best = Array(lines.size + 1) { FloatArray(others.size + 1) }
        for (i in lines.indices.reversed()) for (j in others.indices.reversed()) {
            val both = matches[i][j]?.let { it.similarity + best[i + 1][j + 1] } ?: 0f
            best[i][j] = maxOf(best[i + 1][j], best[i][j + 1], both)
        }
        var (i, j) = 0 to 0
        return buildList {
            while (i < lines.size && j < others.size) when (best[i][j]) {
                best[i + 1][j] -> i++
                best[i][j + 1] -> j++
                else -> {
                    add(Pair(i, j, lines[i], others[j], matches[i][j]!!))
                    i++
                    j++
                }
            }
        }
    }

    /** Changed words with only a space between them are one change. */
    private fun ranges(line: Line, changed: BooleanArray): IntArray {
        val ranges = IntList()
        var i = 0
        while (i < changed.size) {
            if (!changed[i]) {
                i++
                continue
            }
            ranges.add(line.words.start(i))
            while (i < changed.size && (changed[i] || i + 1 < changed.size && changed[i + 1] && line.length(i) == 0)) i++
            ranges.add(line.words.end(i - 1))
        }
        return ranges.toArray()
    }

    private companion object {
        const val MOST_PAIRS = 400

        /** What even an empty line costs. */
        const val LINE_COST = 100
        const val SIMILAR = 0.4f
    }
}

/** Gives equal slices the same number, beginning with 0. */
private class Numbers {
    var size = 0
        private set
    private var table = IntArray(64)   // the number + 1, or 0
    private var hashes = LongArray(32)
    private var places = IntArray(32)
    private var owners = arrayOfNulls<Slices>(32)

    fun of(slices: Slices) = IntArray(slices.size) { number(slices, it) }

    private fun number(slices: Slices, index: Int): Int {
        var hash = -0x340d631b7bdddcdbL   // FNV-1a
        for (at in slices.start(index)..<slices.end(index)) hash = (hash xor slices.text[at].code.toLong()) * 0x100000001b3L
        var slot = slot(hash)
        while (table[slot] != 0) {
            val number = table[slot] - 1
            if (hashes[number] == hash && equal(owners[number]!!, places[number], slices, index)) return number
            slot = (slot + 1) and (table.size - 1)
        }
        if (size == places.size) grow()
        hashes[size] = hash
        places[size] = index
        owners[size] = slices
        insert(size)
        return size++
    }

    private fun slot(hash: Long): Int = (hash xor (hash ushr 32)).toInt() and (table.size - 1)

    private fun insert(number: Int) {
        var slot = slot(hashes[number])
        while (table[slot] != 0) slot = (slot + 1) and (table.size - 1)
        table[slot] = number + 1
    }

    private fun grow() {
        hashes = hashes.copyOf(size * 2)
        places = places.copyOf(size * 2)
        owners = owners.copyOf(size * 2)
        table = IntArray(size * 4)
        for (number in 0..<size) insert(number)
    }

    private fun equal(a: Slices, i: Int, b: Slices, j: Int): Boolean {
        val length = a.end(i) - a.start(i)
        return length == b.end(j) - b.start(j) && a.text.regionMatches(a.start(i), b.text, b.start(j), length)
    }
}

/** Counted and not measured, so that the same texts have the same result everywhere. */
private class Budget(private var left: Long, private val check: () -> Unit) {
    private var calls = 0
    val isSpent: Boolean get() = left <= 0

    fun spend(steps: Int) {
        left -= steps
        if (++calls % 4096 == 0) check()
    }
}

/** What has no partner in the other text. All others are equal pairs, in the same order. */
private class Changes(val first: BooleanArray, val second: BooleanArray)

/** All values are below [kinds]. */
private fun changes(a: IntArray, b: IntArray, kinds: Int, budget: Budget): Changes {
    val (inA, inB) = BooleanArray(kinds) to BooleanArray(kinds)
    for (value in a) inA[value] = true
    for (value in b) inB[value] = true
    // What is in one text only cannot have a partner. Without it, texts with nothing in common need no search.
    val placesA = a.indices.filterToArray { inB[a[it]] }
    val placesB = b.indices.filterToArray { inA[b[it]] }
    val search = Search(IntArray(placesA.size) { a[placesA[it]] }, IntArray(placesB.size) { b[placesB[it]] }, budget)
    search.run()
    val changes = Changes(BooleanArray(a.size) { true }, BooleanArray(b.size) { true })
    placesA.forEachIndexed { i, place -> changes.first[place] = search.removed[i] }
    placesB.forEachIndexed { i, place -> changes.second[place] = search.added[i] }
    return changes
}

private inline fun IntRange.filterToArray(condition: (Int) -> Boolean): IntArray {
    val list = IntList()
    for (value in this) if (condition(value)) list.add(value)
    return list.toArray()
}

/**
 * The algorithm of E. Myers, "An O(ND) Difference Algorithm and Its Variations" (1986), in linear space: the shortest
 * way from the beginning and the one from the end meet somewhere, and both halves are solved in the same way. If they
 * do not meet within [MOST_CHANGES] changes, the text is divided at the place that is furthest from its end.
 */
private class Search(private val a: IntArray, private val b: IntArray, private val budget: Budget) {
    val removed = BooleanArray(a.size)
    val added = BooleanArray(b.size)

    private val limit = minOf(MOST_CHANGES, (a.size + b.size + 1) / 2 + 1)

    // By diagonal, that is by x - y: the furthest x that can be reached. Shifted by limit + 1.
    private val forward = IntArray(2 * limit + 3)
    private val backward = IntArray(2 * limit + 3)
    private var middleX = 0
    private var middleY = 0

    fun run() {
        val open = IntList()   // a stack, because the depth has no useful bound
        fun add(startA: Int, endA: Int, startB: Int, endB: Int) {
            open.add(startA)
            open.add(endA)
            open.add(startB)
            open.add(endB)
        }
        add(0, a.size, 0, b.size)
        while (open.size > 0) {
            var endB = open.removeLast()
            var startB = open.removeLast()
            var endA = open.removeLast()
            var startA = open.removeLast()
            while (startA < endA && startB < endB && a[startA] == b[startB]) {
                startA++
                startB++
            }
            while (startA < endA && startB < endB && a[endA - 1] == b[endB - 1]) {
                endA--
                endB--
            }
            if (startA == endA || startB == endB || budget.isSpent || !divide(startA, endA, startB, endB)) {
                removed.fill(true, startA, endA)
                added.fill(true, startB, endB)
                continue
            }
            val (x, y) = startA + middleX to startB + middleY
            add(x, endA, y, endB)
            add(startA, x, startB, y)
        }
    }

    /** Sets the middle, relative to the start. Returns false if there is none that makes the task smaller. */
    private fun divide(startA: Int, endA: Int, startB: Int, endB: Int): Boolean {
        val (width, height) = endA - startA to endB - startB
        val delta = width - height   // the diagonal of the end
        val zero = limit + 1
        fun found(x: Int, y: Int): Boolean {
            middleX = x
            middleY = y
            return x + y in 1..<width + height
        }
        for (changes in 0..limit) {
            // Outside of what was reached before.
            for (reached in arrayOf(forward, backward)) {
                reached[zero - changes - 1] = NOWHERE
                reached[zero + changes + 1] = NOWHERE
            }
            for (k in -changes..changes step 2) {
                var x = NOWHERE
                if (changes == 0) x = 0
                else {
                    val right = forward[zero + k - 1]
                    if (right != NOWHERE && right < width) x = right + 1
                    val down = forward[zero + k + 1]
                    if (down != NOWHERE && down - k <= height && down > x) x = down
                }
                if (x != NOWHERE) {
                    val from = x
                    while (x < width && x - k < height && a[startA + x] == b[startB + x - k]) x++
                    budget.spend(x - from + 1)
                    val opposite = k - delta
                    if (delta % 2 != 0 && opposite in -(changes - 1)..<changes) {
                        val end = backward[zero + opposite]
                        if (end != NOWHERE && end <= x) return found(x, x - k)
                    }
                }
                forward[zero + k] = x
            }
            for (k in -changes..changes step 2) {
                val diagonal = k + delta
                var x = NOWHERE
                if (changes == 0) x = width
                else {
                    val left = backward[zero + k + 1]
                    if (left != NOWHERE && left > 0) x = left - 1
                    val up = backward[zero + k - 1]
                    if (up != NOWHERE && up - diagonal >= 0 && (x == NOWHERE || up < x)) x = up
                }
                if (x != NOWHERE) {
                    val from = x
                    while (x > 0 && x - diagonal > 0 && a[startA + x - 1] == b[startB + x - diagonal - 1]) x--
                    budget.spend(from - x + 1)
                    if (delta % 2 == 0 && diagonal in -changes..changes) {
                        val end = forward[zero + diagonal]
                        if (end != NOWHERE && end >= x) return found(x, x - diagonal)
                    }
                }
                backward[zero + k] = x
            }
            if (budget.isSpent) return false
        }
        // The sum of x and y is how much of both texts is behind a point.
        var most = -1
        for (k in -limit..limit step 2) {
            val x = forward[zero + k]
            if (x != NOWHERE && 2 * x - k > most) {
                most = 2 * x - k
                found(x, x - k)
            }
        }
        var least = width + height - most
        for (k in -limit..limit step 2) {
            val x = backward[zero + k]
            if (x != NOWHERE && 2 * x - k - delta < least) {
                least = 2 * x - k - delta
                found(x, x - k - delta)
            }
        }
        return middleX + middleY in 1..<width + height
    }

    private companion object {
        const val MOST_CHANGES = 256
        const val NOWHERE = -1
    }
}

private class IntList {
    private var values = IntArray(16)
    var size = 0
        private set

    fun add(value: Int) {
        if (size == values.size) values = values.copyOf(size * 2)
        values[size++] = value
    }

    fun removeLast(): Int = values[--size]
    fun toArray(): IntArray = values.copyOf(size)
}

private class LongList {
    private var values = LongArray(64)
    private var size = 0

    fun add(value: Long) {
        if (size == values.size) values = values.copyOf(size * 2)
        values[size++] = value
    }

    fun toArray(): LongArray = values.copyOf(size)
}
