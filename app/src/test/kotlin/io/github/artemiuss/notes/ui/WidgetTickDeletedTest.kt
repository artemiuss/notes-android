package io.github.artemiuss.notes.ui

import io.github.artemiuss.notes.sync.delete
import kotlin.coroutines.CoroutineContext
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WidgetTickDeletedTest {
    private fun TestScope.slowIo() = object : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            backgroundScope.launch {
                delay(100)
                block.run()
            }
        }
    }
    @Test
    fun widgetDoesNotResurrectANoteDeletedDuringTheWrite() = runTest {
        val main = StandardTestDispatcher(testScheduler)
        val s = FakeServices(backgroundScope)
        val text = "- [ ] milk"
        val note = s.notes.create("A", text.toByteArray())
        val session = EditorSession(s, note.id, "A", main, slowIo())
        advanceTimeBy(1000)
        val tap = async { session.tick(note.id, text, 3) }
        advanceTimeBy(50)
        assertEquals("- [x] milk", session.text)
        s.notes.delete(note.id)
        assertEquals(Ticked.CHANGED, tap.await())
        assertTrue(s.notes.list().isEmpty(), "A new note was created: " + s.notes.list())
    }
}
