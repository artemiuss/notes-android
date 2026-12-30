package io.github.artemiuss.notes.ui

import io.github.artemiuss.notes.AppServices
import io.github.artemiuss.notes.sync.DamagedTextException
import io.github.artemiuss.notes.sync.Mark
import io.github.artemiuss.notes.sync.Note
import io.github.artemiuss.notes.sync.Notes
import io.github.artemiuss.notes.sync.Saved
import io.github.artemiuss.notes.sync.TextHash
import io.github.artemiuss.notes.sync.textHash
import java.io.IOException
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

sealed interface EditorContent {
    data object Loading : EditorContent
    data object Editable : EditorContent
    data class ReadOnly(val text: String, val reason: TextFormat.Reason) : EditorContent
    data object Damaged : EditorContent

    /** There is nothing to show: the note does not exist any more. */
    data object Missing : EditorContent
}

/** Something that happened to the note while it was open. Shown until the user dismisses it. */
enum class EditorNotice { CONTINUES_IN_CONFLICT_COPY, CONTINUES_IN_NEW_NOTE }

data class EditorState(
    val content: EditorContent = EditorContent.Loading,
    val name: String = "",
    /** Null for a new note in which nothing has been saved, and after the note was removed. */
    val note: Note? = null,
    /** The note was removed while it was open. Its text is still on the screen. */
    val removed: Boolean = false,
    val unsaved: Boolean = false,
    val saveFailed: Boolean = false,
    /** The text is not the one that the user has last agreed to. See [EditorSession.accept]. */
    val changed: Boolean = false,
    val notice: EditorNotice? = null,
)

/**
 * One open note: the text on the screen and how it gets into [Notes].
 *
 * Everything except the calls to Notes runs on [main], so typing never waits. Saves run in the scope of the app,
 * strictly one after another. A session lives until its text is saved, even if the user has left the screen; see
 * [Editors].
 */
class EditorSession(
    private val services: AppServices,
    noteId: String?,
    name: String = "",
    main: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    /** Shows a text that did not come from the user. Must not report it back as typed. */
    fun interface Screen {
        fun show(text: String, selectionStart: Int, selectionEnd: Int)
    }

    /** The version of the note that [text] started from. */
    private class Version(val hash: TextHash?, val text: String, val format: TextFormat)

    val key: String = UUID.randomUUID().toString()
    var noteId: String? = noteId
        private set
    var text: String = ""
        private set

    // What the next screen for this session needs to continue where the last one was.
    var selectionStart: Int = 0
    var selectionEnd: Int = 0
    var focused: Boolean = false
    var keyboard: Boolean = false

    /** The position in the text that is at the top of the screen. */
    var top: Int = 0

    /** Here and not in the screen, so that a rotation after a deletion does not make it final. */
    internal val history = TextHistory()
    private var version = Version(null, "", TextFormat())
    private var screen: Screen? = null

    private val scope: CoroutineScope = services.appScope + main
    private val mutex = Mutex()
    private var pause: Job? = null
    private var limit: Job? = null
    private var retry: Job? = null
    private var failures = 0
    private val watching: Job

    private val mutableState = MutableStateFlow(
        EditorState(if (noteId == null) EditorContent.Editable else EditorContent.Loading, name),
    )
    val state: StateFlow<EditorState> = mutableState.asStateFlow()

    /** Comparing texts and not remembering "something was typed" means that a change taken back is not a change. */
    val unsaved: Boolean get() = text != version.text

    /**
     * The text that the user gets back with "Don't save": from when the note was opened, or from the last tap on "Save".
     * Saving by itself has no influence on it. Null until the note is read.
     */
    private var accepted: String? = if (noteId == null) "" else null
    private var acceptedAt = 0L

    /** The file with [accepted]. Null if the app itself has written it, because then the text is enough. */
    private var acceptedFile: ByteArray? = null

    /** True if the user has not agreed to a new note yet, so that "Don't save" removes it. */
    private var acceptedNew = noteId == null
    val isUnconfirmed: Boolean get() = acceptedNew
    private val changed: Boolean get() = accepted.let { it != null && it != text }

    /** Whether the user is asked about changes. Until the answer, they are not sent to Drive at once. */
    var asks: Boolean = false
    private var held = false

    /** A new note in which nothing has been typed yet. */
    val isBlank: Boolean get() = noteId == null && text.isEmpty()

    init {
        watching = scope.launch {
            // Only a sign to look: by the time an emission arrives, the note may have been saved again. A new sync run
            // may have repaired a damaged text, which does not change the note.
            merge(
                services.feed.notes.map { notes -> notes.find { it.id == this@EditorSession.noteId } }.distinctUntilChanged(),
                services.sync.status.map { it.lastRunAt }.distinctUntilChanged(),
            ).catch {
                // The database cannot be read any more. Saving fails too, and the editor reports that.
                if (it !is IOException) throw it
            }.collect { refresh() }
        }
    }

    fun attach(screen: Screen) {
        this.screen = screen
        screen.show(text, selectionStart, selectionEnd)
    }

    fun detach(screen: Screen) {
        if (this.screen === screen) this.screen = null
    }

    fun typed(newText: String) {
        // Sync has just brought a file that is only shown. A key that is still on its way would replace all of it.
        if (state.value.content is EditorContent.ReadOnly) return
        text = newText
        mutableState.update { it.copy(unsaved = unsaved, changed = changed) }
        pause?.cancel()
        if (!unsaved) {
            limit?.cancel()
            limit = null
            scope.launch { refresh() }   // a change made by sync in the meantime could not be shown until now
            return
        }
        pause = scope.launch {
            delay(PAUSE)
            launchSave()
        }
        if (limit?.isActive != true) limit = scope.launch {
            delay(LIMIT)
            launchSave()
        }
    }

    /** Whether the note can still be opened for editing after [edit], unless it is too large already and does not grow. */
    internal fun fits(edit: Edit): Boolean {
        fun size(text: String) = version.format.encode(text).size
        val growth = size(edit.text) - size(text.substring(edit.start, edit.end))
        return growth <= 0 || size(text) + growth <= TextFormat.MAX_BYTES
    }

    /**
     * Not a child of the timers, so that the next keystroke cannot cancel a save. What is typed during the save waits
     * for its own timer.
     */
    private fun launchSave() {
        scope.launch { locked { saveOnce() } }
    }

    /**
     * Saves until nothing is unsaved. Returns false if the text could not be saved. It then stays here, and saving is
     * tried again.
     */
    suspend fun save(): Boolean = locked { saveAll() }

    /** After a failed save. It is no answer to the question about the changes, so sync is not told. */
    fun saveAgain() {
        scope.launch { save() }
    }

    /** For callers that cannot wait. */
    fun saveSoon() {
        scope.launch {
            save()
            send()
        }
    }

    /** The user wants the text as it is. Returns false if it could not be saved. */
    suspend fun accept(): Boolean = locked {
        if (!saveAll()) return@locked false
        accepted(text)
        send()
        true
    }

    private fun accepted(new: String) {
        if (new != accepted) acceptedFile = null
        accepted = new
        acceptedNew = noteId == null
        acceptedAt = state.value.note?.editedAt ?: 0
        mutableState.update { it.copy(changed = changed) }
    }

    /** Lets sync know about changes that it has not been told about, because the user was still to be asked. */
    fun send() {
        if (!held) return
        held = false
        services.sync.noteChanged()
    }

    /** What [discard] did: [deleted] for a new note, otherwise the entry with the discarded text. */
    class Discarded(val savedId: String?, val text: TextHash?, val deleted: Deleted?)

    /**
     * The user does not want the changes. The discarded text can still be restored. Returns null if that failed or if
     * there is nothing to go back to any more, because sync has changed the note since the user was asked.
     */
    suspend fun discard(): Discarded? = locked {
        if (!saveAll()) return@locked null
        // Only now: saving may have moved the editor to another note, and sync may have brought a file that is only shown.
        val old = accepted
        if (old == null || !changed || state.value.content != EditorContent.Editable) return@locked null
        val id = noteId
        if (id == null || acceptedNew) return@locked deleteSaved()?.let { Discarded(null, null, it) }
        val from = version
        val (saved, hash) = try {
            withContext(io) {
                val bytes = acceptedFile ?: from.format.encode(old)
                services.notes.discard(id, checkNotNull(from.hash), bytes, acceptedAt) to textHash(bytes)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return@locked null
        }
        if (saved == null) return@locked null
        if (unsaved) {
            // Something was typed in the meantime. It belongs to the text from before now, and the user is asked again.
            version = Version(hash, old, from.format)
            return@locked null
        }
        replaceText(hash, old, from.format, acceptedAt, acceptedFile)
        held = false
        services.sync.noteChanged()
        Discarded(saved, hash, null)
    }

    /** The work goes on in the scope of the app when the caller is cancelled. */
    private suspend fun <T> locked(block: suspend () -> T): T = scope.async { mutex.withLock { block() } }.await()

    private suspend fun saveAll(): Boolean {
        while (unsaved) if (!saveOnce()) return false
        return true
    }

    private suspend fun saveOnce(): Boolean {
        if (unsaved) {
            val sent = text
            val id = noteId
            val from = version
            val name = state.value.name
            val (note, hash) = try {
                withContext(io) {
                    // The same text means the same file, also if its line breaks were mixed.
                    val bytes = acceptedFile?.takeIf { sent == accepted } ?: from.format.encode(sent)
                    val note = if (id == null) services.notes.create(name, bytes)
                    else services.notes.save(id, checkNotNull(from.hash), bytes, name)
                    note to textHash(bytes)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                saveFailed()
                return false
            }
            version = Version(hash, sent, from.format)
            noteId = note.id
            failures = 0
            retry?.cancel()
            limit?.cancel()
            limit = null
            mutableState.update {
                it.copy(
                    name = note.name,
                    note = note,
                    removed = false,
                    unsaved = unsaved,
                    saveFailed = false,
                    changed = changed,
                    notice = when {
                        id == null || note.id == id -> it.notice
                        note.mark == Mark.CONFLICT_PHONE -> EditorNotice.CONTINUES_IN_CONFLICT_COPY
                        else -> EditorNotice.CONTINUES_IN_NEW_NOTE
                    },
                )
            }
            // The text from before belongs to the other note, so there is nothing to go back to in this one.
            if (id != null && note.id != id) accepted(sent)
            held = true
            if (!asks || !changed) send()
        }
        mutableState.update { it.copy(saveFailed = false) }
        return true
    }

    private fun saveFailed() {
        mutableState.update { it.copy(saveFailed = true) }
        retry?.cancel()
        retry = scope.launch {
            delay(RETRIES[minOf(failures++, RETRIES.lastIndex)])
            launchSave()
        }
    }

    /** Shows the current version of the note, unless something is unsaved. Then the next save finds the difference. */
    suspend fun refresh(): Unit = locked {
        val id = noteId ?: return@locked
        if (unsaved) return@locked
        val shown = version.hash.takeIf { state.value.content !is EditorContent.Damaged }
        var note: Note? = null
        var file: ByteArray? = null
        val decoded = try {
            withContext(io) {
                note = services.notes.list().find { it.id == id }
                note?.takeIf { it.text != shown }?.let { new -> services.notes.bytes(new.text).also { file = it } }?.let(TextFormat::decode)
            }
        } catch (_: DamagedTextException) {
            if (!unsaved) mutableState.update {
                it.copy(content = EditorContent.Damaged, name = note?.name ?: it.name, note = note, removed = false)
            }
            return@locked
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return@locked   // the database cannot be read now; the next change brings another chance
        }
        if (unsaved) return@locked   // typed while the text was being read
        val current = note
        if (current == null) {
            val missing = state.value.content == EditorContent.Loading
            mutableState.update {
                it.copy(content = if (missing) EditorContent.Missing else it.content, note = null, removed = true)
            }
            accepted(text)   // the note is in the trash, so there is nothing to ask about
            return@locked
        }
        when (decoded) {
            null -> {}
            is TextFormat.Editable -> replaceText(current.text, decoded.text, decoded.format, current.editedAt, file)
            is TextFormat.ReadOnly -> replaceText(current.text, "", TextFormat(), current.editedAt, null)
        }
        mutableState.update {
            it.copy(
                content = when (decoded) {
                    null -> it.content
                    is TextFormat.Editable -> EditorContent.Editable
                    is TextFormat.ReadOnly -> EditorContent.ReadOnly(decoded.text, decoded.reason)
                },
                name = current.name,
                note = current,
                removed = false,
            )
        }
    }

    private fun replaceText(hash: TextHash, new: String, format: TextFormat, editedAt: Long, file: ByteArray?) {
        if (new != text) {
            // The positions for the first text may come from a saved state. There is nothing to move them by.
            val change = if (version.hash == null) null else TextChange.between(text, new)
            fun moved(position: Int) =
                change?.move(position.coerceIn(0, text.length)) ?: position.coerceIn(0, new.length)
            val (start, end, line) = Triple(moved(selectionStart), moved(selectionEnd), moved(top))
            selectionStart = start
            selectionEnd = end
            top = line
            text = new
            history.clear()   // undoing must not bring back the text before a sync
            screen?.show(new, start, end)
        }
        version = Version(hash, new, format)
        accepted = new
        acceptedFile = file
        acceptedNew = false
        acceptedAt = editedAt
        mutableState.update { it.copy(changed = false) }
    }

    /**
     * A tap on a box outside of the editor, where the user saw the text [seen]; see [tickSeen]. The tap is an answer in
     * itself, so nobody is asked about it: "Don't save" takes back what was typed, but not this.
     */
    internal suspend fun tick(id: String, seen: String, at: Int): Ticked = locked {
        if (!saveAll() || state.value.content == EditorContent.Loading) return@locked Ticked.FAILED
        // The text may have moved to a conflict copy. A text without its note would be saved as a new one.
        if (noteId != id || state.value.note == null || state.value.content != EditorContent.Editable) return@locked Ticked.CHANGED
        val edit = tickSeen(seen, at, text) ?: return@locked Ticked.CHANGED
        val (before, old, oldFile) = Triple(text, accepted, acceptedFile)
        val ticked = before.replaceRange(edit.start, edit.end, edit.text)
        if (ticked == before) return@locked Ticked.DONE
        history.record(edit.start, before.substring(edit.start, edit.end), edit.text, alone = true)
        fun set(new: String, newAccepted: String?, file: ByteArray?) {
            text = new
            accepted = newAccepted
            acceptedFile = file
            mutableState.update { it.copy(unsaved = unsaved, changed = changed) }
            screen?.show(new, selectionStart, selectionEnd)
        }
        val agreed = old?.let { text -> tickOlder(seen, at, text)?.let { text.replaceRange(it.start, it.end, it.text) } ?: text }
        set(ticked, agreed, null)
        if (!saveOnce()) {
            // Whoever tapped is told that it did not work, so it must not happen later. If something was typed or undone
            // since then, the editor is on the screen and takes care of the text.
            if (text != ticked) {
                if (accepted == agreed) {
                    accepted = old
                    acceptedFile = oldFile
                    mutableState.update { it.copy(changed = changed) }
                }
            } else {
                history.forget()
                retry?.cancel()
                set(before, old, oldFile)
                mutableState.update { it.copy(saveFailed = false) }
            }
            return@locked Ticked.FAILED
        }
        if (!changed) accepted(text)
        send()
        if (noteId == id) Ticked.DONE else Ticked.CHANGED
    }

    /** Returns false if that failed, or if the text could not be saved first. */
    suspend fun rename(name: String): Boolean = locked {
        if (!saveAll()) return@locked false
        val id = noteId
        val renamed = try {
            if (id == null) null else withContext(io) { services.notes.rename(id, name) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return@locked false
        }
        // Without a note, the name is used when the text is saved for the first time.
        mutableState.update { it.copy(name = renamed?.name ?: name, note = renamed) }
        if (renamed != null) services.sync.noteChanged()
        true
    }

    /** Returns null if that failed, or if the text could not be saved first. Then the note is still there. */
    suspend fun delete(): Deleted? = locked {
        if (saveAll()) deleteSaved() else null
    }

    private suspend fun deleteSaved(): Deleted? {
        val id = noteId ?: return Deleted(null)
        val deleted = try {
            withContext(io) { services.notes.deleteForUndo(id) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }
        mutableState.update { it.copy(note = null, removed = true) }
        services.sync.noteChanged()
        return deleted
    }

    fun dismissNotice() = mutableState.update { it.copy(notice = null) }

    internal fun end() {
        watching.cancel()
        listOf(pause, limit, retry).forEach { it?.cancel() }
    }

    private companion object {
        const val PAUSE = 1_000L

        /** The most that is unsaved while the user types without a pause. */
        const val LIMIT = 5_000L

        val RETRIES = listOf(2_000L, 5_000L, 10_000L, 30_000L)
    }
}

/** What became of a tap on a box: also [DONE] if the box had that state already, [CHANGED] if the note is not as it was seen. */
internal enum class Ticked { DONE, CHANGED, FAILED }

/** [savedId] is the entry in the app trash. Null if there was nothing to delete. */
data class Deleted(val savedId: String?)

/** Deletes the note and finds the entry with which it can be restored. */
internal fun Notes.deleteForUndo(noteId: String): Deleted {
    fun entries() = saved().filter { it.noteId == noteId && it.kind == Saved.Kind.DELETED_ON_PHONE }
    val before = entries().mapTo(HashSet()) { it.id }
    delete(noteId)
    return Deleted(entries().firstOrNull { it.id !in before }?.id)
}
