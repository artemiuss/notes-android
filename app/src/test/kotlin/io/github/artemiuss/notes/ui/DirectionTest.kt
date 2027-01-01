package io.github.artemiuss.notes.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.MotionEvent
import android.widget.EditText
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.ResolvedTextDirection
import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.ui.Samples.note
import java.text.Normalizer
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * Text from right to left in an app from left to right, and the other way round. In these tests, Android 8 lays out
 * everything from left to right, so there they only show that nothing breaks.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [26, 36])
class DirectionTest(private val app: String) : AppTest() {
    private val real get() = RuntimeEnvironment.getApiLevel() > 28

    private fun open(text: String, wrap: Boolean = true) {
        RuntimeEnvironment.setQualifiers("+$app")
        runBlocking { settings.update { it.copy(wrapLines = wrap) } }
        services.note("n", "Note.md", text, "2026-12-29T10:00:00Z")
        start()
        tap("Note.md")
        field { }
        pause(500)
    }

    private val shown get() = field { it.text.toString() }
    private fun EditText.scroller() = parent as NoteEditText
    private fun EditText.visible() = scrollX.toFloat()..(scrollX + width - totalPaddingLeft - totalPaddingRight).toFloat()

    /** How much of a line is on the screen, in pixels. */
    private fun EditText.seen(line: Int): Float {
        val row = layout.getLineForOffset(TextLines(text.toString()).start(line))
        return minOf(layout.getLineRight(row), visible().endInclusive) - maxOf(layout.getLineLeft(row), visible().start)
    }

    private fun saves(text: String) {
        pause(1_100)
        waitUntil { texts().getValue("Note.md") == text }
    }

    // --- without wrapping --------------------------------------------------------------------------------------------

    private val hebrew = "ארוך " + "מילה ".repeat(80) + "סוף"
    private val english = "Long " + "word ".repeat(80) + "end"

    @Test
    fun `without wrapping, lines in both directions are visible`() {
        for ((id, first) in listOf("Hello", "שלום", "مرحبا").withIndex()) {
            open("$first\nEnglish\nעברית\nعربي\n- [x] חלב\n- [ ] milk\n12:30\n$hebrew\n$english", wrap = false)
            field { for (line in 0..8) assertTrue(it.seen(line) > 30, "$app, note $id, line $line: ${it.seen(line)}") }
            scenario.close()
        }
    }

    @Test
    fun `without wrapping, a note begins where its first letter says`() {
        assumeTrue(real)
        for ((text, right) in listOf("$hebrew\n$english" to true, "$english\n$hebrew" to false)) {
            open(text, wrap = false)
            field {
                val begin = it.layout.getPrimaryHorizontal(0)
                assertTrue(begin in it.visible(), "$app: $begin is not in ${it.visible()}")
                assertEquals(if (right) it.visible().endInclusive else it.visible().start, begin, 1f)
            }
            scenario.close()
        }
    }

    private fun drag(by: Float) {
        val start = android.os.SystemClock.uptimeMillis()
        fun send(action: Int, part: Float) = field {
            val x = it.width / 2 + by * part
            MotionEvent.obtain(start, start + 1_000, action, x, 100f, 0).also(it.scroller()::dispatchTouchEvent).recycle()
        }
        send(MotionEvent.ACTION_DOWN, 0f)
        for (i in 1..10) send(MotionEvent.ACTION_MOVE, i / 10f)
        send(MotionEvent.ACTION_CANCEL, 1f)
    }

    @Test
    fun `without wrapping, a note from right to left is dragged between its ends`() {
        assumeTrue(real)
        open(hebrew, wrap = false)
        val begin = field { it.scrollX }
        drag(-300f)
        assertEquals(begin, field { it.scrollX }, "nothing is on the right")
        drag(300f)
        assertTrue(field { it.scrollX } < begin - 200)
        repeat(100) { drag(500f) }
        field { assertEquals(it.layout.getLineLeft(0), it.visible().start, 2f) }
        // Wrapped, everything is in its place again, and so it is after going back.
        runBlocking { settings.update { it.copy(wrapLines = true) } }
        waitUntil { field { it.layout.lineCount } > 3 }
        assertEquals(0, field { it.scrollX })
        runBlocking { settings.update { it.copy(wrapLines = false) } }
        waitUntil { field { it.layout.lineCount } == 1 }
        pause(300)
        assertEquals(begin, field { it.scrollX })
        assertEquals(hebrew, shown)
    }

    @Test
    fun `without wrapping, the search shows a match far away`() {
        open("$hebrew\n$english", wrap = false)
        for (word in listOf("סוף", "end")) {
            tapIcon(R.string.more_options)
            tap(R.string.find_in_note)
            compose.onNode(hasSetTextAction()).performTextReplacement(word)
            pause(300)
            field {
                val at = it.text.indexOf(word)
                for (place in listOf(at, at + word.length)) assertTrue(it.layout.getPrimaryHorizontal(place) in it.visible(), "$app: $word at $place, ${it.layout.getPrimaryHorizontal(place)} is not in ${it.visible()}")
            }
            tapIcon(R.string.close_search)
        }
    }

    @Test
    fun `the first Hebrew letter in a new note turns it round`() {
        assumeTrue(real)
        open("", wrap = false)
        field { it.requestFocus(); it.append("ש") }
        pause(300)
        field {
            assertEquals(-1, it.layout.getParagraphDirection(0))
            assertEquals(it.visible().endInclusive, it.layout.getLineRight(0), 1f)
        }
        field { it.setSelection(0); it.text.insert(0, "a") }
        pause(300)
        field { assertEquals(it.visible().start, it.layout.getLineLeft(0), 1f) }
        saves("aש")
    }

    // --- boxes ---------------------------------------------------------------------------------------------------------

    /** Taps the middle of the character at [at]. */
    private fun tapAt(at: Int, shift: Float = 0f) {
        pause(500)   // two taps, not a double one, which would select a word
        val start = android.os.SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) field {
            val row = it.layout.getLineForOffset(at)
            val x = (it.layout.getPrimaryHorizontal(at) + it.layout.getPrimaryHorizontal(at + 1)) / 2 + it.totalPaddingLeft - it.scrollX + shift
            val y = (it.layout.getLineTop(row) + it.layout.getLineBottom(row)) / 2f + it.totalPaddingTop
            MotionEvent.obtain(start, start + 50, action, x, y, 0).also(it::onTouchEvent).recycle()
        }
        ShadowLooper.idleMainLooper()
    }

    @Test
    fun `a box is ticked by a tap on it, whatever its language`() {
        for (wrap in listOf(true, false)) for (first in listOf("חלב", "milk")) {
            val text = "- [ ] $first\n- [x] חלב\n- [ ] bread\n- [ ] لحم"
            open(text, wrap)
            var expected = text
            for (line in 0..3) {
                val box = expected.split('\n').take(line).sumOf { it.length + 1 } + 3
                for (sign in box - 1..box + 1) {   // [, the letter in it and ]
                    tapAt(sign)
                    expected = expected.replaceRange(box, box + 1, if (expected[box] == 'x') " " else "x")
                    assertEquals(expected, shown, "$app, wrap $wrap, line $line, sign $sign")
                }
                // The text beside it only moves the cursor.
                tapAt(box + 5)
                assertEquals(expected, shown, "$app, wrap $wrap, text of line $line")
            }
            saves(expected)
            tapIcon(R.string.undo)
            assertFalse(shown == expected)
            scenario.close()
        }
    }

    @Test
    fun `a line stays on its side when its box is ticked`() {
        assumeTrue(real)
        open("- [ ] חלב\n- [ ] milk\n- [ ] 12")
        fun sides() = field { field -> (0..2).map { field.layout.getParagraphDirection(it) } }
        val before = sides()
        assertEquals(listOf(-1, 1, -1), before)
        for (line in 0..2) tapAt(field { it.layout.getLineStart(line) } + 3)
        assertEquals(listOf("- [x] חלב", "- [x] milk", "- [x] 12"), shown.split('\n'))
        assertEquals(before, sides())
    }

    // --- several directions in a row -----------------------------------------------------------------------------------

    @Test
    fun `what is drawn behind a text is where its letters are`() {
        assumeTrue(real)
        val lines = listOf(
            "abc שלום `קוד code עוד` https://a.b/c עולם www.a.com def", "עברית abc https://a.b/c שלום `x 12` סוף",
            "שלום 123 abc", "abc `אבג` def", "plain `code` only", "עברית `קוד` בלבד",
            "מילה ".repeat(12) + "`code ועוד code ` " + "מילה ".repeat(12), "word ".repeat(12) + "`קוד and code` " + "word ".repeat(12),
        )
        val text = lines.joinToString("\n")
        val ranges = Regex("`[^`]*`|https://a.b/c|www.a.com|123 abc").findAll(text).map { it.range }.toList()
        assertEquals(11, ranges.size)
        open(text)
        field { field ->
            val backdrop = field.scroller().backdrop
            val layout = field.layout
            for (range in ranges) for (row in layout.getLineForOffset(range.first)..layout.getLineForOffset(range.last)) {
                val parts = backdrop.parts(layout, row, range.first, range.last + 1)
                val from = maxOf(range.first, layout.getLineStart(row))
                val to = minOf(range.last + 1, layout.getLineVisibleEnd(row))
                // Android's own answer to "which letter is here", at the middle of each letter of the row.
                for (at in layout.getLineStart(row) until layout.getLineVisibleEnd(row) - 1) {
                    if (layout.isRtlCharAt(at) != layout.isRtlCharAt(at + 1)) continue
                    val (a, b) = layout.getPrimaryHorizontal(at) to layout.getPrimaryHorizontal(at + 1)
                    if (abs(a - b) !in 2f..60f) continue   // the next letter is somewhere else
                    val inside = parts.any { (left, right) -> (a + b) / 2 in left..right }
                    assertEquals(at in from until to, inside, "$app: '${text[at]}' at $at, ${text.substring(range)} in row $row: $parts")
                }
            }
        }
    }

    @Test
    fun `a link in a Hebrew line is opened by a tap on it and not beside it`() {
        assumeTrue(real)
        val text = "עברית abc https://a.b/c שלום"
        open(text)
        var opened: String? = null
        field { it.scroller().onLink = { address -> opened = address } }
        tapAt(text.indexOf("abc") + 1)
        assertNull(opened)
        tapAt(text.indexOf("a.b"))
        assertEquals("https://a.b/c", opened)
        assertEquals(text, shown)
    }

    @Test
    fun `a page of Hebrew with code is drawn fast enough`() {
        open(List(200) { "שורה $it `code` עם **עוד** `קוד` https://a.b/c ועוד" }.joinToString("\n"))
        val times = field { field ->
            val view = field.scroller()
            val canvas = Canvas(Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888))
            List(30) {
                val start = System.nanoTime()
                view.backdrop.draw(canvas, view.scrollY, view.height)
                (System.nanoTime() - start) / 1e6
            }.drop(10)
        }
        println("backdrop of a Hebrew page: ${times.average()} ms")
        assertTrue(times.average() < 50)
    }

    // --- texts of the user in the app ------------------------------------------------------------------------------------

    /** Also where the text begins on the screen, from the side of the app. */
    private fun direction(text: String): Pair<ResolvedTextDirection, Float> {
        val layouts = mutableListOf<TextLayoutResult>()
        val node = compose.onNode(hasText(text, substring = true), useUnmergedTree = true)
        val place = node.fetchSemanticsNode()
        assertTrue(place.config[SemanticsActions.GetTextLayoutResult].action!!(layouts))
        val screen = compose.onRoot().fetchSemanticsNode().size.width
        return layouts.single().run {
            val left = place.positionInRoot.x
            getParagraphDirection(0) to if (app == "en") left + getLineLeft(0) else screen - left - getLineRight(0)
        }
    }

    @Test
    fun `names and beginnings in the list are read in their own direction`() {
        assumeTrue(real)
        RuntimeEnvironment.setQualifiers("+$app")
        services.note("a", "(a) Plan 1.md", "Milk (2)", "2026-12-29T10:00:00Z")
        services.note("b", "(א) תוכנית.md", "- [ ] חלב (2)", "2026-12-29T10:00:00Z")
        start()
        waitFor("Milk (2)")
        waitFor("חלב (2)")
        for (text in listOf("Plan 1", "Milk")) assertEquals(ResolvedTextDirection.Ltr, direction(text).first, text)
        for (text in listOf("תוכנית", "חלב")) assertEquals(ResolvedTextDirection.Rtl, direction(text).first, text)
        // All of them begin on the side of the app.
        for ((a, b) in listOf("Milk" to "חלב", "Plan 1" to "תוכנית")) assertEquals(direction(a).second, direction(b).second, 2f, "$a, $b")
    }

    // --- spelling -------------------------------------------------------------------------------------------------------

    private fun apart(text: String) = Normalizer.normalize(text, Normalizer.Form.NFD)

    @Test
    fun `the list finds a text that writes its letters in another way`() {
        services.note("a", apart("Tiếng Việt.md"), "x", "2026-12-29T10:00:00Z")
        services.note("b", "b.md", "x " + apart("tiếng Việt") + " y", "2026-12-29T10:00:00Z")
        services.note("c", "c.md", "ＡＢＣ", "2026-12-29T10:00:00Z")
        val cache = TextCache(services.notes)
        val notes = services.notes.list()
        val found = runBlocking { cache.search(notes, "việt") }.associateBy { it.note.id }
        assertEquals(setOf("a", "b"), found.keys)
        assertEquals(apart("Việt"), found.getValue("a").run { note.name.substring(assertNotNull(name)) })
        assertEquals(apart("Việt"), found.getValue("b").excerpt!!.run { text.substring(start, end) })
        assertEquals("c", runBlocking { cache.search(notes, "abc") }.single().note.id)
    }

    @Test
    fun `other spellings are replaced and nothing around them changes`() {
        val text = apart("Tiếng Việt, tiếng Anh. Tiến") + " ＡＢＣ"
        open(text)
        fun enter(query: String, new: String) {
            tapIcon(R.string.more_options)
            tap(R.string.replace_in_note)
            compose.onNode(hasSetTextAction() and hasText(text(R.string.find_in_note))).performTextReplacement(query)
            compose.onNode(hasSetTextAction() and hasText(text(R.string.replace_with))).performTextReplacement(new)
            compose.waitForIdle()
        }
        enter("tiếng", "X")
        tapIcon(R.string.replace_all)
        val replaced = "X " + apart("Việt") + ", X " + apart("Anh. Tiến") + " ＡＢＣ"
        assertEquals(replaced, shown)
        saves(replaced)
        tapIcon(R.string.undo)
        assertEquals(text, shown)
        tapIcon(R.string.close_search)
        // One after the other gives the same, and does not go on with another spelling.
        enter("tiếng", "X")
        repeat(2) { tap(R.string.replace) }
        node(text(R.string.replace)).performClick()   // nothing is left, so it is disabled
        assertEquals(replaced, shown)
        tapIcon(R.string.close_search)
        enter("abc", "Y")
        tap(R.string.replace)
        saves(replaced.replace("ＡＢＣ", "Y"))
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun looks(): List<Array<Any>> = listOf(arrayOf("en"), arrayOf("ar-ldrtl"))
    }
}
