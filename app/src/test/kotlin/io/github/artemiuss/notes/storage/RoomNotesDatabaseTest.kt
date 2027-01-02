package io.github.artemiuss.notes.storage

import android.content.Context
import android.database.SQLException
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import io.github.artemiuss.notes.DriveFolder
import io.github.artemiuss.notes.sync.Base
import io.github.artemiuss.notes.sync.Event
import io.github.artemiuss.notes.sync.Link
import io.github.artemiuss.notes.sync.Mark
import io.github.artemiuss.notes.sync.Note
import io.github.artemiuss.notes.sync.Notes
import io.github.artemiuss.notes.sync.Pending
import io.github.artemiuss.notes.sync.Saved
import io.github.artemiuss.notes.sync.Tx
import io.github.artemiuss.notes.sync.textHash
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RoomNotesDatabaseTest {
    @get:Rule
    val directory = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var database: RoomNotesDatabase

    @Before
    fun open() {
        database = RoomNotesDatabase(context)
    }

    @After
    fun close() = background { database.close() }

    private fun reopen() {
        close()
        open()
    }

    private fun <T> tx(block: Tx.() -> T): T = background { database.transaction(block) }

    private fun sql(statement: String) = background { database.room.openHelper.writableDatabase.execSQL(statement) }

    private fun <T> Flow<T>.now(): T = runBlocking(Dispatchers.IO) { withTimeout(30_000) { first() } }

    private suspend fun <T> ReceiveChannel<T>.until(expected: T) = withTimeout(30_000) {
        do { val state = receive() } while (state != expected)
    }

    // --- round trips ---------------------------------------------------------------------------------------------

    private val hash = "0123456789abcdef0123456789abcdef"
    private val oddName = " \"Ёжик\", [1,2]\n\u0000\t\\ 🙂'; DROP TABLE notes;-- .md"
    private val note = Note("n", "Name.md", hash, 1)

    @Test
    fun `every kind of note comes back exactly`() {
        val links = listOf(
            null,
            Link("F1", Base("Old.md", "a".repeat(32), "r1")),
            Link("", Base(oddName, "", null)),
        )
        val pendings = listOf(
            null,
            Pending.Create("F2", oddName, emptyList()),
            Pending.Create("F2", "New.md", listOf("b", "a", "b")),
            Pending.Update(emptyList(), emptySet()),
            Pending.Update(listOf("b", "a", "b"), setOf("r2", "r1", "with , and \" and \\"), refusals = 4),
            Pending.Trash,
            Pending.Rename(oddName),
        )
        val notes = mutableListOf<Note>().apply {
            for (link in links) for (pending in pendings) for (mark in listOf(null) + Mark.entries) {
                for (deleted in listOf(false, true)) {
                    add(Note("n$size", oddName, hash, Long.MIN_VALUE + size, link, pending, deleted, mark))
                }
            }
        }
        for (unseen in Mark.entries.filter { !it.isAboutFile }) for (mark in Mark.entries.filter { it.isAboutFile }) {
            notes += Note("n${notes.size}", "x.md", hash, 1, mark = mark, unseen = unseen)
        }
        tx { notes.forEach { put(it) } }
        assertEquals<List<Note>>(notes, tx { notes() })
        reopen()
        assertEquals(notes, tx { notes() })
        assertEquals(notes, tx { notes.map { note(it.id) } })
        assertEquals(notes.filter { !it.deleted }, database.notes.now())
    }

    @Test
    fun `a note is replaced as a whole`() {
        val full = note.copy(
            link = Link("F", Base("B.md", hash, "r")), mark = Mark.RECOVERED,
            pending = Pending.Update(listOf("a"), setOf("r"), 2),
        )
        tx { put(full) }
        tx { put(note.copy(id = "other")) }
        tx { put(note) }
        assertEquals(listOf(note, note.copy(id = "other")), tx { notes() })
        tx { removeNote("n"); removeNote("unknown") }
        assertNull(tx { note("n") })
        assertEquals(listOf("other"), tx { notes().map { it.id } })
    }

    @Test
    fun `every kind of saved text comes back exactly`() {
        val saved = Saved.Kind.entries.mapIndexed { i, kind ->
            Saved("s$i", kind, "n$i", oddName, hash, savedAt = 100L + i, age = i * 7L, agedAt = Long.MAX_VALUE - i)
        } + Saved("last", Saved.Kind.OVERWRITTEN, "n", "", "", 5)
        tx { saved.forEach { put(it) } }
        reopen()
        assertEquals(saved, tx { saved() })
        assertEquals(saved.sortedByDescending { it.savedAt }, database.saved.now())
        tx { put(saved[0].copy(age = 99, agedAt = 98)); removeSaved("s1") }
        assertEquals(listOf(saved[0].copy(age = 99, agedAt = 98)) + saved.drop(2), tx { saved() })
    }

    @Test
    fun `every kind of event comes back exactly, the last one first`() {
        val events = Event.Kind.entries.flatMapIndexed { i, kind ->
            listOf(Event(-i.toLong(), kind), Event(i.toLong(), kind, oddName, "detail \u0000 $i"))
        }
        tx { events.forEach { log(it) } }
        reopen()
        assertEquals(events.reversed(), database.events.now())
    }

    @Test
    fun `the log keeps the newest 500 events`() {
        fun event(i: Int) = Event(0, Event.Kind.UPLOADED, "$i")
        tx { repeat(499) { log(event(it)) } }
        assertEquals(499, database.events.now().size)
        tx { log(event(499)) }
        assertEquals(500, database.events.now().size)
        tx { (500 until 1203).forEach { log(event(it)) } }
        reopen()
        tx { log(event(1203)) }
        assertEquals((1203 downTo 704).map { event(it) }, database.events.now())
    }

    @Test
    fun `the folder and its name`() {
        assertNull(tx { folderId })
        assertNull(background { database.folder() })
        tx { folderId = "A" }
        assertEquals(StoredFolder("A", null), background { database.folder() })

        background { database.rememberFolderName(DriveFolder("A", "Notes")) }
        background { database.rememberFolderName(DriveFolder("B", oddName)) }
        assertEquals(StoredFolder("A", "Notes"), background { database.folder() })
        tx { folderId = "A" }
        assertEquals(StoredFolder("A", "Notes"), background { database.folder() })

        background { database.rememberFolderName(DriveFolder("B", oddName)) }
        tx { folderId = "B" }
        reopen()
        assertEquals("B", tx { folderId })
        assertEquals(StoredFolder("B", oddName), background { database.folder() })

        tx { folderId = "A" }
        assertEquals(StoredFolder("A", null), background { database.folder() })
        tx { folderId = null }
        assertNull(tx { folderId })
        assertNull(background { database.folder() })
    }

    // --- transactions --------------------------------------------------------------------------------------------

    private val everything: Tx.() -> Unit = {
        folderId = "new"
        put(note.copy(name = "changed"))
        put(note.copy(id = "new"))
        removeNote("gone")
        put(Saved("s", Saved.Kind.OVERWRITTEN, "n", "x", hash, 1))
        log(Event(1, Event.Kind.FAILED))
    }

    private fun state() = tx { Triple(folderId, notes(), saved()) } to database.events.now()

    @Test
    fun `any exception or error undoes the whole transaction`() {
        tx { folderId = "old"; put(note); put(note.copy(id = "gone")) }
        val before = state()
        for (problem in listOf(IllegalStateException("x"), IOException("x"), StackOverflowError("x"))) {
            val thrown = assertFailsWith<Throwable> { tx { everything(); throw problem } }
            assertEquals(problem, thrown)
            assertEquals(before, state())
        }
        reopen()
        assertEquals(before, state())
        tx(everything)
        assertEquals("new", tx { folderId })
    }

    @Test
    fun `a transaction sees its own changes and returns any result`() {
        assertEquals("changed", tx { everything(); note("n")?.name })
        assertNull(tx { null })
    }

    @Test
    fun `a transaction inside another one is refused`() {
        assertFailsWith<IllegalStateException> { tx { put(note); database.transaction { } } }
        assertFailsWith<IllegalStateException> { tx { put(note); database.folder() } }
        assertEquals(emptyList(), tx { notes() })
    }

    @Test
    fun `a transaction cannot be used later or by another thread`() {
        val old = tx { this }
        assertFailsWith<IllegalStateException> { background { old.put(note) } }
        tx {
            val current = this
            assertFailsWith<IllegalStateException> { background { current.put(note) } }
        }
        assertEquals(emptyList(), tx { notes() })
    }

    @Test
    fun `the main thread is refused`() {
        assertFailsWith<IllegalStateException> { database.transaction { put(note) } }
        assertEquals(emptyList(), tx { notes() })
    }

    @Test
    fun `transactions of several threads do not mix`() {
        tx { put(note.copy(editedAt = 0)) }
        val running = AtomicInteger()
        val problems = AtomicInteger()
        val threads = (1..8).map { number ->
            thread {
                repeat(40) { round ->
                    try {
                        database.transaction {
                            if (running.incrementAndGet() != 1) problems.incrementAndGet()
                            val old = note("n")!!
                            put(old.copy(editedAt = old.editedAt + 1))
                            put(note.copy(id = "$number-$round"))
                            running.decrementAndGet()
                            if (round % 4 == 3) error("undo")
                        }
                    } catch (e: IllegalStateException) {
                        if (e.message != "undo") problems.incrementAndGet()
                    }
                }
            }
        }
        background { threads.forEach { it.join() } }
        assertEquals(0, problems.get())
        assertEquals(8 * 30L, tx { note("n")!!.editedAt })
        assertEquals(8 * 30 + 1, tx { notes().size })
    }

    @Test
    fun `a full disk undoes the transaction even if the error is caught`() {
        tx { put(note) }
        val before = state()
        val pages = background { database.room.openHelper.writableDatabase.pragma("page_count") }
        background { database.room.openHelper.writableDatabase.pragma("max_page_count = $pages") }
        val large = "x".repeat(200_000)
        val thrown = assertFailsWith<IOException> { tx { put(note.copy(id = "2", name = large)) } }
        assertFalse(large in thrown.stackTraceToString())
        assertFailsWith<IOException> {
            tx {
                put(note.copy(name = "before"))
                assertFailsWith<SQLException> { put(note.copy(id = "2", name = large)) }
                assertFailsWith<SQLException> { put(note.copy(name = "after")) }
            }
        }
        assertEquals(before, state())
        background { database.room.openHelper.writableDatabase.pragma("max_page_count = 100000") }
        tx { put(note.copy(id = "2", name = large)) }
        assertEquals(2, tx { notes().size })
    }

    // --- the file ------------------------------------------------------------------------------------------------

    @Test
    fun `commits are durable`() {
        repeat(2) {
            tx(everything)
            val helper = database.room.openHelper.writableDatabase
            assertEquals("truncate", background { helper.pragma("journal_mode") })
            assertEquals("2", background { helper.pragma("synchronous") })
            assertFalse(helper.isWriteAheadLoggingEnabled)
            val file = context.getDatabasePath("notes.db")
            assertTrue(file.exists())
            assertFalse(file.resolveSibling("notes.db-wal").exists())
            reopen()
        }
    }

    @Test
    fun `a damaged file is kept and no text is removed`() {
        val texts = FileTextStore(directory.root)
        val bytes = "text".encodeToByteArray()
        val created = background { Notes(database, texts, PhoneEnvironment(context)).create("A", bytes) }
        background { database.close() }
        val file = context.getDatabasePath("notes.db")
        val garbage = ByteArray(file.length().toInt()) { (it * 31).toByte() }
        file.writeBytes(garbage)

        open()
        assertFailsWith<IOException> { tx { notes() } }
        assertFailsWith<IOException> { background { Notes(database, texts, PhoneEnvironment(context)).cleanUp() } }
        assertFailsWith<IOException> { database.notes.now() }
        assertContentEquals(garbage, file.readBytes())
        assertContentEquals(bytes, texts.get(created.text))
    }

    @Test
    fun `a damaged page found later does not delete the file`() {
        tx { repeat(300) { put(note.copy(id = "$it", name = "x".repeat(500))) } }
        background { database.close() }
        val file = context.getDatabasePath("notes.db")
        val damaged = file.readBytes().also { it.fill(0x5A, 4096 * 6, it.size) }
        file.writeBytes(damaged)
        open()
        assertFailsWith<IOException> { tx { notes() } }
        assertTrue(file.exists())
        assertEquals(damaged.size.toLong(), file.length())
        assertFailsWith<IOException> { tx { notes() } }
    }

    @Test
    fun `a database of a newer version is refused and kept`() {
        tx { put(note) }
        sql("PRAGMA user_version = 3")
        background { database.close() }
        open()
        assertFailsWith<IOException> { tx { notes() } }
        assertFailsWith<IOException> { runBlocking(Dispatchers.IO) { database.notes.first() } }
        background { database.close() }
        SQLiteDatabase.openDatabase(
            context.getDatabasePath("notes.db").path, null, SQLiteDatabase.OPEN_READWRITE,
        ).use { it.version = 2 }
        open()
        assertEquals(listOf(note), tx { notes() })
    }

    /** As the versions up to 0.4.2 have written it, from the schema that was exported then. */
    @Test
    fun `a database of version 1 keeps everything`() {
        background { database.close() }
        val schema = JSONObject(File("schemas/io.github.artemiuss.notes.storage.NotesRoom/1.json").readText()).getJSONObject("database")
        val file = context.getDatabasePath("notes.db").apply { delete(); parentFile!!.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { old ->
            val entities = schema.getJSONArray("entities")
            for (i in 0 until entities.length()) entities.getJSONObject(i).let {
                old.execSQL(it.getString("createSql").replace("\${TABLE_NAME}", it.getString("tableName")))
            }
            val setup = schema.getJSONArray("setupQueries")
            for (i in 0 until setup.length()) old.execSQL(setup.getString(i))
            old.execSQL(
                "INSERT INTO notes VALUES ('a', 'A.md', '$hash', 7, 0, 'CONFLICT_DRIVE', 'F', 'A.md', '$hash', 'r', " +
                    "'UPDATE', NULL, NULL, '[\"$hash\"]', '[\"r\"]', 2)",
            )
            old.execSQL("INSERT INTO notes (id, name, text, editedAt, deleted, mark) VALUES ('b', 'B.md', '$hash', 8, 1, 'NOT_IN_DRIVE')")
            old.execSQL("INSERT INTO saved VALUES ('s', 'OVERWRITTEN', 'a', 'A.md', '$hash', 5, 6, 7)")
            old.execSQL("INSERT INTO events (at, kind, noteName) VALUES (9, 'UPLOADED', 'A.md')")
            old.execSQL("INSERT INTO folder VALUES (0, 'folder')")
            old.execSQL("INSERT INTO folder_names VALUES ('folder', 'notes')")
            old.version = 1
        }
        open()
        val base = Link("F", Base("A.md", hash, "r"))
        val notes = listOf(
            Note("a", "A.md", hash, 7, base, Pending.Update(listOf(hash), setOf("r"), 2), mark = Mark.CONFLICT_DRIVE),
            Note("b", "B.md", hash, 8, deleted = true, mark = Mark.NOT_IN_DRIVE),
        )
        repeat(2) {
            assertEquals(notes, tx { notes() })
            assertEquals(listOf(Saved("s", Saved.Kind.OVERWRITTEN, "a", "A.md", hash, 5, 6, 7)), tx { saved() })
            assertEquals(listOf(Event(9, Event.Kind.UPLOADED, "A.md")), database.events.now())
            assertEquals(StoredFolder("folder", "notes"), background { database.folder() })
            reopen()
        }
    }

    @Test
    fun `unknown values are errors`() {
        val update = note.copy(
            link = Link("F", Base("B.md", hash, "r")),
            pending = Pending.Update(listOf("secret"), setOf("r")),
        )
        val changes = listOf(
            "mark = 'SEEN'", "mark = ''", "mark = 'recovered'", "pending = 'MOVE'", "pending = NULL", "pending = 'TRASH'", "pending = 'RENAME'",
            "pending = 'CREATE'", "pendingSent = NULL", "pendingSent = '[secret'", "pendingSent = '{}'", "pendingSent = ''",
            "pendingSent = '[null]'", "pendingKnownRevisions = NULL", "pendingRefusals = NULL", "pendingName = 'x'",
            "fileId = NULL", "baseName = NULL", "baseText = NULL", "unseen = 'RECOVERED'", "mark = 'NOT_IN_DRIVE', unseen = 'X'",
            "mark = 'NOT_IN_DRIVE', unseen = 'REMOVAL_ASKED'",
        )
        for (change in changes) {
            tx { put(update) }
            sql("UPDATE notes SET $change")
            val thrown = assertFailsWith<DamagedDatabaseException>(change) { tx { notes() } }
            assertFalse("secret" in thrown.stackTraceToString())
            assertFailsWith<DamagedDatabaseException>(change) { tx { note("n") } }
            assertFailsWith<DamagedDatabaseException>(change) { database.notes.now() }
        }
        tx { put(Saved("s", Saved.Kind.OVERWRITTEN, "n", "x", hash, 1)); log(Event(1, Event.Kind.FAILED)) }
        sql("UPDATE saved SET kind = 'X'")
        sql("UPDATE events SET kind = 'X'")
        assertFailsWith<DamagedDatabaseException> { tx { saved() } }
        assertFailsWith<DamagedDatabaseException> { database.saved.now() }
        assertFailsWith<DamagedDatabaseException> { database.events.now() }
    }

    // --- flows ---------------------------------------------------------------------------------------------------

    @Test
    fun `flows give the current state and then every change`() = runBlocking(Dispatchers.IO) {
        val notes = database.notes.buffer(Channel.UNLIMITED).produceIn(this)
        val saved = database.saved.buffer(Channel.UNLIMITED).produceIn(this)
        val events = database.events.buffer(Channel.UNLIMITED).produceIn(this)
        withTimeout(30_000) {
            assertEquals(emptyList(), notes.receive())
            assertEquals(emptyList(), saved.receive())
            assertEquals(emptyList(), events.receive())
        }
        val entry = Saved("s", Saved.Kind.OVERWRITTEN, "n", "x", hash, 1)
        val event = Event(1, Event.Kind.FAILED)
        database.transaction { put(note); put(entry); log(event) }
        notes.until(listOf(note))
        saved.until(listOf(entry))
        events.until(listOf(event))
        database.transaction { put(note.copy(deleted = true)); removeSaved("s") }
        notes.until(emptyList())
        saved.until(emptyList())
        notes.cancel()
        saved.cancel()
        events.cancel()
    }

    @Test
    fun `flows show only finished transactions`() = runBlocking(Dispatchers.IO) {
        database.transaction { put(note.copy(id = "a", editedAt = 0)); put(note.copy(id = "b", editedAt = 0)) }
        val states = database.notes.buffer(Channel.UNLIMITED).produceIn(this)
        fun change(round: Long) = database.transaction {
            put(note.copy(id = "a", editedAt = round))
            Thread.sleep(1)
            put(note.copy(id = "b", editedAt = if (round % 2 == 0L) round else -1))
            check(round % 2 == 0L)
        }
        for (round in 1L..100L) {
            if (round % 2 == 0L) change(round) else assertFailsWith<IllegalStateException> { change(round) }
        }
        withTimeout(30_000) {
            do {
                val state = states.receive()
                assertEquals(2, state.size)
                assertEquals(state[0].editedAt, state[1].editedAt)
                assertEquals(0, state[0].editedAt % 2)
            } while (state[0].editedAt != 100L)
        }
        states.cancel()
    }

    // --- with the real notes -------------------------------------------------------------------------------------

    @Test
    fun `notes survive closing the app`() {
        val texts = FileTextStore(directory.root)
        fun notes() = Notes(database, texts, PhoneEnvironment(context))
        val first = background { notes().create("Список", "one".encodeToByteArray()) }
        reopen()
        background { notes().save(first.id, first.text, "two".encodeToByteArray(), first.name) }
        reopen()
        val opened = assertNotNull(background { notes().open(first.id) })
        assertEquals("two", opened.bytes.decodeToString())
        background { notes().cleanUp() }
        assertEquals(setOf(textHash("two".encodeToByteArray())), texts.hashes())
    }
}
