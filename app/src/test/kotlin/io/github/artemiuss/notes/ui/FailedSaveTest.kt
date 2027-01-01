package io.github.artemiuss.notes.ui

import io.github.artemiuss.notes.sync.Deletion
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FailedSaveTest {
    @Test
    fun deletingFromListStopsIfTheEditorCannotSave() = runTest {
        val main = StandardTestDispatcher(testScheduler)
        val s = FakeServices(backgroundScope)
        val editors = Editors(s, main, main)
        val note = s.notes.create("A", "saved".toByteArray())
        val session = editors.open(note.id)
        runCurrent()
        s.storage.diskFull = true
        session.typed("unsaved")
        editors.close(session)
        runCurrent()
        assertEquals(1, editors.stranded.value.size)
        val result = editors.delete(note)
        assertNull(result, "Visible: " + s.notes.list() + ", trash: " + s.notes.saved())
        assertEquals(listOf(note), s.notes.list())
        assertEquals("unsaved", session.text)

        // The next try saves the text, and then it is what goes to the trash.
        s.storage.diskFull = false
        advanceTimeBy(60_000)
        assertEquals("unsaved", s.notes.open(note.id)!!.bytes.decodeToString())
        val deletion = assertIs<Deletion.Done>(editors.delete(s.notes.list().single()))
        assertEquals("unsaved", s.notes.bytes(s.notes.saved().single { it.id == deletion.savedId }.text).decodeToString())
    }
}
