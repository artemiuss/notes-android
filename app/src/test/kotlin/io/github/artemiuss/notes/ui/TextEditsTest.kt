package io.github.artemiuss.notes.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** In the texts, `|` is the cursor. */
class TextEditsTest {
    private fun apply(text: String, edit: Edit?) =
        if (edit == null) text else text.replaceRange(edit.start, edit.end, edit.text)

    private fun enter(before: String, indent: Boolean = true): String {
        val cursor = before.indexOf('|') + 1
        val text = before.replace("|", "\n")
        val edit = continueLine(text, cursor, indent)
        val after = apply(text, edit)
        val end = if (edit == null) cursor else edit.start + edit.text.length
        return after.replaceRange(end, end, "|")
    }

    private fun tap(marked: String): String {
        val text = marked.replace("|", "")
        return apply(text, toggleTask(text, marked.indexOf('|')))
    }

    @Test
    fun `lists go on`() {
        assertEquals("- milk\n- |", enter("- milk|"))
        assertEquals("a\n  * milk\n  * |", enter("a\n  * milk|"))
        assertEquals("9. nine\n10. |", enter("9. nine|"))
        assertEquals("1) one\n2) |", enter("1) one|"))
        assertEquals("- mi\n- |lk", enter("- mi|lk"))
        assertEquals("999999999. x\n1000000000. |", enter("999999999. x|"))
    }

    @Test
    fun `a new task is not done`() {
        assertEquals("- [x] milk\n- [ ] |", enter("- [x] milk|"))
        assertEquals("\t- [ ]  milk\n\t- [ ]  |", enter("\t- [ ]  milk|"))
    }

    @Test
    fun `an empty item ends the list`() {
        assertEquals("- milk\n|", enter("- milk\n- |"))
        assertEquals("- [ ] milk\n|\nmore", enter("- [ ] milk\n- [ ] |\nmore"))
        assertEquals("1. a\n|", enter("1. a\n2. |"))
    }

    @Test
    fun `a single marker is not removed`() {
        assertEquals("2026. \n|", enter("2026. |"))
        assertEquals("text\n- \n|", enter("text\n- |"))
        assertEquals("\n- \n|", enter("\n- |"))
    }

    @Test
    fun `a line break before the text of an item adds nothing`() {
        assertEquals("- \n|milk", enter("- |milk"))
        assertEquals("\n|- milk", enter("|- milk"))
        assertEquals("-\n| milk", enter("-| milk"))
    }

    @Test
    fun `other lines keep only their indentation`() {
        assertEquals("    code\n    |", enter("    code|"))
        assertEquals("    code\n|", enter("    code|", indent = false))
        assertEquals("  \n  |code", enter("  |code"))
        assertEquals("text\n|", enter("text|"))
        assertEquals("---\n|", enter("---|"))
        assertEquals("* * *\n|", enter("* * *|"))
        assertEquals("-5 degrees\n|", enter("-5 degrees|"))
        assertEquals("\n|", enter("|"))
    }

    @Test
    fun `without a line break before the cursor nothing happens`() {
        assertNull(continueLine("- milk", 6, true))
        assertNull(continueLine("", 0, true))
        assertNull(continueLine("- a", 0, true))
    }

    @Test
    fun `a tap on the box changes the task`() {
        assertEquals("- [x] milk", tap("- [| ] milk"))
        assertEquals("- [ ] milk", tap("- |[X] milk"))
        assertEquals("a\n  1. [x] milk\nb", tap("a\n  1. [ ]| milk\nb"))
        assertEquals("- [x]", tap("- [ ]|"))
        assertEquals("- [ ] a\n- [x] b", tap("- [ ] a\n- [| ] b"))
    }

    @Test
    fun `a tap elsewhere changes nothing`() {
        for (text in listOf("- [ ] |milk", "|- [ ] milk", "[|x] milk", "- [|x](link)", "text [| ]", "|", "- [ ] a\n|")) {
            assertEquals(text.replace("|", ""), tap(text), text)
        }
    }

    @Test
    fun `finds all matches`() {
        assertEquals(listOf(0, 4), findAll("Ёлк ёлка", "ёл"))
        assertEquals(listOf(0, 2), findAll("aaaaa", "aa"))
        assertEquals(emptyList(), findAll("abc", ""))
        assertEquals(emptyList(), findAll("abc", "x"))
    }
}
