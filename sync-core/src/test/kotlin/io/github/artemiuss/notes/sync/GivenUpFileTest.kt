package io.github.artemiuss.notes.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** An upload has overwritten a foreign edit, its answer was lost, and then the file is unavailable. */
class GivenUpFileTest {
    private val world = TableWorld()
    private val day = 24 * 3_600_000L

    private fun overwrittenAndUnavailable(): TableDrive.File {
        world.synced("A.md", "one")
        world.edit("note-1", "mine")
        world.drive.before(TableCall.UPDATE) { world.drive.edit("file-1", "theirs") }
        world.drive.after(TableCall.UPDATE) { throw tableLostConnection() }
        world.engine.run()
        world.drive.clearHooks()
        val file = world.drive.files.remove("file-1")!!
        world.engine.run()
        assertEquals(Mark.NOT_IN_DRIVE, world.note("note-1").mark, world.state())
        return file
    }

    private fun isTheirsOnThePhone() = (world.notes.list().map { it.text } + world.notes.saved().map { it.text }).contains(tableHash("theirs"))
    private fun hiddenRows() = world.database.transaction { notes() }.count { it.deleted }

    @Test
    fun `the overwritten edit is saved if the access is back when the user answers`() {
        val file = overwrittenAndUnavailable()
        world.notes.uploadAgain("note-1")
        world.drive.files["file-1"] = file
        world.settle()
        assertTrue(isTheirsOnThePhone(), world.state())
        assertEquals(0, hiddenRows())
        assertEquals(false, world.drive.files.getValue("file-1").trashed)
        assertTrue(world.notes.list().any { it.text == tableHash("mine") })
    }

    @Test
    fun `the overwritten edit is saved if the access comes back later`() {
        val file = overwrittenAndUnavailable()
        world.notes.uploadAgain("note-1")
        world.settle()
        assertEquals(1, world.notes.list().size, "the hidden row is not shown")
        assertEquals(1, world.drive.files.size, "and not uploaded")
        world.environment.time += 20 * day
        world.settle()
        world.drive.files["file-1"] = file
        world.settle()
        assertTrue(isTheirsOnThePhone(), world.state())
        assertEquals(0, hiddenRows())
    }

    @Test
    fun `the same for a note that was deleted from the phone`() {
        val file = overwrittenAndUnavailable()
        world.notes.deleteFromPhone("note-1", world.note("note-1").text)
        world.settle()
        world.drive.files["file-1"] = file
        world.settle()
        assertTrue(isTheirsOnThePhone(), world.state())
        assertEquals(false, world.drive.files.getValue("file-1").trashed)
    }

    @Test
    fun `after 30 days the app gives up and says so`() {
        overwrittenAndUnavailable()
        world.notes.uploadAgain("note-1")
        world.settle()
        assertEquals(1, hiddenRows())
        world.environment.time += 31 * day
        world.settle()
        assertEquals(0, hiddenRows(), world.state())
        assertEquals(1, world.events(Event.Kind.HISTORY_UNAVAILABLE).size)
    }

    @Test
    fun `a change of the folder ends the waiting and says so`() {
        overwrittenAndUnavailable()
        world.notes.uploadAgain("note-1")
        world.settle()
        assertNull(world.engine.changeFolder(world.engine.planFolderChange(), null, keepOthers = true))
        assertEquals(0, hiddenRows(), world.state())
        assertEquals(1, world.events(Event.Kind.HISTORY_UNAVAILABLE).size)
    }

    /** Seed 9632712 of the night of 2027-01-02. */
    @Test
    fun `an overwritten edit that is in the file again is saved too, because the file may change`() {
        world.synced("A.md", "one")
        world.edit("note-1", "mine")
        world.drive.before(TableCall.UPDATE) { world.drive.edit("file-1", "theirs") }
        world.drive.after(TableCall.UPDATE) { throw tableLostConnection() }
        world.engine.run()
        world.drive.clearHooks()
        world.drive.edit("file-1", "theirs")
        var first = true
        world.drive.before(TableCall.DOWNLOAD) {
            if (first) world.drive.edit("file-1", "computer")
            first = false
        }
        world.settle()
        assertEquals(listOf(tableHash("computer")), world.notes.list().map { it.text }, "no note of its own")
        assertTrue(isTheirsOnThePhone(), world.state())
    }
}
