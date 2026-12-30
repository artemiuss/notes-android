package io.github.artemiuss.notes.sync

import kotlin.test.Test
import kotlin.test.assertEquals

/** Lost answers and problems that stay. Found by the review of 0.3.2. */
class LostAnswersTest {
    private val drive = FakeDrive()
    private val folder = drive.addFolder("notes")
    private val phone = FakePhone("Pixel", drive).also { p -> p.setUp { it.copy(folderId = folder) } }

    private fun sync() = phone.syncer.run()
    private fun save(id: String, text: String) {
        val n = phone.stored.notes.getValue(id)
        phone.notes.save(id, n.text, text.encodeToByteArray(), n.name)
    }

    /** First request is lost, the second arrives but its answer is lost, the computer edits, the phone goes back to A. */
    @Test
    fun `back to the first text of an unfinished creation`() {
        val note = phone.notes.create("N.md", "A".encodeToByteArray())
        phone.client.fault = { r -> Fault.LOST_REQUEST.takeIf { r.op == Op.CREATE } }
        sync()
        save(note.id, "AB")
        phone.client.fault = { r -> Fault.LOST_RESPONSE.takeIf { r.op == Op.CREATE } }
        sync()
        phone.client.fault = { null }
        val file = drive.notesIn(folder).single()
        assertEquals("AB", drive.text(file.id))
        drive.save(file.id, "AB computer")
        save(note.id, "A")
        sync()
        sync()
        val texts = phone.stored.visible.map { phone.files.getValue(it.text).decodeToString() }.toSet()
        assertEquals(setOf("A", "AB computer"), texts)
    }

    /** The same problem in every run, while the run as a whole ends with an error. */
    @Test
    fun `the log of a run that stops`() {
        drive.addFile(folder, "bad.md", "x")
        repeat(5) {
            phone.client.beforeRequest = { r -> if (r.op == Op.DOWNLOAD) throw DriveException("500") }
            sync()
        }
        assertEquals(1, phone.stored.log.count { it.kind == Event.Kind.FAILED })
    }

    @Test
    fun `the log of a file that is refused when it is looked up`() {
        val id = drive.addFile(folder, "bad.md", "x")
        sync()
        drive.move(id, drive.addFolder("other"))
        repeat(5) {
            phone.client.beforeRequest = { r -> if (r.op == Op.GET && r.fileId == id) throw DriveException("403", onlyThisFile = true) }
            sync()
        }
        assertEquals(1, phone.stored.log.count { it.kind == Event.Kind.FAILED })
    }
}
