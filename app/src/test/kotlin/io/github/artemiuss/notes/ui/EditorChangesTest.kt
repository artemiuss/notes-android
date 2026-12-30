package io.github.artemiuss.notes.ui

import android.widget.EditText
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.sync.Saved
import io.github.artemiuss.notes.sync.textHash
import io.github.artemiuss.notes.ui.Samples.note
import kotlin.system.measureTimeMillis
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Changes of many places at once: replacing in the note and the tools for boxes. On the oldest and the newest Android. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 36])
class EditorChangesTest : AppTest() {
    private fun open(text: String) {
        services.note("n", "Note.md", text, "2026-12-29T10:00:00Z")
        start()
        tap("Note.md")
        field { }
    }

    private val shown get() = field { it.text.toString() }
    private val file get() = services.notes.open("n")!!.bytes.decodeToString()

    private fun saves(text: String) {
        pause(1_100)
        waitUntil { file == text }
    }

    private fun EditText.scroller() = parent as NoteEditText

    private fun menu(item: Int) {
        tapIcon(R.string.more_options)
        tap(item)
    }

    private fun input(name: Int): SemanticsNodeInteraction = compose.onNode(hasSetTextAction() and hasText(text(name)))

    private fun enter(query: String, new: String) {
        menu(R.string.replace_in_note)
        input(R.string.find_in_note).performTextReplacement(query)
        input(R.string.replace_with).performTextReplacement(new)
        compose.waitForIdle()
    }

    private fun matchIs(number: Int, of: Int) = waitFor(text(R.string.find_position, number, of))
    private fun replaceAll() = tapIcon(R.string.replace_all)
    private fun undoInMessage() = compose.onNodeWithText(text(R.string.undo)).also { tap(R.string.undo) }

    /** The sync has downloaded another text. */
    private fun download(text: String) {
        val bytes = text.encodeToByteArray()
        services.storage.put(textHash(bytes), bytes)
        services.storage.transaction {
            val note = notes().single()
            put(Saved(services.storage.newId(), Saved.Kind.PREVIOUS_VERSION, note.id, note.name, note.text, 0))
            put(note.copy(text = textHash(bytes)))
        }
    }

    // --- replacing -------------------------------------------------------------------------------------------------

    @Test
    fun `the second row comes only on demand and keeps the query`() {
        open("cat dog Cat")
        menu(R.string.find_in_note)
        assertEquals(1, compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size)
        compose.onNode(hasSetTextAction()).performTextReplacement("cat")
        tapIcon(R.string.find_next)
        matchIs(2, 2)
        menu(R.string.replace_in_note)
        matchIs(2, 2)
        input(R.string.replace_with).assertIsFocused()
        input(R.string.replace_with).performTextReplacement("bird")
        scenario.recreate()
        show()
        field { }
        pause(100)
        matchIs(2, 2)
        tap(R.string.replace)
        assertEquals("cat dog bird", shown)
        matchIs(1, 1)
        tapIcon(R.string.close_search)
        menu(R.string.find_in_note)
        assertEquals(1, compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size)
        saves("cat dog bird")
    }

    @Test
    fun `one match after the other, without coming back to what is new`() {
        open("a b A b a")
        enter("a", "aa")
        matchIs(1, 3)
        tap(R.string.replace)
        assertEquals("aa b A b a", shown)
        matchIs(3, 4)
        tap(R.string.replace)
        matchIs(5, 5)
        tap(R.string.replace)
        assertEquals("aa b aa b aa", shown)
        matchIs(1, 6)
        repeat(3) { tapIcon(R.string.undo) }
        assertEquals("a b A b a", shown)
        compose.onNodeWithContentDescription(text(R.string.undo)).assertIsNotEnabled()
        saves("a b A b a")
    }

    @Test
    fun `one after the other gives the same as all at once`() {
        for ((query, new) in listOf("aa" to "a", "aba" to "b", "a" to "", "ab" to "a", "b" to "b")) {
            val text = "aaaa ababa AbAb aab"
            services.note("n", "Note.md", text, "2026-12-29T10:00:00Z")
            start()
            tap("Note.md")
            enter(query, new)
            repeat(findAll(text, query).size) { tap(R.string.replace) }
            val matches = findAll(text, query)
            val all = replaceAll(text, matches, query.length, new)?.edit?.let { text.replaceRange(it.start, it.end, it.text) }
            assertEquals(all ?: text, shown, "'$query' to '$new'")
            scenario.close()
        }
    }

    @Test
    fun `all at once is one step, says how many, and can be taken back in the message`() {
        val text = "\uFEFFcat\r\nCAT 😀\r\n\r\ncat"
        open(text)
        field { it.requestFocus(); it.setSelection(it.length()) }
        enter("cat", "лис")
        replaceAll()
        waitFor(text(R.string.message_replaced, "3"))
        assertEquals("лис\nлис 😀\n\nлис", shown)
        saves("\uFEFFлис\r\nлис 😀\r\n\r\nлис")
        matchIs(0, 0)
        compose.onNodeWithText(text(R.string.replace)).assertIsNotEnabled()
        undoInMessage()
        assertEquals("cat\nCAT 😀\n\ncat", shown)
        matchIs(1, 3)
        saves(text)
        // Also with the buttons, and after a new start.
        replaceAll()
        tapIcon(R.string.undo)
        assertEquals("cat\nCAT 😀\n\ncat", shown)
        tapIcon(R.string.redo)
        saves("\uFEFFлис\r\nлис 😀\r\n\r\nлис")
        scenario.close()
        start()
        tap("Note.md")
        assertEquals("лис\nлис 😀\n\nлис", shown)
    }

    @Test
    fun `an empty replacement deletes, line breaks are LF, and nothing to do is said`() {
        open("a, b, c")
        enter(", ", "\r\n")
        replaceAll()
        assertEquals("a\nb\nc", shown)
        saves("a\nb\nc")
        input(R.string.find_in_note).performTextReplacement("B")
        input(R.string.replace_with).performTextReplacement("")
        replaceAll()
        assertEquals("a\n\nc", shown)
        input(R.string.find_in_note).performTextReplacement("c")
        input(R.string.replace_with).performTextReplacement("c")
        replaceAll()
        waitFor(text(R.string.message_nothing_to_change))
        assertEquals("a\n\nc", shown)
        saves("a\n\nc")
    }

    @Test
    fun `a sync in between changes what is replaced, and ends the offer to undo`() {
        open("cat cat")
        enter("cat", "dog")
        replaceAll()
        saves("dog dog")
        waitFor(text(R.string.message_replaced, "2"))
        download("one cat from the computer")
        waitUntil { shown == "one cat from the computer" }
        waitUntil { !isShown(text(R.string.message_replaced, "2")) }
        matchIs(1, 1)
        tap(R.string.replace)
        saves("one dog from the computer")
        tapIcon(R.string.undo)
        assertEquals("one cat from the computer", shown)
        compose.onNodeWithContentDescription(text(R.string.undo)).assertIsNotEnabled()
    }

    @Test
    fun `the offer to undo ends with the next change and with the screen`() {
        runBlocking { settings.update { it.copy(confirmChanges = false) } }
        open("- [x] a\n- [ ] b")
        val message = text(R.string.message_boxes_deleted, "1")
        menu(R.string.boxes)
        tap(R.string.boxes_delete_done)
        waitFor(message)
        field { it.text.append("!") }
        waitUntil { !isShown(message) }
        assertEquals("- [ ] b!", shown)
        tapIcon(R.string.undo)
        tapIcon(R.string.undo)
        assertEquals("- [x] a\n- [ ] b", shown)
        menu(R.string.boxes)
        tap(R.string.boxes_delete_done)
        waitFor(message)
        tapIcon(R.string.back)
        waitUntil { !isShown(message) }
        waitUntil { file == "- [ ] b" }
    }

    @Test
    fun `a note does not become too large to be edited`() {
        val text = ("a".repeat(49) + "\n").repeat(30_000)
        open(text)
        enter("a", "її")
        replaceAll()
        waitFor(text(R.string.message_too_large))
        input(R.string.replace_with).performTextReplacement("ї")   // as many characters, but more bytes
        replaceAll()
        waitFor(text(R.string.message_too_large))
        assertEquals(text, shown)
        compose.onNodeWithContentDescription(text(R.string.undo)).assertIsNotEnabled()
    }

    @Test
    @Config(sdk = [36])
    fun `replacing in the longest note with very many matches`() {
        val text = "word cat and more \n".repeat(100_000)
        open(text)
        val view = field { it.scroller() }
        val again = field { measureTimeMillis { view.show(view.text, 0, 0); view.measure(view.measuredWidthAndState, view.measuredHeightAndState) } }
        pause(100)
        enter("cat", "dogs")
        val one = measureTimeMillis { tap(R.string.replace) }
        val all = measureTimeMillis { replaceAll() }
        waitFor(text(R.string.message_replaced, "99999"))
        val expected = text.replace("cat", "dogs")
        assertEquals(expected, shown)
        // Typing afterwards must not push the step out of the history.
        field { it.text.append("!") }
        tapIcon(R.string.undo)
        val undo = measureTimeMillis { tapIcon(R.string.undo) }
        tapIcon(R.string.undo)
        assertEquals(text, shown)
        println("2 MB, 100,000 matches, in ms: showing the text $again, replacing one $one, all $all, undo $undo")
        // The computer that runs this may be busy.
        assertTrue(maxOf(one, all, undo) < again * 2 + 3_000, "$again, $one, $all, $undo ms")
    }

    @Test
    @Config(sdk = [36])
    fun `both fields and all buttons have room on a small screen with a large font`() {
        services.note("n", "Note.md", "cat ".repeat(1_000), "2026-12-29T10:00:00Z")
        for (language in listOf("ru", "en")) for ((width, height, scale) in listOf(Triple(320, 640, 1f), Triple(320, 640, 2f), Triple(411, 914, 1f), Triple(800, 360, 1f))) {
            RuntimeEnvironment.setQualifiers("+$language-w${width}dp-h${height}dp")
            RuntimeEnvironment.setFontScale(scale)
            start()
            tap("Note.md")
            enter("cat", "dog")
            matchIs(1, 1_000)
            val (query, new) = input(R.string.find_in_note).getBoundsInRoot() to input(R.string.replace_with).getBoundsInRoot()
            println("$language, $width dp, font $scale: ${query.right - query.left} and ${new.right - new.left}")
            val look = "$language, $width dp, font $scale"
            assertTrue(new.right - new.left >= 120.dp, look)
            assertTrue(query.right - query.left >= 80.dp, look)
            assertTrue(new.bottom <= (if (scale == 1f) 200 else 420).dp, "$look: ${new.bottom}")
            for (button in listOf(compose.onNodeWithText(text(R.string.replace)), compose.onNodeWithContentDescription(text(R.string.replace_all)))) {
                button.assertIsEnabled()
                val bounds = button.getBoundsInRoot()
                assertTrue(bounds.left >= 0.dp && bounds.right <= width.dp && bounds.bottom <= height.dp, look)
            }
            // The keyboard of a phone takes about 40 % of the height, and a little more on its side.
            showKeyboard(height = (height * (if (width > height) 0.5f else 0.4f) * resources.displayMetrics.density).toInt())
            pause(500)
            val (space, line) = field { it.scroller().height to it.lineHeight }
            println("$look, with the keyboard: ${space / line} lines")
            assertTrue(space >= line, "$look: $space")
            val (start, top) = field { it.layout.getLineTop(it.layout.getLineForOffset(0)) + it.totalPaddingTop to it.scroller().scrollY }
            assertTrue(start >= top && start + line <= top + space, "$look, the match")
            scenario.close()
        }
    }

    // --- boxes -----------------------------------------------------------------------------------------------------

    @Test
    fun `the tools are only there if the note has boxes`() {
        open("- a\n```\n- [x] code\n```")
        tapIcon(R.string.more_options)
        waitFor(text(R.string.rename))
        assertFalse(isShown(text(R.string.boxes)))
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        scenario.close()
        services.note("n", "Note.md", "- [ ] a", "2026-12-29T10:00:00Z")
        start()
        tap("Note.md")
        field { it.append("\n") }
        menu(R.string.boxes)
        compose.onNodeWithText(text(R.string.boxes_uncheck)).assertIsNotEnabled()
        assertEquals("- [ ] a\n", shown)
    }

    @Test
    fun `each tool is one step, is saved, and keeps the file as it was otherwise`() {
        val text = "# List\r\n- [x] a\r\n\t- [x] b\r\n- [ ] c\r\n\r\n```\r\n- [x] code\r\n```\r\n- [X] d"
        open(text)
        val expected = mapOf(
            R.string.boxes_move_done to "# List\r\n- [ ] c\r\n- [x] a\r\n\t- [x] b\r\n\r\n```\r\n- [x] code\r\n```\r\n- [X] d",
            R.string.boxes_uncheck to "# List\r\n- [ ] a\r\n\t- [ ] b\r\n- [ ] c\r\n\r\n```\r\n- [x] code\r\n```\r\n- [ ] d",
            R.string.boxes_delete_done to "# List\r\n- [ ] c\r\n\r\n```\r\n- [x] code\r\n```",
        )
        for ((tool, result) in expected) {
            menu(R.string.boxes)
            tap(tool)
            saves(result)
            assertEquals(result.replace("\r\n", "\n"), shown)
            undoInMessage()
            assertEquals(text.replace("\r\n", "\n"), shown)
            saves(text)
            compose.onNodeWithContentDescription(text(R.string.undo)).assertIsNotEnabled()
        }
        assertContentEquals(text.encodeToByteArray(), services.notes.open("n")!!.bytes)
    }

    @Test
    fun `an open entry in a done one is never deleted, and the message says why`() {
        open("- [x] a\r\n  - [ ] b\r\n  - [x] c\r\n- [x] d")
        menu(R.string.boxes)
        tap(R.string.boxes_delete_done)
        waitFor(text(R.string.message_boxes_deleted, "2"))
        saves("- [x] a\r\n  - [ ] b")
        menu(R.string.boxes)
        tap(R.string.boxes_delete_done)
        waitFor(text(R.string.message_boxes_kept))
        assertEquals("- [x] a\n  - [ ] b", shown)
        tapIcon(R.string.undo)
        assertEquals("- [x] a\n  - [ ] b\n  - [x] c\n- [x] d", shown)
    }

    @Test
    fun `what a tool did is still there after a restart, and a sync goes on from it`() {
        open("\uFEFF- [x] a\r\n- [ ] b\r\n- [x] c")
        menu(R.string.boxes)
        tap(R.string.boxes_move_done)
        val moved = "\uFEFF- [ ] b\r\n- [x] a\r\n- [x] c"
        saves(moved)
        scenario.close()
        start()
        tap("Note.md")
        assertEquals("- [ ] b\n- [x] a\n- [x] c", shown)
        menu(R.string.boxes)
        tap(R.string.boxes_delete_done)
        saves("\uFEFF- [ ] b")
        waitFor(text(R.string.message_boxes_deleted, "2"))
        download("\uFEFF- [ ] b\r\n- [x] d")
        waitUntil { shown == "- [ ] b\n- [x] d" }
        // There is nothing to undo any more: it would bring back a text from before the sync.
        waitUntil { !isShown(text(R.string.message_boxes_deleted, "2")) }
        compose.onNodeWithContentDescription(text(R.string.undo)).assertIsNotEnabled()
        menu(R.string.boxes)
        tap(R.string.boxes_uncheck)
        saves("\uFEFF- [ ] b\r\n- [ ] d")
        assertEquals(listOf("\uFEFF- [ ] b"), services.notes.saved().map { services.notes.bytes(it.text).decodeToString() })
    }

    @Test
    fun `with a selection, only its lines are changed`() {
        open("- [x] a\n- [x] b\n- [x] c")
        field { it.requestFocus(); it.setSelection(9, 12) }
        tapIcon(R.string.more_options)
        tap(R.string.boxes)
        waitFor(text(R.string.boxes_selected))
        tap(R.string.boxes_uncheck)
        assertEquals("- [x] a\n- [ ] b\n- [x] c", shown)
        assertEquals(9 to 12, field { it.selectionStart to it.selectionEnd })
        menu(R.string.boxes)
        tap(R.string.boxes_uncheck)
        waitFor(text(R.string.message_nothing_to_change))
        field { it.setSelection(0) }
        menu(R.string.boxes)
        waitFor(text(R.string.boxes_everywhere))
        tap(R.string.boxes_delete_done)
        saves("- [ ] b")
    }

    @Test
    fun `the screen stays at its text`() {
        val text = List(400) { if (it % 2 == 0) "- [x] done $it" else "- [ ] to do $it" }.joinToString("\n")
        open(text)
        fun scrollToLine(line: Int) = field { it.scroller().scrollTo(0, it.layout.getLineTop(line) + it.totalPaddingTop) }
        fun top() = field { it.text.substring(it.scroller().place()).substringBefore('\n') }
        scrollToLine(101)
        assertEquals("- [ ] to do 101", top())
        menu(R.string.boxes)
        tap(R.string.boxes_delete_done)
        pause(100)
        assertEquals("- [ ] to do 101", top())
        undoInMessage()
        pause(100)
        assertEquals("- [ ] to do 101", top())
        assertEquals(text, shown)
        // The cursor is far away.
        field { it.requestFocus(); it.setSelection(0) }
        pause(500)
        scrollToLine(101)
        val y = field { it.scroller().scrollY }
        menu(R.string.boxes)
        tap(R.string.boxes_move_done)
        pause(1_000)
        assertEquals(y, field { it.scroller().scrollY })
        saves(shown)
    }
}
