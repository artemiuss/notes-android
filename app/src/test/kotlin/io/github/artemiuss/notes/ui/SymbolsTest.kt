package io.github.artemiuss.notes.ui

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

/** In the examples, `|` is the cursor, or two of them are around the selection. */
class SymbolsTest {
    private fun Symbol.on(marked: String): String? {
        val start = marked.indexOf('|')
        val end = marked.lastIndexOf('|').let { if (it == start) start else it - 1 }
        val text = marked.replace("|", "")
        val result = edit(text, start, end) ?: return null
        val new = text.replaceRange(result.edit.start, result.edit.end, result.edit.text)
        return StringBuilder(new).insert(result.selectionEnd, '|')
            .apply { if (result.selectionStart != result.selectionEnd) insert(result.selectionStart, '|') }.toString()
    }

    @Test
    fun `a heading gets one level more until the third`() {
        assertEquals("# |", Symbol.HEADING.on("|"))
        assertEquals("a\n# Ti|tle\nb", Symbol.HEADING.on("a\nTi|tle\nb"))
        assertEquals("## Ti|tle", Symbol.HEADING.on("# Ti|tle"))
        assertEquals("### Ti|tle", Symbol.HEADING.on("## Ti|tle"))
        assertEquals("Ti|tle", Symbol.HEADING.on("### Ti|tle"))
        assertEquals("Title|", Symbol.HEADING.on("###### Title|"))
        assertEquals("# #tag|", Symbol.HEADING.on("#tag|"))
    }

    @Test
    fun `lists and boxes are switched on and off and into each other`() {
        assertEquals("- |", Symbol.LIST.on("|"))
        assertEquals("- mi|lk", Symbol.LIST.on("mi|lk"))
        assertEquals("mi|lk", Symbol.LIST.on("- mi|lk"))
        assertEquals("  - mi|lk", Symbol.LIST.on("  mi|lk"))
        assertEquals("- [ ] mi|lk", Symbol.TASK.on("- mi|lk"))
        assertEquals("- mi|lk", Symbol.LIST.on("- [x] mi|lk"))
        assertEquals("mi|lk", Symbol.TASK.on("- [x] mi|lk"))
        assertEquals("- [ ] |", Symbol.TASK.on("|"))
        assertEquals("|milk", Symbol.LIST.on("-| milk"))
    }

    @Test
    fun `several lines are changed at once, and empty ones between them stay`() {
        assertEquals("|- a\n\n- b|\nc", Symbol.LIST.on("|a\n\nb|\nc"))
        assertEquals("|a\n\nb|\nc", Symbol.LIST.on("|- a\n\n- b|\nc"))
        assertEquals("|- a\n- b|", Symbol.LIST.on("|- a\nb|"))
        assertEquals("|> a\n> b\n|c", Symbol.QUOTE.on("|a\nb\n|c"))
        assertEquals("- |a\n- b|", Symbol.LIST.on("- |a\nb|"))
    }

    @Test
    fun `the indentation follows the text`() {
        assertEquals("- a\n  - b|", Symbol.INDENT.on("- a\n- b|"))
        assertEquals("1. a\n    1. b|", Symbol.INDENT.on("1. a\n1. b|"))
        assertEquals("- a\n\t- b\n\t- c|", Symbol.INDENT.on("- a\n\t- b\n- c|"))
        assertEquals("- a\n- b|", Symbol.OUTDENT.on("- a\n  - b|"))
        assertEquals("- a\n- b|", Symbol.OUTDENT.on("- a\n\t- b|"))
        assertEquals("1. b|", Symbol.OUTDENT.on("    1. b|"))
        assertEquals("a|", Symbol.OUTDENT.on(" a|"))
        assertNull(Symbol.OUTDENT.on("a|"))
    }

    @Test
    fun `signs go around the selection and away again`() {
        assertEquals("**|**", Symbol.BOLD.on("|"))
        assertEquals("|", Symbol.BOLD.on("**|**"))
        assertEquals("a **|word|** b", Symbol.BOLD.on("a |word| b"))
        assertEquals("a |word| b", Symbol.BOLD.on("a **|word|** b"))
        assertEquals("a |word| b", Symbol.BOLD.on("a |**word**| b"))
        assertEquals("a **|word|** b", Symbol.BOLD.on("a| word |b"))
        assertEquals("***|word|***", Symbol.ITALIC.on("**|word|**"))
        assertEquals("**|word|**", Symbol.ITALIC.on("***|word|***"))
        assertEquals("*|word|*", Symbol.BOLD.on("***|word|***"))
        assertEquals("`|a|`", Symbol.CODE.on("|a|"))
        assertEquals("~~|a|~~", Symbol.STRIKE.on("|a|"))
    }

    @Test
    fun `a link asks for what is missing`() {
        assertEquals("[|]()", Symbol.LINK.on("|"))
        assertEquals("[site](|)", Symbol.LINK.on("|site|"))
    }

    @Test
    fun `whatever the text is, the selection stays inside it and other lines stay as they are`() {
        val random = Random(7)
        val signs = listOf("a", " ", "\n", "- ", "[ ] ", "#", "*", "`", "\t", ">", "1. ", "😀")
        repeat(20_000) {
            val text = (0..random.nextInt(12)).joinToString("") { signs.random(random) }
            val (start, end) = listOf(random.nextInt(text.length + 1), random.nextInt(text.length + 1)).sorted()
            val symbol = Symbol.entries.random(random)
            val result = symbol.edit(text, start, end) ?: return@repeat
            val new = text.replaceRange(result.edit.start, result.edit.end, result.edit.text)
            val message = "$symbol $start $end ${text.replace("\n", "\\n")}"
            assert(result.selectionStart in 0..result.selectionEnd && result.selectionEnd <= new.length) { message }
            val before = text.lastIndexOf('\n', start - 1) + 1
            assert(start == 0 || new.startsWith(text.substring(0, before))) { message }
            // Nothing but marks and spaces may ever come or go.
            fun words(s: String) = s.filter { it == 'a' || it == '1' || it.isSurrogate() || it == '\n' }
            assertEquals(words(text), words(new), message)
        }
    }

    @Test
    fun `all lines of the largest text are indented at once`() {
        val text = "- a\n".repeat(TextFormat.MAX_BYTES / 4)
        for (symbol in listOf(Symbol.INDENT, Symbol.OUTDENT)) {
            val time = measureTime { symbol.edit(text, 0, text.length) }
            assertTrue(time < 1.5.seconds, "$symbol took $time")
        }
    }
}
