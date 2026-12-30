package io.github.artemiuss.notes.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.inputmethod.EditorInfo
import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.ui.Samples.note
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 28, 29, 36])
class EditorDevicesTest : AppTest() {
    private val sample = "# שלום **עולם** https://a.b/c\n- [ ] `קוד` *נטוי* " + "ארוך `code` ".repeat(30) + "\n```\nقائمة\n```\n\n> *a*\t**b**\u200F `x`\n" +
        "word ".repeat(300) + "`z`\n" + (1..80).joinToString("\n") { "$it. **b** _i_ `c` www.a.com" }

    private fun draw() = field { f ->
        f.viewTreeObserver.dispatchOnPreDraw()
        val v = f.parent as NoteEditText
        v.draw(Canvas(Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)))
    }

    private fun walk() {
        services.note("n", "Note.md", sample, "2026-12-29T10:00:00Z")
        start()
        tap("Note.md")
        var expected = sample
        for (wrap in listOf(true, false)) {
            runBlocking { settings.update { it.copy(wrapLines = wrap) } }
            waitUntil { field { (it.parent as NoteEditText).look!!.wrap } == wrap }
            pause(300)
            for (y in listOf(0, 500, 3000, 100000, 0)) { field { (it.parent as NoteEditText).scrollTo(0, y) }; draw() }
            field { it.requestFocus(); it.setSelection(it.length()) }
            draw()
            field { it.onCreateInputConnection(EditorInfo())!!.run { setComposingText("**ש", 1); setComposingText("**ש**", 1); finishComposingText() } }
            draw()
            expected += "**ש**"
            RuntimeEnvironment.setQualifiers(if (wrap) "+night" else "+notnight")
            scenario.recreate(); show(); field { }; pause(300); draw()
            assertEquals(expected, field { it.text.toString() })
            assertEquals(expected.length, field { it.selectionStart })
        }
        field { it.setSelection(0, it.length()); it.onCreateInputConnection(EditorInfo())!!.commitText("", 1) }
        draw()
        tapIcon(R.string.undo); pause(100); draw()
        pause(6_000)
        waitUntil { texts().values.single() == expected }
    }

    @Test fun `an ordinary phone`() = walk()
    @Test fun `Arabic`() { RuntimeEnvironment.setQualifiers("+ar-ldrtl"); walk() }
    @Test fun `Hebrew`() { RuntimeEnvironment.setQualifiers("+iw-ldrtl"); walk() }
    @Test fun `a small phone with a large font`() { RuntimeEnvironment.setQualifiers("+w320dp-h568dp-hdpi"); RuntimeEnvironment.setFontScale(2f); walk() }
    @Test fun `a tablet`() { RuntimeEnvironment.setQualifiers("+w1280dp-h800dp-land-xhdpi"); RuntimeEnvironment.setFontScale(0.85f); walk() }
}
