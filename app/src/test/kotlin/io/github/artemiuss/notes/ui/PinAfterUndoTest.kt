package io.github.artemiuss.notes.ui

import kotlin.test.assertEquals
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PinAfterUndoTest : AppTest() {
    @Test
    fun `a pinned note is still pinned after its deletion was undone`() {
        val note = services.notes.create("Shopping.md", "milk".encodeToByteArray())
        runBlocking { settings.update { it.copy(pinned = setOf(note.id)) } }
        start()
        waitFor("Shopping.md")
        val model = AppModel(services, settings)
        model.delete(note)
        waitUntil { services.notes.list().isEmpty() }
        model.restore(services.notes.saved().single().id, quiet = true)
        waitUntil { services.notes.list().size == 1 }
        pause(1_000)
        val pinned = runBlocking { settings.settings.first() }.pinned
        assertEquals(listOf("Shopping.md"), services.notes.list().filter { it.id in pinned }.map { it.name })
    }
}
