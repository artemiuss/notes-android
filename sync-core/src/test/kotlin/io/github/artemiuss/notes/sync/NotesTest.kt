package io.github.artemiuss.notes.sync

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** The notes on the phone without sync: sections 5, 6.5 and 6.6 of docs/SPEC.md. */
class NotesTest {
    private val world = TableWorld()
    private val notes = world.notes

    private fun day(count: Int) = count * 24L * 60 * 60 * 1000

    @Test
    fun `texts are identified by MD5 in lower-case hex, as in Drive`() {
        assertEquals("900150983cd24fb0d6963f7d28e17f72", textHash("abc".toByteArray()))
        assertEquals("d41d8cd98f00b204e9800998ecf8427e", textHash(ByteArray(0)))
    }

    // --- create and open ---------------------------------------------------------------------------------------------

    @Test
    fun `a created note can be opened with the same bytes`() {
        val bytes = "\uFEFFline\r\nno final newline".toByteArray()
        val note = notes.create("Shopping", bytes)
        assertEquals("Shopping.md", note.name)
        assertContentEquals(bytes, assertNotNull(notes.open(note.id)).bytes)
        assertEquals(note, notes.list().single())
    }

    @Test
    fun `a created note gets a number if its name is taken, also in another case`() {
        assertEquals("A.md", notes.create("A", "1".toByteArray()).name)
        assertEquals("a (2).md", notes.create("a", "2".toByteArray()).name)
        assertEquals("A (3).md", notes.create("A.md", "3".toByteArray()).name)
        assertEquals("A.txt", notes.create("A.txt", "4".toByteArray()).name)
    }

    // --- save --------------------------------------------------------------------------------------------------------

    @Test
    fun `save replaces the text the editor started from`() {
        world.synced("A.md", "one")
        val saved = notes.save("note-1", tableHash("one"), "mine".toByteArray(), "A.md")
        assertEquals("note-1", saved.id)
        world.expect(
            notes = listOf("note-1 A.md = mine -> file-1 (base A.md = one)"),
            drive = listOf("file-1 A.md = one"),
        )
    }

    @Test
    fun `discard gives the old text back and keeps the new one, until it is taken back`() {
        world.newNote("A.md", "new")
        assertNull(notes.discard("note-1", tableHash("other"), "old".toByteArray(), 5), "the note has changed")
        val saved = assertNotNull(notes.discard("note-1", tableHash("new"), "old".toByteArray(), 5))
        assertEquals(tableHash("old") to 5L, notes.list().single().run { text to editedAt })
        assertEquals(Saved.Kind.DISCARDED, notes.saved().single().kind)
        assertEquals("note-1", notes.takeBack(saved, tableHash("old"))?.id)
        assertEquals(tableHash("new"), notes.list().single().text)
        assertEquals(emptyList(), notes.saved())
        assertNull(notes.takeBack(saved, tableHash("new")))
    }

    @Test
    fun `a discarded text becomes a new note if the note has changed since`() {
        world.newNote("A.md", "new")
        val saved = assertNotNull(notes.discard("note-1", tableHash("new"), "old".toByteArray(), 5))
        notes.save("note-1", tableHash("old"), "newer".toByteArray(), "A.md")
        assertEquals("A (2).md", notes.takeBack(saved, tableHash("old"))?.name)
        assertEquals(setOf(tableHash("newer"), tableHash("new")), notes.list().map { it.text }.toSet())
    }

    @Test
    fun `save from a stale editor creates a marked conflict copy and keeps the note`() {
        world.newNote("A.md", "newer")
        val saved = notes.save("note-1", tableHash("one"), "mine".toByteArray(), "A.md")
        assertEquals("A $TABLE_CONFLICT.md", saved.name)
        assertEquals(tableHash("mine"), saved.text)
        world.expect(
            notes = listOf("note-1 A.md = newer CONFLICT_DRIVE", "new A $TABLE_CONFLICT.md = mine CONFLICT_PHONE"),
        )
    }

    @Test
    fun `two conflict copies in one minute have different names`() {
        world.newNote("A.txt", "newer")
        notes.save("note-1", tableHash("one"), "mine".toByteArray(), "A.txt")
        notes.save("note-1", tableHash("one"), "also mine".toByteArray(), "A.txt")
        world.expect(
            notes = listOf(
                "note-1 A.txt = newer CONFLICT_DRIVE",
                "new A $TABLE_CONFLICT.txt = mine CONFLICT_PHONE",
                "new A $TABLE_CONFLICT (2).txt = also mine CONFLICT_PHONE",
            ),
        )
    }

    @Test
    fun `save from a stale editor with the current text changes nothing`() {
        world.newNote("A.md", "same")
        assertEquals("note-1", notes.save("note-1", tableHash("one"), "same".toByteArray(), "A.md").id)
        world.expect(notes = listOf("note-1 A.md = same"))
    }

    @Test
    fun `save to a deleted note creates a new note`() {
        world.synced("A.md", "one")
        notes.delete("note-1")
        val saved = notes.save("note-1", tableHash("one"), "mine".toByteArray(), "A.md")
        assertEquals("A.md", saved.name)
        world.expect(
            notes = listOf("note-1 A.md = one -> file-1 deleted", "new A.md = mine"),
            saved = listOf("DELETED_ON_PHONE A.md = one"),
            drive = listOf("file-1 A.md = one"),
        )
    }

    // --- delete and restore ------------------------------------------------------------------------------------------

    @Test
    fun `delete hides a note that is in Drive and keeps its text`() {
        world.synced("A.md", "one")
        notes.delete("note-1")
        assertEquals(emptyList(), notes.list())
        assertNull(notes.open("note-1"))
        world.expect(
            notes = listOf("note-1 A.md = one -> file-1 deleted"),
            saved = listOf("DELETED_ON_PHONE A.md = one"),
            drive = listOf("file-1 A.md = one"),
        )
    }

    @Test
    fun `delete removes a note that is not in Drive and keeps its text`() {
        world.newNote("A.md", "one")
        notes.delete("note-1")
        world.expect(saved = listOf("DELETED_ON_PHONE A.md = one"))
    }

    @Test
    fun `deleting twice keeps one entry`() {
        world.synced("A.md", "one")
        notes.delete("note-1")
        notes.delete("note-1")
        world.expect(
            notes = listOf("note-1 A.md = one -> file-1 deleted"),
            saved = listOf("DELETED_ON_PHONE A.md = one"),
            drive = listOf("file-1 A.md = one"),
        )
    }

    @Test
    fun `restore before the deletion was sent clears the mark`() {
        world.synced("A.md", "one")
        notes.delete("note-1")
        assertEquals("note-1", assertNotNull(notes.restore(notes.saved().single().id)).id)
        world.expect(notes = listOf("note-1 A.md = one -> file-1"), drive = listOf("file-1 A.md = one"))
    }

    @Test
    fun `restore after the deletion was sent creates a note without a link`() {
        world.synced("A.md", "one")
        notes.delete("note-1")
        world.change("note-1") { it.copy(pending = Pending.Trash) }
        notes.restore(notes.saved().single().id)
        world.expect(
            notes = listOf("note-1 A.md = one -> file-1 PENDING Trash deleted", "new A.md = one"),
            drive = listOf("file-1 A.md = one"),
        )
    }

    @Test
    fun `restore gives a number if the name is taken`() {
        world.newNote("A.md", "one")
        notes.delete("note-1")
        world.newNote("A.md", "two")
        notes.restore(notes.saved().single().id)
        world.expect(notes = listOf("note-2 A.md = two", "new A (2).md = one"))
    }

    @Test
    fun `restore of an entry that does not exist does nothing`() {
        assertNull(notes.restore("unknown"))
        world.expect()
    }

    // --- rename ------------------------------------------------------------------------------------------------------

    @Test
    fun `rename keeps the extension`() {
        world.newNote("A.txt", "one")
        world.newNote("B.md", "two")
        notes.rename("note-1", "C")
        notes.rename("note-2", "D")
        world.expect(notes = listOf("note-1 C.txt = one", "note-2 D.md = two"))
    }

    @Test
    fun `rename gives a number if another note has the name`() {
        world.newNote("A.md", "one")
        world.newNote("B.md", "two")
        notes.rename("note-2", "a")
        world.expect(notes = listOf("note-1 A.md = one", "note-2 a (2).md = two"))
    }

    @Test
    fun `rename to the same name in another case gives no number`() {
        world.newNote("shopping.md", "one")
        notes.rename("note-1", "Shopping")
        world.expect(notes = listOf("note-1 Shopping.md = one"))
    }

    // --- clean-up ----------------------------------------------------------------------------------------------------

    private fun daysPass(count: Int) = repeat(count) {
        world.environment.time += day(1)
        notes.cleanUp()
    }

    @Test
    fun `clean-up removes no texts if the database is empty`() {
        world.store("the last copy")
        notes.cleanUp()
        assertEquals(setOf(tableHash("the last copy")), world.texts.hashes())
    }

    @Test
    fun `clean-up is not fooled by a wrong clock`() {
        world.newNote("A.md", "one")
        world.environment.time -= day(5000)
        notes.delete("note-1")
        world.environment.time += day(5000)
        daysPass(5)
        world.environment.time += day(400)
        daysPass(5)
        world.environment.time -= day(400)
        daysPass(5)
        world.expect(saved = listOf("DELETED_ON_PHONE A.md = one"))
        daysPass(20)
        world.expect()
    }

    @Test
    fun `clean-up removes entries after 30 days and only unused texts`() {
        world.newNote("Old.md", "old")
        world.newNote("Shared.md", "shared")
        notes.delete("note-1")
        notes.delete("note-2")
        daysPass(2)
        world.newNote("Recent.md", "recent")
        notes.delete("note-3")
        world.newNote("Kept.md", "shared")
        world.store("unused")
        daysPass(28)

        world.expect(notes = listOf("note-4 Kept.md = shared"), saved = listOf("DELETED_ON_PHONE Recent.md = recent"))
        assertEquals(setOf(tableHash("shared"), tableHash("recent")), world.texts.hashes())
    }

    @Test
    fun `clean-up keeps entries for 30 days`() {
        world.newNote("A.md", "one")
        notes.delete("note-1")
        daysPass(29)
        world.expect(saved = listOf("DELETED_ON_PHONE A.md = one"))
    }

    @Test
    fun `clean-up keeps the text of a deleted note whose deletion was not sent`() {
        world.synced("A.md", "one")
        notes.delete("note-1")
        daysPass(40)
        world.expect(notes = listOf("note-1 A.md = one -> file-1 deleted"), drive = listOf("file-1 A.md = one"))
        assertEquals(setOf(tableHash("one")), world.texts.hashes())
    }

    // --- damaged text ------------------------------------------------------------------------------------------------

    @Test
    fun `a damaged or missing text is never returned`() {
        world.newNote("Damaged.md", "one")
        world.newNote("Missing.md", "two")
        world.texts.stored[tableHash("one")] = "on".toByteArray()
        world.texts.remove(tableHash("two"))
        for (text in listOf("one", "two")) assertFailsWith<DamagedTextException> { notes.bytes(tableHash(text)) }
        for (id in listOf("note-1", "note-2")) assertFailsWith<DamagedTextException> { notes.open(id) }
    }

    // --- names -------------------------------------------------------------------------------------------------------

    @Test
    fun `only md and txt files are notes`() {
        for (name in listOf("A.md", "A.txt", "A.MD", "A.b.Txt")) assertEquals(true, isNoteName(name), name)
        for (name in listOf("A", "A.markdown", "A.docx", "md", "A.md.bak")) assertEquals(false, isNoteName(name), name)
    }

    @Test
    fun `entered names are cleaned`() {
        assertEquals("a-b-c.md", cleanName("a/b:c"))
        assertEquals("----------.md", cleanName("\\/:*?\"<>|\n"))
        assertEquals("Plan.md", cleanName("  Plan.  "))
        assertEquals("Plan.txt", cleanName("Plan.txt"))
        assertEquals("Plan.txt", cleanName("Plan", ".txt"))
        assertEquals("Version 1.2.md", cleanName("Version 1.2"))
        assertEquals("Покупки.md", cleanName("Покупки"))
        for (empty in listOf("", "   ", ".", ".md")) assertEquals("Untitled.md", cleanName(empty), "'$empty'")
        assertEquals("con-.md", cleanName("con"))
        assertEquals("Aux-.b.txt", cleanName("Aux.b.txt"))
    }

    @Test
    fun `the name of a folder is valid on Windows too, or empty`() {
        assertEquals("Notes", cleanFolderName("  Notes. "))
        assertEquals("Заметки 🙂", cleanFolderName("Заметки 🙂"))
        assertEquals("a-b-c", cleanFolderName("a/b\\c"))
        assertEquals("Notes.md", cleanFolderName("Notes.md"))
        for (empty in listOf("", "   ", ".", "..", " . . ")) assertEquals("", cleanFolderName(empty), "'$empty'")
        val devices = listOf("CON" to "CON-", "nul." to "nul-", "Com1.txt" to "Com1-.txt", "LPT9 .a" to "LPT9- .a", "aux" to "aux-")
        for ((entered, name) in devices) assertEquals(name, cleanFolderName(entered))
        for (name in listOf("Contacts", "Console.log", "COM", "COM10", "My con", "con-", "Null")) assertEquals(name, cleanFolderName(name))
        assertEquals("x".repeat(100), cleanFolderName("x".repeat(5_000)))
        assertEquals("x".repeat(99), cleanFolderName("x".repeat(99) + "🙂"), "half a character")
    }

    @Test
    fun `a taken name gets the first free number before the extension`() {
        assertEquals("A.md", uniqueName("A.md", listOf("B.md", "A.txt")))
        assertEquals("A (2).md", uniqueName("A.md", listOf("a.MD")))
        assertEquals("A (3).md", uniqueName("A.md", listOf("A.md", "A (2).md", "A (4).md")))
    }

    @Test
    fun `details in the name of a copy are cleaned too`() {
        assertEquals("A (conflict, My-Phone, 2026).md", nameWith("A.md", "conflict", "My/Phone", "2026"))
    }
}
