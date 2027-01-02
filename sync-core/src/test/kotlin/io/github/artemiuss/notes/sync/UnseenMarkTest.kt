package io.github.artemiuss.notes.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** What the app says about the Drive file must not make the user miss that there is another version (6.4). */
class UnseenMarkTest {
    private val world = TableWorld()
    private val mark get() = world.note("note-1").mark

    private fun conflict() {
        world.synced("A.md", "one")
        world.edit("note-1", "mine")
        world.drive.edit("file-1", "theirs")
        world.sync()
        assertEquals(Mark.CONFLICT_DRIVE, mark)
    }

    private fun withoutAccess(): TableDrive.File {
        val file = world.drive.files.remove("file-1")!!
        world.sync()
        assertEquals(Mark.NOT_IN_DRIVE, mark)
        return file
    }

    @Test
    fun `a conflict is shown again when the file is back`() {
        conflict()
        val file = withoutAccess()
        world.sync()
        world.drive.files["file-1"] = file
        world.sync()
        assertEquals(Mark.CONFLICT_DRIVE, mark, world.state())
        world.notes.markSeen("note-1")
        world.sync()
        assertNull(mark)
    }

    @Test
    fun `several overwritten versions are shown again when the file is back`() {
        world.synced("A.md", "one")
        world.edit("note-1", "mine")
        world.drive.before(TableCall.UPDATE) {
            world.drive.edit("file-1", "theirs 1")
            world.drive.edit("file-1", "theirs 2")
        }
        world.sync()
        world.drive.clearHooks()
        assertEquals(Mark.RECOVERED, mark)
        val file = withoutAccess()
        world.drive.files["file-1"] = file
        world.sync()
        assertEquals(Mark.RECOVERED, mark, world.state())
    }

    @Test
    fun `looking at the note while the file is unavailable does not settle the conflict`() {
        conflict()
        val file = withoutAccess()
        world.notes.markSeen("note-1")
        world.drive.files["file-1"] = file
        world.sync()
        assertEquals(Mark.CONFLICT_DRIVE, mark)
    }

    @Test
    fun `a conflict is shown again after the note is uploaded again`() {
        conflict()
        withoutAccess()
        world.notes.uploadAgain("note-1")
        assertEquals(Mark.CONFLICT_DRIVE, mark)
    }

    @Test
    fun `a conflict is shown again after a question about removals`() {
        conflict()
        world.change("note-1") { it.withFileMark(Mark.REMOVAL_ASKED) }
        world.sync()   // the file is there, so the question is settled
        assertEquals(Mark.CONFLICT_DRIVE, mark, world.state())

        world.change("note-1") { it.withFileMark(Mark.REMOVAL_ASKED) }
        world.notes.answerRemovals(setOf("note-1"), remove = false)
        assertEquals(Mark.CONFLICT_DRIVE, mark)
    }

    @Test
    fun `a conflict is shown again after the folder is left`() {
        conflict()
        withoutAccess()
        assertNull(world.engine.changeFolder(world.engine.planFolderChange(), null, keepOthers = true))
        assertEquals(Mark.CONFLICT_DRIVE, mark, world.state())
    }

    @Test
    fun `a conflict in the editor does not hide the question about the file`() {
        world.synced("A.md", "one")
        val file = withoutAccess()
        val shown = world.note("note-1").text
        world.edit("note-1", "two")
        world.notes.save("note-1", shown, "three".toByteArray(), "A.md")
        assertEquals(Mark.NOT_IN_DRIVE, mark)
        world.drive.files["file-1"] = file
        world.sync()
        assertEquals(Mark.CONFLICT_DRIVE, mark, world.state())
    }

    @Test
    fun `a file mark after another one keeps what waits behind them`() {
        conflict()
        world.change("note-1") { it.withFileMark(Mark.REMOVAL_ASKED).withFileMark(Mark.REMOVAL_APPROVED).withFileMark(Mark.NOT_IN_DRIVE) }
        assertEquals(Mark.CONFLICT_DRIVE, world.note("note-1").withoutFileMark().mark)
        assertNull(world.note("note-1").withoutFileMark().unseen)
    }
}
