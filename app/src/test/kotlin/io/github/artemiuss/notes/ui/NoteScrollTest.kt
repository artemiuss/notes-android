package io.github.artemiuss.notes.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.ui.Samples.note
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class NoteScrollTest : AppTest() {
    private fun open(text: String) {
        services.note("n", "Note.md", text, "2026-12-29T10:00:00Z")
        start()
        tap("Note.md")
        field { }
    }

    private fun menu(item: Int) {
        tapIcon(R.string.more_options)
        tap(item)
    }

    private fun thumb() = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))

    @Test
    fun `dragging the thumb in full screen goes from the first to the last line and back`() {
        open("A long note\n".repeat(500))
        menu(R.string.full_screen)
        val distance = field { (it.parent as NoteEditText).height.toFloat() }
        for (direction in listOf(1, -1)) {
            thumb().performTouchInput { swipe(center, center + Offset(0f, direction * distance)) }
            field {
                val view = it.parent as NoteEditText
                assertEquals(if (direction > 0) it.height - view.height else 0, view.scrollY)
                assertFalse(it.isFocused)
            }
        }
    }

    @Test
    @Config(sdk = [26, 36])
    fun `jumping to either end keeps the selection and focus in the editor`() {
        val note = List(500) { "Line $it" }.joinToString("\n")
        open(note)
        field { it.requestFocus(); it.setSelection(1, 4) }
        for (end in listOf(true, false)) {
            menu(if (end) R.string.scroll_to_end else R.string.scroll_to_start)
            field {
                val view = it.parent as NoteEditText
                assertTrue(it.height > view.height)
                assertEquals(if (end) it.height - view.height else 0, view.scrollY)
                assertTrue(it.isFocused)
                assertEquals(1 to 4, it.selectionStart to it.selectionEnd)
                assertEquals(note, it.text.toString())
            }
        }
    }

    @Test
    fun `a note that fits has no jumps in its menu`() {
        open("Short note")
        tapIcon(R.string.more_options)
        waitFor(text(R.string.find_in_note))
        assertFalse(isShown(text(R.string.scroll_to_end)))
        assertFalse(isShown(text(R.string.scroll_to_start)))
        thumb().assertDoesNotExist()
    }

    @Test
    fun `a read-only file larger than two MB reaches its last line`() {
        val note = "First line\n" + "123456789\n".repeat(210_000) + "Last line"
        services.note("big", "Big.txt", note, "2026-12-29T10:00:00Z")
        start()
        tap("Big.txt")
        waitFor("First line")
        menu(R.string.scroll_to_end)
        waitFor("Last line")
        assertEquals(1f, thumb().fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current)
        menu(R.string.scroll_to_start)
        waitFor("First line")
    }

    @Test
    fun `moving down across a short paragraph between tall ones never scrolls backwards`() {
        val tall = List(40) { "Line $it" }.joinToString("\n")
        open("$tall\n\nMiddle\n\n$tall")
        tapIcon(R.string.read_note)
        waitFor(tall)
        fun middleAt(position: Float): Float {
            thumb().performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(position)) }
            return node("Middle").fetchSemanticsNode().positionInRoot.y
        }
        assertTrue(middleAt(0.35f) > middleAt(0.65f))
    }

    @Test
    fun `reading goes all the way to the bottom of a paragraph taller than the screen`() {
        val last = List(40) { "Line $it" }.joinToString("\n")
        open("# Opening\n\n" + "Another paragraph\n\n".repeat(100) + last)
        tapIcon(R.string.read_note)
        node("Opening").assertExists()
        menu(R.string.scroll_to_end)
        val paragraph = node(last).fetchSemanticsNode()
        val page = compose.onNode(hasScrollToIndexAction()).fetchSemanticsNode().boundsInRoot
        assertTrue(paragraph.size.height > page.height)
        assertTrue(paragraph.positionInRoot.y + paragraph.size.height in page.top..page.bottom)
        menu(R.string.scroll_to_start)
        node("Opening").assertExists()
    }
}
