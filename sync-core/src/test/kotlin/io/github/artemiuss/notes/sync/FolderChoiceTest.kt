package io.github.artemiuss.notes.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** What happens to a note that was not in Drive when the question about the folder was asked, but was uploaded since. */
class FolderChoiceTest {
    private val world = TableWorld()

    /** The user wrote a note, opened the screen, and the sync that follows every edit ran while the question was open. */
    private fun planThenSync(): FolderChange {
        world.notes.create("Local.md", "local".toByteArray())
        val plan = world.engine.planFolderChange()
        assertEquals(listOf("Local.md"), plan.others.map { it.name })
        world.sync()
        return plan
    }

    /** "Keep them and upload them to the new folder" */
    @Test
    fun keptNoteStaysAndGoesToTheNewFolder() {
        val plan = planThenSync()
        world.engine.changeFolder(plan, TABLE_ELSEWHERE, keepOthers = true)
        world.settle()
        assertEquals(listOf("Local.md"), world.notes.list().map { it.name }, world.state())
        assertEquals(listOf("Local.md"), world.drive.list(TABLE_ELSEWHERE).map { it.name }, world.state())
    }

    /** Signing out with "Keep them on this phone" */
    @Test
    fun keptNoteStaysOnThePhoneAfterSigningOut() {
        val plan = planThenSync()
        world.engine.changeFolder(plan, null, keepOthers = true)
        assertEquals(listOf("Local.md"), world.notes.list().map { it.name }, world.state())
    }

    /** "Move them to the app trash for 30 days" */
    /** The answer "keep them" to the question about many removed notes arrives while their files are being checked. */
    @Test
    fun noteThatTheUserKeepsDuringTheChangeDoesNotLeaveThePhone() {
        world.synced("A.md", "one")
        world.change("note-1") { it.copy(mark = Mark.REMOVAL_ASKED) }
        val plan = world.engine.planFolderChange()
        world.drive.after(TableCall.GET, "file-1") { world.notes.answerRemovals(setOf("note-1"), remove = false) }
        val next = assertNotNull(world.engine.changeFolder(plan, TABLE_ELSEWHERE, keepOthers = true))
        assertEquals(listOf("A.md"), next.others.map { it.name })
        assertEquals(listOf("A.md"), world.notes.list().map { it.name }, world.state())
    }

    @Test
    fun noteThatShouldGoToTheTrashIsNotUploadedToTheNewFolder() {
        val plan = planThenSync()
        world.engine.changeFolder(plan, TABLE_ELSEWHERE, keepOthers = false)
        world.settle()
        assertEquals(emptyList(), world.drive.list(TABLE_ELSEWHERE).map { it.name }, world.state())
        assertEquals(emptyList(), world.notes.list().map { it.name }, world.state())
    }

    /** The same with a note that was already in Drive: edited, planned, edited again and uploaded. */
    @Test
    fun editedNoteThatShouldGoToTheTrashIsNotUploadedToTheNewFolder() {
        world.synced("A.md", "one")
        world.edit("note-1", "two")
        val plan = world.engine.planFolderChange()
        assertEquals(listOf("A.md"), plan.others.map { it.name })
        world.sync()
        world.drive.edit("file-1", "three")
        world.sync()
        world.engine.changeFolder(plan, TABLE_ELSEWHERE, keepOthers = false)
        world.settle()
        assertEquals(emptyList(), world.drive.list(TABLE_ELSEWHERE).map { it.name }, world.state())
    }
}
