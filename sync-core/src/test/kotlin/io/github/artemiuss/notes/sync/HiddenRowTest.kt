package io.github.artemiuss.notes.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the final review of 0.4.3 found about second marks and about rows that wait for an old file. */
class HiddenRowTest {
    private val world = TableWorld()
    private val day = 24 * 3_600_000L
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

    private fun overwrittenAndUnavailable(vararg theirs: String = arrayOf("theirs")): TableDrive.File {
        world.drive.before(TableCall.UPDATE) { theirs.forEach { world.drive.edit("file-1", it) } }
        world.drive.after(TableCall.UPDATE) { throw tableLostConnection() }
        world.engine.run()
        world.drive.clearHooks()
        val file = world.drive.files.remove("file-1")!!
        world.engine.run()
        assertEquals(Mark.NOT_IN_DRIVE, mark, world.state())
        return file
    }

    private fun hiddenRows() = world.database.transaction { notes() }.count { it.deleted }

    /** CompareModel.keep: delete the other version, then markSeen, because the banner "both are kept" is not true any more. */
    @Test
    fun `a conflict that the user settled in the comparison does not come back with the file`() {
        conflict()
        val copy = world.notes.list().single { it.mark == Mark.CONFLICT_PHONE }
        val file = withoutAccess()
        val kept = world.note("note-1")
        assertTrue(world.notes.delete(copy.id, copy.text, kept) is Deletion.Done)
        world.notes.markSeen("note-1")
        world.drive.files["file-1"] = file
        world.settle()
        assertNull(mark, world.state())
    }

    @Test
    fun `a conflict does not take away the mark that points to several overwritten versions`() {
        world.synced("A.md", "one")
        world.edit("note-1", "mine")
        world.drive.before(TableCall.UPDATE) {
            world.drive.edit("file-1", "theirs 1")
            world.drive.edit("file-1", "theirs 2")
        }
        world.sync()
        world.drive.clearHooks()
        assertEquals(Mark.RECOVERED, mark)
        world.edit("note-1", "mine 2")
        world.drive.edit("file-1", "theirs 3")
        world.sync()
        val note = world.note("note-1")
        assertTrue(Mark.RECOVERED in listOf(note.mark, note.unseen), "the mark is ${note.mark}\n${world.state()}")
    }

    @Test
    fun `several overwritten versions found after Upload again are pointed to by a mark`() {
        world.synced("A.md", "one")
        world.edit("note-1", "mine")
        val file = overwrittenAndUnavailable("theirs 1", "theirs 2")
        world.notes.uploadAgain("note-1")
        world.settle()
        world.drive.files["file-1"] = file
        world.settle()
        val marked = world.notes.list().single { it.mark == Mark.RECOVERED }
        val version = world.notes.saved().single { it.kind == Saved.Kind.OVERWRITTEN }
        assertEquals(marked.id, version.noteId, "it is among the versions of the marked note")
        assertEquals(setOf(tableHash("theirs 1"), tableHash("theirs 2")), setOf(marked.text, version.text))
    }

    @Test
    fun `a hidden row whose file answers with an error is given up after 30 days too`() {
        world.synced("A.md", "one")
        world.edit("note-1", "mine")
        overwrittenAndUnavailable()
        world.notes.uploadAgain("note-1")
        world.settle()
        assertEquals(1, hiddenRows())
        world.drive.before(TableCall.GET, "file-1", always = true) { throw tableRefused() }
        assertEquals<SyncResult>(SyncResult.Finished(0), world.engine.run(), "the user cannot do anything about it")
        world.environment.time += 31 * day
        repeat(3) { world.engine.run() }
        val result = world.engine.run()
        assertEquals(0, hiddenRows(), "result $result\n${world.state()}")
    }

    /** The phone was offline for a month with an edit that was not sent. */
    @Test
    fun `the wait after Delete from phone does not depend on when the note was edited`() {
        world.synced("A.md", "one")
        val shown = world.note("note-1").text
        world.notes.save("note-1", shown, "mine".toByteArray(), "A.md")
        world.environment.time += 31 * day
        val file = overwrittenAndUnavailable()
        world.notes.deleteFromPhone("note-1", world.note("note-1").text)
        world.settle()
        world.drive.files["file-1"] = file
        world.settle()
        val texts = world.notes.list().map { it.text } + world.notes.saved().map { it.text }
        assertTrue(tableHash("theirs") in texts, world.state())
    }

    /** After "Upload again" the user sees nothing that waits, but cannot sign out: only a needed sign-in offers to skip the check. */
    @Test
    fun `a hidden row whose file answers with an error does not block signing out`() {
        world.synced("A.md", "one")
        world.edit("note-1", "mine")
        overwrittenAndUnavailable()
        world.notes.uploadAgain("note-1")
        world.settle()
        world.drive.before(TableCall.GET, "file-1", always = true) { throw tableRefused() }
        val plan = world.engine.planFolderChange()
        assertNull(world.engine.changeFolder(plan, null, keepOthers = true))
    }

    /** The user wanted the file in the trash, but not weeks later. */
    @Test
    fun `an ordinary deletion waits as well and then leaves the file alone`() {
        world.synced("A.md", "one")
        world.edit("note-1", "mine")
        world.drive.before(TableCall.UPDATE) { world.drive.edit("file-1", "theirs") }
        world.drive.after(TableCall.UPDATE) { throw tableLostConnection() }
        world.engine.run()
        world.drive.clearHooks()
        world.notes.delete("note-1", world.note("note-1").text)
        val file = world.drive.files.remove("file-1")!!
        world.settle()
        assertEquals(1, hiddenRows())
        world.drive.files["file-1"] = file
        world.settle()
        assertEquals(0, hiddenRows())
        assertEquals(false, file.trashed)
        assertTrue(world.notes.list().any { it.text == tableHash("theirs") }, world.state())
    }
}
