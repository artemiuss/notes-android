package io.github.artemiuss.notes.ui

import io.github.artemiuss.notes.MainActivity
import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.RealAppTest
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController

/** MainActivity is exported and has the standard launch mode, so Android can put a second one on top of the first. */
@RunWith(RobolectricTestRunner::class)
class SecondActivityTest : RealAppTest() {
    /** The note is open in [start]ed activity 1, is edited and saved in activity 2 on top of it, which is then closed. */
    private fun editInASecondActivity(): ActivityController<MainActivity> {
        notes { create("Shopping.md", "milk".encodeToByteArray()) }
        val first = start()
        tap("Shopping.md")
        waitForText(first, "milk")
        leave(first)

        val second = start()
        tap("Shopping.md")
        waitForText(second, "milk")
        field(second)!!.append(", and a long text typed in the second one")
        tapIcon(R.string.back)
        tap(text(R.string.save))
        waitUntil { texts() == listOf(EDITED) && field(second) == null }
        close(second)
        comeBack(first)
        pause(3_000)
        return first
    }

    @Test
    fun `the first activity shows what was saved in the second one`() {
        val first = editInASecondActivity()
        assertEquals(EDITED, field(first)!!.text.toString())
    }

    @Test
    fun `a key in the first activity does not throw away what was saved in the second one`() {
        val first = editInASecondActivity()
        field(first)!!.append("!")
        pause(3_000)
        waitUntil { texts().single().endsWith("!") }
        val kept = notes { saved().map { bytes(it.text).decodeToString() } }
        assertEquals("$EDITED!", texts().single(), "the other text is not even kept as a previous version: $kept")
    }

    /** Nothing is typed in the second activity. It is enough that the note was open there. */
    @Test
    fun `a key in the first activity does not replace a later text from Drive`() {
        val note = notes { create("Shopping.md", "milk".encodeToByteArray()) }
        val first = start()
        tap("Shopping.md")
        waitForText(first, "milk")
        leave(first)
        val second = start()
        tap("Shopping.md")
        waitForText(second, "milk")
        tapIcon(R.string.back)
        waitUntil { field(second) == null }
        close(second)
        comeBack(first)
        pause(1_000)

        notes { save(note.id, note.text, "milk, and bread from the computer".encodeToByteArray(), note.name) }
        // The session of the open note takes the new text, as it has to. Only the screen does not get it.
        val session = Editors.of(app).open(note.id)
        waitUntil { session.text == "milk, and bread from the computer" }
        Editors.of(app).close(session)
        field(first)!!.append("!")
        pause(3_000)
        waitUntil { texts().any { it.endsWith("!") } }
        assertTrue(texts().any { "bread from the computer" in it }, "only this is left: ${texts()}")
    }

    /** The reference: with one activity, the same steps keep the text. */
    @Test
    fun `with one activity the text from Drive is shown`() {
        val note = notes { create("Shopping.md", "milk".encodeToByteArray()) }
        val first = start()
        tap("Shopping.md")
        waitForText(first, "milk")
        leave(first)
        comeBack(first)
        notes { save(note.id, note.text, "milk, and bread from the computer".encodeToByteArray(), note.name) }
        val session = Editors.of(app).open(note.id)
        waitUntil { session.text == "milk, and bread from the computer" }
        Editors.of(app).close(session)
        field(first)!!.append("!")
        pause(3_000)
        waitUntil { texts().any { it.endsWith("!") } }
        assertTrue(texts().any { "bread from the computer" in it }, "only this is left: ${texts()}")
    }

    private companion object {
        const val EDITED = "milk, and a long text typed in the second one"
    }
}
