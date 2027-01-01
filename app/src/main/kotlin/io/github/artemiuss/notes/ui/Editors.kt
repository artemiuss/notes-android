package io.github.artemiuss.notes.ui

import io.github.artemiuss.notes.AppServices
import io.github.artemiuss.notes.sync.Deletion
import io.github.artemiuss.notes.sync.Note
import io.github.artemiuss.notes.sync.TextHash
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext

/**
 * All sessions with a text that may not be saved yet. A session stays here after its screen is closed until the text
 * is saved, and a screen opened for the same note gets the same session. Used on the main thread only.
 */
class Editors(
    private val services: AppServices,
    private val main: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private class Entry(val session: EditorSession, var screens: Int = 0)

    private val entries = mutableListOf<Entry>()
    private val scope = services.appScope + main
    private val mutableStranded = MutableStateFlow(emptyList<EditorSession>())

    /** Closed editors whose text could not be saved. The user must be able to get back to them. */
    val stranded: StateFlow<List<EditorSession>> = mutableStranded.asStateFlow()

    private val mutableReceived = MutableStateFlow(emptyList<EditorSession>())

    /** New notes from outside the app, empty or with a text, that no screen has shown yet. */
    val received: StateFlow<List<EditorSession>> = mutableReceived.asStateFlow()

    /**
     * Saves [text] as a new note at once. The note stays in [received] until the first screen opens it. [onFailure] is
     * for the case that it cannot be saved yet, because there may be no screen that says so.
     */
    fun receive(name: String, text: String, onFailure: () -> Unit = {}) {
        val session = open(null, newName = name)
        mutableReceived.update { it + session }
        session.typed(text)
        // Whoever shares a text wants to have it, so nobody has to be asked again.
        scope.launch { if (!session.accept()) onFailure() }
    }

    /** Lets the next screen show a new, empty note. One is enough, however often the user taps. */
    fun begin(name: String) {
        if (received.value.any { it.isBlank }) return
        val session = open(null, newName = name)
        mutableReceived.update { it + session }
    }

    private val mutableRequested = MutableStateFlow<String?>(null)

    /** The ID of a note that the user has tapped outside of the app and that no screen has shown yet. */
    val requested: StateFlow<String?> = mutableRequested.asStateFlow()

    /** Lets the next screen open the note. Null when that has happened. */
    fun request(noteId: String?) {
        mutableRequested.value = noteId
    }

    /** [key] finds a session that has no note yet. [newName] is for a new note. Call [close] when the screen is gone. */
    fun open(noteId: String?, key: String? = null, newName: String = ""): EditorSession {
        val entry = find(noteId, key)
            ?: Entry(EditorSession(services, noteId, newName, main, io)).also { entries += it }
        // For a received text, the place of the first screen is already counted.
        if (entry.session in received.value) mutableReceived.update { it - entry.session }
        else if (entry.screens++ == 0) entry.session.focused = false
        mutableStranded.update { it - entry.session }
        return entry.session
    }

    fun exists(key: String?): Boolean = key != null && find(null, key) != null

    private fun find(noteId: String?, key: String?) =
        entries.find { key != null && it.session.key == key || noteId != null && it.session.noteId == noteId }

    /** The session of the note if its text is not saved yet. */
    fun unsaved(noteId: String): EditorSession? = find(noteId, null)?.session?.takeIf { it.unsaved }

    /** For an empty note from [begin] that is not needed, because the user already sees one. */
    fun discard(session: EditorSession) = close(open(null, session.key))

    /** The user has kept one of the two versions, so the note does not have to say any more that there are two. */
    fun conflictSettled(noteId: String) {
        find(noteId, null)?.session?.takeIf { it.state.value.notice == EditorNotice.CONTINUES_IN_CONFLICT_COPY }?.dismissNotice()
    }

    fun close(session: EditorSession) {
        val entry = entries.find { it.session === session } ?: return
        entry.screens--
        scope.launch {
            if (!session.save() && entry.screens == 0) mutableStranded.update { it - session + session }
            session.state.first { !it.unsaved }
            session.send()
            if (entry.screens > 0) return@launch
            entries -= entry
            mutableStranded.update { it - session }
            session.end()
        }
    }

    /** For changes that need the current text of every note. Returns false if a text cannot be saved. */
    suspend fun saveAll(): Boolean = withContext(main) { entries.toList().map { it.session.save() }.all { it } }

    /** A tap on a box outside of the app. [seen] is the text that was shown there, and [at] the place of the mark in it. */
    internal suspend fun tick(noteId: String, seen: TextHash, at: Int): Ticked = scope.async {
        val text = attempt { TextFormat.read(services.notes.bytes(seen)) } ?: return@async Ticked.CHANGED
        val entry = find(noteId, null)
            ?: Entry(EditorSession(services, noteId, "", main, io)).also { entries += it }
        entry.screens++
        try {
            entry.session.refresh()
            entry.session.tick(noteId, text, at)
        } finally {
            close(entry.session)
        }
    }.await()

    /**
     * Deletes [note] as the user has seen it, or as its open editor shows it. Returns null if that failed, also because a text
     * could not be saved first. With [kept], the user has compared the two, so neither may have changed at all. With
     * [fromPhone], it is the answer for a note that is not in Drive.
     */
    suspend fun delete(note: Note, kept: Note? = null, fromPhone: Boolean = false): Deletion? = scope.async {
        fun delete(id: String, seen: TextHash) =
            if (fromPhone) services.notes.deleteFromPhone(id, seen) else services.notes.delete(id, seen, kept)
        val session = find(note.id, null)?.session
        // Not [attempt] after a failure of the session: its text is saved nowhere.
        if (session == null) attempt { delete(note.id, note.text) }?.also { services.sync.noteChanged() }
        else session.delete { id, shown ->
            val first = if (shown == null || kept != null) Deletion.Changed else delete(id, shown)
            if (first == Deletion.Changed) delete(id, note.text) else first
        }
    }.await()

    /** Returns null if that failed. */
    suspend fun rename(note: Note, name: String): String? = scope.async {
        val session = find(note.id, null)?.session
        if (session != null) (if (session.rename(name)) session.state.value.name else null)
        else attempt { services.notes.rename(note.id, name)?.name ?: name }?.also { services.sync.noteChanged() }
    }.await()

    /** The current text of the note, with what has not been saved yet. Returns null if it cannot be read. */
    suspend fun text(note: Note): String? = scope.async {
        find(note.id, null)?.session?.takeIf { it.unsaved }?.text
            ?: attempt { services.notes.open(note.id)?.let { TextFormat.read(it.bytes) } }
    }.await()

    private suspend fun <T> attempt(block: () -> T): T? = try {
        withContext(io) { block() }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    companion object {
        private var instance: Editors? = null

        /** One per process, like [services]: unsaved texts must outlive the activity. */
        fun of(services: AppServices): Editors =
            instance?.takeIf { it.services === services } ?: Editors(services).also { instance = it }
    }
}
