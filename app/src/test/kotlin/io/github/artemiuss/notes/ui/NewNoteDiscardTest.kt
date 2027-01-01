package io.github.artemiuss.notes.ui

import io.github.artemiuss.notes.sync.Deletion
import io.github.artemiuss.notes.sync.SyncEngine
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NewNoteDiscardTest {
    @Test
    fun dontSaveNewNoteAfterDriveChangedIt() = runTest {
        val main = StandardTestDispatcher(testScheduler)
        val s = FakeServices(backgroundScope)
        s.storage.transaction { folderId = InMemoryDrive.FOLDER }
        val drive = InMemoryDrive()
        val engine = SyncEngine(s.notes, drive)
        val session = EditorSession(s, null, "A", main, main)
        session.asks = true
        session.typed("mine")
        advanceTimeBy(1500)
        engine.run()
        runCurrent()
        assertTrue(session.isUnconfirmed)
        drive.write(drive.ids.single(), "from desktop")
        engine.run()
        assertEquals("from desktop", s.notes.open(session.noteId!!)!!.bytes.decodeToString())
        // Answer the dialog before the editor processes the change from the database.
        assertEquals(Deletion.Changed, session.discard()?.deleted, "the user is told that the note was changed")
        engine.run()
        assertEquals(1, drive.ids.size, "Visible: " + s.notes.list() + ", trash: " + s.notes.saved())
    }
}
