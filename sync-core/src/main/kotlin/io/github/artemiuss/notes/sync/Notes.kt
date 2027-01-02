package io.github.artemiuss.notes.sync

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * The notes on the phone. Every change goes through here, whether it comes from the user or from sync.
 *
 * A text is stored before the transaction that refers to it, so the transaction is the moment at which a change is
 * saved. The methods for the user can be called at any time, also while sync is running.
 *
 * There must be only one instance per database: the lock that protects new texts from [cleanUp] belongs to it.
 */
public class Notes(
    private val database: Database,
    private val texts: TextStore,
    internal val environment: Environment,
) {
    /** Keeps [cleanUp] from removing a text that is stored but not referred to yet. */
    private val lock = ReentrantLock()

    /** Texts that turned out to be damaged. Sync downloads them again if Drive has them. */
    internal val damaged: MutableSet<TextHash> = ConcurrentHashMap.newKeySet()

    /** An open note: pass [Note.text] back to [save] as the version the user started from. */
    public class Opened(public val note: Note, public val bytes: ByteArray)

    public fun list(): List<Note> = database.transaction { notes() }.filter { !it.deleted }

    public fun saved(): List<Saved> = database.transaction { saved() }

    public fun open(noteId: String): Opened? {
        val note = database.transaction { note(noteId) }?.takeIf { !it.deleted } ?: return null
        return Opened(note, bytes(note.text))
    }

    /** The text of a note or of an entry in the trash. */
    public fun bytes(text: TextHash): ByteArray {
        val bytes = texts.get(text)
        if (bytes != null && textHash(bytes) == text) return bytes
        damaged += text
        throw DamagedTextException(if (bytes == null) "A stored text is missing" else "A stored text is damaged")
    }

    public fun create(name: String, bytes: ByteArray): Note = commit(bytes) { text ->
        newNote(uniqueName(cleanName(name), visibleNames()), text)
    }

    /**
     * Saves the text from an editor that started from [basedOn]. The text may end up in another note, because the
     * original was changed or removed in the meantime. The editor must continue in the returned note. An editor in
     * which nothing was typed must not save.
     */
    public fun save(noteId: String, basedOn: TextHash, bytes: ByteArray, name: String): Note = commit(bytes) { text ->
        val note = note(noteId)
        when {
            note == null || note.deleted -> newNote(uniqueName(cleanName(name), visibleNames()), text)
            note.text == text || text == basedOn -> note
            note.text == basedOn -> note.copy(text = text, editedAt = environment.now()).also { put(it) }
            else -> {
                put(note.withTextMark(Mark.CONFLICT_DRIVE))
                log(event(Event.Kind.CONFLICT, note.name))
                newNote(conflictName(note.name), text, Mark.CONFLICT_PHONE)
            }
        }
    }

    /**
     * Like [save], for a change that is only meant for this note as it was, such as a tick in a widget. Returns null and
     * stores nothing if the note was changed or removed in the meantime.
     */
    public fun saveUnchanged(noteId: String, basedOn: TextHash, bytes: ByteArray): Note? = commit(bytes) { text ->
        val note = note(noteId)?.takeIf { !it.deleted && it.text == basedOn } ?: return@commit null
        if (text == basedOn) note else note.copy(text = text, editedAt = environment.now()).also { put(it) }
    }

    /**
     * Gives the note the text back that it had before the user edited it. The current text, which must still be
     * [current], is kept for 30 days. Returns the ID of that entry, or null if the note is not the same any more.
     */
    public fun discard(noteId: String, current: TextHash, bytes: ByteArray, editedAt: Long): String? = commit(bytes) { text ->
        val note = note(noteId)?.takeIf { !it.deleted && it.text == current } ?: return@commit null
        val saved = keep(note, Saved.Kind.DISCARDED)
        put(note.copy(text = text, editedAt = editedAt))
        saved
    }

    /** Takes [discard] back. If the note does not have the text [expected] any more, the entry becomes a new note. */
    public fun takeBack(savedId: String, expected: TextHash): Note? = database.transaction {
        val saved = saved().firstOrNull { it.id == savedId } ?: return@transaction null
        val note = note(saved.noteId)?.takeIf { !it.deleted && it.text == expected }
        removeSaved(savedId)
        if (note == null) newNote(uniqueName(saved.name, visibleNames()), saved.text)
        else note.copy(text = saved.text, editedAt = environment.now()).also { put(it) }
    }

    public fun rename(noteId: String, name: String): Note? = database.transaction {
        val note = note(noteId)?.takeIf { !it.deleted } ?: return@transaction null
        val others = notes().filter { !it.deleted && it.id != noteId }.map { it.name }
        note.copy(name = uniqueName(cleanName(name, splitName(note.name).second), others)).also { put(it) }
    }

    /**
     * Moves the note to the app trash if it still has the text [seen], which is the one the user wants to delete. Sync carries
     * the deletion over to Drive. With [kept], the user has chosen between two notes, and that one must not have changed
     * either.
     *
     * A note marked [Mark.NOT_IN_DRIVE] only leaves the phone. Its file stays as it is, also if the access to it returns.
     */
    public fun delete(noteId: String, seen: TextHash, kept: Note? = null): Deletion = database.transaction {
        if (kept != null && note(kept.id)?.takeIf { !it.deleted }?.text != kept.text) return@transaction Deletion.Changed
        deleteSeen(noteId, seen).also { result ->
            // The conflict is settled, so its mark must not come back from behind one about the file.
            val now = kept?.let { note(it.id) }
            if (result is Deletion.Done && now != null && now.unseen != null) put(now.copy(unseen = null))
        }
    }

    /** The answer "delete from the phone" for a note marked [Mark.NOT_IN_DRIVE]. Without the mark, the question is settled. */
    public fun deleteFromPhone(noteId: String, seen: TextHash): Deletion = database.transaction {
        val note = note(noteId)
        if (note != null && !note.deleted && note.mark != Mark.NOT_IN_DRIVE) Deletion.Changed else deleteSeen(noteId, seen)
    }

    private fun Tx.deleteSeen(noteId: String, seen: TextHash): Deletion {
        val note = note(noteId)?.takeIf { !it.deleted } ?: return Deletion.Gone
        if (note.text != seen) return Deletion.Changed
        val savedId = keep(note, Saved.Kind.DELETED_ON_PHONE)
        if (note.link == null && note.pending == null) removeNote(noteId)
        else put(note.hidden().copy(mark = note.mark.takeIf { it == Mark.NOT_IN_DRIVE }))
        return Deletion.Done(savedId)
    }

    private fun Note.hidden() =
        copy(deleted = true, unseen = null, editedAt = if (pending is Pending.Update) environment.now() else editedAt)

    /** Takes an entry out of the app trash. */
    public fun restore(savedId: String): Note? = database.transaction {
        val saved = saved().firstOrNull { it.id == savedId } ?: return@transaction null
        val note = note(saved.noteId)
        removeSaved(savedId)
        // While the deletion has not been sent, the note can simply come back. Once it may have been sent, the file
        // may already be in the Drive trash, so the text becomes a new note.
        val notSent = saved.kind == Saved.Kind.DELETED_ON_PHONE && note != null && note.deleted &&
            note.pending != Pending.Trash && note.text == saved.text
        val name = uniqueName(saved.name, visibleNames())
        if (notSent) note.copy(deleted = false, name = name).also { put(it) } else newNote(name, saved.text)
    }

    /** The user has looked at a note marked because of a conflict or a recovered text. */
    public fun markSeen(noteId: String): Unit = database.transaction {
        val note = note(noteId) ?: return@transaction
        if (note.mark?.isAboutFile == false) put(note.copy(mark = null))
    }

    /**
     * The answer "upload to Drive again" for a note marked [Mark.NOT_IN_DRIVE]. For "delete", use [deleteFromPhone].
     *
     * An unfinished upload may have overwritten a foreign edit in the old file. A hidden row goes on waiting for that file, like
     * the one of a note that was only deleted from the phone, and sync gives it up after [KEEP].
     */
    public fun uploadAgain(noteId: String): Unit = database.transaction {
        val note = note(noteId)?.takeIf { it.mark == Mark.NOT_IN_DRIVE && !it.deleted } ?: return@transaction
        if (note.pending is Pending.Update) {
            put(note.hidden().copy(id = environment.newId()))
        }
        put(note.withoutFileMark().copy(link = null, pending = null))
    }

    /**
     * The answer to the question about many notes that disappeared at once. "No" creates them in Drive again.
     * [noteIds] are the notes the user was shown; more may have been marked since.
     */
    public fun answerRemovals(noteIds: Set<String>, remove: Boolean): Unit = database.transaction {
        notes().filter { it.id in noteIds && it.mark == Mark.REMOVAL_ASKED && !it.deleted }.forEach {
            put(if (remove) it.withFileMark(Mark.REMOVAL_APPROVED) else it.withoutFileMark().copy(link = null, pending = null))
        }
    }

    /**
     * Removes saved texts kept for 30 days and texts that nothing refers to. Should run once a day. Each call counts
     * one day at most, so a clock that jumps ahead does not empty the trash. With an empty database no text is removed:
     * the database may have been lost, and then the texts are all that is left.
     */
    public fun cleanUp(): Unit = lock.withLock {
        val used = database.transaction {
            val now = environment.now()
            for (entry in saved()) {
                val passed = now - entry.agedAt
                val age = entry.age + passed.coerceIn(0, DAY)
                if (age >= KEEP) removeSaved(entry.id)
                else if (passed < 0 || passed >= HOUR) put(entry.copy(age = age, agedAt = now))
            }
            notes().map { it.text } + saved().map { it.text }
        }.toSet()
        if (used.isEmpty()) return
        texts.hashes().filter { it !in used }.forEach { texts.remove(it) }
    }

    // --- shared with sync ----------------------------------------------------------------------------------------

    internal fun <T> read(block: Tx.() -> T): T = database.transaction(block)

    /** Stores the text and then runs the transaction that refers to it. */
    internal fun <T> commit(bytes: ByteArray, block: Tx.(TextHash) -> T): T {
        val text = textHash(bytes)
        return commit(mapOf(text to bytes)) { block(text) }
    }

    internal fun <T> commit(newTexts: Map<TextHash, ByteArray>, block: Tx.() -> T): T = lock.withLock {
        newTexts.forEach { (text, bytes) ->
            texts.put(text, bytes)
            damaged -= text
        }
        database.transaction(block)
    }

    internal fun Tx.visibleNames(): List<String> = notes().filter { !it.deleted }.map { it.name }

    internal fun Tx.newNote(
        name: String,
        text: TextHash,
        mark: Mark? = null,
        editedAt: Long = environment.now(),
    ): Note = Note(environment.newId(), name, text, editedAt, mark = mark).also { put(it) }

    internal fun Tx.conflictName(name: String): String =
        uniqueName(nameWith(name, "conflict", environment.deviceName, environment.timeForName()), visibleNames())

    /** Keeps the current text of the note for 30 days. Returns the ID of the entry. */
    internal fun Tx.keep(note: Note, kind: Saved.Kind): String {
        val id = environment.newId()
        put(Saved(id, kind, note.id, note.name, note.text, environment.now()))
        return id
    }

    internal fun event(kind: Event.Kind, name: String? = null, detail: String? = null) =
        Event(environment.now(), kind, name, detail)

    internal companion object {
        private const val HOUR = 60L * 60 * 1000
        private const val DAY = 24 * HOUR

        /** How long saved texts are kept, and about how long Drive keeps old versions. */
        const val KEEP = 30 * DAY
    }
}

/** The stored text cannot be trusted. It must never be uploaded or used to overwrite anything. */
public class DamagedTextException(message: String) : Exception(message)
