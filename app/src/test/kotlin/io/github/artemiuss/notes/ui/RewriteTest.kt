package io.github.artemiuss.notes.ui

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

/** "Replace all" without a screen. In the examples, `|` is the cursor. */
class RewriteTest {
    private fun apply(text: String, edit: Edit) = text.replaceRange(edit.start, edit.end, edit.text)

    private fun replace(marked: String, query: String, new: String): String {
        val cursor = marked.indexOf('|')
        val text = marked.replace("|", "")
        val change = replaceAll(text, findAll(text, query), query.length, new) ?: return marked
        val result = apply(text, change.edit)
        return if (cursor < 0) result else StringBuilder(result).insert(change.move(cursor), '|').toString()
    }

    private fun count(text: String, query: String, new: String) =
        replaceAll(text, findAll(text, query), query.length, new)?.count

    @Test
    fun `every match is replaced, whatever its case, by exactly what was entered`() {
        assertEquals("a dog, dog and dog.", replace("a cat, Cat and CAT.", "cat", "dog"))
        assertEquals("Їжак", replace("їЖАК", "їжак", "Їжак"))
        assertEquals("$1 \\n $1", replace("a \\n A", "a", "$1"), "no patterns")
        assertEquals(3, count("a cat, Cat and CAT.", "cat", "dog"))
    }

    @Test
    fun `an empty replacement deletes`() {
        assertEquals("", replace("aaa", "a", ""))
        assertEquals("one two", replace("one, two,", ",", ""))
        assertEquals("ab", replace("a\n\nb", "\n", ""))
    }

    @Test
    fun `what is new is not searched again`() {
        assertEquals("aaaaaa", replace("aaa", "a", "aa"))
        assertEquals("aa", replace("aaaa", "aa", "a"))
        assertEquals("aba", replace("ababa", "aba", "a"))
        assertEquals("ab", replace("aabb", "ab", ""), "a new match has come together")
    }

    @Test
    fun `line breaks and emoji`() {
        assertEquals("a, b, c", replace("a\nb\nc", "\n", ", "))
        assertEquals("a\nb", replace("a;b", ";", "\n"))
        assertEquals("😁 x 😁", replace("😀 x 😀", "😀", "😁"))
        assertEquals("😀", replace("😀", "\uD83D", ""), "half of an emoji is not a match")
        assertEquals("😀", replace("😀", "\uDE00", ""))
        assertEquals(listOf(2), findAll("😀😁", "😁"))
    }

    @Test
    fun `only real changes count`() {
        assertEquals(1, count("Cat cat", "cat", "cat"))
        assertNull(count("cat cat", "cat", "cat"))
        assertNull(count("dog", "cat", "x"))
        assertNull(count("dog", "", "x"))
    }

    @Test
    fun `the cursor stays at its text`() {
        assertEquals("|dogs a dogs", replace("|cat a cat", "cat", "dogs"))
        assertEquals("dogs| a dogs", replace("ca|t a cat", "cat", "dogs"))
        assertEquals("dogs| a dogs", replace("cat| a cat", "cat", "dogs"))
        assertEquals("dogs a| dogs", replace("cat a| cat", "cat", "dogs"))
        assertEquals("dogs a dogs|", replace("cat a cat|", "cat", "dogs"))
        assertEquals(" a| ", replace("cat a| cat", "cat", ""))
        assertEquals("|cat dogs", replace("|cat Cat".replace("Cat", "bird"), "bird", "dogs"))
    }

    @Test
    fun `random texts are the same as with a replacement from left to right, and undo is exact`() {
        val random = Random(1)
        repeat(5_000) { round ->
            fun part(size: Int) = (1..random.nextInt(size + 1)).joinToString("") { listOf("a", "A", "b", "\n", "😀", " ").random(random) }
            val text = part(30)
            val query = part(3).ifEmpty { "a" }
            val new = part(4)
            // The slow and obvious way.
            val expected = StringBuilder()
            var at = 0
            while (at < text.length) {
                if (text.regionMatches(at, query, 0, query.length, ignoreCase = true)) {
                    expected.append(new)
                    at += query.length
                } else expected.append(text[at++])
            }
            val change = replaceAll(text, findAll(text, query), query.length, new)
            val result = if (change == null) text else apply(text, change.edit)
            assertEquals(expected.toString(), result, "round $round: '$query' to '$new'")
            if (change == null) return@repeat
            val history = TextHistory()
            history.record(change.edit.start, text.substring(change.edit.start, change.edit.end), change.edit.text, alone = true)
            assertEquals(text, apply(result, history.undo(result)!!))
            assertEquals(result, apply(text, history.redo(text)!!))
            val places = (0..text.length).map(change.move)
            assertEquals(places.sorted(), places)
            assertEquals(result.length, places.last())
        }
    }

    @Test
    fun `the longest text with very many matches`() {
        val text = "word cat, and more \n".repeat(100_000)
        val time = measureTime {
            val change = replaceAll(text, findAll(text, "cat"), 3, "horse")!!
            assertEquals(100_000, change.count)
            assertEquals(text.replace("cat", "horse"), apply(text, change.edit))
        }
        println("2 MB, 100,000 matches: $time")
        assertTrue(time < 5.seconds, "$time")
    }
}
