package io.github.artemiuss.notes.ui

import io.github.artemiuss.notes.sync.Saved
import io.github.artemiuss.notes.sync.textHash
import kotlin.coroutines.CoroutineContext
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WidgetTickTest {
    private fun TestScope.slowIo() = object : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            backgroundScope.launch {
                delay(100)
                block.run()
            }
        }
    }

    /** What a download does: the replaced text is kept, and the note gets the new one. */
    private fun FakeServices.download(noteId: String, text: String) {
        val bytes = text.encodeToByteArray()
        storage.put(textHash(bytes), bytes)
        storage.transaction {
            val note = note(noteId)!!
            put(Saved(storage.newId(), Saved.Kind.PREVIOUS_VERSION, noteId, note.name, note.text, 0))
            put(note.copy(text = textHash(bytes)))
        }
    }

    private fun FakeServices.texts() = notes.list().associate { it.name to notes.bytes(it.text).decodeToString() }

    /** The home screen still shows the text from before the download, and the user taps the last box: that of Tuesday. */
    @Test
    fun `a tap on the last box does not tick the same words under another heading`() = runTest {
        val main = StandardTestDispatcher(testScheduler)
        val s = FakeServices(backgroundScope)
        val seen = "## Monday\n- [ ] Pills\n## Tuesday\n- [ ] Pills"
        val now = "## Tuesday\n- [ ] Pills\n## Wednesday\n- [ ] Pills"
        val note = s.notes.create("Plan.md", seen.encodeToByteArray())
        s.download(note.id, now)
        val answer = Editors(s, main, main).tick(note.id, note.text, seen.lastIndexOf("[ ]") + 1)
        assertEquals(now, s.texts().getValue("Plan.md"), "nobody has tapped the box of Wednesday; the answer was $answer")
    }

    /** The same for the first box: everything above it is the same, because there is nothing above it. */
    @Test
    fun `a tap on the first box does not tick the same words that were added above`() = runTest {
        val main = StandardTestDispatcher(testScheduler)
        val s = FakeServices(backgroundScope)
        val seen = "- [ ] Pills\n(Tuesday)"
        val now = "- [ ] Pills\n(Wednesday)\n- [ ] Pills\n(Tuesday)"
        val note = s.notes.create("Plan.md", seen.encodeToByteArray())
        s.download(note.id, now)
        val answer = Editors(s, main, main).tick(note.id, note.text, seen.indexOf("[ ]") + 1)
        assertEquals(now, s.texts().getValue("Plan.md"), "the answer was $answer")
    }

    /** The sibling of #13: the note is not deleted but gets a new text from Drive while the tick is being written. */
    @Test
    fun `a tick that loses against a download makes no conflict copy`() = runTest {
        val main = StandardTestDispatcher(testScheduler)
        val s = FakeServices(backgroundScope)
        val seen = "- [ ] milk"
        val note = s.notes.create("Shopping.md", seen.encodeToByteArray())
        val session = EditorSession(s, note.id, "Shopping.md", main, slowIo())
        advanceTimeBy(1_000)
        val tap = async { session.tick(note.id, seen, 3) }
        advanceTimeBy(50)
        assertEquals("- [x] milk", session.text)
        s.download(note.id, "- [ ] milk\n- [ ] eggs")
        assertEquals(Ticked.CHANGED, tap.await())
        assertEquals(mapOf("Shopping.md" to "- [ ] milk\n- [ ] eggs"), s.texts())
    }

    /** The widget says "Not saved. Try again.", and a key was typed in the open editor during the write. */
    @Test
    fun `a tick that was reported as not saved is not saved later with what was typed`() = runTest {
        val main = StandardTestDispatcher(testScheduler)
        val s = FakeServices(backgroundScope)
        val seen = "- [ ] milk"
        val note = s.notes.create("Shopping.md", seen.encodeToByteArray())
        val session = EditorSession(s, note.id, "Shopping.md", main, slowIo())
        advanceTimeBy(1_000)
        s.storage.diskFull = true
        val tap = async { session.tick(note.id, seen, 3) }
        advanceTimeBy(50)
        session.typed(session.text + "!")
        assertEquals(Ticked.FAILED, tap.await())
        s.storage.diskFull = false
        advanceTimeBy(120_000)
        assertEquals(mapOf("Shopping.md" to "- [ ] milk!"), s.texts())
    }
}
