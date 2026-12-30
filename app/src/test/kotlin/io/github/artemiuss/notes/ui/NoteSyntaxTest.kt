package io.github.artemiuss.notes.ui

import kotlin.random.Random
import kotlin.system.measureNanoTime
import kotlin.system.measureTimeMillis
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.commonmark.ext.gfm.strikethrough.Strikethrough
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.node.AbstractVisitor
import org.commonmark.node.Code
import org.commonmark.node.CustomNode
import org.commonmark.node.Emphasis
import org.commonmark.node.Node
import org.commonmark.node.StrongEmphasis
import org.commonmark.parser.IncludeSourceSpans
import org.commonmark.parser.Parser
import org.junit.Test

class NoteSyntaxTest {
    /** The parts of [line] in the order of their places, such as `BOLD(b)`. */
    private fun parts(line: String, vararg without: Syntax): String = syntaxOf(line).parts.filter { it.syntax !in without }
        .sortedWith(compareBy({ it.start }, { -it.end })).joinToString(" ") { "${it.syntax}(${line.substring(it.start, it.end)})" }

    private fun styles(line: String) = parts(line, Syntax.MARK)

    @Test
    fun headings() {
        assertEquals("HEADING(# a)", parts("# a"))
        assertEquals("HEADING(###### a b)", parts("###### a b"))
        assertEquals("HEADING(##)", parts("##"))
        assertEquals("HEADING(# a)", parts("   # a"))
        assertEquals("", parts("####### a"))
        assertEquals("", parts("#tag"))
        assertEquals("", parts("a # b"))
        assertEquals("", parts("    # a comment"))
        assertEquals("", parts("\t# a comment"))
        assertEquals("HEADING(# a **b**) MARK(**) BOLD(b) MARK(**)", parts("# a **b**"))
        assertEquals("MARK(>) HEADING(# a)", parts("> # a"))
        assertEquals("MARK(-) HEADING(# a)", parts("- # a"))
    }

    @Test
    fun emphasis() {
        assertEquals("MARK(**) BOLD(a) MARK(**) MARK(_) ITALIC(b) MARK(_) MARK(~~) STRIKE(c) MARK(~~)", parts("**a** _b_ ~~c~~"))
        assertEquals("ITALIC(a) BOLD(b)", styles("*a* __b__"))
        assertEquals("BOLD(a _b_ c) ITALIC(b)", styles("**a _b_ c**"))
        assertEquals("ITALIC(**a**) BOLD(a)", styles("***a***"))
        assertEquals("ITALIC(a **b**) BOLD(b)", styles("*a **b***"))
        assertEquals("STRIKE(a **b**) BOLD(b)", styles("~~a **b**~~"))
        assertEquals("ITALIC(їжак)", styles("*їжак*, 😀"))
        assertEquals("ITALIC(3)", styles("2*3*4"), "also so in the formatted view")
    }

    @Test
    fun `marks that mean nothing`() {
        for (line in listOf(
            "**a", "a**", "*a", "_a", "~~a", "** a **", "2 * 3 * 4", "snake_case_name", "a_b_ c", "__init", "~a~", "~5 or ~6", "a ~~~", "",
            " ", "\\*a\\*", "\\`a\\`", "`a", "``a`", "[ ] a", "2026.a", "-a", "1234567890. a", "a - b", "--", "*\uFE0F\u20E3 a *b", "\\",
        )) assertEquals("", parts(line), line)
        assertEquals("ITALIC(b)", styles("*a *b*"))
        assertEquals("ITALIC(a**b)", styles("*a**b*"))
    }

    @Test
    fun code() {
        assertEquals("CODE(`a`) MARK(`) MARK(`)", parts("`a`"))
        assertEquals("CODE(`**a** _b_ [x](y)`)", styles("`**a** _b_ [x](y)`"))
        assertEquals("CODE(``a ` b``)", styles("``a ` b`` c"))
        assertEquals("CODE(`a\\`)", styles("`a\\` *b"))
        assertEquals("BOLD(a `b**` c) CODE(`b**`)", styles("**a `b**` c**"))
    }

    @Test
    fun `lists, boxes, quotes and rulers`() {
        assertEquals("MARK(-)", parts("- a"))
        assertEquals("MARK(-)", parts("-"))
        assertEquals("MARK(*) MARK(*) ITALIC(a) MARK(*)", parts("  * *a*"))
        assertEquals("MARK(12.)", parts("\t12. a"))
        assertEquals("MARK(1))", parts("1) a"))
        assertEquals("MARK(-) MARK([ ])", parts("- [ ] a"))
        assertEquals("MARK(1.) MARK([x])", parts("1. [x]"))
        assertEquals("MARK(-)", parts("- [x](y)"))
        assertEquals("MARK(-) MARK(+)", parts("- + a"))
        assertEquals("MARK(>) MARK(>) MARK(-) MARK(**) BOLD(a) MARK(**)", parts("> > - **a**"))
        for (ruler in listOf("---", "***", "_ _ _", "- - -  ", "**********")) assertEquals("MARK($ruler)", parts(ruler))
        assertEquals("MARK(>) MARK(---)", parts("> ---"))
    }

    @Test
    fun `addresses are not emphasis`() {
        assertEquals("", styles("https://a.b/_c_/*d* and [x_](y_z/_a_)"))
        assertEquals("BOLD(https://a.b/c_d)", styles("**https://a.b/c_d**"))
        assertEquals("BOLD([a](https://a.b/_c_))", styles("**[a](https://a.b/_c_)**"))
        assertEquals("ITALIC(b)", styles("(https://a.b/_c_)*b*"))
    }

    // --- blocks of code --------------------------------------------------------------------------------------------

    /** For every line whether it is in a block. */
    private fun blocks(text: String): String {
        val fences = Fences().apply { read(text) }
        var start = 0
        return text.split('\n').joinToString("") { line ->
            (if (syntaxOf(line, fences.before(start)).inBlock) "x" else ".").also { start += line.length + 1 }
        }
    }

    @Test
    fun `blocks of code`() {
        assertEquals(".xxx.", blocks("a\n```kotlin\n# b\n```\nc"))
        assertEquals("xxx.", blocks("~~~\n```\n~~~\na"))
        assertEquals("xxxx.", blocks("````\n```\n**a**\n`````\nb"))
        assertEquals("xxx", blocks("```\na\n``` b"), "this ends nothing")
        assertEquals("...", blocks("```a```\nb\n``"))
        assertEquals("xxx.", blocks("- ```\n  a\n  ```\n- b"))
        assertEquals("xxx.", blocks("> ```\n> a\n> ```\n> b"))
        assertEquals("xx", blocks("```\n"), "without an end")
        assertEquals(".", blocks(""))
    }

    @Test
    fun `nothing is read in a block, except its end`() {
        val fence = Fence('`', 3)
        assertEquals(LineSyntax(emptyList(), true), syntaxOf("# **a** `b`", fence))
        assertEquals(LineSyntax(listOf(SyntaxPart(0, 3, Syntax.MARK)), true), syntaxOf("```", fence))
        assertEquals(LineSyntax(listOf(SyntaxPart(0, 5, Syntax.MARK)), true), syntaxOf("```sh"))
        assertEquals(LineSyntax(emptyList(), true), syntaxOf("```sh", fence))
    }

    @Test
    fun `after any change, the blocks are the same as when everything is read`() {
        val random = Random(1)
        val pieces = listOf("```", "~~~", "`", "\n", "\n", "\n```\n", "\n~~~~\n", "a", " ", "> ", "- ", "```\n")
        fun piece() = List(random.nextInt(4)) { pieces.random(random) }.joinToString("")
        repeat(200) {
            var text = List(20) { piece() }.joinToString("")
            val fences = Fences().apply { read(text) }
            repeat(50) {
                val start = random.nextInt(text.length + 1)
                val end = minOf(text.length, start + if (random.nextBoolean()) 0 else random.nextInt(12))
                val new = piece()
                text = text.replaceRange(start, end, new)
                fences.changed(text, start, end - start, new.length)
                val whole = Fences().apply { read(text) }
                var line = 0
                while (line >= 0) {
                    assertEquals(whole.before(line), fences.before(line), text)
                    line = text.indexOf('\n', line) + 1
                    if (line == 0) break
                }
            }
        }
    }

    // --- any text --------------------------------------------------------------------------------------------------

    @Test
    fun `any line can be read, and all parts are in it`() {
        val random = Random(2)
        val signs = "*_~`#>-+[]()\\:/.!| \t1ax<\"'\uD83D\uDE00\uFE0Fї\u00A0\r"
        repeat(200_000) {
            val line = String(CharArray(random.nextInt(30)) { signs.random(random) })
            val fence = if (random.nextInt(4) == 0) Fence("`~".random(random), 3) else null
            for (part in syntaxOf(line, fence).parts) assertTrue(part.start in 0 until part.end && part.end <= line.length, "$part in $line")
        }
    }

    /** What the parser of the formatted view finds. */
    private fun expected(line: String): Set<SyntaxPart> {
        val parts = HashSet<SyntaxPart>()
        fun add(node: Node, marks: Int, syntax: Syntax) {
            val spans = node.sourceSpans
            parts += SyntaxPart(spans.first().inputIndex + marks, spans.last().run { inputIndex + length } - marks, syntax)
            if (syntax != Syntax.CODE) generateSequence(node.firstChild) { it.next }.forEach { it.accept(visitor(::add)) }
        }
        PARSER.parse(line).accept(visitor(::add))
        return parts
    }

    private fun visitor(add: (Node, Int, Syntax) -> Unit) = object : AbstractVisitor() {
        override fun visit(node: Emphasis) = add(node, 1, Syntax.ITALIC)
        override fun visit(node: StrongEmphasis) = add(node, 2, Syntax.BOLD)
        override fun visit(node: Code) = add(node, 0, Syntax.CODE)
        override fun visit(node: CustomNode) = if (node is Strikethrough) add(node, 2, Syntax.STRIKE) else visitChildren(node)
    }

    @Test
    fun `the formatted view shows the same`() {
        val random = Random(3)
        var parts = 0
        repeat(200_000) {
            // The letter at the beginning makes a paragraph of it.
            val line = "a" + String(CharArray(random.nextInt(16)) { "**__~`\\ ab.€".random(random) }) + "b"
            val found = syntaxOf(line).parts.filterTo(HashSet()) { it.syntax != Syntax.MARK }
            assertEquals(expected(line), found, line)
            parts += found.size
        }
        assertTrue(parts > 50_000, "$parts")
    }

    @Test
    fun `no line takes long`() {
        for (piece in listOf("*a ", "a* ", "_a* ", "*a_ ", "a**b*", "`", "` `` ", "](", "- ", "> ", "1. ", "a://", "\\", "[", "*")) {
            val line = piece.repeat(LONGEST_LINE / piece.length)
            syntaxOf(line)
            val millis = (1..3).minOf { measureTimeMillis { syntaxOf(line) } }
            assertTrue(millis < 50, "$millis ms for $piece")
        }
        val long = "**a** ".repeat(LONGEST_LINE)
        assertEquals(LineSyntax(emptyList(), false), syntaxOf(long))
        assertEquals(LineSyntax(listOf(SyntaxPart(0, long.length + 3, Syntax.MARK)), true), syntaxOf("~~~$long"))
    }

    @Test
    fun `the longest note takes no time after a change`() {
        fun micros(block: () -> Unit) = (1..10).minOf { measureNanoTime(block) } / 1_000
        for (line in listOf("Milk, bread and 25 apples\n", "```\n")) {
            var text = line.repeat(TextFormat.MAX_BYTES / line.length)
            val fences = Fences()
            val read = micros { fences.read(text) }
            text = "a$text"
            fences.changed(text, 0, 0, 1)
            val letter = micros { fences.changed(text, 0, 1, 1) }
            // Every one of them turns all blocks below into text and the other way round.
            val fence = micros {
                text = "```\n$text"
                fences.changed(text, 0, 0, 4)
            }
            println("2 MB of ${line.trim()}, in µs: everything $read, a letter $letter, a fence $fence")
            assertTrue(maxOf(letter, fence) < 50_000, "$letter µs, $fence µs")
        }
    }

    private companion object {
        val PARSER: Parser = Parser.builder().includeSourceSpans(IncludeSourceSpans.BLOCKS_AND_INLINES)
            .extensions(listOf(StrikethroughExtension.builder().requireTwoTildes(true).build())).build()
    }
}
