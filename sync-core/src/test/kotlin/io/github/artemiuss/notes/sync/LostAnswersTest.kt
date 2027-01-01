package io.github.artemiuss.notes.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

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

    /** Drive knows that the folder is in the trash, but its files still look as if they were there. */
    @Test
    fun `no note leaves the phone if the folder itself is in the trash`() {
        val world = TableWorld()
        world.synced("A.md", "one")
        val late = object : Drive by world.drive {
            override fun get(fileId: String) = world.drive.get(fileId)?.let { if (fileId == TABLE_FOLDER) it else it.copy(trashed = false) }
        }
        val engine = SyncEngine(world.notes, late)
        val before = engine.planFolderChange()
        assertEquals(1, before.confirmed.size)
        world.drive.folders[TABLE_FOLDER] = true
        assertEquals(0, engine.planFolderChange().confirmed.size)
        val next = assertNotNull(engine.changeFolder(before, TABLE_ELSEWHERE, keepOthers = true), "the user is asked again")
        assertNull(engine.changeFolder(next, TABLE_ELSEWHERE, keepOthers = true))
        assertEquals(listOf(tableHash("one")), world.notes.list().map { it.text })
    }

    @Test
    fun `the folder goes to the trash while the notes are checked`() {
        val world = TableWorld()
        world.synced("A.md", "one")
        world.synced("B.md", "two")
        var armed = false
        val late = object : Drive by world.drive {
            override fun get(fileId: String): RemoteFile? {
                if (fileId == TABLE_FOLDER) return world.drive.get(fileId)
                val file = world.drive.get(fileId)?.copy(trashed = false)
                if (armed) world.drive.folders[TABLE_FOLDER] = true
                return file
            }
        }
        val engine = SyncEngine(world.notes, late)
        val plan = engine.planFolderChange()
        armed = true
        val next = assertNotNull(engine.changeFolder(plan, TABLE_ELSEWHERE, keepOthers = true), "the user is asked again")
        assertNull(engine.changeFolder(next, TABLE_ELSEWHERE, keepOthers = true))
        assertEquals(setOf(tableHash("one"), tableHash("two")), world.notes.list().map { it.text }.toSet())
    }
}
