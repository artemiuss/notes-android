package io.github.artemiuss.notes.ui

import io.github.artemiuss.notes.sync.Deletion
import kotlin.coroutines.CoroutineContext
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EditorStateTest {
    /** Every call of the storage begins 100 ms after it was asked for. */
    private fun TestScope.slowIo() = object : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            backgroundScope.launch {
                delay(100)
                block.run()
            }
        }
    }

    /** "Don't save" writes the old text. In that moment, the user takes the change back by hand as well. */
    @Test
    fun undoDuringDontSaveDoesNotLeaveTheEditorSavingForEver() = runTest {
        val main = StandardTestDispatcher(testScheduler)
        val s = FakeServices(backgroundScope)
        val editors = Editors(s, main, slowIo())
        val note = s.notes.create("Note.md", "old".toByteArray())
        val session = editors.open(note.id)
        session.asks = true
        advanceTimeBy(1_000)
        session.typed("old phone")
        advanceTimeBy(5_000)
        assertFalse(session.state.value.unsaved, "saved by itself")
        val answer = async { session.discard() }
        advanceTimeBy(50)
        session.typed("old")   // undo, while the old text is being written
        answer.await()
        advanceTimeBy(60_000)
        assertEquals("old", s.notes.open(note.id)!!.bytes.decodeToString())
        assertFalse(session.unsaved)
        assertFalse(session.state.value.unsaved, "the editor still says that it is saving")
        editors.close(session)
        advanceTimeBy(60_000)
        assertNotEquals(session, editors.open(note.id), "the closed session has not ended")
    }

    /** The user changes the line of a box, and the box is ticked in a widget. "Don't save" promises the text from before. */
    @Test
    fun dontSaveAfterATickGivesBackTheSameBytes() = runTest {
        val main = StandardTestDispatcher(testScheduler)
        val s = FakeServices(backgroundScope)
        val editors = Editors(s, main, main)
        val file = "- [ ] milk\r\n- [ ] eggs\n- [ ] tea"
        val note = s.notes.create("Note.md", file.toByteArray())
        val session = editors.open(note.id)
        session.asks = true
        runCurrent()
        session.typed("- [ ] milk 2 l\n- [ ] eggs\n- [ ] tea")
        assertTrue(session.save())
        val seen = s.notes.open(note.id)!!.note.text
        assertEquals(Ticked.DONE, editors.tick(note.id, seen, 3))
        assertNotNull(session.discard())
        assertEquals("- [ ] milk\n- [ ] eggs\n- [ ] tea", session.text)
        assertEquals(file, s.notes.open(note.id)!!.bytes.decodeToString())
    }

    /** The note goes to the trash and comes back with its ID while its editor is open below another screen. */
    @Test
    fun dontSaveAfterARestoreGivesBackTheDate() = runTest {
        val main = StandardTestDispatcher(testScheduler)
        val s = FakeServices(backgroundScope, now = 1_000_000)
        s.storage.transaction { folderId = InMemoryDrive.FOLDER }
        val engine = io.github.artemiuss.notes.sync.SyncEngine(s.notes, InMemoryDrive())
        val note = s.notes.create("Note.md", "old".toByteArray())
        engine.run()
        val editors = Editors(s, main, main)
        val session = editors.open(note.id)
        session.asks = true
        runCurrent()
        val deleted = assertIs<Deletion.Done>(editors.delete(note))
        runCurrent()
        assertEquals(note.id, s.notes.restore(deleted.savedId)!!.id)
        runCurrent()
        s.storage.now = 2_000_000
        session.typed("old phone")
        assertNotNull(session.discard())
        assertEquals(1_000_000, s.notes.open(note.id)!!.note.editedAt)
    }

    /** A new text has just come from Drive, and the editor is still reading it. */
    @Test
    fun deleteInTheEditorDoesNotTakeATextThatWasNeverShown() = runTest {
        val main = StandardTestDispatcher(testScheduler)
        val s = FakeServices(backgroundScope)
        s.storage.transaction { folderId = InMemoryDrive.FOLDER }
        val drive = InMemoryDrive()
        val engine = io.github.artemiuss.notes.sync.SyncEngine(s.notes, drive)
        val note = s.notes.create("Note.md", "old".toByteArray())
        engine.run()
        val session = EditorSession(s, note.id, "", main, slowIo())
        advanceTimeBy(1_000)
        assertEquals("old", session.text)
        drive.write(drive.ids.single(), "from the computer")
        engine.run()
        assertEquals("old", session.text)
        session.delete()
        engine.run()
        assertEquals(1, drive.ids.size, "the text from the computer is in the Drive trash")
    }
}
