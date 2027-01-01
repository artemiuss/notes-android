package io.github.artemiuss.notes.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FolderConsentTest {
    @Test
    fun changedRemoteIsNotCopiedToNewFolderWithoutConsent() {
        val w = TableWorld()
        w.synced("Private.md", "personal")
        w.newNote("Local.md", "local")
        val plan = w.engine.planFolderChange()
        assertEquals("Private.md", plan.confirmed.single().name)
        // The dialog says Private.md will go to the app trash. Only Drive changes while it is open.
        w.drive.edit("file-1", "new personal")
        val before = w.state()
        val next = assertNotNull(w.engine.changeFolder(plan, TABLE_ELSEWHERE, keepOthers = false))
        assertEquals(before, w.state(), "nothing happens before the user has decided again")
        assertEquals(listOf("Local.md", "Private.md"), next.others.map { it.name }.sorted())
        assertNull(w.engine.changeFolder(next, TABLE_ELSEWHERE, keepOthers = false))
        w.sync()
        assertTrue(w.drive.list(TABLE_ELSEWHERE).isEmpty(), w.state())
        assertEquals("new personal", w.drive.files.getValue("file-1").text)
        assertEquals(setOf("Local.md = local", "Private.md = personal"), w.savedTexts().toSet())
    }

    /** There was no choice, because nothing had to leave the phone. */
    @Test
    fun firstFolderTakesNoNoteFromThePhoneWhateverTheCallerPasses() {
        val world = TableWorld()
        world.database.transaction { folderId = null }
        world.newNote("Local.md", "local")
        val plan = world.engine.planFolderChange()
        assertNull(plan.oldFolderId)
        assertNull(world.engine.changeFolder(plan, TABLE_FOLDER, keepOthers = false))
        assertEquals(listOf("Local.md"), world.notes.list().map { it.name }, world.state())
    }
}
