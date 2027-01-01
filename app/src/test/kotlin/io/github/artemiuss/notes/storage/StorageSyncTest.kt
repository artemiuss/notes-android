package io.github.artemiuss.notes.storage

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.artemiuss.notes.sync.Drive
import io.github.artemiuss.notes.sync.DriveException
import io.github.artemiuss.notes.sync.Mark
import io.github.artemiuss.notes.sync.Notes
import io.github.artemiuss.notes.sync.Pending
import io.github.artemiuss.notes.sync.RemoteFile
import io.github.artemiuss.notes.sync.RemoteRevision
import io.github.artemiuss.notes.sync.Saved
import io.github.artemiuss.notes.sync.SyncEngine
import io.github.artemiuss.notes.sync.SyncResult
import io.github.artemiuss.notes.sync.TextHash
import io.github.artemiuss.notes.sync.delete
import io.github.artemiuss.notes.sync.textHash
import java.io.File
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The real notes and sync engine on the real storage. After each step the app is closed and started again. */
@RunWith(RobolectricTestRunner::class)
class StorageSyncTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val drive = SmallDrive()
    private var app = App()

    private inner class App {
        val database = RoomNotesDatabase(context)
        val texts = FileTextStore(File(context.filesDir, "texts"))
        val notes = Notes(database, texts, PhoneEnvironment(context))
        val engine = SyncEngine(notes, drive)
    }

    @After
    fun close() = background { app.database.close() }

    private fun <T> step(action: App.() -> T): T = try {
        background { app.action() }
    } finally {
        close()
        app = App()
    }

    private fun sync() = assertEquals(SyncResult.Finished(0), step { engine.run() })

    private fun start() = step { database.transaction { folderId = FOLDER } }

    private fun App.textOf(name: String) = notes.bytes(notes.list().single { it.name == name }.text).decodeToString()

    private fun App.save(name: String, text: String) {
        val note = notes.list().single { it.name == name }
        notes.save(note.id, note.text, text.encodeToByteArray(), name)
    }

    @Test
    fun `edits, a conflict and deletions`() {
        start()
        drive.edit("computer.md", "from the computer")
        step { notes.create("phone", "from the phone".encodeToByteArray()) }
        sync()
        assertEquals("from the phone", drive.text("phone.md"))
        assertEquals("from the computer", step { textOf("computer.md") })

        step { save("computer.md", "edited on the phone") }
        drive.edit("phone.md", "edited on the computer")
        sync()
        assertEquals("edited on the phone", drive.text("computer.md"))
        assertEquals("edited on the computer", step { textOf("phone.md") })
        val previous = step { notes.saved() }.single { it.kind == Saved.Kind.PREVIOUS_VERSION }
        assertEquals("from the phone", step { notes.bytes(previous.text) }.decodeToString())

        step { save("phone.md", "A") }
        drive.edit("phone.md", "B")
        sync()
        assertEquals("B", step { textOf("phone.md") })
        val copy = step { notes.list() }.single { it.mark == Mark.CONFLICT_PHONE }
        assertEquals("A", step { textOf(copy.name) })
        assertEquals("A", drive.text(copy.name))

        step { notes.delete(notes.list().single { it.name == "computer.md" }.id) }
        drive.file("phone.md").trashed = true
        sync()
        assertTrue(drive.file("computer.md").trashed)
        assertEquals(listOf(copy.name), step { notes.list() }.map { it.name })
        val kinds = step { notes.saved() }.map { it.kind }
        assertTrue(Saved.Kind.DELETED_ON_PHONE in kinds && Saved.Kind.REMOVED_IN_DRIVE in kinds)

        step { notes.cleanUp() }
        step { (notes.list().map { it.text } + notes.saved().map { it.text }).forEach { notes.bytes(it) } }
        val requests = drive.changes
        sync()
        assertEquals(requests, drive.changes)
    }

    @Test
    fun `a creation interrupted after the upload is not repeated`() {
        start()
        step { notes.create("note", "text".encodeToByteArray()) }
        drive.afterChange = { throw Stopped() }
        assertFailsWith<Stopped> { step { engine.run() } }
        assertIs<Pending.Create>(step { notes.list() }.single().pending)
        drive.afterChange = {}
        sync()
        assertEquals(listOf("note.md"), drive.files.values.map { it.name })
        assertEquals(null, step { notes.list() }.single().pending)
    }

    @Test
    fun `an edit overwritten just before the app was stopped is recovered`() {
        start()
        step { notes.create("note", "1".encodeToByteArray()) }
        sync()
        step { save("note.md", "2") }
        drive.beforeChange = { drive.edit("note.md", "from the computer") }
        drive.afterChange = { throw Stopped() }
        assertFailsWith<Stopped> { step { engine.run() } }
        assertIs<Pending.Update>(step { notes.list() }.single().pending)
        drive.beforeChange = {}
        drive.afterChange = {}
        sync()
        val recovered = step { notes.list() }.single { it.mark == Mark.RECOVERED }
        assertEquals("from the computer", step { textOf(recovered.name) })
        assertEquals("2", step { textOf("note.md") })
    }

    @Test
    fun `no text is lost in random runs with stops`() {
        start()
        val random = Random(20261229)
        val written = mutableSetOf<TextHash>()
        fun text(number: Int) = "text $number".also { written += textHash(it.encodeToByteArray()) }
        var stops = 0
        repeat(150) { number ->
            drive.beforeChange = { if (random.nextInt(8) == 0) throw Stopped() }
            drive.afterChange = { if (random.nextInt(8) == 0) throw Stopped() }
            val names = drive.files.values.filter { !it.trashed }.map { it.name }
            when (random.nextInt(7)) {
                0 -> step { notes.create("note", text(number).encodeToByteArray()) }
                1, 2 -> step {
                    val note = notes.list().randomOrNull(random) ?: return@step
                    notes.save(note.id, note.text, text(number).encodeToByteArray(), note.name)
                    written -= note.text   // replaced by the user
                }
                3 -> drive.edit(names.randomOrNull(random) ?: "new.md", text(number))
                4 -> if (random.nextBoolean()) step { notes.list().randomOrNull(random)?.let { notes.delete(it.id) } }
                else -> try {
                    step { engine.run() }
                } catch (_: Stopped) {
                    stops++
                }
            }
            if (number % 10 == 0) step { notes.cleanUp() }
        }
        assertTrue(stops > 5, "$stops")
        drive.beforeChange = {}
        drive.afterChange = {}
        repeat(3) { step { engine.run() } }
        sync()
        val onPhone = step {
            (notes.list().map { it.text } + notes.saved().map { it.text }).onEach { notes.bytes(it) }.toSet()
        }
        val inDrive = drive.files.values.flatMap { it.revisions }.map { textHash(it.second) }.toSet()
        assertEquals(emptySet(), written - onPhone - inDrive)
        assertEquals(
            drive.files.values.filter { !it.trashed }.associate { it.name to textHash(it.revisions.last().second) },
            step { notes.list() }.associate { it.name to it.text },
        )
        step { notes.cleanUp() }
        assertEquals(onPhone, step { texts.hashes() })
    }

    /** The app was stopped. An error, so that nothing handles it by accident. */
    private class Stopped : Error()

    /** One folder with files and their revisions. */
    private class SmallDrive : Drive {
        class Stored(val id: String, var name: String) {
            val revisions = mutableListOf<Pair<String, ByteArray>>()
            var trashed = false
        }

        val files = LinkedHashMap<String, Stored>()
        var beforeChange: () -> Unit = {}
        var afterChange: () -> Unit = {}
        var changes = 0
        private var lastId = 0

        fun file(name: String) = files.values.single { it.name == name }

        fun text(name: String) = file(name).revisions.last().second.decodeToString()

        fun edit(name: String, text: String) {
            val file = files.values.firstOrNull { it.name == name && !it.trashed }
                ?: Stored(newFileId(), name).also { files[it.id] = it }
            file.revisions += "r${++lastId}" to text.encodeToByteArray()
        }

        private fun change(action: () -> RemoteFile?): RemoteFile? {
            beforeChange()
            changes++
            return action().also { afterChange() }
        }

        private fun find(id: String) = files[id] ?: throw DriveException("404", onlyThisFile = true)

        private fun Stored.remote() = RemoteFile(
            id, name, textHash(revisions.last().second), revisions.last().first, setOf(FOLDER), trashed, trashed,
        )

        override fun get(fileId: String): RemoteFile? =
            if (fileId == FOLDER) RemoteFile(FOLDER, "Notes", null, null, setOf("root")) else files[fileId]?.remote()

        override fun list(folderId: String) = files.values.filter { !it.trashed }.map { it.remote() }

        override fun newFileId() = "F${++lastId}"

        override fun create(folderId: String, fileId: String, name: String, bytes: ByteArray) = change {
            if (fileId in files) null
            else Stored(fileId, name).also { it.revisions += "r${++lastId}" to bytes; files[fileId] = it }.remote()
        }

        override fun update(fileId: String, name: String, bytes: ByteArray) =
            change { find(fileId).also { it.revisions += "r${++lastId}" to bytes }.remote() }!!

        override fun rename(fileId: String, name: String) =
            change { find(fileId).also { it.name = name }.remote() }!!

        override fun setTrashed(fileId: String, trashed: Boolean) =
            change { find(fileId).also { it.trashed = trashed }.remote() }!!

        override fun download(fileId: String) = find(fileId).revisions.last().second

        override fun revisions(fileId: String) =
            find(fileId).revisions.map { RemoteRevision(it.first, textHash(it.second)) }

        override fun downloadRevision(fileId: String, revisionId: String) =
            find(fileId).revisions.single { it.first == revisionId }.second
    }

    private companion object {
        const val FOLDER = "folder"
    }
}
