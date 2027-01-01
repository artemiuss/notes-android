package io.github.artemiuss.notes.sync

import io.github.artemiuss.notes.sync.SyncResult.Reason
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** Mistakes that a review or the simulation found in earlier versions of the engine. */
class ReviewFindingsTest {
    private val world = TableWorld()
    private val drive = world.drive
    private val notes = world.notes

    /** The phone's upload overwrites `theirs`, and the response is lost. */
    private fun uploadOverForeignEdit() {
        world.synced("A.md", "one")
        world.edit("note-1", "mine")
        drive.before(TableCall.UPDATE) { drive.edit("file-1", "theirs") }
        drive.after(TableCall.UPDATE) { throw tableLostConnection() }
        stopped(Reason.DRIVE_ERROR)
    }

    private fun stopped(reason: Reason) {
        assertEquals(reason, assertIs<SyncResult.Stopped>(world.engine.run()).reason)
        drive.clearHooks()
    }

    private fun changeFolder() =
        world.engine.changeFolder(world.engine.planFolderChange(), TABLE_ELSEWHERE, keepOthers = true)

    // --- unfinished uploads ------------------------------------------------------------------------------------------

    @Test
    fun `folder change - an overwritten foreign edit is saved first`() {
        uploadOverForeignEdit()
        val next = assertNotNull(changeFolder(), "the user has not seen the other text yet")
        assertNull(world.engine.changeFolder(next, TABLE_ELSEWHERE, keepOthers = true))
        // By now it is known that our own text has arrived in the old folder.
        assertEquals(listOf("A.md"), next.confirmed.map { it.name })
        assertEquals(listOf("A $TABLE_RECOVERED.md"), notes.list().map { it.name })
        assertEquals(setOf("A.md = mine"), world.savedTexts())
        assertEquals(tableHash("theirs"), world.noteNamed("A $TABLE_RECOVERED.md").text)
    }

    @Test
    fun `folder change - refused while an unfinished upload cannot be checked`() {
        uploadOverForeignEdit()
        val before = world.state()
        drive.before(TableCall.REVISIONS) { throw tableLostConnection() }
        assertFailsWith<DriveException> { changeFolder() }
        assertEquals(before, world.state())
        assertEquals(TABLE_FOLDER, world.database.transaction { folderId })
    }

    @Test
    fun `folder change - without access to the old account only after the user agreed`() {
        uploadOverForeignEdit()
        drive.before(TableCall.REVISIONS, always = true) { throw DriveException("401", signInNeeded = true) }
        assertFailsWith<DriveException> { changeFolder() }
        val plan = world.engine.planFolderChange()
        world.engine.changeFolder(plan, TABLE_ELSEWHERE, keepOthers = true, skipCheck = true)
        assertEquals(listOf("note-1 A.md = mine"), world.noteLines())
        assertEquals(1, world.events(Event.Kind.HISTORY_UNAVAILABLE).size)
    }

    @Test
    fun `an overwritten version that is refused once is asked for again`() {
        world.synced("A.md", "one")
        world.edit("note-1", "mine")
        drive.before(TableCall.UPDATE) { drive.edit("file-1", "theirs") }
        drive.before(TableCall.DOWNLOAD_REVISION) { throw tableRefused() }
        assertEquals<SyncResult>(SyncResult.Finished(1), world.engine.run())
        world.settle()
        assertEquals(tableHash("theirs"), world.noteNamed("A $TABLE_RECOVERED.md").text)
    }

    @Test
    fun `an upload that lands on a file trashed in between stays a note`() {
        world.synced("A.md", "one")
        world.edit("note-1", "mine")
        drive.before(TableCall.UPDATE) { drive.trash("file-1") }
        world.settle()
        world.expectSettled(
            notes = listOf("note-1 A.md = mine -> new"),
            drive = listOf("file-1 A.md = mine trashed", "new A.md = mine"),
            writes = listOf("update file-1", "create new"),
        )
    }

    @Test
    fun `an upload that lands on a file moved in between stays a note`() {
        world.synced("A.md", "one")
        world.edit("note-1", "mine")
        drive.before(TableCall.UPDATE) { drive.move("file-1") }
        world.settle()
        assertEquals(listOf("note-1 A.md = mine -> new"), world.noteLines())
    }

    @Test
    fun `an upload that lands on a file replaced in between becomes a conflict copy`() {
        world.synced("A.md", "one")
        world.edit("note-1", "mine")
        drive.before(TableCall.UPDATE) {
            drive.trash("file-1")
            drive.add("A.md", "theirs")
        }
        world.settle()
        assertEquals(tableHash("theirs"), world.noteNamed("A.md").text)
        assertEquals(tableHash("mine"), world.noteNamed("A $TABLE_CONFLICT.md").text)
    }

    @Test
    fun `an upload that never arrived - later saves in Drive are not recovered`() {
        world.synced("A.md", "one")
        world.edit("note-1", "mine")
        drive.before(TableCall.UPDATE) { throw tableLostConnection() }
        stopped(Reason.DRIVE_ERROR)
        listOf("save 1", "save 2", "save 3").forEach { drive.edit("file-1", it) }
        world.settle()
        assertEquals(setOf("A.md", "A $TABLE_CONFLICT.md"), notes.list().map { it.name }.toSet())
        assertEquals(emptySet(), world.savedTexts())
    }

    @Test
    fun `an upload that arrived - many later saves do not flood the folder`() {
        uploadOverForeignEdit()
        listOf("save 1", "save 2", "save 3").forEach { drive.edit("file-1", it) }
        world.settle()
        assertEquals(1, notes.list().size, world.state())
        assertEquals(tableHash("save 3"), world.note("note-1").text)
        assertEquals(Mark.RECOVERED, world.note("note-1").mark)
        assertEquals(
            setOf("A.md = theirs", "A.md = save 1", "A.md = save 2", "A.md = mine"),
            world.savedTexts(),
        )
        assertEquals(listOf("update file-1"), drive.writes.toList())
    }

    // --- deletion ----------------------------------------------------------------------------------------------------

    @Test
    fun `a deleted note does not trash the file that replaced its own`() {
        world.synced("A.md", "one")
        notes.delete("note-1")
        drive.trash("file-1")
        drive.add("A.md", "one", id = "restored")
        world.settle()
        assertEquals(1, notes.list().size, world.state())
        assertEquals(false, drive.files.getValue("restored").trashed)
        assertEquals(emptyList(), drive.writes.toList())
    }

    @Test
    fun `a trash request that hits a file moved in between is undone`() {
        world.synced("A.md", "one")
        notes.delete("note-1")
        drive.before(TableCall.TRASH) { drive.move("file-1") }
        world.settle()
        assertEquals(false, drive.files.getValue("file-1").trashed)
        assertEquals(emptyList(), world.noteLines())
    }

    @Test
    fun `an answer about removals does not cover notes that were not shown`() {
        repeat(6) { world.synced("$it.md", "text $it") }
        drive.files.keys.toList().forEach { drive.trash(it) }
        world.engine.run()
        notes.answerRemovals(setOf("note-1", "note-2"), remove = true)
        world.engine.run()
        assertEquals(setOf("2.md", "3.md", "4.md", "5.md"), notes.list().map { it.name }.toSet())
    }

    // --- problems with one note --------------------------------------------------------------------------------------

    @Test
    fun `a file whose requests always time out does not block the others`() {
        world.synced("A.md", "one")
        world.synced("B.md", "one")
        world.edit("note-1", "mine")
        world.edit("note-2", "mine")
        world.newNote("C.md", "new")
        drive.before(TableCall.UPDATE, "file-1", always = true) { throw tableLostConnection() }
        stopped(Reason.DRIVE_ERROR)
        assertEquals(listOf("file-1 A.md = one", "file-2 B.md = mine", "new C.md = new"), world.driveLines())
    }

    @Test
    fun `a file that Drive refuses to show does not block the others`() {
        world.synced("A.md", "one")
        world.synced("B.md", "one")
        world.edit("note-2", "mine")
        drive.move("file-1")
        drive.before(TableCall.GET, "file-1", always = true) { throw tableRefused() }
        assertEquals<SyncResult>(SyncResult.Finished(1), world.engine.run())
        assertEquals(listOf("note-1 A.md = one -> file-1", "note-2 B.md = mine -> file-2"), world.noteLines())
    }

    @Test
    fun `a refused rename does not block the text`() {
        world.synced("A.md", "one")
        world.edit("note-1", "mine")
        world.rename("note-1", "B.md")
        drive.before(TableCall.RENAME, always = true) { throw tableRefused() }
        assertEquals<SyncResult>(SyncResult.Finished(1), world.engine.run())
        assertEquals(listOf("file-1 A.md = mine"), world.driveLines())
    }

    @Test
    fun `a full phone stops the run without an exception`() {
        drive.add("A.md", "one")
        val full = object : TextStore by world.texts {
            override fun put(hash: TextHash, bytes: ByteArray) = throw IOException("No space left")
        }
        val result = SyncEngine(Notes(world.database, full, world.environment), drive).run()
        assertEquals(Reason.STORAGE_ERROR, assertIs<SyncResult.Stopped>(result).reason)
    }

    @Test
    fun `a damaged text is downloaded again`() {
        world.synced("A.md", "one")
        world.texts.stored[tableHash("one")] = "on".toByteArray()
        assertFailsWith<DamagedTextException> { notes.open("note-1") }
        world.sync()
        assertEquals("one", String(notes.open("note-1")!!.bytes))
    }

    @Test
    fun `a downloaded note shows when the file was changed, not when it was downloaded`() {
        drive.add("A.md", "one")
        val dated = object : Drive by drive {
            override fun list(folderId: String) = drive.list(folderId).map { it.copy(modifiedAt = 12345) }
        }
        SyncEngine(notes, dated).run()
        assertEquals(12345, world.noteNamed("A.md").editedAt)
    }

    // --- names and the editor ----------------------------------------------------------------------------------------

    @Test
    fun `a new note may take the name of a note deleted in the same run`() {
        world.synced("A.md", "one")
        notes.delete("note-1")
        notes.create("A.md", "two".toByteArray())
        world.settle()
        assertEquals(listOf("A.md"), notes.list().map { it.name })
    }

    @Test
    fun `a conflict copy is a note even if the original has another extension`() {
        world.synced("A.md", "one")
        world.edit("note-1", "mine")
        drive.files.getValue("file-1").name = "A.markdown"
        drive.edit("file-1", "theirs")
        world.settle()
        assertEquals(setOf("A.markdown", "A.markdown $TABLE_CONFLICT.md"), notes.list().map { it.name }.toSet())
    }

    @Test
    fun `closing an editor without typing makes no conflict copy`() {
        world.synced("A.md", "one")
        val open = notes.open("note-1")!!
        drive.edit("file-1", "theirs")
        world.sync()
        assertEquals("note-1", notes.save("note-1", open.note.text, open.bytes, open.note.name).id)
        assertEquals(1, notes.list().size)
    }

    @Test
    fun `an unsent edit is still a note after a creation that arrived late and a foreign edit`() {
        val id = world.newNote("A.md", "one")
        drive.before(TableCall.CREATE) { throw tableLostConnection() }
        stopped(Reason.DRIVE_ERROR)
        world.edit(id, "two")
        // The first request arrives, and somebody edits the new file, just before the second request.
        drive.before(TableCall.CREATE) {
            val fileId = (world.note(id).pending as Pending.Create).fileId
            drive.add("A.md", "one", id = fileId)
            drive.edit(fileId, "theirs")
        }
        world.settle()
        assertEquals(setOf(tableHash("theirs"), tableHash("two")), notes.list().map { it.text }.toSet())
    }

    @Test
    fun `a problem that stays is logged once`() {
        drive.add("Big.txt", "x")
        drive.before(TableCall.DOWNLOAD, always = true) { throw DriveException("too large", onlyThisFile = true) }
        repeat(3) { assertEquals<SyncResult>(SyncResult.Finished(1), world.engine.run()) }
        assertEquals(1, world.events(Event.Kind.FAILED).size)
        drive.clearHooks()
        world.sync()
        drive.edit("file-1", "y")
        drive.before(TableCall.DOWNLOAD, always = true) { throw DriveException("too large", onlyThisFile = true) }
        world.engine.run()
        assertEquals(2, world.events(Event.Kind.FAILED).size, "it had worked in the meantime")
    }

    @Test
    fun `a note stays if its file disappeared while the user read the question about the folder`() {
        world.synced("A.md", "one")
        val plan = world.engine.planFolderChange()
        drive.deleteForever("file-1")
        val next = assertNotNull(world.engine.changeFolder(plan, TABLE_ELSEWHERE, keepOthers = true), "the user is asked again")
        assertNull(world.engine.changeFolder(next, TABLE_ELSEWHERE, keepOthers = true))
        assertEquals(listOf(tableHash("one")), notes.list().map { it.text })
    }
}
