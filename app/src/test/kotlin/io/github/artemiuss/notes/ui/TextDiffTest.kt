package io.github.artemiuss.notes.ui

import io.github.artemiuss.notes.ui.TextDiff.Kind
import io.github.artemiuss.notes.ui.TextDiff.Row
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTimedValue
import org.junit.Test

class TextDiffTest {
    private fun TextDiff.all(): List<Row> {
        val starts = folded.map(::Row).filter { it.kind == Kind.FOLDED }.mapTo(HashSet()) { it.line }
        return rows(starts).map(::Row)
    }

    private fun Kind.sign() = when (this) {
        Kind.SAME -> " "
        Kind.REMOVED -> "-"
        Kind.ADDED -> "+"
        Kind.FOLDED -> "~"
    }

    /** Like the output of the program diff, with the changed parts in brackets. */
    private fun TextDiff.shown(rows: List<Row> = folded.map(::Row)) = rows.joinToString("\n") { row ->
        if (row.kind == Kind.FOLDED) return@joinToString "~${row.part}"
        val text = StringBuilder(text(row))
        for (range in marks(row).reversed()) text.insert(range.last + 1, "]").insert(range.first, "[")
        row.kind.sign() + text
    }

    private fun diff(first: String, second: String) = TextDiff.between(first, second).shown()

    /** The rows must give both texts back: this is what makes the comparison true, however rough it is. */
    private fun check(first: String, second: String, diff: TextDiff) {
        val rows = diff.all()
        fun text(vararg kinds: Kind) = buildString {
            for (row in rows) if (row.kind in kinds) {
                if (row.part == 0 && isNotEmpty()) append('\n')
                else if (row.part == 0) append('\u0000')   // so that an empty first line counts
                append(diff.text(row))
            }
        }.drop(1)
        assertEquals(first, text(Kind.SAME, Kind.REMOVED))
        assertEquals(second, text(Kind.SAME, Kind.ADDED))
        // The same for the way from the first text to the second one: only added lines come from the second text.
        val (a, b) = first.split('\n') to second.split('\n')
        val applied = diff.blocks.flatMap { if (it.changed) b.subList(it.secondStart, it.secondEnd) else a.subList(it.firstStart, it.firstEnd) }
        assertEquals(b, applied)
    }

    private fun distance(a: List<String>, b: List<String>): Int {
        var above = IntArray(b.size + 1)
        for (line in a) {
            val row = IntArray(b.size + 1)
            for (j in b.indices) row[j + 1] = if (line == b[j]) above[j] + 1 else maxOf(above[j + 1], row[j])
            above = row
        }
        return a.size + b.size - 2 * above.last()
    }

    @Test
    fun `changed, added and removed lines`() {
        assertEquals(" a\n b", diff("a\nb", "a\nb"))
        assertEquals(" a\n+x\n b", diff("a\nb", "a\nx\nb"))
        assertEquals("-a\n b", diff("a\nb", "b"))
        assertEquals(" a\n+", diff("a", "a\n"), "a missing last line break is a difference")
        assertEquals("-\n+a", diff("", "a"))
        assertEquals(" ", diff("", ""))
    }

    @Test
    fun `the changed words of a line are marked`() {
        assertEquals("-Serves [2], about 40 minutes.\n+Serves [4], about 40 minutes.", diff("Serves 2, about 40 minutes.", "Serves 4, about 40 minutes."))
        assertEquals("-- [ ] Паспорт\n+- [[x]] Паспорт".replace("[ ]", "[[ ]]"), diff("- [ ] Паспорт", "- [x] Паспорт"))
        assertEquals("-one two three four\n+one two [new words ]three four", diff("one two three four", "one two new words three four"))
        assertEquals("-a word\n+a word[  ]", diff("a word", "a word  "))
        assertEquals("-nothing here\n+completely different", diff("nothing here", "completely different"))
    }

    @Test
    fun `characters are never cut`() {
        assertEquals("-party tonight [😀]\n+party tonight [😃]", diff("party tonight 😀", "party tonight 😃"))
        assertEquals("-long word [e]\n+long word [e\u0301]", diff("long word e", "long word e\u0301"))
        val long = "😀".repeat(3_000)
        val diff = TextDiff.between("x$long", long)
        diff.all().forEach {
            assertFalse(diff.text(it).first().isLowSurrogate())
            assertFalse(diff.text(it).last().isHighSurrogate())
        }
        check("x$long", long, diff)
    }

    @Test
    fun `an old line is next to its new version`() {
        assertEquals(
            "+Before the trip\n-Take the [red] suitcase\n+Take the [blue] suitcase\n-Call [Anna] at noon\n+Call [Boris] at noon\n+Something else",
            diff("Take the red suitcase\nCall Anna at noon", "Before the trip\nTake the blue suitcase\nCall Boris at noon\nSomething else"),
        )
        // Too many lines to compare each with each.
        val (old, new) = List(30) { "Item $it costs 5" } to List(30) { "Item $it costs 7" }
        val shown = diff(old.joinToString("\n"), new.joinToString("\n")).lines()
        assertEquals(listOf("-Item 29 costs [5]", "+Item 29 costs [7]"), shown.takeLast(2))
    }

    @Test
    fun `long unchanged parts are folded and can be opened`() {
        val lines = List(20) { "line $it" }
        val text = lines.joinToString("\n")
        val changed = (lines.take(10) + "new" + lines.drop(10)).joinToString("\n")
        val diff = TextDiff.between(text, changed)
        assertEquals("~7\n line 7\n line 8\n line 9\n+new\n line 10\n line 11\n line 12\n~7", diff.shown())
        val fold = Row(diff.folded.last())
        val opened = diff.rows(setOf(fold.line)).map(::Row)
        assertEquals(1 + 3 + 1 + 10, opened.size)
        assertEquals(" line 19", diff.shown(opened.takeLast(1)))
        assertEquals("~20", diff(text, text))
        assertEquals(" a\n b\n c", diff("a\nb\nc", "a\nb\nc"), "too short to fold")
        // One long line would fill the screen, although it is only one.
        val long = "word ".repeat(2_000)
        assertEquals("~1\n+x", diff(long, "$long\nx"))
    }

    @Test
    fun `random texts come out complete, and the comparison is the shortest one`() {
        val random = Random(20261230)
        repeat(4_000) {
            val alphabet = random.nextInt(1, 8)
            fun text(length: Int) = List(length) { "abcdefgh"[random.nextInt(alphabet)].toString().repeat(random.nextInt(3)) }
            val a = text(random.nextInt(25))
            val b = if (random.nextBoolean()) text(random.nextInt(25)) else a.toMutableList().apply {
                repeat(random.nextInt(4)) { if (isNotEmpty()) removeAt(random.nextInt(size)) }
                repeat(random.nextInt(4)) { add(random.nextInt(size + 1), "new") }
            }
            val (first, second) = a.joinToString("\n") to b.joinToString("\n")
            val diff = TextDiff.between(first, second)
            check(first, second, diff)
            assertFalse(diff.rough)
            assertEquals(distance(first.split('\n'), second.split('\n')), diff.removed + diff.added, "$a\n$b")
            // The same texts without the time to compare them.
            check(first, second, TextDiff.between(first, second, TextDiff.Limits(random.nextLong(60), random.nextLong(400))))
        }
    }

    @Test
    fun `random long texts come out complete, also when the search takes a short cut`() {
        val random = Random(7)
        repeat(30) { round ->
            val words = List(random.nextInt(2, 3_000)) { "word$it" }
            fun line() = List(random.nextInt(6)) { words.random(random) }.joinToString(" ")
            val a = List(3_000) { line() }
            val b = if (round % 2 == 0) a.shuffled(random) else a.flatMap {
                when (random.nextInt(4)) {
                    0 -> listOf()
                    1 -> listOf(it, line())
                    2 -> listOf(it.replaceFirst("word", "WORD"))
                    else -> listOf(it)
                }
            }
            val (first, second) = a.joinToString("\n") to b.joinToString("\n")
            check(first, second, TextDiff.between(first, second))
        }
    }

    @Test
    fun `the largest texts are compared within seconds`() {
        val random = Random(1)
        val size = TextFormat.MAX_BYTES
        val numbers = List(size / 8) { "%07d".format(it) }
        fun few(kinds: Int) = List(size / 2) { ('a' + random.nextInt(kinds)).toString() }.joinToString("\n")
        val sentence = List(size / 8) { "w%06d".format(random.nextInt(1_000_000)) }
        val texts = mapOf(
            "nothing in common" to (numbers.joinToString("\n") to numbers.joinToString("\n") { "x$it" }),
            "another order" to (numbers.joinToString("\n") to numbers.shuffled(random).joinToString("\n")),
            "backwards" to (numbers.joinToString("\n") to numbers.reversed().joinToString("\n")),
            "one character in a line" to (few(20) to few(20)),
            "two kinds of lines" to (few(2) to few(2)),
            "only line breaks" to ("\n".repeat(size) to "\n".repeat(size / 2)),
            "one line" to (sentence.joinToString(" ") to sentence.shuffled(random).joinToString(" ")),
            "one line without words" to ("ab".repeat(size / 2) to "ba".repeat(size / 2 - 1)),
            "one line of signs" to ("+-".repeat(size / 2) to "-+*".repeat(size / 3)),
            "every line a little different" to (numbers.joinToString("\n") { "a $it b" } to numbers.joinToString("\n") { "a $it c" }),
        )
        for ((name, pair) in texts) {
            val (diff, time) = measureTimedValue { TextDiff.between(pair.first, pair.second) }
            println("$name: $time, rough: ${diff.rough}")
            assertTrue(time < 5.seconds, "$name took $time")
            check(pair.first, pair.second, diff)
        }
    }

    @Test
    fun `a large text with a few changes is compared exactly`() {
        val lines = List(100_000) { "The line with the number $it" }
        val changed = lines.toMutableList()
        for (i in 500..<lines.size step 1_000) changed[i] = "The line with the number $i, changed"
        val diff = TextDiff.between(lines.joinToString("\n"), changed.joinToString("\n"))
        assertEquals(100 to 100, diff.removed to diff.added)
        assertFalse(diff.rough)
        assertEquals("+The line with the number 99500[, changed]", diff.shown().lines().last { it.startsWith("+") })
    }

    @Test
    fun `without the time for a full comparison, the result says that it is rough`() {
        val text = List(1_000) { "$it" }
        val (first, second) = text.joinToString("\n") to text.shuffled(Random(1)).joinToString("\n")
        val rough = TextDiff.between(first, second, TextDiff.Limits(lines = 1_000))
        assertTrue(rough.rough)
        assertFalse(TextDiff.between(first, second).rough)
        assertTrue(rough.removed > TextDiff.between(first, second).removed)
        check(first, second, rough)
    }

    @Test
    fun `a comparison that is not needed any more stops`() {
        class Stop : Exception()
        val text = List(100_000) { "$it" }
        val (first, second) = text.joinToString("\n") to text.shuffled(Random(1)).joinToString("\n")
        var checks = 0
        TextDiff.between(first, second, TextDiff.Limits { checks++ })
        assertTrue(checks > 100, "asked only $checks times")
        assertFailsWith<Stop> { TextDiff.between(first, second, TextDiff.Limits { if (--checks < 50) throw Stop() }) }
        assertEquals(49, checks)
    }
}
