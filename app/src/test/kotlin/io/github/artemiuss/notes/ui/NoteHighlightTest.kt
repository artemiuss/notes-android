package io.github.artemiuss.notes.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.text.Spanned
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.EditText
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithContentDescription
import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.ui.Samples.note
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Markdown in the editor, on the oldest and the newest Android. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 36])
class NoteHighlightTest : AppTest() {
    private fun open(text: String, name: String = "Note.md") {
        services.note("n", name, text, "2026-12-29T10:00:00Z")
        start()
        tap(name)
        field { }
        pause(100)
    }

    /** Nothing is drawn in tests by itself. */
    private fun frame() = field { it.viewTreeObserver.dispatchOnPreDraw() }

    private val shown get() = field { it.text.toString() }
    private val saved get() = texts().values.single()

    private fun EditText.scroller() = parent as NoteEditText

    private fun EditText.spans(start: Int = 0, end: Int = length()) =
        text.getSpans(start, end, CharacterStyle::class.java).filter { it.javaClass.name.startsWith(NoteHighlight::class.java.name) }

    /** How the character is drawn: `b`old, `i`talic, `s`truck through, `h`eading or `m`ark. */
    private fun EditText.style(at: Int): String {
        val paint = TextPaint().also { it.color = 0 }
        spans(at, at + 1).forEach { it.updateDrawState(paint) }
        val colors = if (scroller().highlight!!.headingColor == LightColors.primary.toArgb()) LightColors else DarkColors
        return listOfNotNull(
            "b".takeIf { paint.isFakeBoldText }, "i".takeIf { paint.textSkewX != 0f }, "s".takeIf { paint.isStrikeThruText },
            "h".takeIf { paint.color == colors.primary.toArgb() }, "m".takeIf { paint.color == colors.mark.toArgb() },
        ).joinToString("")
    }

    private fun style(at: Int) = field { it.style(at) }

    /** All visible styles are what the parser finds in the whole text. */
    private fun check() = field { field ->
        field.viewTreeObserver.dispatchOnPreDraw()
        val text = field.text.toString()
        val view = field.scroller()
        fun at(y: Int) = field.layout.run { getLineStart(getLineForVertical(y - field.totalPaddingTop)) }
        val visible = at(view.scrollY)..at(view.scrollY + view.height)
        val fences = Fences().apply { read(text) }
        var start = 0
        for (line in text.split('\n')) {
            val end = start + line.length
            if (end >= visible.first && start <= visible.last) {
                val expected = Array(line.length) { sortedSetOf<Char>() }
                for (part in syntaxOf(line, fences.before(start)).parts) for (i in part.start until part.end) when (part.syntax) {
                    Syntax.HEADING -> expected[i] += listOf('b', 'h')
                    Syntax.BOLD -> expected[i] += 'b'
                    Syntax.ITALIC -> expected[i] += 'i'
                    Syntax.STRIKE -> expected[i] += 's'
                    Syntax.MARK -> expected[i].apply { remove('h'); add('m') }
                    Syntax.CODE -> {}
                }
                for (i in line.indices) assertEquals(expected[i], field.style(start + i).toSortedSet(), "$i in $line")
            }
            start = end + 1
        }
    }

    private fun keyboard(cursor: Int): InputConnection = field {
        it.requestFocus()
        it.setSelection(cursor)
        it.onCreateInputConnection(EditorInfo())!!
    }

    private fun switch(on: Boolean) {
        runBlocking { settings.update { it.copy(highlight = on) } }
        waitUntil { field { it.scroller().highlight != null } == on }
        frame()
    }

    private fun rows() = field { field ->
        field.layout.run { (0 until lineCount).map { Triple(getLineStart(it), getLineTop(it), getLineBaseline(it)) } }
    }

    /** Where every letter is. */
    private fun places() = field { field -> (0..field.length()).map(field.layout::getPrimaryHorizontal) }

    private val sample = """
        # Heading, AVATAR fi
        Some **bold text**, *slanted text*, ~~struck~~ and ***all of it***, long enough for several lines.	A **tab**	and _one_	more
        - [ ] **Їжак** _Ґудзик_ `code`	x

        ```sh
        # no heading
        ```
        > **1.** a
        12. ---
        *8 col*.	x
        *16*, *columns*.	x
        ---
    """.trimIndent()

    @Test
    fun `no letter gets wider, with any font`() {
        open(sample)
        for (typeface in NoteTypeface.entries) {
            runBlocking { settings.update { it.copy(typeface = typeface, highlight = false) } }
            waitUntil { field { it.scroller().run { look!!.typeface == typeface && highlight == null } } }
            pause(100)
            val (rows, places) = rows() to places()
            assertEquals(0, field { it.spans().size })
            switch(true)
            assertTrue(field { it.spans().size } > 20)
            assertEquals(rows, rows(), "$typeface")
            // In other fonts, a slanted letter may be narrower and the next one wider.
            val allowed = if (typeface.monospaced) 1f else 2f   // pixels; in most fonts, it is below 0.2
            for ((at, place) in places().withIndex()) assertEquals(places[at], place, allowed, "$typeface, $at")
            field {
                val paint = TextPaint(it.paint)
                val letters = (' '..'~').joinToString("") + "ЇжакҐґ€→"
                val widths = FloatArray(letters.length).also { widths -> paint.getTextWidths(letters, widths) }
                paint.isFakeBoldText = true
                assertEquals(widths.toList(), FloatArray(letters.length).also { widths -> paint.getTextWidths(letters, widths) }.toList(), "$typeface")
            }
        }
    }

    @Test
    fun `shows the Markdown and changes nothing`() {
        open(sample)
        check()
        assertEquals("bh", style(0))
        assertEquals("m", style(sample.indexOf("**bold")))
        assertEquals("b", style(sample.indexOf("bold")))
        assertEquals("", style(sample.indexOf("# no")))
        pause(6_000)
        assertEquals(sample, shown)
        assertEquals(sample, saved)
        compose.onNodeWithContentDescription(text(R.string.undo)).assertIsNotEnabled()
        assertFalse(field { it.isFocused })
        assertEquals(0, field { it.scroller().scrollY })
    }

    @Test
    fun `typing, undo and redo change the look`() {
        open("a\n\nb\n")
        val keyboard = keyboard(0)
        for (letter in "# x **y** ") {
            field { keyboard.commitText(letter.toString(), 1) }
            check()
        }
        assertEquals("bh", style(2))
        assertEquals("bh", style(6))
        field { keyboard.commitText("\n", 1) }
        pause(50)
        check()
        assertEquals("", style(shown.indexOf('a')))
        repeat(3) {
            tapIcon(R.string.undo)
            pause(50)
            check()
        }
        tapIcon(R.string.redo)
        pause(50)
        check()
    }

    @Test
    fun `any change, also of blocks, looks as if the note was opened with it`() {
        val random = Random(5)
        val pieces = listOf("```", "\n```\n", "\n", "\n", "**", "_a_", "# ", "- [ ] ", "text ", "> ", "`c`", "~~~\n")
        open(List(300) { pieces.random(random) }.joinToString(""))
        check()
        repeat(150) {
            field {
                if (it.scroller().canScrollVertically(1) && random.nextInt(5) == 0) it.scroller().scrollTo(0, random.nextInt(it.height))
                val start = random.nextInt(it.length() + 1)
                val end = minOf(it.length(), start + random.nextInt(10))
                it.text.replace(start, end, List(random.nextInt(4)) { pieces.random(random) }.joinToString(""))
            }
            pause(20)
            check()
        }
    }

    @Test
    fun `a word that is being typed stays with the keyboard`() {
        open("# a\n\nb")
        val keyboard = keyboard(3)
        for (word in listOf(" *w", " *wo", " *wor", " *word", " *word*")) {
            field { keyboard.setComposingText(word, 1) }
            pause(50)
            field {
                assertEquals(3 to 3 + word.length, BaseInputConnection.getComposingSpanStart(it.text) to BaseInputConnection.getComposingSpanEnd(it.text))
                assertEquals(3 + word.length, it.selectionStart)
            }
        }
        switch(false)
        switch(true)
        field { assertEquals(3, BaseInputConnection.getComposingSpanStart(it.text)) }
        field { keyboard.commitText(" words", 1) }
        assertEquals("# a words\n\nb", shown)
    }

    @Test
    fun `a copied text has no styles`() {
        open("**a** `b` # c\n# d")
        field {
            assertTrue(it.spans().isNotEmpty())
            val clipboard = it.context.getSystemService(ClipboardManager::class.java)
            clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
            it.requestFocus()
            it.setSelection(0, it.length())
            it.onTextContextMenuItem(android.R.id.copy)
            val connection = it.onCreateInputConnection(EditorInfo())!!
            for (text in listOf(
                clipboard.primaryClip!!.getItemAt(0).text,
                it.text.subSequence(0, it.length()),
                connection.getSelectedText(InputConnection.GET_TEXT_WITH_STYLES),
            )) {
                assertEquals("**a** `b` # c\n# d", text.toString())
                assertEquals(0, (text as? Spanned)?.getSpans(0, text.length, CharacterStyle::class.java)?.size ?: 0)
            }
        }
    }

    @Test
    fun `only visible lines are styled, and scrolling moves neither the text nor the cursor`() {
        val text = List(3_000) { "- **line** $it" }.joinToString("\n")
        open(text)
        field {
            it.requestFocus()
            it.setSelection(5)
        }
        pause(500)
        for (y in listOf(300, 2_000, 50_000, 49_000, 90_000, 1_000_000, 0)) {
            val at = field {
                it.scroller().scrollTo(0, y)
                it.scroller().scrollY
            }
            pause(500)
            check()
            assertEquals(at, field { it.scroller().scrollY })
            assertEquals(5, field { it.selectionStart })
            assertTrue(field { it.spans().size } in 1..1_000)
        }
        assertEquals(text, shown)
    }

    @Test
    fun `only Markdown files, also after a rename, and only if the user wants it`() {
        open("# a", "Note.txt")
        assertEquals(null, field { it.scroller().highlight })
        // The app itself keeps the ending of a name, but it can be changed in Drive.
        fun rename(name: String) {
            services.note("n", name, shown, "2026-12-29T14:19:00Z")
            waitFor(name)
            frame()
        }
        rename("Note.md")
        assertEquals("bh", style(2))
        switch(false)
        assertEquals(0, field { it.spans().size })
        field { it.text.insert(3, " **b**") }
        frame()
        assertEquals(0, field { it.spans().size })
        switch(true)
        check()
        pause(1_100)
        waitUntil { saved == "# a **b**" }
        rename("Note.txt")
        assertEquals(0, field { it.spans().size })
        assertEquals("# a **b**", shown)
    }

    @Test
    fun `a sync, a rotation and a return from the formatted view bring the look back`() {
        open("# a")
        services.note("n", "Note.md", "```\n# b\n```\n**c**", "2026-12-29T14:19:00Z")
        waitUntil { shown.startsWith("```") }
        pause(100)
        check()
        assertEquals("b", style(14))
        scenario.recreate()
        show()
        field { }
        pause(100)
        check()
        tapIcon(R.string.read_note)
        tapIcon(R.string.edit_note)
        pause(100)
        check()
        assertEquals("b", style(14))
    }

    // --- backgrounds -------------------------------------------------------------------------------------------------

    private class Recorder(view: NoteEditText) : Canvas(Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)) {
        val bands = ArrayList<Triple<Float, ClosedFloatingPointRange<Float>, Int>>()
        val boxes = ArrayList<Triple<Float, Float, Int>>()

        override fun drawRect(left: Float, top: Float, right: Float, bottom: Float, paint: Paint) {
            bands += Triple(left, top..bottom, paint.color)
        }

        override fun drawRoundRect(left: Float, top: Float, right: Float, bottom: Float, rx: Float, ry: Float, paint: Paint) {
            boxes += Triple(left, right, paint.color)
        }
    }

    private fun drawn(): Recorder = field { field -> field.scroller().let { view -> Recorder(view).also(view::draw) } }

    @Test
    fun `code has a background, and the current line is visible in it`() {
        open("a `b` c\n```\nd\n\n```\n`e")
        val drawn = drawn()
        val (left, rows, color) = drawn.bands.single()
        assertTrue(left > 0)
        assertEquals(4f, (rows.endInclusive - rows.start) / field { it.lineHeight }, 0.2f)
        val box = drawn.boxes.single()
        field {
            assertEquals(it.totalPaddingLeft + it.layout.getPrimaryHorizontal(2), box.first, 1f)
            assertEquals(it.totalPaddingLeft + it.layout.getPrimaryHorizontal(5), box.second, 1f)
        }
        keyboard(13)
        val line = drawn().bands.single { it.first == 0f }
        assertNotEquals(color, line.third)
        keyboard(0)
        assertEquals(color, drawn().bands.single { it.first == 0f }.third)
        switch(false)
        assertEquals(1, drawn().bands.size)
        assertEquals(0, drawn().boxes.size)
    }

    @Test
    @Config(sdk = [36])
    fun `the colours can be read`() {
        fun contrast(a: Color, b: Color): Float {
            val (dark, light) = listOf(a.luminance(), b.luminance()).sorted()
            return (light + 0.05f) / (dark + 0.05f)
        }
        for (colors in listOf<ColorScheme>(LightColors, DarkColors)) for (color in listOf(colors.onSurface, colors.primary, colors.mark)) {
            for (background in listOf(colors.surface, colors.surfaceContainer, colors.surfaceContainerHighest)) {
                assertTrue(contrast(color, background) >= 4.5f, "${contrast(color, background)}")
            }
        }
    }

    @Test
    @Config(sdk = [36])
    fun `the setting is in the list`() {
        RuntimeEnvironment.setQualifiers("+ru")
        start()
        tapIcon(R.string.more_options)
        tap(R.string.settings)
        waitFor("Подсветка Markdown")
    }
}
