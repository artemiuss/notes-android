package io.github.artemiuss.notes.ui

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TextHistoryTest {
    private val history = TextHistory()
    private var text = ""

    private fun replace(start: Int, end: Int, new: String, alone: Boolean = false) {
        history.record(start, text.substring(start, end), new, alone)
        text = text.replaceRange(start, end, new)
    }

    private fun type(new: String) = new.forEach { replace(text.length, text.length, it.toString()) }

    private fun apply(edit: Edit?) {
        if (edit != null) text = text.replaceRange(edit.start, edit.end, edit.text)
    }

    /** All texts on the way back. */
    private fun undoAll(): List<String> = buildList {
        while (history.canUndo) {
            apply(history.undo(text))
            add(text)
        }
    }

    @Test
    fun `typing is undone word by word`() {
        type("one two  three\nfour")
        assertEquals(listOf("one two  three\n", "one two  three", "one two  ", "one ", ""), undoAll())
        assertNull(history.undo(text))
        while (history.canRedo) apply(history.redo(text))
        assertEquals("one two  three\nfour", text)
    }

    @Test
    fun `a keyboard that replaces the word at every letter makes the same steps`() {
        type("a ")
        for (word in listOf("m", "mi", "mil", "milk")) replace(2, text.length, word)
        replace(2, 6, "milk")
        assertEquals(listOf("a ", ""), undoAll())
    }

    @Test
    fun `a correction by the keyboard is a step of its own`() {
        type("teh")
        replace(0, 3, "the ")
        type("end")
        assertEquals(listOf("the ", "teh", ""), undoAll())
    }

    @Test
    fun `everything deleted in a row comes back at once, and typed words that were deleted as well`() {
        type("one two")
        while (text.isNotEmpty()) replace(text.length - 1, text.length, "")
        assertEquals("one two", undoAll().first())
        type("abc")
        repeat(3) { replace(0, 1, "") }
        apply(history.undo(text))
        assertEquals("abc", text)
    }

    @Test
    fun `a step that stands alone is not joined with its neighbours`() {
        type("- a\n")
        replace(4, 4, "- ", alone = true)
        type(" b")
        assertEquals(listOf("- a\n- ", "- a\n", "- a", "- ", ""), undoAll())
    }

    @Test
    fun `typing after an undo cannot be joined with an old step and ends the redo`() {
        type("one two")
        apply(history.undo(text))
        assertTrue(history.canRedo)
        type("!")
        assertFalse(history.canRedo)
        assertEquals("one !", text)
        apply(history.undo(text))
        assertEquals("one ", text)
    }

    @Test
    fun `a text that does not fit is left alone`() {
        type("one")
        assertNull(history.undo("completely different"))
        assertFalse(history.canUndo || history.canRedo)
    }

    @Test
    fun `old steps are given up, but never the last one`() {
        val small = TextHistory(capacity = 500)
        repeat(100) { small.record(it, "", "\n") }
        var steps = 0
        while (small.undo("\n".repeat(100)) != null) steps++
        assertTrue(steps in 10..20, "$steps")
        small.record(0, "x".repeat(10_000), "")
        assertEquals(10_000, small.undo("")?.text?.length)
    }

    @Test
    fun `random changes can be undone and redone exactly`() {
        val random = Random(1)
        repeat(200) {
            text = "start 😀 text"
            history.clear()
            repeat(60) {
                val start = random.nextInt(text.length + 1)
                val end = if (random.nextBoolean()) start else random.nextInt(start, text.length + 1)
                val new = listOf("", "a", " ", "\n", "aa", "word ", "😀", "😁").random(random)
                replace(start, end, new, alone = random.nextInt(5) == 0)
                if (random.nextInt(8) == 0) apply(history.undo(text))
                if (random.nextInt(12) == 0) apply(history.redo(text))
            }
            val end = text
            // The last changes may have been undone already.
            var redone = 0
            while (history.canRedo) apply(history.redo(text)).also { redone++ }
            repeat(redone) { apply(history.undo(text)) }
            assertEquals(end, text)
            assertEquals("start 😀 text", undoAll().lastOrNull() ?: text)
        }
    }
}
