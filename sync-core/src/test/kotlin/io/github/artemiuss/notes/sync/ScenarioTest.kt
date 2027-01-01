package io.github.artemiuss.notes.sync

import io.github.artemiuss.notes.sync.SyncResult.Reason
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The named scenarios of section 9 of docs/SPEC.md and the rules of 6.1, 6.2, 6.4, 6.5, 6.6, 6.7 and 6.8. */
class NamedScenarioTest {
    private val world = TableWorld()
    private val drive = world.drive
    private val notes = world.notes

    /** `note-1`, `A.md` and `file-1` with the text `one`. */
    private fun start() {
        world.synced("A.md", "one")
    }

    private fun save(noteId: String, text: String): Note {
        val open = assertNotNull(notes.open(noteId))
        return notes.save(noteId, open.note.text, text.toByteArray(), open.note.name)
    }

    /** The run stopped because of the connection, not because the folder or sign-in is wrong. */
    private fun runIsInterrupted() {
        val result = world.engine.run()
        assertEquals(Reason.DRIVE_ERROR, assertIs<SyncResult.Stopped>(result).reason)
        drive.clearHooks()
    }

    // --- deletion over an unsent edit --------------------------------------------------------------------------------

    @Test
    fun `deletion over an unsent edit - the edit stays in the app trash`() {
        start()
        save("note-1", "mine")
        notes.delete("note-1")
        world.sync()
        world.expectSettled(
            saved = listOf("DELETED_ON_PHONE A.md = mine"),
            drive = listOf("file-1 A.md = one trashed"),
            writes = listOf("trash file-1"),
        )
    }

    @Test
    fun `deletion over an unsent edit - the edit stays in the app trash when Drive cancels the deletion`() {
        start()
        save("note-1", "mine")
        notes.delete("note-1")
        drive.edit("file-1", "theirs")
        world.settle()
        world.expectSettled(
            notes = listOf("note-1 A.md = theirs -> file-1"),
            saved = null,
            drive = listOf("file-1 A.md = theirs"),
        )
        assertEquals(setOf("A.md = mine"), world.savedTexts())
    }

    // --- lost response to a creation ---------------------------------------------------------------------------------

    @Test
    fun `lost response to a creation - no second file`() {
        world.newNote("A.md", "one")
        drive.after(TableCall.CREATE) { throw tableLostConnection() }
        runIsInterrupted()
        world.settle()
        world.expectSettled(
            notes = listOf("note-1 A.md = one -> new"),
            drive = listOf("new A.md = one"),
            writes = listOf("create new"),
        )
    }

    @Test
    fun `lost response to a creation - text typed since then is uploaded to the same file`() {
        world.newNote("A.md", "one")
        drive.after(TableCall.CREATE) { throw tableLostConnection() }
        runIsInterrupted()
        save("note-1", "one more")
        world.settle()
        world.expectSettled(
            notes = listOf("note-1 A.md = one more -> new"),
            drive = listOf("new A.md = one more"),
            writes = listOf("create new", "update new"),
        )
    }

    @Test
    fun `a creation that never arrived is repeated with the same ID`() {
        world.newNote("A.md", "one")
        drive.before(TableCall.CREATE) { throw tableLostConnection() }
        runIsInterrupted()
        val chosen = assertIs<Pending.Create>(world.note("note-1").pending).fileId
        world.settle()
        world.expectSettled(
            notes = listOf("note-1 A.md = one -> new"),
            drive = listOf("new A.md = one"),
            writes = listOf("create new"),
        )
        assertEquals(setOf(chosen), drive.files.keys)
    }

    @Test
    fun `409 for a creation - the existing file is compared and linked`() {
        world.newNote("A.md", "one", Pending.Create("reserved", "A.md", listOf(tableHash("one"))))
        drive.before(TableCall.CREATE) { drive.add("A.md", "one", id = "reserved") }
        world.settle()
        world.expectSettled(notes = listOf("note-1 A.md = one -> reserved"), drive = listOf("reserved A.md = one"))
    }

    @Test
    fun `409 for a creation - another text in the file is a change in Drive`() {
        world.newNote("A.md", "one", Pending.Create("reserved", "A.md", listOf(tableHash("one"))))
        drive.before(TableCall.CREATE) {
            drive.add("A.md", "one", id = "reserved")
            drive.edit("reserved", "theirs")
        }
        world.settle()
        world.expectSettled(
            notes = listOf("note-1 A.md = theirs -> reserved"),
            saved = listOf("PREVIOUS_VERSION A.md = one"),
            drive = listOf("reserved A.md = theirs"),
        )
    }

    // --- lost response to an update ----------------------------------------------------------------------------------

    @Test
    fun `lost response to an update - it is not sent again`() {
        start()
        world.edit("note-1", "mine")
        drive.after(TableCall.UPDATE) { throw tableLostConnection() }
        runIsInterrupted()
        world.settle()
        world.expectSettled(
            notes = listOf("note-1 A.md = mine -> file-1"),
            drive = listOf("file-1 A.md = mine"),
            writes = listOf("update file-1"),
        )
    }

    @Test
    fun `lost response to an update - text typed since then is not a conflict`() {
        start()
        world.edit("note-1", "mine")
        drive.after(TableCall.UPDATE) { throw tableLostConnection() }
        runIsInterrupted()
        save("note-1", "mine and more")
        world.settle()
        world.expectSettled(
            notes = listOf("note-1 A.md = mine and more -> file-1"),
            drive = listOf("file-1 A.md = mine and more"),
            writes = listOf("update file-1", "update file-1"),
        )
    }

    @Test
    fun `lost response to an update - an overwritten foreign edit is still saved`() {
        start()
        world.edit("note-1", "mine")
        drive.before(TableCall.UPDATE) { drive.edit("file-1", "theirs") }
        drive.after(TableCall.UPDATE) { throw tableLostConnection() }
        runIsInterrupted()
        world.settle()
        world.expectSettled(
            notes = listOf("note-1 A.md = mine -> file-1", "new A $TABLE_RECOVERED.md = theirs -> new RECOVERED"),
            drive = listOf("file-1 A.md = mine", "new A $TABLE_RECOVERED.md = theirs"),
            writes = listOf("create new", "update file-1"),
        )
    }

    @Test
    fun `lost response to an update - a later edit in Drive does not lose the phone text`() {
        start()
        world.edit("note-1", "mine")
        drive.after(TableCall.UPDATE) { throw tableLostConnection() }
        runIsInterrupted()
        drive.edit("file-1", "theirs")
        world.settle()
        // The specification does not say whether this is a download or a conflict, so only the outcome is checked.
        assertEquals("theirs", drive.files.getValue("file-1").text)
        assertEquals(tableHash("theirs"), world.note("note-1").text)
        val kept = notes.list().map { it.text } + notes.saved().map { it.text }
        assertTrue(tableHash("mine") in kept, world.state())
        assertEquals(1, drive.writes.count { it.startsWith("update") })
    }

    // --- folder and listing ------------------------------------------------------------------------------------------

    /** Every kind of work is waiting, so a decision made by mistake would show. */
    private fun startWithWork() {
        world.synced("Upload.md", "one")
        world.synced("Download.md", "one")
        world.synced("Trash.md", "one")
        world.synced("Gone.md", "one")
        world.newNote("New.md", "one")
        drive.add("From Drive.md", "one")
        world.edit("note-1", "mine")
        drive.edit("file-2", "theirs")
        notes.delete("note-3")
        drive.trash("file-4")
    }

    @Test
    fun `folder trashed during a run - nothing is changed`() {
        startWithWork()
        drive.after(TableCall.LIST) { drive.folders[TABLE_FOLDER] = true }
        world.expectStoppedWithoutChanges(Reason.FOLDER_UNAVAILABLE)
    }

    @Test
    fun `folder deleted during a run - nothing is changed`() {
        start()
        world.newNote("New.md", "one")
        drive.after(TableCall.LIST) { drive.deleteFolderForever() }
        val before = world.noteLines()
        val result = world.engine.run()
        drive.checkHooks()
        assertEquals(Reason.FOLDER_UNAVAILABLE, assertIs<SyncResult.Stopped>(result).reason)
        assertEquals(before, world.noteLines())
        world.expect(notes = before)
    }

    @Test
    fun `folder in the trash before the run - nothing is changed`() {
        startWithWork()
        drive.folders[TABLE_FOLDER] = true
        world.expectStoppedWithoutChanges(Reason.FOLDER_UNAVAILABLE)
    }

    @Test
    fun `folder in the trash with its parent - nothing is changed`() {
        startWithWork()
        drive.folderParentTrashed = true
        world.expectStoppedWithoutChanges(Reason.FOLDER_UNAVAILABLE)
    }

    @Test
    fun `folder trashed and restored during a run - files trashed with it stop the run`() {
        startWithWork()
        drive.before(TableCall.LIST) { drive.folders[TABLE_FOLDER] = true }
        // The first request for the folder is the check before the listing, the second one is the check after it.
        drive.before(TableCall.GET, TABLE_FOLDER, skip = 1) { drive.folders[TABLE_FOLDER] = false }
        val before = world.noteLines()
        val result = world.engine.run()
        drive.checkHooks()
        assertEquals(Reason.FOLDER_UNAVAILABLE, (result as? SyncResult.Stopped)?.reason, "Result: $result")
        assertEquals(before, world.noteLines())
        assertEquals(emptyList(), drive.writes.toList())
    }

    @Test
    fun `no folder selected - nothing is changed`() {
        startWithWork()
        world.database.transaction { folderId = null }
        world.expectStoppedWithoutChanges(Reason.NO_FOLDER)
    }

    @Test
    fun `incomplete listing - no decisions`() {
        startWithWork()
        drive.after(TableCall.LIST) { throw DriveException("incompleteSearch") }
        world.expectStoppedWithoutChanges(Reason.DRIVE_ERROR)
    }

    @Test
    fun `an error for a missing file is not a state`() {
        startWithWork()
        drive.before(TableCall.GET, "file-4") { throw DriveException("503") }
        world.expectStoppedWithoutChanges(Reason.DRIVE_ERROR)
    }

    @Test
    fun `sign-in needed - nothing is changed and the user is told`() {
        startWithWork()
        drive.before(TableCall.LIST) { throw DriveException("401", signInNeeded = true) }
        world.expectStoppedWithoutChanges(Reason.SIGN_IN_NEEDED)
    }

    @Test
    fun `cancelled run - nothing is changed`() {
        startWithWork()
        val before = world.state()
        val result = world.engine.run { true }
        assertEquals(Reason.CANCELLED, assertIs<SyncResult.Stopped>(result).reason)
        assertEquals(before, world.state())
    }

    @Test
    fun `only one run at a time`() {
        start()
        var second: SyncResult? = null
        drive.before(TableCall.LIST) { thread { second = world.engine.run() }.join(10_000) }
        world.sync()
        assertEquals(Reason.ALREADY_RUNNING, assertIs<SyncResult.Stopped>(second).reason)
        world.expectSettled(notes = listOf("note-1 A.md = one -> file-1"), drive = listOf("file-1 A.md = one"))
    }

    @Test
    fun `all kinds of work in one run, and a second run writes nothing`() {
        startWithWork()
        world.settle()
        world.expectSettled(
            notes = listOf(
                "note-1 Upload.md = mine -> file-1",
                "note-2 Download.md = theirs -> file-2",
                "note-5 New.md = one -> new",
                "new From Drive.md = one -> file-5",
            ),
            saved = listOf(
                "PREVIOUS_VERSION Download.md = one",
                "DELETED_ON_PHONE Trash.md = one",
                "REMOVED_IN_DRIVE Gone.md = one",
            ),
            drive = listOf(
                "file-1 Upload.md = mine",
                "file-2 Download.md = theirs",
                "file-3 Trash.md = one trashed",
                "file-4 Gone.md = one trashed",
                "file-5 From Drive.md = one",
                "new New.md = one",
            ),
            writes = listOf("create new", "trash file-3", "update file-1"),
        )
    }

    @Test
    fun `dates take no part in decisions`() {
        world.synced("A.md", "one")
        world.synced("B.md", "one")
        world.edit("note-1", "mine")
        drive.edit("file-2", "theirs")
        world.change("note-1") { it.copy(editedAt = 0) }
        world.change("note-2") { it.copy(editedAt = Long.MAX_VALUE) }
        world.sync()
        world.expectSettled(
            notes = listOf("note-1 A.md = mine -> file-1", "note-2 B.md = theirs -> file-2"),
            saved = listOf("PREVIOUS_VERSION B.md = one"),
            drive = listOf("file-1 A.md = mine", "file-2 B.md = theirs"),
            writes = listOf("update file-1"),
        )
    }

    // --- restore from the trash --------------------------------------------------------------------------------------

    @Test
    fun `restore before the deletion was sent - the same note and file`() {
        start()
        notes.delete("note-1")
        notes.restore(notes.saved().single().id)
        world.sync()
        world.expectSettled(notes = listOf("note-1 A.md = one -> file-1"), drive = listOf("file-1 A.md = one"))
    }

    @Test
    fun `restore before the deletion was sent - an unsent edit is uploaded`() {
        start()
        save("note-1", "mine")
        notes.delete("note-1")
        notes.restore(notes.saved().single().id)
        world.sync()
        world.expectSettled(
            notes = listOf("note-1 A.md = mine -> file-1"),
            drive = listOf("file-1 A.md = mine"),
            writes = listOf("update file-1"),
        )
    }

    @Test
    fun `restore after the deletion was sent - a new note and a new file`() {
        start()
        notes.delete("note-1")
        world.sync()
        notes.restore(notes.saved().single().id)
        world.expect(
            notes = listOf("new A.md = one"),
            drive = listOf("file-1 A.md = one trashed"),
            writes = listOf("trash file-1"),
        )
        world.settle()
        world.expectSettled(
            notes = listOf("new A.md = one -> new"),
            drive = listOf("file-1 A.md = one trashed", "new A.md = one"),
            writes = listOf("create new", "trash file-1"),
        )
    }

    @Test
    fun `restore after a deletion whose response was lost - a new note and a new file`() {
        start()
        notes.delete("note-1")
        drive.after(TableCall.TRASH) { throw tableLostConnection() }
        runIsInterrupted()
        notes.restore(notes.saved().single().id)
        world.settle()
        world.expectSettled(
            notes = listOf("new A.md = one -> new"),
            drive = listOf("file-1 A.md = one trashed", "new A.md = one"),
            writes = listOf("create new", "trash file-1"),
        )
    }

    @Test
    fun `restore a note that was removed because of Drive - a new note and a new file`() {
        start()
        drive.trash("file-1")
        world.sync()
        notes.restore(notes.saved().single().id)
        world.settle()
        world.expectSettled(
            notes = listOf("new A.md = one -> new"),
            drive = listOf("file-1 A.md = one trashed", "new A.md = one"),
            writes = listOf("create new"),
        )
    }

    // --- replaced file -----------------------------------------------------------------------------------------------

    @Test
    fun `replaced file - a run between the deletion and the new file loses nothing`() {
        start()
        drive.trash("file-1")
        world.sync()
        drive.add("A.md", "theirs")
        world.sync()
        world.expectSettled(
            notes = listOf("new A.md = theirs -> file-2"),
            saved = listOf("REMOVED_IN_DRIVE A.md = one"),
            drive = listOf("file-1 A.md = one trashed", "file-2 A.md = theirs"),
        )
    }

    @Test
    fun `five replaced files are not removals and need no question`() {
        val names = (1..5).map { "$it.md" }
        names.forEachIndexed { index, name ->
            world.synced(name, "one")
            drive.trash("file-${index * 2 + 1}")
            drive.add(name, "theirs")
        }
        world.settle()
        world.expectSettled(
            notes = names.mapIndexed { index, name -> "note-${index + 1} $name = theirs -> file-${index * 2 + 2}" },
            saved = names.map { "PREVIOUS_VERSION $it = one" },
            drive = names.flatMapIndexed { index, name ->
                listOf("file-${index * 2 + 1} $name = one trashed", "file-${index * 2 + 2} $name = theirs")
            },
        )
    }

    // --- equal names -------------------------------------------------------------------------------------------------

    @Test
    fun `equal names in Drive - both notes are shown and kept apart`() {
        drive.add("A.md", "first")
        drive.add("A.md", "second")
        world.sync()
        world.expectSettled(
            notes = listOf("new A.md = first -> file-1", "new A.md = second -> file-2"),
            drive = listOf("file-1 A.md = first", "file-2 A.md = second"),
        )
        world.edit(notes.list().single { it.link?.fileId == "file-2" }.id, "mine")
        world.sync()
        world.expectSettled(
            notes = listOf("new A.md = first -> file-1", "new A.md = mine -> file-2"),
            drive = listOf("file-1 A.md = first", "file-2 A.md = mine"),
            writes = listOf("update file-2"),
        )
    }

    // --- open editor -------------------------------------------------------------------------------------------------

    @Test
    fun `editor open while its note changes - the text is saved as a conflict copy`() {
        start()
        val open = assertNotNull(notes.open("note-1"))
        drive.edit("file-1", "theirs")
        world.sync()
        val copy = notes.save("note-1", open.note.text, "mine".toByteArray(), "A.md")
        assertEquals("A $TABLE_CONFLICT.md", copy.name)
        // The editor continues in the copy.
        val continued = notes.save(copy.id, copy.text, "mine and more".toByteArray(), copy.name)
        assertEquals(copy.id, continued.id)
        world.settle()
        world.expectSettled(
            notes = listOf(
                "note-1 A.md = theirs -> file-1 CONFLICT_DRIVE",
                "new A $TABLE_CONFLICT.md = mine and more -> new CONFLICT_PHONE",
            ),
            saved = listOf("PREVIOUS_VERSION A.md = one"),
            drive = listOf("file-1 A.md = theirs", "new A $TABLE_CONFLICT.md = mine and more"),
            writes = listOf("create new"),
        )
    }

    @Test
    fun `editor open while its note is trashed - the text is saved as a new note`() {
        start()
        val open = assertNotNull(notes.open("note-1"))
        drive.trash("file-1")
        world.sync()
        notes.save("note-1", open.note.text, "mine".toByteArray(), "A.md")
        world.settle()
        world.expectSettled(
            notes = listOf("new A.md = mine -> new"),
            saved = listOf("REMOVED_IN_DRIVE A.md = one"),
            drive = listOf("file-1 A.md = one trashed", "new A.md = mine"),
            writes = listOf("create new"),
        )
    }

    @Test
    fun `a note opened and saved without changes is not written`() {
        start()
        world.environment.time += 1000
        val edited = world.note("note-1").editedAt
        save("note-1", "one")
        world.sync()
        world.expectSettled(notes = listOf("note-1 A.md = one -> file-1"), drive = listOf("file-1 A.md = one"))
        assertEquals(edited, world.note("note-1").editedAt)
    }

    // --- stale save on the computer ----------------------------------------------------------------------------------

    @Test
    fun `stale save on the computer - the phone edit is kept as a previous version`() {
        start()
        world.edit("note-1", "phone edit")
        world.sync()
        drive.edit("file-1", "one, typed over the old text")
        world.sync()
        world.expectSettled(
            notes = listOf("note-1 A.md = one, typed over the old text -> file-1"),
            saved = listOf("PREVIOUS_VERSION A.md = phone edit"),
            drive = listOf("file-1 A.md = one, typed over the old text"),
            writes = listOf("update file-1"),
        )
    }

    // --- 6.3, many removals ------------------------------------------------------------------------------------------

    private val five = (1..5).toList()

    private fun fiveDisappear() {
        five.forEach { world.synced("$it.md", "text $it") }
        five.forEach { if (it == 5) drive.move("file-5") else drive.trash("file-$it") }
    }

    private val fiveFilesGone = five.map { "file-$it $it.md = text $it" + if (it == 5) " in elsewhere" else " trashed" }

    @Test
    fun `four removals need no question`() {
        val four = (1..4).toList()
        four.forEach { world.synced("$it.md", "text $it") }
        four.forEach { drive.trash("file-$it") }
        world.sync()
        world.expectSettled(
            saved = four.map { "REMOVED_IN_DRIVE $it.md = text $it" },
            drive = four.map { "file-$it $it.md = text $it trashed" },
        )
    }

    @Test
    fun `five removals - the app asks first and other notes sync as usual`() {
        fiveDisappear()
        world.synced("Other.md", "one")
        world.edit("note-6", "mine")
        world.sync()
        world.expectSettled(
            notes = five.map { "note-$it $it.md = text $it -> file-$it REMOVAL_ASKED" } + "note-6 Other.md = mine -> file-6",
            drive = fiveFilesGone + "file-6 Other.md = mine",
            writes = listOf("update file-6"),
        )
    }

    @Test
    fun `five removals - yes moves the notes to the app trash`() {
        fiveDisappear()
        world.sync()
        notes.answerRemovals(notes.list().map { it.id }.toSet(), remove = true)
        world.sync()
        world.expectSettled(saved = five.map { "REMOVED_IN_DRIVE $it.md = text $it" }, drive = fiveFilesGone)
    }

    @Test
    fun `five removals - no keeps the notes and creates them in Drive again`() {
        fiveDisappear()
        world.sync()
        notes.answerRemovals(notes.list().map { it.id }.toSet(), remove = false)
        world.settle()
        world.expectSettled(
            notes = five.map { "note-$it $it.md = text $it -> new" },
            drive = fiveFilesGone + five.map { "new $it.md = text $it" },
            writes = five.map { "create new" },
        )
    }

    @Test
    fun `five trashed files with one edited note are four removals`() {
        fiveDisappear()
        world.edit("note-1", "mine")
        world.settle()
        world.expectSettled(
            notes = listOf("note-1 1.md = mine -> new"),
            saved = (2..5).map { "REMOVED_IN_DRIVE $it.md = text $it" },
            drive = fiveFilesGone + "new 1.md = mine",
            writes = listOf("create new"),
        )
    }

    @Test
    fun `five removals in one run - asked even if they appear in different passes`() {
        (1..8).forEach { world.synced("$it.md", "text $it") }
        world.synced("Changing.md", "one")
        (1..4).forEach { drive.trash("file-$it") }
        // An edit during the download makes a second pass necessary, and more files disappear before that pass.
        drive.edit("file-9", "theirs")
        drive.before(TableCall.DOWNLOAD) { drive.edit("file-9", "theirs again") }
        drive.before(TableCall.LIST, skip = 1) { (5..8).forEach { drive.trash("file-$it") } }
        world.sync()
        world.expect(
            notes = (5..8).map { "note-$it $it.md = text $it -> file-$it REMOVAL_ASKED" } +
                "note-9 Changing.md = theirs again -> file-9",
            saved = (1..4).map { "REMOVED_IN_DRIVE $it.md = text $it" } + "PREVIOUS_VERSION Changing.md = one",
            drive = (1..8).map { "file-$it $it.md = text $it trashed" } + "file-9 Changing.md = theirs again",
        )
    }

    // --- 6.3, unavailable file ---------------------------------------------------------------------------------------

    private fun fileIsUnavailable() {
        start()
        world.synced("Other.md", "one")
        world.edit("note-2", "mine")
        drive.deleteForever("file-1")
        world.sync()
    }

    @Test
    fun `404 - the user is asked and other notes sync as usual`() {
        fileIsUnavailable()
        world.expectSettled(
            notes = listOf("note-1 A.md = one -> file-1 NOT_IN_DRIVE", "note-2 Other.md = mine -> file-2"),
            drive = listOf("file-2 Other.md = mine"),
            writes = listOf("update file-2"),
        )
    }

    @Test
    fun `404 - upload again creates a new file`() {
        fileIsUnavailable()
        notes.uploadAgain("note-1")
        world.sync()
        world.expectSettled(
            notes = listOf("note-1 A.md = one -> new", "note-2 Other.md = mine -> file-2"),
            drive = listOf("file-2 Other.md = mine", "new A.md = one"),
            writes = listOf("create new", "update file-2"),
        )
    }

    @Test
    fun `404 - delete moves the note to the app trash`() {
        fileIsUnavailable()
        notes.delete("note-1")
        world.sync()
        world.expectSettled(
            notes = listOf("note-2 Other.md = mine -> file-2"),
            saved = listOf("DELETED_ON_PHONE A.md = one"),
            drive = listOf("file-2 Other.md = mine"),
            writes = listOf("update file-2"),
        )
    }

    /** The file is not touched, so it is a new one for the phone. Before the next run, the deletion can be undone. */
    @Test
    fun `404 - a file that comes back after the deletion from the phone stays in Drive`() {
        start()
        val file = drive.files.remove("file-1")!!
        world.sync()
        val seen = world.note("note-1").text
        val deletion = assertIs<Deletion.Done>(notes.deleteFromPhone("note-1", seen))
        notes.restore(deletion.savedId)
        assertEquals(Mark.NOT_IN_DRIVE, world.note("note-1").mark, "the question is open again")
        notes.deleteFromPhone("note-1", seen)
        drive.files["file-1"] = file
        world.sync()
        world.expectSettled(
            notes = listOf("new A.md = one -> file-1"),
            saved = listOf("DELETED_ON_PHONE A.md = one"),
            drive = listOf("file-1 A.md = one"),
        )
        notes.delete(notes.list().single().id)
        world.sync()
        assertTrue(drive.files.getValue("file-1").trashed, "an ordinary deletion reaches Drive")
    }

    @Test
    fun `404 - an old question cannot delete a note that is in Drive again`() {
        start()
        val file = drive.files.remove("file-1")!!
        world.sync()
        drive.files["file-1"] = file
        world.sync()
        assertEquals(Deletion.Changed, notes.deleteFromPhone("note-1", world.note("note-1").text))
        world.expectSettled(notes = listOf("note-1 A.md = one -> file-1"), drive = listOf("file-1 A.md = one"))
    }

    // --- 6.4, conflicts ----------------------------------------------------------------------------------------------

    private val conflictNotes = listOf(
        "note-1 A.md = theirs -> file-1 CONFLICT_DRIVE",
        "new A $TABLE_CONFLICT.md = mine -> new CONFLICT_PHONE",
    )
    private val conflictFiles = listOf("file-1 A.md = theirs", "new A $TABLE_CONFLICT.md = mine")

    @Test
    fun `conflict interrupted before the copy is uploaded - no second copy`() {
        start()
        world.edit("note-1", "mine")
        drive.edit("file-1", "theirs")
        drive.before(TableCall.CREATE) { throw tableLostConnection() }
        runIsInterrupted()
        world.environment.nameTime = "2026-12-29 15-00"
        world.settle()
        world.expectSettled(notes = conflictNotes, drive = conflictFiles, writes = listOf("create new"))
    }

    @Test
    fun `conflict marks stay until the user has looked at the notes`() {
        start()
        world.edit("note-1", "mine")
        drive.edit("file-1", "theirs")
        world.settle()
        world.expectSettled(notes = conflictNotes, drive = conflictFiles, writes = listOf("create new"))
        notes.list().forEach { notes.markSeen(it.id) }
        world.expectSettled(
            notes = listOf("note-1 A.md = theirs -> file-1", "new A $TABLE_CONFLICT.md = mine -> new"),
            drive = conflictFiles,
            writes = listOf("create new"),
        )
    }

    // --- 6.5, names --------------------------------------------------------------------------------------------------

    @Test
    fun `renamed on the phone - renamed in Drive`() {
        start()
        world.rename("note-1", "B.md")
        world.sync()
        world.expectSettled(
            notes = listOf("note-1 B.md = one -> file-1"),
            drive = listOf("file-1 B.md = one"),
            writes = listOf("rename file-1"),
        )
    }

    @Test
    fun `lost response to a rename - it is not sent again`() {
        start()
        world.rename("note-1", "B.md")
        drive.after(TableCall.RENAME) { throw tableLostConnection() }
        runIsInterrupted()
        world.settle()
        world.expectSettled(
            notes = listOf("note-1 B.md = one -> file-1"),
            drive = listOf("file-1 B.md = one"),
            writes = listOf("rename file-1"),
        )
        assertEquals(emptyList(), world.events(Event.Kind.NAME_REPLACED))
    }

    @Test
    fun `renamed in Drive - renamed on the phone`() {
        start()
        drive.files.getValue("file-1").name = "B.md"
        world.sync()
        world.expectSettled(notes = listOf("note-1 B.md = one -> file-1"), drive = listOf("file-1 B.md = one"))
    }

    @Test
    fun `renamed on both sides - Drive wins and the previous name is logged`() {
        start()
        world.rename("note-1", "Phone.md")
        drive.files.getValue("file-1").name = "Drive.md"
        world.sync()
        world.expectSettled(notes = listOf("note-1 Drive.md = one -> file-1"), drive = listOf("file-1 Drive.md = one"))
        val event = world.events(Event.Kind.NAME_REPLACED).single()
        assertTrue("Phone.md" in listOf(event.noteName, event.detail), "$event")
    }

    @Test
    fun `renamed to the same name on both sides - only the base changes`() {
        start()
        world.rename("note-1", "B.md")
        drive.files.getValue("file-1").name = "B.md"
        world.sync()
        world.expectSettled(notes = listOf("note-1 B.md = one -> file-1"), drive = listOf("file-1 B.md = one"))
        assertEquals(emptyList(), world.events(Event.Kind.NAME_REPLACED))
    }

    @Test
    fun `name changed on one side and text on the other - both are carried over`() {
        world.synced("A.md", "one")
        world.synced("B.md", "one")
        world.rename("note-1", "A2.md")
        drive.edit("file-1", "theirs")
        world.edit("note-2", "mine")
        drive.files.getValue("file-2").name = "B2.md"
        world.settle()
        world.expectSettled(
            notes = listOf("note-1 A2.md = theirs -> file-1", "note-2 B2.md = mine -> file-2"),
            saved = null,
            drive = listOf("file-1 A2.md = theirs", "file-2 B2.md = mine"),
            writes = listOf("rename file-1", "update file-2"),
        )
        assertEquals(listOf(tableHash("one")), notes.saved().map { it.text })
    }

    @Test
    fun `a name taken in Drive in the meantime - the renamed note gets a number`() {
        start()
        world.rename("note-1", "B.md")
        drive.add("B.md", "theirs")
        world.settle()
        world.expectSettled(
            notes = listOf("note-1 B (2).md = one -> file-1", "new B.md = theirs -> file-2"),
            drive = listOf("file-1 B (2).md = one", "file-2 B.md = theirs"),
            writes = listOf("rename file-1"),
        )
    }

    @Test
    fun `a new note does not take the name of a file that could not be downloaded`() {
        world.newNote("A.md", "mine")
        drive.add("A.md", "theirs")
        drive.before(TableCall.DOWNLOAD, always = true) { throw tableRefused() }
        assertEquals<SyncResult>(SyncResult.Finished(1), world.engine.run())
        world.expect(
            notes = listOf("note-1 A (2).md = mine -> new"),
            drive = listOf("file-1 A.md = theirs", "new A (2).md = mine"),
            writes = listOf("create new"),
        )
    }

    // --- 6.6, changed in the meantime --------------------------------------------------------------------------------

    @Test
    fun `upload - an edit in Drive after the listing is not overwritten`() {
        start()
        world.edit("note-1", "mine")
        drive.after(TableCall.LIST) { drive.edit("file-1", "theirs") }
        world.settle()
        world.expectSettled(notes = conflictNotes, drive = conflictFiles, writes = listOf("create new"))
    }

    @Test
    fun `upload - text typed during the upload is uploaded next`() {
        start()
        world.edit("note-1", "mine")
        drive.before(TableCall.UPDATE) { save("note-1", "mine and more") }
        world.settle()
        world.expectSettled(
            notes = listOf("note-1 A.md = mine and more -> file-1"),
            drive = listOf("file-1 A.md = mine and more"),
            writes = listOf("update file-1", "update file-1"),
        )
    }

    @Test
    fun `create - text typed during the creation is uploaded next`() {
        world.newNote("A.md", "one")
        drive.before(TableCall.CREATE) { save("note-1", "one more") }
        world.settle()
        world.expectSettled(
            notes = listOf("note-1 A.md = one more -> new"),
            drive = listOf("new A.md = one more"),
            writes = listOf("create new", "update new"),
        )
    }

    @Test
    fun `upload - a note deleted during the upload is trashed in Drive`() {
        start()
        world.edit("note-1", "mine")
        drive.before(TableCall.UPDATE) { notes.delete("note-1") }
        world.settle()
        world.expectSettled(
            saved = listOf("DELETED_ON_PHONE A.md = mine"),
            drive = listOf("file-1 A.md = mine trashed"),
            writes = listOf("trash file-1", "update file-1"),
        )
    }

    @Test
    fun `download - an edit on the phone during the download becomes a conflict`() {
        start()
        drive.edit("file-1", "theirs")
        drive.after(TableCall.DOWNLOAD) { save("note-1", "mine") }
        world.settle()
        world.expectSettled(notes = conflictNotes, drive = conflictFiles, writes = listOf("create new"))
    }

    @Test
    fun `download - a second edit in Drive after the listing gives the newest text`() {
        start()
        drive.edit("file-1", "theirs")
        drive.before(TableCall.DOWNLOAD) { drive.edit("file-1", "theirs again") }
        world.settle()
        world.expectSettled(
            notes = listOf("note-1 A.md = theirs again -> file-1"),
            saved = listOf("PREVIOUS_VERSION A.md = one"),
            drive = listOf("file-1 A.md = theirs again"),
        )
    }

    @Test
    fun `download - damaged bytes never replace a note`() {
        start()
        drive.edit("file-1", "theirs")
        drive.damageDownloads = true
        world.engine.run()
        world.expect(notes = listOf("note-1 A.md = one -> file-1"), drive = listOf("file-1 A.md = theirs"))
        drive.damageDownloads = false
        world.sync()
        world.expectSettled(
            notes = listOf("note-1 A.md = theirs -> file-1"),
            saved = listOf("PREVIOUS_VERSION A.md = one"),
            drive = listOf("file-1 A.md = theirs"),
        )
    }

    @Test
    fun `a file that keeps changing - at most three passes in one run`() {
        start()
        drive.edit("file-1", "theirs 0")
        var edits = 0
        drive.before(TableCall.DOWNLOAD, always = true) { drive.edit("file-1", "theirs ${++edits}") }
        world.engine.run()
        val passes = drive.calls.count { it == TableCall.LIST }
        assertTrue(passes in 2..3, "$passes passes")
        world.expect(notes = listOf("note-1 A.md = one -> file-1"), drive = listOf("file-1 A.md = theirs $edits"))
        drive.clearHooks()
        world.sync()
        world.expectSettled(
            notes = listOf("note-1 A.md = theirs $edits -> file-1"),
            saved = listOf("PREVIOUS_VERSION A.md = one"),
            drive = listOf("file-1 A.md = theirs $edits"),
        )
    }

    @Test
    fun `a damaged stored text is never uploaded`() {
        start()
        world.edit("note-1", "mine")
        world.texts.stored[tableHash("mine")] = "min".toByteArray()
        world.engine.run()
        assertEquals(listOf("file-1 A.md = one"), world.driveLines())
        assertEquals(emptyList(), drive.writes.toList())
        assertEquals(tableHash("mine"), world.note("note-1").text)
    }

    // --- 6.6, trashing a file in Drive -------------------------------------------------------------------------------

    @Test
    fun `trash - an edit in Drive after the listing cancels the deletion`() {
        start()
        notes.delete("note-1")
        drive.after(TableCall.LIST) { drive.edit("file-1", "theirs") }
        world.settle()
        world.expectSettled(
            notes = listOf("note-1 A.md = theirs -> file-1"),
            saved = null,
            drive = listOf("file-1 A.md = theirs"),
        )
        assertEquals(setOf("A.md = one"), world.savedTexts())
    }

    @Test
    fun `trash that hits a fresh edit is undone`() {
        start()
        notes.delete("note-1")
        drive.before(TableCall.TRASH) { drive.edit("file-1", "theirs") }
        world.settle()
        world.expectSettled(
            notes = listOf("note-1 A.md = theirs -> file-1"),
            saved = null,
            drive = listOf("file-1 A.md = theirs"),
            writes = listOf("trash file-1", "untrash file-1"),
        )
        assertEquals(setOf("A.md = one"), world.savedTexts())
    }

    @Test
    fun `trash that hits a fresh edit is undone even if the response was lost`() {
        start()
        notes.delete("note-1")
        drive.before(TableCall.TRASH) { drive.edit("file-1", "theirs") }
        drive.after(TableCall.TRASH) { throw tableLostConnection() }
        runIsInterrupted()
        world.settle()
        world.expectSettled(
            notes = listOf("note-1 A.md = theirs -> file-1"),
            saved = null,
            drive = listOf("file-1 A.md = theirs"),
            writes = listOf("trash file-1", "untrash file-1"),
        )
        assertEquals(setOf("A.md = one"), world.savedTexts())
    }

    @Test
    fun `lost response to a trash request - it is not sent again`() {
        start()
        notes.delete("note-1")
        drive.after(TableCall.TRASH) { throw tableLostConnection() }
        runIsInterrupted()
        world.settle()
        world.expectSettled(
            saved = listOf("DELETED_ON_PHONE A.md = one"),
            drive = listOf("file-1 A.md = one trashed"),
            writes = listOf("trash file-1"),
        )
    }

    // --- 6.6, known window -------------------------------------------------------------------------------------------

    private val recoveredNotes = listOf(
        "note-1 A.md = mine -> file-1",
        "new A $TABLE_RECOVERED.md = theirs -> new RECOVERED",
    )
    private val recoveredFiles = listOf("file-1 A.md = mine", "new A $TABLE_RECOVERED.md = theirs")

    @Test
    fun `a foreign edit between the check and the upload is saved once`() {
        start()
        world.edit("note-1", "mine")
        drive.before(TableCall.UPDATE) {
            drive.edit("file-1", "theirs")
            drive.edit("file-1", "theirs")
        }
        world.settle()
        world.expectSettled(recoveredNotes, drive = recoveredFiles, writes = listOf("create new", "update file-1"))
        // Another upload must not find the same edit again.
        world.edit("note-1", "mine again")
        world.settle()
        world.expectSettled(
            notes = listOf("note-1 A.md = mine again -> file-1", "new A $TABLE_RECOVERED.md = theirs -> new RECOVERED"),
            drive = listOf("file-1 A.md = mine again", "new A $TABLE_RECOVERED.md = theirs"),
            writes = listOf("create new", "update file-1", "update file-1"),
        )
    }

    @Test
    fun `the same foreign edit overwritten by two uploads is saved once`() {
        start()
        world.edit("note-1", "mine")
        drive.before(TableCall.UPDATE) { drive.edit("file-1", "theirs") }
        world.settle()
        drive.clearHooks()
        world.edit("note-1", "mine again")
        drive.before(TableCall.UPDATE) { drive.edit("file-1", "theirs") }
        world.settle()
        world.expectSettled(
            notes = listOf("note-1 A.md = mine again -> file-1", "new A $TABLE_RECOVERED.md = theirs -> new RECOVERED"),
            drive = listOf("file-1 A.md = mine again", "new A $TABLE_RECOVERED.md = theirs"),
            writes = listOf("create new", "update file-1", "update file-1"),
        )
    }

    @Test
    fun `several foreign edits are kept on the phone and the note is marked`() {
        start()
        world.edit("note-1", "mine")
        drive.before(TableCall.UPDATE) {
            drive.edit("file-1", "theirs")
            drive.edit("file-1", "also theirs")
        }
        world.settle()
        world.expectSettled(
            notes = listOf("note-1 A.md = mine -> file-1 RECOVERED"),
            saved = listOf("OVERWRITTEN A.md = also theirs", "OVERWRITTEN A.md = theirs"),
            drive = listOf("file-1 A.md = mine"),
            writes = listOf("update file-1"),
        )
    }

    @Test
    fun `history not checked because of the connection - checked in the next run`() {
        start()
        world.edit("note-1", "mine")
        drive.before(TableCall.UPDATE) { drive.edit("file-1", "theirs") }
        drive.after(TableCall.UPDATE) {
            drive.before(TableCall.REVISIONS) { throw tableLostConnection() }
        }
        val result = world.engine.run()
        assertEquals(Reason.DRIVE_ERROR, assertIs<SyncResult.Stopped>(result).reason)
        assertIs<Pending.Update>(world.note("note-1").pending)
        drive.clearHooks()
        world.settle()
        world.expectSettled(recoveredNotes, drive = recoveredFiles, writes = listOf("create new", "update file-1"))
    }

    @Test
    fun `run stopped after a foreign edit was saved - no second note`() {
        start()
        world.edit("note-1", "mine")
        drive.before(TableCall.UPDATE) { drive.edit("file-1", "theirs") }
        drive.before(TableCall.CREATE) { throw tableLostConnection() }
        runIsInterrupted()
        world.environment.nameTime = "2026-12-29 15-00"
        world.settle()
        world.expectSettled(recoveredNotes, drive = recoveredFiles, writes = listOf("create new", "update file-1"))
    }

    @Test
    fun `a foreign edit that cannot be downloaded is reported`() {
        start()
        world.edit("note-1", "mine")
        drive.before(TableCall.UPDATE) { drive.edit("file-1", "theirs") }
        drive.before(TableCall.DOWNLOAD_REVISION, always = true) { throw tableRefused() }
        repeat(5) { assertEquals<SyncResult>(SyncResult.Finished(1), world.engine.run()) }
        assertTrue(world.events(Event.Kind.HISTORY_UNAVAILABLE).isEmpty(), "given up too early")
        world.sync()
        drive.checkHooks()
        assertEquals(listOf("file-1 A.md = mine"), world.driveLines())
        assertEquals(listOf("A.md"), notes.list().map { it.name })
        assertEquals(tableHash("mine"), world.note("note-1").text)
        assertTrue(world.events(Event.Kind.HISTORY_UNAVAILABLE).isNotEmpty(), "${world.database.events}")
        assertEquals(listOf("update file-1"), drive.writes.toList())
    }

    // --- one refused file --------------------------------------------------------------------------------------------

    @Test
    fun `one refused upload does not stop the others and is tried again`() {
        world.synced("A.md", "one")
        world.synced("B.md", "one")
        world.edit("note-1", "mine")
        world.edit("note-2", "mine")
        drive.before(TableCall.UPDATE, "file-1", always = true) { throw tableRefused() }
        assertEquals<SyncResult>(SyncResult.Finished(1), world.engine.run())
        assertEquals(listOf("file-1 A.md = one", "file-2 B.md = mine"), world.driveLines())
        assertEquals(tableHash("mine"), world.note("note-1").text)
        drive.clearHooks()
        world.settle()
        world.expectSettled(
            notes = listOf("note-1 A.md = mine -> file-1", "note-2 B.md = mine -> file-2"),
            drive = listOf("file-1 A.md = mine", "file-2 B.md = mine"),
            writes = listOf("update file-1", "update file-2"),
        )
    }

    @Test
    fun `one refused creation, download or removal does not stop the others`() {
        world.newNote("New.md", "one")
        world.synced("Download.md", "one")
        world.synced("Trash.md", "one")
        world.synced("Upload.md", "one")
        drive.edit("file-1", "theirs")
        notes.delete("note-3")
        world.edit("note-4", "mine")
        val refuse = { throw tableRefused() }
        drive.before(TableCall.CREATE, always = true, action = refuse)
        drive.before(TableCall.DOWNLOAD, "file-1", always = true, action = refuse)
        drive.before(TableCall.TRASH, "file-2", always = true, action = refuse)
        assertEquals<SyncResult>(SyncResult.Finished(3), world.engine.run())
        assertEquals(
            listOf("file-1 Download.md = theirs", "file-2 Trash.md = one", "file-3 Upload.md = mine"),
            world.driveLines(),
        )
        assertEquals(tableHash("one"), world.note("note-2").text)
        drive.clearHooks()
        world.settle()
        world.expectSettled(
            notes = listOf(
                "note-1 New.md = one -> new",
                "note-2 Download.md = theirs -> file-1",
                "note-4 Upload.md = mine -> file-3",
            ),
            saved = listOf("DELETED_ON_PHONE Trash.md = one", "PREVIOUS_VERSION Download.md = one"),
            drive = listOf(
                "file-1 Download.md = theirs",
                "file-2 Trash.md = one trashed",
                "file-3 Upload.md = mine",
                "new New.md = one",
            ),
            writes = listOf("create new", "trash file-2", "update file-3"),
        )
    }

    // --- 6.8, changing the folder ------------------------------------------------------------------------------------

    private fun namesOf(list: List<Note>) = list.map { it.name }.sorted()

    @Test
    fun `folder change - only notes confirmed in Drive leave the phone, through the app trash`() {
        world.synced("Confirmed.md", "one")
        world.synced("Edited.md", "one")
        world.synced("Gone.md", "one")
        world.newNote("New.md", "one")
        world.edit("note-2", "mine")
        drive.deleteForever("file-3")
        drive.add("In the new folder.md", "text", TABLE_ELSEWHERE)
        val before = world.state()

        val plan = world.engine.planFolderChange()
        assertEquals(before, world.state(), "Planning changes nothing")
        assertEquals(listOf("Confirmed.md"), namesOf(plan.confirmed))
        assertEquals(listOf("Edited.md", "Gone.md", "New.md"), namesOf(plan.others))

        world.engine.changeFolder(plan, TABLE_ELSEWHERE, keepOthers = true)
        world.expect(
            notes = listOf("note-2 Edited.md = mine", "note-3 Gone.md = one", "note-4 New.md = one"),
            saved = listOf("FOLDER_CHANGED Confirmed.md = one"),
            drive = listOf(
                "file-1 Confirmed.md = one", "file-2 Edited.md = one", "file-4 In the new folder.md = text in elsewhere",
            ),
        )
        world.settle()
        world.expectSettled(
            notes = listOf(
                "note-2 Edited.md = mine -> new", "note-3 Gone.md = one -> new", "note-4 New.md = one -> new",
                "new In the new folder.md = text -> file-4",
            ),
            saved = listOf("FOLDER_CHANGED Confirmed.md = one"),
            drive = listOf(
                "file-1 Confirmed.md = one", "file-2 Edited.md = one", "file-4 In the new folder.md = text in elsewhere",
                "new Edited.md = mine in elsewhere", "new Gone.md = one in elsewhere", "new New.md = one in elsewhere",
            ),
            writes = listOf("create new", "create new", "create new"),
        )
    }

    @Test
    fun `folder change when the old folder is gone - every note stays`() {
        world.synced("A.md", "one")
        world.synced("B.md", "two")
        drive.deleteFolderForever()
        val plan = world.engine.planFolderChange()
        assertEquals(emptyList(), namesOf(plan.confirmed))
        assertEquals(listOf("A.md", "B.md"), namesOf(plan.others))
        world.engine.changeFolder(plan, TABLE_ELSEWHERE, keepOthers = true)
        world.settle()
        world.expectSettled(
            notes = listOf("note-1 A.md = one -> new", "note-2 B.md = two -> new"),
            drive = listOf("new A.md = one in elsewhere", "new B.md = two in elsewhere"),
            writes = listOf("create new", "create new"),
        )
    }

    @Test
    fun `folder change when the old folder is in the trash - every note stays`() {
        start()
        drive.folders[TABLE_FOLDER] = true
        val plan = world.engine.planFolderChange()
        assertEquals(emptyList(), namesOf(plan.confirmed))
        assertEquals(listOf("A.md"), namesOf(plan.others))
    }

    @Test
    fun `folder change without a connection - files that cannot be checked are not confirmed`() {
        world.synced("A.md", "one")
        world.synced("B.md", "two")
        drive.before(TableCall.GET, "file-1", always = true) { throw tableLostConnection() }
        // The file may be checked by ID or found in a listing.
        drive.before(TableCall.LIST, always = true) { throw tableLostConnection() }
        val plan = world.engine.planFolderChange()
        assertTrue("A.md" in namesOf(plan.others), "$plan")
        assertTrue("A.md" !in namesOf(plan.confirmed), "$plan")
        assertEquals(listOf("A.md", "B.md"), namesOf(plan.confirmed + plan.others))
    }

    @Test
    fun `sign-out without a connection - every note stays`() {
        world.synced("A.md", "one")
        world.notes.create("New.md", "two".toByteArray())
        for (call in TableCall.entries) drive.before(call, always = true) { throw tableLostConnection() }
        val plan = world.engine.planFolderChange()
        world.engine.changeFolder(plan, null, keepOthers = true)
        assertEquals(null, world.database.transaction { folderId })
        assertEquals(listOf("A.md", "New.md"), world.notes.list().map { it.name }.sorted())
    }

    @Test
    fun `folder change without a connection - only one request is made`() {
        repeat(5) { world.synced("$it.md", "one") }
        var requests = 0
        drive.before(TableCall.GET, always = true) {
            requests++
            throw tableLostConnection()
        }
        assertEquals(5, world.engine.planFolderChange().others.size)
        assertEquals(1, requests)
    }

    private fun changeFolderAfterASync(keepOthers: Boolean) {
        world.synced("Planned.md", "one")
        world.synced("Changed.md", "one")
        val plan = world.engine.planFolderChange()
        drive.edit("file-2", "two")
        drive.add("Late.md", "late")
        world.settle()
        world.engine.changeFolder(plan, TABLE_ELSEWHERE, keepOthers)
        world.settle()
        assertEquals(emptyList(), world.noteLines())
        assertEquals(3, world.driveLines().size, "Nothing was created")
        assertTrue(world.savedTexts().containsAll(listOf("Planned.md = one", "Changed.md = two", "Late.md = late")))
    }

    @Test
    fun `folder change - notes that sync brought after the check do not go to the new folder`() =
        changeFolderAfterASync(keepOthers = false)

    @Test
    fun `folder change - keeping other notes does not mean those that sync brought after the check`() =
        changeFolderAfterASync(keepOthers = true)

    @Test
    fun `folder change - refused if notes that sync brought after the check cannot be checked`() {
        start()
        val plan = world.engine.planFolderChange()
        drive.add("Late.md", "late")
        world.settle()
        val before = world.state()
        drive.before(TableCall.GET, always = true) { throw tableLostConnection() }
        assertFailsWith<DriveException> { world.engine.changeFolder(plan, TABLE_ELSEWHERE, keepOthers = true) }
        assertEquals(before, world.state())
    }

    @Test
    fun `folder change - the user can move the other notes to the app trash`() {
        start()
        world.edit("note-1", "mine")
        val plan = world.engine.planFolderChange()
        world.engine.changeFolder(plan, TABLE_ELSEWHERE, keepOthers = false)
        world.expectSettled(saved = listOf("FOLDER_CHANGED A.md = mine"), drive = listOf("file-1 A.md = one"))
    }

    @Test
    fun `folder change - the user is asked again about a note edited after the check`() {
        start()
        val plan = world.engine.planFolderChange()
        save("note-1", "mine")
        val before = world.state()
        val next = assertNotNull(world.engine.changeFolder(plan, TABLE_ELSEWHERE, keepOthers = false))
        assertEquals(before, world.state())
        assertEquals(listOf("A.md"), namesOf(next.others))
        assertNull(world.engine.changeFolder(next, TABLE_ELSEWHERE, keepOthers = true))
        world.expect(notes = listOf("note-1 A.md = mine"), drive = listOf("file-1 A.md = one"))
    }

    @Test
    fun `folder change - a new note is kept without a question if nothing is uploaded or nothing was in a folder`() {
        start()
        val plan = world.engine.planFolderChange()
        notes.create("New.md", "new".toByteArray())
        assertNull(world.engine.changeFolder(plan, null, keepOthers = false))
        assertEquals(listOf("New.md"), namesOf(notes.list()))
        val first = world.engine.planFolderChange()
        notes.create("Second.md", "new".toByteArray())
        assertNull(world.engine.changeFolder(first, TABLE_ELSEWHERE, keepOthers = true))
        assertEquals(listOf("New.md", "Second.md"), namesOf(notes.list()))
    }

    @Test
    fun `folder change - nothing is deleted in the old folder`() {
        world.synced("A.md", "one")
        world.synced("B.md", "two")
        notes.delete("note-1")
        world.engine.changeFolder(world.engine.planFolderChange(), TABLE_ELSEWHERE, keepOthers = true)
        world.settle()
        world.expectSettled(
            saved = listOf("DELETED_ON_PHONE A.md = one", "FOLDER_CHANGED B.md = two"),
            drive = listOf("file-1 A.md = one", "file-2 B.md = two"),
        )
    }
}
