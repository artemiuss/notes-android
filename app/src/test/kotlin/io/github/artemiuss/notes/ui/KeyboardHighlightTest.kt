package io.github.artemiuss.notes.ui

import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.EditText
import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.ui.Samples.note
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 36])
class KeyboardHighlightTest : AppTest() {
    private val pieces = listOf("```", "\n", "**", "_a_", "# ", "- [ ] ", "text ", "> ", "`c`", "~~", "*w*", "\t", "https://a.b/c ", "שלום ", "и ")

    private fun open(text: String, name: String = "Note.md") {
        services.note(name, name, text, "2026-12-29T10:00:00Z")
        if (name == "Note.md") start() else tapIcon(R.string.back)
        tap(name)
        field { }
        pause(100)
    }

    /** The same keyboard on the editor and on a plain EditText. */
    private fun fuzz(seed: Int, steps: Int, frames: Boolean): List<String> {
        val random = Random(seed)
        val log = ArrayList<String>()
        val c: InputConnection = field {
            it.requestFocus(); it.setSelection(it.length())
            it.onCreateInputConnection(EditorInfo())!!
        }
        repeat(steps) { step ->
            field { f ->
                val r = random.nextInt(13)
                val word = List(random.nextInt(3)) { pieces.filter { p -> p != "\n" }.random(random) }.joinToString("")
                val a = random.nextInt(f.length() + 1)
                val b = minOf(f.length(), a + random.nextInt(8))
                val n1 = random.nextInt(4); val n2 = random.nextInt(3)
                when (r) {
                    0, 1, 2 -> c.setComposingText(word, 1)
                    3 -> c.commitText(word, 1)
                    4 -> c.setComposingRegion(a, b)
                    5 -> c.finishComposingText()
                    6 -> c.deleteSurroundingText(n1, n2)
                    7 -> { c.beginBatchEdit(); c.setComposingRegion(a, b); c.commitText(word, 1); c.endBatchEdit() }
                    8 -> c.setSelection(a, a)
                    9 -> c.setSelection(a, b)
                    10 -> f.onTextContextMenuItem(android.R.id.undo)
                    11 -> f.onTextContextMenuItem(android.R.id.redo)
                    12 -> c.commitText("\n", 1)
                }
                if (frames) f.viewTreeObserver.dispatchOnPreDraw()
                log += "$step/$r: ${f.text}|${f.selectionStart},${f.selectionEnd}|" +
                    "${BaseInputConnection.getComposingSpanStart(f.text)},${BaseInputConnection.getComposingSpanEnd(f.text)}"
            }
        }
        return log
    }

    private fun run(on: Boolean, name: String): List<String> {
        val all = ArrayList<String>()
        open("# a\n\n- [ ] **b**\n```\nc\n```\n*d* `e`", name)
        runBlocking { settings.update { it.copy(highlight = on) } }
        waitUntil { field { (it.parent as NoteEditText).highlight != null } == on }
        for (seed in 1..6) all += fuzz(seed, 150, true)
        pause(6_000)
        waitUntil { texts()[name] == field { it.text.toString() } }
        return all
    }

    @Test
    fun `the same keyboard gives the same text with and without the highlighting`() {
        runBlocking { settings.update { it.copy(confirmChanges = false) } }
        val with = run(on = true, "Note.md")
        val without = run(on = false, "Second.md")
        for (i in with.indices) assertEquals(without[i], with[i], "step $i")
    }

    @Test
    @Config(sdk = [36])
    fun `a wide table without wrapping does not get slow`() {
        open(List(400) { "| **name** | plain text here | `code` | *it* ".repeat(22) }.joinToString("\n"))
        runBlocking { settings.update { it.copy(wrapLines = false) } }
        waitUntil { field { !(it.parent as NoteEditText).look!!.wrap } }
        pause(300)
        val times = List(8) { i ->
            field { f ->
                val start = System.nanoTime()
                if (i < 4) f.text.insert(5, "a") else (f.parent as NoteEditText).run { scrollTo(0, i * height * 2) }
                f.viewTreeObserver.dispatchOnPreDraw()
                (System.nanoTime() - start) / 1_000_000
            }
        }
        println("wide table: $times ms")
        assertTrue(times.sorted()[5] < 250, "$times ms")
    }
}
