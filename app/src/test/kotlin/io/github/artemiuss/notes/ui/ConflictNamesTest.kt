package io.github.artemiuss.notes.ui

import io.github.artemiuss.notes.sync.Environment
import io.github.artemiuss.notes.sync.Mark
import io.github.artemiuss.notes.sync.Note
import io.github.artemiuss.notes.sync.Notes
import io.github.artemiuss.notes.sync.delete
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class ConflictNamesTest {
    private var device = "Pixel 8"
    private var time = "2026-12-29 14-03"
    private val storage = InMemoryStorage()
    private val notes = Notes(storage, storage, object : Environment by storage {
        override val deviceName get() = device
        override fun timeForName() = time
    })

    private fun create(name: String) = notes.create(name, "first".encodeToByteArray())

    /** What an editor does whose note was changed by sync in the meantime. */
    private fun conflict(note: Note): Note {
        val changed = notes.save(note.id, notes.open(note.id)!!.note.text, "Drive ${storage.puts}".encodeToByteArray(), "")
        return notes.save(note.id, "outdated", "phone ${storage.puts}".encodeToByteArray(), "").also {
            assertEquals(changed.id, note.id)
            assertEquals(Mark.CONFLICT_PHONE, it.mark)
        }
    }

    private fun partners(note: Note) = conflictPartners(notes.list(), note).map { it.name }.sorted()

    /** The partner of each is the other one, and nothing else is found. */
    private fun assertPair(original: Note, copy: Note) {
        assertEquals(listOf(original.name), partners(copy))
        assertEquals(listOf(copy.name), partners(original))
    }

    @Test
    fun `the copy finds the original and the original finds the copy`() {
        for (name in listOf("Plan.md", "План (дом).txt", "a (2).md", "Shopping, food.MD", "x (conflict, y).md")) {
            for (own in listOf("Pixel 8", "Anna's phone, old (work)", "A (2)", "(conflict", "X, 2026-01-01 10-00)")) {
                device = own
                val original = create(name)
                val copy = conflict(original)
                assertEquals(ConflictName(original.name, own), conflictName(copy.name))
                assertPair(original, copy)
                notes.delete(copy.id)
                notes.delete(original.id)
            }
        }
    }

    @Test
    fun `an original finds all its copies, also those with a number`() {
        val original = create("Plan.md")
        val copies = List(3) { conflict(original) }
        assertEquals("Plan (conflict, Pixel 8, 2026-12-29 14-03) (3).md", copies.last().name)
        assertEquals(copies.map { it.name }.sorted(), partners(original))
        copies.forEach { assertEquals(listOf("Plan.md"), partners(it)) }
    }

    @Test
    fun `the copy of a copy belongs to that copy`() {
        val original = create("Plan.md")
        val copy = conflict(original)
        time = "2026-12-30 09-00"
        val second = conflict(copy)
        val numbered = conflict(conflict(original).also { assertTrue("(2)" !in it.name) })
        assertEquals(listOf(copy.name), partners(second))
        assertEquals(listOf(original.name, second.name).sorted(), partners(copy))
        assertTrue(second.name !in partners(original))
        assertEquals(1, partners(numbered).size)
        notes.delete(copy.id)
        assertEquals(emptyList(), partners(second), "the first original is not the one it was copied from")
    }

    @Test
    fun `it does not depend on the marks`() {
        val original = create("Plan.md")
        val copy = conflict(original)
        notes.list().forEach { notes.markSeen(it.id) }
        assertTrue(notes.list().all { it.mark == null })
        assertPair(original, copy)
    }

    @Test
    fun `upper and lower case are the same name`() {
        val original = create("Plan.md")
        val copy = conflict(original)
        assertPair(notes.rename(original.id, "PLAN.md")!!, copy)
    }

    @Test
    fun `other notes are never taken for the other version`() {
        val original = create("Plan.md")
        val copy = conflict(original)
        create("Plan.txt")
        create("Plan 2.md")
        create("Plan (2).md")
        create("Plan (recovered, 2026-12-29 14-03).md")
        create("My Plan.md")
        assertPair(original, copy)
        notes.rename(original.id, "Plans.md")
        assertEquals(emptyList(), partners(copy))
        assertEquals(emptyList(), partners(notes.open(original.id)!!.note))
        notes.rename(original.id, "Plan.md")
        assertPair(original, copy)
        notes.delete(original.id)
        assertEquals(emptyList(), partners(copy))
    }

    @Test
    fun `with two notes of the same name, the user gets both`() {
        val original = create("Plan.md")
        val copy = conflict(original)
        storage.transaction { put(original.copy(id = "twin")) }
        assertEquals(listOf("Plan.md", "Plan.md"), partners(copy))
    }

    @Test
    fun `names that only look like a copy`() {
        assertNotNull(conflictName("a (conflict, b, 2026-12-29 14-03).md"))
        for (name in listOf(
            "a.md", "a (conflict).md", "a (conflict, b).md", "a (conflict, 2026-12-29 14-03).md", "a (conflict, b, 2026-12-29).md",
            "a (conflict, b, 2026-12-29 14-03)", "a (conflict, b, 2026-12-29 14-03) x.md", "a (conflict, b, 2026-12-29 14-03).pdf",
        )) assertNull(conflictName(name), name)
    }
}
