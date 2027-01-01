package io.github.artemiuss.notes.ui

import kotlin.coroutines.CoroutineContext
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class UndoDuringSaveTest {
    private fun TestScope.slowIo() = object : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            backgroundScope.launch {
                delay(100)
                block.run()
            }
        }
    }
    @Test
    fun undoDuringAutosaveIsSavedToo() = runTest {
        val main = StandardTestDispatcher(testScheduler)
        val s = FakeServices(backgroundScope)
        val note = s.notes.create("A", "initial".toByteArray())
        val session = EditorSession(s, note.id, "A", main, slowIo())
        advanceTimeBy(1000)
        assertEquals("initial", session.text)
        session.typed("draft")
        advanceTimeBy(1050) // The timer fired 50 ms ago and the write takes 100 ms.
        session.typed("initial")
        advanceTimeBy(30000)
        assertEquals(session.text, s.notes.open(note.id)!!.bytes.decodeToString())
        assertFalse(session.unsaved)
    }
}
