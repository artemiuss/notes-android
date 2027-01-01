package io.github.artemiuss.notes.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/** The limit of three passes, with no download involved: the check right before a write never agrees with the listing. */
class PassLimitTest {
    private val world = TableWorld()

    /** The listing is a little behind: it still shows A.md as it was before an edit on the computer. */
    private val behind = object : Drive by world.drive {
        var old: List<RemoteFile>? = null
        override fun list(folderId: String) = old ?: world.drive.list(folderId)
    }
    private val engine = SyncEngine(world.notes, behind)

    private fun editOnTheComputerThatTheListingDoesNotShowYet() {
        behind.old = world.drive.list(TABLE_FOLDER)
        world.drive.edit("file-1", "theirs")
    }

    @Test
    fun anEditThatWasNotUploadedIsNotReportedAsSynced() {
        world.synced("A.md", "one")
        world.edit("note-1", "mine")
        editOnTheComputerThatTheListingDoesNotShowYet()
        val result = engine.run()
        assertEquals(emptyList(), world.drive.writes.toList(), "Nothing was sent, which is right")
        assertNotEquals<SyncResult>(SyncResult.Finished(0), result, world.state())
    }

    @Test
    fun aDeletionThatWasNotCarriedOutIsNotReportedAsSynced() {
        world.synced("A.md", "one")
        world.notes.delete("note-1")
        editOnTheComputerThatTheListingDoesNotShowYet()
        val result = engine.run()
        assertEquals(emptyList(), world.drive.writes.toList(), "Nothing was sent, which is right")
        assertNotEquals<SyncResult>(SyncResult.Finished(0), result, world.state())
    }
}
