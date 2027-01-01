package io.github.artemiuss.notes.sync

import io.github.artemiuss.notes.sync.SyncResult.Reason
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** "Delete from the phone" must never reach the file, whatever else is recorded in the note's mark. */
class OnlyFromPhoneTest {
    private val world = TableWorld()

    /** An upload that overwrote [foreign] edits and whose answer was lost, then the file became unavailable. */
    private fun unfinishedUploadThenNoAccess(vararg foreign: String): TableDrive.File {
        world.synced("A.md", "one")
        world.edit("note-1", "mine")
        world.drive.before(TableCall.UPDATE) { foreign.forEach { world.drive.edit("file-1", it) } }
        world.drive.after(TableCall.UPDATE) { throw tableLostConnection() }
        assertEquals(Reason.DRIVE_ERROR, assertIs<SyncResult.Stopped>(world.engine.run()).reason)
        world.drive.clearHooks()
        val file = world.drive.files.remove("file-1")!!
        world.engine.run()
        assertEquals(Mark.NOT_IN_DRIVE, world.note("note-1").mark, world.state())
        return file
    }

    @Test
    fun deleteFromPhoneDoesNotTrashTheFileAfterSeveralOverwrittenEdits() {
        val file = unfinishedUploadThenNoAccess("theirs 1", "theirs 2")
        assertIs<Deletion.Done>(world.notes.deleteFromPhone("note-1", world.note("note-1").text))
        world.drive.files["file-1"] = file
        repeat(3) { world.engine.run() }
        assertEquals(false, world.drive.files.getValue("file-1").trashed, world.state())
    }

    /** The control: with one overwritten edit the mark stays, and the file is left alone. */
    @Test
    fun deleteFromPhoneDoesNotTrashTheFileAfterOneOverwrittenEdit() {
        val file = unfinishedUploadThenNoAccess("theirs")
        assertIs<Deletion.Done>(world.notes.deleteFromPhone("note-1", world.note("note-1").text))
        world.drive.files["file-1"] = file
        repeat(3) { world.engine.run() }
        assertEquals(false, world.drive.files.getValue("file-1").trashed, world.state())
    }
}
