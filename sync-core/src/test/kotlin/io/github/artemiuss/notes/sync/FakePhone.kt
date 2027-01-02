package io.github.artemiuss.notes.sync

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** An engine that can be tested. The simulation knows nothing else about it. */
interface Syncer {
    fun run(isCancelled: () -> Boolean = { false }): SyncResult

    fun planFolderChange(): FolderChange

    fun changeFolder(plan: FolderChange, folderId: String?, keepOthers: Boolean): FolderChange?
}

fun realEngine(notes: Notes, drive: Drive): Syncer = object : Syncer {
    private val engine = SyncEngine(notes, drive)

    override fun run(isCancelled: () -> Boolean) = engine.run(isCancelled)

    override fun planFolderChange() = engine.planFolderChange()

    override fun changeFolder(plan: FolderChange, folderId: String?, keepOthers: Boolean) =
        engine.changeFolder(plan, folderId, keepOthers)
}

/** The app was stopped. An [Error], so that code which handles exceptions does not handle this one by accident. */
class Crash(val phone: FakePhone) : Error("${phone.name} was stopped")

/** Time that moves only when a test says so. */
class Clock(var now: Long = Instant.parse("2026-12-29T14:03:00Z").toEpochMilli()) {
    fun advance(millis: Long) {
        now += millis
    }
}

/** Everything in the database. Immutable, so keeping an old value is enough to roll back or to compare. */
data class Stored(
    val folderId: String? = null,
    val notes: Map<String, Note> = emptyMap(),
    val saved: Map<String, Saved> = emptyMap(),
    val log: List<Event> = emptyList(),
) {
    val visible: List<Note> get() = notes.values.filter { !it.deleted }
}

/**
 * A phone. [stored] and [files] survive a crash. [notes], [syncer] and everything they hold in memory do not: [restart]
 * creates new ones, and the old ones can no longer change anything, even from a `finally` block.
 */
class FakePhone(
    val name: String,
    drive: FakeDrive,
    private val clock: Clock = Clock(),
    /** A phone whose clock is wrong must sync just as well. */
    private val clockError: Long = 0,
    private val engine: (Notes, Drive) -> Syncer = ::realEngine,
) {
    /** What survives. Tests can read it at any moment, also in the middle of a run. */
    var stored = Stored()
        private set
    val files = HashMap<TextHash, ByteArray>()
    private var lastId = 0

    val client = drive.Client(name)

    /** The number of transactions that really changed something. */
    var changes = 0
        private set

    /** Durable steps since [stopAt]: storing or removing a text, a transaction that changes something, a Drive write. */
    var steps = 0
        private set
    private var stopStep: Int? = null
    private var stopBefore = false

    /** Runs before a transaction, at moments when the user could really act: not while [Notes] holds its lock. */
    var beforeTransaction: () -> Unit = {}
    var onCommit: (before: Stored, after: Stored) -> Unit = { _, _ -> }

    private var process = Process()
    val notes: Notes get() = process.notes
    val syncer: Syncer get() = process.syncer

    /** The app will be stopped at the durable step with this number, counted from now. Null cancels it. */
    fun stopAt(step: Int?, before: Boolean = false) {
        steps = 0
        stopStep = step
        stopBefore = before
    }

    /** Runs what is not part of the work that [stopAt] interrupts, such as a user acting in the middle of a run. */
    fun withoutStopping(action: () -> Unit) {
        val (step, count) = stopStep to steps
        stopStep = null
        action()
        stopStep = step
        steps = count
    }

    fun restart() {
        process.alive = false
        stopAt(null)
        process = Process()
    }

    /** Is the text in a visible note or in a saved entry, and is it really stored? */
    fun holds(text: TextHash): Boolean =
        (stored.notes.values.any { !it.deleted && it.text == text } || stored.saved.values.any { it.text == text }) &&
            text in files

    fun note(name: String): Note = stored.visible.single { it.name == name }

    fun text(noteName: String): String = files.getValue(note(noteName).text).decodeToString()

    /** Changes the database without the app, to set up a test. */
    fun setUp(change: (Stored) -> Stored) {
        stored = change(stored)
    }

    private inner class Process : Database, TextStore, Environment {
        var alive = true
        private var inTransaction = false

        /** [Notes] stores a text and runs its transaction under one lock, so nothing can happen between the two. */
        private var textJustStored = false

        val notes = Notes(this, this, this)
        val syncer = engine(notes, LivingDrive())

        private fun checkAlive() {
            if (!alive) throw Crash(this@FakePhone)
        }

        private fun stop(): Nothing {
            alive = false
            throw Crash(this@FakePhone)
        }

        fun durable(effect: () -> Unit) {
            val stopping = ++steps == stopStep
            if (stopping && stopBefore) stop()
            effect()
            if (stopping) stop()
        }

        override fun <T> transaction(block: Tx.() -> T): T {
            checkAlive()
            check(!inTransaction) { "A transaction was started inside another one" }
            if (!textJustStored) beforeTransaction()
            textJustStored = false
            val tx = MemoryTx(stored)
            inTransaction = true
            val result = try {
                tx.block()
            } finally {
                inTransaction = false
                tx.open = false
            }
            if (tx.state != stored) {
                durable {
                    val before = stored
                    stored = tx.state
                    changes++
                    onCommit(before, stored)
                }
            }
            return result
        }

        override fun put(hash: TextHash, bytes: ByteArray) {
            checkAlive()
            require(textHash(bytes) == hash) { "The text does not match its hash" }
            durable { files[hash] = bytes.copyOf() }
            textJustStored = true
        }

        override fun get(hash: TextHash): ByteArray? {
            checkAlive()
            return files[hash]?.copyOf()
        }

        override fun hashes(): Set<TextHash> {
            checkAlive()
            return files.keys.toSet()
        }

        override fun remove(hash: TextHash) {
            checkAlive()
            durable { files.remove(hash) }
        }

        override fun now(): Long = clock.now + clockError

        override fun newId(): String = "$name-${++lastId}"

        override fun timeForName(): String = NAME_TIME.format(Instant.ofEpochMilli(now()))

        override val deviceName: String get() = name

        /** The connection to Drive, which ends together with the app. */
        private inner class LivingDrive : Drive {
            init {
                client.aroundWrite = { _, effect -> durable(effect) }
            }

            private fun drive(): Drive {
                checkAlive()
                // A slow network would keep the user from saving.
                check(!inTransaction) { "A request to Drive was sent inside a transaction" }
                return client
            }

            override fun get(fileId: String) = drive().get(fileId)
            override fun list(folderId: String) = drive().list(folderId)
            override fun newFileId() = drive().newFileId()
            override fun create(folderId: String, fileId: String, name: String, bytes: ByteArray) =
                drive().create(folderId, fileId, name, bytes)
            override fun update(fileId: String, name: String, bytes: ByteArray) =
                drive().update(fileId, name, bytes)
            override fun rename(fileId: String, name: String) = drive().rename(fileId, name)
            override fun setTrashed(fileId: String, trashed: Boolean) = drive().setTrashed(fileId, trashed)
            override fun download(fileId: String) = drive().download(fileId)
            override fun revisions(fileId: String) = drive().revisions(fileId)
            override fun downloadRevision(fileId: String, revisionId: String) =
                drive().downloadRevision(fileId, revisionId)
        }
    }

    private class MemoryTx(var state: Stored) : Tx {
        var open = true

        private fun change(new: Stored) {
            check(open) { "The transaction has ended" }
            state = new
        }

        override var folderId: String?
            get() = state.folderId
            set(value) = change(state.copy(folderId = value))

        override fun notes(): List<Note> = state.notes.values.toList()
        override fun note(id: String): Note? = state.notes[id]
        override fun put(note: Note) {
            require(note.unseen == null || (note.mark?.isAboutFile == true && !note.unseen.isAboutFile)) { "The database would refuse $note" }
            change(state.copy(notes = state.notes + (note.id to note)))
        }

        override fun removeNote(id: String) = change(state.copy(notes = state.notes - id))
        override fun saved(): List<Saved> = state.saved.values.toList()
        override fun put(saved: Saved) = change(state.copy(saved = state.saved + (saved.id to saved)))
        override fun removeSaved(id: String) = change(state.copy(saved = state.saved - id))
        override fun log(event: Event) = change(state.copy(log = state.log + event))
    }

    private companion object {
        val NAME_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH-mm").withZone(ZoneOffset.UTC)
    }
}
