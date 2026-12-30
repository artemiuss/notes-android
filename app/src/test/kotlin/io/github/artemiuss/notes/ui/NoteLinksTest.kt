package io.github.artemiuss.notes.ui

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

class NoteLinksTest {
    /** What is underlined in the line, and what it opens. */
    private fun links(line: String) = linksIn(line).map { line.substring(it.start, it.end) to it.address }

    private fun assertLinks(line: String, vararg expected: Pair<String, String>) = assertEquals(expected.toList(), links(line), line)

    @Test
    fun `addresses in a text`() {
        assertLinks("no link here: a.b, 10:30, file.md")
        assertLinks("see https://example.com/a?b=c#d.", "https://example.com/a?b=c#d" to "https://example.com/a?b=c#d")
        assertLinks("(http://a.org/x_(y))", "http://a.org/x_(y)" to "http://a.org/x_(y)")
        assertLinks("www.example.com, me@example.com", "www.example.com" to "https://www.example.com", "me@example.com" to "mailto:me@example.com")
        assertLinks("сайт https://пример.укр/шлях тут", "https://пример.укр/шлях" to "https://пример.укр/шлях")
    }

    @Test
    fun `a link of Markdown is one link with its label`() {
        assertLinks("- [ ] [the map](https://a.org/m \"Map\") and [b](<http://b.org>)", "[the map](https://a.org/m \"Map\")" to "https://a.org/m", "[b](<http://b.org>)" to "http://b.org")
        assertLinks("[https://good.org](https://other.org)", "[https://good.org](https://other.org)" to "https://other.org")
        assertLinks("[note](Other.md) [x](javascript:alert(1)) [y](file:///etc/hosts) intent://a.b#Intent;end")
    }

    @Test
    fun `any line is searched, and quickly`() {
        val random = Random(5)
        val parts = listOf("[", "]", "(", ")", "<", ">", "http://", "a.b", "\"", " ", "@", "www.", "😀", "\\", "x")
        repeat(20_000) {
            val line = List(random.nextInt(30)) { parts.random(random) }.joinToString("")
            var end = 0
            for (link in linksIn(line)) {
                check(link.start >= end && link.end > link.start && link.end <= line.length) { line }
                end = link.end
            }
        }
        for (part in listOf("[", "[]", "[](", "[a](b(", "http://a", "a@", "(((")) {
            val time = kotlin.time.measureTime { linksIn((part + ".").repeat(LONGEST_LINE / (part.length + 1))) }
            check(time.inWholeMilliseconds < 500) { "$part: $time" }
        }
    }
}
