package io.github.artemiuss.notes.ui

import io.github.artemiuss.notes.sync.Deletion
import io.github.artemiuss.notes.sync.SyncEngine
import kotlin.coroutines.CoroutineContext
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * Everything that can happen to an open note, in any order and during any write: typing, undo, the answers to "Save the
 * changes?", taps in a widget, deletions, a second screen, sync, a full disk. In the end, the disk has what the screen shows,
 * the editor says so, and nothing is left over. `no typed word disappears` in [EditorSessionTest] looks at the texts that are
 * not on the screen any more.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class EditorFuzzTest {
    private class Field(val session: EditorSession) : EditorSession.Screen {
        var text = ""

        init {
            session.attach(this)
        }

        override fun show(text: String, selectionStart: Int, selectionEnd: Int) {
            this.text = text
        }

        fun replace(start: Int, end: Int, new: String, record: Boolean = true) {
            if (record) session.history.record(start, text.substring(start, end), new)
            text = text.replaceRange(start, end, new)
            session.typed(text, this)
        }

        fun replace(edit: Edit) = replace(edit.start, edit.end, edit.text, record = false)
    }

    private inner class Run(private val test: TestScope, private val seed: Int, private val problems: MutableMap<String, MutableList<String>>) {
        private val random = Random(seed)
        private val done = mutableListOf<String>()
        private val main = StandardTestDispatcher(test.testScheduler)
        private val scope = CoroutineScope(SupervisorJob() + main)

        /** Every call takes a different time, so that the user can do something before, during and after it. */
        private val slow = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                scope.launch {
                    delay(random.nextLong(0, 300))
                    block.run()
                }
            }
        }
        private val services = FakeServices(scope)
        private val notes = services.notes
        private val storage = services.storage
        private val drive = InMemoryDrive()
        private val engine = SyncEngine(notes, drive)
        private val editors = Editors(services, main, slow)

        private lateinit var field: Field
        private val session get() = field.session
        private val editable get() = session.state.value.content == EditorContent.Editable

        /** What "Don't save" has to give back: the note with the text that the user has agreed to, and its file. */
        private inner class Agreed(val noteId: String, val text: String, val file: ByteArray)

        private var agreed: Agreed? = null

        /** Something else than the user's own typing has changed what "Don't save" gives back. */
        private var unsure = false

        /** How many actions have not ended yet. */
        private var running = 0

        /** How often sync had been told about changes when it last ran. */
        private var told = -1

        private fun problem(kind: String, detail: String = "") {
            problems.getOrPut(kind) { mutableListOf() } += "seed $seed, after ${done.takeLast(12)}: $detail"
        }

        private fun stored() = notes.list().find { it.id == session.noteId }

        private fun file() = (1..3).joinToString("") {
            (if (random.nextBoolean()) "- [ ] " else "") + "w${random.nextInt(1000)}" + if (random.nextBoolean()) "\r\n" else "\n"
        }

        private fun remember() {
            val state = session.state.value
            if (state.changed || session.unsaved || !editable) return
            val note = stored() ?: return
            val bytes = notes.bytes(note.text)
            if (TextFormat.read(bytes) != session.text) return
            agreed = Agreed(note.id, session.text, bytes)
            if (running == 0) unsure = false
        }

        /** Not awaited, so the next steps happen during it. */
        private fun meanwhile(action: suspend () -> Unit) {
            running++
            test.launch {
                action()
                running--
            }
        }

        suspend fun run() {
            storage.transaction { folderId = InMemoryDrive.FOLDER }
            val note = notes.create("N.md", file().encodeToByteArray())
            engine.run()
            field = Field(editors.open(note.id))
            test.advanceTimeBy(2_000)
            session.asks = true
            remember()
            repeat(40) {
                step(it)
                test.advanceTimeBy(random.nextLong(0, 1_500))
                remember()
                if (editable && field.text != session.text) problem("the screen shows another text")
            }
            storage.diskFull = false
            test.advanceTimeBy(120_000)
            checkOpen()
            editors.close(session)
            test.advanceTimeBy(120_000)
            checkClosed(session)
            scope.cancel()
        }

        private suspend fun step(number: Int) {
            val shown = session
            when (random.nextInt(21)) {
                in 0..3 -> if (editable) {
                    done += "type"
                    val at = random.nextInt(field.text.length + 1)
                    field.replace(at, at, listOf("x", "\n", "- [ ] q\n").random(random))
                }
                4 -> if (editable && field.text.isNotEmpty()) {
                    done += "remove"
                    val start = random.nextInt(field.text.length)
                    field.replace(start, minOf(start + random.nextInt(6), field.text.length), "")
                }
                5, 6 -> if (editable && shown.history.canUndo) {
                    done += "undo"
                    shown.history.undo(field.text)?.let(field::replace) ?: problem("nothing to undo")
                }
                7 -> if (editable && shown.history.canRedo) {
                    done += "redo"
                    shown.history.redo(field.text)?.let(field::replace) ?: problem("nothing to redo")
                }
                8 -> {
                    done += "sync"
                    told = if (storage.diskFull) -1 else services.sync.changes
                    engine.run()
                }
                9 -> drive.ids.randomOrNull(random)?.let {
                    done += "edit in Drive"
                    drive.write(it, file())
                }
                10 -> {
                    storage.diskFull = !storage.diskFull && random.nextBoolean()
                    done += "disk full: ${storage.diskFull}"
                }
                11 -> {
                    done += "save"
                    if (random.nextBoolean()) shown.accept() else {
                        agreed = null   // [remember] may not see in time what it was
                        meanwhile { shown.accept() }
                    }
                }
                12 -> if (random.nextBoolean()) discard()
                13 -> if (seed % 2 == 0) stored()?.let { note ->
                    val text = TextFormat.read(notes.bytes(note.text))
                    val at = text.indexOf("[ ]")
                    if (at < 0) return@let
                    done += "tick"
                    unsure = true
                    meanwhile { editors.tick(note.id, note.text, at + 1) }
                }
                14 -> if (random.nextInt(3) == 0) {
                    done += "reopen"
                    val (id, key) = shown.noteId to shown.key
                    shown.detach(field)
                    editors.close(shown)
                    if (random.nextBoolean()) test.advanceTimeBy(random.nextLong(2_000))
                    field = Field(editors.open(id, key))
                    session.asks = random.nextBoolean()
                }
                15 -> if (random.nextInt(3) == 0) {
                    done += "rename"
                    meanwhile { shown.rename("R$number.md") }
                }
                16 -> if (random.nextInt(4) == 0) drive.ids.randomOrNull(random)?.let {
                    done += "trash in Drive"
                    drive.trash(it)
                }
                17 -> {
                    done += "don't save, meanwhile"
                    unsure = true
                    meanwhile {
                        val discarded = shown.discard() ?: return@meanwhile
                        if (random.nextBoolean()) return@meanwhile
                        val (id, text) = discarded.savedId to discarded.text
                        if (id != null && text != null) notes.takeBack(id, text).also { services.sync.noteChanged() }
                        else restore(discarded.deleted)
                    }
                }
                18 -> if (random.nextInt(3) == 0) {
                    done += "delete"
                    unsure = true
                    val note = stored()
                    meanwhile {
                        val deletion = if (note != null && random.nextBoolean()) editors.delete(note) else shown.delete()
                        delay(random.nextLong(1_000))
                        if (random.nextBoolean()) restore(deletion)
                    }
                }
                19 -> {
                    done += "second screen"
                    val second = editors.open(shown.noteId, shown.key)
                    if (second !== shown) problem("two sessions of one note")
                    val other = Field(second)
                    meanwhile {
                        delay(random.nextLong(1_000))
                        if (second.state.value.content == EditorContent.Editable) {
                            if (other.text != second.text) problem("the second screen shows another text")
                            if (random.nextBoolean()) {
                                if (second === session) remember()   // before it is a changed text
                                other.replace(0, 0, "y")
                            }
                        }
                        second.detach(other)
                        editors.close(second)
                    }
                }
                20 -> {
                    done += "leave the app"
                    shown.saveSoon()
                }
            }
        }

        private suspend fun discard() {
            done += "don't save"
            val before = agreed
            val discarded = session.discard() ?: return
            val now = stored()
            if (discarded.deleted != null || before == null || now == null) return
            if (unsure || session.unsaved || before.noteId != now.id) return
            if (before.text != session.text) problem("don't save gives back another text", "${before.text} / ${session.text}")
            else if (!before.file.contentEquals(notes.bytes(now.text))) problem("don't save gives back another file")
        }

        private fun restore(deletion: Deletion?) {
            if (deletion !is Deletion.Done) return
            notes.restore(deletion.savedId)
            services.sync.noteChanged()
        }

        private fun checkOpen() {
            val state = session.state.value
            if (session.unsaved) problem("nobody saves the text")
            if (state.unsaved) problem("says that it is not saved")
            if (state.saveFailed) problem("says that saving failed")
            val note = stored()
            if (note == null) {
                if (!state.removed && session.noteId != null) problem("does not say that the note is gone")
                return
            }
            if (state.note != note) problem("has another version of the note", "${state.note} / $note")
            if (state.removed) problem("says that the note is gone")
            val text = TextFormat.read(notes.bytes(note.text))
            if (editable && text != session.text) problem("the disk has another text", "$text / ${session.text}")
        }

        private fun checkClosed(closed: EditorSession) {
            if (editors.stranded.value.isNotEmpty()) problem("says that a closed editor could not be saved")
            if (closed.noteId != null && editors.open(closed.noteId) === closed) problem("the closed session has not ended")
            if (services.sync.changes != told) return
            val unsent = storage.rows.value.notes.values.filter {
                it.deleted || it.link?.base?.text != it.text || it.link?.base?.name != it.name
            }
            if (unsent.isNotEmpty()) problem("sync was not told", "$unsent")
        }
    }

    @Test
    fun `what the editor shows and says is true`() {
        val problems = sortedMapOf<String, MutableList<String>>()
        for (seed in 1..SEEDS) runTest { Run(this, seed, problems).run() }
        val report = problems.entries.joinToString("\n") { (kind, found) -> "$kind, ${found.size} times:\n  " + found.take(3).joinToString("\n  ") }
        assertEquals("", report)
    }

    private companion object {
        const val SEEDS = 1_500
    }
}
