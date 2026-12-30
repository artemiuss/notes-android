package io.github.artemiuss.notes.ui

import io.github.artemiuss.notes.ui.MarkdownRow.Code
import io.github.artemiuss.notes.ui.MarkdownRow.Gap
import io.github.artemiuss.notes.ui.MarkdownRow.Item
import io.github.artemiuss.notes.ui.MarkdownRow.Paragraph
import io.github.artemiuss.notes.ui.MarkdownRow.Quote
import io.github.artemiuss.notes.ui.MarkdownRow.TableRow
import io.github.artemiuss.notes.ui.MarkdownRow.Title
import io.github.artemiuss.notes.ui.RichText.Span
import io.github.artemiuss.notes.ui.RichText.Style
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.commonmark.ext.gfm.tables.TableCell
import org.junit.Test

/** The conversion of a note into the rows of the reading view, without Android. */
class MarkdownTest {
    /** One line for a row: `>` for a quote, the marker of a list item or a dot if it goes on, and the content. */
    private fun show(text: String) = markdownRows(text).joinToString("\n") { row ->
        val containers = row.containers.mapIndexed { index, container ->
            when (container) {
                is Quote -> ">"
                is Item ->
                    if (index < row.shared) "."
                    else (container.number ?: "-") + when (container.done) { true -> "[x]"; false -> "[ ]"; null -> "" }
            }
        }
        (containers + show(row.content)).joinToString(" ")
    }

    private fun show(content: MarkdownRow.Content) = when (content) {
        is Paragraph -> show(content.text)
        is Title -> "h${content.level} ${show(content.text)}"
        is Code -> "code ${content.text.replace("\n", "|")}"
        is TableRow -> content.cells.joinToString(" | ", "row ") { show(it) }
        MarkdownRow.Rule -> "rule"
    }

    /** The styles as tags, for texts in which they do not overlap crosswise. */
    private fun show(text: RichText): String {
        val out = StringBuilder()
        for (index in 0..text.text.length) {
            text.spans.filter { it.end == index }.sortedByDescending { it.start }.forEach { out.append("</${it.style.name.first()}>") }
            text.spans.filter { it.start == index }.sortedByDescending { it.end }.forEach { out.append("<${it.style.name.first()}>") }
            if (index < text.text.length) out.append(text.text[index])
        }
        return out.toString().replace("\n", "|")
    }

    private fun text(markdown: String) = (markdownRows(markdown).single().content as Paragraph).text

    private fun plain(rows: List<MarkdownRow>) = rows.joinToString("\n") {
        when (val content = it.content) {
            is Paragraph -> content.text.text
            is Title -> content.text.text
            is Code -> content.text
            is TableRow -> content.cells.joinToString("|") { cell -> cell.text }
            MarkdownRow.Rule -> "---"
        }
    }

    @Test
    fun `headings, paragraphs and rules`() {
        assertEquals("h1 One\nh6 Six\ntext\nrule\nh2 Under", show("# One\n###### Six ##\ntext\n\n***\nUnder\n---"))
        assertEquals("####### seven\n\n#tag".replace("\n\n", "\n"), show("####### seven\n\n#tag"))
    }

    @Test
    fun `lines of a paragraph stay lines`() {
        assertEquals("milk|bread|eggs|salt", show("milk\nbread  \neggs\\\nsalt"))
        assertEquals("a\nb", show("a\n\n\n\nb"))
    }

    @Test
    fun `styles inside a line`() {
        assertEquals("<B>bold</B> <I>it</I> <S>gone</S> <C>a*b*</C>", show("**bold** _it_ ~~gone~~ `a*b*`"))
        assertEquals("snake_case_name 2 * 3 * 4", show("snake_case_name 2 * 3 * 4"))
        assertEquals(setOf(Span(0, 4, Style.BOLD), Span(0, 4, Style.ITALIC)), text("***both***").spans.toSet())
        assertEquals("~5 km~, *literal*, © & ä", show("~5 km~, \\*literal\\*, &copy; &amp; &auml;"))
    }

    @Test
    fun `code keeps its lines, spaces and characters`() {
        assertEquals("code fun a() {|    **b**||\t<c>|}", show("```kotlin\nfun a() {\n    **b**\n\n\t<c>\n}\n```"))
        assertEquals("code one|  two", show("    one\n      two"))
        assertEquals("code ", show("```\n```"))
        assertEquals("code not closed", show("```\nnot closed"))
    }

    @Test
    fun `lists are numbered from their start and can be nested`() {
        assertEquals(
            "- a\n. - b\n. . 7. c\n. . 8. d\n. . . more\n- e",
            show("- a\n  - b\n\n    7. c\n    3. d\n\n       more\n- e"),
        )
        assertEquals("0) zero\n1) one", show("0) zero\n1) one"))
        assertEquals("999999999. a\n1000000000. b", show("999999999. a\n1. b"))
        assertEquals("- \n- b\n- - c", show("-\n- b\n- - c"))
        val item = markdownRows((1..10).joinToString("\n") { "$it. x" }).first().containers.single() as Item
        assertEquals("10.".length, item.longestNumber)
    }

    @Test
    fun `task boxes`() {
        assertEquals("-[ ] open\n-[x] done\n-[x] <B>Done</B>\n- [y] no", show("- [ ] open\n- [x] done\n- [X] **Done**\n- [y] no"))
        assertEquals("1.[x] a\n. -[ ] b", show("1. [x] a\n   - [ ] b"))
        assertEquals("[ ] not in a list", show("[ ] not in a list"))
    }

    @Test
    fun `quotes can be nested and hold other blocks`() {
        assertEquals("> a|b\n> > c\n> - d\n> code e\nf", show("> a\n> b\n>> c\n>\n> - d\n>\n> ```\n> e\n> ```\n\nf"))
        val (first, second) = markdownRows("> a\n\n<!-- -->\n\n> b").filter { it.containers.isNotEmpty() }
        assertTrue(first.containers.single() !== second.containers.single())
        assertEquals(0, second.shared)
        assertEquals(listOf(0, 1), markdownRows("> a\n>\n> b").map { it.shared })
    }

    @Test
    fun `the space between rows depends on what they are`() {
        fun gaps(text: String) = markdownRows(text).map { it.gap }
        assertEquals(listOf(Gap.NONE, Gap.LINE, Gap.LINE, Gap.PARAGRAPH), gaps("- a\n- b\n  - c\n\ntext"))
        assertEquals(listOf(Gap.NONE, Gap.PARAGRAPH), gaps("- a\n\n- b"))
        assertEquals(listOf(Gap.NONE, Gap.SECTION, Gap.PARAGRAPH, Gap.PARAGRAPH), gaps("a\n# b\nc\n> d"))
        assertEquals(listOf(Gap.NONE, Gap.NONE), gaps("| a |\n|---|\n| b |"))
    }

    @Test
    fun `tables`() {
        val text = "| Name | Price | N |\n|:--|--:|:-:|\n| **Tea** | 25 ₴ |\n| a \\| b | [x](http://y) | `c` |\n\nafter"
        assertEquals("row Name | Price | N\nrow <B>Tea</B> | 25 ₴ | \nrow a | b | <L>x</L> | <C>c</C>\nafter", show(text))
        val table = (markdownRows(text).first().content as TableRow).table
        assertEquals(listOf(TableCell.Alignment.LEFT, TableCell.Alignment.RIGHT, TableCell.Alignment.CENTER), table.alignments)
        assertNull((markdownRows("a|b\n-|-").first().content as TableRow).table.alignments[0])
    }

    @Test
    fun `links have an address only if it may be opened`() {
        assertEquals(RichText("see this", listOf(Span(4, 8, Style.LINK, "https://a.b/c?d=1"))), text("see [this](https://a.b/c?d=1 \"title\")"))
        assertEquals(RichText("a@b.cd", listOf(Span(0, 6, Style.LINK, "mailto:a@b.cd"))), text("<a@b.cd>"))
        assertEquals("<L>https://x.y/a_b_c</L>, <L>www.x.y</L>.", show("https://x.y/a_b_c, www.x.y."))
        assertEquals("http://www.x.y", text("www.x.y").spans.single().address)
        assertEquals("<L>http://a.b</L>", show("[](http://a.b)"))
        assertEquals("<L>text</L>\n<M>[ref]: <L>http://a.b</L> \"t\"</M>", show("[text][ref]\n\n[ref]: http://a.b 't'"))

        for (address in listOf("javascript:alert(1)", "file:///etc/hosts", "intent://x#Intent;end", "content://a/b", "tel:112", "Other.md", "#part", "//a.b", "data:,x")) {
            assertEquals("a<M> ($address)</M>", show("[a]($address)"), address)
            assertFalse(canOpen(address), address)
        }
        assertEquals("ftp://a.b", show("ftp://a.b"))
        for (address in listOf("", "http", "http:", ":", "httpſ://a", " http://a", "\thttp://a", "http ://a", "http:" + "a".repeat(20_000))) {
            assertFalse(canOpen(address), address)
        }
        for (address in listOf("http://a", "HTTPS://A", "Mailto:a@b")) assertTrue(canOpen(address), address)
    }

    @Test
    fun `images and raw HTML are only text`() {
        assertEquals("a cat<M> (<L>http://a.b/c.png</L>)</M>", show("![a *cat*](http://a.b/c.png)".replace("*", "")))
        assertEquals("a<M> (img/c.png)</M> <M>d.png</M>", show("![a](img/c.png) ![](d.png)"))
        assertEquals("<L>a<M> (http://i)</M></L>", show("[![a](http://i)](http://b)"))
        assertEquals("<div onclick=\"x\">|<b>*a*</b>|</div>", show("<div onclick=\"x\">\n<b>*a*</b>\n</div>"))
        assertEquals("a <b>c</b> <!-- d -->", show("a <b>c</b> <!-- d -->"))
        assertEquals(202, text("![](data:image/png;base64,${"A".repeat(100_000)})").text.length + 1)
    }

    @Test
    fun `a long text is cut into parts that make up the text again`() {
        fun check(text: RichText): List<RichText> {
            val parts = text.pieces()
            for (part in parts) {
                assertTrue(part.text.length <= 1_000 && part.text.count { it == '\n' } < 40)
                assertTrue(part.spans.count { it.style == Style.LINK } <= 40)
                assertTrue(part.spans.all { it.start in 0..<it.end && it.end <= part.text.length })
                assertFalse(part.text.firstOrNull()?.isLowSurrogate() == true || part.text.lastOrNull()?.isHighSurrogate() == true)
            }
            assertEquals(text.text.replace("\n", ""), parts.joinToString("") { it.text }.replace("\n", ""))
            // The same characters are bold and linked as before.
            for (style in listOf(Style.BOLD, Style.LINK)) {
                fun marked(from: RichText) =
                    from.spans.filter { it.style == style }.joinToString("") { from.text.substring(it.start, it.end) }.replace("\n", "")
                assertEquals(marked(text), parts.joinToString("") { marked(it) })
            }
            return parts
        }
        val words = List(5_000) { "word$it" }.joinToString(" ")
        check(RichText(words, listOf(Span(10, 30_000, Style.BOLD), Span(990, 1_010, Style.LINK, "http://a"))))
            .dropLast(1).forEach { assertTrue(it.text.endsWith(" ")) }
        check(RichText("x" + "😀".repeat(3_000)))
        check(RichText("a".repeat(1_000)))
        check(RichText("a".repeat(1_001)))
        check(RichText("a".repeat(999) + "\n" + "b".repeat(1_000)))
        val short = check(RichText("a\n".repeat(500)))
        assertEquals("a\n".repeat(500), short.joinToString("\n") { it.text })
        val links = text("[a](http://b)".repeat(39)).run { copy(text = text.repeat(10), spans = List(390) { Span(it, it + 1, Style.LINK, "http://b") }) }
        assertEquals(10, check(links).size)
    }

    @Test
    fun `long blocks become many rows`() {
        val list = markdownRows(List(2_000) { "- item $it" }.joinToString("\n"))
        assertEquals(2_000, list.size)
        assertEquals("item 1999", (list.last().content as Paragraph).text.text)

        val paragraph = List(20_000) { "word$it" }.joinToString(" ")
        val parts = markdownRows("**$paragraph**")
        assertTrue(parts.size > 100 && parts.drop(1).all { it.gap == Gap.NONE })
        assertEquals(paragraph, parts.joinToString("") { (it.content as Paragraph).text.text })

        val lines = List(5_000) { "    line $it" }.joinToString("\n")
        val code = markdownRows("```\n$lines\n```")
        assertTrue(code.size > 100)
        assertEquals(lines, code.joinToString("\n") { (it.content as Code).text })

        val table = markdownRows("|a|b|\n|-|-|\n" + List(1_000) { "|$it|x|" }.joinToString("\n"))
        assertEquals(1_001, table.size)
        assertEquals("999", (table.last().content as TableRow).cells.first().text)
        assertTrue(markdownRows("# " + "t".repeat(100_000)).size >= 100)
        assertTrue(markdownRows("<pre>\n" + "h\n".repeat(50_000)).size > 1_000)
    }

    @Test
    fun `tables that cannot be shown as one are still there`() {
        val wide = "|" + "a|".repeat(100) + "\n|" + "-|".repeat(100) + "\n|" + "b|".repeat(100)
        assertEquals(List(100) { "a" }.joinToString(" | ") + "\n" + List(100) { "b" }.joinToString(" | "), show(wide))
        val long = markdownRows("|a|b|\n|-|-|\n|" + "c ".repeat(5_000) + "|**d**|")
        assertTrue(long.size > 10 && long.all { it.content is Paragraph })
        assertEquals("| <B>d</B>", show(long.last().content).takeLast(10))
        // Few characters, but 25 million cells.
        val huge = "|" + "a|".repeat(5_000) + "\n|" + "-|".repeat(5_000) + "\n" + "|b\n".repeat(5_000)
        val rows = markdownRows(huge)
        assertEquals(huge.count { it == 'b' }, plain(rows).count { it == 'b' })
    }

    @Test
    fun `hostile texts need neither much time nor much stack, and nothing is missing`() {
        val n = 1_000
        val texts = mapOf(
            "quotes" to ">".repeat(n) + "x",
            "quotes with spaces" to "> ".repeat(n) + "x\n" + "> ".repeat(n) + "x",
            "lists in a line" to "- ".repeat(n) + "x",
            "numbered lists in a line" to "1. ".repeat(n) + "x",
            "list levels" to (0 until n).joinToString("\n") { " ".repeat(2 * it) + "- x" },
            "quotes and lists" to "> - ".repeat(n) + "x",
            "bold" to "**".repeat(20 * n) + "x" + "**".repeat(20 * n),
            "italic" to "*a ".repeat(20 * n) + "x",
            "italic pairs" to "*a **b ".repeat(10 * n) + "x",
            "strikethrough" to "~~a ".repeat(20 * n) + "x" + " a~~".repeat(20 * n),
            "brackets" to "[".repeat(50 * n) + "x",
            "bracket pairs" to "[".repeat(10 * n) + "x" + "]".repeat(10 * n),
            "links" to "[a](".repeat(10 * n) + "x",
            "links after brackets" to "[".repeat(10 * n) + "[a](http://b)".repeat(3 * n) + "x",
            "images" to "![".repeat(n) + "x" + "](u)".repeat(n),
            "backticks" to (1..500).joinToString("") { "`".repeat(it) + "a" } + "x",
            "comments" to "<!-- ".repeat(10 * n) + "x",
            "tags" to "<a ".repeat(10 * n) + "x",
            "entities" to "&".repeat(50 * n) + "x",
            "addresses" to "http://".repeat(10 * n) + "x",
            "at signs" to "a@".repeat(20 * n) + "x",
            "long address" to "http://a/" + "b".repeat(100 * n) + "x",
            "definitions" to "[a]: b\n".repeat(5 * n) + "x",
            "rules" to "* ".repeat(50 * n) + "x",
            "control characters" to "\u0000\u0001\u202E\uFFFE\uD800x",
        )
        for ((name, text) in texts) {
            val task = FutureTask { markdownRows(text) }
            val start = System.nanoTime()
            // A thread for background work on a phone has about 1 MB.
            Thread(null, task, name, 512 * 1024).apply { isDaemon = true }.start()
            val rows = try {
                task.get(20, TimeUnit.SECONDS)
            } catch (e: Exception) {
                throw AssertionError(name, e)
            }
            println("$name: ${text.length} characters, ${rows.size} rows, ${(System.nanoTime() - start) / 1_000_000} ms")
            assertTrue('x' in plain(rows), name)
            assertTrue(rows.all { it.containers.size <= 50 }, name)
            // The text that is shown if the conversion fails would also pass everything else.
            if (name == "quotes") assertEquals(50, rows.single().containers.size)
            // A list and its item count separately.
            if (name == "lists in a line") assertEquals(25, rows.first().containers.size)
            if (name == "bold") assertTrue(rows.any { row -> (row.content as Paragraph).text.spans.isNotEmpty() })
        }
    }

    @Test
    fun `a text that cannot be converted is shown as it is`() {
        val text = "# a\n\n" + "b\n".repeat(100)
        for (failure in listOf(IllegalStateException(), StackOverflowError(), OutOfMemoryError())) {
            val rows = markdownRows(text) { throw failure }
            assertEquals(text, rows.joinToString("\n") { (it.content as Paragraph).text.text })
        }
    }

    @Test
    fun `an ordinary note of 170 KB, and one of 2 MB`() {
        val part = "# Heading\n\nText with **bold** and [a link](http://a.b)\nand a line\n\n- one\n- [x] two\n\n| a | b |\n|---|---|\n| 1 | 2 |\n\n```\ncode\n```\n\n"
        for (size in listOf(170_000, 170_000, 2_000_000)) {
            val text = part.repeat(size / part.length)
            val start = System.nanoTime()
            val rows = markdownRows(text)
            println("$size characters: ${rows.size} rows, ${(System.nanoTime() - start) / 1_000_000} ms")
            assertEquals(size / part.length * 7, rows.size)
        }
        assertEquals("", show(""))
        assertEquals("", show("\n \n"))
    }
}
