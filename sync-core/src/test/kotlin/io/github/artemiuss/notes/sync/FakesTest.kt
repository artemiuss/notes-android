package io.github.artemiuss.notes.sync

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A simulation is worth no more than its fakes, so they have tests of their own. */
class FakeDriveTest {
    private val drive = FakeDrive()
    private val folder = drive.addFolder("notes")
    private val client = drive.Client("phone")

    private fun bytes(text: String) = text.encodeToByteArray()

    private fun hash(text: String) = textHash(bytes(text))

    @Test
    fun `a file has its text, revision and parent`() {
        val id = drive.addFile(folder, "a.md", "one")
        val file = client.get(id)!!
        assertEquals(hash("one"), file.text)
        assertEquals(setOf(folder), file.parents)
        assertEquals(client.revisions(id).single().id, file.revisionId)
        assertContentEquals(bytes("one"), client.download(id))
    }

    @Test
    fun `equal names are allowed and other kinds of files have no text`() {
        val ids = setOf(drive.addFile(folder, "a.md", "one"), drive.addFile(folder, "a.md", "two"))
        val doc = drive.addGoogleDoc(folder, "a.md")
        assertEquals(ids + doc, client.list(folder).map { it.id }.toSet())
        assertNull(client.get(doc)!!.text)
        assertEquals(ids, drive.notesIn(folder).map { it.id }.toSet())
    }

    @Test
    fun `a trashed folder lists nothing and its files are trashed, but not explicitly`() {
        val id = drive.addFile(folder, "a.md", "one")
        drive.trash(folder)
        assertEquals(emptyList(), client.list(folder))
        val file = client.get(id)!!
        assertTrue(file.trashed)
        assertFalse(file.explicitlyTrashed)
        drive.untrash(folder)
        assertEquals(1, client.list(folder).size)
    }

    @Test
    fun `a file can be trashed and taken out again by the app`() {
        val id = drive.addFile(folder, "a.md", "one")
        assertTrue(client.setTrashed(id, true).explicitlyTrashed)
        assertEquals(emptyList(), client.list(folder))
        assertFalse(client.setTrashed(id, false).trashed)
        assertEquals(1, client.list(folder).size)
    }

    @Test
    fun `a moved file is found by ID in its new folder`() {
        val id = drive.addFile(folder, "a.md", "one")
        val other = drive.addFolder("other")
        val before = drive.tick
        drive.move(id, other)
        assertEquals(emptyList(), client.list(folder))
        assertEquals(setOf(other), client.get(id)!!.parents)
        drive.move(id, folder)
        assertTrue(drive.item(id)!!.wasRemovedFrom(folder, since = before))
        assertFalse(drive.item(id)!!.wasRemovedFrom(folder, since = drive.tick + 1))
    }

    @Test
    fun `permanent deletion gives 404, also for everything in a folder`() {
        val id = drive.addFile(folder, "a.md", "one")
        val lost = mutableListOf<TextHash>()
        drive.onRevisionLost = { _, revision -> lost += revision.text }
        drive.deletePermanently(folder)
        assertNull(client.get(folder))
        assertNull(client.get(id))
        assertEquals(listOf(hash("one")), lost)
        assertFailsWith<DriveException> { client.update(id, "a.md", bytes("two")) }
        assertFailsWith<DriveException> { client.list(folder) }
    }

    @Test
    fun `a second creation with the same ID changes nothing`() {
        val id = client.newFileId()
        assertNull(client.get(id))
        assertEquals(id, client.create(folder, id, "a.md", bytes("one"))!!.id)
        assertNull(client.create(folder, id, "b.md", bytes("two")))
        assertEquals("one", drive.text(id))
    }

    @Test
    fun `an upload silently replaces what another device saved after the check`() {
        val id = drive.addFile(folder, "a.md", "one")
        val replaced = mutableListOf<TextHash>()
        drive.onOverwrite = { _, _, revision, _ -> replaced += revision.text }
        assertEquals(hash("one"), client.get(id)!!.text)
        client.beforeRequest = { if (it.op == Op.UPDATE) drive.save(id, "two") }
        client.update(id, "a.md", bytes("three"))
        assertEquals("three", drive.text(id))
        assertEquals(listOf(hash("two")), replaced)
        val foreign = client.revisions(id).single { it.text == hash("two") }
        assertContentEquals(bytes("two"), client.downloadRevision(id, foreign.id))
    }

    @Test
    fun `revisions come in no particular order`() {
        val id = drive.addFile(folder, "a.md", "0")
        repeat(5) { drive.save(id, "$it") }
        val orders = List(10) { client.revisions(id).map { it.id } }
        assertTrue(orders.toSet().size > 1)
        assertEquals(1, orders.map { it.toSet() }.toSet().size)
    }

    @Test
    fun `old revisions disappear, the current one stays`() {
        drive.historyLimit = 2
        val id = drive.addFile(folder, "a.md", "one")
        val first = client.get(id)!!.revisionId!!
        drive.save(id, "two")
        drive.save(id, "three")
        assertEquals(setOf(hash("two"), hash("three")), client.revisions(id).map { it.text }.toSet())
        assertFailsWith<DriveException> { client.downloadRevision(id, first) }
        drive.purgeHistory(id)
        assertEquals(listOf(hash("three")), client.revisions(id).map { it.text })
    }

    @Test
    fun `an unreadable revision is listed but cannot be downloaded`() {
        val id = drive.addFile(folder, "a.md", "one")
        drive.save(id, "two")
        drive.makeOldRevisionsUnreadable(id)
        val old = client.revisions(id).single { it.text == hash("one") }
        assertTrue(assertFailsWith<DriveException> { client.downloadRevision(id, old.id) }.onlyThisFile)
        assertContentEquals(bytes("two"), client.download(id))
    }

    @Test
    fun `a request fails before or after its effect`() {
        val id = drive.addFile(folder, "a.md", "one")
        client.fault = { Fault.LOST_REQUEST }
        assertFailsWith<DriveException> { client.update(id, "a.md", bytes("two")) }
        assertEquals("one", drive.text(id))
        client.fault = { Fault.LOST_RESPONSE }
        assertFailsWith<DriveException> { client.update(id, "a.md", bytes("three")) }
        assertEquals("three", drive.text(id))
        client.fault = { Fault.REFUSED }
        assertTrue(assertFailsWith<DriveException> { client.rename(id, "b.md") }.onlyThisFile)
        assertEquals("a.md", drive.item(id)!!.name)
        client.fault = { Fault.SIGN_IN_NEEDED }
        assertTrue(assertFailsWith<DriveException> { client.get(id) }.signInNeeded)
    }

    @Test
    fun `each client counts its own writes and fails on its own`() {
        val other = drive.Client("other")
        val id = drive.addFile(folder, "a.md", "one")
        client.fault = { Fault.LOST_REQUEST }
        assertFailsWith<DriveException> { client.rename(id, "b.md") }
        other.get(id)
        assertEquals(1, client.writes)
        assertEquals(0, other.writes)
        assertEquals(1, other.requests)
    }
}

class FakePhoneTest {
    private val drive = FakeDrive()
    private val clock = Clock()
    private var appDrive: Drive? = null
    private val phone = FakePhone("Pixel", drive, clock) { notes, drive ->
        appDrive = drive
        IdleEngine(notes)
    }

    private fun bytes(text: String) = text.encodeToByteArray()

    @Test
    fun `an exception rolls a transaction back`() {
        val note = phone.notes.create("a.md", bytes("one"))
        val before = phone.stored
        assertFailsWith<IllegalStateException> {
            phone.notes.read {
                removeNote(note.id)
                folderId = "F1"
                log(Event(0, Event.Kind.FAILED))
                error("no")
            }
        }
        assertEquals(before, phone.stored)
    }

    @Test
    fun `only transactions that change something are counted`() {
        val note = phone.notes.create("a.md", bytes("one"))
        val before = phone.changes
        phone.notes.list()
        phone.notes.read { put(note.copy()) }
        assertEquals(before, phone.changes)
        phone.notes.rename(note.id, "b.md")
        assertEquals(before + 1, phone.changes)
    }

    @Test
    fun `a crash hits exactly the chosen step`() {
        // Creating a note takes two durable steps: storing the text and the transaction.
        val expected = mapOf((1 to true) to (0 to 0), (1 to false) to (1 to 0), (2 to true) to (1 to 0), (2 to false) to (1 to 1))
        for ((stop, result) in expected) {
            val phone = FakePhone("Pixel", drive) { notes, _ -> IdleEngine(notes) }
            phone.stopAt(stop.first, before = stop.second)
            assertFailsWith<Crash> { phone.notes.create("a.md", bytes("one")) }
            assertEquals(result, phone.files.size to phone.stored.notes.size, "stopped at $stop")
        }
    }

    @Test
    fun `after a crash the old objects are dead and the new ones see what was stored`() {
        phone.notes.create("a.md", bytes("one"))
        val old = phone.notes
        val oldDrive = appDrive!!
        phone.stopAt(2)
        assertFailsWith<Crash> { phone.notes.create("b.md", bytes("two")) }
        assertFailsWith<Crash> { old.list() }
        assertFailsWith<Crash> { oldDrive.newFileId() }
        phone.restart()
        assertFailsWith<Crash> { old.create("c.md", bytes("three")) }
        assertEquals(setOf("a.md", "b.md"), phone.notes.list().map { it.name }.toSet())
        assertEquals("two", phone.text("b.md"))
        phone.notes.create("c.md", bytes("three"))
        assertEquals(3, phone.notes.list().size)
    }

    @Test
    fun `a crash can come before or after a write to Drive`() {
        val folder = drive.addFolder("notes")
        val id = drive.addFile(folder, "a.md", "one")
        phone.stopAt(1, before = true)
        assertFailsWith<Crash> { appDrive!!.update(id, "a.md", bytes("two")) }
        assertEquals("one", drive.text(id))
        phone.restart()
        phone.stopAt(1, before = false)
        assertFailsWith<Crash> { appDrive!!.update(id, "a.md", bytes("two")) }
        assertEquals("two", drive.text(id))
    }

    @Test
    fun `transactions are not nested and do not wait for the network`() {
        assertFailsWith<IllegalStateException> { phone.notes.read { phone.notes.list() } }
        assertFailsWith<IllegalStateException> { phone.notes.read { appDrive!!.newFileId() } }
        assertEquals(emptyList(), phone.notes.list())
    }

    @Test
    fun `nobody acts between storing a text and the transaction that refers to it`() {
        var moments = 0
        phone.beforeTransaction = { moments++ }
        phone.notes.create("a.md", bytes("one"))
        assertEquals(0, moments)
        phone.notes.list()
        assertEquals(1, moments)
    }

    @Test
    fun `IDs stay unique after a restart, and time moves only on demand`() {
        val first = phone.notes.create("a.md", bytes("one"))
        phone.restart()
        val second = phone.notes.create("b.md", bytes("two"))
        assertNotEquals(first.id, second.id)
        assertEquals(first.editedAt, second.editedAt)
        clock.advance(HOUR)
        assertEquals(second.editedAt + HOUR, phone.notes.create("c.md", bytes("three")).editedAt)
        assertEquals("2026-12-29 15-03", phone.notes.read { phone.notes.environment.timeForName() })
    }
}

class ScenarioGeneratorTest {
    @Test
    fun `scenarios are repeatable and different`() {
        assertEquals(scenario(1), scenario(1))
        assertNotEquals(scenario(1).steps, scenario(2).steps)
    }

    @Test
    fun `shrinking keeps only what is needed`() {
        fun Scenario.fails() =
            steps.any { it is Act && it.kind == Kind.DELETE } && steps.any { it is Run && it.troubles.any { it is Crashed } }
        val whole = generateSequence(1) { it + 1 }.map { scenario(it) }.first { it.fails() && it.steps.size > 30 }
        val short = shrink(whole) { it.fails() }
        assertEquals(2, short.steps.size)
        assertEquals(1, short.steps.filterIsInstance<Run>().single().troubles.size)
    }

    /** Guards against changes that quietly make the runs harmless. */
    @Test
    fun `random runs reach the dangerous situations`() {
        val seen = mutableListOf<String>()
        for (seed in 1..300) {
            try {
                Simulation(scenario(seed), { notes, drive -> LastWriterWins(notes, drive) }) { seen += it }.run()
            } catch (_: Violation) {
            }
        }
        for (expected in listOf("meanwhile", "LOST_RESPONSE", "REFUSED", "was stopped", "unknown to the user", "trashed the folder")) {
            assertTrue(seen.any { expected in it }, "never happened: $expected")
        }
    }
}
