package io.github.artemiuss.notes.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.text.InputType
import android.text.style.BackgroundColorSpan
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.TextView
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isNotEnabled
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.platform.app.InstrumentationRegistry
import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.sync.textHash
import io.github.artemiuss.notes.ui.Samples.note
import java.time.Duration
import kotlin.system.measureNanoTime
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What the editor does beyond plain typing, on the oldest and the newest Android. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 36])
class EditorToolsTest : AppTest() {
    private fun open(text: String) {
        services.note("n", "Note.md", text, "2026-12-29T10:00:00Z")
        start()
        tap("Note.md")
        field { }
    }

    private val shown get() = field { it.text.toString() }
    private val saved get() = texts().getValue("Note.md")

    private fun EditText.scroller() = parent as NoteEditText

    /** What a soft keyboard does, with the cursor at [cursor]. */
    private fun keyboard(cursor: Int, block: InputConnection.() -> Unit) {
        field {
            it.requestFocus()
            it.setSelection(cursor)
            it.onCreateInputConnection(EditorInfo())!!.block()
        }
    }

    private fun InputConnection.compose(word: String) = word.indices.forEach { setComposingText(word.take(it + 1), 1) }

    private fun button(id: Int) = compose.onNodeWithContentDescription(text(id))

    // --- the buttons above the keyboard --------------------------------------------------------------------------

    private fun hasRow() =
        compose.onAllNodes(hasContentDescription(text(R.string.symbol_task))).fetchSemanticsNodes().isNotEmpty()

    @Test
    @Config(sdk = [36])   // before Android 11, the test cannot say that the keyboard is open
    fun `the row of symbols comes with the keyboard, but not for a search`() {
        open("Milk")
        assertFalse(hasRow())
        showKeyboard()
        assertTrue(hasRow())
        tapIcon(R.string.more_options)
        tap(R.string.find_in_note)
        assertFalse(hasRow())
        tapIcon(R.string.close_search)
        assertTrue(hasRow())
        showKeyboard(false)
        assertFalse(hasRow())
        showKeyboard()
        runBlocking { settings.update { it.copy(symbolRow = false) } }
        waitUntil { !hasRow() }
    }

    @Test
    @Config(sdk = [36])   // before Android 11, the test cannot say that the keyboard is open
    fun `a symbol is one step to undo, is saved, and ends the word of the keyboard`() {
        open("Milk")
        showKeyboard()
        keyboard(4) { compose(" and") }
        tapIcon(R.string.symbol_task)
        assertEquals("- [ ] Milk and", shown)
        field {
            assertEquals(-1, BaseInputConnection.getComposingSpanStart(it.text))
            assertEquals(it.length(), it.selectionStart)
            assertTrue(it.isFocused)
        }
        pause(1_100)
        waitUntil { saved == "- [ ] Milk and" }
        tapIcon(R.string.undo)
        assertEquals("Milk and", shown)
        field { it.setSelection(0, 4) }
        tapIcon(R.string.symbol_bold)
        assertEquals("**Milk** and", shown)
        field { assertEquals(2 to 6, it.selectionStart to it.selectionEnd) }
        tapIcon(R.string.symbol_bold)
        assertEquals("Milk and", shown)
    }

    @Test
    @Config(sdk = [36])
    fun `the buttons keep the line breaks of a file with CR CR LF`() {
        open("a\r\r\nb")
        showKeyboard()
        field { it.requestFocus(); it.setSelection(0, it.length()) }
        tapIcon(R.string.symbol_list)
        assertEquals("- a\r\n- b", shown)
        pause(1_100)
        waitUntil { saved == "- a\r\r\n- b" }
    }

    // --- links -------------------------------------------------------------------------------------------------------

    private fun opened() = shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity?.dataString

    @Test
    @Config(sdk = [36])
    fun `a tap on a link opens it, but not while the keyboard is open`() {
        open("a\nsee https://example.com/x now\n[map](http://m.org) - [ ] b")
        touch(at = 12)
        assertEquals("https://example.com/x", opened())
        assertFalse(keyboardShown)
        touch(at = 34)
        assertEquals("http://m.org", opened())
        touch(at = 3)   // beside the link
        assertEquals(null, opened())
        assertEquals(3, field { it.selectionStart })
        showKeyboard()
        touch(at = 12)
        assertEquals(null, opened())
        assertEquals(12, field { it.selectionStart })
        assertEquals("a\nsee https://example.com/x now\n[map](http://m.org) - [ ] b", shown)
    }

    @Test
    @Config(sdk = [36])
    fun `links can be switched off`() {
        runBlocking { settings.update { it.copy(links = false) } }
        open("see https://example.com")
        touch(at = 8)
        assertEquals(null, opened())
        assertEquals(8, field { it.selectionStart })
        tapIcon(R.string.read_note)
        waitFor("https://example.com")
        compose.onNode(hasText("https://example.com", substring = true)).performTouchInput { click(center) }
        assertEquals(null, opened())
    }

    @Test
    @Config(sdk = [36])
    fun `without links, they look like the rest of the text`() {
        open("see https://example.com")
        fun picture() = field { field ->
            val view = field.scroller()
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        val with = picture()
        assertTrue(with.sameAs(picture()))
        runBlocking { settings.update { it.copy(links = false) } }
        waitUntil { !with.sameAs(picture()) }
        touch(at = 8)
        assertEquals(null, opened())
    }

    // --- saving ------------------------------------------------------------------------------------------------------

    private fun saveButton() = button(R.string.save)
    private fun type(text: String) = field { it.append(text) }.also { compose.waitForIdle() }
    private fun atList() = !isShown(text(R.string.save_question)) && scenario.let { var none = false; it.onActivity { a -> none = a.findViewById<EditText>(R.id.note_text) == null }; none }

    @Test
    @Config(sdk = [36])
    fun `leaving a changed note asks, and saving keeps the change`() {
        open("Milk")
        saveButton().assertIsNotEnabled()
        type(" and tea")
        pause(3_000)   // saved by itself, which is not an answer
        waitUntil { saved == "Milk and tea" }
        saveButton().assertIsEnabled()
        tapIcon(R.string.back)
        waitFor(text(R.string.save_question))
        tap(R.string.cancel)
        assertEquals("Milk and tea", shown)
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitFor(text(R.string.save_question))
        tap(R.string.save)
        waitUntil { atList() }
        assertEquals("Milk and tea", saved)
    }

    /**
     * Android 8 at once looks for another place for the focus. Compose is still changing the screen then, and the search
     * may need a line of a list that is not ready: the app stopped with "pending composition has not been applied".
     */
    @Test
    fun `the focus goes nowhere when the field goes`() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        open("Milk")
        var taken = 0
        scenario.onActivity {
            val other = View(it)
            other.isFocusableInTouchMode = true
            other.setOnFocusChangeListener { _, focused -> if (focused) taken++ }
            it.addContentView(other, ViewGroup.LayoutParams(10, 10))
        }
        fun leave(description: Int) {
            field { assertTrue(it.requestFocus()) }
            tapIcon(description)
            waitUntil { atList() }   // the field is not there
            assertEquals(0, taken)
        }
        leave(R.string.read_note)
        tapIcon(R.string.edit_note)
        leave(R.string.back)
        tap("Note.md")
        field { assertTrue(it.requestFocus()) }   // it is only the moment that is blocked
    }

    /** Android shows the keyboard again when a dialog over the text has closed. */
    @Test
    fun `the keyboard does not stay over the list`() {
        open("Milk")
        type(" and tea")
        tapIcon(R.string.back)
        waitFor(text(R.string.save_question))
        val keyboard = RuntimeEnvironment.getApplication().getSystemService(InputMethodManager::class.java)
        field { keyboard.showSoftInput(it, 0) }
        assertTrue(shadowOf(keyboard).isSoftInputVisible)
        tap(R.string.save)
        waitUntil { atList() && !shadowOf(keyboard).isSoftInputVisible }
    }

    @Test
    @Config(sdk = [36])
    fun `after a tap on save, nobody asks`() {
        open("Milk")
        type(" and tea")
        saveButton().performClick()
        waitUntil { saved == "Milk and tea" }
        saveButton().assertIsNotEnabled()
        tapIcon(R.string.back)
        waitUntil { atList() }
        assertEquals("Milk and tea", saved)
    }

    @Test
    @Config(sdk = [36])
    fun `without saving, the text from before comes back, and that can be undone`() {
        open("Milk")
        val before = services.notes.list().single()
        type(" and tea")
        pause(3_000)
        type("!")
        tapIcon(R.string.back)
        tap(R.string.do_not_save)
        waitUntil { atList() && saved == "Milk" }
        assertEquals(before.editedAt, services.notes.list().single().editedAt)
        assertEquals("Milk and tea!", services.notes.saved().single().let { services.notes.bytes(it.text).decodeToString() })
        tap(R.string.undo)
        waitUntil { saved == "Milk and tea!" }
        assertEquals(emptyList(), services.notes.saved())
    }

    @Test
    @Config(sdk = [36])
    fun `a new note that is not saved goes to the trash`() {
        start()
        tapIcon(R.string.new_note)
        type("Milk")
        pause(3_000)
        tapIcon(R.string.back)
        waitFor(text(R.string.save_question_new))
        tap(R.string.do_not_save)
        waitUntil { services.notes.list().isEmpty() }
        assertEquals("Milk", services.notes.saved().single().let { services.notes.bytes(it.text).decodeToString() })
    }

    @Test
    @Config(sdk = [36])
    fun `the question can be switched off, and a change taken back needs none`() {
        open("Milk")
        type("!")
        tapIcon(R.string.undo)
        tapIcon(R.string.back)
        waitUntil { atList() }
        runBlocking { settings.update { it.copy(confirmChanges = false) } }
        tap("Note.md")
        type(" and tea")
        tapIcon(R.string.back)
        waitUntil { atList() && saved == "Milk and tea" }
    }

    @Test
    @Config(sdk = [36])
    fun `the question goes when sync brings another text`() {
        open("Milk")
        type(" and tea")
        pause(3_000)
        waitUntil { saved == "Milk and tea" }
        tapIcon(R.string.back)
        waitFor(text(R.string.save_question))
        val bytes = "важный текст с компьютера".toByteArray(charset("windows-1251"))
        services.storage.put(textHash(bytes), bytes)
        services.storage.transaction { put(notes().single().copy(text = textHash(bytes))) }
        waitFor("важный текст")
        waitUntil { !isShown(text(R.string.save_question)) }
        assertContentEquals(bytes, services.notes.open("n")!!.bytes)
    }

    @Test
    @Config(sdk = [36])
    fun `Ctrl+S saves, also after reading and a rotation`() {
        open("Milk")
        type(" and tea")
        pause(3_000)
        waitUntil { saved == "Milk and tea" }
        tapIcon(R.string.read_note)
        tapIcon(R.string.edit_note)
        scenario.recreate()
        show()
        field { }
        saveButton().assertIsEnabled()
        field {
            val control = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
            it.onKeyShortcut(KeyEvent.KEYCODE_S, KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_S, 0, control))
        }
        waitUntil { compose.onAllNodes(hasContentDescription(text(R.string.save)) and isNotEnabled()).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    @Config(sdk = [36])
    fun `on a small screen with a large font, the text keeps its room`() {
        services.note("n", "Note.md", "Milk", "2026-12-29T10:00:00Z")
        for (language in listOf("ru", "en")) for ((width, scale) in listOf(320 to 1f, 320 to 2f, 360 to 1f, 360 to 2f, 411 to 1f)) {
            RuntimeEnvironment.setQualifiers("+$language-w${width}dp-h640dp")
            RuntimeEnvironment.setFontScale(scale)
            start()
            tap("Note.md")
            type("!")
            pause(3_000)
            val top = field { IntArray(2).also(it::getLocationInWindow)[1] / it.resources.displayMetrics.density }
            println("$language $width dp, font $scale: $top dp")
            assertTrue(top < if (scale == 1f) 110 else 220, "$language $width dp, font $scale: $top dp")
            scenario.close()
        }
    }

    @Test
    @Config(sdk = [36])
    fun `a link at the end of a text from right to left`() {
        open("שלום עולם https://a.org")
        touch(at = 2, shiftX = -3f)
        assertEquals(null, opened())
        touch(at = 15, shiftX = 3f)
        assertEquals("https://a.org", opened())
    }

    // --- reading -------------------------------------------------------------------------------------------------

    @Test
    fun `reading shows the formatted text, and editing goes on where it was`() {
        open("# Shopping\n\n- [ ] **Milk**")
        keyboard(10) { commitText(" list", 1) }
        tapIcon(R.string.more_options)
        tap(R.string.find_in_note)
        tapIcon(R.string.read_note)
        waitFor("Shopping list")
        assertTrue(isShown("Milk"))
        assertFalse(isShown("**Milk**"))
        scenario.onActivity { assertEquals(null, it.findViewById(R.id.note_text)) }
        assertTrue(compose.onAllNodes(hasContentDescription(text(R.string.undo))).fetchSemanticsNodes().isEmpty())
        // A change from the computer is visible here, too, after the edit is saved.
        pause(1_100)
        waitUntil { saved == "# Shopping list\n\n- [ ] **Milk**" }
        services.note("n", "Note.md", "# Shopping list\n\n- [ ] **Tea**", "2026-12-29T14:19:00Z")
        waitFor("Tea")
        scenario.recreate()
        show()
        waitFor("Tea")
        assertFalse(isShown("**Tea**"))
        tapIcon(R.string.edit_note)
        assertEquals("# Shopping list\n\n- [ ] **Tea**", shown)
        field { assertEquals(15, it.selectionStart) }
        assertEquals("# Shopping list\n\n- [ ] **Tea**", saved)
    }

    @Test
    fun `a text file has no formatted view`() {
        services.note("n", "Note.txt", "# a", "2026-12-29T10:00:00Z")
        start()
        tap("Note.txt")
        field { }
        assertTrue(compose.onAllNodes(hasContentDescription(text(R.string.read_note))).fetchSemanticsNodes().isEmpty())
    }

    // --- full screen ---------------------------------------------------------------------------------------------

    @Test
    fun `full screen hides everything but the text, and Back leaves it`() {
        open("Milk")
        fun isFull() = compose.onAllNodes(hasContentDescription(text(R.string.more_options))).fetchSemanticsNodes().isEmpty()
        repeat(2) {
            tapIcon(R.string.more_options)
            tap(R.string.full_screen)
            assertTrue(isFull())
            keyboard(0) { commitText("a", 1) }
            if (it == 0) tapIcon(R.string.leave_full_screen)
            else scenario.onActivity { activity -> activity.onBackPressedDispatcher.onBackPressed() }
            compose.waitForIdle()
            assertFalse(isFull())
        }
        assertEquals("aaMilk", shown)
    }

    @Test
    fun `an old encoding is readable, and its copy can be edited`() {
        val old = "Список\r\n- молоко".toByteArray(charset("windows-1251"))
        services.notes.create("Old.TXT", old)
        start()
        tap("Old.TXT")
        waitFor("Список")
        tap(R.string.copy_as_utf8)
        waitUntil { field { it.text.toString() } == "Список\n- молоко" }
        keyboard(0) { commitText("!", 1) }
        pause(1_100)
        waitUntil { texts()["Old (UTF-8).TXT"] == "!Список\r\n- молоко" }
        assertContentEquals(old, services.notes.list().single { it.name == "Old.TXT" }.let { services.notes.bytes(it.text) })
    }

    // --- undo ----------------------------------------------------------------------------------------------------

    @Test
    fun `undo and redo are saved like typing`() {
        open("Milk")
        button(R.string.undo).assertIsNotEnabled()
        button(R.string.redo).assertIsNotEnabled()
        keyboard(4) {
            commitText(" and", 1)
            compose(" bread")
        }
        assertEquals("Milk and bread", shown)
        pause(1_100)
        waitUntil { saved == "Milk and bread" }
        tapIcon(R.string.undo)
        assertEquals("Milk and ", shown)
        pause(1_100)
        waitUntil { saved == "Milk and " }
        tapIcon(R.string.undo)
        assertEquals("Milk", shown)
        button(R.string.undo).assertIsNotEnabled()
        tapIcon(R.string.redo)
        tapIcon(R.string.redo)
        button(R.string.redo).assertIsNotEnabled()
        assertEquals("Milk and bread", shown)
        pause(1_100)
        waitUntil { saved == "Milk and bread" }
    }

    @Test
    fun `undo does not go back behind a sync`() {
        open("Milk")
        keyboard(4) { commitText("!", 1) }
        pause(1_100)
        waitUntil { saved == "Milk!" }
        services.note("n", "Note.md", "From the computer", "2026-12-29T14:19:00Z")
        waitUntil { shown == "From the computer" }
        button(R.string.undo).assertIsNotEnabled()
        field { it.onTextContextMenuItem(android.R.id.undo) }
        assertEquals("From the computer", shown)
        keyboard(0) { commitText("X", 1) }
        tapIcon(R.string.undo)
        assertEquals("From the computer", shown)
        button(R.string.undo).assertIsNotEnabled()
    }

    @Test
    fun `a deleted text can be brought back after a rotation`() {
        open("Milk")
        field { it.text.clear() }
        assertEquals("", shown)
        scenario.recreate()
        show()
        field { }
        tapIcon(R.string.undo)
        assertEquals("Milk", shown)
    }

    @Test
    fun `undo without the focus shows its place, also when the line numbers get narrower`() {
        open(List(99) { "line $it" }.joinToString("\n"))
        field { it.text.insert(it.length(), "\nlast") }
        pause(500)
        field { it.scroller().scrollTo(0, 0) }
        tapIcon(R.string.undo)
        pause(500)
        field {
            assertFalse(it.isFocused)
            val row = it.layout.getLineTop(it.layout.lineCount - 1)
            assertTrue(row in it.scroller().scrollY..it.scroller().scrollY + it.scroller().height)
        }
    }

    @Test
    fun `undo and redo with a keyboard that has a control key`() {
        open("Milk")
        keyboard(4) { commitText("!", 1) }
        fun shortcut(key: Int, meta: Int) = field { it.onKeyShortcut(key, KeyEvent(0, 0, KeyEvent.ACTION_DOWN, key, 0, meta)) }
        assertTrue(shortcut(KeyEvent.KEYCODE_Z, KeyEvent.META_CTRL_ON))
        assertEquals("Milk", shown)
        assertTrue(shortcut(KeyEvent.KEYCODE_Z, KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON))
        assertEquals("Milk!", shown)
    }

    @Test
    fun `unusual line breaks survive typing, deleting and undo`() {
        open("a\r\r\nb\rc")
        keyboard(shown.length) { commitText("!", 1) }
        pause(1_100)
        waitUntil { saved == "a\r\r\nb\rc!" }
        field { it.text.clear() }
        tapIcon(R.string.undo)
        tapIcon(R.string.undo)
        pause(1_100)
        waitUntil { saved == "a\r\r\nb\rc" }
    }

    @Test
    fun `the undo history of Android is off`() {
        open("Milk")
        keyboard(4) { commitText("!", 1) }
        val canUndo = TextView::class.java.getDeclaredMethod("canUndo").apply { isAccessible = true }
        assertEquals(false, field { canUndo.invoke(it) })
    }

    // --- lists ---------------------------------------------------------------------------------------------------

    @Test
    fun `Enter continues a list, and that is one step`() {
        open("- milk")
        keyboard(6) { commitText("\n", 1) }
        assertEquals("- milk\n- ", shown)
        assertEquals(9, field { it.selectionStart })
        tapIcon(R.string.undo)
        assertEquals("- milk\n", shown)
        tapIcon(R.string.undo)
        assertEquals("- milk", shown)
        tapIcon(R.string.redo)
        assertEquals("- milk\n", shown, "a redo adds nothing")
        tapIcon(R.string.redo)
        assertEquals("- milk\n- ", shown)
        pause(1_100)
        waitUntil { saved == "- milk\n- " }
    }

    @Test
    fun `undoing a word leaves the indentation that came with Enter`() {
        open("  a")
        keyboard(3) {
            commitText("\n", 1)
            compose("word")
        }
        assertEquals("  a\n  word", shown)
        tapIcon(R.string.undo)
        assertEquals("  a\n  ", shown)
        tapIcon(R.string.undo)
        assertEquals("  a\n", shown)
    }

    @Test
    fun `Enter after a word that the keyboard has not finished`() {
        open("- ")
        keyboard(2) {
            compose("milk")
            finishComposingText()
            commitText("\n", 1)
            compose("eggs")
            commitText("eggs\n", 1)
        }
        assertEquals("- milk\n- eggs\n- ", shown)
        keyboard(16) { commitText("\n", 1) }
        assertEquals("- milk\n- eggs\n", shown, "an empty item ends the list")
        tapIcon(R.string.undo)
        assertEquals("- milk\n- eggs\n- \n", shown)
    }

    @Test
    fun `an empty text from the keyboard after a line break adds nothing`() {
        open("- milk\n")
        keyboard(7) {
            compose("x")
            commitText("", 1)
        }
        assertEquals("- milk\n", shown)
    }

    @Test
    fun `Enter as a key, with and without indentation`() {
        open("  1. a\n  b")
        fun enter(at: Int) = field {
            it.requestFocus()
            it.setSelection(at)
            it.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
            it.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        }
        enter(10)
        assertEquals("  1. a\n  b\n  ", shown)
        runBlocking { settings.update { it.copy(autoIndent = false) } }
        pause(100)
        enter(10)
        assertEquals("  1. a\n  b\n\n  ", shown)
        enter(6)
        assertEquals("  1. a\n  2. \n  b\n\n  ", shown, "a list goes on in either case")
    }

    @Test
    fun `a pasted line break continues nothing`() {
        open("- milk")
        fun paste(text: String) = field {
            it.context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("", text))
            it.requestFocus()
            it.setSelection(it.length())
            it.onTextContextMenuItem(android.R.id.paste)
        }
        paste("\n")
        assertEquals("- milk\n", shown)
        paste("- eggs\n")
        assertEquals("- milk\n- eggs\n", shown)
        keyboard(shown.length) { commitText("- tea\n", 1) }   // the clipboard of the keyboard itself
        assertEquals("- milk\n- eggs\n- tea\n", shown)
    }

    // --- boxes ---------------------------------------------------------------------------------------------------

    /** Touches the screen at the character [at] of the text. */
    private fun touch(at: Int, shiftX: Float = 5f, dx: Float = 0f, dy: Float = 0f, millis: Long = 50) {
        field { }
        scenario.onActivity { activity ->
            val field = activity.findViewById<EditText>(R.id.note_text)
            val place = IntArray(2).also(field::getLocationInWindow)
            val row = field.layout.getLineForOffset(at)
            val x = place[0] + field.totalPaddingLeft - field.scrollX + field.layout.getPrimaryHorizontal(at) + shiftX
            val y = place[1] + field.totalPaddingTop + field.layout.getLineBaseline(row) - 10f
            val start = SystemClock.uptimeMillis()
            fun send(action: Int, after: Long, part: Float) = MotionEvent.obtain(start, start + after, action, x + dx * part, y + dy * part, 0)
                .also { activity.window.decorView.dispatchTouchEvent(it) }.recycle()
            send(MotionEvent.ACTION_DOWN, 0, 0f)
            if (millis > ViewConfiguration.getLongPressTimeout()) shadowOf(activity.mainLooper).idleFor(Duration.ofMillis(millis))
            if (dx != 0f || dy != 0f) for (i in 1..5) send(MotionEvent.ACTION_MOVE, millis * i / 6, i / 5f)
            send(MotionEvent.ACTION_UP, millis, 1f)
        }
        pause(1_000)   // the next touch is not a double tap
    }

    private val keyboardShown: Boolean
        get() = field { shadowOf(it.context.getSystemService(InputMethodManager::class.java)).isSoftInputVisible }

    @Test
    fun `a tap on a box ticks it and does not open the keyboard`() {
        open("Buy:\n- [ ] milk\n- [ ] bread")
        touch(at = 8)
        assertEquals("Buy:\n- [x] milk\n- [ ] bread", shown)
        assertFalse(field { it.isFocused })
        assertFalse(keyboardShown)
        pause(1_100)
        waitUntil { saved == "Buy:\n- [x] milk\n- [ ] bread" }
        touch(at = 8)
        assertEquals("Buy:\n- [ ] milk\n- [ ] bread", shown)
        tapIcon(R.string.undo)
        assertEquals("Buy:\n- [x] milk\n- [ ] bread", shown)
        assertFalse(keyboardShown)

        // The same touch on the text does what it always did.
        touch(at = 13)
        assertEquals("Buy:\n- [x] milk\n- [ ] bread", shown)
        field {
            assertTrue(it.isFocused)
            assertEquals(13, it.selectionStart, "the letter under the finger")
        }
        assertTrue(keyboardShown)
        // Also right before the text of the task.
        touch(at = 11, shiftX = 1f)
        assertEquals(11, field { it.selectionStart })
        assertEquals("Buy:\n- [x] milk\n- [ ] bread", shown)
    }

    @Test
    fun `a tap far behind a box at the end of a line sets the cursor`() {
        open("- [ ]\ntext")
        touch(at = 3, dy = 200f)   // too short to scroll, so the touch stays with the field
        assertEquals("- [ ]\ntext", shown)
        touch(at = 5, shiftX = 300f)
        assertEquals("- [ ]\ntext", shown)
        assertEquals(5, field { it.selectionStart })
    }

    @Test
    fun `a sync that moves the text under the finger ticks nothing`() {
        open("- [ ] a\n- [ ] b")
        val start = SystemClock.uptimeMillis()
        fun touch(action: Int, time: Long) = field {
            val x = it.totalPaddingLeft + it.layout.getPrimaryHorizontal(10) + 5f
            val y = it.totalPaddingTop + it.layout.getLineBaseline(1) - 5f
            MotionEvent.obtain(start, start + time, action, x, y, 0).also(it::onTouchEvent).recycle()
        }
        touch(MotionEvent.ACTION_DOWN, 0)
        services.note("n", "Note.md", "- [ ] 0\n- [ ] a\n- [ ] b", "2026-12-29T14:19:00Z")
        waitUntil { shown.startsWith("- [ ] 0") }
        touch(MotionEvent.ACTION_UP, 100)
        assertEquals("- [ ] 0\n- [ ] a\n- [ ] b", shown)
    }

    @Test
    fun `dragging and long presses on a box do not tick it`() {
        val text = List(200) { "- [ ] task $it" }.joinToString("\n")
        open(text)
        val at = text.indexOf("task 20") - 3
        touch(at, dx = 200f)
        assertEquals(text, shown)
        touch(at, dy = -300f)
        assertEquals(text, shown)
        assertTrue(field { it.scroller().scrollY } > 100)
        pause(5_000)   // it goes on scrolling for a while
        field { it.scroller().scrollTo(0, 0) }
        touch(at, millis = 1_000)
        assertEquals(text, shown)
        assertTrue(field { it.isFocused }, "a long press selects")
    }

    /** The place after smooth scrolling, which needs a drawing in every frame and gets none in tests. */
    private fun scrolled(): Int {
        pause(1_000)
        return field {
            it.scroller().computeScroll()
            it.scroller().scrollY
        }
    }

    @Test
    fun `ticking a box keeps the cursor, the selection and the place`() {
        val text = List(300) { "- [ ] task $it" }.joinToString("\n")
        open(text)
        keyboard(4_000) { }
        pause(1_000)
        field { it.scroller().scrollTo(0, 100) }
        val at = text.indexOf("task 9\n") - 3
        touch(at)
        assertEquals(text.replaceRange(at, at + 1, "x"), shown)
        assertEquals(4_000, field { it.selectionStart })
        assertEquals(100, scrolled())
        // Afterwards, typing shows the cursor again.
        keyboard(4_000) { commitText("!", 1) }
        assertTrue(scrolled() > 1_000)

        // With a selection, a tap only ends the selection.
        field {
            it.setSelection(at + 10, at + 14)
            it.scroller().scrollTo(0, 100)
        }
        pause(1_000)
        val before = shown
        touch(at)
        assertEquals(before, shown)
        assertFalse(field { it.hasSelection() })
    }

    // --- search --------------------------------------------------------------------------------------------------

    private fun find(query: String) {
        tapIcon(R.string.more_options)
        tap(R.string.find_in_note)
        compose.onNode(hasSetTextAction()).performTextReplacement(query)
        compose.waitForIdle()
    }

    private fun matchIs(number: Int, of: Int) = waitFor(text(R.string.find_position, number, of))

    /** The character is on the screen. */
    private fun isVisible(at: Int) = field {
        val row = it.layout.getLineForOffset(at)
        val top = it.layout.getLineTop(row) + it.totalPaddingTop - it.scroller().scrollY
        val x = it.layout.getPrimaryHorizontal(at) - it.scrollX
        top >= 0 && top + it.lineHeight <= it.scroller().height && x >= 0 && x <= it.width - it.totalPaddingLeft - it.totalPaddingRight
    }

    @Test
    fun `finds in the note, goes round and shows every match`() {
        val lines = List(300) { if (it % 100 == 50) "x".repeat(200) + " Їжак $it" else "line $it" }
        val text = lines.joinToString("\n")
        val matches = findAll(text, "їжак")
        assertEquals(3, matches.size)
        runBlocking { settings.update { it.copy(wrapLines = false) } }
        open(text)
        find("їжак")
        matchIs(1, 3)
        assertTrue(isVisible(matches[0]) && isVisible(matches[0] + 4))
        tapIcon(R.string.find_next)
        matchIs(2, 3)
        assertTrue(isVisible(matches[1]))
        compose.onNode(hasSetTextAction()).performImeAction()
        matchIs(3, 3)
        assertTrue(isVisible(matches[2]))
        tapIcon(R.string.find_next)
        matchIs(1, 3)
        assertTrue(isVisible(matches[0]))
        tapIcon(R.string.find_previous)
        matchIs(3, 3)
        assertTrue(isVisible(matches[2]))

        // Nothing of this is a change.
        pause(6_000)
        assertEquals(text, shown)
        assertEquals(text, saved)
        button(R.string.undo).assertIsNotEnabled()
        field { assertEquals(0, it.text.getSpans(0, it.length(), BackgroundColorSpan::class.java).size) }

        compose.onNode(hasSetTextAction()).performTextReplacement("nowhere")
        matchIs(0, 0)
        button(R.string.find_next).assertIsNotEnabled()
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitUntil { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty() }
        assertFalse(field { it.isFocused })
        assertEquals(text, shown)
    }

    @Test
    fun `the matches follow the text`() {
        open("cat dog cat")
        keyboard(5) { }
        find("cat")
        matchIs(2, 2)
        field { it.text.insert(0, "cat ") }
        matchIs(3, 3)
        tapIcon(R.string.undo)
        matchIs(2, 2)
        field { it.text.insert(0, "a long beginning ") }
        matchIs(2, 2)
        tapIcon(R.string.undo)
        services.note("n", "Note.md", "x", "2026-12-29T14:19:00Z")
        waitUntil { shown == "x" }
        matchIs(0, 0)
    }

    @Test
    fun `closing the search goes on at the match if the user was typing before`() {
        open("cat dog cat")
        keyboard(5) { }
        find("cat")
        matchIs(2, 2)
        assertFalse(field { it.isFocused })
        tapIcon(R.string.close_search)
        field {
            assertTrue(it.isFocused)
            assertEquals(11 to 11, it.selectionStart to it.selectionEnd)
        }
    }

    @Test
    fun `the search is still there when the activity is recreated`() {
        val text = List(300) { "line $it" }.joinToString("\n")
        open(text)
        find("line 20")
        matchIs(1, 11)
        tapIcon(R.string.find_next)
        tapIcon(R.string.find_next)
        matchIs(3, 11)
        repeat(2) {
            scenario.recreate()
            show()
            field { }
            pause(100)
            matchIs(3, 11)
            assertTrue(isVisible(text.indexOf("line 201")))
        }
        tapIcon(R.string.find_previous)
        matchIs(2, 11)
        assertEquals(text, shown)
        assertEquals(text, saved)
    }

    // --- line numbers and the current line -----------------------------------------------------------------------

    /** Remembers what is drawn behind the text. */
    private class Recorder(width: Int, height: Int) : Canvas(Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)) {
        val numbers = ArrayList<Pair<String, Float>>()
        val bands = ArrayList<ClosedFloatingPointRange<Float>>()
        val boxes = ArrayList<Pair<Float, Float>>()

        override fun drawText(text: String, x: Float, y: Float, paint: Paint) {
            numbers += text to y
        }

        override fun drawRect(left: Float, top: Float, right: Float, bottom: Float, paint: Paint) {
            if (left == 0f) bands += top..bottom
        }

        override fun drawRoundRect(left: Float, top: Float, right: Float, bottom: Float, rx: Float, ry: Float, paint: Paint) {
            if (paint.style == Paint.Style.FILL) boxes += left to right
        }
    }

    private fun drawn(): Recorder = field { field ->
        val view = field.scroller()
        Recorder(view.width, view.height).also {
            it.translate(0f, -view.scrollY.toFloat())
            view.draw(it)
        }
    }

    @Test
    fun `lines of the file are numbered, not rows, and only visible ones`() {
        val text = List(500) { if (it == 1) "wrapped ".repeat(30) else "line $it" }.joinToString("\n")
        open(text)
        val numbers = drawn().numbers
        assertEquals((1..numbers.size).map { it.toString() }, numbers.map { it.first })
        assertTrue(numbers.size in 10..60, "${numbers.size}")
        val rows = field { it.layout.getLineForOffset(text.indexOf("line 2")) } - 1
        assertTrue(rows > 4)
        assertEquals(rows.toFloat(), (numbers[2].second - numbers[1].second) / field { it.lineHeight }, 0.2f)
        // In the middle of the wrapped line, its number is not visible.
        field { it.scroller().scrollTo(0, 4 * it.lineHeight) }
        assertEquals("3", drawn().numbers.first().first)
        field { it.scroller().scrollTo(0, 1_000_000) }
        assertEquals("500", drawn().numbers.last().first)

        runBlocking { settings.update { it.copy(lineNumbers = false) } }
        waitUntil { drawn().numbers.isEmpty() }
    }

    @Test
    fun `the numbers get more space when there are more lines`() {
        open(List(99) { "a" }.joinToString("\n"))
        val narrow = field { it.paddingLeft }
        keyboard(3) { commitText("\n", 1) }
        waitUntil { field { it.paddingLeft } > narrow }
        tapIcon(R.string.undo)
        waitUntil { field { it.paddingLeft } == narrow }
    }

    @Test
    fun `the whole paragraph with the cursor is highlighted while the text has the focus`() {
        val text = "one\n" + "wrapped ".repeat(30) + "\nthree"
        open(text)
        assertEquals(emptyList(), drawn().bands)
        keyboard(50) { }
        val height = field { it.lineHeight }.toFloat()
        val rows = field { it.lineCount } - 2
        val band = drawn().bands.single()
        assertEquals(rows * height, band.endInclusive - band.start, height / 3)
        keyboard(text.length) { }
        val last = drawn().bands.single()
        assertEquals(height, last.endInclusive - last.start, 2f)
        assertTrue(last.start > band.start)
        field { it.setSelection(5, 8) }
        assertEquals(emptyList(), drawn().bands)
        field { it.setSelection(5) }
        assertEquals(1, drawn().bands.size)
        runBlocking { settings.update { it.copy(currentLine = false) } }
        waitUntil { drawn().bands.isEmpty() }
    }

    @Test
    fun `matches are drawn where the text is, also across a wrapped row`() {
        open("a cat " + "x".repeat(200) + " cat")
        find("cat")
        matchIs(1, 2)
        val boxes = drawn().boxes
        assertEquals(2, boxes.size)
        field {
            val left = it.totalPaddingLeft + it.layout.getPrimaryHorizontal(2)
            assertEquals(left, boxes[0].first, 1f)
            assertEquals(left + it.paint.measureText("cat"), boxes[0].second, 1f)
        }
        compose.onNode(hasSetTextAction()).performTextReplacement("x".repeat(100))
        matchIs(1, 2)
        assertTrue(drawn().boxes.size > 2, "one box in every row")
        assertTrue(drawn().boxes.all { it.second > it.first })
    }

    // --- settings ------------------------------------------------------------------------------------------------

    @Test
    fun `settings can be changed in the middle of typing`() {
        val text = List(100) { "- line $it" }.joinToString("\n")
        services.storage.diskFull = true
        open(text)
        keyboard(200) { compose("word") }
        val typed = shown
        assertNotEquals(text, typed)
        val changes = listOf<(Settings) -> Settings>(
            { it.copy(lineNumbers = false) }, { it.copy(currentLine = false) }, { it.copy(lineSpacing = LineSpacing.WIDE) },
            { it.copy(lineSpacing = LineSpacing.TIGHT) }, { it.copy(autoIndent = false) }, { it.copy(autoCapitals = true) },
            { it.copy(suggestions = true) }, { it.copy(suggestions = false) }, { it.copy(lineNumbers = true) },
        )
        for ((index, change) in changes.withIndex()) {
            runBlocking { settings.update(change) }
            pause(100)
            assertEquals(typed, shown)
            assertEquals(204 to 204, field { it.selectionStart to it.selectionEnd })
            assertEquals(text, saved)
            button(R.string.undo).assertIsEnabled()
            assertTrue(isVisible(204), "after change $index")
        }
        services.storage.diskFull = false
        pause(31_000)   // the next try
        waitUntil { saved == typed }
        tapIcon(R.string.undo)
        assertEquals(text, shown)
        pause(1_100)
        waitUntil { saved == text }
        val puts = services.storage.puts
        runBlocking { settings.update { it.copy(suggestions = true, lineSpacing = LineSpacing.WIDE) } }
        pause(6_000)
        assertEquals(puts, services.storage.puts, "settings save nothing")
    }

    @Test
    fun `the keyboard is told about capitals and suggestions`() {
        open("a")
        fun type() = field { EditorInfo().also(it::onCreateInputConnection).inputType }
        val capitals = InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        val correct = InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
        val without = InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        fun flags() = type() and (capitals or correct or without)
        assertEquals(without, flags())
        assertEquals(InputType.TYPE_CLASS_TEXT, type() and (InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION))
        runBlocking { settings.update { it.copy(autoCapitals = true, suggestions = true) } }
        waitUntil { flags() == capitals or correct }
    }

    // --- speed ---------------------------------------------------------------------------------------------------

    @Test
    @Config(sdk = [36])
    fun `a long note stays fast with everything on`() {
        val line = "- [ ] Їжак купив 25 яблук і 3 груші, потім пішов додому.\n"
        open(line.repeat(135_000 / line.length))
        fun best(times: Int = 5, block: () -> Unit) = (1..times).minOf { measureNanoTime(block) } / 1_000
        fun typing(): Long {
            var letters = Long.MAX_VALUE
            repeat(5) { keyboard(70_000) { letters = minOf(letters, best(20) { commitText("a", 1) }) } }
            return letters
        }
        runBlocking { settings.update { it.copy(lineNumbers = false, currentLine = false) } }
        pause(100)
        val plain = typing()
        runBlocking { settings.update { Settings() } }
        pause(100)
        val usual = typing()
        find("п")
        val matches = findAll(shown, "п").size
        assertTrue(matches > 5_000)
        waitFor(" $matches")
        val full = typing()
        var enter = 0L
        keyboard(70_000) { enter = best { commitText("\n", 1) } }
        val next = field { best { it.scroller().showMatch() } }
        val tick = field { best { it.onTextContextMenuItem(android.R.id.undo) } }
        println("135 KB in µs: typing $plain, with line numbers $usual, with a search $full, Enter $enter, next match $next, undo $tick")
        // The computer that runs this may be busy.
        assertTrue(maxOf(usual, full) < plain * 5 + 20_000, "$plain µs became $full µs")
        assertTrue(maxOf(enter, next, tick) < 50_000, "$enter, $next, $tick µs")
    }

    @Test
    @Config(sdk = [36])
    fun `the longest note stays fast with Markdown highlighted`() {
        val part = """
            ## Shopping, part one

            - [ ] **Їжак** купив 25 _яблук_ і `3` груші, потім пішов додому.
            1. some *more* text, that is ~~not~~ long, with snake_case and 2 * 3 * 4

            ```sh
            echo "**not bold**"
            ```

        """.trimIndent()
        val lines = part.repeat(980_000 / part.toByteArray().size)
        val text = lines + "a **b** _c_ `d` ".repeat(5_000) + "\n" + lines   // 80 KB in one line
        assertTrue(text.toByteArray().size in 2_000_000..TextFormat.MAX_BYTES)
        open(text)
        fun best(times: Int = 5, block: () -> Unit) = (1..times).minOf { measureNanoTime(block) } / 1_000
        /** With all that Android does before the next drawing, and with the drawing of what is behind the text. */
        fun frame(view: NoteEditText, change: () -> Unit) = best(20) {
            change()
            view.viewTreeObserver.dispatchOnPreDraw()
            view.draw(Canvas(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)))
        }
        val times = listOf(false, true).map { on ->
            runBlocking { settings.update { it.copy(highlight = on) } }
            waitUntil { field { it.scroller().highlight != null } == on }
            val typing = listOf(30, lines.length - 50, lines.length + 40_001, text.length - 200).map { cursor ->
                field {
                    it.requestFocus()
                    it.setSelection(cursor)
                }
                pause(500)
                field { frame(it.scroller()) { it.text.insert(cursor, "b") } }
            }
            val fence = field { frame(it.scroller()) { it.text.insert(0, "```\n") } }
            var y = 0
            val scroll = field { frame(it.scroller()) { it.scroller().scrollTo(0, ++y * it.scroller().height * 3 / 2) } }
            println("2 MB, highlighted: $on, in µs: letter at the start, in the middle, in a long line and at the end $typing, new fence $fence, scrolling $scroll")
            typing + fence + scroll
        }
        // The computer that runs this may be busy.
        for ((plain, highlighted) in times[0] zip times[1]) assertTrue(highlighted < plain * 2 + 20_000, "$plain µs became $highlighted µs")
    }
}
