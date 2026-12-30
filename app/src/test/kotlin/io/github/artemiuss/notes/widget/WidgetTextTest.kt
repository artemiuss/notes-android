package io.github.artemiuss.notes.widget

import io.github.artemiuss.notes.ui.RichText
import io.github.artemiuss.notes.ui.RichText.Span
import io.github.artemiuss.notes.ui.RichText.Style
import io.github.artemiuss.notes.ui.tickSeen
import io.github.artemiuss.notes.widget.WidgetLine.Kind
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import org.junit.Test

class WidgetTextTest {
    /** One line of text per entry: the kind, the marker and the text. */
    private fun show(text: String, markdown: Boolean = true) =
        widgetLines(text, markdown).map { "${it.kind} ${it.marker.replace('\u2003', '_').replace('\u2002', ' ')}|${it.text.text}" }

    @Test
    fun `a shopping list has boxes where the text has them`() {
        val text = "# Shopping\n\n- [ ] Milk\n  - [x] **Oat** milk\n1. [X] Bread\n"
        assertEquals(listOf("HEADING |Shopping", "GAP |", "OPEN |Milk", "DONE _|Oat milk", "DONE |Bread"), show(text))
        val boxes = widgetLines(text, true).filter { it.box >= 0 }
        assertEquals(listOf(' ', 'x', 'X'), boxes.map { text[it.box] })
        assertEquals(RichText("Oat milk", listOf(Span(0, 3, Style.BOLD))), boxes[1].text)
    }

    @Test
    fun `marks become a look, and everything else stays readable`() {
        assertEquals(listOf("TEXT • |a", "TEXT _2. |b", "TEXT |> quote", "TEXT |---", "TEXT |2 * 3 a_b"), show("* a\n  2. b\n> quote\n---\n2 * 3 a_b"))
        val line = widgetLines("*i* ~~s~~ `c` [l](https://a_b_c)", true).single()
        assertEquals("i s c [l](https://a_b_c)", line.text.text)
        assertEquals(setOf(Span(0, 1, Style.ITALIC), Span(2, 3, Style.STRIKETHROUGH), Span(4, 5, Style.CODE)), line.text.spans.toSet())
        assertEquals(listOf("HEADING |T", "CODE |- [ ] no box", "TEXT |after"), show("## T\n```\n- [ ] no box\n```\nafter"))
    }

    @Test
    fun `a text file has boxes but no Markdown`() {
        assertEquals(listOf("TEXT |# a", "OPEN |*b*", "TEXT |  c"), show("# a\n- [ ] *b*\n  c", markdown = false))
    }

    @Test
    fun `empty lines are not worth much space`() {
        assertEquals(emptyList(), show(""))
        assertEquals(emptyList(), show("\n \n\t\n"))
        assertEquals(listOf("TEXT |a", "GAP |", "TEXT |b"), show("\n\na\n\n \n\nb\n\n\n"))
        assertEquals(listOf("OPEN |"), show("- [ ]"))
    }

    @Test
    fun `a long note says where it ends`() {
        val lines = widgetLines((1..1000).joinToString("\n") { "- [ ] entry $it" }, true)
        assertEquals(101, lines.size)
        assertEquals(Kind.END, lines.last().kind)
        assertEquals(100, widgetLines((1..100).joinToString("\n") { "$it" } + "\n\n", true).size)

        val long = widgetLines("a".repeat(5_999) + "😀 and more", true)
        assertEquals("a".repeat(5_999) + "…", long[0].text.text)
        assertEquals(listOf(Kind.TEXT, Kind.END), long.map { it.kind })
        assertEquals(listOf(Kind.TEXT), widgetLines("a".repeat(6_000), true).map { it.kind })
        assertEquals(listOf(Kind.TEXT, Kind.END), widgetLines("a".repeat(6_000) + "\nb", true).map { it.kind })
    }

    // --- which box a tap means -----------------------------------------------------------------------------------

    private fun tap(seen: String, now: String): String? {
        val at = seen.indexOf('|')
        return tickSeen(seen.removeRange(at, at + 1), at, now)?.let { now.replaceRange(it.start, it.end, it.text) }
    }

    @Test
    fun `a tap gives the box the state that the user wanted`() {
        assertEquals("- [x] a\n- [ ] b", tap("- [| ] a\n- [ ] b", "- [ ] a\n- [ ] b"))
        assertEquals("- [ ] a", tap("- [|x] a", "- [x] a"))
        assertEquals("- [x] a", tap("- [| ] a", "- [x] a"), "the second of two taps")
    }

    @Test
    fun `the box is found again in a newer text`() {
        assertEquals("- [x] a\n- [x] b\n- [x] c", tap("- [ ] a\n- [| ] b\n- [ ] c", "- [x] a\n- [ ] b\n- [x] c"), "other boxes were ticked")
        assertEquals("- [ ] new\n- [x] a", tap("- [| ] a", "- [ ] new\n- [ ] a"))
        assertEquals("- [x] a\n- [ ] new", tap("- [| ] a", "- [ ] a\n- [ ] new"))
        assertEquals("- [x] b", tap("- [ ] a\n- [| ] b", "- [ ] b"))
    }

    @Test
    fun `without certainty nothing is ticked`() {
        assertEquals(null, tap("- [| ] milk", "- [ ] milk, 2 l"))
        assertEquals(null, tap("- [| ] a\n- [ ] b", "- [ ] b"))
        assertEquals(null, tap("- [ ] a\n- [| ] b\n- [ ] c", "- [ ] c\n- [ ] b\n- [ ] a"))
        assertEquals(null, tap("- [ ] milk\n- [| ] milk", "- [ ] milk"))
        assertEquals(null, tap("- [| ] a", ""))
        assertEquals(null, tap("- |[ ] a", "- [ ] a"), "not a place that the widget would send")
        assertEquals(null, tickSeen("- [ ] a", 99, "- [ ] a"))
        assertEquals(null, tickSeen("", 0, ""))
    }

    /** Lines are added, removed, moved and ticked at random. All of them are different, so another box would be noticed. */
    @Test
    fun `whatever has changed, it is never another box`() {
        var found = 0
        for (seed in 0 until 5_000) {
            val random = Random(seed)
            var next = 0
            fun line() = (if (random.nextInt(3) == 0) "text " else "- [${" x".random(random)}] entry ") + next++
            val seen = MutableList(random.nextInt(1, 7)) { line() }
            val now = seen.toMutableList()
            repeat(random.nextInt(4)) {
                when (random.nextInt(4)) {
                    0 -> now.add(random.nextInt(now.size + 1), line())
                    1 -> if (now.isNotEmpty()) now.removeAt(random.nextInt(now.size))
                    2 -> now.shuffle(random)
                    3 -> if (now.isNotEmpty()) now.indices.random(random).let { i ->
                        now[i] = if ("[ ]" in now[i]) now[i].replace("[ ]", "[x]") else now[i].replace("[x]", "[ ]")
                    }
                }
            }
            val text = seen.joinToString("\n")
            val box = widgetLines(text, true).filter { it.box >= 0 }.randomOrNull(random) ?: continue
            val before = now.joinToString("\n")
            val edit = tickSeen(text, box.box, before) ?: continue
            found++
            val after = before.replaceRange(edit.start, edit.end, edit.text)
            assertEquals(before.length, after.length)
            assertNotEquals(text[box.box] == ' ', edit.text == " ", "seed $seed")
            val line = after.split('\n').single { it.substringAfter("] ") == box.text.text }
            assertTrue("[${edit.text}]" in line, "seed $seed")
            assertEquals(now.filter { box.text.text !in it }, after.split('\n').filter { box.text.text !in it }, "seed $seed")
        }
        assertTrue(found > 1_000, "$found")
    }
}
