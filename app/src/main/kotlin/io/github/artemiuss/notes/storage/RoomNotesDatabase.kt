package io.github.artemiuss.notes.storage

import android.content.Context
import android.database.SQLException
import android.os.Looper
import io.github.artemiuss.notes.DriveFolder
import io.github.artemiuss.notes.NotesFeed
import io.github.artemiuss.notes.sync.Database
import io.github.artemiuss.notes.sync.Event
import io.github.artemiuss.notes.sync.Note
import io.github.artemiuss.notes.sync.Saved
import io.github.artemiuss.notes.sync.Tx
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** The folder being synced. The name is null if it was never stored. */
data class StoredFolder(val id: String, val name: String?)

/**
 * Everything the app remembers except the texts. There must be only one instance per file.
 *
 * All methods block and fail on the main thread. Problems with the file are reported as [IOException], also by the
 * flows, which end with it.
 */
class RoomNotesDatabase(context: Context, name: String = "notes.db") : Database, NotesFeed, AutoCloseable {
    internal val room = NotesRoom.build(context.applicationContext, name)
    private val dao = room.dao()
    private val lock = ReentrantLock()

    override val notes: Flow<List<Note>> = feed(dao.watchVisibleNotes()) { it.toNote() }
    override val saved: Flow<List<Saved>> = feed(dao.watchSaved()) { it.toSaved() }
    override val events: Flow<List<Event>> = feed(dao.watchEvents()) { it.toEvent() }

    /**
     * When this returns, the changes survive a power cut. A transaction inside another one is refused: Android would
     * join them, and a failure of the inner one could silently undo the outer one.
     */
    override fun <T> transaction(block: Tx.() -> T): T = exclusive { it.block() }

    fun folder(): StoredFolder? = exclusive { it.folderId?.let { id -> StoredFolder(id, dao.folderName(id)) } }

    /**
     * Stores the name of a folder, which need not be selected yet. Called before the folder is changed, it leaves no
     * moment at which the selected folder has no name. Selecting a folder forgets the names of all others.
     */
    fun rememberFolderName(folder: DriveFolder): Unit = exclusive { dao.put(FolderNameRow(folder.id, folder.name)) }

    /** Waits for a running transaction. The instance cannot be used afterwards. */
    override fun close(): Unit = lock.withLock { room.close() }

    private fun <T> exclusive(block: (RoomTx) -> T): T {
        check(!lock.isHeldByCurrentThread) { "A transaction was started inside another one" }
        check(Looper.myLooper() != Looper.getMainLooper()) { "The database was used on the main thread" }
        return lock.withLock {
            val tx = RoomTx(dao)
            try {
                room.runInTransaction(Callable { tx.run(block) })
            } catch (e: SQLException) {
                throw IOException("The database could not be read or changed", tx.failure ?: e)
            } catch (e: IllegalStateException) {
                // Room could not open the database, for example because a newer version of the app has written it.
                throw if (tx.started) e else IOException("The database could not be opened", e)
            }
        }
    }

    private fun <R, T> feed(rows: Flow<List<R>>, convert: (R) -> T): Flow<List<T>> = rows
        .map { list -> list.map(convert) }
        .distinctUntilChanged()
        .catch {
            // Room reports a database that it cannot open with the second one.
            throw if (it is SQLException || it is IllegalStateException) IOException("The database could not be read", it)
            else it
        }
}

private class RoomTx(private val dao: NotesDao) : Tx {
    private val thread = Thread.currentThread()
    private var open = true

    /**
     * After some errors, such as a full disk, SQLite has already rolled the transaction back, and further changes would
     * be saved one by one. So the first error ends the transaction, even if the caller catches it.
     */
    var failure: Exception? = null
        private set

    var started = false
        private set

    fun <T> run(block: (RoomTx) -> T): T = try {
        started = true
        block(this).also { failure?.let { throw it } }
    } finally {
        open = false
    }

    private inline fun <T> use(action: () -> T): T {
        check(open && Thread.currentThread() === thread) { "The transaction has ended or belongs to another thread" }
        failure?.let { throw it }
        try {
            return action()
        } catch (e: Exception) {
            failure = e
            throw e
        }
    }

    override var folderId: String?
        get() = use { dao.folderId() }
        set(value) = use {
            if (value == null) dao.removeFolder() else dao.put(FolderRow(slot = 0, value))
            dao.removeOtherFolderNames(value)
        }

    override fun notes(): List<Note> = use { dao.notes().map { it.toNote() } }

    override fun note(id: String): Note? = use { dao.note(id)?.toNote() }

    override fun put(note: Note) = use { dao.put(note.toRow()) }

    override fun removeNote(id: String) = use { dao.removeNote(id) }

    override fun saved(): List<Saved> = use { dao.saved().map { it.toSaved() } }

    override fun put(saved: Saved) = use { dao.put(saved.toRow()) }

    override fun removeSaved(id: String) = use { dao.removeSaved(id) }

    override fun log(event: Event) = use {
        dao.add(event.toRow())
        dao.keepNewestEvents(LOG_SIZE)
    }

    private companion object {
        const val LOG_SIZE = 500
    }
}
