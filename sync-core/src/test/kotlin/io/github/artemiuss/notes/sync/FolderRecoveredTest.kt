package io.github.artemiuss.notes.sync

import io.github.artemiuss.notes.sync.SyncResult.Reason
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** What the check of unfinished requests before a folder change does with texts of other people. */
class FolderRecoveredTest {
    private val world = TableWorld()

    private fun interrupted() {
        assertEquals(Reason.DRIVE_ERROR, assertIs<SyncResult.Stopped>(world.engine.run()).reason)
        world.drive.clearHooks()
    }

    @Test
    fun recoveredTextOfTheOldFolderIsNotUploadedToTheNewOne() {
        world.synced("A.md", "one")
        world.edit("note-1", "mine")
        world.drive.before(TableCall.UPDATE) { world.drive.edit("file-1", "theirs") }
        world.drive.after(TableCall.UPDATE) { throw tableLostConnection() }
        interrupted()
        val plan = world.engine.planFolderChange()
        assertEquals(listOf("A.md"), plan.others.map { it.name })
        // The user does not want to take anything along. The recovered text is new to them.
        val next = assertNotNull(world.engine.changeFolder(plan, TABLE_ELSEWHERE, keepOthers = false))
        assertEquals(listOf("mine"), next.confirmed.map { world.notes.bytes(it.text).decodeToString() })
        assertEquals(listOf("theirs"), next.others.map { world.notes.bytes(it.text).decodeToString() })
        assertNull(world.engine.changeFolder(next, TABLE_ELSEWHERE, keepOthers = false))
        world.settle()
        assertEquals(emptyList(), world.drive.list(TABLE_ELSEWHERE).map { it.name }, world.state())
    }

    @Test
    fun editHitByAnUnfinishedDeletionDoesNotStayInTheDriveTrash() {
        world.synced("A.md", "one")
        world.notes.delete("note-1")
        world.drive.before(TableCall.TRASH) { world.drive.edit("file-1", "theirs") }
        world.drive.after(TableCall.TRASH) { throw tableLostConnection() }
        interrupted()
        // Without a folder change, the next run takes the file out of the trash: an edit beats a deletion.
        world.engine.changeFolder(world.engine.planFolderChange(), TABLE_ELSEWHERE, keepOthers = true)
        world.settle()
        assertEquals(false, world.drive.files.getValue("file-1").trashed, world.state())
    }
}
