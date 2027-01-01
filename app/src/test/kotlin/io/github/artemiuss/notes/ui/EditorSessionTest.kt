package io.github.artemiuss.notes.ui

import io.github.artemiuss.notes.sync.Deletion
import io.github.artemiuss.notes.sync.Mark
import io.github.artemiuss.notes.sync.Note
import io.github.artemiuss.notes.sync.Saved
import io.github.artemiuss.notes.sync.SyncEngine
import io.github.artemiuss.notes.sync.delete
import io.github.artemiuss.notes.sync.textHash
import kotlin.coroutines.CoroutineContext
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** The real Notes in memory, and an [EditorSession] on virtual time. */
@OptIn(ExperimentalCoroutinesApi::class)
class EditorSessionTest {
    /** An editor on the screen: it has its own copy of the text, like a text field. */
    private class Screen(val session: EditorSession) : EditorSession.Screen {
        var text = ""
        var cursor = 0
        var shown = 0

        init {
            session.attach(this)
        }

        override fun show(text: String, selectionStart: Int, selectionEnd: Int) {
            this.text = text
            cursor = selectionEnd
            shown++
        }

        fun type(typed: String, at: Int = text.length) = replace(at, at, typed)

        fun replace(start: Int, end: Int, typed: String) {
            text = text.replaceRange(start, end, typed)
            cursor = start + typed.length
            session.selectionStart = cursor
            session.selectionEnd = cursor
            session.typed(text, this)
        }
    }

    private class Env(test: TestScope, slowIo: Random? = null) {
        private val main = StandardTestDispatcher(test.testScheduler)
        private val scope = CoroutineScope(SupervisorJob() + main)

        /** Storage that takes a different time for every call, so that the user can type before and after it. */
        private val io: CoroutineDispatcher = if (slowIo == null) main else object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                scope.launch {
                    delay(slowIo.nextLong(0, 400))
                    block.run()
                }
            }
        }
        val services = FakeServices(scope)
        val storage get() = services.storage
        val notes get() = services.notes
        val editors = Editors(services, main, io)

        val drive = InMemoryDrive()
        private val engine = SyncEngine(notes, drive)

        fun sync() = engine.run()

        fun selectFolder() = storage.transaction { folderId = InMemoryDrive.FOLDER }

        /** What a download does: the replaced text is kept, and the note gets the new one. */
        fun download(noteId: String, text: String) {
            val bytes = text.encodeToByteArray()
            storage.put(textHash(bytes), bytes)
            storage.transaction {
                val note = note(noteId)!!
                put(Saved(storage.newId(), Saved.Kind.PREVIOUS_VERSION, noteId, note.name, note.text, 0))
                put(note.copy(text = textHash(bytes)))
            }
        }

        /** What a deletion in Drive does. */
        fun remove(noteId: String) = storage.transaction {
            val note = note(noteId)!!
            put(Saved(storage.newId(), Saved.Kind.REMOVED_IN_DRIVE, noteId, note.name, note.text, 0))
            removeNote(noteId)
        }

        fun note(id: String): Note = notes.list().single { it.id == id }
        fun text(id: String) = notes.bytes(note(id).text).decodeToString()
        fun all(): Map<String, String> = notes.list().associate { it.name to notes.bytes(it.text).decodeToString() }

        fun end() = scope.cancel()
    }

    private fun test(slowIo: Random? = null, block: suspend TestScope.(Env) -> Unit) = runTest {
        val env = Env(this, slowIo)
        try {
            block(env)
        } finally {
            env.end()
        }
    }

    private fun Env.create(text: String, name: String = "Note.md") = notes.create(name, text.encodeToByteArray())

    private fun TestScope.open(env: Env, noteId: String?): Screen {
        val session = env.editors.open(noteId, newName = "New note.md")
        runCurrent()
        return Screen(session)
    }

    // --- when it saves -------------------------------------------------------------------------------------------

    @Test
    fun `a note that is only opened is never saved`() = test { env ->
        val bytes = "\uFEFFa\r\nb\nc".encodeToByteArray()
        val note = env.notes.create("Note.md", bytes)
        val puts = env.storage.puts
        val screen = open(env, note.id)
        advanceTimeBy(60_000)
        assertTrue(screen.session.save())
        env.editors.close(screen.session)
        advanceTimeBy(60_000)
        assertEquals("a\nb\nc", screen.text)
        assertEquals(puts, env.storage.puts)
        assertEquals(note, env.note(note.id))
        assertContentEquals(bytes, env.notes.bytes(note.text))
        assertEquals(0, env.services.sync.changes)
    }

    @Test
    fun `a change that was taken back is not saved, so mixed line endings stay as they were`() = test { env ->
        val note = env.create("a\r\nb\nc")
        val puts = env.storage.puts
        val screen = open(env, note.id)
        screen.type("x")
        assertTrue(screen.session.state.value.unsaved)
        screen.replace(screen.text.length - 1, screen.text.length, "")
        assertFalse(screen.session.state.value.unsaved)
        advanceTimeBy(60_000)
        assertEquals(puts, env.storage.puts)
        assertEquals("a\r\nb\nc", env.text(note.id))
    }

    @Test
    fun `a text is saved one second after the last keystroke`() = test { env ->
        val note = env.create("a")
        val puts = env.storage.puts
        val screen = open(env, note.id)
        screen.type("b")
        advanceTimeBy(900)
        screen.type("c")
        advanceTimeBy(999)
        assertEquals(puts, env.storage.puts)
        advanceTimeBy(2)
        assertEquals(puts + 1, env.storage.puts)
        assertEquals("abc", env.text(note.id))
        assertFalse(screen.session.state.value.unsaved)
        assertEquals(1, env.services.sync.changes)
    }

    @Test
    fun `typing without a pause is saved every 5 seconds`() = test { env ->
        val note = env.create("")
        val puts = env.storage.puts
        val screen = open(env, note.id)
        repeat(100) {
            screen.type("x")
            advanceTimeBy(200)
        }
        assertTrue(env.text(note.id).length >= 75)
        assertTrue(env.storage.puts - puts in 3..4)
    }

    @Test
    fun `line endings and BOM are kept when the text is saved`() = test { env ->
        val note = env.create("\uFEFFa\r\nb")
        val screen = open(env, note.id)
        screen.type("\nc")
        assertTrue(screen.session.save())
        assertEquals("\uFEFFa\r\nb\r\nc", env.text(note.id))
    }

    @Test
    fun `closing the editor saves at once`() = test { env ->
        val note = env.create("a")
        val screen = open(env, note.id)
        screen.type("b")
        env.editors.close(screen.session)
        runCurrent()
        assertEquals("ab", env.text(note.id))
        assertNotEquals(screen.session, env.editors.open(note.id), "the old session has ended")
    }

    @Test
    fun `saves run one after another, also when storage is slow`() = test(Random(5)) { env ->
        val note = env.create("")
        val screen = open(env, note.id)
        advanceTimeBy(2_000)
        repeat(20) {
            screen.type("$it ")
            launch { screen.session.save() }
            advanceTimeBy(50)
        }
        assertTrue(screen.session.save())
        assertEquals(screen.text, env.text(note.id))
        assertEquals(1, env.notes.list().size, "no conflict copies")
    }

    // --- new notes -----------------------------------------------------------------------------------------------

    @Test
    fun `a new note is created with the first save and only once`() = test { env ->
        val screen = open(env, null)
        advanceTimeBy(5_000)
        assertEquals(emptyMap(), env.all())
        screen.type("a")
        advanceTimeBy(1_001)
        screen.type("b")
        advanceTimeBy(1_001)
        assertEquals(mapOf("New note.md" to "ab"), env.all())
        assertEquals(env.notes.list().single().id, screen.session.noteId)
    }

    @Test
    fun `an empty new note leaves nothing behind`() = test { env ->
        val screen = open(env, null)
        assertEquals(Deletion.Gone, screen.session.delete())
        env.editors.close(screen.session)
        runCurrent()
        assertEquals(emptyMap(), env.all())
        assertEquals(0, env.storage.puts)
    }

    @Test
    fun `a new note can get its name before anything is typed`() = test { env ->
        val screen = open(env, null)
        assertTrue(screen.session.rename("Plan.md"))
        assertEquals(emptyMap(), env.all())
        screen.type("a")
        screen.session.save()
        assertEquals(mapOf("Plan.md" to "a"), env.all())
    }

    // --- rename and delete ---------------------------------------------------------------------------------------

    @Test
    fun `the text is saved before the note is renamed or deleted`() = test { env ->
        val note = env.create("a")
        val screen = open(env, note.id)
        screen.type("b")
        assertTrue(screen.session.rename("Plan.md"))
        assertEquals(mapOf("Plan.md" to "ab"), env.all())
        assertEquals("Plan.md", screen.session.state.value.name)

        screen.type("c")
        val deleted = assertIs<Deletion.Done>(screen.session.delete())
        assertEquals(emptyMap(), env.all())
        env.notes.restore(assertNotNull(deleted.savedId))
        assertEquals(mapOf("Plan.md" to "abc"), env.all())
    }

    @Test
    fun `a note is not deleted or renamed when its text cannot be saved`() = test { env ->
        val note = env.create("a")
        val screen = open(env, note.id)
        screen.type("b")
        env.storage.diskFull = true
        assertNull(screen.session.delete())
        assertFalse(screen.session.rename("Plan.md"))
        assertEquals("Note.md", env.note(note.id).name)
        assertEquals("ab", screen.text)
    }

    @Test
    fun `a deleted note does not come back when the editor closes`() = test { env ->
        val note = env.create("a")
        val screen = open(env, note.id)
        screen.type("b")
        screen.session.delete()
        env.editors.close(screen.session)
        advanceTimeBy(60_000)
        assertEquals(emptyMap(), env.all())
    }

    @Test
    fun `a text typed after the deletion becomes a new note`() = test { env ->
        val note = env.create("a")
        val screen = open(env, note.id)
        screen.session.delete()
        screen.type("b")
        env.editors.close(screen.session)
        runCurrent()
        assertEquals(mapOf("Note.md" to "ab"), env.all())
    }

    @Test
    fun `a note deleted or renamed in the list takes the unsaved text of its editor along`() = test { env ->
        val note = env.create("a")
        val screen = open(env, note.id)
        screen.type("b")
        assertEquals("Plan.md", env.editors.rename(note, "Plan.md"))
        assertEquals(mapOf("Plan.md" to "ab"), env.all())
        screen.type("c")
        env.notes.restore(assertIs<Deletion.Done>(env.editors.delete(note)).savedId)
        assertEquals(mapOf("Plan.md" to "abc"), env.all())
    }

    // --- changes by sync -----------------------------------------------------------------------------------------

    @Test
    fun `a new text from sync is shown when nothing is unsaved`() = test { env ->
        val note = env.create("one two")
        val screen = open(env, note.id)
        screen.session.selectionStart = 7
        screen.session.selectionEnd = 7
        env.download(note.id, "zero one two")
        runCurrent()
        assertEquals("zero one two", screen.text)
        assertEquals(12, screen.cursor)
        screen.type("!")
        screen.session.save()
        assertEquals(mapOf("Note.md" to "zero one two!"), env.all())
    }

    @Test
    fun `an own save is not shown again`() = test { env ->
        val note = env.create("a")
        val screen = open(env, note.id)
        val shown = screen.shown
        screen.type("b")
        screen.session.save()
        screen.type("c")
        advanceTimeBy(5_000)
        assertEquals(shown, screen.shown)
    }

    @Test
    fun `a change by sync under an unsaved text makes a conflict copy, and the editor continues there`() = test { env ->
        val note = env.create("a")
        val screen = open(env, note.id)
        screen.type(" phone")
        env.download(note.id, "a drive")
        advanceTimeBy(1_001)
        val copy = "Note (conflict, Pixel 8, 2026-12-29 14-03).md"
        assertEquals(mapOf("Note.md" to "a drive", copy to "a phone"), env.all())
        val state = screen.session.state.value
        assertEquals(copy, state.name)
        assertEquals(EditorNotice.CONTINUES_IN_CONFLICT_COPY, state.notice)
        assertEquals(Mark.CONFLICT_PHONE, state.note?.mark)

        screen.type("!")
        screen.session.save()
        assertEquals(mapOf("Note.md" to "a drive", copy to "a phone!"), env.all())
    }

    @Test
    fun `a change by sync is shown after the unsaved change was taken back`() = test { env ->
        val note = env.create("a")
        val screen = open(env, note.id)
        screen.type("x")
        env.download(note.id, "drive")
        runCurrent()
        assertEquals("ax", screen.text)
        screen.replace(1, 2, "")
        runCurrent()
        assertEquals("drive", screen.text)
        advanceTimeBy(5_000)
        assertEquals(mapOf("Note.md" to "drive"), env.all())
    }

    @Test
    fun `text typed while a new version is being read is not replaced`() = test(Random(3)) { env ->
        val note = env.create("a")
        val screen = open(env, note.id)
        advanceTimeBy(2_000)
        env.download(note.id, "drive")
        runCurrent()   // the editor has started to read
        screen.type(" phone")
        advanceTimeBy(5_000)
        assertEquals("a phone", screen.text)
        assertEquals(setOf("drive", "a phone"), env.all().values.toSet())
    }

    @Test
    fun `unsaved text survives the removal of the note as a new note`() = test { env ->
        val note = env.create("a")
        val screen = open(env, note.id)
        screen.type("b")
        env.remove(note.id)
        advanceTimeBy(1_001)
        assertEquals(mapOf("Note.md" to "ab"), env.all())
        assertNotEquals(note.id, screen.session.noteId)
        assertEquals(EditorNotice.CONTINUES_IN_NEW_NOTE, screen.session.state.value.notice)
    }

    @Test
    fun `a removed note stays on the screen but is saved only when something is typed`() = test { env ->
        val note = env.create("a")
        val screen = open(env, note.id)
        env.remove(note.id)
        advanceTimeBy(5_000)
        assertTrue(screen.session.state.value.removed)
        assertEquals("a", screen.text)
        assertEquals(emptyMap(), env.all())
        screen.type("b")
        advanceTimeBy(1_001)
        assertEquals(mapOf("Note.md" to "ab"), env.all())
        assertFalse(screen.session.state.value.removed)
    }

    @Test
    fun `a rename by sync is shown`() = test { env ->
        val note = env.create("a")
        val screen = open(env, note.id)
        env.storage.transaction { put(note.copy(name = "Plan.md")) }
        runCurrent()
        assertEquals("Plan.md", screen.session.state.value.name)
    }

    // --- problems ------------------------------------------------------------------------------------------------

    @Test
    fun `a failed save keeps the text, says so and is tried again`() = test { env ->
        val note = env.create("a")
        val screen = open(env, note.id)
        env.storage.diskFull = true
        screen.type("b")
        advanceTimeBy(1_001)
        assertTrue(screen.session.state.value.saveFailed)
        assertTrue(screen.session.state.value.unsaved)
        assertEquals("ab", screen.text)
        assertEquals("a", env.text(note.id))
        env.storage.diskFull = false
        advanceTimeBy(30_001)
        assertFalse(screen.session.state.value.saveFailed)
        assertEquals("ab", env.text(note.id))
    }

    @Test
    fun `a text that could not be saved waits after the editor is closed`() = test { env ->
        val screen = open(env, null)
        screen.type("important")
        env.storage.diskFull = true
        env.editors.close(screen.session)
        runCurrent()
        assertEquals(listOf(screen.session), env.editors.stranded.value)

        val again = env.editors.open(null, screen.session.key)
        assertEquals(screen.session, again)
        assertEquals("important", again.text)
        assertEquals(emptyList(), env.editors.stranded.value)

        env.editors.close(again)
        env.storage.diskFull = false
        advanceTimeBy(60_000)
        assertEquals(mapOf("New note.md" to "important"), env.all())
        assertEquals(emptyList(), env.editors.stranded.value)
    }

    @Test
    fun `a damaged text is not editable and appears once sync has repaired it`() = test { env ->
        val note = env.create("text")
        env.storage.texts[note.text] = "tex".encodeToByteArray()
        val screen = open(env, note.id)
        assertEquals(EditorContent.Damaged, screen.session.state.value.content)
        assertEquals("Note.md", screen.session.state.value.name)

        env.storage.texts[note.text] = "text".encodeToByteArray()
        env.services.sync.status.value = env.services.sync.status.value.copy(lastRunAt = 1)
        runCurrent()
        assertEquals(EditorContent.Editable, screen.session.state.value.content)
        assertEquals("text", screen.text)
    }

    @Test
    fun `text typed over a version that turned out to be damaged is saved`() = test { env ->
        val note = env.create("a")
        val screen = open(env, note.id)
        env.storage.texts[note.text] = byteArrayOf(1)
        screen.type("b")
        assertTrue(screen.session.save())
        assertEquals("ab", env.text(note.id))
    }

    @Test
    fun `files that cannot be edited are only shown`() = test { env ->
        val note = env.notes.create("Old.txt", "привет".toByteArray(charset("windows-1251")))
        val state = open(env, note.id).session.state.value
        assertEquals(TextFormat.Reason.NOT_UTF8, (state.content as EditorContent.ReadOnly).reason)
    }

    @Test
    fun `a note that does not exist is missing`() = test { env ->
        assertEquals(EditorContent.Missing, open(env, "nothing").session.state.value.content)
    }

    // --- "Save" and "Don't save" -------------------------------------------------------------------------------------

    @Test
    fun `don't save gives the note its text from the last tap on save`() = test { env ->
        val note = env.create("a")
        val screen = open(env, note.id)
        screen.type("b")
        assertTrue(screen.session.state.value.changed)
        assertTrue(screen.session.accept())
        assertFalse(screen.session.state.value.changed)
        screen.type("c")
        advanceTimeBy(5_000)
        assertEquals("abc", env.text(note.id), "saved by itself")
        assertTrue(screen.session.state.value.changed)
        val discarded = assertNotNull(screen.session.discard())
        assertEquals("ab", env.text(note.id))
        assertEquals("ab", screen.text)
        assertFalse(screen.session.state.value.changed)
        env.notes.takeBack(discarded.savedId!!, discarded.text!!)
        advanceTimeBy(1_000)
        assertEquals("abc", env.text(note.id))
    }

    @Test
    fun `a text from Drive is the one to go back to`() = test { env ->
        val note = env.create("a")
        val screen = open(env, note.id)
        env.download(note.id, "from Drive")
        advanceTimeBy(1_000)
        assertFalse(screen.session.state.value.changed)
        screen.type("!")
        assertNotNull(screen.session.discard())
        assertEquals("from Drive", env.text(note.id))
    }

    @Test
    fun `nothing is discarded if it cannot be kept`() = test { env ->
        val note = env.create("a")
        val screen = open(env, note.id)
        screen.type("b")
        env.storage.diskFull = true
        assertEquals(null, screen.session.discard())
        assertEquals("ab", screen.text)
        assertFalse(screen.session.accept())
        assertTrue(screen.session.state.value.changed)
    }

    @Test
    fun `don't save after a change in Drive keeps both texts as they are`() = test { env ->
        val note = env.create("old")
        val screen = open(env, note.id)
        screen.type(" phone")
        env.download(note.id, "from Drive")
        assertEquals(null, screen.session.discard())
        assertEquals(setOf("from Drive", "old phone"), env.all().values.toSet())
    }

    @Test
    fun `don't save gives back the same bytes`() = test { env ->
        val note = env.create("a\r\nb\nc")
        val screen = open(env, note.id)
        for (word in listOf("x", "y")) {
            screen.type(word)
            advanceTimeBy(5_000)
            assertNotNull(screen.session.discard())
            assertEquals("a\r\nb\nc", env.text(note.id))
        }
    }

    @Test
    fun `don't save never empties a file that can only be shown`() = test { env ->
        env.selectFolder()
        val note = env.create("old")
        env.sync()
        val screen = open(env, note.id)
        screen.session.asks = true
        screen.type(" phone")
        advanceTimeBy(5_000)   // now the user is asked
        env.sync()
        val id = env.drive.ids.single()
        env.drive.write(id, "x".repeat(TextFormat.MAX_BYTES + 1))
        env.sync()
        advanceTimeBy(5_000)
        assertEquals(null, screen.session.discard())
        env.sync()
        assertEquals(TextFormat.MAX_BYTES + 1, env.drive.text(id).length)
    }

    @Test
    fun `there is no question about a note that is in the trash or was opened again`() = test { env ->
        env.selectFolder()
        val note = env.create("old")
        env.sync()
        val screen = open(env, note.id)
        screen.session.asks = true
        screen.type(" phone")
        advanceTimeBy(5_000)
        env.editors.close(screen.session)
        advanceTimeBy(5_000)
        val again = open(env, note.id)
        assertEquals(null, again.session.discard())
        again.type("!")
        advanceTimeBy(5_000)
        env.sync()
        env.drive.trash(env.drive.ids.single())
        env.sync()
        advanceTimeBy(5_000)
        assertTrue(again.session.state.value.removed)
        assertFalse(again.session.state.value.changed)
    }

    @Test
    fun `undo by hand after an autosave gives the file back`() = test { env ->
        env.selectFolder()
        val note = env.create("a\r\nb\nc\r\n")
        env.sync()
        val screen = open(env, note.id)
        screen.session.asks = true
        screen.type("x")
        advanceTimeBy(2_000)
        screen.replace(screen.text.length - 1, screen.text.length, "")
        advanceTimeBy(2_000)
        assertFalse(screen.session.state.value.changed)
        env.editors.close(screen.session)
        advanceTimeBy(2_000)
        env.sync()
        assertEquals("a\r\nb\nc\r\n", env.text(note.id), "file on phone")
        assertEquals("a\r\nb\nc\r\n", env.drive.text(env.drive.ids.single()), "file in Drive")
    }

    @Test
    fun `ctrl s without a change, then don't save`() = test { env ->
        val note = env.create("a\r\nb\nc\r\n")
        val screen = open(env, note.id)
        assertTrue(screen.session.accept())
        screen.type("x")
        advanceTimeBy(2_000)
        assertNotNull(screen.session.discard())
        assertEquals("a\r\nb\nc\r\n", env.text(note.id))
    }

    @Test
    fun `a key during don't save`() {
        for (seed in 0..40) for (at in listOf(1L, 50L, 150L, 300L, 500L, 700L)) test(Random(seed)) { env ->
            val note = env.create("old")
            val screen = open(env, note.id)
            advanceTimeBy(3_000)
            screen.session.asks = true
            screen.type(" phone")
            advanceTimeBy(5_000)
            val job = launch { screen.session.discard() }
            advanceTimeBy(at)
            screen.type("!")
            advanceTimeBy(20_000)
            job.join()
            assertEquals(1, env.all().size, "seed $seed at $at: ${env.all()} screen=${screen.text}")
        }
    }

    @Test
    fun `a key that arrives before the field is gone`() = test { env ->
        val note = env.create("old")
        val screen = open(env, note.id)
        val big = "x".repeat(TextFormat.MAX_BYTES + 1)
        env.download(note.id, big)
        runCurrent()
        assertTrue(screen.session.state.value.content is EditorContent.ReadOnly)
        screen.type("a")
        advanceTimeBy(3_000)
        assertEquals(big.length, env.text(note.id).length)
    }

    @Test
    fun `try again does not send before the answer`() = test { env ->
        val note = env.create("old")
        val screen = open(env, note.id)
        screen.session.asks = true
        env.storage.diskFull = true
        screen.type("x")
        advanceTimeBy(1_500)
        env.storage.diskFull = false
        val before = env.services.sync.changes
        screen.session.saveAgain()
        advanceTimeBy(1_000)
        assertTrue(screen.session.state.value.changed)
        assertEquals(before, env.services.sync.changes)
    }

    // --- everything together -------------------------------------------------------------------------------------

    /**
     * The real sync engine, slow storage, another device and a user who never deletes a word. Every word typed on
     * either side must be in a note, in the app trash or in Drive at the end.
     */
    @Test
    fun `no typed word disappears`() {
        var conflicts = 0
        var removals = 0
        var failures = 0
        var discarded = 0
        for (seed in 1..400) {
            val random = Random(seed)
            test(Random(seed)) { env ->
                env.selectFolder()
                val words = mutableListOf<String>()
                fun word(side: String) = "$side${words.size} ".also { words += it }
                fun String.insert(word: String) = split(" ").toMutableList()
                    .also { it.add(random.nextInt(it.size), word.trim()) }.joinToString(" ")

                val note = env.create(word("start"))
                env.sync()
                var screen = open(env, note.id)
                advanceTimeBy(1_000)
                repeat(60) {
                    when (random.nextInt(15)) {
                        in 0..4 -> if (screen.session.state.value.content == EditorContent.Editable) {
                            val new = screen.text.insert(word("phone"))
                            screen.text = new
                            screen.session.typed(new)
                        }
                        5 -> env.sync()
                        6 -> env.drive.ids.randomOrNull(random)?.let { env.drive.write(it, env.drive.text(it).insert(word("drive"))) }
                        7 -> if (random.nextInt(4) == 0) {
                            env.drive.ids.randomOrNull(random)?.let { env.drive.trash(it) }
                            removals++
                        }
                        8 -> env.storage.diskFull = !env.storage.diskFull && random.nextBoolean()
                        9 -> env.drive.offline = !env.drive.offline
                        10 -> if (random.nextInt(3) == 0) {
                            val id = screen.session.noteId
                            env.editors.close(screen.session)
                            if (random.nextBoolean()) advanceTimeBy(500)
                            screen = open(env, id)
                        }
                        11 -> if (random.nextInt(4) == 0) screen.session.rename("Name $it.md")
                        12 -> screen.session.asks = random.nextBoolean()
                        13 -> screen.session.accept()
                        14 -> screen.session.discard()?.let {
                            discarded++
                            val (id, text) = it.savedId to it.text
                            if (id != null && text != null && random.nextBoolean()) env.notes.takeBack(id, text)
                        }
                    }
                    if (screen.session.state.value.saveFailed) failures++
                    advanceTimeBy(random.nextLong(0, 1500))
                    if (screen.session.state.value.content == EditorContent.Editable) {
                        assertEquals(screen.session.text, screen.text, "seed $seed: the screen shows what is saved")
                    }
                }
                env.storage.diskFull = false
                env.drive.offline = false
                env.editors.close(screen.session)
                advanceTimeBy(120_000)
                assertEquals(emptyList(), env.editors.stranded.value)

                val rows = env.storage.rows.value
                conflicts += rows.notes.values.count { it.mark == Mark.CONFLICT_PHONE }
                val texts = (env.notes.list().map { it.text } + env.notes.saved().map { it.text }).toSet()
                val everything = (texts.map { env.notes.bytes(it).decodeToString() } + env.drive.all)
                    .flatMapTo(HashSet()) { it.split(" ") }
                val missing = words.map { it.trim() }.filter { it !in everything }
                assertEquals(emptyList(), missing, "seed $seed")
            }
        }
        println("conflict copies: $conflicts, files trashed: $removals, steps with a failed save: $failures, discarded: $discarded")
        assertTrue(conflicts > 100 && removals > 100 && failures > 100 && discarded > 100)
    }

    // --- a tap on a box in a widget ------------------------------------------------------------------------------

    /** The widget shows [seen]. The box is the first one before [entry]. */
    private suspend fun Env.tick(note: Note, seen: String, entry: String): Ticked {
        val bytes = seen.encodeToByteArray()
        storage.put(textHash(bytes), bytes)
        val shown = TextFormat.read(bytes)
        return editors.tick(note.id, textHash(bytes), shown.lastIndexOf('[', shown.indexOf(entry)) + 1)
    }

    @Test
    fun `a box is ticked without an editor, and the file keeps its format`() = test { env ->
        val seen = "\uFEFF- [ ] a\r\n- [ ] b\r\n"
        val note = env.create(seen)
        assertEquals(Ticked.DONE, env.tick(note, seen, "b"))
        assertEquals("\uFEFF- [ ] a\r\n- [x] b\r\n", env.text(note.id))
        assertEquals(1, env.services.sync.changes)
        // The widget still shows the old text.
        assertEquals(Ticked.DONE, env.tick(note, seen, "a"))
        assertEquals("\uFEFF- [x] a\r\n- [x] b\r\n", env.text(note.id))
        val puts = env.storage.puts
        assertEquals(Ticked.DONE, env.tick(note, seen, "a"))
        assertEquals("\uFEFF- [x] a\r\n- [x] b\r\n", env.text(note.id))
        assertEquals(puts + 1, env.storage.puts, "only the text that the widget showed")
        assertEquals(1, env.notes.list().size)
    }

    @Test
    fun `taps at the same time do not get in the way of each other`() {
        for (seed in 0 until 50) test(Random(seed)) { env ->
            val seen = "- [ ] a\n- [ ] b\n- [ ] c"
            val note = env.create(seen)
            val taps = listOf("a", "c", "b", "a").map { entry -> async { env.tick(note, seen, entry) } }
            assertEquals(List(4) { Ticked.DONE }, taps.map { it.await() })
            assertEquals(mapOf("Note.md" to "- [x] a\n- [x] b\n- [x] c"), env.all())
        }
    }

    @Test
    fun `an open editor shows the tick and can undo it`() = test { env ->
        val note = env.create("- [ ] a\n- [ ] b")
        val screen = open(env, note.id)
        screen.session.asks = true
        screen.type(" and more")
        // Not saved yet, and the widget does not know it.
        assertEquals(Ticked.DONE, env.tick(note, "- [ ] a\n- [ ] b", "a"))
        assertEquals("- [x] a\n- [ ] b and more", screen.text)
        assertEquals(screen.text, env.text(note.id))
        assertTrue(screen.session.state.value.changed, "the question about the typed words is still open")
        val undo = assertNotNull(screen.session.history.undo(screen.text))
        assertEquals("- [ ] a\n- [ ] b and more", screen.text.replaceRange(undo.start, undo.end, undo.text))
    }

    @Test
    fun `nobody is asked about a tick, and it survives when the changes are discarded`() = test { env ->
        val note = env.create("- [ ] a\r\n- [ ] b\n- [ ] c")
        val screen = open(env, note.id)
        screen.session.asks = true
        assertEquals(Ticked.DONE, env.tick(note, "- [ ] a\n- [ ] b\n- [ ] c", "a"))
        assertFalse(screen.session.state.value.changed)
        assertEquals(1, env.services.sync.changes)
        screen.type("!")
        assertTrue(screen.session.save())
        assertEquals(Ticked.DONE, env.tick(note, "- [ ] a\n- [ ] b\n- [ ] c", "b"))
        assertTrue(screen.session.state.value.changed)
        assertNotNull(screen.session.discard())
        assertEquals("- [x] a\n- [x] b\n- [ ] c", screen.text)
        assertEquals(screen.text, env.text(note.id))
    }

    @Test
    fun `a tick survives when changes in several places are discarded`() = test { env ->
        val note = env.create("- [ ] milk\n- [ ] eggs\n- [ ] tea\n- [ ] eggs")
        val screen = open(env, note.id)
        screen.session.asks = true
        screen.type("Shop\n", at = 0)
        screen.type("\n- [ ] new")
        assertTrue(screen.session.save())
        for (entry in listOf("tea", "eggs", "new")) assertEquals(Ticked.DONE, env.tick(note, screen.text, entry))
        assertEquals("Shop\n- [ ] milk\n- [x] eggs\n- [x] tea\n- [ ] eggs\n- [x] new", env.text(note.id))
        assertNotNull(screen.session.discard())
        assertEquals("- [ ] milk\n- [x] eggs\n- [x] tea\n- [ ] eggs", env.text(note.id))
    }

    @Test
    fun `a changed entry gets its text from before without the tick`() = test { env ->
        val note = env.create("- [ ] milk\n- [ ] eggs")
        val screen = open(env, note.id)
        screen.session.asks = true
        screen.type(" 2 l", at = 10)
        assertTrue(screen.session.save())
        assertEquals(Ticked.DONE, env.tick(note, screen.text, "milk"))
        assertNotNull(screen.session.discard())
        assertEquals("- [ ] milk\n- [ ] eggs", env.text(note.id))
    }

    @Test
    fun `a tap while the editor moves to a conflict copy never says that it worked`() {
        var moved = 0
        for (seed in 0 until 100) test(Random(seed)) { env ->
            val seen = "- [ ] a\n- [ ] b"
            val note = env.create(seen)
            val screen = open(env, note.id)
            advanceTimeBy(2_000)
            screen.type(" mine")
            env.download(note.id, "$seen\n- [ ] theirs")
            screen.session.saveSoon()
            advanceTimeBy(Random(seed).nextLong(0, 400))
            val answer = env.tick(note, seen, "a")
            if (answer == Ticked.CHANGED) moved++
            assertEquals(answer == Ticked.DONE, env.text(note.id).startsWith("- [x] a"), "seed $seed: $answer")
        }
        assertTrue(moved > 0)
    }

    @Test
    fun `a tick that failed does not come back after an undo`() {
        var undone = 0
        for (seed in 0 until 30) test(Random(seed)) { env ->
            val note = env.create("- [ ] a")
            val screen = open(env, note.id)
            screen.session.asks = true
            advanceTimeBy(2_000)
            env.storage.diskFull = true
            val tap = async { env.editors.tick(note.id, note.text, 3) }
            while (screen.text != "- [x] a" && !tap.isCompleted) advanceTimeBy(1)
            if (screen.text == "- [x] a") {
                val undo = assertNotNull(screen.session.history.undo(screen.text))
                screen.replace(undo.start, undo.end, undo.text)
                undone++
            }
            assertEquals(Ticked.FAILED, tap.await())
            env.storage.diskFull = false
            advanceTimeBy(120_000)
            assertFalse(screen.session.state.value.run { unsaved || saveFailed || changed }, "seed $seed")
            assertEquals("- [ ] a", env.text(note.id))
        }
        assertTrue(undone > 0)
    }

    @Test
    fun `with a full disk nothing changes, now or later`() = test { env ->
        val note = env.create("- [ ] a")
        env.storage.put(textHash("- [ ] a".encodeToByteArray()), "- [ ] a".encodeToByteArray())
        env.storage.diskFull = true
        assertEquals(Ticked.FAILED, env.editors.tick(note.id, note.text, 3))
        assertEquals(emptyList(), env.editors.stranded.value)
        env.storage.diskFull = false
        advanceTimeBy(120_000)
        assertEquals("- [ ] a", env.text(note.id))

        val screen = open(env, note.id)
        env.storage.diskFull = true
        assertEquals(Ticked.FAILED, env.editors.tick(note.id, note.text, 3))
        assertEquals("- [ ] a", screen.text)
        assertFalse(screen.session.state.value.run { unsaved || saveFailed || changed })
        assertFalse(screen.session.history.run { canUndo || canRedo })
        screen.type("bc")
        assertEquals(Ticked.FAILED, env.editors.tick(note.id, note.text, 3))
        env.storage.diskFull = false
        advanceTimeBy(120_000)
        assertEquals("- [ ] abc", env.text(note.id))
    }

    @Test
    fun `what is typed while a tick cannot be saved stays`() {
        for (seed in 0 until 100) test(Random(seed)) { env ->
            val note = env.create("- [ ] a")
            val screen = open(env, note.id)
            advanceTimeBy(2_000)
            env.storage.diskFull = true
            val tap = async { env.editors.tick(note.id, note.text, 3) }
            advanceTimeBy(Random(seed).nextLong(0, 1_500))
            screen.type("!")
            assertEquals(Ticked.FAILED, tap.await())
            env.storage.diskFull = false
            advanceTimeBy(120_000)
            assertEquals(screen.text, env.text(note.id))
            assertEquals("a!", screen.text.takeLast(2))
        }
    }

    @Test
    fun `a tick never makes a new note out of one that is gone or was changed`() = test { env ->
        val seen = "- [ ] a\n- [ ] b"
        val note = env.create(seen)
        env.download(note.id, "- [ ] b\n- [ ] a")
        assertEquals(Ticked.CHANGED, env.tick(note, seen, "a"))
        assertEquals(mapOf("Note.md" to "- [ ] b\n- [ ] a"), env.all())
        env.download(note.id, "- [ ] new\n- [ ] a\n- [ ] b")
        assertEquals(Ticked.DONE, env.tick(note, seen, "a"))
        assertEquals(mapOf("Note.md" to "- [ ] new\n- [x] a\n- [ ] b"), env.all())

        val screen = open(env, note.id)
        val current = env.text(note.id)
        env.notes.delete(note.id)
        assertEquals(Ticked.CHANGED, env.tick(note, current, "b"))
        assertEquals(emptyMap(), env.all())
        env.editors.close(screen.session)
        advanceTimeBy(60_000)
        assertEquals(Ticked.CHANGED, env.tick(note, current, "b"))
        assertEquals(emptyMap(), env.all())
        val saved = env.notes.saved().single { it.kind == Saved.Kind.DELETED_ON_PHONE }
        val restored = env.notes.restore(saved.id)!!
        assertEquals(Ticked.DONE, env.tick(restored, current, "b"))
        assertEquals("- [ ] new\n- [x] a\n- [x] b", env.text(restored.id))
    }

    @Test
    fun `a tick after a sync changed the open note keeps both texts`() = test { env ->
        val note = env.create("- [ ] a")
        val screen = open(env, note.id)
        screen.type(" mine")
        env.download(note.id, "- [ ] a theirs")
        assertEquals(Ticked.CHANGED, env.tick(note, "- [ ] a", "a"))
        advanceTimeBy(60_000)
        assertEquals(setOf("- [ ] a mine", "- [ ] a theirs"), env.all().values.toSet())
    }

    @Test
    fun `a file that the app must not write is not ticked`() = test { env ->
        val old = "- [ ] ".encodeToByteArray() + byteArrayOf(0xCC.toByte(), 0xEE.toByte())
        val note = env.notes.create("Old.md", old)
        assertEquals(Ticked.CHANGED, env.editors.tick(note.id, note.text, 3))
        assertContentEquals(old, env.notes.bytes(note.text))
        val damaged = env.create("- [ ] b", "Damaged.md")
        env.storage.texts[damaged.text] = "- [ ] c".encodeToByteArray()
        assertEquals(Ticked.CHANGED, env.editors.tick(damaged.id, damaged.text, 3))
        assertEquals(damaged, env.note(damaged.id))
        assertEquals(Ticked.CHANGED, env.editors.tick("nothing", note.text, 3))
        assertEquals(2, env.notes.list().size)
    }

    @Test
    fun `a ticked box reaches Drive, and a note received from another app still opens`() = test { env ->
        env.selectFolder()
        val note = env.create("- [ ] a")
        env.sync()
        assertEquals(Ticked.DONE, env.tick(note, "- [ ] a", "a"))
        env.sync()
        assertEquals(listOf("- [x] a"), env.drive.all)
        env.editors.receive("New.md", "- [ ] b")
        advanceTimeBy(10)
        val received = env.editors.received.value.single()
        val new = env.note(received.noteId!!)
        assertEquals(Ticked.DONE, env.tick(new, "- [ ] b", "b"))
        advanceTimeBy(10_000)
        assertEquals(listOf(received), env.editors.received.value)
        assertEquals("- [x] b", received.text)
        // The screen that comes now gets the same session, and the next note can come after it.
        assertEquals(received, env.editors.open(received.noteId, received.key))
        assertEquals(emptyList(), env.editors.received.value)
    }
}
