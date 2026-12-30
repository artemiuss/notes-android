package io.github.artemiuss.notes.drive

import io.github.artemiuss.notes.sync.Database
import io.github.artemiuss.notes.sync.Drive
import io.github.artemiuss.notes.sync.Environment
import io.github.artemiuss.notes.sync.Event
import io.github.artemiuss.notes.sync.Note
import io.github.artemiuss.notes.sync.Notes
import io.github.artemiuss.notes.sync.Saved
import io.github.artemiuss.notes.sync.SyncEngine
import io.github.artemiuss.notes.sync.SyncResult
import io.github.artemiuss.notes.sync.TextHash
import io.github.artemiuss.notes.sync.TextStore
import io.github.artemiuss.notes.sync.Tx
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID

/** A phone that keeps everything in memory and syncs with the real engine. */
internal class Phone(name: String, drive: Drive, folderId: String) {
    private val database = MemoryDatabase().apply { folderId(folderId) }
    val notes = Notes(database, MemoryTexts(), PhoneEnvironment(name))
    private val engine = SyncEngine(notes, drive)

    fun sync() {
        val result = engine.run()
        check(result == SyncResult.Finished(failed = 0)) { "Sync did not finish: $result" }
    }

    fun note(name: String): Note = notes.list().single { it.name == name }

    fun edit(name: String, text: String) {
        val opened = notes.open(note(name).id)!!
        notes.save(opened.note.id, opened.note.text, text.toByteArray(), name)
    }

    /** Names and texts, in a fixed order. */
    fun contents(): List<Pair<String, TextHash>> = notes.list().map { it.name to it.text }.sortedBy { "$it" }
}

private class PhoneEnvironment(override val deviceName: String) : Environment {
    override fun now(): Long = System.currentTimeMillis()

    override fun newId(): String = UUID.randomUUID().toString()

    override fun timeForName(): String = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH-mm"))
}

private class MemoryTexts : TextStore {
    private val texts = HashMap<TextHash, ByteArray>()

    override fun put(hash: TextHash, bytes: ByteArray) {
        texts[hash] = bytes.copyOf()
    }

    override fun get(hash: TextHash): ByteArray? = texts[hash]?.copyOf()

    override fun hashes(): Set<TextHash> = texts.keys.toSet()

    override fun remove(hash: TextHash) {
        texts.remove(hash)
    }
}

private class MemoryDatabase : Database {
    private data class State(val folderId: String?, val notes: Map<String, Note>, val saved: Map<String, Saved>)

    private var state = State(null, emptyMap(), emptyMap())

    fun folderId(id: String) {
        state = state.copy(folderId = id)
    }

    /** The new state replaces the old one only if [block] succeeds. */
    override fun <T> transaction(block: Tx.() -> T): T {
        val tx = MemoryTx(state.folderId, LinkedHashMap(state.notes), LinkedHashMap(state.saved))
        val result = tx.block()
        state = State(tx.folderId, tx.notes, tx.saved)
        return result
    }

    private class MemoryTx(
        override var folderId: String?,
        val notes: MutableMap<String, Note>,
        val saved: MutableMap<String, Saved>,
    ) : Tx {
        override fun notes(): List<Note> = notes.values.toList()

        override fun note(id: String): Note? = notes[id]

        override fun put(note: Note) {
            notes[note.id] = note
        }

        override fun removeNote(id: String) {
            notes.remove(id)
        }

        override fun saved(): List<Saved> = saved.values.toList()

        override fun put(saved: Saved) {
            this.saved[saved.id] = saved
        }

        override fun removeSaved(id: String) {
            saved.remove(id)
        }

        override fun log(event: Event) = Unit
    }
}
