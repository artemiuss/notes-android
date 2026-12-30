package io.github.artemiuss.notes.ui

import io.github.artemiuss.notes.sync.Database
import io.github.artemiuss.notes.sync.Drive
import io.github.artemiuss.notes.sync.DriveException
import io.github.artemiuss.notes.sync.Environment
import io.github.artemiuss.notes.sync.Event
import io.github.artemiuss.notes.sync.Note
import io.github.artemiuss.notes.sync.RemoteFile
import io.github.artemiuss.notes.sync.RemoteRevision
import io.github.artemiuss.notes.sync.Saved
import io.github.artemiuss.notes.sync.TextHash
import io.github.artemiuss.notes.sync.TextStore
import io.github.artemiuss.notes.sync.Tx
import io.github.artemiuss.notes.sync.textHash
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow

/** Everything a phone stores. The real [io.github.artemiuss.notes.sync.Notes] runs on it. */
class InMemoryStorage(var now: Long = 0) : Database, TextStore, Environment {
    data class Rows(
        val folderId: String? = null,
        val notes: Map<String, Note> = emptyMap(),
        val saved: Map<String, Saved> = emptyMap(),
        val events: List<Event> = emptyList(),
    )

    val rows = MutableStateFlow(Rows())
    val texts = HashMap<TextHash, ByteArray>()

    /** How many texts were stored, whether or not they were new. */
    var puts = 0
    var diskFull = false
    private var lastId = 0

    @Synchronized
    override fun <T> transaction(block: Tx.() -> T): T {
        val tx = MemoryTx(rows.value)
        return tx.block().also { rows.value = tx.rows }
    }

    @Synchronized
    override fun put(hash: TextHash, bytes: ByteArray) {
        if (diskFull) throw IOException("No space left on device")
        puts++
        texts[hash] = bytes.copyOf()
    }

    @Synchronized
    override fun get(hash: TextHash): ByteArray? = texts[hash]?.copyOf()

    @Synchronized
    override fun hashes(): Set<TextHash> = texts.keys.toSet()

    @Synchronized
    override fun remove(hash: TextHash) {
        texts.remove(hash)
    }

    override fun now(): Long = now
    override fun newId(): String = "id-${++lastId}"
    override fun timeForName(): String = "2026-12-29 14-03"
    override val deviceName: String get() = "Pixel 8"

    private class MemoryTx(var rows: Rows) : Tx {
        override var folderId: String?
            get() = rows.folderId
            set(value) {
                rows = rows.copy(folderId = value)
            }

        override fun notes() = rows.notes.values.toList()
        override fun note(id: String) = rows.notes[id]
        override fun put(note: Note) {
            rows = rows.copy(notes = rows.notes + (note.id to note))
        }

        override fun removeNote(id: String) {
            rows = rows.copy(notes = rows.notes - id)
        }

        override fun saved() = rows.saved.values.toList()
        override fun put(saved: Saved) {
            rows = rows.copy(saved = rows.saved + (saved.id to saved))
        }

        override fun removeSaved(id: String) {
            rows = rows.copy(saved = rows.saved - id)
        }

        override fun log(event: Event) {
            rows = rows.copy(events = rows.events + event)
        }
    }
}

/** A Drive folder that other devices change with [write] and [trash]. */
class InMemoryDrive : Drive {
    private class File(var name: String, val revisions: MutableList<ByteArray>, var trashed: Boolean = false)

    private val files = LinkedHashMap<String, File>()
    private var lastId = 0
    var offline = false

    val ids: List<String> get() = files.filterValues { !it.trashed }.keys.toList()

    /** The current texts of all files, also of those in the trash. */
    val all: List<String> get() = files.keys.map(::text)
    fun text(id: String): String = files.getValue(id).revisions.last().decodeToString()
    fun write(id: String, text: String) {
        files.getValue(id).revisions += text.encodeToByteArray()
    }

    fun trash(id: String) {
        files.getValue(id).trashed = true
    }

    private fun answer() {
        if (offline) throw DriveException("offline")
    }

    private fun remote(id: String) = files[id]?.let {
        RemoteFile(id, it.name, textHash(it.revisions.last()), "$id-${it.revisions.size}", setOf(FOLDER), it.trashed, it.trashed)
    }

    override fun get(fileId: String): RemoteFile? {
        answer()
        return if (fileId == FOLDER) RemoteFile(FOLDER, "notes", null, null, emptySet()) else remote(fileId)
    }

    override fun list(folderId: String): List<RemoteFile> {
        answer()
        return ids.mapNotNull(::remote)
    }

    override fun newFileId(): String = "file-${++lastId}"

    override fun create(folderId: String, fileId: String, name: String, bytes: ByteArray): RemoteFile? {
        answer()
        if (fileId in files) return null
        files[fileId] = File(name, mutableListOf(bytes))
        return remote(fileId)
    }

    override fun update(fileId: String, name: String, bytes: ByteArray): RemoteFile {
        answer()
        files.getValue(fileId).revisions += bytes
        return remote(fileId)!!
    }

    override fun rename(fileId: String, name: String): RemoteFile {
        files.getValue(fileId).name = name
        return remote(fileId)!!
    }

    override fun setTrashed(fileId: String, trashed: Boolean): RemoteFile {
        files.getValue(fileId).trashed = trashed
        return remote(fileId)!!
    }

    override fun download(fileId: String): ByteArray = files.getValue(fileId).revisions.last()

    override fun revisions(fileId: String): List<RemoteRevision> =
        files.getValue(fileId).revisions.mapIndexed { i, bytes -> RemoteRevision("$fileId-${i + 1}", textHash(bytes)) }

    override fun downloadRevision(fileId: String, revisionId: String): ByteArray =
        files.getValue(fileId).revisions[revisionId.substringAfterLast('-').toInt() - 1]

    companion object {
        const val FOLDER = "folder"
    }
}
