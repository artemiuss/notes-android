package io.github.artemiuss.notes.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Section 6.3 of docs/SPEC.md: every cell of the table and every check that comes before it.
 *
 * Unless a test says otherwise, the note is `note-1`, `A.md`, its file is `file-1`, and both had the text `one` when
 * they last agreed. The phone writes `mine`, Drive gets `theirs`.
 */
class DecisionTableTest {
    private val world = TableWorld()
    private val drive = world.drive

    private fun start() {
        world.synced("A.md", "one")
    }

    // --- unchanged on the phone --------------------------------------------------------------------------------------

    @Test
    fun `unchanged and unchanged - nothing`() {
        start()
        world.sync()
        world.expectSettled(notes = listOf("note-1 A.md = one -> file-1"), drive = listOf("file-1 A.md = one"))
    }

    @Test
    fun `unchanged and changed - download`() {
        start()
        drive.edit("file-1", "theirs")
        world.sync()
        world.expectSettled(
            notes = listOf("note-1 A.md = theirs -> file-1"),
            saved = listOf("PREVIOUS_VERSION A.md = one"),
            drive = listOf("file-1 A.md = theirs"),
        )
    }

    @Test
    fun `unchanged and trashed - move to the app trash`() {
        start()
        drive.trash("file-1")
        world.sync()
        world.expectSettled(
            saved = listOf("REMOVED_IN_DRIVE A.md = one"),
            drive = listOf("file-1 A.md = one trashed"),
        )
    }

    @Test
    fun `unchanged and moved - move to the app trash`() {
        start()
        drive.move("file-1")
        world.sync()
        world.expectSettled(
            saved = listOf("REMOVED_IN_DRIVE A.md = one"),
            drive = listOf("file-1 A.md = one in elsewhere"),
        )
    }

    @Test
    fun `a file moved into a trashed folder counts as moved`() {
        start()
        drive.move("file-1")
        drive.folders[TABLE_ELSEWHERE] = true
        world.sync()
        world.expectSettled(
            saved = listOf("REMOVED_IN_DRIVE A.md = one"),
            drive = listOf("file-1 A.md = one in elsewhere"),
        )
    }

    @Test
    fun `unchanged and unavailable - keep and ask`() {
        start()
        drive.deleteForever("file-1")
        world.sync()
        world.expectSettled(notes = listOf("note-1 A.md = one -> file-1 NOT_IN_DRIVE"))
    }

    // --- changed on the phone ----------------------------------------------------------------------------------------

    @Test
    fun `changed and unchanged - upload`() {
        start()
        world.edit("note-1", "mine")
        world.sync()
        world.expectSettled(
            notes = listOf("note-1 A.md = mine -> file-1"),
            drive = listOf("file-1 A.md = mine"),
            writes = listOf("update file-1"),
        )
    }

    @Test
    fun `changed and changed - conflict`() {
        start()
        world.edit("note-1", "mine")
        drive.edit("file-1", "theirs")
        world.settle()
        world.expectSettled(
            notes = listOf(
                "note-1 A.md = theirs -> file-1 CONFLICT_DRIVE",
                "new A $TABLE_CONFLICT.md = mine -> new CONFLICT_PHONE",
            ),
            drive = listOf("file-1 A.md = theirs", "new A $TABLE_CONFLICT.md = mine"),
            writes = listOf("create new"),
        )
    }

    @Test
    fun `changed and trashed - create again`() {
        start()
        world.edit("note-1", "mine")
        drive.trash("file-1")
        world.settle()
        world.expectSettled(
            notes = listOf("note-1 A.md = mine -> new"),
            drive = listOf("file-1 A.md = one trashed", "new A.md = mine"),
            writes = listOf("create new"),
        )
    }

    @Test
    fun `changed and moved - create again and leave the moved file alone`() {
        start()
        world.edit("note-1", "mine")
        drive.move("file-1")
        world.settle()
        world.expectSettled(
            notes = listOf("note-1 A.md = mine -> new"),
            drive = listOf("file-1 A.md = one in elsewhere", "new A.md = mine"),
            writes = listOf("create new"),
        )
    }

    @Test
    fun `changed and unavailable - keep and ask`() {
        start()
        world.edit("note-1", "mine")
        drive.deleteForever("file-1")
        world.sync()
        world.expectSettled(notes = listOf("note-1 A.md = mine -> file-1 (base A.md = one) NOT_IN_DRIVE"))
    }

    // --- deleted on the phone ----------------------------------------------------------------------------------------

    @Test
    fun `deleted and unchanged - move to the Drive trash`() {
        start()
        world.notes.delete("note-1")
        world.sync()
        world.expectSettled(
            saved = listOf("DELETED_ON_PHONE A.md = one"),
            drive = listOf("file-1 A.md = one trashed"),
            writes = listOf("trash file-1"),
        )
    }

    @Test
    fun `deleted and changed - cancel the deletion and download`() {
        start()
        world.notes.delete("note-1")
        drive.edit("file-1", "theirs")
        world.settle()
        world.expectSettled(
            notes = listOf("note-1 A.md = theirs -> file-1"),
            saved = null,
            drive = listOf("file-1 A.md = theirs"),
        )
        assertEquals(setOf("A.md = one"), world.savedTexts())
    }

    @Test
    fun `deleted and trashed - forget`() {
        start()
        world.notes.delete("note-1")
        drive.trash("file-1")
        world.sync()
        world.expectSettled(
            saved = listOf("DELETED_ON_PHONE A.md = one"),
            drive = listOf("file-1 A.md = one trashed"),
        )
    }

    @Test
    fun `deleted and moved - forget`() {
        start()
        world.notes.delete("note-1")
        drive.move("file-1")
        world.sync()
        world.expectSettled(
            saved = listOf("DELETED_ON_PHONE A.md = one"),
            drive = listOf("file-1 A.md = one in elsewhere"),
        )
    }

    @Test
    fun `deleted and unavailable - forget`() {
        start()
        world.notes.delete("note-1")
        drive.deleteForever("file-1")
        world.sync()
        world.expectSettled(saved = listOf("DELETED_ON_PHONE A.md = one"))
    }

    // --- not linked yet ----------------------------------------------------------------------------------------------

    @Test
    fun `new on the phone - create in Drive`() {
        world.newNote("A.md", "mine")
        world.sync()
        world.expectSettled(
            notes = listOf("note-1 A.md = mine -> new"),
            drive = listOf("new A.md = mine"),
            writes = listOf("create new"),
        )
    }

    @Test
    fun `new in Drive - download`() {
        drive.add("A.md", "theirs")
        drive.add("B.txt", "text")
        drive.add("C.MD", "upper case")
        world.sync()
        world.expectSettled(
            notes = listOf("new A.md = theirs -> file-1", "new B.txt = text -> file-2", "new C.MD = upper case -> file-3"),
            drive = listOf("file-1 A.md = theirs", "file-2 B.txt = text", "file-3 C.MD = upper case"),
        )
    }

    @Test
    fun `files that are not notes are skipped`() {
        drive.add("Report.docx", "binary")
        drive.addOther("Google Doc")
        drive.addOther("Subfolder.md")
        world.sync()
        world.expectSettled(
            drive = listOf("file-1 Report.docx = binary", "file-2 Google Doc = ", "file-3 Subfolder.md = "),
        )
    }

    @Test
    fun `new on both sides with the same name and text - link`() {
        world.newNote("A.md", "same")
        drive.add("A.md", "same")
        world.sync()
        world.expectSettled(notes = listOf("note-1 A.md = same -> file-1"), drive = listOf("file-1 A.md = same"))
    }

    @Test
    fun `new on both sides with the same name and different text - the phone note gets a number`() {
        world.newNote("A.md", "mine")
        drive.add("A.md", "theirs")
        world.settle()
        world.expectSettled(
            notes = listOf("note-1 A (2).md = mine -> new", "new A.md = theirs -> file-1"),
            drive = listOf("file-1 A.md = theirs", "new A (2).md = mine"),
            writes = listOf("create new"),
        )
    }

    @Test
    fun `new on both sides with the same text and different names - keep both`() {
        world.newNote("A.md", "same")
        drive.add("B.md", "same")
        world.settle()
        world.expectSettled(
            notes = listOf("note-1 A.md = same -> new", "new B.md = same -> file-1"),
            drive = listOf("file-1 B.md = same", "new A.md = same"),
            writes = listOf("create new"),
        )
    }

    // --- check 1, unfinished creation --------------------------------------------------------------------------------

    private fun creationStarted(text: String, vararg sent: String) {
        val pending = Pending.Create("reserved", "A.md", sent.map(::tableHash))
        world.newNote("A.md", text, pending)
    }

    @Test
    fun `unfinished creation - an existing file is linked`() {
        creationStarted("one", "one")
        drive.add("A.md", "one", id = "reserved")
        world.sync()
        world.expectSettled(notes = listOf("note-1 A.md = one -> reserved"), drive = listOf("reserved A.md = one"))
    }

    @Test
    fun `unfinished creation - 404 means not created yet and the same ID is used`() {
        creationStarted("one", "one")
        world.sync()
        world.expectSettled(
            notes = listOf("note-1 A.md = one -> reserved"),
            drive = listOf("reserved A.md = one"),
            writes = listOf("create reserved"),
        )
    }

    @Test
    fun `unfinished creation - text typed since then is uploaded`() {
        creationStarted("one more", "one")
        drive.add("A.md", "one", id = "reserved")
        world.settle()
        world.expectSettled(
            notes = listOf("note-1 A.md = one more -> reserved"),
            drive = listOf("reserved A.md = one more"),
            writes = listOf("update reserved"),
        )
    }

    @Test
    fun `unfinished creation - the file can hold any text that was sent`() {
        creationStarted("second", "first", "second")
        drive.add("A.md", "first", id = "reserved")
        world.settle()
        world.expectSettled(
            notes = listOf("note-1 A.md = second -> reserved"),
            drive = listOf("reserved A.md = second"),
            writes = listOf("update reserved"),
        )
    }

    @Test
    fun `unfinished creation - a file edited since then is downloaded`() {
        creationStarted("one", "one")
        drive.add("A.md", "one", id = "reserved")
        drive.edit("reserved", "theirs")
        world.settle()
        world.expectSettled(
            notes = listOf("note-1 A.md = theirs -> reserved"),
            saved = listOf("PREVIOUS_VERSION A.md = one"),
            drive = listOf("reserved A.md = theirs"),
        )
    }

    @Test
    fun `unfinished creation - edits on both sides are a conflict`() {
        creationStarted("mine", "one")
        drive.add("A.md", "one", id = "reserved")
        drive.edit("reserved", "theirs")
        world.settle()
        world.expectSettled(
            notes = listOf(
                "note-1 A.md = theirs -> reserved CONFLICT_DRIVE",
                "new A $TABLE_CONFLICT.md = mine -> new CONFLICT_PHONE",
            ),
            drive = listOf("reserved A.md = theirs", "new A $TABLE_CONFLICT.md = mine"),
            writes = listOf("create new"),
        )
    }

    @Test
    fun `unfinished creation - a file trashed since then removes the unchanged note`() {
        creationStarted("one", "one")
        drive.add("A.md", "one", id = "reserved")
        drive.trash("reserved")
        world.settle()
        world.expectSettled(
            saved = listOf("REMOVED_IN_DRIVE A.md = one"),
            drive = listOf("reserved A.md = one trashed"),
        )
    }

    @Test
    fun `unfinished creation - a file trashed since then is created again for a changed note`() {
        creationStarted("mine", "one")
        drive.add("A.md", "one", id = "reserved")
        drive.trash("reserved")
        world.settle()
        world.expectSettled(
            notes = listOf("note-1 A.md = mine -> new"),
            drive = listOf("reserved A.md = one trashed", "new A.md = mine"),
            writes = listOf("create new"),
        )
    }

    @Test
    fun `unfinished creation - a note deleted since then is trashed in Drive`() {
        creationStarted("one", "one")
        drive.add("A.md", "one", id = "reserved")
        world.notes.delete("note-1")
        world.settle()
        world.expectSettled(
            saved = listOf("DELETED_ON_PHONE A.md = one"),
            drive = listOf("reserved A.md = one trashed"),
            writes = listOf("trash reserved"),
        )
    }

    @Test
    fun `unfinished creation - a deleted note that was not created is forgotten`() {
        creationStarted("one", "one")
        world.notes.delete("note-1")
        world.settle()
        world.expectSettled(saved = listOf("DELETED_ON_PHONE A.md = one"))
    }

    // --- check 2, unfinished update ----------------------------------------------------------------------------------

    private fun updateStarted(text: String, vararg sent: String) {
        start()
        world.edit("note-1", text)
        val known = drive.files.getValue("file-1").revisions.map { it.id }.toSet()
        world.change("note-1") { it.copy(pending = Pending.Update(sent.map(::tableHash), known)) }
    }

    @Test
    fun `unfinished update - our own upload becomes the base`() {
        updateStarted("mine", "mine")
        drive.edit("file-1", "mine")
        world.sync()
        world.expectSettled(notes = listOf("note-1 A.md = mine -> file-1"), drive = listOf("file-1 A.md = mine"))
    }

    @Test
    fun `unfinished update - an upload that never arrived is repeated`() {
        updateStarted("mine", "mine")
        world.settle()
        world.expectSettled(
            notes = listOf("note-1 A.md = mine -> file-1"),
            drive = listOf("file-1 A.md = mine"),
            writes = listOf("update file-1"),
        )
    }

    @Test
    fun `unfinished update - text typed since then is uploaded without a conflict`() {
        updateStarted("mine and more", "mine")
        drive.edit("file-1", "mine")
        world.settle()
        world.expectSettled(
            notes = listOf("note-1 A.md = mine and more -> file-1"),
            drive = listOf("file-1 A.md = mine and more"),
            writes = listOf("update file-1"),
        )
    }

    @Test
    fun `unfinished update - the history check runs first and saves a foreign edit`() {
        updateStarted("mine", "mine")
        drive.edit("file-1", "theirs")
        drive.edit("file-1", "mine")
        world.settle()
        world.expectSettled(
            notes = listOf(
                "note-1 A.md = mine -> file-1",
                "new A $TABLE_RECOVERED.md = theirs -> new RECOVERED",
            ),
            drive = listOf("file-1 A.md = mine", "new A $TABLE_RECOVERED.md = theirs"),
            writes = listOf("create new"),
        )
    }

    @Test
    fun `unfinished update - a note deleted since then is trashed in Drive`() {
        updateStarted("mine", "mine")
        drive.edit("file-1", "mine")
        world.notes.delete("note-1")
        world.settle()
        world.expectSettled(
            saved = listOf("DELETED_ON_PHONE A.md = mine"),
            drive = listOf("file-1 A.md = mine trashed"),
            writes = listOf("trash file-1"),
        )
    }

    @Test
    fun `unfinished update - an unavailable file is kept and asked about`() {
        updateStarted("mine", "mine")
        drive.deleteForever("file-1")
        world.sync()
        world.expectSettled(
            notes = listOf("note-1 A.md = mine -> file-1 (base A.md = one) PENDING Update NOT_IN_DRIVE"),
        )
        world.notes.uploadAgain("note-1")
        world.sync()
        world.expectSettled(
            notes = listOf(
                // Hidden: it waits for the old file, because the upload may have overwritten an edit.
                "new A.md = mine -> file-1 (base A.md = one) PENDING Update deleted NOT_IN_DRIVE",
                "note-1 A.md = mine -> new",
            ),
            drive = listOf("new A.md = mine"),
            writes = listOf("create new"),
        )
    }

    // --- check 3, same text ------------------------------------------------------------------------------------------

    @Test
    fun `same text on both sides - only the base changes`() {
        start()
        world.edit("note-1", "same")
        drive.edit("file-1", "same")
        world.sync()
        world.expectSettled(notes = listOf("note-1 A.md = same -> file-1"), drive = listOf("file-1 A.md = same"))
    }

    @Test
    fun `same text - not for a deleted note, whose deletion is cancelled by the change`() {
        start()
        world.edit("note-1", "same")
        world.notes.delete("note-1")
        drive.edit("file-1", "same")
        world.settle()
        world.expectSettled(
            notes = listOf("note-1 A.md = same -> file-1"),
            saved = null,
            drive = listOf("file-1 A.md = same"),
        )
        assertTrue(world.savedTexts().all { it == "A.md = same" }, "${world.savedTexts()}")
    }

    @Test
    fun `same text - not for a trashed file, which is created again`() {
        start()
        world.edit("note-1", "same")
        drive.edit("file-1", "same")
        drive.trash("file-1")
        world.settle()
        world.expectSettled(
            notes = listOf("note-1 A.md = same -> new"),
            drive = listOf("file-1 A.md = same trashed", "new A.md = same"),
            writes = listOf("create new"),
        )
    }

    @Test
    fun `same text - not for a moved file, which is created again`() {
        start()
        world.edit("note-1", "same")
        drive.edit("file-1", "same")
        drive.move("file-1")
        world.settle()
        world.expectSettled(
            notes = listOf("note-1 A.md = same -> new"),
            drive = listOf("file-1 A.md = same in elsewhere", "new A.md = same"),
            writes = listOf("create new"),
        )
    }

    // --- check 4, replaced file --------------------------------------------------------------------------------------

    @Test
    fun `replaced file - the note is linked to the new file and downloaded`() {
        start()
        drive.trash("file-1")
        drive.add("A.md", "theirs")
        world.settle()
        world.expectSettled(
            notes = listOf("note-1 A.md = theirs -> file-2"),
            saved = listOf("PREVIOUS_VERSION A.md = one"),
            drive = listOf("file-1 A.md = one trashed", "file-2 A.md = theirs"),
        )
    }

    @Test
    fun `replaced file - with the same text only the link changes`() {
        start()
        drive.trash("file-1")
        drive.add("A.md", "one")
        world.settle()
        world.expectSettled(
            notes = listOf("note-1 A.md = one -> file-2"),
            drive = listOf("file-1 A.md = one trashed", "file-2 A.md = one"),
        )
    }

    @Test
    fun `replaced file - with an edit on the phone it is a conflict`() {
        start()
        world.edit("note-1", "mine")
        drive.trash("file-1")
        drive.add("A.md", "theirs")
        world.settle()
        world.expectSettled(
            notes = listOf(
                "note-1 A.md = theirs -> file-2 CONFLICT_DRIVE",
                "new A $TABLE_CONFLICT.md = mine -> new CONFLICT_PHONE",
            ),
            drive = listOf("file-1 A.md = one trashed", "file-2 A.md = theirs", "new A $TABLE_CONFLICT.md = mine"),
            writes = listOf("create new"),
        )
    }

    @Test
    fun `replaced file - matched by the name in the base, not the name on the phone`() {
        start()
        world.rename("note-1", "B.md")
        drive.trash("file-1")
        drive.add("A.md", "theirs")
        world.settle()
        world.expectSettled(
            notes = listOf("note-1 B.md = theirs -> file-2"),
            saved = null,
            drive = listOf("file-1 A.md = one trashed", "file-2 B.md = theirs"),
            writes = listOf("rename file-2"),
        )
        assertEquals(listOf("one"), world.notes.saved().map { String(world.notes.bytes(it.text)) })
        assertEquals(listOf(Saved.Kind.PREVIOUS_VERSION), world.notes.saved().map { it.kind })
    }

    @Test
    fun `replaced file - not when only the name on the phone matches`() {
        start()
        world.rename("note-1", "B.md")
        drive.trash("file-1")
        drive.add("B.md", "theirs")
        world.settle()
        world.expectSettled(
            notes = listOf("new B.md = theirs -> file-2"),
            saved = listOf("REMOVED_IN_DRIVE B.md = one"),
            drive = listOf("file-1 A.md = one trashed", "file-2 B.md = theirs"),
        )
    }

    @Test
    fun `replaced file - not when the old file was moved`() {
        start()
        drive.move("file-1")
        drive.add("A.md", "theirs")
        world.settle()
        world.expectSettled(
            notes = listOf("new A.md = theirs -> file-2"),
            saved = listOf("REMOVED_IN_DRIVE A.md = one"),
            drive = listOf("file-1 A.md = one in elsewhere", "file-2 A.md = theirs"),
        )
    }

    @Test
    fun `replaced file - not when the old file was moved into a trashed folder, because that counts as moved`() {
        start()
        drive.move("file-1")
        drive.folders[TABLE_ELSEWHERE] = true
        drive.add("A.md", "theirs")
        world.settle()
        world.expectSettled(
            notes = listOf("new A.md = theirs -> file-2"),
            saved = listOf("REMOVED_IN_DRIVE A.md = one"),
            drive = listOf("file-1 A.md = one in elsewhere", "file-2 A.md = theirs"),
        )
    }

    @Test
    fun `replaced file - never when the old file is unavailable`() {
        start()
        drive.deleteForever("file-1")
        drive.add("A.md", "theirs")
        world.settle()
        world.expectSettled(
            notes = listOf("note-1 A.md = one -> file-1 NOT_IN_DRIVE", "new A.md = theirs -> file-2"),
            drive = listOf("file-2 A.md = theirs"),
        )
    }

    @Test
    fun `replaced file - not when two known notes had that name`() {
        start()
        world.synced("A.md", "other")
        drive.trash("file-1")
        drive.add("A.md", "theirs")
        world.settle()
        world.expectSettled(
            notes = listOf("note-2 A.md = other -> file-2", "new A.md = theirs -> file-3"),
            saved = listOf("REMOVED_IN_DRIVE A.md = one"),
            drive = listOf("file-1 A.md = one trashed", "file-2 A.md = other", "file-3 A.md = theirs"),
        )
    }

    @Test
    fun `replaced file - not when there are two new files with that name`() {
        start()
        drive.trash("file-1")
        drive.add("A.md", "theirs")
        drive.add("A.md", "also theirs")
        world.settle()
        world.expectSettled(
            notes = listOf("new A.md = theirs -> file-2", "new A.md = also theirs -> file-3"),
            saved = listOf("REMOVED_IN_DRIVE A.md = one"),
            drive = listOf("file-1 A.md = one trashed", "file-2 A.md = theirs", "file-3 A.md = also theirs"),
        )
    }

    @Test
    fun `replaced file - not when the new file has another name`() {
        start()
        drive.trash("file-1")
        drive.add("B.md", "theirs")
        world.settle()
        world.expectSettled(
            notes = listOf("new B.md = theirs -> file-2"),
            saved = listOf("REMOVED_IN_DRIVE A.md = one"),
            drive = listOf("file-1 A.md = one trashed", "file-2 B.md = theirs"),
        )
    }
}
