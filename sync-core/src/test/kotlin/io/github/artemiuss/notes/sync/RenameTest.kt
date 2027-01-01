package io.github.artemiuss.notes.sync

import io.github.artemiuss.notes.sync.SyncResult.Reason
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** Names: a lost answer and a refusal. */
class RenameTest {
    private val world = TableWorld()

    private fun renameArrivesButItsAnswerIsLost() {
        world.synced("A.md", "one")
        world.notes.rename("note-1", "B")
        world.drive.after(TableCall.RENAME) { throw tableLostConnection() }
        assertEquals(Reason.DRIVE_ERROR, assertIs<SyncResult.Stopped>(world.engine.run()).reason)
        world.drive.clearHooks()
    }

    @Test
    fun laterNameOfTheUserIsNotReplacedByHisEarlierOne() {
        renameArrivesButItsAnswerIsLost()
        world.notes.rename("note-1", "C")
        world.settle()
        assertEquals(listOf("C.md"), world.notes.list().map { it.name }, world.state())
        assertEquals("C.md", world.drive.files.getValue("file-1").name)
    }

    /** The list of files in Drive may be a little behind the files themselves. */
    @Test
    fun ourOwnNameIsRecognizedAlthoughTheListIsBehind() {
        renameArrivesButItsAnswerIsLost()
        val behind = object : Drive by world.drive {
            override fun list(folderId: String) = world.drive.list(folderId).map { it.copy(name = "A.md") }
        }
        SyncEngine(world.notes, behind).run()
        world.notes.rename("note-1", "C")
        world.settle()
        assertEquals(listOf("C.md"), world.notes.list().map { it.name }, world.state())
    }

    @Test
    fun renameTakenBackByTheUserStaysTakenBack() {
        renameArrivesButItsAnswerIsLost()
        world.notes.rename("note-1", "A")
        world.settle()
        assertEquals(listOf("A.md"), world.notes.list().map { it.name }, world.state())
    }

    @Test
    fun noteDeletedDuringARefusedRenameDoesNotTrashAForeignEdit() {
        world.synced("A.md", "one")
        world.edit("note-1", "mine")
        world.notes.rename("note-1", "B")
        world.drive.edit("file-1", "theirs")
        world.drive.before(TableCall.RENAME) {
            world.notes.delete("note-1")
            throw tableRefused()
        }
        world.engine.run()
        world.drive.clearHooks()
        world.settle()
        assertEquals(false, world.drive.files.getValue("file-1").trashed, world.state())
    }

    @Test
    fun answerDuringARefusedRenameDoesNotEndTheRun() {
        world.synced("A.md", "one")
        world.change("note-1") { it.copy(name = "B.md", mark = Mark.REMOVAL_ASKED) }
        world.drive.before(TableCall.RENAME) {
            world.notes.answerRemovals(setOf("note-1"), remove = false)
            throw tableRefused()
        }
        // The note has left its file, so the refused name does not matter any more.
        assertEquals<SyncResult>(SyncResult.Finished(0), world.engine.run())
        assertEquals(setOf("A.md", "B.md"), world.drive.files.values.map { it.name }.toSet(), world.state())
    }
}
